use crate::models::JarvisError;
use aura_db::{generate_random_hex, Database, JarvisBaselineRecord, JarvisSecurityEventRecord};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AnomalyEvaluation {
    pub anomaly_score: f64,
    pub baseline_confidence: f64,
    pub learning_phase: bool,
    pub poisoned_update_blocked: bool,
    pub explanation: String,
    pub recorded_event: Option<JarvisSecurityEventRecord>,
}

pub struct BaselineEngine;

impl BaselineEngine {
    /// Computes overall household baseline confidence in `[0.0, 1.0]`.
    pub fn overall_confidence(db: &Database) -> Result<(f64, bool), JarvisError> {
        let cfg = db.get_jarvis_config()?;
        let baselines = db.list_jarvis_baselines()?;
        let total_samples: i64 = baselines.iter().map(|b| b.sample_count).sum();
        let min_events = cfg.min_learning_events.max(1) as f64;
        let confidence = ((total_samples as f64) / min_events).clamp(0.0, 1.0);
        let learning_phase = confidence < 0.60;
        Ok((confidence, learning_phase))
    }

    /// Evaluates a numeric metric (e.g., failed auth attempts per hour, stream sessions per hour)
    /// using Welford online mean/variance and enforces anti-poisoning protection.
    pub fn evaluate_numeric_metric(
        db: &Database,
        metric_key: &str,
        subject_id: &str,
        value: f64,
        category: &str,
        source: &str,
    ) -> Result<AnomalyEvaluation, JarvisError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let cfg = db.get_jarvis_config()?;
        let existing = db.get_jarvis_baseline(metric_key, subject_id)?;
        let mut rec = existing.unwrap_or(JarvisBaselineRecord {
            metric_key: metric_key.to_string(),
            subject_id: subject_id.to_string(),
            sample_count: 0,
            mean: 0.0,
            m2: 0.0,
            histogram_json: "{}".to_string(),
            false_positive_adjustments: 0,
            updated_at: now,
        });

        let confidence =
            ((rec.sample_count as f64) / (cfg.min_learning_events.max(1) as f64)).clamp(0.0, 1.0);
        let learning_phase = confidence < 0.60;

        let variance = if rec.sample_count > 1 {
            rec.m2 / ((rec.sample_count - 1) as f64)
        } else {
            0.0
        };
        let stddev = variance.sqrt().max(0.5);
        let z_score = if rec.sample_count >= 3 {
            ((value - rec.mean).abs()) / stddev
        } else {
            0.0
        };

        // Logistic squashing of z-score into [0.0, 1.0]
        let anomaly_score = if rec.sample_count < 3 {
            0.0
        } else {
            (1.0 - (-0.45 * (z_score - 1.5).max(0.0)).exp()).clamp(0.0, 1.0)
        };

        // Anti-poisoning: high anomalies (>= 0.70) NEVER update normal baseline stats automatically
        let poisoned_update_blocked = anomaly_score >= 0.70 || cfg.baseline_frozen;
        if !poisoned_update_blocked {
            rec.sample_count += 1;
            let delta = value - rec.mean;
            rec.mean += delta / (rec.sample_count as f64);
            let delta2 = value - rec.mean;
            rec.m2 += delta * delta2;
            rec.updated_at = now;
            db.upsert_jarvis_baseline(&rec)?;
        }

        let explanation = format!(
            "Metric '{}' for '{}' observed value {:.2} (baseline mean {:.2}, stddev {:.2}, z={:.2}, samples={}, confidence={:.2}).",
            metric_key, subject_id, value, rec.mean, stddev, z_score, rec.sample_count, confidence
        );

        let recorded_event = if anomaly_score >= 0.65 {
            let severity = if anomaly_score >= 0.90 && !learning_phase {
                "high"
            } else if learning_phase {
                "info"
            } else {
                "medium"
            };
            let ev = JarvisSecurityEventRecord {
                id: format!("jev_{}", generate_random_hex(6)),
                category: category.to_string(),
                severity: severity.to_string(),
                source: source.to_string(),
                subject_id: Some(subject_id.to_string()),
                title: format!("Unusual '{}' activity for {}", metric_key, subject_id),
                summary: explanation.clone(),
                evidence_json: serde_json::json!({
                    "metric_key": metric_key,
                    "observed": value,
                    "baseline_mean": rec.mean,
                    "baseline_stddev": stddev,
                    "z_score": z_score,
                    "sample_count": rec.sample_count,
                })
                .to_string(),
                anomaly_score,
                baseline_confidence: confidence,
                recommended_action: Some(if severity == "high" {
                    "suspend_suspicious_session".to_string()
                } else {
                    "refresh_health_checks".to_string()
                }),
                status: "open".to_string(),
                dedup_key: Some(format!("metric:{}:{}", metric_key, subject_id)),
                occurrence_count: 1,
                created_at: now,
                updated_at: now,
            };
            let stored = db.record_jarvis_security_event(&ev)?;
            let _ = db.upsert_jarvis_notification(
                severity,
                &stored.title,
                &stored.summary,
                stored.dedup_key.as_deref().unwrap_or(&stored.id),
                Some(&stored.id),
                None,
            );
            Some(stored)
        } else {
            None
        };

        Ok(AnomalyEvaluation {
            anomaly_score,
            baseline_confidence: confidence,
            learning_phase,
            poisoned_update_blocked,
            explanation,
            recorded_event,
        })
    }

    /// Evaluates a device connection at a given UTC hour (0..23) against the device's
    /// historical hour-of-day distribution.
    pub fn evaluate_device_connection_hour(
        db: &Database,
        device_id: &str,
        utc_hour: u8,
    ) -> Result<AnomalyEvaluation, JarvisError> {
        let hour = (utc_hour % 24).to_string();
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let cfg = db.get_jarvis_config()?;
        let metric_key = "device_hour_hist";
        let mut rec =
            db.get_jarvis_baseline(metric_key, device_id)?
                .unwrap_or(JarvisBaselineRecord {
                    metric_key: metric_key.to_string(),
                    subject_id: device_id.to_string(),
                    sample_count: 0,
                    mean: 0.0,
                    m2: 0.0,
                    histogram_json: "{}".to_string(),
                    false_positive_adjustments: 0,
                    updated_at: now,
                });

        let mut hist: BTreeMap<String, i64> =
            serde_json::from_str(&rec.histogram_json).unwrap_or_default();
        let hour_count = *hist.get(&hour).unwrap_or(&0);
        let confidence =
            ((rec.sample_count as f64) / (cfg.min_learning_events.max(1) as f64)).clamp(0.0, 1.0);
        let learning_phase = confidence < 0.60;

        let prob = if rec.sample_count > 0 {
            (hour_count as f64) / (rec.sample_count as f64)
        } else {
            1.0
        };

        let anomaly_score = if rec.sample_count < 8 {
            0.0
        } else if prob < 0.02 {
            0.82
        } else if prob < 0.05 {
            0.55
        } else {
            0.10
        };

        let poisoned_update_blocked = anomaly_score >= 0.70 || cfg.baseline_frozen;
        if !poisoned_update_blocked {
            rec.sample_count += 1;
            *hist.entry(hour.clone()).or_insert(0) += 1;
            rec.histogram_json = serde_json::to_string(&hist).unwrap_or_else(|_| "{}".to_string());
            rec.updated_at = now;
            db.upsert_jarvis_baseline(&rec)?;
        }

        let explanation = format!(
            "Device '{}' connected at {:02}:00 UTC (historical share {:.1}% across {} observations; confidence={:.2}).",
            device_id,
            utc_hour % 24,
            prob * 100.0,
            rec.sample_count,
            confidence
        );

        let recorded_event = if anomaly_score >= 0.70 {
            let severity = if learning_phase { "info" } else { "medium" };
            let ev = JarvisSecurityEventRecord {
                id: format!("jev_{}", generate_random_hex(6)),
                category: "device_behavior".to_string(),
                severity: severity.to_string(),
                source: "aura_connect".to_string(),
                subject_id: Some(device_id.to_string()),
                title: format!("Unusual connection hour for device {}", device_id),
                summary: explanation.clone(),
                evidence_json: serde_json::json!({
                    "utc_hour": utc_hour % 24,
                    "historical_share": prob,
                    "sample_count": rec.sample_count,
                })
                .to_string(),
                anomaly_score,
                baseline_confidence: confidence,
                recommended_action: Some("refresh_health_checks".to_string()),
                status: "open".to_string(),
                dedup_key: Some(format!("dev_hour:{}:{}", device_id, hour)),
                occurrence_count: 1,
                created_at: now,
                updated_at: now,
            };
            Some(db.record_jarvis_security_event(&ev)?)
        } else {
            None
        };

        Ok(AnomalyEvaluation {
            anomaly_score,
            baseline_confidence: confidence,
            learning_phase,
            poisoned_update_blocked,
            explanation,
            recorded_event,
        })
    }

    /// Marks an event as false positive and safely incorporates its observation if applicable.
    pub fn mark_false_positive(db: &Database, event_id: &str) -> Result<bool, JarvisError> {
        let updated = db.update_jarvis_event_status(event_id, "false_positive")?;
        if updated {
            let events = db.list_jarvis_security_events(100)?;
            if let Some(ev) = events.into_iter().find(|e| e.id == event_id) {
                if let Some(subj) = ev.subject_id.as_deref() {
                    if let Ok(parsed) = serde_json::from_str::<serde_json::Value>(&ev.evidence_json)
                    {
                        if let (Some(mk), Some(obs)) =
                            (parsed["metric_key"].as_str(), parsed["observed"].as_f64())
                        {
                            let now = time::OffsetDateTime::now_utc().unix_timestamp();
                            if let Some(mut b) = db.get_jarvis_baseline(mk, subj)? {
                                b.sample_count += 1;
                                let delta = obs - b.mean;
                                b.mean += delta / (b.sample_count as f64);
                                let delta2 = obs - b.mean;
                                b.m2 += delta * delta2;
                                b.false_positive_adjustments += 1;
                                b.updated_at = now;
                                db.upsert_jarvis_baseline(&b)?;
                            }
                        }
                    }
                }
            }
            db.record_jarvis_audit(
                "admin",
                "mark_false_positive",
                Some(event_id),
                "updated",
                "{}",
            )?;
        }
        Ok(updated)
    }
}

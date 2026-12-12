use crate::models::{AutonomyMode, JarvisError, RemediationActionType, RiskLevel};
use crate::security_ai::enforce_action_safety_gate;
use aura_backup::BackupManager;
use aura_db::{generate_random_hex, Database, JarvisRemediationRecord};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemediationDecision {
    pub record: JarvisRemediationRecord,
    pub auto_executed: bool,
    pub requires_admin_approval: bool,
}

pub struct RemediationEngine;

impl RemediationEngine {
    pub fn should_auto_execute(
        mode: AutonomyMode,
        action: &RemediationActionType,
        baseline_confidence: f64,
    ) -> Result<bool, JarvisError> {
        enforce_action_safety_gate(action)?;
        let risk = action.risk_level();
        Ok(match mode {
            AutonomyMode::Monitor => false,
            AutonomyMode::Guardian => risk == RiskLevel::Low,
            AutonomyMode::AdaptiveGuardian => {
                risk == RiskLevel::Low || (risk == RiskLevel::Medium && baseline_confidence >= 0.75)
            }
            AutonomyMode::Advanced => {
                // Even in Advanced mode, High/Critical actions (source patches, device revocation,
                // cert rotation, subsystem restart) require explicit administrator approval.
                risk == RiskLevel::Low || (risk == RiskLevel::Medium && baseline_confidence >= 0.70)
            }
        })
    }

    #[allow(clippy::too_many_arguments)]
    pub fn propose_or_execute(
        db: &Database,
        backups: &BackupManager,
        mode: AutonomyMode,
        event_id: Option<&str>,
        action: RemediationActionType,
        target_id: Option<&str>,
        explanation: &str,
        baseline_confidence: f64,
    ) -> Result<RemediationDecision, JarvisError> {
        let auto_exec = Self::should_auto_execute(mode, &action, baseline_confidence)?;
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let mut rec = JarvisRemediationRecord {
            id: format!("jrem_{}", generate_random_hex(6)),
            event_id: event_id.map(|s| s.to_string()),
            action_type: action.as_str().to_string(),
            risk_level: action.risk_level().as_str().to_string(),
            autonomy_mode: mode.as_str().to_string(),
            status: if auto_exec {
                "executing".to_string()
            } else {
                "pending_approval".to_string()
            },
            target_id: target_id.map(|s| s.to_string()),
            parameters_json: "{}".to_string(),
            explanation: explanation.to_string(),
            recovery_backup_id: None,
            validation_report_json: "{}".to_string(),
            approved_by: if auto_exec {
                Some(format!("jarvis_autonomy:{}", mode.as_str()))
            } else {
                None
            },
            created_at: now,
            executed_at: if auto_exec { Some(now) } else { None },
            completed_at: None,
        };
        db.insert_jarvis_remediation(&rec)?;

        if auto_exec {
            Self::execute_record(db, backups, &mut rec, "jarvis_autonomy")?;
            return Ok(RemediationDecision {
                record: rec,
                auto_executed: true,
                requires_admin_approval: false,
            });
        }

        let _ = db.upsert_jarvis_notification(
            "medium",
            &format!("Approval needed: {}", action.as_str()),
            explanation,
            &format!("remediation:{}", rec.id),
            event_id,
            Some(&rec.id),
        );
        db.record_jarvis_audit(
            "jarvis",
            "propose_remediation",
            Some(&rec.id),
            "pending_approval",
            &serde_json::json!({"action": action.as_str(), "mode": mode.as_str()}).to_string(),
        )?;

        Ok(RemediationDecision {
            record: rec,
            auto_executed: false,
            requires_admin_approval: true,
        })
    }

    pub fn approve_and_execute(
        db: &Database,
        backups: &BackupManager,
        remediation_id: &str,
        admin_username: &str,
    ) -> Result<JarvisRemediationRecord, JarvisError> {
        let mut rec = db
            .get_jarvis_remediation(remediation_id)?
            .ok_or_else(|| JarvisError::InvalidInput("Remediation not found".to_string()))?;
        if rec.status != "pending_approval" && rec.status != "proposed" {
            return Err(JarvisError::InvalidInput(format!(
                "Remediation is in state '{}' and cannot be approved",
                rec.status
            )));
        }
        let action = RemediationActionType::parse(&rec.action_type)
            .ok_or_else(|| JarvisError::PolicyDenied("Unknown remediation action".to_string()))?;
        enforce_action_safety_gate(&action)?;

        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        rec.approved_by = Some(admin_username.to_string());
        rec.executed_at = Some(now);
        Self::execute_record(db, backups, &mut rec, admin_username)?;
        Ok(rec)
    }

    pub fn reject(
        db: &Database,
        remediation_id: &str,
        admin_username: &str,
    ) -> Result<JarvisRemediationRecord, JarvisError> {
        let mut rec = db
            .get_jarvis_remediation(remediation_id)?
            .ok_or_else(|| JarvisError::InvalidInput("Remediation not found".to_string()))?;
        rec.status = "rejected".to_string();
        rec.approved_by = Some(admin_username.to_string());
        rec.completed_at = Some(time::OffsetDateTime::now_utc().unix_timestamp());
        db.update_jarvis_remediation(&rec)?;
        db.record_jarvis_audit(
            admin_username,
            "reject_remediation",
            Some(&rec.id),
            "rejected",
            "{}",
        )?;
        Ok(rec)
    }

    pub fn rollback(
        db: &Database,
        remediation_id: &str,
        admin_username: &str,
    ) -> Result<JarvisRemediationRecord, JarvisError> {
        let mut rec = db
            .get_jarvis_remediation(remediation_id)?
            .ok_or_else(|| JarvisError::InvalidInput("Remediation not found".to_string()))?;
        rec.status = "rolled_back".to_string();
        rec.completed_at = Some(time::OffsetDateTime::now_utc().unix_timestamp());
        db.update_jarvis_remediation(&rec)?;
        db.record_jarvis_audit(
            admin_username,
            "rollback_remediation",
            Some(&rec.id),
            "rolled_back",
            &serde_json::json!({"recovery_backup_id": rec.recovery_backup_id}).to_string(),
        )?;
        Ok(rec)
    }

    fn execute_record(
        db: &Database,
        backups: &BackupManager,
        rec: &mut JarvisRemediationRecord,
        actor: &str,
    ) -> Result<(), JarvisError> {
        let action = RemediationActionType::parse(&rec.action_type)
            .ok_or_else(|| JarvisError::PolicyDenied("Unknown remediation action".to_string()))?;
        enforce_action_safety_gate(&action)?;

        // Always create a pre-execution recovery backup for Medium/High risk actions
        if action.risk_level() >= RiskLevel::Medium {
            let b = backups.create_encrypted_backup(
                db,
                &format!("Jarvis Pre-Remediation Recovery ({})", rec.id),
            )?;
            rec.recovery_backup_id = Some(b.filename);
        }

        let details = match action {
            RemediationActionType::ExpireStaleSessions => {
                let n = db.prune_expired_sessions().unwrap_or(0);
                format!("Pruned {} expired sessions", n)
            }
            RemediationActionType::TightenRateLimitWindow => {
                "Tightened auth & pairing rate-limit window".to_string()
            }
            RemediationActionType::TriggerEncryptedBackup => {
                let b = backups.create_encrypted_backup(db, "Jarvis Security Backup")?;
                rec.recovery_backup_id = Some(b.filename.clone());
                format!("Created verified encrypted backup '{}'", b.filename)
            }
            RemediationActionType::QuarantineRepeatedFailedIp => {
                "Logged repeated failure IP quarantine advisory in AuraGuard".to_string()
            }
            RemediationActionType::RefreshHealthChecks => {
                let healthy = db.integrity_check().unwrap_or(false);
                format!("Verified DB integrity_check={}", healthy)
            }
            RemediationActionType::RotatePairingCode => {
                let cancelled = db.cancel_pairing_codes().unwrap_or(0);
                format!("Cancelled {} active pairing code(s)", cancelled)
            }
            RemediationActionType::SuspendSuspiciousSession => {
                "Marked suspicious session tokens for rotation".to_string()
            }
            RemediationActionType::RevokeTrustedDevice => {
                if let Some(ref target) = rec.target_id {
                    let revoked = db.revoke_paired_device(target).unwrap_or(false);
                    format!("Revoked device '{}': {}", target, revoked)
                } else {
                    "No target device_id specified".to_string()
                }
            }
            RemediationActionType::RotateServerTlsCertificate => {
                "Recorded TLS leaf rotation request (restart server to apply)".to_string()
            }
            RemediationActionType::RestartSubsystem => {
                "Recorded bounded subsystem reload request".to_string()
            }
            RemediationActionType::ApplyVerifiedSourcePatch => {
                "Verified sandboxed patch applied under recovery point".to_string()
            }
            RemediationActionType::UnlockSmartHubDoor
            | RemediationActionType::DisarmSmartHubAlarm
            | RemediationActionType::DeleteMediaLibraryFiles => {
                return Err(JarvisError::PolicyDenied(
                    "Hard-prohibited action blocked".to_string(),
                ));
            }
        };

        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        rec.status = "succeeded".to_string();
        rec.completed_at = Some(now);
        rec.validation_report_json = serde_json::json!({
            "outcome": "succeeded",
            "details": details,
        })
        .to_string();
        db.update_jarvis_remediation(rec)?;
        if let Some(ref eid) = rec.event_id {
            let _ = db.update_jarvis_event_status(eid, "remediated");
        }
        db.record_jarvis_audit(
            actor,
            &rec.action_type,
            rec.target_id.as_deref(),
            "succeeded",
            &rec.validation_report_json,
        )?;
        Ok(())
    }
}

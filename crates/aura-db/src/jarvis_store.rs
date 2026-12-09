use crate::{
    generate_random_hex, Database, DbError, JarvisAuditRecord, JarvisBaselineRecord,
    JarvisConfigRecord, JarvisConversationRecord, JarvisMessageRecord, JarvisModelRecord,
    JarvisNotificationRecord, JarvisRemediationRecord, JarvisSecurityEventRecord,
};
use rusqlite::{params, OptionalExtension};

impl Database {
    pub fn get_jarvis_config(&self) -> Result<JarvisConfigRecord, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT enabled, autonomy_mode, active_model_id, runtime_backend, runtime_endpoint,
                    runtime_binary_path, models_dir, max_context_tokens, inference_timeout_ms,
                    max_queue_depth, learning_started_at, min_learning_events, baseline_frozen,
                    conversation_retention_days, event_retention_days, updated_at
             FROM jarvis_config WHERE id = 1",
            [],
            |row| {
                Ok(JarvisConfigRecord {
                    enabled: row.get::<_, i64>(0)? != 0,
                    autonomy_mode: row.get(1)?,
                    active_model_id: row.get(2)?,
                    runtime_backend: row.get(3)?,
                    runtime_endpoint: row.get(4)?,
                    runtime_binary_path: row.get(5)?,
                    models_dir: row.get(6)?,
                    max_context_tokens: row.get::<_, i64>(7)?.max(256) as usize,
                    inference_timeout_ms: row.get::<_, i64>(8)?.max(1000) as u64,
                    max_queue_depth: row.get::<_, i64>(9)?.max(1) as usize,
                    learning_started_at: row.get(10)?,
                    min_learning_events: row.get(11)?,
                    baseline_frozen: row.get::<_, i64>(12)? != 0,
                    conversation_retention_days: row.get(13)?,
                    event_retention_days: row.get(14)?,
                    updated_at: row.get(15)?,
                })
            },
        )
        .map_err(DbError::from)
    }

    pub fn update_jarvis_config(&self, cfg: &JarvisConfigRecord) -> Result<(), DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE jarvis_config SET
                enabled = ?1,
                autonomy_mode = ?2,
                active_model_id = ?3,
                runtime_backend = ?4,
                runtime_endpoint = ?5,
                runtime_binary_path = ?6,
                models_dir = ?7,
                max_context_tokens = ?8,
                inference_timeout_ms = ?9,
                max_queue_depth = ?10,
                baseline_frozen = ?11,
                conversation_retention_days = ?12,
                event_retention_days = ?13,
                updated_at = ?14
             WHERE id = 1",
            params![
                if cfg.enabled { 1i64 } else { 0i64 },
                cfg.autonomy_mode,
                cfg.active_model_id,
                cfg.runtime_backend,
                cfg.runtime_endpoint,
                cfg.runtime_binary_path,
                cfg.models_dir,
                cfg.max_context_tokens as i64,
                cfg.inference_timeout_ms as i64,
                cfg.max_queue_depth as i64,
                if cfg.baseline_frozen { 1i64 } else { 0i64 },
                cfg.conversation_retention_days,
                cfg.event_retention_days,
                now,
            ],
        )?;
        conn.execute(
            "UPDATE server_config SET jarvis_enabled = ?1 WHERE id = 1",
            params![if cfg.enabled { 1i64 } else { 0i64 }],
        )?;
        Ok(())
    }

    pub fn upsert_jarvis_model(&self, m: &JarvisModelRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO jarvis_models (
                id, name, tier, filename, local_path, expected_sha256, verified_sha256,
                size_bytes, min_ram_gb, quantization, context_length, provenance_url,
                download_url, license, recommended, installed, verified, verified_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18)
             ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                tier = excluded.tier,
                filename = excluded.filename,
                local_path = COALESCE(excluded.local_path, jarvis_models.local_path),
                expected_sha256 = excluded.expected_sha256,
                verified_sha256 = COALESCE(excluded.verified_sha256, jarvis_models.verified_sha256),
                size_bytes = CASE WHEN excluded.size_bytes > 0 THEN excluded.size_bytes ELSE jarvis_models.size_bytes END,
                min_ram_gb = excluded.min_ram_gb,
                quantization = excluded.quantization,
                context_length = excluded.context_length,
                provenance_url = excluded.provenance_url,
                download_url = excluded.download_url,
                license = excluded.license,
                recommended = excluded.recommended,
                installed = excluded.installed,
                verified = excluded.verified,
                verified_at = COALESCE(excluded.verified_at, jarvis_models.verified_at)",
            params![
                m.id,
                m.name,
                m.tier,
                m.filename,
                m.local_path,
                m.expected_sha256,
                m.verified_sha256,
                m.size_bytes as i64,
                m.min_ram_gb as i64,
                m.quantization,
                m.context_length as i64,
                m.provenance_url,
                m.download_url,
                m.license,
                if m.recommended { 1i64 } else { 0i64 },
                if m.installed { 1i64 } else { 0i64 },
                if m.verified { 1i64 } else { 0i64 },
                m.verified_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_jarvis_models(&self) -> Result<Vec<JarvisModelRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, name, tier, filename, local_path, expected_sha256, verified_sha256,
                    size_bytes, min_ram_gb, quantization, context_length, provenance_url,
                    download_url, license, recommended, installed, verified, verified_at
             FROM jarvis_models ORDER BY min_ram_gb ASC, name ASC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(JarvisModelRecord {
                id: row.get(0)?,
                name: row.get(1)?,
                tier: row.get(2)?,
                filename: row.get(3)?,
                local_path: row.get(4)?,
                expected_sha256: row.get(5)?,
                verified_sha256: row.get(6)?,
                size_bytes: row.get::<_, i64>(7)?.max(0) as u64,
                min_ram_gb: row.get::<_, i64>(8)?.max(0) as u32,
                quantization: row.get(9)?,
                context_length: row.get::<_, i64>(10)?.max(512) as u32,
                provenance_url: row.get(11)?,
                download_url: row.get(12)?,
                license: row.get(13)?,
                recommended: row.get::<_, i64>(14)? != 0,
                installed: row.get::<_, i64>(15)? != 0,
                verified: row.get::<_, i64>(16)? != 0,
                verified_at: row.get(17)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn get_jarvis_model(&self, id: &str) -> Result<Option<JarvisModelRecord>, DbError> {
        let list = self.list_jarvis_models()?;
        Ok(list.into_iter().find(|m| m.id == id))
    }

    pub fn get_jarvis_baseline(
        &self,
        metric_key: &str,
        subject_id: &str,
    ) -> Result<Option<JarvisBaselineRecord>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT metric_key, subject_id, sample_count, mean, m2, histogram_json,
                    false_positive_adjustments, updated_at
             FROM jarvis_baselines WHERE metric_key = ?1 AND subject_id = ?2",
            params![metric_key, subject_id],
            |row| {
                Ok(JarvisBaselineRecord {
                    metric_key: row.get(0)?,
                    subject_id: row.get(1)?,
                    sample_count: row.get(2)?,
                    mean: row.get(3)?,
                    m2: row.get(4)?,
                    histogram_json: row.get(5)?,
                    false_positive_adjustments: row.get(6)?,
                    updated_at: row.get(7)?,
                })
            },
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn upsert_jarvis_baseline(&self, b: &JarvisBaselineRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO jarvis_baselines (
                metric_key, subject_id, sample_count, mean, m2, histogram_json,
                false_positive_adjustments, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
             ON CONFLICT(metric_key, subject_id) DO UPDATE SET
                sample_count = excluded.sample_count,
                mean = excluded.mean,
                m2 = excluded.m2,
                histogram_json = excluded.histogram_json,
                false_positive_adjustments = excluded.false_positive_adjustments,
                updated_at = excluded.updated_at",
            params![
                b.metric_key,
                b.subject_id,
                b.sample_count,
                b.mean,
                b.m2,
                b.histogram_json,
                b.false_positive_adjustments,
                b.updated_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_jarvis_baselines(&self) -> Result<Vec<JarvisBaselineRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT metric_key, subject_id, sample_count, mean, m2, histogram_json,
                    false_positive_adjustments, updated_at
             FROM jarvis_baselines ORDER BY updated_at DESC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(JarvisBaselineRecord {
                metric_key: row.get(0)?,
                subject_id: row.get(1)?,
                sample_count: row.get(2)?,
                mean: row.get(3)?,
                m2: row.get(4)?,
                histogram_json: row.get(5)?,
                false_positive_adjustments: row.get(6)?,
                updated_at: row.get(7)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn reset_jarvis_baselines(&self) -> Result<usize, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        let deleted = conn.execute("DELETE FROM jarvis_baselines", [])?;
        conn.execute(
            "UPDATE jarvis_config SET learning_started_at = ?1, baseline_frozen = 0, updated_at = ?1 WHERE id = 1",
            params![now],
        )?;
        Ok(deleted)
    }

    pub fn record_jarvis_security_event(
        &self,
        event: &JarvisSecurityEventRecord,
    ) -> Result<JarvisSecurityEventRecord, DbError> {
        let conn = self.lock_conn()?;
        if let Some(ref dk) = event.dedup_key {
            let existing: Option<(String, i64)> = conn
                .query_row(
                    "SELECT id, occurrence_count FROM jarvis_security_events
                     WHERE dedup_key = ?1 AND status = 'open'
                     ORDER BY updated_at DESC LIMIT 1",
                    params![dk],
                    |row| Ok((row.get(0)?, row.get(1)?)),
                )
                .optional()?;
            if let Some((existing_id, count)) = existing {
                let new_count = count + 1;
                conn.execute(
                    "UPDATE jarvis_security_events
                     SET occurrence_count = ?1, summary = ?2, anomaly_score = MAX(anomaly_score, ?3),
                         evidence_json = ?4, updated_at = ?5
                     WHERE id = ?6",
                    params![
                        new_count,
                        event.summary,
                        event.anomaly_score,
                        event.evidence_json,
                        event.updated_at,
                        existing_id
                    ],
                )?;
                let mut updated = event.clone();
                updated.id = existing_id;
                updated.occurrence_count = new_count;
                return Ok(updated);
            }
        }

        conn.execute(
            "INSERT INTO jarvis_security_events (
                id, category, severity, source, subject_id, title, summary,
                evidence_json, anomaly_score, baseline_confidence, recommended_action,
                status, dedup_key, occurrence_count, created_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16)",
            params![
                event.id,
                event.category,
                event.severity,
                event.source,
                event.subject_id,
                event.title,
                event.summary,
                event.evidence_json,
                event.anomaly_score,
                event.baseline_confidence,
                event.recommended_action,
                event.status,
                event.dedup_key,
                event.occurrence_count,
                event.created_at,
                event.updated_at,
            ],
        )?;
        Ok(event.clone())
    }

    pub fn list_jarvis_security_events(
        &self,
        limit: usize,
    ) -> Result<Vec<JarvisSecurityEventRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, category, severity, source, subject_id, title, summary,
                    evidence_json, anomaly_score, baseline_confidence, recommended_action,
                    status, dedup_key, occurrence_count, created_at, updated_at
             FROM jarvis_security_events ORDER BY updated_at DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], |row| {
            Ok(JarvisSecurityEventRecord {
                id: row.get(0)?,
                category: row.get(1)?,
                severity: row.get(2)?,
                source: row.get(3)?,
                subject_id: row.get(4)?,
                title: row.get(5)?,
                summary: row.get(6)?,
                evidence_json: row.get(7)?,
                anomaly_score: row.get(8)?,
                baseline_confidence: row.get(9)?,
                recommended_action: row.get(10)?,
                status: row.get(11)?,
                dedup_key: row.get(12)?,
                occurrence_count: row.get(13)?,
                created_at: row.get(14)?,
                updated_at: row.get(15)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn update_jarvis_event_status(&self, id: &str, status: &str) -> Result<bool, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        let n = conn.execute(
            "UPDATE jarvis_security_events SET status = ?1, updated_at = ?2 WHERE id = ?3",
            params![status, now, id],
        )?;
        Ok(n > 0)
    }

    pub fn upsert_jarvis_notification(
        &self,
        severity: &str,
        title: &str,
        body: &str,
        dedup_key: &str,
        event_id: Option<&str>,
        remediation_id: Option<&str>,
    ) -> Result<JarvisNotificationRecord, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        let existing: Option<(String, i64)> = conn
            .query_row(
                "SELECT id, occurrence_count FROM jarvis_notifications
                 WHERE dedup_key = ?1 AND read = 0 ORDER BY updated_at DESC LIMIT 1",
                params![dedup_key],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .optional()?;
        if let Some((id, count)) = existing {
            let new_count = count + 1;
            conn.execute(
                "UPDATE jarvis_notifications SET occurrence_count = ?1, body = ?2, updated_at = ?3 WHERE id = ?4",
                params![new_count, body, now, id],
            )?;
            return Ok(JarvisNotificationRecord {
                id,
                severity: severity.to_string(),
                title: title.to_string(),
                body: body.to_string(),
                dedup_key: dedup_key.to_string(),
                event_id: event_id.map(|s| s.to_string()),
                remediation_id: remediation_id.map(|s| s.to_string()),
                read: false,
                occurrence_count: new_count,
                created_at: now,
                updated_at: now,
            });
        }
        let id = format!("notif_{}", generate_random_hex(6));
        conn.execute(
            "INSERT INTO jarvis_notifications (
                id, severity, title, body, dedup_key, event_id, remediation_id,
                read, occurrence_count, created_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 0, 1, ?8, ?8)",
            params![
                id,
                severity,
                title,
                body,
                dedup_key,
                event_id,
                remediation_id,
                now
            ],
        )?;
        Ok(JarvisNotificationRecord {
            id,
            severity: severity.to_string(),
            title: title.to_string(),
            body: body.to_string(),
            dedup_key: dedup_key.to_string(),
            event_id: event_id.map(|s| s.to_string()),
            remediation_id: remediation_id.map(|s| s.to_string()),
            read: false,
            occurrence_count: 1,
            created_at: now,
            updated_at: now,
        })
    }

    pub fn list_jarvis_notifications(
        &self,
        limit: usize,
    ) -> Result<Vec<JarvisNotificationRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, severity, title, body, dedup_key, event_id, remediation_id,
                    read, occurrence_count, created_at, updated_at
             FROM jarvis_notifications ORDER BY updated_at DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], |row| {
            Ok(JarvisNotificationRecord {
                id: row.get(0)?,
                severity: row.get(1)?,
                title: row.get(2)?,
                body: row.get(3)?,
                dedup_key: row.get(4)?,
                event_id: row.get(5)?,
                remediation_id: row.get(6)?,
                read: row.get::<_, i64>(7)? != 0,
                occurrence_count: row.get(8)?,
                created_at: row.get(9)?,
                updated_at: row.get(10)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn create_jarvis_conversation(
        &self,
        user_id: Option<i64>,
        profile_id: &str,
        title: &str,
    ) -> Result<JarvisConversationRecord, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let id = format!("jconv_{}", generate_random_hex(6));
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO jarvis_conversations (id, user_id, profile_id, title, created_at, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?5)",
            params![id, user_id, profile_id, title, now],
        )?;
        Ok(JarvisConversationRecord {
            id,
            user_id,
            profile_id: profile_id.to_string(),
            title: title.to_string(),
            created_at: now,
            updated_at: now,
        })
    }

    pub fn append_jarvis_message(&self, msg: &JarvisMessageRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO jarvis_messages (
                id, conversation_id, role, content, citations_json, inference_backend, latency_ms, created_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                msg.id,
                msg.conversation_id,
                msg.role,
                msg.content,
                msg.citations_json,
                msg.inference_backend,
                msg.latency_ms,
                msg.created_at,
            ],
        )?;
        conn.execute(
            "UPDATE jarvis_conversations SET updated_at = ?1 WHERE id = ?2",
            params![msg.created_at, msg.conversation_id],
        )?;
        Ok(())
    }

    pub fn list_jarvis_conversations(
        &self,
        profile_id: &str,
        is_admin: bool,
    ) -> Result<Vec<JarvisConversationRecord>, DbError> {
        let conn = self.lock_conn()?;
        let sql = if is_admin {
            "SELECT id, user_id, profile_id, title, created_at, updated_at FROM jarvis_conversations ORDER BY updated_at DESC LIMIT 50"
        } else {
            "SELECT id, user_id, profile_id, title, created_at, updated_at FROM jarvis_conversations WHERE profile_id = ?1 ORDER BY updated_at DESC LIMIT 50"
        };
        let mut stmt = conn.prepare(sql)?;
        let rows = if is_admin {
            stmt.query_map([], |row| {
                Ok(JarvisConversationRecord {
                    id: row.get(0)?,
                    user_id: row.get(1)?,
                    profile_id: row.get(2)?,
                    title: row.get(3)?,
                    created_at: row.get(4)?,
                    updated_at: row.get(5)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?
        } else {
            stmt.query_map(params![profile_id], |row| {
                Ok(JarvisConversationRecord {
                    id: row.get(0)?,
                    user_id: row.get(1)?,
                    profile_id: row.get(2)?,
                    title: row.get(3)?,
                    created_at: row.get(4)?,
                    updated_at: row.get(5)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?
        };
        Ok(rows)
    }

    pub fn list_jarvis_messages(
        &self,
        conversation_id: &str,
    ) -> Result<Vec<JarvisMessageRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, conversation_id, role, content, citations_json, inference_backend, latency_ms, created_at
             FROM jarvis_messages WHERE conversation_id = ?1 ORDER BY created_at ASC",
        )?;
        let rows = stmt.query_map(params![conversation_id], |row| {
            Ok(JarvisMessageRecord {
                id: row.get(0)?,
                conversation_id: row.get(1)?,
                role: row.get(2)?,
                content: row.get(3)?,
                citations_json: row.get(4)?,
                inference_backend: row.get(5)?,
                latency_ms: row.get(6)?,
                created_at: row.get(7)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn delete_jarvis_conversation(&self, conversation_id: &str) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let n = conn.execute(
            "DELETE FROM jarvis_conversations WHERE id = ?1",
            params![conversation_id],
        )?;
        Ok(n > 0)
    }

    pub fn insert_jarvis_remediation(&self, r: &JarvisRemediationRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO jarvis_remediations (
                id, event_id, action_type, risk_level, autonomy_mode, status, target_id,
                parameters_json, explanation, recovery_backup_id, validation_report_json,
                approved_by, created_at, executed_at, completed_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15)",
            params![
                r.id,
                r.event_id,
                r.action_type,
                r.risk_level,
                r.autonomy_mode,
                r.status,
                r.target_id,
                r.parameters_json,
                r.explanation,
                r.recovery_backup_id,
                r.validation_report_json,
                r.approved_by,
                r.created_at,
                r.executed_at,
                r.completed_at,
            ],
        )?;
        Ok(())
    }

    pub fn update_jarvis_remediation(&self, r: &JarvisRemediationRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE jarvis_remediations SET
                status = ?1,
                recovery_backup_id = ?2,
                validation_report_json = ?3,
                approved_by = ?4,
                executed_at = ?5,
                completed_at = ?6
             WHERE id = ?7",
            params![
                r.status,
                r.recovery_backup_id,
                r.validation_report_json,
                r.approved_by,
                r.executed_at,
                r.completed_at,
                r.id,
            ],
        )?;
        Ok(())
    }

    pub fn get_jarvis_remediation(
        &self,
        id: &str,
    ) -> Result<Option<JarvisRemediationRecord>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, event_id, action_type, risk_level, autonomy_mode, status, target_id,
                    parameters_json, explanation, recovery_backup_id, validation_report_json,
                    approved_by, created_at, executed_at, completed_at
             FROM jarvis_remediations WHERE id = ?1",
            params![id],
            |row| {
                Ok(JarvisRemediationRecord {
                    id: row.get(0)?,
                    event_id: row.get(1)?,
                    action_type: row.get(2)?,
                    risk_level: row.get(3)?,
                    autonomy_mode: row.get(4)?,
                    status: row.get(5)?,
                    target_id: row.get(6)?,
                    parameters_json: row.get(7)?,
                    explanation: row.get(8)?,
                    recovery_backup_id: row.get(9)?,
                    validation_report_json: row.get(10)?,
                    approved_by: row.get(11)?,
                    created_at: row.get(12)?,
                    executed_at: row.get(13)?,
                    completed_at: row.get(14)?,
                })
            },
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn list_jarvis_remediations(
        &self,
        limit: usize,
    ) -> Result<Vec<JarvisRemediationRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, event_id, action_type, risk_level, autonomy_mode, status, target_id,
                    parameters_json, explanation, recovery_backup_id, validation_report_json,
                    approved_by, created_at, executed_at, completed_at
             FROM jarvis_remediations ORDER BY created_at DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], |row| {
            Ok(JarvisRemediationRecord {
                id: row.get(0)?,
                event_id: row.get(1)?,
                action_type: row.get(2)?,
                risk_level: row.get(3)?,
                autonomy_mode: row.get(4)?,
                status: row.get(5)?,
                target_id: row.get(6)?,
                parameters_json: row.get(7)?,
                explanation: row.get(8)?,
                recovery_backup_id: row.get(9)?,
                validation_report_json: row.get(10)?,
                approved_by: row.get(11)?,
                created_at: row.get(12)?,
                executed_at: row.get(13)?,
                completed_at: row.get(14)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn record_jarvis_audit(
        &self,
        actor: &str,
        action: &str,
        target: Option<&str>,
        outcome: &str,
        details_json: &str,
    ) -> Result<(), DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let id = format!("jaudit_{}", generate_random_hex(6));
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO jarvis_audit_log (id, actor, action, target, outcome, details_json, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![id, actor, action, target, outcome, details_json, now],
        )?;
        Ok(())
    }

    pub fn prune_expired_sessions(&self) -> Result<usize, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        let n = conn.execute("DELETE FROM sessions WHERE expires_at <= ?1", params![now])?;
        Ok(n)
    }

    pub fn list_jarvis_audit(&self, limit: usize) -> Result<Vec<JarvisAuditRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, actor, action, target, outcome, details_json, created_at
             FROM jarvis_audit_log ORDER BY created_at DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], |row| {
            Ok(JarvisAuditRecord {
                id: row.get(0)?,
                actor: row.get(1)?,
                action: row.get(2)?,
                target: row.get(3)?,
                outcome: row.get(4)?,
                details_json: row.get(5)?,
                created_at: row.get(6)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }
}

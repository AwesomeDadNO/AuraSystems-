use crate::models::ChatCitation;
use crate::security_ai::wrap_untrusted_data;
use aura_backup::BackupManager;
use aura_db::Database;
use aura_guard::collect_guard_status;
use std::path::Path;

pub struct KnowledgeRetriever;

impl KnowledgeRetriever {
    /// Collects live, sanitized server state and matching local documentation excerpts
    /// for grounded local Jarvis reasoning. Never includes passwords, session tokens,
    /// HA tokens, Tailscale keys, or private cryptographic keys.
    pub fn gather_citations(
        db: &Database,
        backups: &BackupManager,
        docs_dir: Option<&Path>,
        db_path: Option<&str>,
        key_file_path: Option<&Path>,
        https_port: u16,
        query: &str,
    ) -> Vec<ChatCitation> {
        let mut citations = Vec::new();
        let q_lower = query.to_ascii_lowercase();

        // 1. AuraGuard security findings & TLS status
        let guard = collect_guard_status(db, db_path, key_file_path, https_port, true);
        let findings_summary = if guard.vulnerabilities.is_empty() {
            "No active AuraGuard vulnerabilities.".to_string()
        } else {
            guard
                .vulnerabilities
                .iter()
                .take(5)
                .map(|f| format!("[{}] {}: {}", f.severity, f.component, f.title))
                .collect::<Vec<_>>()
                .join("; ")
        };
        citations.push(ChatCitation {
            source: "auraguard.status".to_string(),
            excerpt: format!(
                "Active: {}, SPKI pin present: {}, failed_auth_last_hour: {}, vulnerabilities ({}): {}",
                guard.active,
                guard.server_spki_pin.is_some(),
                guard.failed_auth_last_hour,
                guard.vulnerabilities.len(),
                findings_summary
            ),
        });

        // 2. Trusted Devices (sanitized — names wrapped as untrusted data)
        if let Ok(devices) = db.list_trusted_devices() {
            let active: Vec<String> = devices
                .iter()
                .filter(|d| !d.revoked)
                .map(|d| {
                    format!(
                        "{} (id={}, platform={}, last_seen={})",
                        wrap_untrusted_data(&d.name),
                        d.id,
                        wrap_untrusted_data(&d.platform),
                        d.last_seen
                    )
                })
                .collect();
            let revoked_count = devices.iter().filter(|d| d.revoked).count();
            citations.push(ChatCitation {
                source: "aura_db.paired_devices".to_string(),
                excerpt: format!(
                    "{} active trusted devices, {} revoked. Active: {}",
                    active.len(),
                    revoked_count,
                    if active.is_empty() {
                        "none".to_string()
                    } else {
                        active.join(", ")
                    }
                ),
            });
        }

        // 3. Encrypted Backups
        let backup_report = backups.status_report(db);
        citations.push(ChatCitation {
            source: "aura_backup.status".to_string(),
            excerpt: format!(
                "Status: {}, verified snapshots: {}, last backup: {}, cipher: {}",
                backup_report.status,
                backup_report.snapshot_count,
                backup_report.last_backup,
                backup_report.encryption_cipher
            ),
        });

        // 4. SmartHub summary (never exposes HA token!)
        if let Ok(sh_cfg) = db.get_smarthub_config() {
            let entities = db.list_smarthub_entities().unwrap_or_default();
            let sensitive = entities.iter().filter(|e| e.is_security_sensitive).count();
            let unavailable = entities.iter().filter(|e| !e.available).count();
            citations.push(ChatCitation {
                source: "aura_smarthub.status".to_string(),
                excerpt: format!(
                    "Enabled: {}, connection_state: {}, entities: {}, security_sensitive: {}, unavailable: {}, matter_via_ha: {} ({} entities)",
                    sh_cfg.enabled,
                    sh_cfg.connection_state,
                    entities.len(),
                    sensitive,
                    unavailable,
                    sh_cfg.matter_via_ha_detected,
                    sh_cfg.matter_entity_count
                ),
            });
        }

        // 5. Jarvis security events & updates
        if let Ok(events) = db.list_jarvis_security_events(10) {
            let open: Vec<String> = events
                .iter()
                .filter(|e| e.status == "open")
                .take(4)
                .map(|e| {
                    format!(
                        "[{}] {} (score={:.2})",
                        e.severity, e.title, e.anomaly_score
                    )
                })
                .collect();
            citations.push(ChatCitation {
                source: "aura_jarvis.events".to_string(),
                excerpt: if open.is_empty() {
                    "No open Jarvis anomaly events.".to_string()
                } else {
                    format!("Open events: {}", open.join("; "))
                },
            });
        }

        if let Ok(updates) = db.list_system_update_records() {
            let latest = updates
                .first()
                .map(|u| {
                    format!(
                        "v{} ({}, sig_valid={})",
                        u.version, u.status, u.manifest_signature_valid
                    )
                })
                .unwrap_or_else(|| "no staged updates".to_string());
            citations.push(ChatCitation {
                source: "aura_updates.history".to_string(),
                excerpt: format!("Latest update record: {}", latest),
            });
        }

        // 6. Local documentation search
        if let Some(dir) = docs_dir {
            if let Ok(entries) = std::fs::read_dir(dir) {
                let query_terms: Vec<&str> = q_lower
                    .split(|c: char| !c.is_alphanumeric())
                    .filter(|t| t.len() >= 3)
                    .collect();
                let mut best: Vec<(usize, String, String)> = Vec::new();
                for entry in entries.flatten() {
                    let path = entry.path();
                    if path.extension().and_then(|s| s.to_str()) != Some("md") {
                        continue;
                    }
                    if let Ok(content) = std::fs::read_to_string(&path) {
                        for chunk in content.split("\n## ") {
                            let c_lower = chunk.to_ascii_lowercase();
                            let score =
                                query_terms.iter().filter(|t| c_lower.contains(**t)).count();
                            if score > 0 {
                                let name = path
                                    .file_name()
                                    .and_then(|s| s.to_str())
                                    .unwrap_or("doc.md")
                                    .to_string();
                                let excerpt: String =
                                    chunk.lines().take(4).collect::<Vec<_>>().join(" ");
                                best.push((score, format!("docs/{}", name), excerpt));
                            }
                        }
                    }
                }
                best.sort_by_key(|a| std::cmp::Reverse(a.0));
                for (_, src, excerpt) in best.into_iter().take(2) {
                    citations.push(ChatCitation {
                        source: src,
                        excerpt,
                    });
                }
            }
        }

        citations
    }
}

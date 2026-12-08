use aura_db::{generate_random_hex, sha256_hex, BackupRecord, Database, DbError};
use aura_guard::{aes_256_gcm_open, aes_256_gcm_seal, GuardError, LocalSecretVault};
use flate2::{read::GzDecoder, write::GzEncoder, Compression};
use serde::{Deserialize, Serialize};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use thiserror::Error;
use zeroize::Zeroize;

const BACKUP_MAGIC: &[u8; 8] = b"AURABAK1";
pub const BACKUP_FORMAT_VERSION: u32 = 1;

#[derive(Error, Debug)]
pub enum BackupError {
    #[error("Database error: {0}")]
    Db(#[from] DbError),
    #[error("Cryptographic error: {0}")]
    Crypto(#[from] GuardError),
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),
    #[error("Invalid backup format: {0}")]
    InvalidFormat(String),
    #[error("Backup integrity or decryption check failed")]
    IntegrityVerificationFailed,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct BackupManifest {
    pub format_version: u32,
    pub server_id: String,
    pub server_name: String,
    pub schema_version: i64,
    pub created_at: i64,
    pub created_at_rfc3339: String,
    pub reason: String,
    pub uncompressed_sqlite_bytes: u64,
    pub compressed_sha256: String,
    pub encrypted: bool,
    pub cipher: String,
    pub recovery_note: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct BackupArtifactSummary {
    pub id: String,
    pub filename: String,
    pub size_bytes: u64,
    pub sha256: String,
    pub encrypted: bool,
    pub format_version: u32,
    pub reason: String,
    pub created_at: String,
    pub verified: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct BackupStatusReport {
    pub last_backup: String,
    pub snapshot_count: usize,
    pub total_size_bytes: u64,
    pub status: String,
    pub encryption_cipher: String,
    pub retention_limit: usize,
    pub backup_directory: String,
    pub snapshots: Vec<BackupArtifactSummary>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct RestorePreview {
    pub filename: String,
    pub manifest: BackupManifest,
    pub artifact_sha256: String,
    pub integrity_verified: bool,
    pub schema_compatible: bool,
}

#[derive(Clone)]
pub struct BackupManager {
    backup_dir: PathBuf,
    vault: LocalSecretVault,
}

impl BackupManager {
    pub fn new(backup_dir: PathBuf, vault: LocalSecretVault) -> Self {
        Self { backup_dir, vault }
    }

    pub fn backup_dir(&self) -> &Path {
        &self.backup_dir
    }

    fn derive_backup_key(&self) -> Result<[u8; 32], BackupError> {
        Ok(self.vault.derive_subkey("auraserver-encrypted-backup-v1")?)
    }

    /// Creates a consistent SQLite snapshot using the SQLite Online Backup API, compresses it,
    /// encrypts it with AES-256-GCM (authenticating the manifest as AAD), atomically finalizes the
    /// `.aurabak` artifact, verifies decryption & integrity, and enforces retention limits.
    pub fn create_encrypted_backup(
        &self,
        db: &Database,
        reason: &str,
    ) -> Result<BackupArtifactSummary, BackupError> {
        fs::create_dir_all(&self.backup_dir)?;

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if let Ok(meta) = fs::metadata(&self.backup_dir) {
                let mut perms = meta.permissions();
                perms.set_mode(0o700);
                let _ = fs::set_permissions(&self.backup_dir, perms);
            }
        }

        let now = time::OffsetDateTime::now_utc();
        let now_unix = now.unix_timestamp();
        let now_rfc3339 = now
            .format(&time::format_description::well_known::Rfc3339)
            .unwrap_or_else(|_| now_unix.to_string());

        let cfg = db.get_server_config()?;
        let schema_version = db.schema_version()?;
        let short_rand = generate_random_hex(4);
        let filename = format!("aura-backup-{}-{}.aurabak", now_unix, short_rand);
        let temp_sqlite = self
            .backup_dir
            .join(format!(".staging-{}-{}.sqlite", now_unix, short_rand));
        let temp_artifact = self.backup_dir.join(format!(".{}.tmp", filename));
        let final_artifact = self.backup_dir.join(&filename);

        // 1. Consistent SQLite Online Backup (handles active transactions and WAL cleanly)
        let snapshot_res = db.backup_to_file(&temp_sqlite);
        if let Err(e) = snapshot_res {
            let _ = fs::remove_file(&temp_sqlite);
            return Err(BackupError::Db(e));
        }

        let raw_sqlite = match fs::read(&temp_sqlite) {
            Ok(bytes) => {
                let _ = fs::remove_file(&temp_sqlite);
                bytes
            }
            Err(e) => {
                let _ = fs::remove_file(&temp_sqlite);
                return Err(BackupError::Io(e));
            }
        };

        // 2. Gzip compress SQLite snapshot
        let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
        encoder.write_all(&raw_sqlite)?;
        let compressed = encoder.finish()?;
        let compressed_sha256 = sha256_hex(&compressed);

        // 3. Construct manifest (authenticated as AEAD AAD)
        let manifest = BackupManifest {
            format_version: BACKUP_FORMAT_VERSION,
            server_id: cfg.server_id.clone(),
            server_name: cfg.server_name.clone(),
            schema_version,
            created_at: now_unix,
            created_at_rfc3339: now_rfc3339.clone(),
            reason: reason.to_string(),
            uncompressed_sqlite_bytes: raw_sqlite.len() as u64,
            compressed_sha256,
            encrypted: true,
            cipher: "AES-256-GCM".to_string(),
            recovery_note: "Requires AuraGuard master key from local secret vault to decrypt."
                .to_string(),
        };
        let manifest_bytes =
            serde_json::to_vec(&manifest).map_err(|e| BackupError::InvalidFormat(e.to_string()))?;

        // 4. Encrypt compressed database with AES-256-GCM
        let mut key = self.derive_backup_key()?;
        let sealed_res = aes_256_gcm_seal(&key, &compressed, &manifest_bytes);
        key.zeroize();
        let sealed = sealed_res?;

        // 5. Write container atomically: MAGIC (8) || manifest_len_be (4) || manifest || sealed
        {
            let mut f = File::create(&temp_artifact)?;
            f.write_all(BACKUP_MAGIC)?;
            f.write_all(&(manifest_bytes.len() as u32).to_be_bytes())?;
            f.write_all(&manifest_bytes)?;
            f.write_all(&sealed)?;
            f.sync_all()?;
        }

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if let Ok(meta) = fs::metadata(&temp_artifact) {
                let mut perms = meta.permissions();
                perms.set_mode(0o600);
                let _ = fs::set_permissions(&temp_artifact, perms);
            }
        }

        // 6. Verify completed artifact BEFORE reporting success or finalizing!
        let (verified_manifest, decrypted_compressed, artifact_sha256, artifact_size) =
            match self.read_and_decrypt_artifact(&temp_artifact) {
                Ok(v) => v,
                Err(e) => {
                    let _ = fs::remove_file(&temp_artifact);
                    return Err(e);
                }
            };
        if sha256_hex(&decrypted_compressed) != verified_manifest.compressed_sha256 {
            let _ = fs::remove_file(&temp_artifact);
            return Err(BackupError::IntegrityVerificationFailed);
        }

        fs::rename(&temp_artifact, &final_artifact)?;

        let rec = BackupRecord {
            id: format!("bak_{}", short_rand),
            filename: filename.clone(),
            size_bytes: artifact_size,
            sha256: artifact_sha256.clone(),
            encrypted: true,
            format_version: BACKUP_FORMAT_VERSION,
            reason: reason.to_string(),
            status: "verified_encrypted".to_string(),
            created_at: now_unix,
        };
        db.record_backup(&rec)?;
        let _ = db.record_guard_event(
            "INFO",
            "backup_completed",
            &format!(
                "Verified AES-256-GCM encrypted backup '{}' created ({} bytes).",
                filename, artifact_size
            ),
        );

        let _ = self.enforce_retention(db, cfg.backup_retention_count);

        Ok(BackupArtifactSummary {
            id: rec.id,
            filename,
            size_bytes: artifact_size,
            sha256: artifact_sha256,
            encrypted: true,
            format_version: BACKUP_FORMAT_VERSION,
            reason: reason.to_string(),
            created_at: now_rfc3339,
            verified: true,
        })
    }

    fn read_and_decrypt_artifact(
        &self,
        artifact_path: &Path,
    ) -> Result<(BackupManifest, Vec<u8>, String, u64), BackupError> {
        let raw = fs::read(artifact_path)?;
        let size = raw.len() as u64;
        if raw.len() < 12 + 28 || &raw[..8] != BACKUP_MAGIC {
            return Err(BackupError::InvalidFormat(
                "Missing AURABAK1 encrypted container header".to_string(),
            ));
        }
        let artifact_sha256 = sha256_hex(&raw);
        let manifest_len = u32::from_be_bytes([raw[8], raw[9], raw[10], raw[11]]) as usize;
        if manifest_len == 0 || manifest_len > 256 * 1024 || 12 + manifest_len >= raw.len() {
            return Err(BackupError::InvalidFormat(
                "Invalid manifest length".to_string(),
            ));
        }
        let manifest_bytes = &raw[12..12 + manifest_len];
        let sealed = &raw[12 + manifest_len..];

        let manifest: BackupManifest = serde_json::from_slice(manifest_bytes)
            .map_err(|e| BackupError::InvalidFormat(format!("Invalid manifest JSON: {}", e)))?;
        if manifest.format_version != BACKUP_FORMAT_VERSION || !manifest.encrypted {
            return Err(BackupError::InvalidFormat(
                "Unsupported backup format version".to_string(),
            ));
        }

        let mut key = self.derive_backup_key()?;
        let decrypted_res = aes_256_gcm_open(&key, sealed, manifest_bytes);
        key.zeroize();
        let compressed = decrypted_res.map_err(|_| BackupError::IntegrityVerificationFailed)?;

        if sha256_hex(&compressed) != manifest.compressed_sha256 {
            return Err(BackupError::IntegrityVerificationFailed);
        }

        Ok((manifest, compressed, artifact_sha256, size))
    }

    fn resolve_safe_backup_path(&self, filename: &str) -> Result<PathBuf, BackupError> {
        let clean = filename.trim();
        if clean.is_empty()
            || clean.contains('/')
            || clean.contains('\\')
            || clean.contains("..")
            || !clean.ends_with(".aurabak")
        {
            return Err(BackupError::InvalidFormat(
                "Invalid backup filename".to_string(),
            ));
        }
        let candidate = self.backup_dir.join(clean);
        if !candidate.exists() || !candidate.is_file() {
            return Err(BackupError::InvalidFormat(
                "Backup artifact not found".to_string(),
            ));
        }
        Ok(candidate)
    }

    pub fn preview_restore(
        &self,
        db: &Database,
        filename: &str,
    ) -> Result<RestorePreview, BackupError> {
        let path = self.resolve_safe_backup_path(filename)?;
        let (manifest, compressed, artifact_sha256, _) = self.read_and_decrypt_artifact(&path)?;

        // Decompress in memory to confirm valid Gzip stream
        let mut decoder = GzDecoder::new(&compressed[..]);
        let mut sqlite_bytes = Vec::new();
        decoder
            .read_to_end(&mut sqlite_bytes)
            .map_err(|_| BackupError::IntegrityVerificationFailed)?;
        if sqlite_bytes.len() as u64 != manifest.uncompressed_sqlite_bytes {
            return Err(BackupError::IntegrityVerificationFailed);
        }

        let current_schema = db.schema_version()?;
        let schema_compatible = manifest.schema_version <= current_schema;

        Ok(RestorePreview {
            filename: filename.to_string(),
            manifest,
            artifact_sha256,
            integrity_verified: true,
            schema_compatible,
        })
    }

    /// Validates, decrypts, creates a pre-restore safety backup, and restores the SQLite state
    /// while preserving device revocations and purging expired sessions.
    pub fn restore_backup(
        &self,
        db: &Database,
        filename: &str,
    ) -> Result<RestorePreview, BackupError> {
        let path = self.resolve_safe_backup_path(filename)?;
        let (manifest, compressed, artifact_sha256, _) = self.read_and_decrypt_artifact(&path)?;

        let current_schema = db.schema_version()?;
        if manifest.schema_version > current_schema {
            return Err(BackupError::InvalidFormat(format!(
                "Backup schema version {} is newer than server schema version {}",
                manifest.schema_version, current_schema
            )));
        }

        let mut decoder = GzDecoder::new(&compressed[..]);
        let mut sqlite_bytes = Vec::new();
        decoder
            .read_to_end(&mut sqlite_bytes)
            .map_err(|_| BackupError::IntegrityVerificationFailed)?;
        if sqlite_bytes.len() as u64 != manifest.uncompressed_sqlite_bytes {
            return Err(BackupError::IntegrityVerificationFailed);
        }

        // Mandatory pre-restore safety backup!
        let _safety = self.create_encrypted_backup(db, "Pre-Restore Safety Backup")?;

        let staged_path = self
            .backup_dir
            .join(format!(".restore-staged-{}.sqlite", generate_random_hex(6)));
        fs::write(&staged_path, &sqlite_bytes)?;

        let restore_res = db.restore_from_sqlite_file(&staged_path);
        let _ = fs::remove_file(&staged_path);
        restore_res?;

        let _ = db.record_guard_event(
            "WARN",
            "backup_restored",
            &format!(
                "Administrator restored verified encrypted backup '{}'.",
                filename
            ),
        );

        Ok(RestorePreview {
            filename: filename.to_string(),
            manifest,
            artifact_sha256,
            integrity_verified: true,
            schema_compatible: true,
        })
    }

    pub fn enforce_retention(
        &self,
        db: &Database,
        keep_count: usize,
    ) -> Result<usize, BackupError> {
        let keep = keep_count.max(1);
        let records = db.list_backup_records()?;
        let mut pruned = 0usize;
        if records.len() > keep {
            for old in &records[keep..] {
                // Keep pre-restore safety backups unless over 2x retention
                if old.reason == "Pre-Restore Safety Backup" && records.len() <= keep + 2 {
                    continue;
                }
                let p = self.backup_dir.join(&old.filename);
                if p.exists() {
                    let _ = fs::remove_file(&p);
                }
                let _ = db.delete_backup_record(&old.filename);
                pruned += 1;
            }
        }
        Ok(pruned)
    }

    pub fn status_report(&self, db: &Database) -> BackupStatusReport {
        if !self.backup_dir.exists() {
            let _ = fs::create_dir_all(&self.backup_dir);
        }
        let retention_limit = db
            .get_server_config()
            .map(|c| c.backup_retention_count)
            .unwrap_or(10);

        let mut snapshots = Vec::new();
        let mut total_size_bytes = 0u64;

        if let Ok(records) = db.list_backup_records() {
            for r in records {
                let full_path = self.backup_dir.join(&r.filename);
                if full_path.is_file() {
                    let verified = self.read_and_decrypt_artifact(&full_path).is_ok();
                    total_size_bytes += r.size_bytes;
                    let created_at = time::OffsetDateTime::from_unix_timestamp(r.created_at)
                        .ok()
                        .and_then(|t| {
                            t.format(&time::format_description::well_known::Rfc3339)
                                .ok()
                        })
                        .unwrap_or_else(|| r.created_at.to_string());
                    snapshots.push(BackupArtifactSummary {
                        id: r.id,
                        filename: r.filename,
                        size_bytes: r.size_bytes,
                        sha256: r.sha256,
                        encrypted: r.encrypted && verified,
                        format_version: r.format_version,
                        reason: r.reason,
                        created_at,
                        verified,
                    });
                }
            }
        }

        let last_backup = snapshots
            .first()
            .map(|s| s.created_at.clone())
            .unwrap_or_else(|| "No verified backups created yet".to_string());

        let status = if snapshots.is_empty() {
            "Ready (No Encrypted Backups Created Yet)".to_string()
        } else if snapshots.iter().all(|s| s.verified) {
            "Operational — AES-256-GCM Verified Local Backups".to_string()
        } else {
            "Degraded — One or More Backup Artifacts Failed Integrity Check".to_string()
        };

        BackupStatusReport {
            last_backup,
            snapshot_count: snapshots.len(),
            total_size_bytes,
            status,
            encryption_cipher: "AES-256-GCM (HKDF-SHA256)".to_string(),
            retention_limit,
            backup_directory: self.backup_dir.to_string_lossy().to_string(),
            snapshots,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aura_db::FavoriteRecord;

    #[test]
    fn test_genuine_encrypted_backup_tamper_rejection_and_safe_restore() {
        let tmp = tempfile::tempdir().expect("tmp");
        let db_path = tmp.path().join("aura.sqlite");
        let bak_dir = tmp.path().join("backups");
        let db = Database::open(&db_path).expect("open db");
        let vault = LocalSecretVault::ephemeral_for_tests();
        let mgr = BackupManager::new(bak_dir.clone(), vault);

        db.complete_initial_setup(
            "admin",
            "StrongPassword123!",
            Some("AuraHub"),
            None,
            None,
            false,
            None,
            None,
            true,
            None,
            3600,
        )
        .expect("setup");

        // Pair a device BEFORE backup
        let (code, _) = db.issue_pairing_code(None, "p_admin", 300).expect("code");
        let (dev_token, dev) = db
            .claim_pairing_code_atomic(
                &code,
                Some("tablet-1"),
                "iPad Pro",
                "IOS",
                "TABLET",
                "192.168.1.33",
                None,
                None,
                "[]",
                "ip:192.168.1.33",
            )
            .expect("claim");

        db.upsert_favorite(
            &FavoriteRecord {
                profile_id: "p_admin".to_string(),
                entity_type: "track".to_string(),
                entity_id: "trk-100".to_string(),
                title: Some("Indigo Skies".to_string()),
                artist: Some("Yugen".to_string()),
                liked: true,
                revision: 1,
                updated_at: 1000,
            },
            None,
        )
        .expect("fav");

        let summary = mgr
            .create_encrypted_backup(&db, "Unit Test Snapshot")
            .expect("backup succeeds");
        assert!(summary.encrypted);
        assert!(summary.verified);

        // Verify ciphertext on disk does NOT expose plaintext strings like "Indigo Skies"
        let raw_bytes = fs::read(bak_dir.join(&summary.filename)).expect("read bak");
        assert_eq!(&raw_bytes[..8], b"AURABAK1");
        let raw_lossy = String::from_utf8_lossy(&raw_bytes);
        assert!(!raw_lossy.contains("Indigo Skies"));

        // Corrupting 1 byte of ciphertext MUST fail closed
        let mut corrupted = raw_bytes.clone();
        let last_idx = corrupted.len() - 5;
        corrupted[last_idx] ^= 0xFF;
        let corrupt_file = bak_dir.join("corrupted.aurabak");
        fs::write(&corrupt_file, corrupted).expect("write corrupt");
        assert!(matches!(
            mgr.preview_restore(&db, "corrupted.aurabak"),
            Err(BackupError::IntegrityVerificationFailed)
        ));

        // Now revoke `tablet-1` and delete favorite AFTER backup, then restore:
        // Favorite should come back, while revoked `tablet-1` MUST STAY REVOKED!
        db.revoke_paired_device(&dev.id)
            .expect("revoke after backup");
        db.upsert_favorite(
            &FavoriteRecord {
                profile_id: "p_admin".to_string(),
                entity_type: "track".to_string(),
                entity_id: "trk-100".to_string(),
                title: Some("Indigo Skies".to_string()),
                artist: Some("Yugen".to_string()),
                liked: false,
                revision: 2,
                updated_at: 2000,
            },
            None,
        )
        .expect("unlike");

        mgr.restore_backup(&db, &summary.filename)
            .expect("restore succeeds");

        let favs = db.list_favorites("p_admin", false).expect("favs");
        assert_eq!(favs.len(), 1);
        assert_eq!(favs[0].entity_id, "trk-100");

        // Security invariant: restoring old backup MUST NOT resurrect revoked device token!
        assert!(db.authenticate_device_token(&dev_token).is_err());
        assert!(db.get_trusted_device(&dev.id).expect("dev").revoked);
    }
}

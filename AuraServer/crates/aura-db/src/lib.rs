pub mod jarvis_store;
pub mod migrations;
pub mod models;
pub mod smarthub_store;
pub mod updates_store;

pub use models::*;

use argon2::{
    password_hash::{
        rand_core::OsRng as ArgonOsRng, PasswordHash, PasswordHasher, PasswordVerifier, SaltString,
    },
    Argon2,
};
use rand::RngCore;
use ring::digest;
use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use subtle::ConstantTimeEq;

#[derive(Clone)]
pub struct Database {
    conn: Arc<Mutex<Connection>>,
    db_path: Option<PathBuf>,
}

pub fn sha256_hex(input: &[u8]) -> String {
    let d = digest::digest(&digest::SHA256, input);
    hex::encode(d.as_ref())
}

pub fn generate_random_hex(byte_len: usize) -> String {
    let mut buf = vec![0u8; byte_len];
    rand::rngs::OsRng.fill_bytes(&mut buf);
    hex::encode(buf)
}

pub fn generate_six_digit_code() -> String {
    let mut bytes = [0u8; 4];
    loop {
        rand::rngs::OsRng.fill_bytes(&mut bytes);
        let raw = u32::from_be_bytes(bytes) & 0x7FFF_FFFF;
        // Rejection sampling to avoid modulo bias over 900_000
        let limit = (0x7FFF_FFFF / 900_000) * 900_000;
        if raw < limit {
            return format!("{:06}", 100_000 + (raw % 900_000));
        }
    }
}

fn hash_pairing_code(code: &str) -> String {
    let mut msg = b"auraserver-pairing-code-v1:".to_vec();
    msg.extend_from_slice(code.trim().as_bytes());
    sha256_hex(&msg)
}

fn constant_time_str_eq(a: &str, b: &str) -> bool {
    a.as_bytes().ct_eq(b.as_bytes()).into()
}

fn unix_now() -> i64 {
    time::OffsetDateTime::now_utc().unix_timestamp()
}

fn unix_now_ms() -> i64 {
    (time::OffsetDateTime::now_utc().unix_timestamp_nanos() / 1_000_000) as i64
}

impl Database {
    pub fn open<P: AsRef<Path>>(path: P) -> Result<Self, DbError> {
        let p = path.as_ref().to_path_buf();
        if let Some(parent) = p.parent() {
            if !parent.as_os_str().is_empty() && !parent.exists() {
                let _ = std::fs::create_dir_all(parent);
            }
        }
        let mut conn = Connection::open(&p)?;
        Self::configure_connection(&conn, true)?;
        migrations::run_migrations(&mut conn, Some(&p))?;

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if let Ok(meta) = std::fs::metadata(&p) {
                let mut perms = meta.permissions();
                perms.set_mode(0o600);
                let _ = std::fs::set_permissions(&p, perms);
            }
        }

        Ok(Database {
            conn: Arc::new(Mutex::new(conn)),
            db_path: Some(p),
        })
    }

    pub fn memory() -> Result<Self, DbError> {
        let mut conn = Connection::open_in_memory()?;
        Self::configure_connection(&conn, false)?;
        migrations::run_migrations(&mut conn, None)?;
        Ok(Database {
            conn: Arc::new(Mutex::new(conn)),
            db_path: None,
        })
    }

    pub fn path(&self) -> Option<&Path> {
        self.db_path.as_deref()
    }

    fn configure_connection(conn: &Connection, is_file: bool) -> Result<(), DbError> {
        conn.busy_timeout(std::time::Duration::from_millis(5000))?;
        conn.execute_batch("PRAGMA foreign_keys = ON; PRAGMA synchronous = NORMAL;")?;
        if is_file {
            // Best-effort WAL mode for local file-backed databases
            let _ = conn.pragma_update(None, "journal_mode", "WAL");
        }
        Ok(())
    }

    fn lock_conn(&self) -> Result<MutexGuard<'_, Connection>, DbError> {
        self.conn
            .lock()
            .map_err(|_| DbError::Migration("Database mutex poisoned".to_string()))
    }

    pub fn schema_version(&self) -> Result<i64, DbError> {
        let conn = self.lock_conn()?;
        let v: i64 = conn.query_row(
            "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
            [],
            |r| r.get(0),
        )?;
        Ok(v)
    }

    pub fn integrity_check(&self) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let res: String = conn.query_row("PRAGMA quick_check", [], |r| r.get(0))?;
        Ok(res.eq_ignore_ascii_case("ok"))
    }

    pub fn backup_to_file<P: AsRef<Path>>(&self, dest: P) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        let mut dst = Connection::open(dest)?;
        let backup = rusqlite::backup::Backup::new(&conn, &mut dst)?;
        backup.run_to_completion(200, std::time::Duration::from_millis(5), None)?;
        Ok(())
    }

    pub fn restore_from_sqlite_file<P: AsRef<Path>>(&self, src_path: P) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        // Capture currently revoked devices before restore so old backups cannot reactivate revoked devices
        let revoked_ids: Vec<String> = {
            let mut stmt = conn.prepare("SELECT id FROM paired_devices WHERE revoked = 1")?;
            let rows = stmt.query_map([], |r| r.get(0))?;
            rows.collect::<Result<Vec<String>, _>>()?
        };

        let src_conn = Connection::open(src_path.as_ref())?;
        let check: String = src_conn.query_row("PRAGMA integrity_check", [], |r| r.get(0))?;
        if !check.eq_ignore_ascii_case("ok") {
            return Err(DbError::Migration(format!(
                "Source backup failed SQLite integrity check: {}",
                check
            )));
        }

        {
            let backup = rusqlite::backup::Backup::new(&src_conn, &mut conn)?;
            backup.run_to_completion(200, std::time::Duration::from_millis(5), None)?;
        }

        migrations::run_migrations(&mut conn, None)?;

        // Re-apply device revocations and purge expired sessions so restore never resurrects revoked/expired auth
        let now = unix_now();
        conn.execute(
            "DELETE FROM sessions WHERE expires_at <= ?1 OR revoked = 1",
            params![now],
        )?;
        for dev_id in revoked_ids {
            conn.execute(
                "UPDATE paired_devices SET revoked = 1, token_hash = '', revoked_at = COALESCE(revoked_at, ?1) WHERE id = ?2",
                params![now, dev_id],
            )?;
        }
        Ok(())
    }

    // -------------------------------------------------------------------------
    // Server Configuration & Bootstrap Token
    // -------------------------------------------------------------------------
    pub fn ensure_bootstrap_token(&self) -> Result<Option<String>, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let (setup_done, existing_hash): (i32, Option<String>) = tx.query_row(
            "SELECT setup_completed, bootstrap_token_hash FROM server_config WHERE id = 1",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )?;
        let user_count: i64 = tx.query_row("SELECT COUNT(*) FROM users", [], |r| r.get(0))?;
        if setup_done != 0 || user_count > 0 {
            return Ok(None);
        }
        if existing_hash
            .as_deref()
            .map(|s| !s.is_empty())
            .unwrap_or(false)
        {
            return Ok(None);
        }
        let token = format!("boot_{}", generate_random_hex(24));
        let token_hash = sha256_hex(token.as_bytes());
        tx.execute(
            "UPDATE server_config SET bootstrap_token_hash = ?1 WHERE id = 1",
            params![token_hash],
        )?;
        tx.commit()?;
        Ok(Some(token))
    }

    pub fn verify_bootstrap_token(&self, candidate: &str) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let stored: Option<String> = conn
            .query_row(
                "SELECT bootstrap_token_hash FROM server_config WHERE id = 1 AND setup_completed = 0",
                [],
                |r| r.get(0),
            )
            .optional()?
            .flatten();
        match stored {
            Some(expected) if !expected.is_empty() => {
                let candidate_hash = sha256_hex(candidate.trim().as_bytes());
                Ok(constant_time_str_eq(&candidate_hash, &expected))
            }
            _ => Ok(false),
        }
    }

    pub fn get_server_config(&self) -> Result<ServerConfigRecord, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT server_id, setup_completed, server_name, jarvis_enabled, musicbrainz_enabled, tmdb_enabled, tailscale_enabled, tailscale_api_key, tmdb_api_key, music_dir, video_dir, backup_retention_count
             FROM server_config WHERE id = 1",
            [],
            |row| {
                Ok(ServerConfigRecord {
                    server_id: row.get(0)?,
                    setup_completed: row.get::<_, i32>(1)? != 0,
                    server_name: row.get(2)?,
                    jarvis_enabled: row.get::<_, i32>(3)? != 0,
                    musicbrainz_enabled: row.get::<_, i32>(4)? != 0,
                    tmdb_enabled: row.get::<_, i32>(5)? != 0,
                    tailscale_enabled: row.get::<_, i32>(6)? != 0,
                    tailscale_api_key: row.get(7)?,
                    tmdb_api_key: row.get(8)?,
                    music_dir: row.get(9)?,
                    video_dir: row.get(10)?,
                    backup_retention_count: row.get::<_, i64>(11)?.max(1) as usize,
                })
            },
        )
        .map_err(DbError::from)
    }

    pub fn update_server_config(&self, config: &ServerConfigRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE server_config SET
                server_name = ?1,
                jarvis_enabled = ?2,
                musicbrainz_enabled = ?3,
                tmdb_enabled = ?4,
                tailscale_enabled = ?5,
                tailscale_api_key = ?6,
                tmdb_api_key = ?7,
                music_dir = ?8,
                video_dir = ?9,
                backup_retention_count = ?10
             WHERE id = 1",
            params![
                config.server_name,
                i32::from(config.jarvis_enabled),
                i32::from(config.musicbrainz_enabled),
                i32::from(config.tmdb_enabled),
                i32::from(config.tailscale_enabled),
                config.tailscale_api_key,
                config.tmdb_api_key,
                config.music_dir,
                config.video_dir,
                config.backup_retention_count as i64,
            ],
        )?;
        Ok(())
    }

    // -------------------------------------------------------------------------
    // Atomic Onboarding, Users, Roles & Sessions
    // -------------------------------------------------------------------------
    pub fn has_users(&self) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let count: i64 = conn.query_row("SELECT COUNT(*) FROM users", [], |r| r.get(0))?;
        Ok(count > 0)
    }

    pub fn is_setup_completed(&self) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let setup_flag: i32 = conn.query_row(
            "SELECT setup_completed FROM server_config WHERE id = 1",
            [],
            |r| r.get(0),
        )?;
        let users: i64 = conn.query_row("SELECT COUNT(*) FROM users", [], |r| r.get(0))?;
        Ok(setup_flag != 0 && users > 0)
    }

    fn hash_password(password: &str) -> Result<String, DbError> {
        let salt = SaltString::generate(&mut ArgonOsRng);
        Argon2::default()
            .hash_password(password.as_bytes(), &salt)
            .map(|h| h.to_string())
            .map_err(|e| DbError::PasswordHash(e.to_string()))
    }

    /// Atomic one-time initial onboarding. Rejects concurrent or repeated onboarding attempts.
    #[allow(clippy::too_many_arguments)]
    pub fn complete_initial_setup(
        &self,
        admin_username: &str,
        admin_password: &str,
        server_name: Option<&str>,
        music_dir: Option<&str>,
        video_dir: Option<&str>,
        jarvis_enabled: bool,
        tmdb_api_key: Option<&str>,
        tailscale_api_key: Option<&str>,
        is_local_request: bool,
        bootstrap_token: Option<&str>,
        session_ttl_secs: i64,
    ) -> Result<(User, Session), DbError> {
        let clean_user = admin_username.trim();
        if clean_user.is_empty() || admin_password.len() < 8 {
            return Err(DbError::InvalidCredentials);
        }
        // Hash password outside the SQLite write lock so CPU-intensive Argon2 doesn't stall DB readers
        let password_hash = Self::hash_password(admin_password)?;
        let raw_session_token = generate_random_hex(32); // 256 bits entropy
        let session_token_hash = sha256_hex(raw_session_token.as_bytes());

        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;

        let (setup_done, stored_boot_hash, current_name): (i32, Option<String>, String) = tx.query_row(
            "SELECT setup_completed, bootstrap_token_hash, server_name FROM server_config WHERE id = 1",
            [],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )?;
        let existing_users: i64 = tx.query_row("SELECT COUNT(*) FROM users", [], |r| r.get(0))?;

        if setup_done != 0 || existing_users > 0 {
            return Err(DbError::SetupAlreadyCompleted);
        }

        // Enforce local authorization OR valid bootstrap token
        if !is_local_request {
            let valid_boot = match (bootstrap_token, stored_boot_hash.as_deref()) {
                (Some(provided), Some(expected)) if !expected.is_empty() => {
                    let h = sha256_hex(provided.trim().as_bytes());
                    constant_time_str_eq(&h, expected)
                }
                _ => false,
            };
            if !valid_boot {
                return Err(DbError::InvalidBootstrapToken);
            }
        }

        let now = unix_now();
        let profile_id = "p_admin".to_string();
        tx.execute(
            "INSERT INTO users (username, password_hash, role, default_profile_id, created_at)
             VALUES (?1, ?2, 'admin', ?3, ?4)",
            params![clean_user, password_hash, profile_id, now],
        )?;
        let user_id = tx.last_insert_rowid();

        tx.execute(
            "INSERT INTO profiles (id, user_id, name, role, is_kids, updated_at)
             VALUES (?1, ?2, ?3, 'ADMIN', 0, ?4)
             ON CONFLICT(id) DO UPDATE SET user_id = excluded.user_id, name = excluded.name, role = 'ADMIN', updated_at = excluded.updated_at",
            params![profile_id, user_id, clean_user, now],
        )?;

        let final_server_name = server_name
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&current_name);
        let clean_music = music_dir
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let clean_video = video_dir
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let clean_tmdb = tmdb_api_key
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let clean_ts = tailscale_api_key
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);

        tx.execute(
            "UPDATE server_config SET
                setup_completed = 1,
                bootstrap_token_hash = NULL,
                server_name = ?1,
                jarvis_enabled = ?2,
                tmdb_enabled = ?3,
                tailscale_enabled = ?4,
                tmdb_api_key = ?5,
                tailscale_api_key = ?6,
                music_dir = ?7,
                video_dir = ?8
             WHERE id = 1",
            params![
                final_server_name,
                i32::from(jarvis_enabled),
                i32::from(clean_tmdb.is_some()),
                i32::from(clean_ts.is_some()),
                clean_tmdb,
                clean_ts,
                clean_music,
                clean_video,
            ],
        )?;

        if let Some(ref m_dir) = clean_music {
            tx.execute(
                "INSERT INTO media_libraries (id, name, kind, root_path, available, created_at)
                 VALUES ('lib-music-primary', 'Music', 'music', ?1, ?2, ?3)
                 ON CONFLICT(root_path) DO NOTHING",
                params![m_dir, i32::from(Path::new(m_dir).exists()), now],
            )?;
        }
        if let Some(ref v_dir) = clean_video {
            tx.execute(
                "INSERT INTO media_libraries (id, name, kind, root_path, available, created_at)
                 VALUES ('lib-video-primary', 'Videos', 'movies', ?1, ?2, ?3)
                 ON CONFLICT(root_path) DO NOTHING",
                params![v_dir, i32::from(Path::new(v_dir).exists()), now],
            )?;
        }

        let expires_at = now + session_ttl_secs;
        tx.execute(
            "INSERT INTO sessions (token_hash, user_id, profile_id, expires_at, created_at, revoked)
             VALUES (?1, ?2, ?3, ?4, ?5, 0)",
            params![session_token_hash, user_id, profile_id, expires_at, now],
        )?;

        tx.commit()?;

        let user = User {
            id: user_id,
            username: clean_user.to_string(),
            role: Role::Admin,
            default_profile_id: profile_id.clone(),
        };
        let session = Session {
            token: raw_session_token,
            user_id,
            username: clean_user.to_string(),
            role: Role::Admin,
            profile_id,
            expires_at,
        };
        Ok((user, session))
    }

    /// Creates a new user without ever overwriting an existing user's password.
    pub fn create_user_with_role(
        &self,
        username: &str,
        password: &str,
        role: Role,
    ) -> Result<User, DbError> {
        let clean = username.trim();
        if clean.is_empty() || password.len() < 8 {
            return Err(DbError::InvalidCredentials);
        }
        let password_hash = Self::hash_password(password)?;
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;

        let exists: i64 = tx.query_row(
            "SELECT COUNT(*) FROM users WHERE username = ?1",
            params![clean],
            |r| r.get(0),
        )?;
        if exists > 0 {
            return Err(DbError::UserAlreadyExists);
        }

        let now = unix_now();
        let profile_id = if role.is_admin()
            && !tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM profiles WHERE id = 'p_admin')",
                [],
                |r| r.get::<_, bool>(0),
            )? {
            "p_admin".to_string()
        } else {
            format!("p_{}", generate_random_hex(6))
        };

        tx.execute(
            "INSERT INTO users (username, password_hash, role, default_profile_id, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![clean, password_hash, role.as_str(), profile_id, now],
        )?;
        let id = tx.last_insert_rowid();

        let prof_role = if role.is_admin() { "ADMIN" } else { "MEMBER" };
        tx.execute(
            "INSERT INTO profiles (id, user_id, name, role, is_kids, updated_at)
             VALUES (?1, ?2, ?3, ?4, 0, ?5)
             ON CONFLICT(id) DO NOTHING",
            params![profile_id, id, clean, prof_role, now],
        )?;

        tx.commit()?;

        Ok(User {
            id,
            username: clean.to_string(),
            role,
            default_profile_id: profile_id,
        })
    }

    pub fn create_user(&self, username: &str, password: &str) -> Result<User, DbError> {
        let first = !self.has_users()?;
        let role = if first { Role::Admin } else { Role::User };
        self.create_user_with_role(username, password, role)
    }

    pub fn change_user_password(
        &self,
        user_id: i64,
        current_password: &str,
        new_password: &str,
    ) -> Result<(), DbError> {
        if new_password.len() < 8 {
            return Err(DbError::InvalidCredentials);
        }
        let new_hash = Self::hash_password(new_password)?;
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let stored_hash: String = tx
            .query_row(
                "SELECT password_hash FROM users WHERE id = ?1",
                params![user_id],
                |r| r.get(0),
            )
            .optional()?
            .ok_or(DbError::NotFound)?;

        let parsed =
            PasswordHash::new(&stored_hash).map_err(|e| DbError::PasswordHash(e.to_string()))?;
        Argon2::default()
            .verify_password(current_password.as_bytes(), &parsed)
            .map_err(|_| DbError::InvalidCredentials)?;

        tx.execute(
            "UPDATE users SET password_hash = ?1 WHERE id = ?2",
            params![new_hash, user_id],
        )?;
        // Revoke all other sessions on password change
        tx.execute(
            "UPDATE sessions SET revoked = 1 WHERE user_id = ?1",
            params![user_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn authenticate_user(&self, username: &str, password: &str) -> Result<User, DbError> {
        let conn = self.lock_conn()?;
        let row: Option<(i64, String, String, String)> = conn
            .query_row(
                "SELECT id, password_hash, role, default_profile_id FROM users WHERE username = ?1",
                params![username.trim()],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;

        if let Some((id, hash_str, role_str, default_profile_id)) = row {
            let parsed_hash =
                PasswordHash::new(&hash_str).map_err(|e| DbError::PasswordHash(e.to_string()))?;
            Argon2::default()
                .verify_password(password.as_bytes(), &parsed_hash)
                .map_err(|_| DbError::InvalidCredentials)?;

            Ok(User {
                id,
                username: username.trim().to_string(),
                role: Role::from_db(&role_str),
                default_profile_id,
            })
        } else {
            Err(DbError::InvalidCredentials)
        }
    }

    pub fn create_session(&self, user_id: i64, ttl_seconds: i64) -> Result<Session, DbError> {
        let token = generate_random_hex(32); // 256 bits entropy
        let token_hash = sha256_hex(token.as_bytes());
        let now = unix_now();
        let expires_at = now + ttl_seconds;

        let conn = self.lock_conn()?;
        let (username, role_str, profile_id): (String, String, String) = conn.query_row(
            "SELECT username, role, default_profile_id FROM users WHERE id = ?1",
            params![user_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )?;

        conn.execute(
            "INSERT INTO sessions (token_hash, user_id, profile_id, expires_at, created_at, revoked)
             VALUES (?1, ?2, ?3, ?4, ?5, 0)",
            params![token_hash, user_id, profile_id, expires_at, now],
        )?;

        Ok(Session {
            token,
            user_id,
            username,
            role: Role::from_db(&role_str),
            profile_id,
            expires_at,
        })
    }

    pub fn validate_session(&self, raw_token: &str) -> Result<Session, DbError> {
        if raw_token.trim().is_empty() {
            return Err(DbError::SessionNotFound);
        }
        let token_hash = sha256_hex(raw_token.trim().as_bytes());
        let conn = self.lock_conn()?;
        let now = unix_now();

        let row: Option<(String, i64, String, String, String, i64)> = conn
            .query_row(
                "SELECT s.token_hash, s.user_id, u.username, u.role, s.profile_id, s.expires_at
                 FROM sessions s
                 JOIN users u ON s.user_id = u.id
                 WHERE s.token_hash = ?1 AND s.expires_at > ?2 AND s.revoked = 0",
                params![token_hash, now],
                |r| {
                    Ok((
                        r.get(0)?,
                        r.get(1)?,
                        r.get(2)?,
                        r.get(3)?,
                        r.get(4)?,
                        r.get(5)?,
                    ))
                },
            )
            .optional()?;

        if let Some((stored_hash, user_id, username, role_str, profile_id, expires_at)) = row {
            if !constant_time_str_eq(&stored_hash, &token_hash) {
                return Err(DbError::SessionNotFound);
            }
            Ok(Session {
                token: String::new(), // Do not echo raw secret unnecessarily
                user_id,
                username,
                role: Role::from_db(&role_str),
                profile_id,
                expires_at,
            })
        } else {
            Err(DbError::SessionNotFound)
        }
    }

    pub fn count_active_sessions(&self) -> Result<usize, DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        let count: i64 = conn.query_row(
            "SELECT COUNT(*) FROM sessions WHERE expires_at > ?1 AND revoked = 0",
            params![now],
            |row| row.get(0),
        )?;
        Ok(count as usize)
    }

    pub fn delete_session(&self, raw_token: &str) -> Result<(), DbError> {
        let token_hash = sha256_hex(raw_token.trim().as_bytes());
        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE sessions SET revoked = 1 WHERE token_hash = ?1",
            params![token_hash],
        )?;
        Ok(())
    }

    // -------------------------------------------------------------------------
    // Pairing Security, Rate Limiting & Trusted Devices
    // -------------------------------------------------------------------------
    pub fn check_rate_limit(&self, scope_key: &str) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        let cooldown_until: Option<i64> = conn
            .query_row(
                "SELECT cooldown_until FROM pairing_rate_limits WHERE scope_key = ?1",
                params![scope_key],
                |r| r.get(0),
            )
            .optional()?;
        if let Some(until) = cooldown_until {
            if until > now {
                return Err(DbError::RateLimited {
                    retry_after_secs: until - now,
                });
            }
        }
        Ok(())
    }

    pub fn record_auth_failure(
        &self,
        scope_key: &str,
        max_attempts: i64,
        cooldown_secs: i64,
    ) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now = unix_now();
        let existing: Option<(i64, i64)> = tx
            .query_row(
                "SELECT failed_attempts, cooldown_until FROM pairing_rate_limits WHERE scope_key = ?1",
                params![scope_key],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let attempts = existing.map(|(a, _)| a + 1).unwrap_or(1);
        let cooldown_until = if attempts >= max_attempts {
            now + cooldown_secs
        } else {
            0
        };
        tx.execute(
            "INSERT INTO pairing_rate_limits (scope_key, failed_attempts, cooldown_until, updated_at)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(scope_key) DO UPDATE SET
               failed_attempts = excluded.failed_attempts,
               cooldown_until = excluded.cooldown_until,
               updated_at = excluded.updated_at",
            params![scope_key, attempts, cooldown_until, now],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn clear_rate_limit(&self, scope_key: &str) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "DELETE FROM pairing_rate_limits WHERE scope_key = ?1",
            params![scope_key],
        )?;
        Ok(())
    }

    /// Generates and persists a CSPRNG 6-digit single-use pairing code (hashed at rest).
    pub fn issue_pairing_code(
        &self,
        created_by_user_id: Option<i64>,
        profile_id: &str,
        ttl_secs: i64,
    ) -> Result<(String, ActivePairingCodeInfo), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now = unix_now();
        // Clean up expired or consumed codes and invalidate previous unconsumed codes for this profile
        tx.execute(
            "DELETE FROM pairing_codes WHERE expires_at < ?1 OR consumed = 1 OR profile_id = ?2",
            params![now, profile_id],
        )?;

        let code = generate_six_digit_code();
        let code_hash = hash_pairing_code(&code);
        let id = format!("pair_{}", generate_random_hex(12));
        let expires_at = now + ttl_secs;

        tx.execute(
            "INSERT INTO pairing_codes (id, code_hash, created_by_user_id, profile_id, attempts, max_attempts, expires_at, created_at, consumed)
             VALUES (?1, ?2, ?3, ?4, 0, 5, ?5, ?6, 0)",
            params![id, code_hash, created_by_user_id, profile_id, expires_at, now],
        )?;
        tx.commit()?;

        Ok((
            code,
            ActivePairingCodeInfo {
                id,
                expires_at,
                remaining_secs: ttl_secs,
                profile_id: profile_id.to_string(),
            },
        ))
    }

    pub fn cancel_pairing_codes(&self) -> Result<usize, DbError> {
        let conn = self.lock_conn()?;
        let count = conn.execute("DELETE FROM pairing_codes", [])?;
        Ok(count)
    }

    pub fn get_active_pairing_session(&self) -> Result<Option<ActivePairingCodeInfo>, DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        conn.query_row(
            "SELECT id, expires_at, profile_id FROM pairing_codes
             WHERE consumed = 0 AND expires_at > ?1 AND attempts < max_attempts
             ORDER BY created_at DESC LIMIT 1",
            params![now],
            |r| {
                let exp: i64 = r.get(1)?;
                Ok(ActivePairingCodeInfo {
                    id: r.get(0)?,
                    expires_at: exp,
                    remaining_secs: (exp - now).max(0),
                    profile_id: r.get(2)?,
                })
            },
        )
        .optional()
        .map_err(DbError::from)
    }

    /// Atomically verifies and consumes a 6-digit pairing code, protects existing trusted devices
    /// from unauthorized ID takeover, issues a 256-bit `ac_...` token (hashed at rest), and registers the device.
    #[allow(clippy::too_many_arguments)]
    pub fn claim_pairing_code_atomic(
        &self,
        code: &str,
        requested_device_id: Option<&str>,
        device_name: &str,
        platform: &str,
        device_type: &str,
        remote_ip: &str,
        public_key_spki: Option<&[u8]>,
        public_key_pin: Option<&str>,
        capabilities_json: &str,
        rate_limit_scope: &str,
    ) -> Result<(String, TrustedDeviceRecord), DbError> {
        let clean_code = code.trim();
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now = unix_now();

        // 1. Check rate limit inside the transaction
        let rl: Option<(i64, i64)> = tx
            .query_row(
                "SELECT failed_attempts, cooldown_until FROM pairing_rate_limits WHERE scope_key = ?1",
                params![rate_limit_scope],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        if let Some((_, until)) = rl {
            if until > now {
                return Err(DbError::RateLimited {
                    retry_after_secs: until - now,
                });
            }
        }

        if clean_code.len() != 6 || !clean_code.chars().all(|c| c.is_ascii_digit()) {
            Self::bump_failed_pair_in_tx(&tx, rate_limit_scope, rl, now)?;
            tx.commit()?;
            return Err(DbError::InvalidPairingCode);
        }

        let target_hash = hash_pairing_code(clean_code);
        let candidate_rows: Vec<(String, String, String, i64, i64, i64)> = {
            let mut stmt = tx.prepare(
                "SELECT id, code_hash, profile_id, attempts, max_attempts, expires_at
                 FROM pairing_codes WHERE consumed = 0",
            )?;
            let mapped = stmt.query_map([], |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                ))
            })?;
            mapped.collect::<Result<Vec<_>, _>>()?
        };

        let mut matched: Option<(String, String)> = None;
        for (pid, chash, prof_id, attempts, max_attempts, exp) in &candidate_rows {
            if *exp < now || *attempts >= *max_attempts {
                continue;
            }
            if constant_time_str_eq(chash, &target_hash) {
                matched = Some((pid.clone(), prof_id.clone()));
                break;
            }
        }

        let (pair_id, profile_id) = match matched {
            Some(m) => m,
            None => {
                // Increment attempts on active pairing codes so brute-forcing invalidates the active code after 5 tries
                tx.execute(
                    "UPDATE pairing_codes SET attempts = attempts + 1 WHERE consumed = 0 AND expires_at >= ?1",
                    params![now],
                )?;
                tx.execute(
                    "DELETE FROM pairing_codes WHERE attempts >= max_attempts OR expires_at < ?1",
                    params![now],
                )?;
                Self::bump_failed_pair_in_tx(&tx, rate_limit_scope, rl, now)?;
                tx.commit()?;
                return Err(DbError::InvalidPairingCode);
            }
        };

        // 2. Prevent unauthorized overwrite of an existing active trusted device via caller-supplied device_id
        let device_id = match requested_device_id.map(str::trim).filter(|s| !s.is_empty()) {
            Some(req_id) => {
                let existing: Option<(i32, Option<String>)> = tx
                    .query_row(
                        "SELECT revoked, public_key_pin FROM paired_devices WHERE id = ?1",
                        params![req_id],
                        |r| Ok((r.get(0)?, r.get(1)?)),
                    )
                    .optional()?;
                if let Some((revoked_flag, existing_pin)) = existing {
                    if revoked_flag == 0 {
                        // Only allow re-claiming the same device ID if cryptographic public key pin matches
                        let same_key = match (existing_pin.as_deref(), public_key_pin) {
                            (Some(ep), Some(np)) if !ep.is_empty() => constant_time_str_eq(ep, np),
                            _ => false,
                        };
                        if !same_key {
                            return Err(DbError::DeviceConflict);
                        }
                    }
                }
                req_id.to_string()
            }
            None => format!("dev_{}", generate_random_hex(12)),
        };

        // 3. Consume code single-use
        let consumed_rows = tx.execute(
            "DELETE FROM pairing_codes WHERE id = ?1 AND consumed = 0 AND expires_at >= ?2",
            params![pair_id, now],
        )?;
        if consumed_rows == 0 {
            return Err(DbError::InvalidPairingCode);
        }

        // Clear rate limit on valid claim
        tx.execute(
            "DELETE FROM pairing_rate_limits WHERE scope_key = ?1",
            params![rate_limit_scope],
        )?;

        // 4. Issue 256-bit opaque device token (`ac_<64 hex chars>`), store ONLY SHA-256 hash
        let raw_token = format!("ac_{}", generate_random_hex(32));
        let token_hash = sha256_hex(raw_token.as_bytes());
        let token_expires_at = now + 86400 * 180; // 180-day rotation window

        let clean_name = if device_name.trim().is_empty() {
            "Aura Device"
        } else {
            device_name.trim()
        };
        let clean_platform = if platform.trim().is_empty() {
            "Aura Client"
        } else {
            platform.trim()
        };
        let clean_type = if device_type.trim().is_empty() {
            "CLIENT"
        } else {
            device_type.trim()
        };

        tx.execute(
            "INSERT INTO paired_devices (
                id, name, platform, device_type, ip, last_seen, last_seen_at, paired_at,
                token_hash, token_expires_at, public_key_spki, public_key_pin,
                capabilities_json, protocol_version, profile_id, role, revoked, revoked_at, epoch
             )
             VALUES (?1, ?2, ?3, ?4, ?5, 'Connected', ?6, ?6, ?7, ?8, ?9, ?10, ?11, 1, ?12, 'trusted_device', 0, NULL, 1)
             ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                platform = excluded.platform,
                device_type = excluded.device_type,
                ip = excluded.ip,
                last_seen = 'Connected',
                last_seen_at = excluded.last_seen_at,
                paired_at = excluded.paired_at,
                token_hash = excluded.token_hash,
                token_expires_at = excluded.token_expires_at,
                public_key_spki = COALESCE(excluded.public_key_spki, paired_devices.public_key_spki),
                public_key_pin = COALESCE(excluded.public_key_pin, paired_devices.public_key_pin),
                capabilities_json = excluded.capabilities_json,
                profile_id = excluded.profile_id,
                role = 'trusted_device',
                revoked = 0,
                revoked_at = NULL,
                epoch = paired_devices.epoch + 1",
            params![
                device_id,
                clean_name,
                clean_platform,
                clean_type,
                remote_ip,
                now,
                token_hash,
                token_expires_at,
                public_key_spki,
                public_key_pin,
                capabilities_json,
                profile_id,
            ],
        )?;

        tx.commit()?;
        drop(conn);

        let record = self.get_trusted_device(&device_id)?;
        Ok((raw_token, record))
    }

    fn bump_failed_pair_in_tx(
        tx: &rusqlite::Transaction<'_>,
        scope_key: &str,
        existing: Option<(i64, i64)>,
        now: i64,
    ) -> Result<(), DbError> {
        let attempts = existing.map(|(a, _)| a + 1).unwrap_or(1);
        let cooldown = if attempts >= 5 { now + 60 } else { 0 };
        tx.execute(
            "INSERT INTO pairing_rate_limits (scope_key, failed_attempts, cooldown_until, updated_at)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(scope_key) DO UPDATE SET
               failed_attempts = excluded.failed_attempts,
               cooldown_until = excluded.cooldown_until,
               updated_at = excluded.updated_at",
            params![scope_key, attempts, cooldown, now],
        )?;
        Ok(())
    }

    /// Registers a P2P ECDH-paired peer atomically and issues an `ac_...` token.
    #[allow(clippy::too_many_arguments)]
    pub fn register_ecdh_paired_device(
        &self,
        device_id: &str,
        name: &str,
        platform: &str,
        device_type: &str,
        remote_ip: &str,
        public_key_spki: &[u8],
        public_key_pin: &str,
        shared_key_enc: &[u8],
        capabilities_json: &str,
        profile_id: &str,
    ) -> Result<(String, TrustedDeviceRecord), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now = unix_now();
        let raw_token = format!("ac_{}", generate_random_hex(32));
        let token_hash = sha256_hex(raw_token.as_bytes());
        let token_expires_at = now + 86400 * 180;

        tx.execute(
            "INSERT INTO paired_devices (
                id, name, platform, device_type, ip, last_seen, last_seen_at, paired_at,
                token_hash, token_expires_at, public_key_spki, public_key_pin, shared_key_enc,
                capabilities_json, protocol_version, profile_id, role, revoked, epoch
             )
             VALUES (?1, ?2, ?3, ?4, ?5, 'Connected', ?6, ?6, ?7, ?8, ?9, ?10, ?11, ?12, 1, ?13, 'trusted_device', 0, 1)
             ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                platform = excluded.platform,
                device_type = excluded.device_type,
                ip = excluded.ip,
                last_seen = 'Connected',
                last_seen_at = excluded.last_seen_at,
                token_hash = excluded.token_hash,
                token_expires_at = excluded.token_expires_at,
                public_key_spki = excluded.public_key_spki,
                public_key_pin = excluded.public_key_pin,
                shared_key_enc = excluded.shared_key_enc,
                capabilities_json = excluded.capabilities_json,
                revoked = 0,
                revoked_at = NULL,
                epoch = paired_devices.epoch + 1",
            params![
                device_id,
                name,
                platform,
                device_type,
                remote_ip,
                now,
                token_hash,
                token_expires_at,
                public_key_spki,
                public_key_pin,
                shared_key_enc,
                capabilities_json,
                profile_id,
            ],
        )?;
        tx.commit()?;
        drop(conn);
        let rec = self.get_trusted_device(device_id)?;
        Ok((raw_token, rec))
    }

    pub fn authenticate_device_token(&self, raw_token: &str) -> Result<Principal, DbError> {
        let trimmed = raw_token.trim();
        if trimmed.len() < 16 || !trimmed.starts_with("ac_") {
            return Err(DbError::InvalidCredentials);
        }
        let token_hash = sha256_hex(trimmed.as_bytes());
        let conn = self.lock_conn()?;
        let now = unix_now();

        type DeviceAuthRow = (String, String, String, String, String, i32, Option<i64>);
        let row: Option<DeviceAuthRow> = conn
            .query_row(
                "SELECT id, name, token_hash, profile_id, role, revoked, token_expires_at
                 FROM paired_devices WHERE token_hash = ?1",
                params![token_hash],
                |r| {
                    Ok((
                        r.get(0)?,
                        r.get(1)?,
                        r.get(2)?,
                        r.get(3)?,
                        r.get(4)?,
                        r.get(5)?,
                        r.get(6)?,
                    ))
                },
            )
            .optional()?;

        match row {
            Some((id, name, stored_hash, profile_id, role_str, revoked, exp)) => {
                if !constant_time_str_eq(&stored_hash, &token_hash) {
                    return Err(DbError::InvalidCredentials);
                }
                if revoked != 0 {
                    return Err(DbError::DeviceRevoked);
                }
                if let Some(expires_at) = exp {
                    if expires_at <= now {
                        return Err(DbError::SessionNotFound);
                    }
                }
                let _ = conn.execute(
                    "UPDATE paired_devices SET last_seen_at = ?1, last_seen = 'Online' WHERE id = ?2",
                    params![now, id],
                );
                Ok(Principal {
                    subject_id: format!("device:{}", id),
                    user_id: None,
                    device_id: Some(id),
                    username: name,
                    role: Role::from_db(&role_str),
                    profile_id,
                })
            }
            None => Err(DbError::InvalidCredentials),
        }
    }

    pub fn get_trusted_device(&self, id: &str) -> Result<TrustedDeviceRecord, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, name, platform, device_type, ip, last_seen, last_seen_at, paired_at,
                    public_key_spki, public_key_pin, capabilities_json, protocol_version,
                    profile_id, role, revoked, cert_der, cert_not_after, epoch
             FROM paired_devices WHERE id = ?1",
            params![id],
            Self::map_trusted_device_row,
        )
        .optional()?
        .ok_or(DbError::NotFound)
    }

    pub fn list_trusted_devices(&self) -> Result<Vec<TrustedDeviceRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, name, platform, device_type, ip, last_seen, last_seen_at, paired_at,
                    public_key_spki, public_key_pin, capabilities_json, protocol_version,
                    profile_id, role, revoked, cert_der, cert_not_after, epoch
             FROM paired_devices ORDER BY paired_at DESC",
        )?;
        let rows = stmt.query_map([], Self::map_trusted_device_row)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    fn map_trusted_device_row(row: &rusqlite::Row<'_>) -> rusqlite::Result<TrustedDeviceRecord> {
        Ok(TrustedDeviceRecord {
            id: row.get(0)?,
            name: row.get(1)?,
            platform: row.get(2)?,
            device_type: row.get(3)?,
            ip: row.get(4)?,
            last_seen: row.get(5)?,
            last_seen_at: row.get(6)?,
            paired_at: row.get(7)?,
            public_key_spki: row.get(8)?,
            public_key_pin: row.get(9)?,
            capabilities_json: row.get(10)?,
            protocol_version: row.get(11)?,
            profile_id: row.get(12)?,
            role: Role::from_db(&row.get::<_, String>(13)?),
            revoked: row.get::<_, i32>(14)? != 0,
            cert_der: row.get(15)?,
            cert_not_after: row.get(16)?,
            epoch: row.get(17)?,
        })
    }

    pub fn revoke_paired_device(&self, id: &str) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        let updated = conn.execute(
            "UPDATE paired_devices SET revoked = 1, revoked_at = ?1, token_hash = '', last_seen = 'Revoked' WHERE id = ?2",
            params![now, id],
        )?;
        Ok(updated > 0)
    }

    pub fn update_device_cert(
        &self,
        id: &str,
        public_key_spki: &[u8],
        public_key_pin: &str,
        cert_der: &[u8],
        cert_not_after: i64,
    ) -> Result<i64, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let (revoked, epoch): (i32, i64) = tx
            .query_row(
                "SELECT revoked, epoch FROM paired_devices WHERE id = ?1",
                params![id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?
            .ok_or(DbError::NotFound)?;
        if revoked != 0 {
            return Err(DbError::DeviceRevoked);
        }
        let next_epoch = epoch + 1;
        tx.execute(
            "UPDATE paired_devices
             SET public_key_spki = ?1, public_key_pin = ?2, cert_der = ?3, cert_not_after = ?4, epoch = ?5
             WHERE id = ?6 AND revoked = 0",
            params![public_key_spki, public_key_pin, cert_der, cert_not_after, next_epoch, id],
        )?;
        tx.commit()?;
        Ok(next_epoch)
    }

    // -------------------------------------------------------------------------
    // Persistent Server Identity Storage
    // -------------------------------------------------------------------------
    #[allow(clippy::type_complexity)]
    pub fn load_server_identity(
        &self,
    ) -> Result<Option<(String, Vec<u8>, String, Vec<u8>, String, i64, i64)>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT ca_cert_pem, ca_key_enc, tls_cert_pem, tls_key_enc, spki_pin, not_before, not_after
             FROM server_identity WHERE id = 1",
            [],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                ))
            },
        )
        .optional()
        .map_err(DbError::from)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn save_server_identity(
        &self,
        ca_cert_pem: &str,
        ca_key_enc: &[u8],
        tls_cert_pem: &str,
        tls_key_enc: &[u8],
        spki_pin: &str,
        not_before: i64,
        not_after: i64,
    ) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        conn.execute(
            "INSERT INTO server_identity (id, ca_cert_pem, ca_key_enc, tls_cert_pem, tls_key_enc, spki_pin, not_before, not_after, rotated_at)
             VALUES (1, ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
             ON CONFLICT(id) DO UPDATE SET
               ca_cert_pem = excluded.ca_cert_pem,
               ca_key_enc = excluded.ca_key_enc,
               tls_cert_pem = excluded.tls_cert_pem,
               tls_key_enc = excluded.tls_key_enc,
               spki_pin = excluded.spki_pin,
               not_before = excluded.not_before,
               not_after = excluded.not_after,
               rotated_at = excluded.rotated_at",
            params![ca_cert_pem, ca_key_enc, tls_cert_pem, tls_key_enc, spki_pin, not_before, not_after, now],
        )?;
        Ok(())
    }

    // -------------------------------------------------------------------------
    // Security Events & Findings
    // -------------------------------------------------------------------------
    pub fn record_guard_event(
        &self,
        level: &str,
        event_type: &str,
        message: &str,
    ) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        let id = format!("evt_{}", generate_random_hex(10));
        let now = unix_now();
        conn.execute(
            "INSERT INTO guard_events (id, level, event_type, message, local_only, created_at)
             VALUES (?1, ?2, ?3, ?4, 1, ?5)",
            params![id, level, event_type, message, now],
        )?;
        Ok(())
    }

    pub fn list_recent_guard_events(&self, limit: usize) -> Result<Vec<GuardEventRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, level, event_type, message, local_only, created_at
             FROM guard_events ORDER BY created_at DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit as i64], |r| {
            Ok(GuardEventRecord {
                id: r.get(0)?,
                level: r.get(1)?,
                event_type: r.get(2)?,
                message: r.get(3)?,
                local_only: r.get::<_, i32>(4)? != 0,
                created_at: r.get(5)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn replace_guard_findings(&self, findings: &[GuardFindingRecord]) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM guard_findings", [])?;
        for f in findings {
            tx.execute(
                "INSERT INTO guard_findings (id, severity, component, title, description, remediation, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                params![f.id, f.severity, f.component, f.title, f.description, f.remediation, f.created_at],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn count_recent_guard_events_by_type(
        &self,
        event_type: &str,
        since_unix: i64,
    ) -> Result<usize, DbError> {
        let conn = self.lock_conn()?;
        let c: i64 = conn.query_row(
            "SELECT COUNT(*) FROM guard_events WHERE event_type = ?1 AND created_at >= ?2",
            params![event_type, since_unix],
            |r| r.get(0),
        )?;
        Ok(c as usize)
    }

    // -------------------------------------------------------------------------
    // Media Libraries, Items, Artwork & Metadata Cache
    // -------------------------------------------------------------------------
    pub fn upsert_media_library(
        &self,
        id: &str,
        name: &str,
        kind: &str,
        root_path: &str,
        available: bool,
    ) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        conn.execute(
            "INSERT INTO media_libraries (id, name, kind, root_path, available, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(root_path) DO UPDATE SET
               name = excluded.name,
               kind = excluded.kind,
               available = excluded.available",
            params![id, name, kind, root_path, i32::from(available), now],
        )?;
        Ok(())
    }

    pub fn list_media_libraries(&self) -> Result<Vec<MediaLibraryRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, name, kind, root_path, available, last_scan_at, created_at
             FROM media_libraries ORDER BY name ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(MediaLibraryRecord {
                id: r.get(0)?,
                name: r.get(1)?,
                kind: r.get(2)?,
                root_path: r.get(3)?,
                available: r.get::<_, i32>(4)? != 0,
                last_scan_at: r.get(5)?,
                created_at: r.get(6)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn set_library_availability(
        &self,
        library_id: &str,
        available: bool,
        scanned_now: bool,
    ) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let now = unix_now();
        if scanned_now {
            tx.execute(
                "UPDATE media_libraries SET available = ?1, last_scan_at = ?2 WHERE id = ?3",
                params![i32::from(available), now, library_id],
            )?;
        } else {
            tx.execute(
                "UPDATE media_libraries SET available = ?1 WHERE id = ?2",
                params![i32::from(available), library_id],
            )?;
        }
        if !available {
            // Mark items unavailable instead of deleting when an external drive disconnects!
            tx.execute(
                "UPDATE media_items SET available = 0 WHERE library_id = ?1",
                params![library_id],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn get_media_item_mtime(
        &self,
        path: &str,
    ) -> Result<Option<(String, i64, u64, bool)>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, modified_at, size_bytes, manual_classification FROM media_items WHERE path = ?1",
            params![path],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get::<_, i32>(3)? != 0)),
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn mark_media_item_available(&self, path: &str) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE media_items SET available = 1 WHERE path = ?1",
            params![path],
        )?;
        Ok(())
    }

    pub fn upsert_media_item(&self, item: &MediaItemRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO media_items (
                id, library_id, path, file_name, media_type, extension, size_bytes, modified_at, available,
                title, artist, album_artist, album, track_number, disc_number, year, genre,
                duration_ms, bitrate_kbps, sample_rate_hz, bit_depth, codec,
                video_category, season, episode, episode_end, height,
                tmdb_id, musicbrainz_id, overview, artwork_id, manual_classification
             )
             VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9,
                ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17,
                ?18, ?19, ?20, ?21, ?22,
                ?23, ?24, ?25, ?26, ?27,
                ?28, ?29, ?30, ?31, ?32
             )
             ON CONFLICT(path) DO UPDATE SET
                library_id = COALESCE(excluded.library_id, media_items.library_id),
                file_name = excluded.file_name,
                media_type = excluded.media_type,
                extension = excluded.extension,
                size_bytes = excluded.size_bytes,
                modified_at = excluded.modified_at,
                available = excluded.available,
                title = CASE WHEN media_items.manual_classification = 1 THEN COALESCE(media_items.title, excluded.title) ELSE COALESCE(excluded.title, media_items.title) END,
                artist = COALESCE(excluded.artist, media_items.artist),
                album_artist = COALESCE(excluded.album_artist, media_items.album_artist),
                album = COALESCE(excluded.album, media_items.album),
                track_number = COALESCE(excluded.track_number, media_items.track_number),
                disc_number = COALESCE(excluded.disc_number, media_items.disc_number),
                year = CASE WHEN media_items.manual_classification = 1 THEN COALESCE(media_items.year, excluded.year) ELSE COALESCE(excluded.year, media_items.year) END,
                genre = CASE WHEN media_items.manual_classification = 1 THEN COALESCE(media_items.genre, excluded.genre) ELSE COALESCE(excluded.genre, media_items.genre) END,
                duration_ms = COALESCE(excluded.duration_ms, media_items.duration_ms),
                bitrate_kbps = COALESCE(excluded.bitrate_kbps, media_items.bitrate_kbps),
                sample_rate_hz = COALESCE(excluded.sample_rate_hz, media_items.sample_rate_hz),
                bit_depth = COALESCE(excluded.bit_depth, media_items.bit_depth),
                codec = COALESCE(excluded.codec, media_items.codec),
                video_category = CASE WHEN media_items.manual_classification = 1 THEN media_items.video_category ELSE excluded.video_category END,
                season = COALESCE(excluded.season, media_items.season),
                episode = COALESCE(excluded.episode, media_items.episode),
                episode_end = COALESCE(excluded.episode_end, media_items.episode_end),
                height = COALESCE(excluded.height, media_items.height),
                tmdb_id = COALESCE(excluded.tmdb_id, media_items.tmdb_id),
                musicbrainz_id = COALESCE(excluded.musicbrainz_id, media_items.musicbrainz_id),
                overview = COALESCE(excluded.overview, media_items.overview),
                artwork_id = COALESCE(excluded.artwork_id, media_items.artwork_id)",
            params![
                item.id,
                item.library_id,
                item.path,
                item.file_name,
                item.media_type,
                item.extension,
                item.size_bytes,
                item.modified_at,
                i32::from(item.available),
                item.title,
                item.artist,
                item.album_artist,
                item.album,
                item.track_number,
                item.disc_number,
                item.year,
                item.genre,
                item.duration_ms,
                item.bitrate_kbps,
                item.sample_rate_hz,
                item.bit_depth,
                item.codec,
                item.video_category,
                item.season,
                item.episode,
                item.episode_end,
                item.height,
                item.tmdb_id,
                item.musicbrainz_id,
                item.overview,
                item.artwork_id,
                i32::from(item.manual_classification),
            ],
        )?;
        Ok(())
    }

    pub fn update_media_classification(
        &self,
        id: &str,
        video_category: &str,
    ) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let updated = conn.execute(
            "UPDATE media_items SET video_category = ?1, manual_classification = 1 WHERE id = ?2",
            params![video_category, id],
        )?;
        Ok(updated > 0)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn update_media_metadata_override(
        &self,
        id: &str,
        video_category: &str,
        title: Option<&str>,
        year: Option<i32>,
        genre: Option<&str>,
        overview: Option<&str>,
        tmdb_id: Option<i64>,
        artwork_id: Option<&str>,
    ) -> Result<bool, DbError> {
        let conn = self.lock_conn()?;
        let updated = conn.execute(
            "UPDATE media_items SET
                video_category = ?1,
                title = COALESCE(?2, title),
                year = COALESCE(?3, year),
                genre = COALESCE(?4, genre),
                overview = COALESCE(?5, overview),
                tmdb_id = COALESCE(?6, tmdb_id),
                artwork_id = COALESCE(?7, artwork_id),
                manual_classification = 1
             WHERE id = ?8",
            params![
                video_category,
                title.filter(|s| !s.trim().is_empty()),
                year,
                genre.filter(|s| !s.trim().is_empty()),
                overview.filter(|s| !s.trim().is_empty()),
                tmdb_id,
                artwork_id,
                id
            ],
        )?;
        Ok(updated > 0)
    }

    fn map_media_item_row(row: &rusqlite::Row<'_>) -> rusqlite::Result<MediaItemRecord> {
        Ok(MediaItemRecord {
            id: row.get(0)?,
            library_id: row.get(1)?,
            path: row.get(2)?,
            file_name: row.get(3)?,
            media_type: row.get(4)?,
            extension: row.get(5)?,
            size_bytes: row.get(6)?,
            modified_at: row.get(7)?,
            available: row.get::<_, i32>(8)? != 0,
            title: row.get(9)?,
            artist: row.get(10)?,
            album_artist: row.get(11)?,
            album: row.get(12)?,
            track_number: row.get(13)?,
            disc_number: row.get(14)?,
            year: row.get(15)?,
            genre: row.get(16)?,
            duration_ms: row.get(17)?,
            bitrate_kbps: row.get(18)?,
            sample_rate_hz: row.get(19)?,
            bit_depth: row.get(20)?,
            codec: row.get(21)?,
            video_category: row.get(22)?,
            season: row.get(23)?,
            episode: row.get(24)?,
            episode_end: row.get(25)?,
            height: row.get(26)?,
            tmdb_id: row.get(27)?,
            musicbrainz_id: row.get(28)?,
            overview: row.get(29)?,
            artwork_id: row.get(30)?,
            manual_classification: row.get::<_, i32>(31)? != 0,
        })
    }

    const MEDIA_SELECT_COLS: &'static str =
        "id, library_id, path, file_name, media_type, extension, size_bytes, modified_at, available,
         title, artist, album_artist, album, track_number, disc_number, year, genre,
         duration_ms, bitrate_kbps, sample_rate_hz, bit_depth, codec,
         video_category, season, episode, episode_end, height,
         tmdb_id, musicbrainz_id, overview, artwork_id, manual_classification";

    pub fn get_media_item_by_id(&self, id: &str) -> Result<MediaItemRecord, DbError> {
        let conn = self.lock_conn()?;
        let sql = format!(
            "SELECT {} FROM media_items WHERE id = ?1",
            Self::MEDIA_SELECT_COLS
        );
        conn.query_row(&sql, params![id], Self::map_media_item_row)
            .optional()?
            .ok_or(DbError::NotFound)
    }

    pub fn query_media_page(
        &self,
        query: Option<&str>,
        media_type: Option<&str>,
        video_category: Option<&str>,
        only_available: bool,
        offset: usize,
        limit: usize,
    ) -> Result<MediaPage, DbError> {
        self.query_media_page_filtered(
            query,
            media_type,
            video_category,
            None,
            None,
            None,
            only_available,
            offset,
            limit,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn query_media_page_filtered(
        &self,
        query: Option<&str>,
        media_type: Option<&str>,
        video_category: Option<&str>,
        genre: Option<&str>,
        year: Option<i32>,
        sort: Option<&str>,
        only_available: bool,
        offset: usize,
        limit: usize,
    ) -> Result<MediaPage, DbError> {
        let bounded_limit = limit.clamp(1, 500);
        let conn = self.lock_conn()?;

        let mut where_sql = String::from(" WHERE 1=1");
        let mut params_vec: Vec<Box<dyn rusqlite::ToSql>> = Vec::new();

        if only_available {
            where_sql.push_str(" AND available = 1");
        }
        if let Some(mt) = media_type.map(str::trim).filter(|s| !s.is_empty()) {
            where_sql.push_str(" AND media_type = ?");
            params_vec.push(Box::new(mt.to_string()));
        }
        if let Some(vc) = video_category.map(str::trim).filter(|s| !s.is_empty()) {
            if vc == "unknown" {
                where_sql.push_str(" AND (video_category = 'unknown' OR (media_type = 'video' AND video_category IS NULL))");
            } else {
                where_sql.push_str(" AND video_category = ?");
                params_vec.push(Box::new(vc.to_string()));
            }
        }
        if let Some(g) = genre.map(str::trim).filter(|s| !s.is_empty()) {
            where_sql.push_str(" AND genre LIKE ?");
            params_vec.push(Box::new(format!("%{}%", g)));
        }
        if let Some(y) = year {
            where_sql.push_str(" AND year = ?");
            params_vec.push(Box::new(y));
        }
        if let Some(q) = query.map(str::trim).filter(|s| !s.is_empty()) {
            where_sql.push_str(
                " AND (file_name LIKE ? OR title LIKE ? OR artist LIKE ? OR album LIKE ? OR genre LIKE ? OR overview LIKE ?)",
            );
            let pattern = format!("%{}%", q);
            for _ in 0..6 {
                params_vec.push(Box::new(pattern.clone()));
            }
        }

        let count_sql = format!("SELECT COUNT(*) FROM media_items{}", where_sql);
        let count_refs: Vec<&dyn rusqlite::ToSql> = params_vec.iter().map(|p| p.as_ref()).collect();
        let total: i64 = conn.query_row(&count_sql, count_refs.as_slice(), |r| r.get(0))?;

        let order_sql = match sort.unwrap_or("title") {
            "recent" => "modified_at DESC, COALESCE(title, file_name) ASC",
            "year" => "COALESCE(year, 0) DESC, COALESCE(title, file_name) ASC",
            _ => "COALESCE(title, file_name) ASC, COALESCE(season, 0) ASC, COALESCE(episode, 0) ASC, COALESCE(track_number, 0) ASC",
        };

        let list_sql = format!(
            "SELECT {} FROM media_items{} ORDER BY {} LIMIT ? OFFSET ?",
            Self::MEDIA_SELECT_COLS,
            where_sql,
            order_sql
        );
        params_vec.push(Box::new(bounded_limit as i64));
        params_vec.push(Box::new(offset as i64));
        let list_refs: Vec<&dyn rusqlite::ToSql> = params_vec.iter().map(|p| p.as_ref()).collect();

        let mut stmt = conn.prepare(&list_sql)?;
        let rows = stmt.query_map(list_refs.as_slice(), Self::map_media_item_row)?;
        let items = rows.collect::<Result<Vec<_>, _>>()?;

        Ok(MediaPage {
            items,
            total: total.max(0) as usize,
            offset,
            limit: bounded_limit,
        })
    }

    pub fn list_distinct_genres_and_years(&self) -> Result<(Vec<String>, Vec<i32>), DbError> {
        let conn = self.lock_conn()?;
        let mut g_stmt = conn.prepare(
            "SELECT DISTINCT genre FROM media_items WHERE genre IS NOT NULL AND TRIM(genre) != ''",
        )?;
        let raw_genres: Vec<String> = g_stmt
            .query_map([], |r| r.get::<_, String>(0))?
            .filter_map(Result::ok)
            .collect();
        let mut genre_set = std::collections::BTreeSet::new();
        for g in raw_genres {
            for part in g.split([',', '/', ';']) {
                let trimmed = part.trim();
                if !trimmed.is_empty() {
                    genre_set.insert(trimmed.to_string());
                }
            }
        }
        let mut y_stmt = conn.prepare(
            "SELECT DISTINCT year FROM media_items WHERE year IS NOT NULL ORDER BY year DESC",
        )?;
        let years: Vec<i32> = y_stmt
            .query_map([], |r| r.get::<_, i32>(0))?
            .filter_map(Result::ok)
            .collect();
        Ok((genre_set.into_iter().collect(), years))
    }

    pub fn category_counts(&self) -> Result<std::collections::BTreeMap<String, usize>, DbError> {
        let conn = self.lock_conn()?;
        let mut out = std::collections::BTreeMap::new();
        let mut stmt = conn.prepare(
            "SELECT media_type, COALESCE(video_category, 'unknown'), COUNT(*) FROM media_items GROUP BY media_type, COALESCE(video_category, 'unknown')",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, i64>(2)?,
            ))
        })?;
        for row in rows.flatten() {
            let key = if row.0 == "audio" {
                "audio".to_string()
            } else {
                row.1
            };
            *out.entry(key).or_insert(0) += row.2.max(0) as usize;
        }
        Ok(out)
    }

    pub fn list_media_items(
        &self,
        query: Option<&str>,
        kind: Option<&str>,
    ) -> Result<Vec<MediaItemRecord>, DbError> {
        Ok(self
            .query_media_page(query, kind, None, false, 0, 200)?
            .items)
    }

    pub fn media_counts(&self) -> Result<(usize, usize, usize), DbError> {
        let conn = self.lock_conn()?;
        let audio: i64 = conn.query_row(
            "SELECT COUNT(*) FROM media_items WHERE media_type = 'audio' AND available = 1",
            [],
            |r| r.get(0),
        )?;
        let video: i64 = conn.query_row(
            "SELECT COUNT(*) FROM media_items WHERE media_type = 'video' AND available = 1",
            [],
            |r| r.get(0),
        )?;
        let unavailable: i64 = conn.query_row(
            "SELECT COUNT(*) FROM media_items WHERE available = 0",
            [],
            |r| r.get(0),
        )?;
        Ok((audio as usize, video as usize, unavailable as usize))
    }

    /// Prunes files deleted inside an ACTIVE/AVAILABLE library root only; never deletes items from temporarily disconnected roots!
    pub fn prune_deleted_in_library(
        &self,
        library_id: &str,
        library_root: &Path,
        seen_paths: &std::collections::HashSet<String>,
    ) -> Result<usize, DbError> {
        if !library_root.exists() {
            return Ok(0);
        }
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let existing: Vec<String> = {
            let mut stmt = tx.prepare("SELECT path FROM media_items WHERE library_id = ?1")?;
            let rows = stmt.query_map(params![library_id], |r| r.get(0))?;
            rows.collect::<Result<Vec<String>, _>>()?
        };
        let mut deleted = 0usize;
        for p in existing {
            if !seen_paths.contains(&p) && !Path::new(&p).exists() {
                tx.execute("DELETE FROM media_items WHERE path = ?1", params![p])?;
                deleted += 1;
            }
        }
        tx.commit()?;
        Ok(deleted)
    }

    pub fn upsert_artwork(&self, art: &MediaArtworkRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        conn.execute(
            "INSERT INTO media_artwork (id, media_id, mime_type, data, width, height, sha256, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
             ON CONFLICT(id) DO UPDATE SET
               mime_type = excluded.mime_type,
               data = excluded.data,
               width = excluded.width,
               height = excluded.height,
               sha256 = excluded.sha256",
            params![art.id, art.media_id, art.mime_type, art.data, art.width, art.height, art.sha256, now],
        )?;
        Ok(())
    }

    pub fn get_artwork(&self, id: &str) -> Result<MediaArtworkRecord, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, media_id, mime_type, data, width, height, sha256
             FROM media_artwork WHERE id = ?1 OR media_id = ?1 LIMIT 1",
            params![id],
            |r| {
                Ok(MediaArtworkRecord {
                    id: r.get(0)?,
                    media_id: r.get(1)?,
                    mime_type: r.get(2)?,
                    data: r.get(3)?,
                    width: r.get(4)?,
                    height: r.get(5)?,
                    sha256: r.get(6)?,
                })
            },
        )
        .optional()?
        .ok_or(DbError::NotFound)
    }

    pub fn get_cached_metadata(
        &self,
        cache_key: &str,
    ) -> Result<Option<(String, f64, i64)>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT payload_json, confidence, fetched_at FROM metadata_cache WHERE cache_key = ?1",
            params![cache_key],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn put_cached_metadata(
        &self,
        cache_key: &str,
        provider: &str,
        payload_json: &str,
        confidence: f64,
    ) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        let now = unix_now();
        conn.execute(
            "INSERT INTO metadata_cache (cache_key, provider, payload_json, confidence, fetched_at)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(cache_key) DO UPDATE SET
               payload_json = excluded.payload_json,
               confidence = excluded.confidence,
               fetched_at = excluded.fetched_at",
            params![cache_key, provider, payload_json, confidence, now],
        )?;
        Ok(())
    }

    // -------------------------------------------------------------------------
    // Profiles & AuraSync Persistence (Profile-Isolated, Revision-Tracked)
    // -------------------------------------------------------------------------
    pub fn list_profiles(&self) -> Result<Vec<ProfileRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, user_id, name, role, avatar_key, is_kids, preferences_json, tmdb_rules_json, aiostreams_json, updated_at
             FROM profiles ORDER BY updated_at ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(ProfileRecord {
                id: r.get(0)?,
                user_id: r.get(1)?,
                name: r.get(2)?,
                role: r.get(3)?,
                avatar_key: r.get(4)?,
                is_kids: r.get::<_, i32>(5)? != 0,
                preferences_json: r.get(6)?,
                tmdb_rules_json: r.get(7)?,
                aiostreams_json: r.get(8)?,
                updated_at: r.get(9)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn get_profile(&self, id: &str) -> Result<ProfileRecord, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, user_id, name, role, avatar_key, is_kids, preferences_json, tmdb_rules_json, aiostreams_json, updated_at
             FROM profiles WHERE id = ?1",
            params![id],
            |r| {
                Ok(ProfileRecord {
                    id: r.get(0)?,
                    user_id: r.get(1)?,
                    name: r.get(2)?,
                    role: r.get(3)?,
                    avatar_key: r.get(4)?,
                    is_kids: r.get::<_, i32>(5)? != 0,
                    preferences_json: r.get(6)?,
                    tmdb_rules_json: r.get(7)?,
                    aiostreams_json: r.get(8)?,
                    updated_at: r.get(9)?,
                })
            },
        )
        .optional()?
        .ok_or(DbError::NotFound)
    }

    pub fn upsert_profile(
        &self,
        profile: &ProfileRecord,
        source_device_id: Option<&str>,
    ) -> Result<i64, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now_ms = unix_now_ms();
        let ts = if profile.updated_at > 0 {
            profile.updated_at
        } else {
            now_ms
        };

        let existing_ts: Option<i64> = tx
            .query_row(
                "SELECT updated_at FROM profiles WHERE id = ?1",
                params![profile.id],
                |r| r.get(0),
            )
            .optional()?;
        if let Some(prev) = existing_ts {
            if prev > ts {
                // Deterministic LWW for profile metadata: do not overwrite newer profile state
                let latest_rev: i64 = tx.query_row(
                    "SELECT COALESCE(MAX(revision), 0) FROM sync_revisions WHERE profile_id = ?1",
                    params![profile.id],
                    |r| r.get(0),
                )?;
                return Ok(latest_rev);
            }
        }

        tx.execute(
            "INSERT INTO profiles (id, user_id, name, role, avatar_key, is_kids, preferences_json, tmdb_rules_json, aiostreams_json, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
             ON CONFLICT(id) DO UPDATE SET
               name = excluded.name,
               role = excluded.role,
               avatar_key = COALESCE(excluded.avatar_key, profiles.avatar_key),
               is_kids = excluded.is_kids,
               preferences_json = excluded.preferences_json,
               tmdb_rules_json = excluded.tmdb_rules_json,
               aiostreams_json = excluded.aiostreams_json,
               updated_at = excluded.updated_at",
            params![
                profile.id,
                profile.user_id,
                profile.name,
                profile.role,
                profile.avatar_key,
                i32::from(profile.is_kids),
                profile.preferences_json,
                profile.tmdb_rules_json,
                profile.aiostreams_json,
                ts,
            ],
        )?;

        let payload = serde_json::to_string(profile).unwrap_or_else(|_| "{}".to_string());
        let rev = Self::append_sync_revision_tx(
            &tx,
            &profile.id,
            "profile",
            &profile.id,
            "upsert",
            &payload,
            source_device_id,
            now_ms,
        )?;
        tx.commit()?;
        Ok(rev)
    }

    #[allow(clippy::too_many_arguments)]
    fn append_sync_revision_tx(
        tx: &rusqlite::Transaction<'_>,
        profile_id: &str,
        entity_type: &str,
        entity_id: &str,
        operation: &str,
        payload_json: &str,
        source_device_id: Option<&str>,
        timestamp_ms: i64,
    ) -> Result<i64, DbError> {
        tx.execute(
            "INSERT INTO sync_revisions (profile_id, entity_type, entity_id, operation, payload_json, source_device_id, timestamp_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![
                profile_id,
                entity_type,
                entity_id,
                operation,
                payload_json,
                source_device_id,
                timestamp_ms
            ],
        )?;
        Ok(tx.last_insert_rowid())
    }

    pub fn upsert_favorite(
        &self,
        fav: &FavoriteRecord,
        source_device_id: Option<&str>,
    ) -> Result<i64, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now_ms = unix_now_ms();
        let ts = if fav.updated_at > 0 {
            fav.updated_at
        } else {
            now_ms
        };

        // Tombstone-aware conflict resolution: older updates cannot resurrect an unliked/deleted favorite
        let existing: Option<(i64, i64)> = tx
            .query_row(
                "SELECT updated_at, revision FROM favorites WHERE profile_id = ?1 AND entity_type = ?2 AND entity_id = ?3",
                params![fav.profile_id, fav.entity_type, fav.entity_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;

        if let Some((prev_ts, prev_rev)) = existing {
            if ts < prev_ts {
                return Ok(prev_rev);
            }
        }

        let payload = serde_json::to_string(fav).unwrap_or_else(|_| "{}".to_string());
        let op = if fav.liked { "like" } else { "tombstone" };
        let rev = Self::append_sync_revision_tx(
            &tx,
            &fav.profile_id,
            &format!("favorite:{}", fav.entity_type),
            &fav.entity_id,
            op,
            &payload,
            source_device_id,
            ts,
        )?;

        tx.execute(
            "INSERT INTO favorites (profile_id, entity_type, entity_id, title, artist, liked, revision, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
             ON CONFLICT(profile_id, entity_type, entity_id) DO UPDATE SET
               title = COALESCE(excluded.title, favorites.title),
               artist = COALESCE(excluded.artist, favorites.artist),
               liked = excluded.liked,
               revision = excluded.revision,
               updated_at = excluded.updated_at",
            params![
                fav.profile_id,
                fav.entity_type,
                fav.entity_id,
                fav.title,
                fav.artist,
                i32::from(fav.liked),
                rev,
                ts,
            ],
        )?;
        tx.commit()?;
        Ok(rev)
    }

    pub fn list_favorites(
        &self,
        profile_id: &str,
        include_tombstones: bool,
    ) -> Result<Vec<FavoriteRecord>, DbError> {
        let conn = self.lock_conn()?;
        let sql = if include_tombstones {
            "SELECT profile_id, entity_type, entity_id, title, artist, liked, revision, updated_at
             FROM favorites WHERE profile_id = ?1 ORDER BY updated_at DESC"
        } else {
            "SELECT profile_id, entity_type, entity_id, title, artist, liked, revision, updated_at
             FROM favorites WHERE profile_id = ?1 AND liked = 1 ORDER BY updated_at DESC"
        };
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map(params![profile_id], |r| {
            Ok(FavoriteRecord {
                profile_id: r.get(0)?,
                entity_type: r.get(1)?,
                entity_id: r.get(2)?,
                title: r.get(3)?,
                artist: r.get(4)?,
                liked: r.get::<_, i32>(5)? != 0,
                revision: r.get(6)?,
                updated_at: r.get(7)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn upsert_playlist(
        &self,
        playlist: &PlaylistRecord,
        source_device_id: Option<&str>,
    ) -> Result<i64, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now_ms = unix_now_ms();
        let ts = if playlist.updated_at > 0 {
            playlist.updated_at
        } else {
            now_ms
        };

        // Enforce profile ownership: prevent another profile from overwriting a playlist ID owned by someone else
        let existing: Option<(String, i64, i32, i64)> = tx
            .query_row(
                "SELECT profile_id, updated_at, deleted, revision FROM playlists WHERE id = ?1",
                params![playlist.id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;

        if let Some((owner_profile, prev_ts, prev_deleted, prev_rev)) = existing {
            if owner_profile != playlist.profile_id {
                return Err(DbError::Forbidden);
            }
            // Deletion tombstone wins against older or equal timestamps from offline devices
            if prev_deleted != 0 && !playlist.deleted && ts <= prev_ts {
                return Ok(prev_rev);
            }
            if ts < prev_ts {
                return Ok(prev_rev);
            }
        }

        let payload = serde_json::to_string(playlist).unwrap_or_else(|_| "{}".to_string());
        let op = if playlist.deleted {
            "tombstone"
        } else {
            "upsert"
        };
        let rev = Self::append_sync_revision_tx(
            &tx,
            &playlist.profile_id,
            "playlist",
            &playlist.id,
            op,
            &payload,
            source_device_id,
            ts,
        )?;

        tx.execute(
            "INSERT INTO playlists (id, profile_id, title, description, revision, updated_at, deleted)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(id) DO UPDATE SET
               title = excluded.title,
               description = excluded.description,
               revision = excluded.revision,
               updated_at = excluded.updated_at,
               deleted = excluded.deleted",
            params![
                playlist.id,
                playlist.profile_id,
                playlist.title,
                playlist.description,
                rev,
                ts,
                i32::from(playlist.deleted),
            ],
        )?;

        tx.execute(
            "DELETE FROM playlist_items WHERE playlist_id = ?1",
            params![playlist.id],
        )?;
        if !playlist.deleted {
            for (idx, item) in playlist.items.iter().enumerate() {
                let item_id = if item.id.trim().is_empty() {
                    format!("{}:{}", playlist.id, idx)
                } else {
                    item.id.clone()
                };
                tx.execute(
                    "INSERT INTO playlist_items (id, playlist_id, position, media_id, title, artist, album, duration_ms, source, updated_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
                    params![
                        item_id,
                        playlist.id,
                        idx as i32,
                        item.media_id,
                        item.title,
                        item.artist,
                        item.album,
                        item.duration_ms,
                        item.source,
                        ts,
                    ],
                )?;
            }
        }

        tx.commit()?;
        Ok(rev)
    }

    pub fn list_playlists(
        &self,
        profile_id: &str,
        include_deleted: bool,
    ) -> Result<Vec<PlaylistRecord>, DbError> {
        let conn = self.lock_conn()?;
        let sql = if include_deleted {
            "SELECT id, profile_id, title, description, revision, updated_at, deleted
             FROM playlists WHERE profile_id = ?1 ORDER BY updated_at DESC"
        } else {
            "SELECT id, profile_id, title, description, revision, updated_at, deleted
             FROM playlists WHERE profile_id = ?1 AND deleted = 0 ORDER BY updated_at DESC"
        };
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map(params![profile_id], |r| {
            Ok(PlaylistRecord {
                id: r.get(0)?,
                profile_id: r.get(1)?,
                title: r.get(2)?,
                description: r.get(3)?,
                revision: r.get(4)?,
                updated_at: r.get(5)?,
                deleted: r.get::<_, i32>(6)? != 0,
                items: Vec::new(),
            })
        })?;
        let mut playlists = rows.collect::<Result<Vec<_>, _>>()?;

        let mut item_stmt = conn.prepare(
            "SELECT id, playlist_id, position, media_id, title, artist, album, duration_ms, source, updated_at
             FROM playlist_items WHERE playlist_id = ?1 ORDER BY position ASC",
        )?;
        for pl in &mut playlists {
            if !pl.deleted {
                let items = item_stmt
                    .query_map(params![pl.id], |r| {
                        Ok(PlaylistItemRecord {
                            id: r.get(0)?,
                            playlist_id: r.get(1)?,
                            position: r.get(2)?,
                            media_id: r.get(3)?,
                            title: r.get(4)?,
                            artist: r.get(5)?,
                            album: r.get(6)?,
                            duration_ms: r.get(7)?,
                            source: r.get(8)?,
                            updated_at: r.get(9)?,
                        })
                    })?
                    .collect::<Result<Vec<_>, _>>()?;
                pl.items = items;
            }
        }
        Ok(playlists)
    }

    pub fn upsert_watch_progress(
        &self,
        prog: &WatchProgressRecord,
        source_device_id: Option<&str>,
    ) -> Result<i64, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now_ms = unix_now_ms();
        let ts = if prog.updated_at > 0 {
            prog.updated_at
        } else {
            now_ms
        };

        let existing: Option<(i64, i64)> = tx
            .query_row(
                "SELECT updated_at, revision FROM watch_progress WHERE profile_id = ?1 AND media_id = ?2",
                params![prog.profile_id, prog.media_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        if let Some((prev_ts, prev_rev)) = existing {
            if ts < prev_ts {
                return Ok(prev_rev);
            }
        }

        let payload = serde_json::to_string(prog).unwrap_or_else(|_| "{}".to_string());
        let rev = Self::append_sync_revision_tx(
            &tx,
            &prog.profile_id,
            "progress",
            &prog.media_id,
            "upsert",
            &payload,
            source_device_id,
            ts,
        )?;

        tx.execute(
            "INSERT INTO watch_progress (profile_id, media_id, media_type, title, season, episode, position_ms, duration_ms, status, revision, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)
             ON CONFLICT(profile_id, media_id) DO UPDATE SET
               media_type = excluded.media_type,
               title = CASE WHEN excluded.title != '' THEN excluded.title ELSE watch_progress.title END,
               season = COALESCE(excluded.season, watch_progress.season),
               episode = COALESCE(excluded.episode, watch_progress.episode),
               position_ms = excluded.position_ms,
               duration_ms = excluded.duration_ms,
               status = excluded.status,
               revision = excluded.revision,
               updated_at = excluded.updated_at",
            params![
                prog.profile_id,
                prog.media_id,
                prog.media_type,
                prog.title,
                prog.season,
                prog.episode,
                prog.position_ms,
                prog.duration_ms,
                prog.status,
                rev,
                ts,
            ],
        )?;
        tx.commit()?;
        Ok(rev)
    }

    pub fn list_watch_progress(
        &self,
        profile_id: &str,
    ) -> Result<Vec<WatchProgressRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT profile_id, media_id, media_type, title, season, episode, position_ms, duration_ms, status, revision, updated_at
             FROM watch_progress WHERE profile_id = ?1 ORDER BY updated_at DESC LIMIT 200",
        )?;
        let rows = stmt.query_map(params![profile_id], |r| {
            Ok(WatchProgressRecord {
                profile_id: r.get(0)?,
                media_id: r.get(1)?,
                media_type: r.get(2)?,
                title: r.get(3)?,
                season: r.get(4)?,
                episode: r.get(5)?,
                position_ms: r.get(6)?,
                duration_ms: r.get(7)?,
                status: r.get(8)?,
                revision: r.get(9)?,
                updated_at: r.get(10)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn upsert_watchlist(
        &self,
        wl: &WatchlistRecord,
        source_device_id: Option<&str>,
    ) -> Result<i64, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now_ms = unix_now_ms();
        let ts = if wl.updated_at > 0 {
            wl.updated_at
        } else {
            now_ms
        };

        let existing: Option<(i64, i64)> = tx
            .query_row(
                "SELECT updated_at, revision FROM watchlists WHERE profile_id = ?1 AND media_id = ?2",
                params![wl.profile_id, wl.media_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        if let Some((prev_ts, prev_rev)) = existing {
            if ts < prev_ts {
                return Ok(prev_rev);
            }
        }

        let payload = serde_json::to_string(wl).unwrap_or_else(|_| "{}".to_string());
        let op = if wl.saved { "save" } else { "tombstone" };
        let rev = Self::append_sync_revision_tx(
            &tx,
            &wl.profile_id,
            "watchlist",
            &wl.media_id,
            op,
            &payload,
            source_device_id,
            ts,
        )?;

        tx.execute(
            "INSERT INTO watchlists (profile_id, media_id, media_type, saved, revision, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(profile_id, media_id) DO UPDATE SET
               media_type = excluded.media_type,
               saved = excluded.saved,
               revision = excluded.revision,
               updated_at = excluded.updated_at",
            params![
                wl.profile_id,
                wl.media_id,
                wl.media_type,
                i32::from(wl.saved),
                rev,
                ts
            ],
        )?;
        tx.commit()?;
        Ok(rev)
    }

    pub fn list_watchlist(
        &self,
        profile_id: &str,
        include_tombstones: bool,
    ) -> Result<Vec<WatchlistRecord>, DbError> {
        let conn = self.lock_conn()?;
        let sql = if include_tombstones {
            "SELECT profile_id, media_id, media_type, saved, revision, updated_at
             FROM watchlists WHERE profile_id = ?1 ORDER BY updated_at DESC"
        } else {
            "SELECT profile_id, media_id, media_type, saved, revision, updated_at
             FROM watchlists WHERE profile_id = ?1 AND saved = 1 ORDER BY updated_at DESC"
        };
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map(params![profile_id], |r| {
            Ok(WatchlistRecord {
                profile_id: r.get(0)?,
                media_id: r.get(1)?,
                media_type: r.get(2)?,
                saved: r.get::<_, i32>(3)? != 0,
                revision: r.get(4)?,
                updated_at: r.get(5)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn list_sync_revisions_since(
        &self,
        profile_id: &str,
        since_revision: Option<i64>,
        since_timestamp_ms: Option<i64>,
        limit: usize,
    ) -> Result<Vec<SyncRevisionRecord>, DbError> {
        let conn = self.lock_conn()?;
        let rev_floor = since_revision.unwrap_or(0);
        let ts_floor = since_timestamp_ms.unwrap_or(0);
        let mut stmt = conn.prepare(
            "SELECT revision, profile_id, entity_type, entity_id, operation, payload_json, source_device_id, timestamp_ms
             FROM sync_revisions
             WHERE profile_id = ?1 AND revision > ?2 AND timestamp_ms >= ?3
             ORDER BY revision ASC LIMIT ?4",
        )?;
        let rows = stmt.query_map(
            params![profile_id, rev_floor, ts_floor, limit.clamp(1, 1000) as i64],
            |r| {
                Ok(SyncRevisionRecord {
                    revision: r.get(0)?,
                    profile_id: r.get(1)?,
                    entity_type: r.get(2)?,
                    entity_id: r.get(3)?,
                    operation: r.get(4)?,
                    payload_json: r.get(5)?,
                    source_device_id: r.get(6)?,
                    timestamp_ms: r.get(7)?,
                })
            },
        )?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn latest_sync_revision(&self, profile_id: &str) -> Result<i64, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT COALESCE(MAX(revision), 0) FROM sync_revisions WHERE profile_id = ?1",
            params![profile_id],
            |r| r.get(0),
        )
        .map_err(DbError::from)
    }

    pub fn save_sync_snapshot(
        &self,
        profile_id: &str,
        schema_version: i32,
        snapshot_json: &str,
        source_device_id: Option<&str>,
    ) -> Result<i64, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let now_ms = unix_now_ms();
        let rev = Self::append_sync_revision_tx(
            &tx,
            profile_id,
            "snapshot",
            profile_id,
            "snapshot",
            snapshot_json,
            source_device_id,
            now_ms,
        )?;
        tx.execute(
            "INSERT INTO sync_snapshots (profile_id, schema_version, snapshot_json, revision, updated_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(profile_id) DO UPDATE SET
               schema_version = excluded.schema_version,
               snapshot_json = excluded.snapshot_json,
               revision = excluded.revision,
               updated_at_ms = excluded.updated_at_ms",
            params![profile_id, schema_version, snapshot_json, rev, now_ms],
        )?;
        tx.commit()?;
        Ok(rev)
    }

    pub fn load_sync_snapshot(
        &self,
        profile_id: &str,
    ) -> Result<Option<(String, i64, i64)>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT snapshot_json, revision, updated_at_ms FROM sync_snapshots WHERE profile_id = ?1",
            params![profile_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()
        .map_err(DbError::from)
    }

    // -------------------------------------------------------------------------
    // Backup Records
    // -------------------------------------------------------------------------
    pub fn record_backup(&self, rec: &BackupRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO backup_records (id, filename, size_bytes, sha256, encrypted, format_version, reason, status, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
             ON CONFLICT(filename) DO UPDATE SET
               size_bytes = excluded.size_bytes,
               sha256 = excluded.sha256,
               status = excluded.status",
            params![
                rec.id,
                rec.filename,
                rec.size_bytes,
                rec.sha256,
                i32::from(rec.encrypted),
                rec.format_version,
                rec.reason,
                rec.status,
                rec.created_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_backup_records(&self) -> Result<Vec<BackupRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, filename, size_bytes, sha256, encrypted, format_version, reason, status, created_at
             FROM backup_records ORDER BY created_at DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(BackupRecord {
                id: r.get(0)?,
                filename: r.get(1)?,
                size_bytes: r.get(2)?,
                sha256: r.get(3)?,
                encrypted: r.get::<_, i32>(4)? != 0,
                format_version: r.get(5)?,
                reason: r.get(6)?,
                status: r.get(7)?,
                created_at: r.get(8)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn delete_backup_record(&self, filename: &str) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "DELETE FROM backup_records WHERE filename = ?1",
            params![filename],
        )?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_atomic_onboarding_and_no_password_overwrite() {
        let db = Database::memory().expect("in-memory db");
        assert!(!db.is_setup_completed().expect("setup flag"));

        let (admin, session) = db
            .complete_initial_setup(
                "admin",
                "StrongPassword123!",
                Some("AuraHome Hub"),
                None,
                None,
                false,
                None,
                None,
                true,
                None,
                3600,
            )
            .expect("first setup succeeds");

        assert!(admin.role.is_admin());
        assert!(db.is_setup_completed().expect("setup completed"));
        assert!(db.validate_session(&session.token).is_ok());

        // Second setup attempt MUST fail closed and NOT reset admin password
        let second = db.complete_initial_setup(
            "admin",
            "AttackerPassword999!",
            None,
            None,
            None,
            false,
            None,
            None,
            true,
            None,
            3600,
        );
        assert!(matches!(second, Err(DbError::SetupAlreadyCompleted)));
        assert!(db.authenticate_user("admin", "StrongPassword123!").is_ok());
        assert!(db
            .authenticate_user("admin", "AttackerPassword999!")
            .is_err());

        // Creating duplicate user MUST NOT overwrite password
        let dup = db.create_user("admin", "AnotherPassword999!");
        assert!(matches!(dup, Err(DbError::UserAlreadyExists)));
        assert!(db.authenticate_user("admin", "StrongPassword123!").is_ok());
    }

    #[test]
    fn test_remote_onboarding_requires_bootstrap_token() {
        let db = Database::memory().expect("in-memory db");
        let boot = db
            .ensure_bootstrap_token()
            .expect("boot")
            .expect("token created");

        let fail = db.complete_initial_setup(
            "admin",
            "StrongPassword123!",
            None,
            None,
            None,
            false,
            None,
            None,
            false,
            Some("wrong-token"),
            3600,
        );
        assert!(matches!(fail, Err(DbError::InvalidBootstrapToken)));

        let ok = db.complete_initial_setup(
            "admin",
            "StrongPassword123!",
            None,
            None,
            None,
            false,
            None,
            None,
            false,
            Some(&boot),
            3600,
        );
        assert!(ok.is_ok());
    }

    #[test]
    fn test_pairing_single_use_rate_limit_device_conflict_and_revocation() {
        let db = Database::memory().expect("in-memory db");
        let (code, _) = db.issue_pairing_code(None, "p_admin", 300).expect("code");
        assert_eq!(code.len(), 6);

        let (token, dev) = db
            .claim_pairing_code_atomic(
                &code,
                Some("phone-1"),
                "Pixel 9",
                "ANDROID",
                "PHONE",
                "192.168.1.25",
                None,
                None,
                "[\"stream\",\"remote\"]",
                "ip:192.168.1.25",
            )
            .expect("claim ok");

        assert!(token.starts_with("ac_"));
        assert!(token.len() >= 67);
        assert_eq!(dev.role, Role::TrustedDevice);

        // Consumed code cannot be reused
        let replay = db.claim_pairing_code_atomic(
            &code,
            Some("phone-2"),
            "Replay",
            "ANDROID",
            "PHONE",
            "192.168.1.26",
            None,
            None,
            "[]",
            "ip:192.168.1.26",
        );
        assert!(matches!(replay, Err(DbError::InvalidPairingCode)));

        // Another caller with a valid new code CANNOT overwrite active device `phone-1`
        let (code2, _) = db.issue_pairing_code(None, "p_admin", 300).expect("code2");
        let hijack = db.claim_pairing_code_atomic(
            &code2,
            Some("phone-1"),
            "Attacker Phone",
            "ANDROID",
            "PHONE",
            "192.168.1.99",
            None,
            None,
            "[]",
            "ip:192.168.1.99",
        );
        assert!(matches!(hijack, Err(DbError::DeviceConflict)));

        // Device token authenticates properly, then fails immediately after revocation
        let principal = db
            .authenticate_device_token(&token)
            .expect("valid device token");
        assert!(!principal.is_admin());
        db.revoke_paired_device("phone-1").expect("revoke");
        assert!(matches!(
            db.authenticate_device_token(&token),
            Err(DbError::DeviceRevoked | DbError::InvalidCredentials)
        ));
    }

    #[test]
    fn test_legacy_v0_migration_upgrade_preserves_data_and_invalidates_plaintext_tokens() {
        let dir = tempfile::tempdir().expect("tempdir");
        let db_file = dir.path().join("legacy.db");
        {
            let conn = Connection::open(&db_file).expect("open legacy");
            conn.execute_batch(
                "CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL UNIQUE, password_hash TEXT NOT NULL, created_at INTEGER NOT NULL);
                 INSERT INTO users (username, password_hash, created_at) VALUES ('arnfinn', 'hash123', 1700000000);
                 CREATE TABLE paired_devices (id TEXT PRIMARY KEY, name TEXT NOT NULL, platform TEXT NOT NULL, ip TEXT NOT NULL, last_seen TEXT NOT NULL, paired_at INTEGER NOT NULL, token TEXT NOT NULL DEFAULT '');
                 INSERT INTO paired_devices (id, name, platform, ip, last_seen, paired_at, token) VALUES ('dev1', 'Old TV', 'Android TV', '192.168.1.10', 'Yesterday', 1700000000, 'ac_insecure_ts_token');",
            )
            .expect("seed legacy");
        }

        let upgraded = Database::open(&db_file).expect("upgrade legacy db");
        assert_eq!(
            upgraded.schema_version().expect("version"),
            migrations::LATEST_SCHEMA_VERSION
        );
        assert!(upgraded.has_users().expect("preserved user"));
        // Pre-migration backup file was created automatically
        assert!(db_file.with_extension("pre-migration-v0.bak").exists());
        // Legacy plaintext device token was revoked during upgrade
        let dev = upgraded
            .get_trusted_device("dev1")
            .expect("legacy device record");
        assert!(dev.revoked);
    }

    #[test]
    fn test_rc1_v4_to_v5_upgrade_and_stores() {
        let dir = tempfile::tempdir().expect("tempdir");
        let db_file = dir.path().join("rc1_v4.db");
        {
            let conn = Connection::open(&db_file).expect("open v4");
            conn.execute_batch(
                "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, applied_at INTEGER NOT NULL);
                 INSERT INTO schema_migrations (version, name, applied_at) VALUES (4, 'v4_aurasync_and_backups', 1700000000);
                 CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL UNIQUE, password_hash TEXT NOT NULL, role TEXT NOT NULL DEFAULT 'admin', default_profile_id TEXT NOT NULL DEFAULT 'p_admin', created_at INTEGER NOT NULL);
                 INSERT INTO users (username, password_hash, role, default_profile_id, created_at) VALUES ('owner', 'argon2hash', 'admin', 'p_admin', 1700000000);
                 CREATE TABLE server_config (id INTEGER PRIMARY KEY CHECK (id = 1), server_id TEXT NOT NULL DEFAULT 'core-1', setup_completed INTEGER NOT NULL DEFAULT 1, server_name TEXT NOT NULL DEFAULT 'Aura Home', jarvis_enabled INTEGER NOT NULL DEFAULT 0, musicbrainz_enabled INTEGER NOT NULL DEFAULT 1, tmdb_enabled INTEGER NOT NULL DEFAULT 0, tailscale_enabled INTEGER NOT NULL DEFAULT 0, tailscale_api_key TEXT, tmdb_api_key TEXT, music_dir TEXT, video_dir TEXT, backup_retention_count INTEGER NOT NULL DEFAULT 10);
                 INSERT INTO server_config (id, server_id, setup_completed, server_name) VALUES (1, 'core-rc1', 1, 'My RC1 Core');",
            )
            .expect("seed v4");
        }

        let db = Database::open(&db_file).expect("upgrade v4 -> v6");
        assert_eq!(db.schema_version().expect("version"), 6);
        assert!(db_file.with_extension("pre-migration-v4.bak").exists());
        assert!(db.has_users().expect("user preserved"));
        let cfg = db.get_server_config().expect("server_config");
        assert_eq!(cfg.server_id, "core-rc1");
        assert_eq!(cfg.server_name, "My RC1 Core");

        let j_cfg = db.get_jarvis_config().expect("jarvis_config");
        assert!(!j_cfg.enabled);
        assert_eq!(j_cfg.autonomy_mode, "monitor");

        let sh_cfg = db.get_smarthub_config().expect("smarthub_config");
        assert!(!sh_cfg.enabled);
        assert_eq!(sh_cfg.connection_state, "not_configured");
    }
}

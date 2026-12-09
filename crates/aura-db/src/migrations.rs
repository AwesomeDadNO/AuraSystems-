use crate::models::DbError;
use rand::RngCore;
use rusqlite::{params, Connection, Transaction};
use std::path::Path;

pub const LATEST_SCHEMA_VERSION: i64 = 6;

fn table_exists(tx: &Transaction<'_>, table: &str) -> Result<bool, DbError> {
    let count: i64 = tx.query_row(
        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?1",
        params![table],
        |row| row.get(0),
    )?;
    Ok(count > 0)
}

fn column_exists(tx: &Transaction<'_>, table: &str, col: &str) -> Result<bool, DbError> {
    let sql = format!("PRAGMA table_info({})", table);
    let mut stmt = tx.prepare(&sql)?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let name: String = row.get(1)?;
        if name.eq_ignore_ascii_case(col) {
            return Ok(true);
        }
    }
    Ok(false)
}

fn ensure_column(tx: &Transaction<'_>, table: &str, col: &str, def: &str) -> Result<(), DbError> {
    if !column_exists(tx, table, col)? {
        let sql = format!("ALTER TABLE {} ADD COLUMN {} {}", table, col, def);
        tx.execute(&sql, [])?;
    }
    Ok(())
}

fn generate_server_id() -> String {
    let mut bytes = [0u8; 8];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    format!("core-{}", hex::encode(bytes))
}

pub fn run_migrations(conn: &mut Connection, db_file_path: Option<&Path>) -> Result<(), DbError> {
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS schema_migrations (
            version INTEGER PRIMARY KEY,
            name TEXT NOT NULL,
            applied_at INTEGER NOT NULL
        );",
    )?;

    let current_version: i64 = conn.query_row(
        "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
        [],
        |row| row.get(0),
    )?;

    if current_version >= LATEST_SCHEMA_VERSION {
        return Ok(());
    }

    // Create pre-migration backup if upgrading an existing populated file-backed DB
    if let Some(path) = db_file_path {
        if path.exists() {
            let has_existing_tables: i64 = conn.query_row(
                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name != 'schema_migrations' AND name NOT LIKE 'sqlite_%'",
                [],
                |r| r.get(0),
            )?;
            if has_existing_tables > 0 {
                let backup_path =
                    path.with_extension(format!("pre-migration-v{}.bak", current_version));
                let mut dst = Connection::open(&backup_path)?;
                let backup = rusqlite::backup::Backup::new(conn, &mut dst)?;
                backup.run_to_completion(100, std::time::Duration::from_millis(5), None)?;
            }
        }
    }

    let now = time::OffsetDateTime::now_utc().unix_timestamp();

    if current_version < 1 {
        let tx = conn.transaction()?;
        apply_v1(&tx, now)?;
        tx.execute(
            "INSERT INTO schema_migrations (version, name, applied_at) VALUES (1, 'v1_core_identity_and_auth', ?1)",
            params![now],
        )?;
        tx.commit()?;
    }

    if current_version < 2 {
        let tx = conn.transaction()?;
        apply_v2(&tx)?;
        tx.execute(
            "INSERT INTO schema_migrations (version, name, applied_at) VALUES (2, 'v2_devices_pairing_and_guard', ?1)",
            params![now],
        )?;
        tx.commit()?;
    }

    if current_version < 3 {
        let tx = conn.transaction()?;
        apply_v3(&tx)?;
        tx.execute(
            "INSERT INTO schema_migrations (version, name, applied_at) VALUES (3, 'v3_media_libraries_and_artwork', ?1)",
            params![now],
        )?;
        tx.commit()?;
    }

    if current_version < 4 {
        let tx = conn.transaction()?;
        apply_v4(&tx)?;
        tx.execute(
            "INSERT INTO schema_migrations (version, name, applied_at) VALUES (4, 'v4_aurasync_and_backups', ?1)",
            params![now],
        )?;
        tx.commit()?;
    }

    if current_version < 5 {
        let tx = conn.transaction()?;
        apply_v5(&tx, now)?;
        tx.execute(
            "INSERT INTO schema_migrations (version, name, applied_at) VALUES (5, 'v5_jarvis_smarthub_and_updates', ?1)",
            params![now],
        )?;
        tx.commit()?;
    }

    if current_version < 6 {
        let tx = conn.transaction()?;
        apply_v6(&tx)?;
        tx.execute(
            "INSERT INTO schema_migrations (version, name, applied_at) VALUES (6, 'v6_direct_matter_and_jarvis_installer', ?1)",
            params![now],
        )?;
        tx.commit()?;
    }

    Ok(())
}

fn apply_v1(tx: &Transaction<'_>, now: i64) -> Result<(), DbError> {
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS users (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            username TEXT NOT NULL UNIQUE,
            password_hash TEXT NOT NULL,
            role TEXT NOT NULL DEFAULT 'user',
            default_profile_id TEXT NOT NULL DEFAULT 'p_admin',
            created_at INTEGER NOT NULL
        );",
    )?;
    ensure_column(tx, "users", "role", "TEXT NOT NULL DEFAULT 'admin'")?;
    ensure_column(
        tx,
        "users",
        "default_profile_id",
        "TEXT NOT NULL DEFAULT 'p_admin'",
    )?;

    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS profiles (
            id TEXT PRIMARY KEY,
            user_id INTEGER REFERENCES users(id) ON DELETE SET NULL,
            name TEXT NOT NULL,
            role TEXT NOT NULL DEFAULT 'MEMBER',
            avatar_key TEXT,
            is_kids INTEGER NOT NULL DEFAULT 0,
            preferences_json TEXT NOT NULL DEFAULT '{}',
            tmdb_rules_json TEXT NOT NULL DEFAULT '{}',
            aiostreams_json TEXT NOT NULL DEFAULT '{}',
            updated_at INTEGER NOT NULL
        );",
    )?;

    // Migrate legacy sessions table (had plaintext `token` PK) to hashed `token_hash`
    if table_exists(tx, "sessions")? && !column_exists(tx, "sessions", "token_hash")? {
        tx.execute_batch("DROP TABLE sessions;")?;
    }
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS sessions (
            token_hash TEXT PRIMARY KEY,
            user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
            profile_id TEXT NOT NULL DEFAULT 'p_admin',
            expires_at INTEGER NOT NULL,
            created_at INTEGER NOT NULL,
            revoked INTEGER NOT NULL DEFAULT 0
        );
        CREATE INDEX IF NOT EXISTS idx_sessions_user_expires ON sessions(user_id, expires_at);",
    )?;

    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS server_config (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            server_id TEXT NOT NULL DEFAULT '',
            setup_completed INTEGER NOT NULL DEFAULT 0,
            bootstrap_token_hash TEXT,
            server_name TEXT NOT NULL DEFAULT 'AuraServer',
            jarvis_enabled INTEGER NOT NULL DEFAULT 0,
            musicbrainz_enabled INTEGER NOT NULL DEFAULT 0,
            tmdb_enabled INTEGER NOT NULL DEFAULT 0,
            tailscale_enabled INTEGER NOT NULL DEFAULT 0,
            tailscale_api_key TEXT,
            tmdb_api_key TEXT,
            music_dir TEXT,
            video_dir TEXT,
            backup_retention_count INTEGER NOT NULL DEFAULT 10
        );",
    )?;
    ensure_column(tx, "server_config", "server_id", "TEXT NOT NULL DEFAULT ''")?;
    ensure_column(tx, "server_config", "bootstrap_token_hash", "TEXT")?;
    ensure_column(
        tx,
        "server_config",
        "musicbrainz_enabled",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(
        tx,
        "server_config",
        "tmdb_enabled",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(
        tx,
        "server_config",
        "tailscale_enabled",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(
        tx,
        "server_config",
        "backup_retention_count",
        "INTEGER NOT NULL DEFAULT 10",
    )?;

    let server_id = generate_server_id();
    tx.execute(
        "INSERT INTO server_config (id, server_id, setup_completed, server_name, jarvis_enabled)
         VALUES (1, ?1, 0, 'AuraServer', 0)
         ON CONFLICT(id) DO NOTHING;",
        params![server_id],
    )?;
    tx.execute(
        "UPDATE server_config SET server_id = ?1 WHERE id = 1 AND (server_id IS NULL OR server_id = '')",
        params![generate_server_id()],
    )?;

    // Ensure any pre-existing user has a corresponding profile
    let mut stmt = tx.prepare("SELECT id, username, default_profile_id, role FROM users")?;
    let existing_users: Vec<(i64, String, String, String)> = stmt
        .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)))?
        .collect::<Result<Vec<_>, _>>()?;
    drop(stmt);
    for (uid, uname, pid, urole) in existing_users {
        let prof_role = if urole == "admin" { "ADMIN" } else { "MEMBER" };
        tx.execute(
            "INSERT INTO profiles (id, user_id, name, role, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(id) DO NOTHING",
            params![pid, uid, uname, prof_role, now],
        )?;
    }

    Ok(())
}

fn apply_v2(tx: &Transaction<'_>) -> Result<(), DbError> {
    // Replace legacy plaintext pairing_codes table
    if table_exists(tx, "pairing_codes")? && !column_exists(tx, "pairing_codes", "code_hash")? {
        tx.execute_batch("DROP TABLE pairing_codes;")?;
    }
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS pairing_codes (
            id TEXT PRIMARY KEY,
            code_hash TEXT NOT NULL UNIQUE,
            created_by_user_id INTEGER,
            profile_id TEXT NOT NULL DEFAULT 'p_admin',
            attempts INTEGER NOT NULL DEFAULT 0,
            max_attempts INTEGER NOT NULL DEFAULT 5,
            expires_at INTEGER NOT NULL,
            created_at INTEGER NOT NULL,
            consumed INTEGER NOT NULL DEFAULT 0
        );
        CREATE TABLE IF NOT EXISTS pairing_rate_limits (
            scope_key TEXT PRIMARY KEY,
            failed_attempts INTEGER NOT NULL DEFAULT 0,
            cooldown_until INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL
        );",
    )?;

    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS paired_devices (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            platform TEXT NOT NULL,
            device_type TEXT NOT NULL DEFAULT 'CLIENT',
            ip TEXT NOT NULL,
            last_seen TEXT NOT NULL,
            last_seen_at INTEGER NOT NULL DEFAULT 0,
            paired_at INTEGER NOT NULL,
            token_hash TEXT NOT NULL DEFAULT '',
            token_expires_at INTEGER,
            public_key_spki BLOB,
            public_key_pin TEXT,
            shared_key_enc BLOB,
            capabilities_json TEXT NOT NULL DEFAULT '[]',
            protocol_version INTEGER NOT NULL DEFAULT 1,
            profile_id TEXT NOT NULL DEFAULT 'p_admin',
            role TEXT NOT NULL DEFAULT 'trusted_device',
            revoked INTEGER NOT NULL DEFAULT 0,
            revoked_at INTEGER,
            cert_der BLOB,
            cert_not_after INTEGER,
            epoch INTEGER NOT NULL DEFAULT 1
        );",
    )?;
    ensure_column(
        tx,
        "paired_devices",
        "device_type",
        "TEXT NOT NULL DEFAULT 'CLIENT'",
    )?;
    ensure_column(
        tx,
        "paired_devices",
        "last_seen_at",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(
        tx,
        "paired_devices",
        "token_hash",
        "TEXT NOT NULL DEFAULT ''",
    )?;
    ensure_column(tx, "paired_devices", "token_expires_at", "INTEGER")?;
    ensure_column(tx, "paired_devices", "public_key_spki", "BLOB")?;
    ensure_column(tx, "paired_devices", "public_key_pin", "TEXT")?;
    ensure_column(tx, "paired_devices", "shared_key_enc", "BLOB")?;
    ensure_column(
        tx,
        "paired_devices",
        "capabilities_json",
        "TEXT NOT NULL DEFAULT '[]'",
    )?;
    ensure_column(
        tx,
        "paired_devices",
        "protocol_version",
        "INTEGER NOT NULL DEFAULT 1",
    )?;
    ensure_column(
        tx,
        "paired_devices",
        "profile_id",
        "TEXT NOT NULL DEFAULT 'p_admin'",
    )?;
    ensure_column(
        tx,
        "paired_devices",
        "role",
        "TEXT NOT NULL DEFAULT 'trusted_device'",
    )?;
    ensure_column(
        tx,
        "paired_devices",
        "revoked",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(tx, "paired_devices", "revoked_at", "INTEGER")?;
    ensure_column(tx, "paired_devices", "cert_der", "BLOB")?;
    ensure_column(tx, "paired_devices", "cert_not_after", "INTEGER")?;
    ensure_column(tx, "paired_devices", "epoch", "INTEGER NOT NULL DEFAULT 1")?;

    // Invalidate any legacy insecure timestamp-derived plaintext tokens
    if column_exists(tx, "paired_devices", "token")? {
        tx.execute(
            "UPDATE paired_devices SET token = '', revoked = 1 WHERE token != ''",
            [],
        )?;
    }
    tx.execute_batch(
        "CREATE INDEX IF NOT EXISTS idx_paired_devices_token_hash ON paired_devices(token_hash, revoked);",
    )?;

    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS server_identity (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            ca_cert_pem TEXT NOT NULL,
            ca_key_enc BLOB NOT NULL,
            tls_cert_pem TEXT NOT NULL,
            tls_key_enc BLOB NOT NULL,
            spki_pin TEXT NOT NULL,
            not_before INTEGER NOT NULL,
            not_after INTEGER NOT NULL,
            rotated_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS guard_findings (
            id TEXT PRIMARY KEY,
            severity TEXT NOT NULL,
            component TEXT NOT NULL,
            title TEXT NOT NULL,
            description TEXT NOT NULL,
            remediation TEXT NOT NULL,
            created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS guard_events (
            id TEXT PRIMARY KEY,
            level TEXT NOT NULL DEFAULT 'INFO',
            event_type TEXT NOT NULL,
            message TEXT NOT NULL,
            local_only INTEGER NOT NULL DEFAULT 1,
            created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS jarvis_profiles (
            id TEXT PRIMARY KEY,
            enabled INTEGER NOT NULL DEFAULT 0,
            learned_patterns INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL
        );",
    )?;
    ensure_column(tx, "guard_events", "level", "TEXT NOT NULL DEFAULT 'INFO'")?;

    Ok(())
}

fn apply_v3(tx: &Transaction<'_>) -> Result<(), DbError> {
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS media_libraries (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            kind TEXT NOT NULL,
            root_path TEXT NOT NULL UNIQUE,
            available INTEGER NOT NULL DEFAULT 1,
            last_scan_at INTEGER,
            created_at INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS media_items (
            id TEXT PRIMARY KEY,
            library_id TEXT,
            path TEXT NOT NULL UNIQUE,
            file_name TEXT NOT NULL,
            media_type TEXT NOT NULL,
            extension TEXT NOT NULL,
            size_bytes INTEGER NOT NULL,
            modified_at INTEGER NOT NULL,
            available INTEGER NOT NULL DEFAULT 1,
            title TEXT,
            artist TEXT,
            album_artist TEXT,
            album TEXT,
            track_number INTEGER,
            disc_number INTEGER,
            year INTEGER,
            genre TEXT,
            duration_ms INTEGER,
            bitrate_kbps INTEGER,
            sample_rate_hz INTEGER,
            bit_depth INTEGER,
            codec TEXT,
            video_category TEXT,
            season INTEGER,
            episode INTEGER,
            episode_end INTEGER,
            height INTEGER,
            tmdb_id INTEGER,
            musicbrainz_id TEXT,
            overview TEXT,
            artwork_id TEXT,
            manual_classification INTEGER NOT NULL DEFAULT 0
        );",
    )?;
    ensure_column(tx, "media_items", "library_id", "TEXT")?;
    ensure_column(tx, "media_items", "available", "INTEGER NOT NULL DEFAULT 1")?;
    ensure_column(tx, "media_items", "album_artist", "TEXT")?;
    ensure_column(tx, "media_items", "track_number", "INTEGER")?;
    ensure_column(tx, "media_items", "disc_number", "INTEGER")?;
    ensure_column(tx, "media_items", "year", "INTEGER")?;
    ensure_column(tx, "media_items", "genre", "TEXT")?;
    ensure_column(tx, "media_items", "duration_ms", "INTEGER")?;
    ensure_column(tx, "media_items", "bitrate_kbps", "INTEGER")?;
    ensure_column(tx, "media_items", "sample_rate_hz", "INTEGER")?;
    ensure_column(tx, "media_items", "bit_depth", "INTEGER")?;
    ensure_column(tx, "media_items", "codec", "TEXT")?;
    ensure_column(tx, "media_items", "season", "INTEGER")?;
    ensure_column(tx, "media_items", "episode", "INTEGER")?;
    ensure_column(tx, "media_items", "episode_end", "INTEGER")?;
    ensure_column(tx, "media_items", "height", "INTEGER")?;
    ensure_column(tx, "media_items", "tmdb_id", "INTEGER")?;
    ensure_column(tx, "media_items", "musicbrainz_id", "TEXT")?;
    ensure_column(tx, "media_items", "overview", "TEXT")?;
    ensure_column(tx, "media_items", "artwork_id", "TEXT")?;
    ensure_column(
        tx,
        "media_items",
        "manual_classification",
        "INTEGER NOT NULL DEFAULT 0",
    )?;

    tx.execute_batch(
        "CREATE INDEX IF NOT EXISTS idx_media_type_cat ON media_items(media_type, video_category, available);
         CREATE INDEX IF NOT EXISTS idx_media_artist_album ON media_items(artist, album);
         CREATE INDEX IF NOT EXISTS idx_media_title ON media_items(title);
         CREATE TABLE IF NOT EXISTS media_artwork (
            id TEXT PRIMARY KEY,
            media_id TEXT,
            mime_type TEXT NOT NULL,
            data BLOB NOT NULL,
            width INTEGER,
            height INTEGER,
            sha256 TEXT NOT NULL,
            created_at INTEGER NOT NULL
         );
         CREATE TABLE IF NOT EXISTS metadata_cache (
            cache_key TEXT PRIMARY KEY,
            provider TEXT NOT NULL,
            payload_json TEXT NOT NULL,
            confidence REAL NOT NULL DEFAULT 1.0,
            fetched_at INTEGER NOT NULL
         );",
    )?;

    Ok(())
}

fn apply_v4(tx: &Transaction<'_>) -> Result<(), DbError> {
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS playlists (
            id TEXT PRIMARY KEY,
            profile_id TEXT NOT NULL,
            title TEXT NOT NULL,
            description TEXT NOT NULL DEFAULT '',
            revision INTEGER NOT NULL DEFAULT 1,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0
        );
        CREATE INDEX IF NOT EXISTS idx_playlists_profile ON playlists(profile_id, deleted);

        CREATE TABLE IF NOT EXISTS playlist_items (
            id TEXT PRIMARY KEY,
            playlist_id TEXT NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
            position INTEGER NOT NULL,
            media_id TEXT NOT NULL,
            title TEXT NOT NULL,
            artist TEXT NOT NULL DEFAULT '',
            album TEXT NOT NULL DEFAULT '',
            duration_ms INTEGER NOT NULL DEFAULT 0,
            source TEXT NOT NULL DEFAULT 'local',
            updated_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_playlist_items_order ON playlist_items(playlist_id, position);

        CREATE TABLE IF NOT EXISTS favorites (
            profile_id TEXT NOT NULL,
            entity_type TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            title TEXT,
            artist TEXT,
            liked INTEGER NOT NULL DEFAULT 1,
            revision INTEGER NOT NULL DEFAULT 1,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (profile_id, entity_type, entity_id)
        );

        CREATE TABLE IF NOT EXISTS watch_progress (
            profile_id TEXT NOT NULL,
            media_id TEXT NOT NULL,
            media_type TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '',
            season INTEGER,
            episode INTEGER,
            position_ms INTEGER NOT NULL,
            duration_ms INTEGER NOT NULL,
            status TEXT NOT NULL,
            revision INTEGER NOT NULL DEFAULT 1,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (profile_id, media_id)
        );
        CREATE INDEX IF NOT EXISTS idx_watch_progress_profile ON watch_progress(profile_id, updated_at DESC);

        CREATE TABLE IF NOT EXISTS watchlists (
            profile_id TEXT NOT NULL,
            media_id TEXT NOT NULL,
            media_type TEXT NOT NULL,
            saved INTEGER NOT NULL DEFAULT 1,
            revision INTEGER NOT NULL DEFAULT 1,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (profile_id, media_id)
        );

        CREATE TABLE IF NOT EXISTS sync_revisions (
            revision INTEGER PRIMARY KEY AUTOINCREMENT,
            profile_id TEXT NOT NULL,
            entity_type TEXT NOT NULL,
            entity_id TEXT NOT NULL,
            operation TEXT NOT NULL,
            payload_json TEXT NOT NULL,
            source_device_id TEXT,
            timestamp_ms INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_sync_revisions_profile ON sync_revisions(profile_id, revision);
        CREATE INDEX IF NOT EXISTS idx_sync_revisions_ts ON sync_revisions(profile_id, timestamp_ms);

        CREATE TABLE IF NOT EXISTS sync_snapshots (
            profile_id TEXT PRIMARY KEY,
            schema_version INTEGER NOT NULL DEFAULT 1,
            snapshot_json TEXT NOT NULL,
            revision INTEGER NOT NULL DEFAULT 1,
            updated_at_ms INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS backup_records (
            id TEXT PRIMARY KEY,
            filename TEXT NOT NULL UNIQUE,
            size_bytes INTEGER NOT NULL,
            sha256 TEXT NOT NULL,
            encrypted INTEGER NOT NULL,
            format_version INTEGER NOT NULL,
            reason TEXT NOT NULL,
            status TEXT NOT NULL,
            created_at INTEGER NOT NULL
        );",
    )?;
    Ok(())
}

fn apply_v5(tx: &Transaction<'_>, now: i64) -> Result<(), DbError> {
    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS jarvis_config (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            enabled INTEGER NOT NULL DEFAULT 0,
            autonomy_mode TEXT NOT NULL DEFAULT 'monitor',
            active_model_id TEXT,
            runtime_backend TEXT NOT NULL DEFAULT 'auto',
            runtime_endpoint TEXT NOT NULL DEFAULT 'http://127.0.0.1:8091',
            runtime_binary_path TEXT,
            models_dir TEXT,
            max_context_tokens INTEGER NOT NULL DEFAULT 4096,
            inference_timeout_ms INTEGER NOT NULL DEFAULT 15000,
            max_queue_depth INTEGER NOT NULL DEFAULT 8,
            learning_started_at INTEGER NOT NULL,
            min_learning_events INTEGER NOT NULL DEFAULT 20,
            baseline_frozen INTEGER NOT NULL DEFAULT 0,
            conversation_retention_days INTEGER NOT NULL DEFAULT 30,
            event_retention_days INTEGER NOT NULL DEFAULT 90,
            updated_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS jarvis_models (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            tier TEXT NOT NULL,
            filename TEXT NOT NULL,
            local_path TEXT,
            expected_sha256 TEXT NOT NULL,
            verified_sha256 TEXT,
            size_bytes INTEGER NOT NULL DEFAULT 0,
            min_ram_gb INTEGER NOT NULL,
            quantization TEXT NOT NULL,
            context_length INTEGER NOT NULL,
            provenance_url TEXT NOT NULL,
            license TEXT NOT NULL,
            installed INTEGER NOT NULL DEFAULT 0,
            verified INTEGER NOT NULL DEFAULT 0,
            verified_at INTEGER
        );

        CREATE TABLE IF NOT EXISTS jarvis_baselines (
            metric_key TEXT NOT NULL,
            subject_id TEXT NOT NULL DEFAULT 'global',
            sample_count INTEGER NOT NULL DEFAULT 0,
            mean REAL NOT NULL DEFAULT 0.0,
            m2 REAL NOT NULL DEFAULT 0.0,
            histogram_json TEXT NOT NULL DEFAULT '{}',
            false_positive_adjustments INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL,
            PRIMARY KEY (metric_key, subject_id)
        );

        CREATE TABLE IF NOT EXISTS jarvis_security_events (
            id TEXT PRIMARY KEY,
            category TEXT NOT NULL,
            severity TEXT NOT NULL,
            source TEXT NOT NULL,
            subject_id TEXT,
            title TEXT NOT NULL,
            summary TEXT NOT NULL,
            evidence_json TEXT NOT NULL DEFAULT '{}',
            anomaly_score REAL NOT NULL DEFAULT 0.0,
            baseline_confidence REAL NOT NULL DEFAULT 0.0,
            recommended_action TEXT,
            status TEXT NOT NULL DEFAULT 'open',
            dedup_key TEXT,
            occurrence_count INTEGER NOT NULL DEFAULT 1,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_jarvis_events_status ON jarvis_security_events(status, created_at DESC);
        CREATE INDEX IF NOT EXISTS idx_jarvis_events_dedup ON jarvis_security_events(dedup_key);

        CREATE TABLE IF NOT EXISTS jarvis_conversations (
            id TEXT PRIMARY KEY,
            user_id INTEGER,
            profile_id TEXT NOT NULL,
            title TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_jarvis_conv_profile ON jarvis_conversations(profile_id, updated_at DESC);

        CREATE TABLE IF NOT EXISTS jarvis_messages (
            id TEXT PRIMARY KEY,
            conversation_id TEXT NOT NULL REFERENCES jarvis_conversations(id) ON DELETE CASCADE,
            role TEXT NOT NULL,
            content TEXT NOT NULL,
            citations_json TEXT NOT NULL DEFAULT '[]',
            inference_backend TEXT NOT NULL,
            latency_ms INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_jarvis_msg_conv ON jarvis_messages(conversation_id, created_at ASC);

        CREATE TABLE IF NOT EXISTS jarvis_remediations (
            id TEXT PRIMARY KEY,
            event_id TEXT,
            action_type TEXT NOT NULL,
            risk_level TEXT NOT NULL,
            autonomy_mode TEXT NOT NULL,
            status TEXT NOT NULL,
            target_id TEXT,
            parameters_json TEXT NOT NULL DEFAULT '{}',
            explanation TEXT NOT NULL,
            recovery_backup_id TEXT,
            validation_report_json TEXT NOT NULL DEFAULT '{}',
            approved_by TEXT,
            created_at INTEGER NOT NULL,
            executed_at INTEGER,
            completed_at INTEGER
        );
        CREATE INDEX IF NOT EXISTS idx_jarvis_remediations_status ON jarvis_remediations(status, created_at DESC);

        CREATE TABLE IF NOT EXISTS jarvis_audit_log (
            id TEXT PRIMARY KEY,
            actor TEXT NOT NULL,
            action TEXT NOT NULL,
            target TEXT,
            outcome TEXT NOT NULL,
            details_json TEXT NOT NULL DEFAULT '{}',
            created_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_jarvis_audit_ts ON jarvis_audit_log(created_at DESC);

        CREATE TABLE IF NOT EXISTS jarvis_notifications (
            id TEXT PRIMARY KEY,
            severity TEXT NOT NULL,
            title TEXT NOT NULL,
            body TEXT NOT NULL,
            dedup_key TEXT NOT NULL,
            event_id TEXT,
            remediation_id TEXT,
            read INTEGER NOT NULL DEFAULT 0,
            occurrence_count INTEGER NOT NULL DEFAULT 1,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_jarvis_notif_dedup ON jarvis_notifications(dedup_key, read);

        CREATE TABLE IF NOT EXISTS smarthub_config (
            id INTEGER PRIMARY KEY CHECK (id = 1),
            enabled INTEGER NOT NULL DEFAULT 0,
            provider TEXT NOT NULL DEFAULT 'home_assistant',
            base_url TEXT NOT NULL DEFAULT '',
            encrypted_token BLOB,
            verify_tls INTEGER NOT NULL DEFAULT 1,
            connection_state TEXT NOT NULL DEFAULT 'not_configured',
            ha_version TEXT,
            location_name TEXT,
            matter_via_ha_detected INTEGER NOT NULL DEFAULT 0,
            matter_entity_count INTEGER NOT NULL DEFAULT 0,
            last_sync_at INTEGER,
            last_error TEXT,
            updated_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS smarthub_rooms (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            icon TEXT,
            sort_order INTEGER NOT NULL DEFAULT 0,
            source TEXT NOT NULL DEFAULT 'home_assistant',
            updated_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS smarthub_entities (
            entity_id TEXT PRIMARY KEY,
            domain TEXT NOT NULL,
            device_kind TEXT NOT NULL,
            friendly_name TEXT NOT NULL,
            room_id TEXT,
            room_name TEXT,
            protocol_source TEXT NOT NULL DEFAULT 'home_assistant',
            available INTEGER NOT NULL DEFAULT 1,
            is_security_sensitive INTEGER NOT NULL DEFAULT 0,
            state TEXT NOT NULL,
            capabilities_json TEXT NOT NULL DEFAULT '[]',
            attributes_json TEXT NOT NULL DEFAULT '{}',
            last_changed_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_smarthub_entities_room ON smarthub_entities(room_id, device_kind);

        CREATE TABLE IF NOT EXISTS smarthub_profile_prefs (
            profile_id TEXT PRIMARY KEY,
            favorite_entities_json TEXT NOT NULL DEFAULT '[]',
            pinned_scenes_json TEXT NOT NULL DEFAULT '[]',
            room_order_json TEXT NOT NULL DEFAULT '[]',
            hidden_entities_json TEXT NOT NULL DEFAULT '[]',
            dashboard_cards_json TEXT NOT NULL DEFAULT '[]',
            revision INTEGER NOT NULL DEFAULT 1,
            updated_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS system_update_records (
            id TEXT PRIMARY KEY,
            version TEXT NOT NULL,
            channel TEXT NOT NULL,
            platform TEXT NOT NULL,
            arch TEXT NOT NULL,
            artifact_sha256 TEXT NOT NULL,
            manifest_signature_valid INTEGER NOT NULL,
            recovery_backup_id TEXT,
            status TEXT NOT NULL,
            notes TEXT NOT NULL DEFAULT '',
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );",
    )?;

    tx.execute(
        "INSERT OR IGNORE INTO jarvis_config (
            id, enabled, autonomy_mode, runtime_backend, runtime_endpoint,
            max_context_tokens, inference_timeout_ms, max_queue_depth,
            learning_started_at, min_learning_events, baseline_frozen,
            conversation_retention_days, event_retention_days, updated_at
        ) VALUES (1, 0, 'monitor', 'auto', 'http://127.0.0.1:8091', 4096, 15000, 8, ?1, 20, 0, 30, 90, ?1)",
        params![now],
    )?;

    tx.execute(
        "INSERT OR IGNORE INTO smarthub_config (
            id, enabled, provider, base_url, verify_tls, connection_state, updated_at
        ) VALUES (1, 0, 'home_assistant', '', 1, 'not_configured', ?1)",
        params![now],
    )?;

    Ok(())
}

fn apply_v6(tx: &Transaction<'_>) -> Result<(), DbError> {
    ensure_column(
        tx,
        "jarvis_models",
        "download_url",
        "TEXT NOT NULL DEFAULT ''",
    )?;
    ensure_column(
        tx,
        "jarvis_models",
        "recommended",
        "INTEGER NOT NULL DEFAULT 0",
    )?;

    ensure_column(
        tx,
        "smarthub_config",
        "ha_enabled",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(
        tx,
        "smarthub_config",
        "direct_matter_enabled",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(
        tx,
        "smarthub_config",
        "direct_matter_state",
        "TEXT NOT NULL DEFAULT 'disabled'",
    )?;
    ensure_column(
        tx,
        "smarthub_config",
        "direct_matter_fabric_label",
        "TEXT NOT NULL DEFAULT 'AuraCore'",
    )?;
    ensure_column(
        tx,
        "smarthub_config",
        "direct_matter_nodes_count",
        "INTEGER NOT NULL DEFAULT 0",
    )?;
    ensure_column(tx, "smarthub_config", "direct_matter_last_error", "TEXT")?;

    tx.execute(
        "UPDATE smarthub_config SET ha_enabled = enabled WHERE ha_enabled = 0 AND enabled = 1",
        [],
    )?;

    tx.execute_batch(
        "CREATE TABLE IF NOT EXISTS matter_nodes (
            node_id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            vendor_name TEXT NOT NULL DEFAULT '',
            product_name TEXT NOT NULL DEFAULT '',
            serial_number TEXT,
            room_id TEXT,
            room_name TEXT,
            transport TEXT NOT NULL DEFAULT 'ip',
            available INTEGER NOT NULL DEFAULT 1,
            multi_admin_fabrics INTEGER NOT NULL DEFAULT 1,
            endpoints_json TEXT NOT NULL DEFAULT '[]',
            commissioned_at INTEGER NOT NULL,
            last_seen_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        );

        CREATE TABLE IF NOT EXISTS matter_discovered_peers (
            instance_name TEXT PRIMARY KEY,
            service_type TEXT NOT NULL,
            hostname TEXT NOT NULL,
            port INTEGER NOT NULL,
            discriminator INTEGER,
            vendor_id INTEGER,
            product_id INTEGER,
            thread_network_name TEXT,
            thread_version TEXT,
            txt_json TEXT NOT NULL DEFAULT '{}',
            discovered_at INTEGER NOT NULL
        );",
    )?;

    Ok(())
}

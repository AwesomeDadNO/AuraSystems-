use crate::{
    Database, DbError, SmartHubConfigRecord, SmartHubEntityRecord, SmartHubProfilePrefsRecord,
    SmartHubRoomRecord,
};
use rusqlite::{params, OptionalExtension};

impl Database {
    pub fn get_smarthub_config(&self) -> Result<SmartHubConfigRecord, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT enabled, provider, base_url, encrypted_token, verify_tls, connection_state,
                    ha_version, location_name, matter_via_ha_detected, matter_entity_count,
                    last_sync_at, last_error, updated_at
             FROM smarthub_config WHERE id = 1",
            [],
            |row| {
                Ok(SmartHubConfigRecord {
                    enabled: row.get::<_, i64>(0)? != 0,
                    provider: row.get(1)?,
                    base_url: row.get(2)?,
                    encrypted_token: row.get(3)?,
                    verify_tls: row.get::<_, i64>(4)? != 0,
                    connection_state: row.get(5)?,
                    ha_version: row.get(6)?,
                    location_name: row.get(7)?,
                    matter_via_ha_detected: row.get::<_, i64>(8)? != 0,
                    matter_entity_count: row.get::<_, i64>(9)?.max(0) as usize,
                    last_sync_at: row.get(10)?,
                    last_error: row.get(11)?,
                    updated_at: row.get(12)?,
                })
            },
        )
        .map_err(DbError::from)
    }

    pub fn update_smarthub_config(&self, cfg: &SmartHubConfigRecord) -> Result<(), DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE smarthub_config SET
                enabled = ?1,
                provider = ?2,
                base_url = ?3,
                encrypted_token = ?4,
                verify_tls = ?5,
                connection_state = ?6,
                ha_version = ?7,
                location_name = ?8,
                matter_via_ha_detected = ?9,
                matter_entity_count = ?10,
                last_sync_at = ?11,
                last_error = ?12,
                updated_at = ?13
             WHERE id = 1",
            params![
                if cfg.enabled { 1i64 } else { 0i64 },
                cfg.provider,
                cfg.base_url,
                cfg.encrypted_token,
                if cfg.verify_tls { 1i64 } else { 0i64 },
                cfg.connection_state,
                cfg.ha_version,
                cfg.location_name,
                if cfg.matter_via_ha_detected {
                    1i64
                } else {
                    0i64
                },
                cfg.matter_entity_count as i64,
                cfg.last_sync_at,
                cfg.last_error,
                now,
            ],
        )?;
        Ok(())
    }

    pub fn replace_smarthub_rooms(&self, rooms: &[SmartHubRoomRecord]) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM smarthub_rooms", [])?;
        for r in rooms {
            tx.execute(
                "INSERT INTO smarthub_rooms (id, name, icon, sort_order, source, updated_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                params![r.id, r.name, r.icon, r.sort_order, r.source, r.updated_at],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn list_smarthub_rooms(&self) -> Result<Vec<SmartHubRoomRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, name, icon, sort_order, source, updated_at
             FROM smarthub_rooms ORDER BY sort_order ASC, name ASC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(SmartHubRoomRecord {
                id: row.get(0)?,
                name: row.get(1)?,
                icon: row.get(2)?,
                sort_order: row.get(3)?,
                source: row.get(4)?,
                updated_at: row.get(5)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn replace_smarthub_entities(
        &self,
        entities: &[SmartHubEntityRecord],
    ) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM smarthub_entities", [])?;
        for e in entities {
            tx.execute(
                "INSERT INTO smarthub_entities (
                    entity_id, domain, device_kind, friendly_name, room_id, room_name,
                    protocol_source, available, is_security_sensitive, state,
                    capabilities_json, attributes_json, last_changed_at, updated_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)",
                params![
                    e.entity_id,
                    e.domain,
                    e.device_kind,
                    e.friendly_name,
                    e.room_id,
                    e.room_name,
                    e.protocol_source,
                    if e.available { 1i64 } else { 0i64 },
                    if e.is_security_sensitive { 1i64 } else { 0i64 },
                    e.state,
                    e.capabilities_json,
                    e.attributes_json,
                    e.last_changed_at,
                    e.updated_at,
                ],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn upsert_smarthub_entity(&self, e: &SmartHubEntityRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO smarthub_entities (
                entity_id, domain, device_kind, friendly_name, room_id, room_name,
                protocol_source, available, is_security_sensitive, state,
                capabilities_json, attributes_json, last_changed_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
             ON CONFLICT(entity_id) DO UPDATE SET
                domain = excluded.domain,
                device_kind = excluded.device_kind,
                friendly_name = excluded.friendly_name,
                room_id = COALESCE(excluded.room_id, smarthub_entities.room_id),
                room_name = COALESCE(excluded.room_name, smarthub_entities.room_name),
                protocol_source = excluded.protocol_source,
                available = excluded.available,
                is_security_sensitive = excluded.is_security_sensitive,
                state = excluded.state,
                capabilities_json = excluded.capabilities_json,
                attributes_json = excluded.attributes_json,
                last_changed_at = excluded.last_changed_at,
                updated_at = excluded.updated_at",
            params![
                e.entity_id,
                e.domain,
                e.device_kind,
                e.friendly_name,
                e.room_id,
                e.room_name,
                e.protocol_source,
                if e.available { 1i64 } else { 0i64 },
                if e.is_security_sensitive { 1i64 } else { 0i64 },
                e.state,
                e.capabilities_json,
                e.attributes_json,
                e.last_changed_at,
                e.updated_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_smarthub_entities(&self) -> Result<Vec<SmartHubEntityRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT entity_id, domain, device_kind, friendly_name, room_id, room_name,
                    protocol_source, available, is_security_sensitive, state,
                    capabilities_json, attributes_json, last_changed_at, updated_at
             FROM smarthub_entities ORDER BY room_name ASC, friendly_name ASC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(SmartHubEntityRecord {
                entity_id: row.get(0)?,
                domain: row.get(1)?,
                device_kind: row.get(2)?,
                friendly_name: row.get(3)?,
                room_id: row.get(4)?,
                room_name: row.get(5)?,
                protocol_source: row.get(6)?,
                available: row.get::<_, i64>(7)? != 0,
                is_security_sensitive: row.get::<_, i64>(8)? != 0,
                state: row.get(9)?,
                capabilities_json: row.get(10)?,
                attributes_json: row.get(11)?,
                last_changed_at: row.get(12)?,
                updated_at: row.get(13)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn get_smarthub_entity(
        &self,
        entity_id: &str,
    ) -> Result<Option<SmartHubEntityRecord>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT entity_id, domain, device_kind, friendly_name, room_id, room_name,
                    protocol_source, available, is_security_sensitive, state,
                    capabilities_json, attributes_json, last_changed_at, updated_at
             FROM smarthub_entities WHERE entity_id = ?1",
            params![entity_id],
            |row| {
                Ok(SmartHubEntityRecord {
                    entity_id: row.get(0)?,
                    domain: row.get(1)?,
                    device_kind: row.get(2)?,
                    friendly_name: row.get(3)?,
                    room_id: row.get(4)?,
                    room_name: row.get(5)?,
                    protocol_source: row.get(6)?,
                    available: row.get::<_, i64>(7)? != 0,
                    is_security_sensitive: row.get::<_, i64>(8)? != 0,
                    state: row.get(9)?,
                    capabilities_json: row.get(10)?,
                    attributes_json: row.get(11)?,
                    last_changed_at: row.get(12)?,
                    updated_at: row.get(13)?,
                })
            },
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn get_smarthub_profile_prefs(
        &self,
        profile_id: &str,
    ) -> Result<SmartHubProfilePrefsRecord, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        let row = conn
            .query_row(
                "SELECT profile_id, favorite_entities_json, pinned_scenes_json, room_order_json,
                        hidden_entities_json, dashboard_cards_json, revision, updated_at
                 FROM smarthub_profile_prefs WHERE profile_id = ?1",
                params![profile_id],
                |row| {
                    Ok(SmartHubProfilePrefsRecord {
                        profile_id: row.get(0)?,
                        favorite_entities_json: row.get(1)?,
                        pinned_scenes_json: row.get(2)?,
                        room_order_json: row.get(3)?,
                        hidden_entities_json: row.get(4)?,
                        dashboard_cards_json: row.get(5)?,
                        revision: row.get(6)?,
                        updated_at: row.get(7)?,
                    })
                },
            )
            .optional()?;
        Ok(row.unwrap_or_else(|| SmartHubProfilePrefsRecord {
            profile_id: profile_id.to_string(),
            favorite_entities_json: "[]".to_string(),
            pinned_scenes_json: "[]".to_string(),
            room_order_json: "[]".to_string(),
            hidden_entities_json: "[]".to_string(),
            dashboard_cards_json: "[]".to_string(),
            revision: 1,
            updated_at: now,
        }))
    }

    pub fn upsert_smarthub_profile_prefs(
        &self,
        prefs: &SmartHubProfilePrefsRecord,
    ) -> Result<SmartHubProfilePrefsRecord, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO smarthub_profile_prefs (
                profile_id, favorite_entities_json, pinned_scenes_json, room_order_json,
                hidden_entities_json, dashboard_cards_json, revision, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, 1, ?7)
             ON CONFLICT(profile_id) DO UPDATE SET
                favorite_entities_json = excluded.favorite_entities_json,
                pinned_scenes_json = excluded.pinned_scenes_json,
                room_order_json = excluded.room_order_json,
                hidden_entities_json = excluded.hidden_entities_json,
                dashboard_cards_json = excluded.dashboard_cards_json,
                revision = smarthub_profile_prefs.revision + 1,
                updated_at = excluded.updated_at",
            params![
                prefs.profile_id,
                prefs.favorite_entities_json,
                prefs.pinned_scenes_json,
                prefs.room_order_json,
                prefs.hidden_entities_json,
                prefs.dashboard_cards_json,
                now,
            ],
        )?;
        drop(conn);
        self.get_smarthub_profile_prefs(&prefs.profile_id)
    }
}

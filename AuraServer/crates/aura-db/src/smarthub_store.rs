use crate::{
    Database, DbError, MatterDiscoveredPeerRecord, MatterNodeRecord, SmartHubConfigRecord,
    SmartHubEntityRecord, SmartHubProfilePrefsRecord, SmartHubRoomRecord,
};
use rusqlite::{params, OptionalExtension};

impl Database {
    pub fn get_smarthub_config(&self) -> Result<SmartHubConfigRecord, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT enabled, ha_enabled, provider, base_url, encrypted_token, verify_tls, connection_state,
                    ha_version, location_name, matter_via_ha_detected, matter_entity_count,
                    direct_matter_enabled, direct_matter_state, direct_matter_fabric_label,
                    direct_matter_nodes_count, direct_matter_last_error,
                    last_sync_at, last_error, updated_at
             FROM smarthub_config WHERE id = 1",
            [],
            |row| {
                Ok(SmartHubConfigRecord {
                    enabled: row.get::<_, i64>(0)? != 0,
                    ha_enabled: row.get::<_, i64>(1)? != 0,
                    provider: row.get(2)?,
                    base_url: row.get(3)?,
                    encrypted_token: row.get(4)?,
                    verify_tls: row.get::<_, i64>(5)? != 0,
                    connection_state: row.get(6)?,
                    ha_version: row.get(7)?,
                    location_name: row.get(8)?,
                    matter_via_ha_detected: row.get::<_, i64>(9)? != 0,
                    matter_entity_count: row.get::<_, i64>(10)?.max(0) as usize,
                    direct_matter_enabled: row.get::<_, i64>(11)? != 0,
                    direct_matter_state: row.get(12)?,
                    direct_matter_fabric_label: row.get(13)?,
                    direct_matter_nodes_count: row.get::<_, i64>(14)?.max(0) as usize,
                    direct_matter_last_error: row.get(15)?,
                    last_sync_at: row.get(16)?,
                    last_error: row.get(17)?,
                    updated_at: row.get(18)?,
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
                ha_enabled = ?2,
                provider = ?3,
                base_url = ?4,
                encrypted_token = ?5,
                verify_tls = ?6,
                connection_state = ?7,
                ha_version = ?8,
                location_name = ?9,
                matter_via_ha_detected = ?10,
                matter_entity_count = ?11,
                direct_matter_enabled = ?12,
                direct_matter_state = ?13,
                direct_matter_fabric_label = ?14,
                direct_matter_nodes_count = ?15,
                direct_matter_last_error = ?16,
                last_sync_at = ?17,
                last_error = ?18,
                updated_at = ?19
             WHERE id = 1",
            params![
                if cfg.enabled || cfg.ha_enabled || cfg.direct_matter_enabled {
                    1i64
                } else {
                    0i64
                },
                if cfg.ha_enabled { 1i64 } else { 0i64 },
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
                if cfg.direct_matter_enabled {
                    1i64
                } else {
                    0i64
                },
                cfg.direct_matter_state,
                cfg.direct_matter_fabric_label,
                cfg.direct_matter_nodes_count as i64,
                cfg.direct_matter_last_error,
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

    pub fn replace_smarthub_entities_by_sources(
        &self,
        sources: &[&str],
        entities: &[SmartHubEntityRecord],
    ) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        for src in sources {
            tx.execute(
                "DELETE FROM smarthub_entities WHERE protocol_source = ?1",
                params![src],
            )?;
        }
        for e in entities {
            tx.execute(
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
        }
        tx.commit()?;
        Ok(())
    }

    pub fn replace_smarthub_entities(
        &self,
        entities: &[SmartHubEntityRecord],
    ) -> Result<(), DbError> {
        self.replace_smarthub_entities_by_sources(&["home_assistant", "matter_via_ha"], entities)
    }

    pub fn upsert_matter_node(&self, n: &MatterNodeRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO matter_nodes (
                node_id, name, vendor_name, product_name, serial_number, room_id, room_name,
                transport, available, multi_admin_fabrics, endpoints_json,
                commissioned_at, last_seen_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)
             ON CONFLICT(node_id) DO UPDATE SET
                name = excluded.name,
                vendor_name = excluded.vendor_name,
                product_name = excluded.product_name,
                serial_number = COALESCE(excluded.serial_number, matter_nodes.serial_number),
                room_id = COALESCE(excluded.room_id, matter_nodes.room_id),
                room_name = COALESCE(excluded.room_name, matter_nodes.room_name),
                transport = excluded.transport,
                available = excluded.available,
                multi_admin_fabrics = excluded.multi_admin_fabrics,
                endpoints_json = excluded.endpoints_json,
                last_seen_at = excluded.last_seen_at,
                updated_at = excluded.updated_at",
            params![
                n.node_id,
                n.name,
                n.vendor_name,
                n.product_name,
                n.serial_number,
                n.room_id,
                n.room_name,
                n.transport,
                if n.available { 1i64 } else { 0i64 },
                n.multi_admin_fabrics,
                n.endpoints_json,
                n.commissioned_at,
                n.last_seen_at,
                n.updated_at,
            ],
        )?;
        Ok(())
    }

    pub fn list_matter_nodes(&self) -> Result<Vec<MatterNodeRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT node_id, name, vendor_name, product_name, serial_number, room_id, room_name,
                    transport, available, multi_admin_fabrics, endpoints_json,
                    commissioned_at, last_seen_at, updated_at
             FROM matter_nodes ORDER BY commissioned_at DESC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(MatterNodeRecord {
                node_id: row.get(0)?,
                name: row.get(1)?,
                vendor_name: row.get(2)?,
                product_name: row.get(3)?,
                serial_number: row.get(4)?,
                room_id: row.get(5)?,
                room_name: row.get(6)?,
                transport: row.get(7)?,
                available: row.get::<_, i64>(8)? != 0,
                multi_admin_fabrics: row.get(9)?,
                endpoints_json: row.get(10)?,
                commissioned_at: row.get(11)?,
                last_seen_at: row.get(12)?,
                updated_at: row.get(13)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn delete_matter_node(&self, node_id: &str) -> Result<bool, DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let prefix = format!("matter.{}.%", node_id);
        tx.execute(
            "DELETE FROM smarthub_entities WHERE protocol_source = 'direct_matter' AND entity_id LIKE ?1",
            params![prefix],
        )?;
        let n = tx.execute(
            "DELETE FROM matter_nodes WHERE node_id = ?1",
            params![node_id],
        )?;
        tx.commit()?;
        Ok(n > 0)
    }

    pub fn replace_matter_discovered_peers(
        &self,
        peers: &[MatterDiscoveredPeerRecord],
    ) -> Result<(), DbError> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        tx.execute("DELETE FROM matter_discovered_peers", [])?;
        for p in peers {
            tx.execute(
                "INSERT INTO matter_discovered_peers (
                    instance_name, service_type, hostname, port, discriminator,
                    vendor_id, product_id, thread_network_name, thread_version, txt_json, discovered_at
                 ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)",
                params![
                    p.instance_name,
                    p.service_type,
                    p.hostname,
                    p.port as i64,
                    p.discriminator,
                    p.vendor_id,
                    p.product_id,
                    p.thread_network_name,
                    p.thread_version,
                    p.txt_json,
                    p.discovered_at,
                ],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn list_matter_discovered_peers(&self) -> Result<Vec<MatterDiscoveredPeerRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT instance_name, service_type, hostname, port, discriminator,
                    vendor_id, product_id, thread_network_name, thread_version, txt_json, discovered_at
             FROM matter_discovered_peers ORDER BY service_type ASC, instance_name ASC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(MatterDiscoveredPeerRecord {
                instance_name: row.get(0)?,
                service_type: row.get(1)?,
                hostname: row.get(2)?,
                port: row.get::<_, i64>(3)?.max(0) as u16,
                discriminator: row.get(4)?,
                vendor_id: row.get(5)?,
                product_id: row.get(6)?,
                thread_network_name: row.get(7)?,
                thread_version: row.get(8)?,
                txt_json: row.get(9)?,
                discovered_at: row.get(10)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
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

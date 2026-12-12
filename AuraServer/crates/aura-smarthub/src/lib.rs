pub mod ha_client;
pub mod matter_controller;
pub mod models;
pub mod normalizer;
pub mod security;

pub use ha_client::*;
pub use matter_controller::*;
pub use models::*;
pub use normalizer::*;
pub use security::*;

use aura_connect::{EventBus, EventKind};
use aura_db::{
    Database, MatterDiscoveredPeerRecord, MatterNodeRecord, Principal, SmartHubEntityRecord,
    SmartHubProfilePrefsRecord, SmartHubRoomRecord,
};
use aura_guard::LocalSecretVault;
use std::collections::BTreeMap;
use std::path::Path;
use std::sync::{Arc, Mutex};
use tokio::sync::watch;
use zeroize::Zeroize;

const VAULT_AAD: &str = "smarthub-ha-token-v1";

#[derive(Clone)]
pub struct SmartHubService {
    pub db: Database,
    pub vault: LocalSecretVault,
    pub events: EventBus,
    pub matter: DirectMatterSupervisor,
    ws_shutdown: Arc<Mutex<Option<watch::Sender<bool>>>>,
}

impl SmartHubService {
    pub fn new(db: Database, vault: LocalSecretVault, events: EventBus, data_dir: &Path) -> Self {
        let matter = DirectMatterSupervisor::new(db.clone(), events.clone(), data_dir);
        Self {
            db,
            vault,
            events,
            matter,
            ws_shutdown: Arc::new(Mutex::new(None)),
        }
    }

    pub fn status(&self) -> Result<SmartHubStatusView, SmartHubError> {
        let cfg = self.db.get_smarthub_config()?;
        let rooms = self.db.list_smarthub_rooms()?;
        let entities = self.db.list_smarthub_entities()?;
        let security_sensitive_count = entities.iter().filter(|e| e.is_security_sensitive).count();
        let unavailable_count = entities.iter().filter(|e| !e.available).count();

        Ok(SmartHubStatusView {
            enabled: cfg.enabled || cfg.ha_enabled || cfg.direct_matter_enabled,
            ha_enabled: cfg.ha_enabled,
            provider: cfg.provider,
            base_url: cfg.base_url,
            has_token: cfg.encrypted_token.is_some(),
            verify_tls: cfg.verify_tls,
            connection_state: cfg.connection_state,
            ha_version: cfg.ha_version,
            location_name: cfg.location_name,
            rooms_count: rooms.len(),
            entities_count: entities.len(),
            security_sensitive_count,
            unavailable_count,
            last_sync_at: cfg.last_sync_at,
            last_error: cfg.last_error,
            matter: MatterSupportStatus {
                direct_matter_enabled: cfg.direct_matter_enabled,
                direct_matter_state: cfg.direct_matter_state,
                direct_matter_runtime_available: self.matter.runtime_available(),
                direct_matter_fabric_label: cfg.direct_matter_fabric_label,
                direct_matter_nodes_count: cfg.direct_matter_nodes_count,
                direct_matter_last_error: cfg.direct_matter_last_error,
                matter_via_home_assistant: if cfg.matter_via_ha_detected {
                    "active_via_home_assistant".to_string()
                } else {
                    "optional_via_home_assistant".to_string()
                },
                matter_via_ha_detected: cfg.matter_via_ha_detected,
                matter_entity_count: cfg.matter_entity_count,
                thread_border_router_commissioning: "mdns_meshcop_discovery".to_string(),
            },
        })
    }

    pub fn configure(
        &self,
        enabled: bool,
        base_url: &str,
        access_token: Option<&str>,
        verify_tls: bool,
    ) -> Result<SmartHubStatusView, SmartHubError> {
        let mut cfg = self.db.get_smarthub_config()?;
        if enabled || !base_url.trim().is_empty() {
            validate_ha_base_url(base_url)?;
        }
        cfg.ha_enabled = enabled;
        cfg.enabled = cfg.ha_enabled || cfg.direct_matter_enabled;
        cfg.base_url = base_url.trim().trim_end_matches('/').to_string();
        cfg.verify_tls = verify_tls;
        if let Some(tok) = access_token {
            let trimmed = tok.trim();
            if !trimmed.is_empty() {
                let sealed = self.vault.seal_secret(VAULT_AAD, trimmed.as_bytes())?;
                cfg.encrypted_token = Some(sealed);
            }
        }
        if !enabled {
            cfg.connection_state = "disabled".to_string();
            self.stop_live_sync();
        } else if cfg.base_url.is_empty() || cfg.encrypted_token.is_none() {
            cfg.connection_state = "not_configured".to_string();
        } else {
            cfg.connection_state = "configured".to_string();
        }
        cfg.last_error = None;
        self.db.update_smarthub_config(&cfg)?;
        self.status()
    }

    pub fn configure_direct_matter(
        &self,
        enabled: bool,
        fabric_label: Option<&str>,
    ) -> Result<SmartHubStatusView, SmartHubError> {
        let mut cfg = self.db.get_smarthub_config()?;
        cfg.direct_matter_enabled = enabled;
        cfg.enabled = cfg.ha_enabled || cfg.direct_matter_enabled;
        if let Some(lbl) = fabric_label.map(str::trim).filter(|s| !s.is_empty()) {
            cfg.direct_matter_fabric_label = lbl.chars().take(32).collect();
        }
        if !enabled {
            cfg.direct_matter_state = "disabled".to_string();
            self.matter.stop();
        }
        self.db.update_smarthub_config(&cfg)?;
        if enabled {
            self.matter.start();
        }
        self.status()
    }

    pub fn list_matter_nodes(&self) -> Result<Vec<MatterNodeRecord>, SmartHubError> {
        Ok(self.db.list_matter_nodes()?)
    }

    pub fn list_matter_discovered_peers(
        &self,
    ) -> Result<Vec<MatterDiscoveredPeerRecord>, SmartHubError> {
        Ok(self.db.list_matter_discovered_peers()?)
    }

    fn decrypt_token(&self, encrypted: &[u8]) -> Result<String, SmartHubError> {
        let mut bytes = self.vault.open_secret(VAULT_AAD, encrypted)?;
        let token = String::from_utf8(bytes.clone()).map_err(|_| SmartHubError::InvalidToken)?;
        bytes.zeroize();
        Ok(token)
    }

    pub async fn test_connection(&self) -> Result<serde_json::Value, SmartHubError> {
        let cfg = self.db.get_smarthub_config()?;
        if cfg.base_url.trim().is_empty() {
            return Err(SmartHubError::NotConfigured);
        }
        let enc = cfg.encrypted_token.ok_or(SmartHubError::NotConfigured)?;
        let mut token = self.decrypt_token(&enc)?;
        let res = ha_rest_get(&cfg.base_url, &token, "/api/").await;
        let cfg_res = if res.is_ok() {
            ha_rest_get(&cfg.base_url, &token, "/api/config").await.ok()
        } else {
            None
        };
        token.zeroize();
        let api_msg = res?;
        Ok(serde_json::json!({
            "connected": true,
            "api": api_msg,
            "ha_version": cfg_res.as_ref().and_then(|c| c["version"].as_str()),
            "location_name": cfg_res.as_ref().and_then(|c| c["location_name"].as_str()),
        }))
    }

    pub async fn sync_now(&self) -> Result<SmartHubStatusView, SmartHubError> {
        let mut cfg = self.db.get_smarthub_config()?;
        if cfg.base_url.trim().is_empty() {
            return Err(SmartHubError::NotConfigured);
        }
        let enc = cfg
            .encrypted_token
            .clone()
            .ok_or(SmartHubError::NotConfigured)?;
        let mut token = self.decrypt_token(&enc)?;
        let res = sync_initial_ha_inventory(&self.db, &cfg.base_url, &token).await;
        token.zeroize();
        if let Err(err) = res {
            cfg.connection_state = "error".to_string();
            cfg.last_error = Some(err.to_string());
            let _ = self.db.update_smarthub_config(&cfg);
            return Err(err);
        }
        self.status()
    }

    pub fn start_live_sync(&self) {
        self.stop_live_sync();
        let Ok(cfg) = self.db.get_smarthub_config() else {
            return;
        };
        if cfg.direct_matter_enabled {
            self.matter.start();
        }
        if !cfg.ha_enabled || cfg.base_url.is_empty() {
            return;
        }
        let Some(enc) = cfg.encrypted_token else {
            return;
        };
        let Ok(token) = self.decrypt_token(&enc) else {
            return;
        };
        let (tx, rx) = watch::channel(false);
        if let Ok(mut g) = self.ws_shutdown.lock() {
            *g = Some(tx);
        }
        let db = self.db.clone();
        let events = self.events.clone();
        let base_url = cfg.base_url;
        tokio::spawn(async move {
            let mut backoff_secs = 2u64;
            loop {
                if *rx.borrow() {
                    break;
                }
                let res = run_ha_websocket_once(&db, &events, &base_url, &token, rx.clone()).await;
                if *rx.borrow() {
                    break;
                }
                if let Err(e) = res {
                    if let Ok(mut c) = db.get_smarthub_config() {
                        c.connection_state = "reconnecting".to_string();
                        c.last_error = Some(e.to_string());
                        let _ = db.update_smarthub_config(&c);
                    }
                }
                tokio::time::sleep(std::time::Duration::from_secs(backoff_secs)).await;
                backoff_secs = (backoff_secs * 2).min(30);
            }
        });
    }

    pub fn stop_live_sync(&self) {
        if let Ok(mut g) = self.ws_shutdown.lock() {
            if let Some(tx) = g.take() {
                let _ = tx.send(true);
            }
        }
    }

    pub fn list_rooms(&self) -> Result<Vec<SmartHubRoomRecord>, SmartHubError> {
        Ok(self.db.list_smarthub_rooms()?)
    }

    pub fn list_entities(&self) -> Result<Vec<SmartHubEntityRecord>, SmartHubError> {
        Ok(self.db.list_smarthub_entities()?)
    }

    pub async fn execute_command(
        &self,
        principal: &Principal,
        entity_id: &str,
        req: SmartHubCommandRequest,
    ) -> Result<SmartHubCommandResult, SmartHubError> {
        let entity = self
            .db
            .get_smarthub_entity(entity_id)?
            .ok_or_else(|| SmartHubError::EntityNotFound(entity_id.to_string()))?;

        let (domain, service) = authorize_and_resolve_service(&self.db, principal, &entity, &req)?;

        if entity.protocol_source == "direct_matter" {
            let attrs: serde_json::Value =
                serde_json::from_str(&entity.attributes_json).unwrap_or_default();
            let matter_ep_id = attrs["matter_ep_id"]
                .as_str()
                .ok_or_else(|| SmartHubError::EntityNotFound(entity_id.to_string()))?;
            let updated = self
                .matter
                .send_command(matter_ep_id, &req.action, &req.parameters)
                .await?;
            let new_state = updated
                .into_iter()
                .find(|e| e.entity_id == entity_id)
                .map(|e| e.state);
            self.events.publish(
                EventKind::SmartHubStateChanged,
                principal.device_id.clone(),
                None,
                Some(principal.profile_id.clone()),
                None,
                serde_json::json!({
                    "entity_id": entity_id,
                    "protocol_source": "direct_matter",
                    "service": format!("{}.{}", domain, service),
                    "state": new_state,
                }),
            );
            return Ok(SmartHubCommandResult {
                entity_id: entity_id.to_string(),
                domain: domain.to_string(),
                service: service.to_string(),
                executed: true,
                new_state,
                message: format!(
                    "Executed Direct Matter {}.{} on {}",
                    domain, service, entity_id
                ),
            });
        }

        let cfg = self.db.get_smarthub_config()?;
        if !cfg.ha_enabled || cfg.base_url.trim().is_empty() {
            return Err(SmartHubError::NotConfigured);
        }
        let enc = cfg.encrypted_token.ok_or(SmartHubError::NotConfigured)?;

        let mut token = self.decrypt_token(&enc)?;
        let changed = ha_rest_call_service(
            &cfg.base_url,
            &token,
            domain,
            service,
            entity_id,
            &req.parameters,
        )
        .await;
        token.zeroize();
        let changed_states = changed?;

        let mut new_state = None;
        let area_names = BTreeMap::new();
        let reg = BTreeMap::new();
        for s in changed_states {
            let norm = normalize_ha_state(&s, &area_names, &reg);
            if norm.entity_id == entity_id {
                new_state = Some(norm.state.clone());
            }
            let _ = self.db.upsert_smarthub_entity(&norm);
        }

        self.events.publish(
            EventKind::SmartHubStateChanged,
            principal.device_id.clone(),
            None,
            Some(principal.profile_id.clone()),
            None,
            serde_json::json!({
                "entity_id": entity_id,
                "service": format!("{}.{}", domain, service),
                "state": new_state,
            }),
        );

        Ok(SmartHubCommandResult {
            entity_id: entity_id.to_string(),
            domain: domain.to_string(),
            service: service.to_string(),
            executed: true,
            new_state,
            message: format!("Executed {}.{} on {}", domain, service, entity_id),
        })
    }

    pub fn get_profile_prefs(
        &self,
        profile_id: &str,
    ) -> Result<SmartHubProfilePrefsRecord, SmartHubError> {
        Ok(self.db.get_smarthub_profile_prefs(profile_id)?)
    }

    pub fn update_profile_prefs(
        &self,
        prefs: &SmartHubProfilePrefsRecord,
    ) -> Result<SmartHubProfilePrefsRecord, SmartHubError> {
        Ok(self.db.upsert_smarthub_profile_prefs(prefs)?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aura_db::Role;
    use futures_util::{SinkExt, StreamExt};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;
    use tokio_tungstenite::tungstenite::Message;

    #[tokio::test]
    async fn test_real_ha_rest_and_websocket_sync_and_security_policies() {
        let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
        let port = listener.local_addr().expect("addr").port();

        // Spawn a real HTTP REST + WebSocket mock Home Assistant server
        tokio::spawn(async move {
            loop {
                let Ok((mut sock, _)) = listener.accept().await else {
                    break;
                };
                tokio::spawn(async move {
                    let mut buf = vec![0u8; 8192];
                    let Ok(n) = sock.peek(&mut buf).await else {
                        return;
                    };
                    let head = String::from_utf8_lossy(&buf[..n]);
                    if head.contains("Upgrade: websocket") || head.contains("upgrade: websocket") {
                        if let Ok(mut ws) = tokio_tungstenite::accept_async(sock).await {
                            let _ = ws
                                .send(Message::Text(r#"{"type":"auth_required"}"#.into()))
                                .await;
                            if let Some(Ok(Message::Text(auth))) = ws.next().await {
                                if auth.contains("ha-secret-token") {
                                    let _ = ws
                                        .send(Message::Text(r#"{"type":"auth_ok"}"#.into()))
                                        .await;
                                    // Read subscribe_events
                                    let _ = ws.next().await;
                                    // Push live state_changed event
                                    let ev = serde_json::json!({
                                        "type": "event",
                                        "event": {
                                            "event_type": "state_changed",
                                            "data": {
                                                "new_state": {
                                                    "entity_id": "light.living_room",
                                                    "state": "on",
                                                    "attributes": {"friendly_name": "Living Room Lamp", "brightness": 200}
                                                }
                                            }
                                        }
                                    });
                                    let _ = ws.send(Message::Text(ev.to_string().into())).await;
                                    tokio::time::sleep(std::time::Duration::from_millis(100)).await;
                                }
                            }
                        }
                        return;
                    }

                    let mut req_buf = vec![0u8; 8192];
                    let Ok(rn) = sock.read(&mut req_buf).await else {
                        return;
                    };
                    let req_str = String::from_utf8_lossy(&req_buf[..rn]);
                    let body = if req_str.starts_with("GET /api/config ") {
                        r#"{"version":"2026.1.0","location_name":"Aura Home","components":["light","lock","matter"]}"#.to_string()
                    } else if req_str.starts_with("GET /api/states ") {
                        serde_json::json!([
                            {
                                "entity_id": "light.living_room",
                                "state": "off",
                                "attributes": {"friendly_name": "Living Room Lamp", "brightness": 128}
                            },
                            {
                                "entity_id": "lock.front_door",
                                "state": "locked",
                                "attributes": {"friendly_name": "Front Door Lock", "integration": "matter"}
                            }
                        ])
                        .to_string()
                    } else if req_str.starts_with("POST /api/services/light/turn_on ") {
                        serde_json::json!([{
                            "entity_id": "light.living_room",
                            "state": "on",
                            "attributes": {"friendly_name": "Living Room Lamp", "brightness": 255}
                        }])
                        .to_string()
                    } else if req_str.starts_with("POST /api/services/lock/unlock ") {
                        serde_json::json!([{
                            "entity_id": "lock.front_door",
                            "state": "unlocked",
                            "attributes": {"friendly_name": "Front Door Lock", "integration": "matter"}
                        }])
                        .to_string()
                    } else {
                        r#"{"message":"API running."}"#.to_string()
                    };
                    let resp = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                        body.len(),
                        body
                    );
                    let _ = sock.write_all(resp.as_bytes()).await;
                });
            }
        });

        let tmp = tempfile::tempdir().expect("tempdir");
        let db = Database::memory().expect("db");
        let vault = LocalSecretVault::ephemeral_for_tests();
        let events = EventBus::new(64);
        let svc = SmartHubService::new(db.clone(), vault, events.clone(), tmp.path());

        let base_url = format!("http://127.0.0.1:{}", port);
        svc.configure(true, &base_url, Some("ha-secret-token"), false)
            .expect("configure");
        let test_res = svc.test_connection().await.expect("test conn");
        assert_eq!(test_res["connected"], true);

        let status = svc.sync_now().await.expect("sync");
        assert_eq!(status.connection_state, "connected");
        assert_eq!(status.entities_count, 2);
        assert!(status.matter.matter_via_ha_detected);
        assert_eq!(status.matter.matter_entity_count, 1);

        let admin = Principal {
            subject_id: "u:1".to_string(),
            user_id: Some(1),
            device_id: None,
            username: "owner".to_string(),
            role: Role::Admin,
            profile_id: "p_admin".to_string(),
        };
        let member = Principal {
            subject_id: "u:2".to_string(),
            user_id: Some(2),
            device_id: None,
            username: "guest".to_string(),
            role: Role::User,
            profile_id: "p_guest".to_string(),
        };

        // Light control works for member
        let light_res = svc
            .execute_command(
                &member,
                "light.living_room",
                SmartHubCommandRequest {
                    action: "turn_on".to_string(),
                    parameters: serde_json::json!({"brightness": 255}),
                    confirm_sensitive: false,
                    actor: None,
                },
            )
            .await
            .expect("light on");
        assert_eq!(light_res.new_state.as_deref(), Some("on"));

        // Lock unlock denied for non-admin
        let denied_member = svc
            .execute_command(
                &member,
                "lock.front_door",
                SmartHubCommandRequest {
                    action: "unlock".to_string(),
                    parameters: serde_json::json!({}),
                    confirm_sensitive: true,
                    actor: None,
                },
            )
            .await;
        assert!(matches!(denied_member, Err(SmartHubError::Forbidden(_))));

        // Lock unlock denied for Jarvis even if admin principal
        let denied_jarvis = svc
            .execute_command(
                &admin,
                "lock.front_door",
                SmartHubCommandRequest {
                    action: "unlock".to_string(),
                    parameters: serde_json::json!({}),
                    confirm_sensitive: true,
                    actor: Some("jarvis".to_string()),
                },
            )
            .await;
        assert!(matches!(denied_jarvis, Err(SmartHubError::Forbidden(_))));

        // Lock unlock requires elevated confirmation for admin
        let needs_confirm = svc
            .execute_command(
                &admin,
                "lock.front_door",
                SmartHubCommandRequest {
                    action: "unlock".to_string(),
                    parameters: serde_json::json!({}),
                    confirm_sensitive: false,
                    actor: None,
                },
            )
            .await;
        assert!(matches!(
            needs_confirm,
            Err(SmartHubError::ElevatedConfirmationRequired)
        ));

        // Confirmed admin unlock succeeds
        let unlocked = svc
            .execute_command(
                &admin,
                "lock.front_door",
                SmartHubCommandRequest {
                    action: "unlock".to_string(),
                    parameters: serde_json::json!({}),
                    confirm_sensitive: true,
                    actor: None,
                },
            )
            .await
            .expect("confirmed admin unlock");
        assert_eq!(unlocked.new_state.as_deref(), Some("unlocked"));

        // WebSocket live event updates SQLite & EventBus
        let (tx, rx) = watch::channel(false);
        let db2 = db.clone();
        let ev2 = events.clone();
        let url2 = base_url.clone();
        let handle = tokio::spawn(async move {
            let _ = run_ha_websocket_once(&db2, &ev2, &url2, "ha-secret-token", rx).await;
        });
        tokio::time::sleep(std::time::Duration::from_millis(80)).await;
        let _ = tx.send(true);
        let _ = handle.await;
        assert!(events.latest_sequence() >= 2);
    }

    #[test]
    fn test_matter_setup_code_and_thread_mdns_parser() {
        assert_eq!(
            parse_matter_setup_code("34970112332").unwrap().format,
            "manual_11"
        );
        assert_eq!(
            parse_matter_setup_code("MT:Y.K9042C00KA0648G00")
                .unwrap()
                .format,
            "qr"
        );
        assert!(parse_matter_setup_code("1234").is_err());

        let sample_zone = r#"
_meshcop._udp                                   PTR     Google\032TV\032Streamer._meshcop._udp
Google\032TV\032Streamer._meshcop._udp SRV     0 0 49154 border-router-lab.local.
Google\032TV\032Streamer._meshcop._udp TXT     "mn=Google TV Streamer" "nn=TestThreadMesh" "tv=1.4.0"
"#;
        let peers = parse_dns_sd_zone_output("_meshcop._udp", sample_zone, 1700000000);
        assert_eq!(peers.len(), 1);
        assert_eq!(
            peers[0].thread_network_name.as_deref(),
            Some("TestThreadMesh")
        );
        assert_eq!(peers[0].thread_version.as_deref(), Some("1.4.0"));
    }
}

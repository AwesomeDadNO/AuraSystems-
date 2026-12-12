use crate::models::SmartHubError;
use crate::normalizer::{normalize_ha_state, HaEntityRegistryMeta, HaStateObject};
use aura_connect::{EventBus, EventKind};
use aura_db::{Database, SmartHubEntityRecord, SmartHubRoomRecord};
use futures_util::{SinkExt, StreamExt};
use http_body_util::{BodyExt, Empty, Full};
use hyper::body::Bytes;
use hyper::{Method, Request};
use hyper_util::rt::TokioIo;
use std::collections::BTreeMap;
use std::sync::Arc;
use tokio::net::TcpStream;
use tokio::sync::watch;
use tokio_tungstenite::tungstenite::Message;
use url::Url;

pub fn validate_ha_base_url(raw: &str) -> Result<Url, SmartHubError> {
    let url = Url::parse(raw.trim())
        .map_err(|e| SmartHubError::InvalidConfig(format!("Invalid Home Assistant URL: {}", e)))?;
    if url.scheme() != "http" && url.scheme() != "https" {
        return Err(SmartHubError::InvalidConfig(
            "Home Assistant URL must start with http:// or https://".to_string(),
        ));
    }
    if url.host_str().is_none() {
        return Err(SmartHubError::InvalidConfig(
            "Home Assistant URL missing host".to_string(),
        ));
    }
    Ok(url)
}

pub async fn ha_rest_get(
    base_url: &str,
    token: &str,
    path: &str,
) -> Result<serde_json::Value, SmartHubError> {
    let url = validate_ha_base_url(base_url)?;
    if url.scheme() == "https" {
        return Err(SmartHubError::InvalidConfig(
            "Use http:// for local LAN Home Assistant or terminate TLS via Tailscale/reverse proxy"
                .to_string(),
        ));
    }
    let host = url.host_str().unwrap_or("127.0.0.1");
    let port = url.port_or_known_default().unwrap_or(8123);
    let addr = format!("{}:{}", host, port);

    let stream = tokio::time::timeout(std::time::Duration::from_secs(8), TcpStream::connect(&addr))
        .await
        .map_err(|_| SmartHubError::Unreachable(format!("Connection timeout to {}", addr)))?
        .map_err(|e| SmartHubError::Unreachable(format!("Failed connecting to {}: {}", addr, e)))?;

    let io = TokioIo::new(stream);
    let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    tokio::spawn(async move {
        let _ = conn.await;
    });

    let full_path = format!("{}{}", url.path().trim_end_matches('/'), path);
    let req = Request::builder()
        .method(Method::GET)
        .uri(full_path)
        .header("Host", addr)
        .header("Authorization", format!("Bearer {}", token))
        .header("Content-Type", "application/json")
        .body(Empty::<Bytes>::new())
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;

    let resp = tokio::time::timeout(std::time::Duration::from_secs(10), sender.send_request(req))
        .await
        .map_err(|_| SmartHubError::Unreachable("Home Assistant request timeout".to_string()))?
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;

    let status = resp.status();
    if status == hyper::StatusCode::UNAUTHORIZED || status == hyper::StatusCode::FORBIDDEN {
        return Err(SmartHubError::InvalidToken);
    }
    let body = resp
        .into_body()
        .collect()
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?
        .to_bytes();
    if !status.is_success() {
        return Err(SmartHubError::Unreachable(format!(
            "Home Assistant returned HTTP {}",
            status
        )));
    }
    serde_json::from_slice(&body)
        .map_err(|e| SmartHubError::Unreachable(format!("Invalid JSON from HA: {}", e)))
}

pub async fn ha_rest_call_service(
    base_url: &str,
    token: &str,
    domain: &str,
    service: &str,
    entity_id: &str,
    extra_params: &serde_json::Value,
) -> Result<Vec<HaStateObject>, SmartHubError> {
    let url = validate_ha_base_url(base_url)?;
    let host = url.host_str().unwrap_or("127.0.0.1");
    let port = url.port_or_known_default().unwrap_or(8123);
    let addr = format!("{}:{}", host, port);

    let stream = tokio::time::timeout(std::time::Duration::from_secs(8), TcpStream::connect(&addr))
        .await
        .map_err(|_| SmartHubError::Unreachable(format!("Connection timeout to {}", addr)))?
        .map_err(|e| SmartHubError::Unreachable(format!("Failed connecting to {}: {}", addr, e)))?;

    let io = TokioIo::new(stream);
    let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    tokio::spawn(async move {
        let _ = conn.await;
    });

    let mut payload = match extra_params.as_object() {
        Some(obj) => obj.clone(),
        None => serde_json::Map::new(),
    };
    payload.insert(
        "entity_id".to_string(),
        serde_json::Value::String(entity_id.to_string()),
    );
    let body_str = serde_json::Value::Object(payload).to_string();

    let full_path = format!(
        "{}/api/services/{}/{}",
        url.path().trim_end_matches('/'),
        domain,
        service
    );
    let req = Request::builder()
        .method(Method::POST)
        .uri(full_path)
        .header("Host", addr)
        .header("Authorization", format!("Bearer {}", token))
        .header("Content-Type", "application/json")
        .body(Full::new(Bytes::from(body_str)))
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;

    let resp = tokio::time::timeout(std::time::Duration::from_secs(10), sender.send_request(req))
        .await
        .map_err(|_| SmartHubError::Unreachable("Service call timeout".to_string()))?
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;

    let status = resp.status();
    if status == hyper::StatusCode::UNAUTHORIZED || status == hyper::StatusCode::FORBIDDEN {
        return Err(SmartHubError::InvalidToken);
    }
    let body = resp
        .into_body()
        .collect()
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?
        .to_bytes();
    if !status.is_success() {
        return Err(SmartHubError::ServiceRejected(format!(
            "HA service {}.{} returned HTTP {}",
            domain, service, status
        )));
    }
    let changed: Vec<HaStateObject> = serde_json::from_slice(&body).unwrap_or_default();
    Ok(changed)
}

pub async fn sync_initial_ha_inventory(
    db: &Database,
    base_url: &str,
    token: &str,
) -> Result<(usize, usize, bool, usize), SmartHubError> {
    let cfg_json = ha_rest_get(base_url, token, "/api/config").await?;
    let states_json = ha_rest_get(base_url, token, "/api/states").await?;
    let ha_states: Vec<HaStateObject> = serde_json::from_value(states_json)
        .map_err(|e| SmartHubError::Unreachable(format!("Invalid /api/states array: {}", e)))?;

    let area_names = BTreeMap::new();
    let entity_registry = BTreeMap::new();
    let entities: Vec<SmartHubEntityRecord> = ha_states
        .iter()
        .map(|s| normalize_ha_state(s, &area_names, &entity_registry))
        .collect();

    let matter_component = cfg_json["components"]
        .as_array()
        .map(|arr| arr.iter().any(|v| v.as_str() == Some("matter")))
        .unwrap_or(false);
    let matter_count = entities
        .iter()
        .filter(|e| e.protocol_source == "matter_via_ha")
        .count();
    let matter_detected = matter_component || matter_count > 0;

    let mut rooms_map: BTreeMap<String, SmartHubRoomRecord> = BTreeMap::new();
    let now = time::OffsetDateTime::now_utc().unix_timestamp();
    for e in &entities {
        if let (Some(rid), Some(rname)) = (&e.room_id, &e.room_name) {
            rooms_map.entry(rid.clone()).or_insert(SmartHubRoomRecord {
                id: rid.clone(),
                name: rname.clone(),
                icon: None,
                sort_order: 0,
                source: "home_assistant".to_string(),
                updated_at: now,
            });
        }
    }
    let rooms: Vec<SmartHubRoomRecord> = rooms_map.into_values().collect();
    db.replace_smarthub_rooms(&rooms)?;
    db.replace_smarthub_entities(&entities)?;

    let mut cfg = db.get_smarthub_config()?;
    cfg.connection_state = "connected".to_string();
    cfg.ha_version = cfg_json["version"].as_str().map(|s| s.to_string());
    cfg.location_name = cfg_json["location_name"].as_str().map(|s| s.to_string());
    cfg.matter_via_ha_detected = matter_detected;
    cfg.matter_entity_count = matter_count;
    cfg.last_sync_at = Some(now);
    cfg.last_error = None;
    db.update_smarthub_config(&cfg)?;

    Ok((rooms.len(), entities.len(), matter_detected, matter_count))
}

/// Runs a real Home Assistant WebSocket session (`/api/websocket`) subscribing to `state_changed`
/// events and publishing normalized updates into SQLite + `EventBus`.
pub async fn run_ha_websocket_once(
    db: &Database,
    events: &EventBus,
    base_url: &str,
    token: &str,
    mut shutdown_rx: watch::Receiver<bool>,
) -> Result<(), SmartHubError> {
    let url = validate_ha_base_url(base_url)?;
    let ws_scheme = if url.scheme() == "https" { "wss" } else { "ws" };
    let host = url.host_str().unwrap_or("127.0.0.1");
    let port = url.port_or_known_default().unwrap_or(8123);
    let ws_url = format!(
        "{}://{}:{}{}/api/websocket",
        ws_scheme,
        host,
        port,
        url.path().trim_end_matches('/')
    );

    let (mut ws, _) = tokio_tungstenite::connect_async(&ws_url)
        .await
        .map_err(|e| SmartHubError::Unreachable(format!("HA WebSocket connect failed: {}", e)))?;

    // Expect `auth_required`, then send `auth`, then expect `auth_ok`
    if let Some(Ok(Message::Text(first))) = ws.next().await {
        let v: serde_json::Value = serde_json::from_str(&first).unwrap_or_default();
        if v["type"].as_str() == Some("auth_required") {
            let auth_msg = serde_json::json!({
                "type": "auth",
                "access_token": token,
            })
            .to_string();
            ws.send(Message::Text(auth_msg.into()))
                .await
                .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
        }
    }

    match ws.next().await {
        Some(Ok(Message::Text(resp))) => {
            let v: serde_json::Value = serde_json::from_str(&resp).unwrap_or_default();
            if v["type"].as_str() != Some("auth_ok") {
                return Err(SmartHubError::InvalidToken);
            }
        }
        _ => return Err(SmartHubError::Unreachable("HA WS auth closed".to_string())),
    }

    let sub_msg = serde_json::json!({
        "id": 1,
        "type": "subscribe_events",
        "event_type": "state_changed"
    })
    .to_string();
    ws.send(Message::Text(sub_msg.into()))
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;

    let area_names: Arc<BTreeMap<String, String>> = Arc::new(BTreeMap::new());
    let entity_reg: Arc<BTreeMap<String, HaEntityRegistryMeta>> = Arc::new(BTreeMap::new());

    loop {
        tokio::select! {
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    let _ = ws.close(None).await;
                    return Ok(());
                }
            }
            frame = ws.next() => {
                match frame {
                    Some(Ok(Message::Text(txt))) => {
                        if let Ok(v) = serde_json::from_str::<serde_json::Value>(&txt) {
                            if v["type"].as_str() == Some("event") && v["event"]["event_type"].as_str() == Some("state_changed") {
                                if let Ok(new_state) = serde_json::from_value::<HaStateObject>(v["event"]["data"]["new_state"].clone()) {
                                    let norm = normalize_ha_state(&new_state, &area_names, &entity_reg);
                                    let _ = db.upsert_smarthub_entity(&norm);
                                    events.publish(
                                        EventKind::SmartHubStateChanged,
                                        None,
                                        None,
                                        None,
                                        None,
                                        serde_json::json!({
                                            "entity_id": norm.entity_id,
                                            "state": norm.state,
                                            "available": norm.available,
                                            "device_kind": norm.device_kind,
                                        }),
                                    );
                                }
                            }
                        }
                    }
                    Some(Ok(Message::Close(_))) | None => {
                        return Err(SmartHubError::Unreachable("HA WebSocket closed".to_string()));
                    }
                    _ => {}
                }
            }
        }
    }
}

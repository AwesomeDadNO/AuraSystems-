use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    AppState,
};
use aura_connect::{
    build_qr_payload, detect_primary_lan_ip, detect_tailscale_status, ClaimDeviceInfo,
    ClaimServerInfo, ConnectHelloResponse, ConnectionState, Envelope, EventKind, LinkClaimRequest,
    LinkClaimResponse, LinkCodeStartResponse, LinkInfoResponse, PairingChallengeResponse,
    PairingCompleteResponse, PairingConfirmRequest, PairingInitRequest, TlsDiscoveryTwin,
};
use aura_guard::spki_pin_base64;
use axum::{
    extract::{ConnectInfo, Path, Query, State},
    http::{header, HeaderMap, StatusCode},
    response::{
        sse::{Event as SseEvent, KeepAlive, Sse},
        IntoResponse, Response,
    },
    Json,
};
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use serde::{Deserialize, Serialize};
use std::convert::Infallible;
use std::net::SocketAddr;
use std::time::Duration;
use tokio::sync::broadcast::error::RecvError;

#[derive(Serialize)]
pub struct ConnectedDeviceView {
    pub id: String,
    pub name: String,
    pub platform: String,
    pub device_type: String,
    pub ip: String,
    pub last_seen: String,
    pub connection_state: ConnectionState,
    pub capabilities: Vec<String>,
    pub revoked: bool,
    pub has_certificate: bool,
    pub cert_expires_at: Option<i64>,
    pub epoch: i64,
    pub profile_id: String,
}

#[derive(Serialize)]
pub struct ConnectDashboardInfo {
    pub pairing_available: bool,
    pub active_pairing_expires_at: Option<i64>,
    pub active_pairing_remaining_secs: Option<i64>,
    pub remote_access_active: bool,
    pub tailscale_installed: bool,
    pub tailscale_backend_state: String,
    pub tailscale_ip: Option<String>,
    pub tailscale_url: Option<String>,
    pub local_lan_ip: Option<String>,
    pub https_port: u16,
    pub server_spki_pin: String,
    pub connected_devices: Vec<ConnectedDeviceView>,
    pub discovered_peers: Vec<aura_connect::DiscoveredPeer>,
}

fn resolve_advertised_host(state: &AppState, headers: &HeaderMap) -> String {
    let ts = detect_tailscale_status(state.https_port);
    if let Some(ip) = detect_primary_lan_ip() {
        return ip.to_string();
    }
    if let Some(ts_ip) = ts.tailscale_ip {
        return ts_ip;
    }
    if let Some(host_hdr) = headers.get(header::HOST).and_then(|v| v.to_str().ok()) {
        let h = host_hdr.split(':').next().unwrap_or("").trim();
        if !h.is_empty() {
            return h.to_string();
        }
    }
    "127.0.0.1".to_string()
}

pub async fn get_connect_info(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<ConnectDashboardInfo>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let ts = detect_tailscale_status(state.https_port);
    let lan_ip = detect_primary_lan_ip().map(|ip| ip.to_string());
    let active_pair = state.db.get_active_pairing_session()?;

    let devices = state
        .db
        .list_trusted_devices()?
        .into_iter()
        .map(|d| {
            let caps: Vec<String> = serde_json::from_str(&d.capabilities_json).unwrap_or_default();
            let conn_state = if d.revoked {
                ConnectionState::Revoked
            } else {
                state.discovery.get_connection_state(&d.id)
            };
            ConnectedDeviceView {
                id: d.id,
                name: d.name,
                platform: d.platform,
                device_type: d.device_type,
                ip: d.ip,
                last_seen: d.last_seen,
                connection_state: conn_state,
                capabilities: caps,
                revoked: d.revoked,
                has_certificate: d.cert_der.is_some(),
                cert_expires_at: d.cert_not_after,
                epoch: d.epoch,
                profile_id: d.profile_id,
            }
        })
        .collect();

    Ok(Json(ConnectDashboardInfo {
        pairing_available: true,
        active_pairing_expires_at: active_pair.as_ref().map(|a| a.expires_at),
        active_pairing_remaining_secs: active_pair.as_ref().map(|a| a.remaining_secs),
        remote_access_active: ts.connected,
        tailscale_installed: ts.installed,
        tailscale_backend_state: ts.backend_state,
        tailscale_ip: ts.tailscale_ip,
        tailscale_url: ts.tailscale_url,
        local_lan_ip: lan_ip,
        https_port: state.https_port,
        server_spki_pin: state.identity.spki_pin.clone(),
        connected_devices: devices,
        discovered_peers: state.discovery.list_discovered(),
    }))
}

/// Starts an authorized 6-digit single-use pairing window (5-minute TTL) for both AuraCore claim and P2P ECDH pairing.
pub async fn start_pairing_code_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<LinkCodeStartResponse>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let cfg = state.db.get_server_config()?;
    let ttl_secs = 600i64;
    let (code, info) = state
        .db
        .issue_pairing_code(admin.user_id, &admin.profile_id, ttl_secs)?;

    // Activate matching PIN window on the P2P ECDH PairingEngine simultaneously
    state.p2p_pairing.activate_pin(&code, ttl_secs * 1000);

    let advertised_host = resolve_advertised_host(&state, &headers);
    let (qr_payload, qr_uri) = build_qr_payload(
        &cfg.server_id,
        &cfg.server_name,
        &advertised_host,
        state.https_port,
        &state.identity.spki_pin,
        &code,
    );

    let _ = state.db.record_guard_event(
        "INFO",
        "pairing_started",
        &format!(
            "Administrator '{}' opened a 10-minute (600s) device pairing session.",
            admin.username
        ),
    );

    Ok(Json(LinkCodeStartResponse {
        status: "code_generated".to_string(),
        pairing_code: code,
        qr_payload,
        qr_uri,
        expires_at: info.expires_at,
        expires_in_secs: info.remaining_secs,
    }))
}

pub async fn cancel_pairing_code_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;
    state.p2p_pairing.cancel();
    let cancelled = state.db.cancel_pairing_codes()?;
    Ok(Json(serde_json::json!({
        "status": "cancelled",
        "cancelled_codes": cancelled
    })))
}

pub async fn revoke_device_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(device_id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let revoked = state.db.revoke_paired_device(&device_id)?;
    if !revoked {
        return Err(ApiError::NotFound("Trusted device not found".to_string()));
    }
    state
        .discovery
        .set_connection_state(&device_id, ConnectionState::Revoked);
    let _ = state.db.record_guard_event(
        "WARN",
        "device_revoked",
        &format!(
            "Administrator '{}' revoked trusted device '{}'.",
            admin.username, device_id
        ),
    );
    state.events.publish(
        EventKind::DeviceUpdated,
        None,
        Some(device_id.clone()),
        None,
        None,
        serde_json::json!({"deviceId": device_id, "revoked": true}),
    );

    Ok(Json(serde_json::json!({
        "status": "revoked",
        "device_id": device_id
    })))
}

/// Public discovery metadata (`GET /api/v1/link/info`) matching `AuraCoreClient.kt:226-234, 308-310`.
pub async fn get_link_info(
    State(state): State<AppState>,
) -> Result<Json<LinkInfoResponse>, ApiError> {
    let cfg = state.db.get_server_config()?;
    Ok(Json(LinkInfoResponse {
        server_id: cfg.server_id,
        server_name: cfg.server_name,
        node_type: "CORE".to_string(),
        api: 1,
        version: env!("CARGO_PKG_VERSION").to_string(),
        local_only: true,
        zero_telemetry: true,
        tls: TlsDiscoveryTwin {
            port: state.https_port,
            pin: state.identity.spki_pin.clone(),
        },
    }))
}

/// Atomic 6-digit pairing claim (`POST /api/v1/link/claim` & `POST /api/link/claim`).
pub async fn claim_pairing_code_handler(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    Json(payload): Json<LinkClaimRequest>,
) -> Result<Json<LinkClaimResponse>, ApiError> {
    let remote_ip = peer
        .map(|c| c.0.ip().to_string())
        .unwrap_or_else(|| "local".to_string());
    let rate_scope = format!("pair_claim:{}", remote_ip);

    let (pub_spki, pub_pin) = match payload.public_key_base64.as_deref() {
        Some(b64) if !b64.trim().is_empty() => {
            let spki = BASE64_STD
                .decode(b64.trim())
                .map_err(|_| ApiError::BadRequest("Invalid public_key_base64".to_string()))?;
            let pin = spki_pin_base64(&spki);
            (Some(spki), Some(pin))
        }
        _ => (None, None),
    };

    let default_caps = if payload.capabilities.is_empty() {
        vec![
            "stream".to_string(),
            "remote".to_string(),
            "sync".to_string(),
        ]
    } else {
        payload.capabilities.clone()
    };
    let caps_json = serde_json::to_string(&default_caps).unwrap_or_else(|_| "[]".to_string());

    let dev_name = payload.name.as_deref().unwrap_or("Aura Device");
    let dev_type = payload.device_type.as_deref().unwrap_or("CLIENT");
    let platform = payload.application.as_deref().unwrap_or(dev_type);

    let claim_result = state.db.claim_pairing_code_atomic(
        &payload.code,
        payload.device_id.as_deref(),
        dev_name,
        platform,
        dev_type,
        &remote_ip,
        pub_spki.as_deref(),
        pub_pin.as_deref(),
        &caps_json,
        &rate_scope,
    );

    let (raw_token, dev_record) = match claim_result {
        Ok(v) => v,
        Err(e) => {
            let _ = state.db.record_guard_event(
                "WARN",
                "pairing_failed",
                "Rejected invalid, expired, or conflicting pairing code claim.",
            );
            return Err(ApiError::from(e));
        }
    };

    state.p2p_pairing.cancel();
    state
        .discovery
        .set_connection_state(&dev_record.id, ConnectionState::Connected);

    let _ = state.db.record_guard_event(
        "INFO",
        "device_paired",
        &format!(
            "Paired trusted device '{}' ({}) for profile '{}'.",
            dev_record.name, dev_record.id, dev_record.profile_id
        ),
    );

    state.events.publish(
        EventKind::DeviceConnected,
        Some(dev_record.id.clone()),
        None,
        Some(dev_record.profile_id.clone()),
        None,
        serde_json::json!({
            "deviceId": dev_record.id,
            "name": dev_record.name,
            "platform": dev_record.platform,
        }),
    );

    let backups = state.backups.clone();
    let db_clone = state.db.clone();
    let reason = format!("Automatic backup after pairing device '{}'", dev_record.id);
    let auto_backup =
        tokio::task::spawn_blocking(move || backups.create_encrypted_backup(&db_clone, &reason))
            .await
            .ok()
            .and_then(|r| match r {
                Ok(summary) => Some(serde_json::json!({
                    "status": "backup_completed",
                    "filename": summary.filename,
                    "sha256": summary.sha256,
                })),
                Err(err) => {
                    tracing::warn!("Automatic post-pairing backup failed: {}", err);
                    None
                }
            });

    let cfg = state.db.get_server_config()?;
    Ok(Json(LinkClaimResponse {
        status: "paired".to_string(),
        token: raw_token,
        device_id: dev_record.id.clone(),
        name: dev_record.name.clone(),
        server: ClaimServerInfo {
            server_id: cfg.server_id,
            server_name: cfg.server_name,
            node_type: "CORE".to_string(),
            api: 1,
        },
        device: ClaimDeviceInfo {
            id: dev_record.id,
            name: dev_record.name,
            device_type: dev_record.device_type,
            can_stream: true,
            can_remote: true,
        },
        backup: auto_backup,
    }))
}

/// P2P ECDH + 6-digit PIN handshake Step 1 (`POST /api/auraconnect/pair/init` & `/auraconnect/pair/init`).
pub async fn p2p_pair_init_handler(
    State(state): State<AppState>,
    Json(req): Json<PairingInitRequest>,
) -> Result<Json<PairingChallengeResponse>, ApiError> {
    state
        .p2p_pairing
        .handle_init(req)
        .map(Json)
        .map_err(ApiError::BadRequest)
}

/// P2P ECDH + 6-digit PIN handshake Step 2 (`POST /api/auraconnect/pair/confirm` & `/auraconnect/pair/confirm`).
#[allow(clippy::result_large_err)]
pub async fn p2p_pair_confirm_handler(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    Json(req): Json<PairingConfirmRequest>,
) -> Result<Json<PairingCompleteResponse>, (StatusCode, Json<PairingCompleteResponse>)> {
    let verified = match state.p2p_pairing.handle_confirm(req) {
        Ok(v) => v,
        Err(resp) => return Err((StatusCode::UNAUTHORIZED, Json(resp))),
    };

    // Consume active DB pairing code as well
    let _ = state.db.cancel_pairing_codes();

    let remote_ip = peer
        .map(|c| c.0.ip().to_string())
        .unwrap_or_else(|| "local".to_string());
    let shared_enc = state
        .vault
        .seal_secret("device-p2p-shared-key-v1", &verified.derived_shared_key)
        .unwrap_or_default();
    let caps_vec: Vec<String> = verified
        .client_device
        .capabilities
        .iter()
        .cloned()
        .collect();
    let caps_json = serde_json::to_string(&caps_vec).unwrap_or_else(|_| "[]".to_string());

    let (token, rec) = state
        .db
        .register_ecdh_paired_device(
            &verified.client_device.id,
            &verified.client_device.name,
            &format!("{:?}", verified.client_device.platform),
            &format!("{:?}", verified.client_device.role),
            &remote_ip,
            &verified.client_public_key_spki,
            &verified.client_public_key_pin,
            &shared_enc,
            &caps_json,
            "p_admin",
        )
        .map_err(|e| {
            (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(PairingCompleteResponse {
                    accepted: false,
                    host_device: None,
                    token: None,
                    error: Some(e.to_string()),
                }),
            )
        })?;

    state
        .discovery
        .set_connection_state(&rec.id, ConnectionState::Connected);

    let backups = state.backups.clone();
    let db_clone = state.db.clone();
    let reason = format!("Automatic backup after P2P pairing device '{}'", rec.id);
    let _ =
        tokio::task::spawn_blocking(move || backups.create_encrypted_backup(&db_clone, &reason))
            .await;

    let cfg = state.db.get_server_config().ok();
    let host_dev = aura_connect::DeviceInfo {
        id: cfg
            .as_ref()
            .map(|c| c.server_id.clone())
            .unwrap_or_else(|| "core".to_string()),
        name: cfg
            .as_ref()
            .map(|c| c.server_name.clone())
            .unwrap_or_else(|| "AuraServer".to_string()),
        platform: aura_connect::Platform::Server,
        role: aura_connect::NodeRole::Core,
        protocol_version: 1,
        capabilities: std::collections::BTreeSet::from([
            "sync.snapshot".to_string(),
            "media.stream".to_string(),
            "remote.hub".to_string(),
        ]),
    };

    Ok(Json(PairingCompleteResponse {
        accepted: true,
        host_device: Some(host_dev),
        token: Some(token),
        error: None,
    }))
}

pub async fn get_link_me(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    if let Some(ref dev_id) = p.device_id {
        state
            .discovery
            .set_connection_state(dev_id, ConnectionState::Ready);
    }
    Ok(Json(serde_json::json!({
        "status": "ok",
        "device_id": p.device_id,
        "username": p.username,
        "role": p.role.as_str(),
        "profile_id": p.profile_id,
    })))
}

/// Self-disconnect endpoint (`DELETE /api/v1/link/me` -> `204 No Content`, `AuraCoreClient.kt:329, 663`).
pub async fn delete_link_me(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<StatusCode, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    if let Some(dev_id) = p.device_id {
        let _ = state.db.revoke_paired_device(&dev_id);
        state
            .discovery
            .set_connection_state(&dev_id, ConnectionState::Revoked);
    }
    Ok(StatusCode::NO_CONTENT)
}

pub async fn get_link_devices(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    let devices: Vec<serde_json::Value> = state
        .db
        .list_trusted_devices()?
        .into_iter()
        .filter(|d| !d.revoked && p.can_access_profile(&d.profile_id))
        .map(|d| {
            serde_json::json!({
                "id": d.id,
                "name": d.name,
                "platform": d.platform,
                "type": d.device_type,
                "ip": d.ip,
                "last_seen": d.last_seen,
                "online": matches!(
                    state.discovery.get_connection_state(&d.id),
                    ConnectionState::Connected | ConnectionState::Ready | ConnectionState::Synchronizing
                ),
            })
        })
        .collect();
    Ok(Json(serde_json::json!({ "devices": devices })))
}

pub async fn get_link_auraguard(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let ts = detect_tailscale_status(state.https_port);
    Ok(Json(serde_json::json!({
        "enabled": true,
        "pin": state.identity.spki_pin,
        "https_port": state.https_port,
        "tailscale_url": ts.tailscale_url,
    })))
}

#[derive(Deserialize, Default)]
pub struct CertificateRenewRequest {
    pub spki_base64: Option<String>,
    pub challenge_base64: Option<String>,
    pub signature_base64: Option<String>,
}

/// Real X.509 device client certificate issuance & renewal (`POST /api/auraguard/certificate/renew` & `/api/v1/link/auraguard/enroll`).
/// Authenticates the device, verifies authorization and proof-of-possession, rejects revoked devices,
/// issues a genuine CA-signed X.509 v3 DER certificate, updates `paired_devices` epoch, and returns `application/pkix-cert`.
pub async fn renew_certificate_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    body_bytes: axum::body::Bytes,
) -> Result<Response, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let device_id = principal.device_id.ok_or_else(|| {
        ApiError::Forbidden(
            "Certificate renewal requires an authenticated trusted device".to_string(),
        )
    })?;

    let req_opt: CertificateRenewRequest = if body_bytes.is_empty() {
        CertificateRenewRequest::default()
    } else {
        serde_json::from_slice(&body_bytes).map_err(|_| {
            ApiError::BadRequest("Invalid certificate renewal JSON body".to_string())
        })?
    };

    let spki = match req_opt.spki_base64 {
        Some(s) if !s.trim().is_empty() => Some(
            BASE64_STD
                .decode(s.trim())
                .map_err(|_| ApiError::BadRequest("Invalid spki_base64".to_string()))?,
        ),
        _ => None,
    };
    let challenge = match req_opt.challenge_base64 {
        Some(s) if !s.trim().is_empty() => Some(
            BASE64_STD
                .decode(s.trim())
                .map_err(|_| ApiError::BadRequest("Invalid challenge_base64".to_string()))?,
        ),
        _ => None,
    };
    let signature = match req_opt.signature_base64 {
        Some(s) if !s.trim().is_empty() => Some(
            BASE64_STD
                .decode(s.trim())
                .map_err(|_| ApiError::BadRequest("Invalid signature_base64".to_string()))?,
        ),
        _ => None,
    };

    let cert_der = state.identity.issue_or_renew_device_certificate(
        &state.db,
        &device_id,
        spki.as_deref(),
        challenge.as_deref(),
        signature.as_deref(),
    )?;

    Ok(([(header::CONTENT_TYPE, "application/pkix-cert")], cert_der).into_response())
}

pub async fn auraconnect_hello(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<ConnectHelloResponse>, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    if let Some(ref dev_id) = p.device_id {
        state
            .discovery
            .set_connection_state(dev_id, ConnectionState::Ready);
    }
    let cfg = state.db.get_server_config()?;
    Ok(Json(ConnectHelloResponse {
        status: "ok".to_string(),
        protocol: "AuraConnect/1.0".to_string(),
        role: "core".to_string(),
        server_id: cfg.server_id,
        server_name: cfg.server_name,
        local_only: true,
    }))
}

/// Dispatches an AuraConnect `Envelope` (`POST /api/auraconnect/dispatch`), routing sync mutations to `SyncEngine`
/// and relaying targeted or broadcast envelopes over the real-time `EventBus`.
pub async fn auraconnect_dispatch(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(envelope): Json<Envelope>,
) -> Result<(StatusCode, Json<serde_json::Value>), ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;

    // Route sync/playlist/favorite/watchlist/progress envelopes to `SyncEngine`
    let sync_rev = state.sync.handle_sync_envelope(
        &principal,
        &envelope.module,
        &envelope.action,
        &envelope.payload,
    )?;

    let target = if envelope.target_id.trim().is_empty() || envelope.target_id == "core" {
        None
    } else {
        Some(envelope.target_id.clone())
    };

    let evt = state.events.publish(
        if sync_rev.is_some() {
            EventKind::SynchronizationCompleted
        } else {
            EventKind::EnvelopeDispatched
        },
        principal
            .device_id
            .clone()
            .or_else(|| Some(envelope.sender_id.clone())),
        target,
        Some(principal.profile_id.clone()),
        sync_rev,
        serde_json::to_value(&envelope).unwrap_or(serde_json::Value::Null),
    );

    Ok((
        StatusCode::ACCEPTED,
        Json(serde_json::json!({
            "status": "accepted",
            "eventId": evt.event_id,
            "revision": sync_rev,
        })),
    ))
}

#[derive(Deserialize, Default)]
pub struct StreamQuery {
    #[serde(rename = "deviceId")]
    pub device_id: Option<String>,
    pub since: Option<u64>,
}

struct SseConnectionGuard {
    device_id: Option<String>,
    discovery: aura_connect::DiscoveryRegistry,
    events: aura_connect::EventBus,
    profile_id: String,
}

impl Drop for SseConnectionGuard {
    fn drop(&mut self) {
        if let Some(ref dev_id) = self.device_id {
            self.discovery
                .set_connection_state(dev_id, ConnectionState::Offline);
            self.events.publish(
                EventKind::DeviceDisconnected,
                Some(dev_id.clone()),
                None,
                Some(self.profile_id.clone()),
                None,
                serde_json::json!({"deviceId": dev_id, "online": false}),
            );
        }
    }
}

/// Persistent real-time SSE stream (`GET /api/auraconnect/stream` & `/api/events`) with authentication,
/// profile/device filtering, `Last-Event-ID` catch-up, backpressure lag handling, heartbeat, and disconnect cleanup!
pub async fn auraconnect_stream_sse(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<StreamQuery>,
) -> Result<Sse<impl futures_util::Stream<Item = Result<SseEvent, Infallible>>>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let sub_device_id = principal.device_id.clone().or(query.device_id);
    let sub_profile = principal.profile_id.clone();
    let is_admin = principal.is_admin();

    if let Some(ref dev_id) = sub_device_id {
        state
            .discovery
            .set_connection_state(dev_id, ConnectionState::Ready);
    }

    let last_event_id: Option<u64> = headers
        .get("last-event-id")
        .and_then(|h| h.to_str().ok())
        .and_then(|s| s.trim().parse::<u64>().ok())
        .or(query.since);

    let missed = last_event_id
        .map(|seq| state.events.replay_since(seq))
        .unwrap_or_default();

    let rx = state.events.subscribe();
    let conn_guard = SseConnectionGuard {
        device_id: sub_device_id.clone(),
        discovery: state.discovery.clone(),
        events: state.events.clone(),
        profile_id: sub_profile.clone(),
    };

    let stream = futures_util::stream::unfold(
        (rx, missed.into_iter(), Some(conn_guard), false),
        move |(mut rx, mut replay_iter, guard, mut sent_hello)| {
            let sub_dev = sub_device_id.clone();
            let sub_prof = sub_profile.clone();
            async move {
                if !sent_hello {
                    sent_hello = true;
                    let hello = serde_json::json!({
                        "status": "connected",
                        "protocol": "AuraConnect/1.0",
                        "profileId": sub_prof,
                    });
                    let ev = SseEvent::default().event("hello").data(hello.to_string());
                    return Some((Ok(ev), (rx, replay_iter, guard, sent_hello)));
                }

                for env in replay_iter.by_ref() {
                    if env.matches_subscriber(sub_dev.as_deref(), &sub_prof, is_admin) {
                        let data = serde_json::to_string(&env).unwrap_or_else(|_| "{}".to_string());
                        let ev = SseEvent::default()
                            .id(env.event_id)
                            .event(env.event_type)
                            .data(data);
                        return Some((Ok(ev), (rx, replay_iter, guard, sent_hello)));
                    }
                }

                loop {
                    match rx.recv().await {
                        Ok(env) => {
                            if env.matches_subscriber(sub_dev.as_deref(), &sub_prof, is_admin) {
                                let data = serde_json::to_string(&env)
                                    .unwrap_or_else(|_| "{}".to_string());
                                let ev = SseEvent::default()
                                    .id(env.event_id)
                                    .event(env.event_type)
                                    .data(data);
                                return Some((Ok(ev), (rx, replay_iter, guard, sent_hello)));
                            }
                        }
                        Err(RecvError::Lagged(skipped)) => {
                            // Backpressure recovery: instruct client to resynchronize delta state
                            let notice = serde_json::json!({
                                "resyncRequired": true,
                                "skippedEvents": skipped,
                            });
                            let ev = SseEvent::default().event("resync").data(notice.to_string());
                            return Some((Ok(ev), (rx, replay_iter, guard, sent_hello)));
                        }
                        Err(RecvError::Closed) => return None,
                    }
                }
            }
        },
    );

    Ok(Sse::new(stream).keep_alive(
        KeepAlive::new()
            .interval(Duration::from_secs(15))
            .text("heartbeat"),
    ))
}

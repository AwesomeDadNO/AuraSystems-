use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    AppState,
};
use aura_connect::detect_tailscale_status;
use aura_db::sha256_hex;
use axum::{
    extract::{Path, State},
    http::HeaderMap,
    Json,
};
use serde::{Deserialize, Serialize};
use std::path::Path as StdPath;

#[derive(Serialize, Deserialize, Clone)]
pub struct ServerSettingsResponse {
    pub server_id: String,
    pub server_name: String,
    pub version: String,
    pub https_port: u16,
    pub telemetry_enabled: bool,
    pub local_only_mode: bool,
    pub jarvis_enabled: bool,
    pub jarvis_runtime_state: String,
    pub musicbrainz_enabled: bool,
    pub tmdb_enabled: bool,
    pub has_tmdb_key: bool,
    pub tailscale_enabled: bool,
    pub tailscale_connected: bool,
    pub tailscale_mode: String,
    pub tailscale_node_name: Option<String>,
    pub tailscale_backend_state: String,
    pub tailscale_ip: Option<String>,
    pub tailscale_magic_dns: Option<String>,
    pub has_tailscale_key: bool,
    pub tailscale_key_masked: Option<String>,
    pub music_dir: String,
    pub video_dir: String,
    pub backup_retention_count: usize,
    pub update_channel_status: String,
}

#[derive(Deserialize)]
pub struct UpdateSettingsRequest {
    pub server_name: Option<String>,
    pub jarvis_enabled: Option<bool>,
    pub musicbrainz_enabled: Option<bool>,
    pub tmdb_enabled: Option<bool>,
    pub tailscale_enabled: Option<bool>,
    pub tailscale_api_key: Option<String>,
    pub tmdb_api_key: Option<String>,
    pub music_dir: Option<String>,
    pub video_dir: Option<String>,
    pub backup_retention_count: Option<usize>,
}

pub async fn get_settings(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<ServerSettingsResponse>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let cfg = state.db.get_server_config()?;
    let ts = detect_tailscale_status(state.https_port);

    let has_ts = cfg
        .tailscale_api_key
        .as_ref()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);
    let ts_masked = cfg.tailscale_api_key.as_ref().and_then(|k| {
        if k.len() > 6 {
            Some(format!("tskey-***{}", &k[k.len() - 4..]))
        } else if !k.is_empty() {
            Some("tskey-***".to_string())
        } else {
            None
        }
    });
    let has_tmdb = cfg
        .tmdb_api_key
        .as_ref()
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);

    let auth_rt = state.jarvis.authoritative_runtime_status();
    let jcfg = state.db.get_jarvis_config().ok();
    let jarvis_enabled = jcfg
        .as_ref()
        .map(|c| c.enabled)
        .unwrap_or(cfg.jarvis_enabled);

    Ok(Json(ServerSettingsResponse {
        server_id: cfg.server_id,
        server_name: cfg.server_name,
        version: env!("CARGO_PKG_VERSION").to_string(),
        https_port: state.https_port,
        telemetry_enabled: false,
        local_only_mode: true,
        jarvis_enabled,
        jarvis_runtime_state: auth_rt.display_state,
        musicbrainz_enabled: cfg.musicbrainz_enabled,
        tmdb_enabled: cfg.tmdb_enabled && has_tmdb,
        has_tmdb_key: has_tmdb,
        tailscale_enabled: cfg.tailscale_enabled,
        tailscale_connected: ts.connected,
        tailscale_mode: ts.mode,
        tailscale_node_name: ts.node_name,
        tailscale_backend_state: ts.backend_state,
        tailscale_ip: ts.tailscale_ip,
        tailscale_magic_dns: ts.magic_dns_name,
        has_tailscale_key: has_ts,
        tailscale_key_masked: ts_masked,
        music_dir: cfg.music_dir.unwrap_or_default(),
        video_dir: cfg.video_dir.unwrap_or_default(),
        backup_retention_count: cfg.backup_retention_count,
        update_channel_status: "Unavailable (Manual signed release packages only)".to_string(),
    }))
}

pub async fn update_settings(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<UpdateSettingsRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let mut cfg = state.db.get_server_config()?;

    if let Some(name) = payload.server_name {
        if !name.trim().is_empty() {
            cfg.server_name = name.trim().to_string();
        }
    }
    if let Some(j) = payload.jarvis_enabled {
        cfg.jarvis_enabled = j;
        if let Ok(mut jcfg) = state.db.get_jarvis_config() {
            jcfg.enabled = j;
            if j && jcfg.active_model_id.is_none() {
                if let Ok(models) = aura_jarvis::ensure_catalog_seeded_with_dir(
                    &state.db,
                    Some(&state.jarvis.models_dir),
                ) {
                    if let Some(m) = models.iter().find(|m| m.verified) {
                        jcfg.active_model_id = Some(m.id.clone());
                    }
                }
            }
            let _ = state.db.update_jarvis_config(&jcfg);
            if let Ok(models) = aura_jarvis::ensure_catalog_seeded_with_dir(
                &state.db,
                Some(&state.jarvis.models_dir),
            ) {
                aura_jarvis::JarvisService::apply_runtime_from_config(
                    &state.jarvis.runtime,
                    &jcfg,
                    &models,
                    Some(&state.jarvis.models_dir),
                );
            }
        }
    }
    if let Some(mb) = payload.musicbrainz_enabled {
        cfg.musicbrainz_enabled = mb;
    }
    if let Some(te) = payload.tmdb_enabled {
        cfg.tmdb_enabled = te;
    }
    if let Some(tse) = payload.tailscale_enabled {
        cfg.tailscale_enabled = tse;
    }
    if let Some(ts) = payload.tailscale_api_key {
        let trimmed = ts.trim();
        if trimmed == "__CLEAR__" {
            cfg.tailscale_api_key = None;
            cfg.tailscale_enabled = false;
        } else if !trimmed.is_empty() {
            cfg.tailscale_api_key = Some(trimmed.to_string());
        }
    }
    if let Some(tmdb) = payload.tmdb_api_key {
        let trimmed = tmdb.trim();
        if trimmed == "__CLEAR__" {
            cfg.tmdb_api_key = None;
            cfg.tmdb_enabled = false;
        } else if !trimmed.is_empty() {
            cfg.tmdb_api_key = Some(trimmed.to_string());
            cfg.tmdb_enabled = true;
        }
    }
    if let Some(m) = payload.music_dir {
        let trimmed = m.trim();
        if !trimmed.is_empty() {
            cfg.music_dir = Some(trimmed.to_string());
            let id = format!("lib_{}", &sha256_hex(trimmed.as_bytes())[..12]);
            let avail = StdPath::new(trimmed).is_dir();
            let _ = state
                .db
                .upsert_media_library(&id, "Music", "music", trimmed, avail);
        }
    }
    if let Some(v) = payload.video_dir {
        let trimmed = v.trim();
        if !trimmed.is_empty() {
            cfg.video_dir = Some(trimmed.to_string());
            let id = format!("lib_{}", &sha256_hex(trimmed.as_bytes())[..12]);
            let avail = StdPath::new(trimmed).is_dir();
            let _ = state
                .db
                .upsert_media_library(&id, "Videos", "movies", trimmed, avail);
        }
    }
    if let Some(ret) = payload.backup_retention_count {
        cfg.backup_retention_count = ret.clamp(1, 100);
    }

    state.db.update_server_config(&cfg)?;
    let _ = state.db.record_guard_event(
        "INFO",
        "settings_updated",
        &format!(
            "Administrator '{}' updated server configuration.",
            admin.username
        ),
    );

    Ok(Json(serde_json::json!({
        "status": "saved",
        "message": "Server settings persisted locally."
    })))
}

// -----------------------------------------------------------------------------
// Honest Smart-Home Integration Boundary (Section 17.5: Zero Demo Devices!)
// -----------------------------------------------------------------------------
pub async fn get_home_devices(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<Vec<serde_json::Value>>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    // No real smart-home hardware adapter is configured: return an honest empty array, NEVER fake devices!
    Ok(Json(Vec::new()))
}

pub async fn get_v1_home_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    Ok(Json(serde_json::json!({
        "available": false,
        "integration_status": "not_configured",
        "message": "No local smart-home bridge (Matter/Hue/Home Assistant) is configured.",
        "devices": [],
    })))
}

pub async fn reject_unconfigured_home_action(
    State(state): State<AppState>,
    headers: HeaderMap,
    _path: Option<Path<String>>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _p = authenticate_principal(&headers, &state.db)?;
    Err(ApiError::Unavailable(
        "smart_home_not_configured",
        "No smart-home adapter is configured; device state cannot be modified.".to_string(),
    ))
}

use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    AppState,
};
use aura_db::sha256_hex;
use aura_guard::LocalSecretVault;
use axum::{
    extract::{Path, State},
    http::HeaderMap,
    Json,
};
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use serde::{Deserialize, Serialize};
use std::path::Path as StdPath;

const TAILSCALE_VAULT_CONTEXT: &str = "tailscale-auth-key-v1";
const SEALED_PREFIX: &str = "vault_v1:";

pub fn seal_tailscale_key(vault: &LocalSecretVault, plaintext: &str) -> String {
    let trimmed = plaintext.trim();
    if trimmed.is_empty() || trimmed.starts_with(SEALED_PREFIX) {
        return trimmed.to_string();
    }
    match vault.seal_secret(TAILSCALE_VAULT_CONTEXT, trimmed.as_bytes()) {
        Ok(ct) => format!("{}{}", SEALED_PREFIX, BASE64_STD.encode(ct)),
        Err(_) => trimmed.to_string(),
    }
}

pub fn open_tailscale_key(vault: &LocalSecretVault, stored: Option<&str>) -> Option<String> {
    let raw = stored?.trim();
    if raw.is_empty() {
        return None;
    }
    if let Some(b64) = raw.strip_prefix(SEALED_PREFIX) {
        let ct = BASE64_STD.decode(b64).ok()?;
        let pt = vault.open_secret(TAILSCALE_VAULT_CONTEXT, &ct).ok()?;
        String::from_utf8(pt)
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
    } else {
        Some(raw.to_string())
    }
}

pub fn mask_tailscale_key(vault: &LocalSecretVault, stored: Option<&str>) -> Option<String> {
    let key = open_tailscale_key(vault, stored)?;
    if key.len() > 6 {
        Some(format!("tskey-***{}", &key[key.len() - 4..]))
    } else {
        Some("tskey-***".to_string())
    }
}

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
    pub tailscale_url: Option<String>,
    pub has_tailscale_key: bool,
    pub tailscale_key_masked: Option<String>,
    pub tailscale_host_installed: bool,
    pub tailscale_host_connected: bool,
    pub tailscale_host_state: String,
    pub tailscale_host_node_name: Option<String>,
    pub tailscale_host_ip: Option<String>,
    pub tailscale_host_magic_dns: Option<String>,
    pub tailscale_managed_available: bool,
    pub tailscale_managed_identity_persisted: bool,
    pub tailscale_managed_running: bool,
    pub tailscale_managed_connected: bool,
    pub tailscale_managed_state: String,
    pub tailscale_managed_hostname: String,
    pub tailscale_managed_ip: Option<String>,
    pub tailscale_managed_magic_dns: Option<String>,
    pub tailscale_managed_url: Option<String>,
    pub tailscale_managed_error: Option<String>,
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

#[derive(Deserialize, Default)]
pub struct TailscaleConnectRequest {
    pub auth_key: Option<String>,
    pub hostname: Option<String>,
}

pub async fn get_settings(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<ServerSettingsResponse>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let mut cfg = state.db.get_server_config()?;

    // Transparently upgrade any legacy plaintext Tailscale key in SQLite to AES-256-GCM vault sealing
    if let Some(ref existing) = cfg.tailscale_api_key {
        if !existing.trim().is_empty() && !existing.starts_with(SEALED_PREFIX) {
            cfg.tailscale_api_key = Some(seal_tailscale_key(&state.vault, existing));
            let _ = state.db.update_server_config(&cfg);
        }
    }

    let ts = state.tsnet.combined_status();
    let ts_masked = mask_tailscale_key(&state.vault, cfg.tailscale_api_key.as_deref());
    let has_ts = ts_masked.is_some();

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
        tailscale_mode: ts.active_mode,
        tailscale_node_name: ts.node_name,
        tailscale_backend_state: ts.backend_state,
        tailscale_ip: ts.tailscale_ip,
        tailscale_magic_dns: ts.magic_dns_name,
        tailscale_url: ts.tailscale_url,
        has_tailscale_key: has_ts,
        tailscale_key_masked: ts_masked,
        tailscale_host_installed: ts.host_daemon.installed,
        tailscale_host_connected: ts.host_daemon.connected,
        tailscale_host_state: ts.host_daemon.backend_state,
        tailscale_host_node_name: ts.host_daemon.node_name,
        tailscale_host_ip: ts.host_daemon.tailscale_ip,
        tailscale_host_magic_dns: ts.host_daemon.magic_dns_name,
        tailscale_managed_available: ts.managed_node_available,
        tailscale_managed_identity_persisted: ts.managed_node_identity_persisted,
        tailscale_managed_running: ts.managed_node_running,
        tailscale_managed_connected: ts.managed_node_connected,
        tailscale_managed_state: ts.managed_node_backend_state,
        tailscale_managed_hostname: ts.managed_node_hostname,
        tailscale_managed_ip: ts.managed_node_ip,
        tailscale_managed_magic_dns: ts.managed_node_magic_dns,
        tailscale_managed_url: ts.managed_node_url,
        tailscale_managed_error: ts.managed_node_error,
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
            cfg.tailscale_api_key = Some(seal_tailscale_key(&state.vault, trimmed));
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

/// `GET /api/v1/tailscale/status` — Returns detailed Mode A (Host Daemon) and Mode B (Managed tsnet Node) status.
pub async fn get_tailscale_status_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<aura_connect::CombinedTailscaleStatus>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    Ok(Json(state.tsnet.combined_status()))
}

/// `POST /api/v1/tailscale/connect` — Connects or reconnects the independent Mode B `tsnet` managed node.
pub async fn connect_tailscale_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<TailscaleConnectRequest>,
) -> Result<Json<aura_connect::CombinedTailscaleStatus>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let mut cfg = state.db.get_server_config()?;

    let provided_key = payload
        .auth_key
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);

    if let Some(ref k) = provided_key {
        cfg.tailscale_api_key = Some(seal_tailscale_key(&state.vault, k));
    }
    cfg.tailscale_enabled = true;
    state.db.update_server_config(&cfg)?;

    let effective_key = provided_key.or_else(|| {
        if state.tsnet.identity_persisted() {
            // Reconnect using persisted node identity without re-submitting an Auth Key
            None
        } else {
            open_tailscale_key(&state.vault, cfg.tailscale_api_key.as_deref())
        }
    });

    let hostname = payload
        .hostname
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("auraserver");

    let status = state
        .tsnet
        .connect(effective_key, hostname)
        .await
        .map_err(ApiError::BadRequest)?;

    let _ = state.db.record_guard_event(
        "INFO",
        "tailscale_managed_node_connect",
        &format!(
            "Administrator '{}' initiated Mode B managed Tailscale node '{}' (state: {}).",
            admin.username, status.managed_node_hostname, status.managed_node_backend_state
        ),
    );

    Ok(Json(status))
}

/// `POST /api/v1/tailscale/disconnect` — Disconnects the Mode B `tsnet` managed node while preserving its persisted identity.
pub async fn disconnect_tailscale_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<aura_connect::CombinedTailscaleStatus>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let mut cfg = state.db.get_server_config()?;
    cfg.tailscale_enabled = false;
    state.db.update_server_config(&cfg)?;

    let status = state.tsnet.disconnect();
    let _ = state.db.record_guard_event(
        "INFO",
        "tailscale_managed_node_disconnect",
        &format!(
            "Administrator '{}' disconnected Mode B managed Tailscale node (host Tailscale untouched).",
            admin.username
        ),
    );
    Ok(Json(status))
}

/// `POST /api/v1/tailscale/remove` — Disconnects the Mode B `tsnet` managed node, deletes its persisted identity, and clears any stored Auth Key.
pub async fn remove_tailscale_node_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<aura_connect::CombinedTailscaleStatus>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let mut cfg = state.db.get_server_config()?;
    cfg.tailscale_enabled = false;
    cfg.tailscale_api_key = None;
    state.db.update_server_config(&cfg)?;

    let status = state.tsnet.remove_node();
    let _ = state.db.record_guard_event(
        "INFO",
        "tailscale_managed_node_removed",
        &format!(
            "Administrator '{}' removed Mode B managed Tailscale node identity and cleared stored Auth Key.",
            admin.username
        ),
    );
    Ok(Json(status))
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

#[cfg(test)]
mod tests {
    use super::*;
    use aura_connect::TsnetNodeSupervisor;

    #[test]
    fn test_tailscale_vault_key_sealing_and_tsnet_lifecycle() {
        let vault = LocalSecretVault::ephemeral_for_tests();
        let raw_key = "tskey-auth-k123456789ABCDEF-secret9876";
        let sealed = seal_tailscale_key(&vault, raw_key);
        assert!(sealed.starts_with("vault_v1:"));
        assert!(!sealed.contains(raw_key));
        assert!(!sealed.contains("secret9876"));

        let opened = open_tailscale_key(&vault, Some(&sealed)).expect("must open");
        assert_eq!(opened, raw_key);

        let masked = mask_tailscale_key(&vault, Some(&sealed)).expect("must mask");
        assert_eq!(masked, "tskey-***9876");

        let tmp = std::env::temp_dir().join(format!(
            "aura_tsnet_test_{}",
            aura_db::generate_random_hex(6)
        ));
        let _ = std::fs::create_dir_all(&tmp);
        let sup = TsnetNodeSupervisor::new(&tmp, 8443);
        assert!(!sup.identity_persisted());
        let st0 = sup.combined_status();
        assert!(!st0.managed_node_connected);

        // Simulate persisted authenticated tsnet identity in isolated state_dir
        let _ = std::fs::create_dir_all(sup.state_dir());
        std::fs::write(
            sup.state_dir().join("tailscaled.state"),
            b"{\"_machinekey\":\"abc\",\"_current-profile\":\"profile-1\",\"_profiles\":\"p\"}",
        )
        .expect("write state");
        assert!(sup.identity_persisted());

        // Disconnect preserves persisted identity
        let st_disc = sup.disconnect();
        assert!(!st_disc.managed_node_connected);
        assert!(st_disc.managed_node_identity_persisted);
        assert!(sup.identity_persisted());

        // Remove Node wipes isolated state_dir without touching host Tailscale
        let st_rem = sup.remove_node();
        assert!(!st_rem.managed_node_connected);
        assert!(!st_rem.managed_node_identity_persisted);
        assert!(!sup.identity_persisted());

        let _ = std::fs::remove_dir_all(&tmp);
    }
}

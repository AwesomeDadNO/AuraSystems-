use crate::{auth::authenticate_principal, errors::ApiError, AppState};
use axum::{
    extract::State,
    http::{HeaderMap, StatusCode},
    Json,
};

/// Lightweight unauthenticated process liveness & basic readiness probe (`GET /healthz`).
/// Exposes zero sensitive internal paths or credentials.
pub async fn healthz_handler(
    State(state): State<AppState>,
) -> (StatusCode, Json<serde_json::Value>) {
    let db_ok = state.db.integrity_check().unwrap_or(false);
    let status = if db_ok {
        StatusCode::OK
    } else {
        StatusCode::SERVICE_UNAVAILABLE
    };
    (
        status,
        Json(serde_json::json!({
            "liveness": "ok",
            "readiness": if db_ok { "ready" } else { "degraded" },
            "version": env!("CARGO_PKG_VERSION"),
        })),
    )
}

/// Detailed authenticated subsystem health (`GET /api/health`).
pub async fn detailed_health_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let db_ok = state.db.integrity_check().unwrap_or(false);
    let libs = state.db.list_media_libraries().unwrap_or_default();
    let available_libs = libs.iter().filter(|l| l.available).count();
    let (audio_count, video_count, unavailable_items) =
        state.db.media_counts().unwrap_or((0, 0, 0));
    let trusted_devices = state
        .db
        .list_trusted_devices()
        .map(|d| d.into_iter().filter(|x| !x.revoked).count())
        .unwrap_or(0);
    let active_sessions = state.playback.list_sessions_for_profile("", true).len();
    let backup = state.backups.status_report(&state.db);
    let ts = state.tsnet.combined_status();
    let cfg = state.db.get_server_config()?;

    let sh_status = state.smarthub.status().ok();
    let j_auth = state.jarvis.authoritative_runtime_status();

    Ok(Json(serde_json::json!({
        "liveness": "ok",
        "readiness": if db_ok { "ready" } else { "degraded" },
        "version": env!("CARGO_PKG_VERSION"),
        "server_id": cfg.server_id,
        "server_name": cfg.server_name,
        "database": {
            "healthy": db_ok,
            "schema_version": state.db.schema_version().unwrap_or(0),
        },
        "media": {
            "configured_libraries": libs.len(),
            "available_libraries": available_libs,
            "audio_count": audio_count,
            "video_count": video_count,
            "unavailable_items": unavailable_items,
            "scan_running": state.scanner.progress_snapshot().running,
        },
        "auraconnect": {
            "status": "operational",
            "trusted_devices": trusted_devices,
            "active_playback_sessions": active_sessions,
            "latest_event_sequence": state.events.latest_sequence(),
        },
        "auraguard": {
            "status": "operational",
            "tls_active": state.tls_operational,
            "jarvis_state": j_auth.display_state,
            "jarvis_backend_state": j_auth.state,
            "jarvis_status": j_auth.status_summary,
            "jarvis_active_model": j_auth.active_model_name,
        },
        "backup": {
            "status": backup.status,
            "verified_snapshots": backup.snapshot_count,
            "last_backup": backup.last_backup,
        },
        "integrations": {
            "tailscale": {
                "installed": ts.installed,
                "connected": ts.connected,
                "mode": ts.active_mode,
                "node_name": ts.node_name,
                "tailscale_ip": ts.tailscale_ip,
                "magic_dns_name": ts.magic_dns_name,
                "backend_state": ts.backend_state,
            },
            "musicbrainz_enabled": cfg.musicbrainz_enabled,
            "tmdb_enabled": cfg.tmdb_enabled && cfg.tmdb_api_key.as_deref().map(|s| !s.is_empty()).unwrap_or(false),
            "smarthub": sh_status.map(|s| s.connection_state).unwrap_or_else(|| "not_configured".to_string()),
        }
    })))
}

use crate::{
    auth::{enforce_same_origin_for_cookie_mutation, is_local_loopback_request, require_admin},
    errors::ApiError,
    AppState,
};
use axum::{
    extract::{ConnectInfo, Query, State},
    http::HeaderMap,
    Json,
};
use serde::{Deserialize, Serialize};
use std::fs;
use std::net::SocketAddr;
#[cfg(target_os = "macos")]
use std::path::Path as StdPath;

#[derive(Deserialize)]
pub struct FsDirsQuery {
    pub path: Option<String>,
}

#[derive(Serialize)]
pub struct FsDirEntry {
    pub name: String,
    pub path: String,
}

#[derive(Deserialize)]
pub struct FsMkdirRequest {
    pub parent_path: String,
    pub name: String,
}

/// Restricts server filesystem browsing strictly to:
/// 1. Authenticated Administrator sessions, OR
/// 2. Local loopback initial onboarding before any user exists (never remote unauthenticated callers!).
fn authorize_filesystem_access(
    peer: Option<SocketAddr>,
    headers: &HeaderMap,
    state: &AppState,
) -> Result<bool, ApiError> {
    let is_local = is_local_loopback_request(peer, headers);
    if state.db.is_setup_completed()? {
        require_admin(headers, state)?;
        Ok(is_local)
    } else if is_local {
        Ok(true)
    } else {
        // Remote onboarding callers may ONLY browse if presenting the valid bootstrap token header
        if let Some(boot) = headers
            .get("x-aura-bootstrap-token")
            .and_then(|v| v.to_str().ok())
        {
            if state.db.verify_bootstrap_token(boot)? {
                return Ok(false);
            }
        }
        Err(ApiError::Forbidden(
            "Remote unauthenticated filesystem browsing is forbidden".to_string(),
        ))
    }
}

pub async fn list_fs_dirs(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    headers: HeaderMap,
    Query(query): Query<FsDirsQuery>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let is_local = authorize_filesystem_access(peer.map(|c| c.0), &headers, &state)?;

    let default_root = std::env::var("HOME")
        .or_else(|_| std::env::var("USERPROFILE"))
        .unwrap_or_else(|_| state.media_dir.to_string_lossy().to_string());

    let raw_path = query
        .path
        .filter(|p| !p.trim().is_empty())
        .unwrap_or(default_root);

    let target = fs::canonicalize(&raw_path)
        .map_err(|_| ApiError::BadRequest("Requested directory does not exist".to_string()))?;

    if !target.is_dir() {
        return Err(ApiError::BadRequest(
            "Selected path is not a directory".to_string(),
        ));
    }

    let parent_path = target.parent().map(|p| p.to_string_lossy().to_string());
    let mut dirs = Vec::new();
    if let Ok(entries) = fs::read_dir(&target) {
        for entry in entries.flatten() {
            let Ok(ft) = entry.file_type() else { continue };
            // Skip symlinks during directory browsing to prevent symlink traversal
            if ft.is_symlink() || !ft.is_dir() {
                continue;
            }
            let p = entry.path();
            if let Some(name) = p.file_name().and_then(|s| s.to_str()) {
                if !name.starts_with('.') {
                    dirs.push(FsDirEntry {
                        name: name.to_string(),
                        path: p.to_string_lossy().to_string(),
                    });
                }
            }
        }
    }
    dirs.sort_by_key(|a| a.name.to_lowercase());

    Ok(Json(serde_json::json!({
        "server_filesystem": true,
        "local_session": is_local,
        "native_dialog_supported": cfg!(target_os = "macos") && is_local,
        "current_path": target.to_string_lossy().to_string(),
        "parent_path": parent_path,
        "dirs": dirs
    })))
}

pub async fn create_fs_dir(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    headers: HeaderMap,
    Json(payload): Json<FsMkdirRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    authorize_filesystem_access(peer.map(|c| c.0), &headers, &state)?;

    let clean_name = payload.name.trim();
    if clean_name.is_empty()
        || clean_name.contains('/')
        || clean_name.contains('\\')
        || clean_name.starts_with('.')
        || clean_name.contains("..")
    {
        return Err(ApiError::BadRequest("Invalid folder name".to_string()));
    }

    let parent = fs::canonicalize(&payload.parent_path)
        .map_err(|_| ApiError::BadRequest("Invalid parent directory".to_string()))?;

    let new_dir = parent.join(clean_name);
    fs::create_dir_all(&new_dir)
        .map_err(|_| ApiError::Internal("Failed to create folder on server".to_string()))?;

    Ok(Json(serde_json::json!({
        "status": "created",
        "path": new_dir.to_string_lossy().to_string()
    })))
}

/// Native desktop folder dialog (`osascript` on macOS).
/// Security rule (Section 16.6): NEVER launch desktop GUI dialogs from remote browser requests!
/// When called from a remote browser or non-macOS host, returns `Unavailable` so the UI cleanly uses the server directory browser modal!
pub async fn pick_os_folder(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let is_local = authorize_filesystem_access(peer.map(|c| c.0), &headers, &state)?;
    if !is_local {
        return Err(ApiError::Unavailable(
            "remote_dialog_blocked",
            "Native OS desktop dialog is only available when browsing locally on the AuraServer host; use the server folder browser.".to_string(),
        ));
    }

    #[cfg(target_os = "macos")]
    {
        let output = tokio::task::spawn_blocking(|| {
            std::process::Command::new("/usr/bin/osascript")
                .arg("-e")
                .arg("POSIX path of (choose folder with prompt \"Select AuraServer Media Folder\")")
                .output()
        })
        .await
        .map_err(|e| ApiError::Internal(e.to_string()))?
        .map_err(|_| {
            ApiError::Unavailable(
                "native_picker_unavailable",
                "Failed to invoke macOS folder chooser".to_string(),
            )
        })?;

        if !output.status.success() {
            return Err(ApiError::BadRequest(
                "Folder selection cancelled".to_string(),
            ));
        }

        let selected = String::from_utf8_lossy(&output.stdout).trim().to_string();
        let path_obj = StdPath::new(&selected);
        if selected.is_empty() || !path_obj.exists() || !path_obj.is_dir() {
            return Err(ApiError::BadRequest(
                "Selected path does not exist or is not a directory".to_string(),
            ));
        }

        Ok(Json(serde_json::json!({
            "path": selected,
            "server_filesystem": true
        })))
    }

    #[cfg(not(target_os = "macos"))]
    {
        Err(ApiError::Unavailable(
            "native_picker_unsupported",
            "Native desktop dialog is not available on this OS; use the cross-platform server folder browser."
                .to_string(),
        ))
    }
}

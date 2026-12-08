use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    AppState,
};
use aura_backup::{BackupStatusReport, RestorePreview};
use aura_connect::EventKind;
use axum::{extract::State, http::HeaderMap, Json};
use serde::Deserialize;

pub async fn get_backup_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<BackupStatusReport>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let report = state.backups.status_report(&state.db);
    Ok(Json(report))
}

pub async fn trigger_backup(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;

    let db_clone = state.db.clone();
    let backups = state.backups.clone();
    let reason = format!("Manual Backup by {}", admin.username);

    let artifact =
        tokio::task::spawn_blocking(move || backups.create_encrypted_backup(&db_clone, &reason))
            .await
            .map_err(|e| ApiError::Internal(e.to_string()))??;

    state.events.publish(
        EventKind::BackupCompleted,
        None,
        None,
        None,
        None,
        serde_json::to_value(&artifact).unwrap_or(serde_json::Value::Null),
    );

    Ok(Json(serde_json::json!({
        "status": "backup_completed",
        "artifact": artifact,
    })))
}

#[derive(Deserialize)]
pub struct BackupFileRequest {
    pub filename: String,
}

pub async fn preview_restore_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<BackupFileRequest>,
) -> Result<Json<RestorePreview>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;
    let preview = state.backups.preview_restore(&state.db, &req.filename)?;
    Ok(Json(preview))
}

pub async fn restore_backup_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<BackupFileRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;

    let db_clone = state.db.clone();
    let backups = state.backups.clone();
    let fname = req.filename.clone();

    let preview = tokio::task::spawn_blocking(move || backups.restore_backup(&db_clone, &fname))
        .await
        .map_err(|e| ApiError::Internal(e.to_string()))??;

    Ok(Json(serde_json::json!({
        "status": "restored",
        "restored": preview,
    })))
}

use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    AppState,
};
use aura_db::{generate_random_hex, SystemUpdateRecord};
use aura_guard::{verify_artifact_sha256, verify_update_manifest_ed25519};
use axum::{
    extract::{Path, State},
    http::HeaderMap,
    Json,
};
use serde::Deserialize;
use std::path::PathBuf;

pub async fn get_updates_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let history = state.db.list_system_update_records()?;
    Ok(Json(serde_json::json!({
        "current_version": env!("CARGO_PKG_VERSION"),
        "platform": std::env::consts::OS,
        "arch": std::env::consts::ARCH,
        "channel": "rc2",
        "manifest_verification": "Ed25519 (AuraStore manifest v1)",
        "auto_download": false,
        "history": history,
    })))
}

#[derive(Deserialize)]
pub struct VerifyUpdateRequest {
    pub manifest_json: String,
    pub signature_base64: String,
    pub trusted_pubkey_base64: String,
    pub artifact_path: Option<String>,
}

pub async fn verify_update_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<VerifyUpdateRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;

    let manifest = verify_update_manifest_ed25519(
        payload.manifest_json.as_bytes(),
        &payload.signature_base64,
        &payload.trusted_pubkey_base64,
        env!("CARGO_PKG_VERSION"),
    )
    .map_err(|e| ApiError::BadRequest(format!("Update manifest verification failed: {}", e)))?;

    if let Some(ref ap) = payload.artifact_path {
        let p = PathBuf::from(ap.trim());
        verify_artifact_sha256(&p, &manifest.artifact_sha256)
            .map_err(|e| ApiError::BadRequest(e.to_string()))?;
    }

    let backups = state.backups.clone();
    let db = state.db.clone();
    let ver = manifest.version.clone();
    let backup = tokio::task::spawn_blocking(move || {
        backups.create_encrypted_backup(&db, &format!("Pre-Update Recovery Point (v{})", ver))
    })
    .await
    .map_err(|e| ApiError::Internal(e.to_string()))?
    .map_err(|e| ApiError::Internal(e.to_string()))?;

    let now = time::OffsetDateTime::now_utc().unix_timestamp();
    let rec = SystemUpdateRecord {
        id: format!("upd_{}", generate_random_hex(6)),
        version: manifest.version.clone(),
        channel: manifest.channel.clone(),
        platform: manifest.platform.clone(),
        arch: manifest.arch.clone(),
        artifact_sha256: manifest.artifact_sha256.clone(),
        manifest_signature_valid: true,
        recovery_backup_id: Some(backup.filename.clone()),
        status: "verified_staged".to_string(),
        notes: manifest.release_notes.clone(),
        created_at: now,
        updated_at: now,
    };
    state.db.insert_system_update_record(&rec)?;
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "verify_signed_update",
        Some(&rec.version),
        "verified_staged",
        &serde_json::json!({"recovery_backup": backup.filename}).to_string(),
    );

    Ok(Json(serde_json::json!({
        "status": "verified_staged",
        "update": rec,
        "recovery_backup": backup,
    })))
}

pub async fn rollback_update_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let rec = state
        .db
        .get_system_update_record(&id)?
        .ok_or_else(|| ApiError::NotFound("Update record not found".to_string()))?;
    let updated = state.db.update_system_update_status(
        &id,
        "rolled_back",
        &format!(
            "Marked rolled back by '{}'; recovery point: {}",
            admin.username,
            rec.recovery_backup_id.as_deref().unwrap_or("none")
        ),
    )?;
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "rollback_update",
        Some(&id),
        "rolled_back",
        "{}",
    );
    Ok(Json(serde_json::json!({
        "status": if updated { "rolled_back" } else { "unchanged" },
        "id": id,
    })))
}

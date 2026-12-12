use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    AppState,
};
use aura_jarvis::{
    detect_hardware_profile, detect_local_runtimes, ensure_catalog_seeded, AutonomyMode,
    BaselineEngine, JarvisService, JarvisStreamChunk, RemediationActionType, RemediationEngine,
};
use axum::{
    extract::{Path, State},
    http::{header, HeaderMap, StatusCode},
    response::sse::{Event as SseEvent, KeepAlive, Sse},
    Json,
};
use futures_util::stream::Stream;
use serde::Deserialize;
use std::convert::Infallible;
use std::path::PathBuf;

fn map_jarvis_err(err: aura_jarvis::JarvisError) -> ApiError {
    match err {
        aura_jarvis::JarvisError::Db(e) => ApiError::from(e),
        aura_jarvis::JarvisError::PolicyDenied(m) => ApiError::Forbidden(m),
        aura_jarvis::JarvisError::InvalidModel(m) | aura_jarvis::JarvisError::InvalidInput(m) => {
            ApiError::BadRequest(m)
        }
        aura_jarvis::JarvisError::RuntimeUnavailable(m) => ApiError::Internal(m),
        aura_jarvis::JarvisError::RuntimeBusy => {
            ApiError::Internal("Jarvis inference queue is busy".to_string())
        }
        aura_jarvis::JarvisError::InferenceTimeout(ms) => {
            ApiError::Internal(format!("Jarvis inference timed out after {}ms", ms))
        }
        aura_jarvis::JarvisError::InferenceCancelled => {
            ApiError::Internal("Jarvis inference cancelled".to_string())
        }
        aura_jarvis::JarvisError::Backup(e) => ApiError::Internal(e.to_string()),
        aura_jarvis::JarvisError::Io(e) => ApiError::Internal(e.to_string()),
    }
}

pub async fn get_jarvis_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let status = state.jarvis.status_report().map_err(map_jarvis_err)?;
    let cfg = state.db.get_jarvis_config()?;
    Ok(Json(serde_json::json!({
        "status": status,
        "config": {
            "enabled": cfg.enabled,
            "autonomy_mode": cfg.autonomy_mode,
            "active_model_id": cfg.active_model_id,
            "runtime_backend": cfg.runtime_backend,
            "runtime_endpoint": cfg.runtime_endpoint,
            "runtime_binary_path": cfg.runtime_binary_path,
            "max_context_tokens": cfg.max_context_tokens,
            "inference_timeout_ms": cfg.inference_timeout_ms,
            "max_queue_depth": cfg.max_queue_depth,
            "baseline_frozen": cfg.baseline_frozen,
            "conversation_retention_days": cfg.conversation_retention_days,
            "event_retention_days": cfg.event_retention_days,
        }
    })))
}

#[derive(Deserialize)]
pub struct UpdateJarvisConfigRequest {
    pub enabled: Option<bool>,
    pub autonomy_mode: Option<String>,
    pub active_model_id: Option<String>,
    pub runtime_backend: Option<String>,
    pub runtime_endpoint: Option<String>,
    pub runtime_binary_path: Option<String>,
    pub baseline_frozen: Option<bool>,
    pub inference_timeout_ms: Option<u64>,
}

pub async fn update_jarvis_config(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<UpdateJarvisConfigRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let mut cfg = state.db.get_jarvis_config()?;

    if let Some(en) = payload.enabled {
        cfg.enabled = en;
    }
    if let Some(mode_str) = payload.autonomy_mode {
        let parsed = AutonomyMode::parse(&mode_str)
            .ok_or_else(|| ApiError::BadRequest("Invalid autonomy_mode".to_string()))?;
        cfg.autonomy_mode = parsed.as_str().to_string();
    }
    if let Some(mid) = payload.active_model_id {
        cfg.active_model_id = if mid.trim().is_empty() {
            None
        } else {
            Some(mid.trim().to_string())
        };
    }
    if let Some(rb) = payload.runtime_backend {
        cfg.runtime_backend = rb.trim().to_string();
    }
    if let Some(ep) = payload.runtime_endpoint {
        aura_jarvis::validate_local_inference_url(&ep).map_err(map_jarvis_err)?;
        cfg.runtime_endpoint = ep.trim().to_string();
    }
    if let Some(bin) = payload.runtime_binary_path {
        cfg.runtime_binary_path = if bin.trim().is_empty() {
            None
        } else {
            Some(bin.trim().to_string())
        };
    }
    if let Some(frozen) = payload.baseline_frozen {
        cfg.baseline_frozen = frozen;
    }
    if let Some(t_ms) = payload.inference_timeout_ms {
        cfg.inference_timeout_ms = t_ms.clamp(500, 120_000);
    }

    state.db.update_jarvis_config(&cfg)?;
    if let Ok(mut scfg) = state.db.get_server_config() {
        if scfg.jarvis_enabled != cfg.enabled {
            scfg.jarvis_enabled = cfg.enabled;
            let _ = state.db.update_server_config(&scfg);
        }
    }
    let models =
        aura_jarvis::ensure_catalog_seeded_with_dir(&state.db, Some(&state.jarvis.models_dir))
            .map_err(map_jarvis_err)?;
    JarvisService::apply_runtime_from_config(
        &state.jarvis.runtime,
        &cfg,
        &models,
        Some(&state.jarvis.models_dir),
    );
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "update_jarvis_config",
        None,
        "updated",
        &serde_json::json!({"enabled": cfg.enabled, "autonomy_mode": cfg.autonomy_mode})
            .to_string(),
    );

    Ok(Json(serde_json::json!({
        "status": "updated",
        "jarvis": state.jarvis.status_report().map_err(map_jarvis_err)?,
    })))
}

pub async fn list_jarvis_models(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let models = ensure_catalog_seeded(&state.db).map_err(map_jarvis_err)?;
    let hardware = aura_jarvis::detect_hardware_profile();
    Ok(Json(serde_json::json!({
        "hardware": hardware,
        "models": models,
    })))
}

#[derive(Deserialize)]
pub struct VerifyModelRequest {
    pub model_id: String,
    pub local_path: String,
    pub expected_sha256: Option<String>,
}

pub async fn verify_jarvis_model_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<VerifyModelRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let model_id = payload.model_id.clone();
    let path = PathBuf::from(payload.local_path.trim());
    let expected = payload.expected_sha256.clone();
    let jarvis = state.jarvis.clone();
    let verified = tokio::task::spawn_blocking(move || {
        jarvis.verify_and_register_model(&model_id, &path, expected.as_deref())
    })
    .await
    .map_err(|e| ApiError::Internal(e.to_string()))?
    .map_err(map_jarvis_err)?;

    if let Ok(mut cfg) = state.db.get_jarvis_config() {
        cfg.active_model_id = Some(verified.id.clone());
        cfg.enabled = true;
        let _ = state.db.update_jarvis_config(&cfg);
        if let Ok(mut scfg) = state.db.get_server_config() {
            scfg.jarvis_enabled = true;
            let _ = state.db.update_server_config(&scfg);
        }
        if let Ok(models) =
            aura_jarvis::ensure_catalog_seeded_with_dir(&state.db, Some(&state.jarvis.models_dir))
        {
            JarvisService::apply_runtime_from_config(
                &state.jarvis.runtime,
                &cfg,
                &models,
                Some(&state.jarvis.models_dir),
            );
        }
    }

    Ok(Json(serde_json::json!({
        "status": "verified",
        "model": verified,
    })))
}

pub async fn get_jarvis_wizard_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let hardware = detect_hardware_profile();
    let runtimes = detect_local_runtimes(Some(&state.jarvis.models_dir));
    let progress = state.jarvis.installer.progress();
    let models = ensure_catalog_seeded(&state.db).map_err(map_jarvis_err)?;
    let runtime = state.jarvis.runtime.metrics();
    Ok(Json(serde_json::json!({
        "hardware": hardware,
        "runtimes": runtimes,
        "progress": progress,
        "models": models,
        "runtime": runtime,
    })))
}

#[derive(Deserialize)]
pub struct ApprovalRequest {
    pub approved: bool,
}

pub async fn install_jarvis_runtime_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ApprovalRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let detected = state
        .jarvis
        .installer
        .install_local_runtime(&state.db, Some(&state.jarvis.models_dir), payload.approved)
        .await
        .map_err(map_jarvis_err)?;
    if let (Ok(cfg), Ok(models)) = (
        state.db.get_jarvis_config(),
        ensure_catalog_seeded(&state.db),
    ) {
        JarvisService::apply_runtime_from_config(
            &state.jarvis.runtime,
            &cfg,
            &models,
            Some(&state.jarvis.models_dir),
        );
    }
    Ok(Json(serde_json::json!({
        "status": "installed",
        "runtimes": detected,
    })))
}

pub async fn download_jarvis_model_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(model_id): Path<String>,
    Json(payload): Json<ApprovalRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    if !payload.approved {
        return Err(ApiError::Forbidden(
            "Explicit administrator approval (`approved: true`) is required".to_string(),
        ));
    }
    let models = ensure_catalog_seeded(&state.db).map_err(map_jarvis_err)?;
    if !models.iter().any(|m| m.id == model_id) {
        return Err(ApiError::NotFound(format!("Unknown model '{}'", model_id)));
    }
    let jarvis = state.jarvis.clone();
    let mid = model_id.clone();
    tokio::spawn(async move {
        if jarvis
            .installer
            .download_and_verify_model(&jarvis.db, &jarvis.models_dir, &mid, true)
            .await
            .is_ok()
        {
            if let Ok(mut cfg) = jarvis.db.get_jarvis_config() {
                if let Ok(mut scfg) = jarvis.db.get_server_config() {
                    scfg.jarvis_enabled = cfg.enabled;
                    let _ = jarvis.db.update_server_config(&scfg);
                }
                if let Ok(models) = aura_jarvis::ensure_catalog_seeded_with_dir(
                    &jarvis.db,
                    Some(&jarvis.models_dir),
                ) {
                    if cfg.active_model_id.is_none() {
                        if let Some(m) = models.iter().find(|m| m.verified) {
                            cfg.active_model_id = Some(m.id.clone());
                            let _ = jarvis.db.update_jarvis_config(&cfg);
                        }
                    }
                    JarvisService::apply_runtime_from_config(
                        &jarvis.runtime,
                        &cfg,
                        &models,
                        Some(&jarvis.models_dir),
                    );
                }
            }
        }
    });
    Ok(Json(serde_json::json!({
        "status": "started",
        "model_id": model_id,
    })))
}

pub async fn cancel_jarvis_download_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let cancelled = state.jarvis.installer.cancel_active();
    Ok(Json(serde_json::json!({ "cancelled": cancelled })))
}

pub async fn list_jarvis_events(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let events = state.db.list_jarvis_security_events(100)?;
    Ok(Json(serde_json::json!({ "events": events })))
}

#[derive(Deserialize)]
pub struct EventFeedbackRequest {
    pub status: String,
}

pub async fn feedback_jarvis_event(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(event_id): Path<String>,
    Json(payload): Json<EventFeedbackRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let ok = if payload.status == "false_positive" {
        BaselineEngine::mark_false_positive(&state.db, &event_id).map_err(map_jarvis_err)?
    } else {
        state
            .db
            .update_jarvis_event_status(&event_id, payload.status.trim())?
    };
    if !ok {
        return Err(ApiError::NotFound(
            "Jarvis security event not found".to_string(),
        ));
    }
    Ok(Json(serde_json::json!({ "status": "updated" })))
}

pub async fn list_jarvis_baselines(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let (confidence, learning_phase) =
        BaselineEngine::overall_confidence(&state.db).map_err(map_jarvis_err)?;
    let baselines = state.db.list_jarvis_baselines()?;
    Ok(Json(serde_json::json!({
        "confidence": confidence,
        "learning_phase": learning_phase,
        "baselines": baselines,
    })))
}

pub async fn reset_jarvis_baselines(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let deleted = state.db.reset_jarvis_baselines()?;
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "reset_baselines",
        None,
        "reset",
        &serde_json::json!({"deleted_rows": deleted}).to_string(),
    );
    Ok(Json(serde_json::json!({
        "status": "reset",
        "deleted_rows": deleted,
    })))
}

#[derive(Deserialize)]
pub struct JarvisChatRequestBody {
    pub message: String,
    pub conversation_id: Option<String>,
    pub request_id: Option<String>,
}

pub async fn jarvis_chat_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<JarvisChatRequestBody>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let p = authenticate_principal(&headers, &state.db)?;
    let reply = state
        .jarvis
        .chat(
            &p.profile_id,
            p.user_id,
            payload.conversation_id.as_deref(),
            &payload.message,
        )
        .await
        .map_err(map_jarvis_err)?;
    Ok(Json(serde_json::to_value(reply).unwrap_or_default()))
}

pub async fn jarvis_chat_stream_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<JarvisChatRequestBody>,
) -> Result<Sse<impl Stream<Item = Result<SseEvent, Infallible>>>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let p = authenticate_principal(&headers, &state.db)?;
    let (tx, rx) = tokio::sync::mpsc::channel::<JarvisStreamChunk>(128);
    let jarvis = state.jarvis.clone();
    let profile_id = p.profile_id.clone();
    let user_id = p.user_id;
    let conv_id = payload.conversation_id.clone();
    let req_id = payload.request_id.clone();
    let message = payload.message.clone();

    tokio::spawn(async move {
        if let Err(e) = jarvis
            .chat_stream(
                &profile_id,
                user_id,
                conv_id.as_deref(),
                req_id.as_deref(),
                &message,
                tx.clone(),
            )
            .await
        {
            let _ = tx
                .send(JarvisStreamChunk::Error {
                    message: e.to_string(),
                })
                .await;
        }
    });

    let stream = futures_util::stream::unfold(rx, |mut rx| async move {
        let chunk = rx.recv().await?;
        let ev_name = match &chunk {
            JarvisStreamChunk::Meta { .. } => "meta",
            JarvisStreamChunk::Token { .. } => "token",
            JarvisStreamChunk::Done { .. } => "done",
            JarvisStreamChunk::Error { .. } => "error",
        };
        let json = serde_json::to_string(&chunk).unwrap_or_else(|_| "{}".to_string());
        Some((Ok(SseEvent::default().event(ev_name).data(json)), rx))
    });

    Ok(Sse::new(stream).keep_alive(KeepAlive::default()))
}

#[derive(Deserialize)]
pub struct CancelChatRequest {
    pub request_id: String,
}

pub async fn cancel_jarvis_chat_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<CancelChatRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _p = authenticate_principal(&headers, &state.db)?;
    let cancelled = state.jarvis.runtime.cancel_request(&payload.request_id);
    Ok(Json(serde_json::json!({ "cancelled": cancelled })))
}

pub async fn list_jarvis_conversations(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    let convs = state
        .db
        .list_jarvis_conversations(&p.profile_id, p.is_admin())?;
    Ok(Json(serde_json::json!({ "conversations": convs })))
}

pub async fn get_jarvis_conversation(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let messages = state.db.list_jarvis_messages(&id)?;
    Ok(Json(serde_json::json!({
        "conversation_id": id,
        "messages": messages,
    })))
}

pub async fn delete_jarvis_conversation(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<StatusCode, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _p = authenticate_principal(&headers, &state.db)?;
    if state.db.delete_jarvis_conversation(&id)? {
        Ok(StatusCode::NO_CONTENT)
    } else {
        Err(ApiError::NotFound("Conversation not found".to_string()))
    }
}

pub async fn list_jarvis_remediations(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let remediations = state.db.list_jarvis_remediations(100)?;
    Ok(Json(serde_json::json!({ "remediations": remediations })))
}

#[derive(Deserialize)]
pub struct ProposeRemediationRequest {
    pub action_type: String,
    pub target_id: Option<String>,
    pub explanation: String,
    pub event_id: Option<String>,
}

pub async fn propose_jarvis_remediation(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ProposeRemediationRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let action = RemediationActionType::parse(&payload.action_type)
        .ok_or_else(|| ApiError::BadRequest("Unknown remediation action_type".to_string()))?;
    let cfg = state.db.get_jarvis_config()?;
    let mode = AutonomyMode::parse(&cfg.autonomy_mode).unwrap_or(AutonomyMode::Monitor);
    let (confidence, _) = BaselineEngine::overall_confidence(&state.db).map_err(map_jarvis_err)?;
    let decision = RemediationEngine::propose_or_execute(
        &state.db,
        &state.backups,
        mode,
        payload.event_id.as_deref(),
        action,
        payload.target_id.as_deref(),
        &payload.explanation,
        confidence,
    )
    .map_err(map_jarvis_err)?;
    Ok(Json(serde_json::to_value(decision).unwrap_or_default()))
}

pub async fn approve_jarvis_remediation(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let rec =
        RemediationEngine::approve_and_execute(&state.db, &state.backups, &id, &admin.username)
            .map_err(map_jarvis_err)?;
    Ok(Json(
        serde_json::json!({ "status": rec.status, "remediation": rec }),
    ))
}

pub async fn reject_jarvis_remediation(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let rec = RemediationEngine::reject(&state.db, &id, &admin.username).map_err(map_jarvis_err)?;
    Ok(Json(
        serde_json::json!({ "status": rec.status, "remediation": rec }),
    ))
}

pub async fn rollback_jarvis_remediation(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let rec =
        RemediationEngine::rollback(&state.db, &id, &admin.username).map_err(map_jarvis_err)?;
    Ok(Json(
        serde_json::json!({ "status": rec.status, "remediation": rec }),
    ))
}

pub async fn list_jarvis_notifications(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let notifications = state.db.list_jarvis_notifications(50)?;
    Ok(Json(serde_json::json!({ "notifications": notifications })))
}

pub async fn list_jarvis_audit(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let audit = state.db.list_jarvis_audit(100)?;
    Ok(Json(serde_json::json!({ "audit": audit })))
}

/// Helper to check whether `header::ACCEPT` prefers JSON.
pub fn wants_json(headers: &HeaderMap) -> bool {
    headers
        .get(header::ACCEPT)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.contains("application/json"))
        .unwrap_or(true)
}

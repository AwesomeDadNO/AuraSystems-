use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation},
    errors::ApiError,
    AppState,
};
use aura_connect::EventKind;
use aura_db::ProfileRecord;
use aura_sync::AuraSnapshot;
use axum::{
    extract::{Path, Query, State},
    http::HeaderMap,
    Json,
};
use serde::Deserialize;

fn requested_profile_header(headers: &HeaderMap) -> Option<&str> {
    headers.get("x-profile-id").and_then(|v| v.to_str().ok())
}

pub async fn get_snapshot_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<AuraSnapshot>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let prof = requested_profile_header(&headers);
    let snap = state.sync.get_snapshot(&principal, prof)?;
    Ok(Json(snap))
}

pub async fn push_snapshot_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(incoming): Json<AuraSnapshot>,
) -> Result<Json<AuraSnapshot>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let principal = authenticate_principal(&headers, &state.db)?;
    let (merged, rev) = state.sync.push_snapshot(&principal, incoming)?;

    state.events.publish(
        EventKind::SynchronizationCompleted,
        principal.device_id.clone(),
        None,
        Some(merged.core.active_profile_id.clone()),
        Some(rev),
        serde_json::json!({
            "profileId": merged.core.active_profile_id,
            "revision": rev,
            "snapshotId": merged.snapshot_id,
        }),
    );

    Ok(Json(merged))
}

#[derive(Deserialize, Default)]
pub struct DeltaQuery {
    pub since: Option<i64>,
    pub since_revision: Option<i64>,
    pub profile_id: Option<String>,
    pub limit: Option<usize>,
}

pub async fn get_sync_delta_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<DeltaQuery>,
) -> Result<Json<aura_sync::DeltaSyncResponse>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let prof = query
        .profile_id
        .as_deref()
        .or_else(|| requested_profile_header(&headers));
    let delta = state.sync.get_delta(
        &principal,
        prof,
        query.since_revision,
        query.since,
        query.limit.unwrap_or(250),
    )?;
    Ok(Json(delta))
}

#[derive(Deserialize)]
pub struct SyncProgressRequest {
    pub media_id: String,
    #[serde(default)]
    pub media_type: Option<String>,
    #[serde(default)]
    pub title: Option<String>,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub status: String,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub profile_id: Option<String>,
    pub updated_at_ms: Option<i64>,
}

pub async fn post_sync_progress_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<SyncProgressRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let principal = authenticate_principal(&headers, &state.db)?;
    let prof = req
        .profile_id
        .as_deref()
        .or_else(|| requested_profile_header(&headers));
    let rev = state.sync.apply_progress(
        &principal,
        prof,
        &req.media_id,
        req.media_type.as_deref().unwrap_or("media"),
        req.title.as_deref().unwrap_or(""),
        req.season,
        req.episode,
        req.position_ms,
        req.duration_ms,
        &req.status,
        req.updated_at_ms,
    )?;

    Ok(Json(serde_json::json!({
        "status": "synced",
        "revision": rev,
    })))
}

pub async fn get_profile_state_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(profile_id): Path<String>,
) -> Result<Json<aura_sync::ProfileSyncState>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let st = state
        .sync
        .get_profile_state(&principal, Some(&profile_id))?;
    Ok(Json(st))
}

pub async fn list_profiles_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let profiles: Vec<serde_json::Value> = state
        .db
        .list_profiles()?
        .into_iter()
        .filter(|p| principal.can_access_profile(&p.id))
        .map(|p| {
            serde_json::json!({
                "profile_id": p.id,
                "id": p.id,
                "name": p.name,
                "role": p.role,
                "avatar": p.avatar_key,
                "is_kids": p.is_kids,
                "updated_at": p.updated_at,
            })
        })
        .collect();
    Ok(Json(serde_json::json!({ "profiles": profiles })))
}

#[derive(Deserialize)]
pub struct UpsertProfileRequest {
    #[serde(alias = "id")]
    pub profile_id: Option<String>,
    pub name: String,
    pub avatar: Option<String>,
    #[serde(default)]
    pub is_kids: bool,
}

pub async fn create_or_update_profile_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    path_id: Option<Path<String>>,
    Json(req): Json<UpsertProfileRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let principal = authenticate_principal(&headers, &state.db)?;
    let target_id = path_id
        .map(|p| p.0)
        .or(req.profile_id)
        .unwrap_or_else(|| format!("p_{}", aura_db::generate_random_hex(6)));

    // Creating a brand-new profile requires Admin; updating an existing profile requires matching profile or Admin
    let existing = state.db.get_profile(&target_id).ok();
    if existing.is_none() && !principal.is_admin() {
        return Err(ApiError::Forbidden(
            "Only administrators can create new household profiles".to_string(),
        ));
    }
    if !principal.can_access_profile(&target_id) {
        return Err(ApiError::Forbidden(
            "Cross-profile update denied".to_string(),
        ));
    }

    let rec = ProfileRecord {
        id: target_id.clone(),
        user_id: existing.as_ref().and_then(|e| e.user_id),
        name: req.name.trim().to_string(),
        role: existing
            .as_ref()
            .map(|e| e.role.clone())
            .unwrap_or_else(|| "MEMBER".to_string()),
        avatar_key: req.avatar,
        is_kids: req.is_kids,
        preferences_json: existing
            .as_ref()
            .map(|e| e.preferences_json.clone())
            .unwrap_or_else(|| "{}".to_string()),
        tmdb_rules_json: existing
            .as_ref()
            .map(|e| e.tmdb_rules_json.clone())
            .unwrap_or_else(|| "{}".to_string()),
        aiostreams_json: existing
            .as_ref()
            .map(|e| e.aiostreams_json.clone())
            .unwrap_or_else(|| "{}".to_string()),
        updated_at: 0,
    };
    let rev = state
        .db
        .upsert_profile(&rec, principal.device_id.as_deref())?;

    state.events.publish(
        EventKind::ProfileUpdated,
        principal.device_id,
        None,
        Some(target_id.clone()),
        Some(rev),
        serde_json::json!({"profileId": target_id, "revision": rev}),
    );

    Ok(Json(serde_json::json!({
        "status": "saved",
        "profile_id": target_id,
        "revision": rev,
    })))
}

pub async fn get_profile_tmdb_rules(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    if !principal.can_access_profile(&id) {
        return Err(ApiError::Forbidden(
            "Cross-profile access denied".to_string(),
        ));
    }
    let prof = state.db.get_profile(&id)?;
    let val: serde_json::Value =
        serde_json::from_str(&prof.tmdb_rules_json).unwrap_or_else(|_| serde_json::json!({}));
    Ok(Json(val))
}

pub async fn put_profile_tmdb_rules(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
    Json(rules): Json<serde_json::Value>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let principal = authenticate_principal(&headers, &state.db)?;
    if !principal.can_access_profile(&id) {
        return Err(ApiError::Forbidden(
            "Cross-profile access denied".to_string(),
        ));
    }
    let mut prof = state.db.get_profile(&id)?;
    prof.tmdb_rules_json = serde_json::to_string(&rules).unwrap_or_else(|_| "{}".to_string());
    prof.updated_at = 0;
    state
        .db
        .upsert_profile(&prof, principal.device_id.as_deref())?;
    Ok(Json(rules))
}

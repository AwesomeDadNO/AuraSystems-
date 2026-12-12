use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    AppState,
};
use aura_db::SmartHubProfilePrefsRecord;
use aura_smarthub::{scan_local_matter_and_thread_mdns, SmartHubCommandRequest, SmartHubError};
use axum::{
    extract::{Path, State},
    http::HeaderMap,
    Json,
};
use serde::Deserialize;

fn map_smarthub_err(err: SmartHubError) -> ApiError {
    match err {
        SmartHubError::Db(e) => ApiError::from(e),
        SmartHubError::Guard(e) => ApiError::Internal(e.to_string()),
        SmartHubError::NotConfigured => {
            ApiError::BadRequest("SmartHub is not configured yet".to_string())
        }
        SmartHubError::InvalidConfig(m) | SmartHubError::ServiceRejected(m) => {
            ApiError::BadRequest(m)
        }
        SmartHubError::InvalidToken => {
            ApiError::Unauthorized("Home Assistant rejected access token".to_string())
        }
        SmartHubError::Unreachable(m) => ApiError::Internal(m),
        SmartHubError::EntityNotFound(id) => {
            ApiError::NotFound(format!("SmartHub entity '{}' not found or unavailable", id))
        }
        SmartHubError::ElevatedConfirmationRequired => ApiError::Forbidden(
            "Elevated confirmation required (`confirm_sensitive: true`) for physical locks, alarms, or entry doors".to_string(),
        ),
        SmartHubError::Forbidden(m) => ApiError::Forbidden(m),
    }
}

pub async fn get_smarthub_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let status = state.smarthub.status().map_err(map_smarthub_err)?;
    Ok(Json(serde_json::to_value(status).unwrap_or_default()))
}

#[derive(Deserialize)]
pub struct ConfigureSmartHubRequest {
    pub enabled: bool,
    pub base_url: String,
    pub access_token: Option<String>,
    pub verify_tls: Option<bool>,
}

pub async fn configure_smarthub(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ConfigureSmartHubRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let status = state
        .smarthub
        .configure(
            payload.enabled,
            &payload.base_url,
            payload.access_token.as_deref(),
            payload.verify_tls.unwrap_or(true),
        )
        .map_err(map_smarthub_err)?;
    if status.enabled && status.has_token {
        state.smarthub.start_live_sync();
    }
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "configure_smarthub",
        Some(&status.base_url),
        "updated",
        &serde_json::json!({"enabled": status.enabled}).to_string(),
    );
    Ok(Json(serde_json::to_value(status).unwrap_or_default()))
}

pub async fn test_smarthub_connection(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let res = state
        .smarthub
        .test_connection()
        .await
        .map_err(map_smarthub_err)?;
    Ok(Json(res))
}

pub async fn sync_smarthub_now(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let status = state.smarthub.sync_now().await.map_err(map_smarthub_err)?;
    state.smarthub.start_live_sync();
    Ok(Json(serde_json::to_value(status).unwrap_or_default()))
}

pub async fn list_smarthub_rooms(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let rooms = state.smarthub.list_rooms().map_err(map_smarthub_err)?;
    Ok(Json(serde_json::json!({ "rooms": rooms })))
}

pub async fn list_smarthub_devices(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    let devices = state.smarthub.list_entities().map_err(map_smarthub_err)?;
    let prefs = state
        .smarthub
        .get_profile_prefs(&p.profile_id)
        .map_err(map_smarthub_err)?;
    Ok(Json(serde_json::json!({
        "devices": devices,
        "preferences": prefs,
    })))
}

pub async fn execute_smarthub_command(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(entity_id): Path<String>,
    Json(payload): Json<SmartHubCommandRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let p = authenticate_principal(&headers, &state.db)?;
    let res = state
        .smarthub
        .execute_command(&p, &entity_id, payload)
        .await
        .map_err(map_smarthub_err)?;
    Ok(Json(serde_json::to_value(res).unwrap_or_default()))
}

pub async fn activate_smarthub_scene(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(entity_id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let p = authenticate_principal(&headers, &state.db)?;
    let res = state
        .smarthub
        .execute_command(
            &p,
            &entity_id,
            SmartHubCommandRequest {
                action: "turn_on".to_string(),
                parameters: serde_json::json!({}),
                confirm_sensitive: false,
                actor: None,
            },
        )
        .await
        .map_err(map_smarthub_err)?;
    Ok(Json(serde_json::to_value(res).unwrap_or_default()))
}

pub async fn get_smarthub_preferences(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<SmartHubProfilePrefsRecord>, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    let prefs = state
        .smarthub
        .get_profile_prefs(&p.profile_id)
        .map_err(map_smarthub_err)?;
    Ok(Json(prefs))
}

#[derive(Deserialize)]
pub struct UpdateSmartHubPrefsRequest {
    pub favorite_entities: Option<Vec<String>>,
    pub pinned_scenes: Option<Vec<String>>,
    pub room_order: Option<Vec<String>>,
    pub hidden_entities: Option<Vec<String>>,
}

pub async fn update_smarthub_preferences(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<UpdateSmartHubPrefsRequest>,
) -> Result<Json<SmartHubProfilePrefsRecord>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let p = authenticate_principal(&headers, &state.db)?;
    let mut prefs = state
        .smarthub
        .get_profile_prefs(&p.profile_id)
        .map_err(map_smarthub_err)?;
    if let Some(favs) = payload.favorite_entities {
        prefs.favorite_entities_json = serde_json::to_string(&favs).unwrap_or_else(|_| "[]".into());
    }
    if let Some(scenes) = payload.pinned_scenes {
        prefs.pinned_scenes_json = serde_json::to_string(&scenes).unwrap_or_else(|_| "[]".into());
    }
    if let Some(rooms) = payload.room_order {
        prefs.room_order_json = serde_json::to_string(&rooms).unwrap_or_else(|_| "[]".into());
    }
    if let Some(hidden) = payload.hidden_entities {
        prefs.hidden_entities_json = serde_json::to_string(&hidden).unwrap_or_else(|_| "[]".into());
    }
    let updated = state
        .smarthub
        .update_profile_prefs(&prefs)
        .map_err(map_smarthub_err)?;
    Ok(Json(updated))
}

// -----------------------------------------------------------------------------
// Direct Matter Controller Endpoints (Independent of Home Assistant)
// -----------------------------------------------------------------------------

pub async fn get_matter_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let status = state.smarthub.status().map_err(map_smarthub_err)?;
    let nodes = state
        .smarthub
        .list_matter_nodes()
        .map_err(map_smarthub_err)?;
    let peers = state
        .smarthub
        .list_matter_discovered_peers()
        .map_err(map_smarthub_err)?;
    let thread_routers: Vec<_> = peers
        .iter()
        .filter(|p| p.service_type == "_meshcop._udp")
        .cloned()
        .collect();
    Ok(Json(serde_json::json!({
        "matter": status.matter,
        "nodes": nodes,
        "discovered_peers": peers,
        "thread_border_routers": thread_routers,
    })))
}

#[derive(Deserialize)]
pub struct ConfigureDirectMatterRequest {
    pub enabled: bool,
    pub fabric_label: Option<String>,
}

pub async fn configure_matter(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ConfigureDirectMatterRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let status = state
        .smarthub
        .configure_direct_matter(payload.enabled, payload.fabric_label.as_deref())
        .map_err(map_smarthub_err)?;
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "configure_direct_matter",
        None,
        "updated",
        &serde_json::json!({"enabled": status.matter.direct_matter_enabled}).to_string(),
    );
    Ok(Json(serde_json::json!({ "matter": status.matter })))
}

pub async fn discover_matter(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _p = authenticate_principal(&headers, &state.db)?;
    let (mdns_peers, helper_res) = tokio::join!(
        scan_local_matter_and_thread_mdns(&state.db),
        tokio::time::timeout(
            std::time::Duration::from_secs(5),
            state.smarthub.matter.discover_commissionable()
        )
    );
    let helper_found = helper_res
        .ok()
        .and_then(|r| r.ok())
        .unwrap_or_else(|| serde_json::json!({ "devices": [] }));
    let thread_routers: Vec<_> = mdns_peers
        .iter()
        .filter(|p| p.service_type == "_meshcop._udp")
        .cloned()
        .collect();
    Ok(Json(serde_json::json!({
        "mdns_peers": mdns_peers,
        "thread_border_routers": thread_routers,
        "commissionable_devices": helper_found["devices"],
    })))
}

#[derive(Deserialize)]
pub struct CommissionMatterRequest {
    pub code: String,
    pub name: Option<String>,
    pub room_name: Option<String>,
}

pub async fn commission_matter(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<CommissionMatterRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    let node = state
        .smarthub
        .matter
        .commission(
            &payload.code,
            payload.name.as_deref(),
            payload.room_name.as_deref(),
        )
        .await
        .map_err(map_smarthub_err)?;
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "commission_matter_node",
        Some(&node.node_id),
        "commissioned",
        &serde_json::json!({"name": node.name}).to_string(),
    );
    Ok(Json(
        serde_json::json!({ "status": "commissioned", "node": node }),
    ))
}

pub async fn open_matter_multi_admin(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(node_id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let _admin = require_admin(&headers, &state)?;
    let res = state
        .smarthub
        .matter
        .open_multi_admin(&node_id)
        .await
        .map_err(map_smarthub_err)?;
    Ok(Json(res))
}

pub async fn remove_matter_node(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(node_id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let admin = require_admin(&headers, &state)?;
    state
        .smarthub
        .matter
        .remove_node(&node_id)
        .await
        .map_err(map_smarthub_err)?;
    let _ = state.db.record_jarvis_audit(
        &admin.username,
        "remove_matter_node",
        Some(&node_id),
        "removed",
        "{}",
    );
    Ok(Json(
        serde_json::json!({ "status": "removed", "node_id": node_id }),
    ))
}

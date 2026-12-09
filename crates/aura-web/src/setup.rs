use crate::{
    auth::{
        authenticate_principal, build_session_cookie_header, clear_session_cookie_header,
        enforce_same_origin_for_cookie_mutation, extract_session_cookie, is_local_loopback_request,
    },
    errors::ApiError,
    AppState,
};
use axum::{
    extract::{ConnectInfo, State},
    http::{header, HeaderMap},
    response::{IntoResponse, Response},
    Json,
};
use serde::{Deserialize, Serialize};
use std::net::SocketAddr;

#[derive(Serialize)]
pub struct SetupStatusResponse {
    pub setup_completed: bool,
    pub has_users: bool,
    pub local_client: bool,
    pub bootstrap_token_required: bool,
    pub server_id: String,
    pub server_name: String,
    pub version: String,
}

#[derive(Deserialize)]
pub struct CompleteSetupRequest {
    #[serde(alias = "username")]
    pub admin_username: String,
    #[serde(alias = "password")]
    pub admin_password: String,
    pub server_name: Option<String>,
    pub bootstrap_token: Option<String>,
    pub music_dir: Option<String>,
    pub video_dir: Option<String>,
    pub tmdb_api_key: Option<String>,
    pub jarvis_enabled: Option<bool>,
    pub jarvis_autonomy_mode: Option<String>,
    pub tailscale_api_key: Option<String>,
    pub smarthub_url: Option<String>,
    pub smarthub_token: Option<String>,
}

#[derive(Deserialize)]
pub struct LoginRequest {
    pub username: String,
    pub password: String,
}

#[derive(Serialize)]
pub struct LoginResponse {
    pub status: String,
    pub username: String,
    pub role: String,
    pub profile_id: String,
}

#[derive(Serialize)]
pub struct UserMeResponse {
    pub id: Option<i64>,
    pub device_id: Option<String>,
    pub username: String,
    pub role: String,
    pub profile_id: String,
}

#[derive(Deserialize)]
pub struct ChangePasswordRequest {
    pub current_password: String,
    pub new_password: String,
}

pub async fn get_setup_status(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    headers: HeaderMap,
) -> Result<Json<SetupStatusResponse>, ApiError> {
    let cfg = state.db.get_server_config()?;
    let has_users = state.db.has_users()?;
    let setup_completed = cfg.setup_completed && has_users;
    let is_local = is_local_loopback_request(peer.map(|c| c.0), &headers);

    Ok(Json(SetupStatusResponse {
        setup_completed,
        has_users,
        local_client: is_local,
        bootstrap_token_required: !setup_completed && !is_local,
        server_id: cfg.server_id,
        server_name: cfg.server_name,
        version: env!("CARGO_PKG_VERSION").to_string(),
    }))
}

pub async fn get_v1_state(
    State(state): State<AppState>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let cfg = state.db.get_server_config()?;
    let setup_complete = state.db.is_setup_completed()?;
    let devices_count = state
        .db
        .list_trusted_devices()
        .map(|v| v.into_iter().filter(|d| !d.revoked).count())
        .unwrap_or(0);
    let ts = state.tsnet.combined_status();

    Ok(Json(serde_json::json!({
        "server_id": cfg.server_id,
        "server_name": cfg.server_name,
        "setup_complete": setup_complete,
        "devices_count": devices_count,
        "tailscale_active": ts.connected,
        "debrid_count": 0,
        "version": env!("CARGO_PKG_VERSION"),
    })))
}

pub async fn complete_setup_handler(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    headers: HeaderMap,
    Json(payload): Json<CompleteSetupRequest>,
) -> Result<Response, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    if payload.admin_username.trim().is_empty() || payload.admin_password.len() < 8 {
        return Err(ApiError::BadRequest(
            "Administrator username is required and password must be at least 8 characters"
                .to_string(),
        ));
    }

    let is_local = is_local_loopback_request(peer.map(|c| c.0), &headers);
    let ttl_secs = 86400 * 7;

    let sealed_ts_key = payload
        .tailscale_api_key
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|k| crate::settings::seal_tailscale_key(&state.vault, k));

    let (user, session) = state.db.complete_initial_setup(
        &payload.admin_username,
        &payload.admin_password,
        payload.server_name.as_deref(),
        payload.music_dir.as_deref(),
        payload.video_dir.as_deref(),
        payload.jarvis_enabled.unwrap_or(false),
        payload.tmdb_api_key.as_deref(),
        sealed_ts_key.as_deref(),
        is_local,
        payload.bootstrap_token.as_deref(),
        ttl_secs,
    )?;

    if let Some(raw_ts_key) = payload
        .tailscale_api_key
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
    {
        let tsnet_bg = state.tsnet.clone();
        tokio::spawn(async move {
            let _ = tsnet_bg.connect(Some(raw_ts_key), "auraserver").await;
        });
    }

    let _ = state.db.record_guard_event(
        "INFO",
        "onboarding_completed",
        &format!(
            "Initial administrator '{}' completed system onboarding.",
            user.username
        ),
    );

    if let Ok(mut jcfg) = state.db.get_jarvis_config() {
        jcfg.enabled = payload.jarvis_enabled.unwrap_or(false);
        if let Some(ref mode) = payload.jarvis_autonomy_mode {
            if let Some(parsed) = aura_jarvis::AutonomyMode::parse(mode) {
                jcfg.autonomy_mode = parsed.as_str().to_string();
            }
        }
        let _ = state.db.update_jarvis_config(&jcfg);
        if let Ok(models) = aura_jarvis::ensure_catalog_seeded(&state.db) {
            aura_jarvis::JarvisService::apply_runtime_from_config(
                &state.jarvis.runtime,
                &jcfg,
                &models,
                Some(&state.jarvis.models_dir),
            );
        }
    }

    if let Some(ref sh_url) = payload.smarthub_url {
        let trimmed = sh_url.trim();
        if !trimmed.is_empty() {
            let _ =
                state
                    .smarthub
                    .configure(true, trimmed, payload.smarthub_token.as_deref(), true);
        }
    }

    // Trigger background initial media scan if libraries were configured
    let db_bg = state.db.clone();
    let scan_bg = state.scanner.clone();
    tokio::task::spawn_blocking(move || {
        if let Ok(libs) = db_bg.list_media_libraries() {
            if !libs.is_empty() {
                let _ = scan_bg.run_scan(&db_bg, &libs);
            }
        }
    });

    let cookie_hdr = build_session_cookie_header(&session.token, ttl_secs)?;
    let mut response = Json(serde_json::json!({
        "status": "setup_completed",
        "username": user.username,
        "role": user.role.as_str(),
        "profile_id": user.default_profile_id,
    }))
    .into_response();
    response
        .headers_mut()
        .insert(header::SET_COOKIE, cookie_hdr);

    Ok(response)
}

pub async fn login_handler(
    State(state): State<AppState>,
    peer: Option<ConnectInfo<SocketAddr>>,
    headers: HeaderMap,
    Json(payload): Json<LoginRequest>,
) -> Result<Response, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    if !state.db.is_setup_completed()? {
        return Err(ApiError::Forbidden(
            "Complete initial onboarding before signing in".to_string(),
        ));
    }

    let rate_scope = format!(
        "login:{}",
        peer.map(|c| c.0.ip().to_string())
            .unwrap_or_else(|| "local".to_string())
    );
    state.db.check_rate_limit(&rate_scope)?;

    let user = match state
        .db
        .authenticate_user(&payload.username, &payload.password)
    {
        Ok(u) => {
            let _ = state.db.clear_rate_limit(&rate_scope);
            u
        }
        Err(_) => {
            let _ = state.db.record_auth_failure(&rate_scope, 5, 60);
            let _ = state.db.record_guard_event(
                "WARN",
                "auth_failed",
                "Failed login attempt rejected.",
            );
            return Err(ApiError::Unauthorized("Invalid credentials".to_string()));
        }
    };

    let ttl_secs = 86400 * 7;
    let session = state.db.create_session(user.id, ttl_secs)?;
    let cookie_hdr = build_session_cookie_header(&session.token, ttl_secs)?;

    let mut response = Json(LoginResponse {
        status: "ok".to_string(),
        username: user.username,
        role: user.role.as_str().to_string(),
        profile_id: user.default_profile_id,
    })
    .into_response();
    response
        .headers_mut()
        .insert(header::SET_COOKIE, cookie_hdr);

    Ok(response)
}

pub async fn logout_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Response, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    if let Some(tok) = extract_session_cookie(&headers) {
        let _ = state.db.delete_session(&tok);
    }
    let clear_hdr = clear_session_cookie_header()?;
    let mut response = Json(serde_json::json!({"status": "logged_out"})).into_response();
    response.headers_mut().insert(header::SET_COOKIE, clear_hdr);
    Ok(response)
}

pub async fn me_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<UserMeResponse>, ApiError> {
    let p = authenticate_principal(&headers, &state.db)?;
    Ok(Json(UserMeResponse {
        id: p.user_id,
        device_id: p.device_id,
        username: p.username,
        role: p.role.as_str().to_string(),
        profile_id: p.profile_id,
    }))
}

pub async fn change_password_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ChangePasswordRequest>,
) -> Result<Response, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let p = authenticate_principal(&headers, &state.db)?;
    let uid = p.user_id.ok_or_else(|| {
        ApiError::Forbidden("Device tokens cannot change user passwords".to_string())
    })?;
    if payload.new_password.len() < 8 {
        return Err(ApiError::BadRequest(
            "New password must be at least 8 characters".to_string(),
        ));
    }
    state
        .db
        .change_user_password(uid, &payload.current_password, &payload.new_password)?;
    let _ = state.db.record_guard_event(
        "INFO",
        "password_changed",
        &format!(
            "User '{}' updated account password and rotated sessions.",
            p.username
        ),
    );

    let ttl = 86400 * 7;
    let new_sess = state.db.create_session(uid, ttl)?;
    let cookie_hdr = build_session_cookie_header(&new_sess.token, ttl)?;
    let mut res = Json(serde_json::json!({"status": "password_updated"})).into_response();
    res.headers_mut().insert(header::SET_COOKIE, cookie_hdr);
    Ok(res)
}

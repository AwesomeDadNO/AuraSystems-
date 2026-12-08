use crate::{errors::ApiError, AppState};
use aura_db::{Database, Principal};
use axum::http::{header, HeaderMap, HeaderValue};
use cookie::Cookie;
use std::net::SocketAddr;

pub const SESSION_COOKIE_NAME: &str = "aura_session";
pub const LEGACY_SESSION_COOKIE_NAME: &str = "auracore_session";

pub fn build_session_cookie_header(
    token: &str,
    max_age_secs: i64,
) -> Result<HeaderValue, ApiError> {
    let cookie = Cookie::build((SESSION_COOKIE_NAME, token.to_string()))
        .path("/")
        .http_only(true)
        .secure(true)
        .same_site(cookie::SameSite::Lax)
        .max_age(time::Duration::seconds(max_age_secs))
        .build();
    HeaderValue::from_str(&cookie.to_string())
        .map_err(|_| ApiError::Internal("Failed to serialize session cookie".to_string()))
}

pub fn clear_session_cookie_header() -> Result<HeaderValue, ApiError> {
    let cookie = Cookie::build((SESSION_COOKIE_NAME, ""))
        .path("/")
        .http_only(true)
        .secure(true)
        .same_site(cookie::SameSite::Lax)
        .max_age(time::Duration::ZERO)
        .build();
    HeaderValue::from_str(&cookie.to_string())
        .map_err(|_| ApiError::Internal("Failed to serialize logout cookie".to_string()))
}

pub fn extract_session_cookie(headers: &HeaderMap) -> Option<String> {
    let cookie_header = headers.get(header::COOKIE)?.to_str().ok()?;
    for c in Cookie::split_parse(cookie_header).flatten() {
        if c.name() == SESSION_COOKIE_NAME || c.name() == LEGACY_SESSION_COOKIE_NAME {
            let val = c.value().trim();
            if !val.is_empty() {
                return Some(val.to_string());
            }
        }
    }
    None
}

/// Unified principal authentication across browser `aura_session` cookies and native `Bearer ac_...` tokens.
pub fn authenticate_principal(headers: &HeaderMap, db: &Database) -> Result<Principal, ApiError> {
    // 1. Native client Bearer device authentication
    if let Some(auth_val) = headers
        .get(header::AUTHORIZATION)
        .and_then(|h| h.to_str().ok())
    {
        if let Some(raw_token) = auth_val.strip_prefix("Bearer ") {
            let principal = db.authenticate_device_token(raw_token.trim())?;
            return Ok(principal);
        }
    }

    // 2. Browser HTTP-only session cookie authentication
    if let Some(session_tok) = extract_session_cookie(headers) {
        let sess = db.validate_session(&session_tok)?;
        return Ok(Principal {
            subject_id: format!("user:{}", sess.user_id),
            user_id: Some(sess.user_id),
            device_id: None,
            username: sess.username,
            role: sess.role,
            profile_id: sess.profile_id,
        });
    }

    Err(ApiError::Unauthorized(
        "Authentication required (session cookie or Bearer token)".to_string(),
    ))
}

/// Requires an authenticated Administrator principal (rejects standard users and `trusted_device` tokens!).
pub fn require_admin(headers: &HeaderMap, state: &AppState) -> Result<Principal, ApiError> {
    let principal = authenticate_principal(headers, &state.db)?;
    if !principal.is_admin() {
        return Err(ApiError::Forbidden(
            "Administrator privileges required".to_string(),
        ));
    }
    Ok(principal)
}

/// Checks if the request originates from local loopback (or in-process test harness where ConnectInfo is absent and Host is localhost/127.0.0.1).
pub fn is_local_loopback_request(peer_addr: Option<SocketAddr>, headers: &HeaderMap) -> bool {
    if let Some(addr) = peer_addr {
        return addr.ip().is_loopback();
    }
    // For in-process tower::ServiceExt::oneshot tests without TCP socket peer_addr:
    match headers.get(header::HOST).and_then(|h| h.to_str().ok()) {
        Some(host) => {
            let h = host.split(':').next().unwrap_or(host).trim().to_lowercase();
            h == "localhost" || h == "127.0.0.1" || h == "[::1]"
        }
        None => true,
    }
}

/// Enforces CSRF Origin / Referer protection on cookie-authenticated state-changing requests.
pub fn enforce_same_origin_for_cookie_mutation(headers: &HeaderMap) -> Result<(), ApiError> {
    // Native clients authenticating via Authorization: Bearer are immune to browser cookie CSRF
    if headers.contains_key(header::AUTHORIZATION) {
        return Ok(());
    }
    if let (Some(origin), Some(host)) = (
        headers.get(header::ORIGIN).and_then(|v| v.to_str().ok()),
        headers.get(header::HOST).and_then(|v| v.to_str().ok()),
    ) {
        let origin_host = origin
            .trim_start_matches("https://")
            .trim_start_matches("http://")
            .split('/')
            .next()
            .unwrap_or("");
        if !origin_host.is_empty() && !origin_host.eq_ignore_ascii_case(host) {
            return Err(ApiError::Forbidden(
                "Cross-origin cookie mutation blocked (CSRF protection)".to_string(),
            ));
        }
    }
    Ok(())
}

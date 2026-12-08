use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation},
    errors::ApiError,
    AppState,
};
use aura_connect::{ReceiverStateReport, RemoteCommandRequest};
use axum::{
    extract::State,
    http::HeaderMap,
    response::sse::{Event as SseEvent, KeepAlive, Sse},
    Json,
};
use std::convert::Infallible;
use std::time::Duration;
use tokio::sync::broadcast::error::RecvError;

/// Authoritative receiver playback state update (`POST /api/v1/remote/state`).
pub async fn publish_remote_state(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(report): Json<ReceiverStateReport>,
) -> Result<Json<aura_connect::ActivePlaybackSession>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let principal = authenticate_principal(&headers, &state.db)?;
    let device_id = principal
        .device_id
        .clone()
        .or_else(|| report.playback_device_id.clone())
        .ok_or_else(|| {
            ApiError::BadRequest(
                "Playback state report requires an authenticated device or playbackDeviceId"
                    .to_string(),
            )
        })?;

    let session = state
        .playback
        .report_receiver_state(&device_id, &principal.profile_id, report);
    Ok(Json(session))
}

/// Lists active playback sessions authorized for the caller's profile (`GET /api/v1/remote/devices`).
pub async fn list_remote_sessions(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let sessions = state
        .playback
        .list_sessions_for_profile(&principal.profile_id, principal.is_admin());
    Ok(Json(serde_json::json!({
        "sessions": sessions,
    })))
}

/// Validates, authorizes, deduplicates, and dispatches a remote playback/queue/transfer command (`POST /api/v1/remote/command`).
pub async fn dispatch_remote_command(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(cmd): Json<RemoteCommandRequest>,
) -> Result<Json<aura_connect::RemoteCommandAck>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    let principal = authenticate_principal(&headers, &state.db)?;
    let ack = state.playback.dispatch_command(
        principal.device_id.as_deref(),
        &principal.profile_id,
        principal.is_admin(),
        cmd,
    )?;
    Ok(Json(ack))
}

/// Persistent SSE stream for live remote playback, queue, and command events (`GET /api/v1/remote/stream`).
pub async fn remote_stream_sse(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Sse<impl futures_util::Stream<Item = Result<SseEvent, Infallible>>>, ApiError> {
    let principal = authenticate_principal(&headers, &state.db)?;
    let sub_dev = principal.device_id.clone();
    let sub_prof = principal.profile_id.clone();
    let is_admin = principal.is_admin();

    let initial_sessions = state
        .playback
        .list_sessions_for_profile(&sub_prof, is_admin);
    let rx = state.events.subscribe();

    let stream = futures_util::stream::unfold(
        (rx, Some(initial_sessions)),
        move |(mut rx, mut init_opt)| {
            let sub_dev = sub_dev.clone();
            let sub_prof = sub_prof.clone();
            async move {
                if let Some(sessions) = init_opt.take() {
                    let payload = serde_json::json!({
                        "sessions": sessions,
                        "localOnly": true,
                    });
                    let ev = SseEvent::default().event("state").data(payload.to_string());
                    return Some((Ok(ev), (rx, None)));
                }

                loop {
                    match rx.recv().await {
                        Ok(env) => {
                            let is_playback_evt = env.event_type.starts_with("playback.")
                                || env.event_type == "track.changed"
                                || env.event_type == "queue.updated"
                                || env.event_type == "volume.changed"
                                || env.event_type == "envelope";
                            if is_playback_evt
                                && env.matches_subscriber(sub_dev.as_deref(), &sub_prof, is_admin)
                            {
                                let data = serde_json::to_string(&env)
                                    .unwrap_or_else(|_| "{}".to_string());
                                let ev = SseEvent::default()
                                    .id(env.event_id)
                                    .event(env.event_type)
                                    .data(data);
                                return Some((Ok(ev), (rx, None)));
                            }
                        }
                        Err(RecvError::Lagged(skipped)) => {
                            let ev = SseEvent::default().event("resync").data(
                                serde_json::json!({"resyncRequired": true, "skipped": skipped})
                                    .to_string(),
                            );
                            return Some((Ok(ev), (rx, None)));
                        }
                        Err(RecvError::Closed) => return None,
                    }
                }
            }
        },
    );

    Ok(Sse::new(stream).keep_alive(
        KeepAlive::new()
            .interval(Duration::from_secs(15))
            .text("heartbeat"),
    ))
}

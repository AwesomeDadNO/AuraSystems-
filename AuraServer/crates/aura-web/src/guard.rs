use crate::{auth::authenticate_principal, errors::ApiError, AppState};
use aura_guard::{collect_guard_status, GuardStatus};
use axum::{extract::State, http::HeaderMap, Json};

pub async fn get_guard_status(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<GuardStatus>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let mut status = collect_guard_status(
        &state.db,
        state.db_path.as_deref(),
        state.vault.key_file_path(),
        state.https_port,
        state.tls_operational,
    );
    let auth_rt = state.jarvis.authoritative_runtime_status();
    status.jarvis_state = auth_rt.display_state;
    status.jarvis_status = auth_rt.status_summary;
    status.learning_mode = auth_rt.learning_mode;
    Ok(Json(status))
}

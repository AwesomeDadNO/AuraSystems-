use aura_backup::BackupError;
use aura_connect::PlaybackError;
use aura_db::DbError;
use aura_guard::GuardError;
use aura_media::MediaError;
use aura_sync::SyncError;
use axum::{
    http::{header, HeaderValue, StatusCode},
    response::{IntoResponse, Response},
    Json,
};
use serde::Serialize;

#[derive(Debug)]
pub enum ApiError {
    BadRequest(String),
    Unauthorized(String),
    Forbidden(String),
    NotFound(String),
    Conflict(&'static str, String),
    RateLimited { retry_after_secs: i64 },
    RangeNotSatisfiable { file_size: u64 },
    Unavailable(&'static str, String),
    Internal(String),
}

#[derive(Serialize)]
struct ErrorBody<'a> {
    error: &'a str,
    code: &'a str,
    message: String,
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        match self {
            ApiError::BadRequest(msg) => (
                StatusCode::BAD_REQUEST,
                Json(ErrorBody {
                    error: "bad_request",
                    code: "BAD_REQUEST",
                    message: msg,
                }),
            )
                .into_response(),
            ApiError::Unauthorized(msg) => (
                StatusCode::UNAUTHORIZED,
                Json(ErrorBody {
                    error: "unauthorized",
                    code: "UNAUTHORIZED",
                    message: msg,
                }),
            )
                .into_response(),
            ApiError::Forbidden(msg) => (
                StatusCode::FORBIDDEN,
                Json(ErrorBody {
                    error: "forbidden",
                    code: "FORBIDDEN",
                    message: msg,
                }),
            )
                .into_response(),
            ApiError::NotFound(msg) => (
                StatusCode::NOT_FOUND,
                Json(ErrorBody {
                    error: "not_found",
                    code: "NOT_FOUND",
                    message: msg,
                }),
            )
                .into_response(),
            ApiError::Conflict(code, msg) => (
                StatusCode::CONFLICT,
                Json(ErrorBody {
                    error: code,
                    code: "CONFLICT",
                    message: msg,
                }),
            )
                .into_response(),
            ApiError::RateLimited { retry_after_secs } => {
                let mut res = (
                    StatusCode::TOO_MANY_REQUESTS,
                    Json(ErrorBody {
                        error: "rate_limited",
                        code: "TOO_MANY_REQUESTS",
                        message: format!("Too many attempts; retry after {}s", retry_after_secs),
                    }),
                )
                    .into_response();
                if let Ok(hv) = HeaderValue::from_str(&retry_after_secs.max(1).to_string()) {
                    res.headers_mut().insert(header::RETRY_AFTER, hv);
                }
                res
            }
            ApiError::RangeNotSatisfiable { file_size } => {
                let mut res = (
                    StatusCode::RANGE_NOT_SATISFIABLE,
                    Json(ErrorBody {
                        error: "range_not_satisfiable",
                        code: "RANGE_NOT_SATISFIABLE",
                        message: "Requested byte range is outside media bounds".to_string(),
                    }),
                )
                    .into_response();
                if let Ok(hv) = HeaderValue::from_str(&format!("bytes */{}", file_size)) {
                    res.headers_mut().insert(header::CONTENT_RANGE, hv);
                }
                res
            }
            ApiError::Unavailable(code, msg) => (
                StatusCode::SERVICE_UNAVAILABLE,
                Json(ErrorBody {
                    error: code,
                    code: "UNAVAILABLE",
                    message: msg,
                }),
            )
                .into_response(),
            ApiError::Internal(context) => {
                tracing::error!("Internal API error: {}", context);
                (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    Json(ErrorBody {
                        error: "internal_error",
                        code: "INTERNAL_ERROR",
                        message: "An internal server error occurred".to_string(),
                    }),
                )
                    .into_response()
            }
        }
    }
}

impl From<DbError> for ApiError {
    fn from(err: DbError) -> Self {
        match err {
            DbError::InvalidCredentials => {
                ApiError::Unauthorized("Invalid credentials".to_string())
            }
            DbError::SessionNotFound => {
                ApiError::Unauthorized("Session expired or invalid".to_string())
            }
            DbError::SetupAlreadyCompleted => ApiError::Conflict(
                "setup_already_completed",
                "Initial onboarding has already been completed".to_string(),
            ),
            DbError::InvalidBootstrapToken => ApiError::Forbidden(
                "Remote initial onboarding requires a valid bootstrap token".to_string(),
            ),
            DbError::UserAlreadyExists => {
                ApiError::Conflict("user_exists", "Username already exists".to_string())
            }
            DbError::RateLimited { retry_after_secs } => ApiError::RateLimited { retry_after_secs },
            DbError::InvalidPairingCode => {
                ApiError::BadRequest("Invalid or expired pairing code".to_string())
            }
            DbError::DeviceConflict => ApiError::Conflict(
                "device_conflict",
                "Trusted device ID is already registered to another identity".to_string(),
            ),
            DbError::DeviceRevoked => {
                ApiError::Unauthorized("Device access has been revoked".to_string())
            }
            DbError::Forbidden => ApiError::Forbidden("Insufficient permissions".to_string()),
            DbError::NotFound => ApiError::NotFound("Requested resource was not found".to_string()),
            other => ApiError::Internal(other.to_string()),
        }
    }
}

impl From<GuardError> for ApiError {
    fn from(err: GuardError) -> Self {
        match err {
            GuardError::Db(d) => ApiError::from(d),
            GuardError::UnauthorizedDevice => {
                ApiError::Unauthorized("Device is revoked or unauthorized".to_string())
            }
            GuardError::InvalidProofOfPossession => {
                ApiError::Forbidden("Invalid cryptographic proof of possession".to_string())
            }
            GuardError::Certificate(m) | GuardError::Crypto(m) => ApiError::BadRequest(m),
            GuardError::SecretVault(m) => ApiError::Internal(m),
        }
    }
}

impl From<BackupError> for ApiError {
    fn from(err: BackupError) -> Self {
        match err {
            BackupError::Db(d) => ApiError::from(d),
            BackupError::InvalidFormat(m) => ApiError::BadRequest(m),
            BackupError::IntegrityVerificationFailed => ApiError::BadRequest(
                "Backup failed AES-256-GCM authentication or SHA-256 integrity verification"
                    .to_string(),
            ),
            other => ApiError::Internal(other.to_string()),
        }
    }
}

impl From<SyncError> for ApiError {
    fn from(err: SyncError) -> Self {
        match err {
            SyncError::Db(d) => ApiError::from(d),
            SyncError::Forbidden => {
                ApiError::Forbidden("Cross-profile synchronization denied".to_string())
            }
            SyncError::InvalidPayload(m) => ApiError::BadRequest(m),
        }
    }
}

impl From<MediaError> for ApiError {
    fn from(err: MediaError) -> Self {
        match err {
            MediaError::Db(d) => ApiError::from(d),
            MediaError::ScanAlreadyRunning => ApiError::Conflict(
                "scan_in_progress",
                "A media library scan is already running".to_string(),
            ),
            MediaError::UnauthorizedPath => {
                ApiError::Forbidden("Media path is outside authorized library roots".to_string())
            }
            MediaError::Io(e) => ApiError::Internal(e.to_string()),
        }
    }
}

impl From<PlaybackError> for ApiError {
    fn from(err: PlaybackError) -> Self {
        match err {
            PlaybackError::SessionNotFound => ApiError::NotFound(
                "Active playback session not found for target device".to_string(),
            ),
            PlaybackError::Forbidden => {
                ApiError::Forbidden("Cross-profile playback control denied".to_string())
            }
            PlaybackError::QueueRevisionConflict { expected, actual } => ApiError::Conflict(
                "queue_revision_conflict",
                format!(
                    "Queue revision mismatch: expected {}, current is {}",
                    expected, actual
                ),
            ),
            PlaybackError::UnsupportedCapability(cap) => ApiError::BadRequest(format!(
                "Target playback receiver does not support capability '{}'",
                cap
            )),
            PlaybackError::TransferTargetUnavailable(msg) => {
                ApiError::Unavailable("transfer_target_unavailable", msg)
            }
            PlaybackError::InvalidCommand(msg) => ApiError::BadRequest(msg),
        }
    }
}

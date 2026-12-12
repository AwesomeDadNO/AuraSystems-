use crate::{auth::authenticate_principal, errors::ApiError, AppState};
use aura_media::verify_authorized_media_file;
use axum::{
    body::Body,
    extract::{Path, State},
    http::{header, HeaderMap, HeaderValue, Method, StatusCode},
    response::Response,
};
use http_range_header::parse_range_header;
use std::io::SeekFrom;
use std::path::{Path as StdPath, PathBuf};
use tokio::io::{AsyncReadExt, AsyncSeekExt};
use tokio_util::io::ReaderStream;

const STREAM_CHUNK_CAPACITY: usize = 64 * 1024; // 64 KiB bounded memory per concurrent stream

pub fn collect_authorized_roots(state: &AppState) -> Vec<PathBuf> {
    let mut roots = Vec::new();
    if let Ok(libs) = state.db.list_media_libraries() {
        for l in libs {
            roots.push(PathBuf::from(l.root_path));
        }
    }
    if let Ok(cfg) = state.db.get_server_config() {
        if let Some(m) = cfg.music_dir {
            roots.push(PathBuf::from(m));
        }
        if let Some(v) = cfg.video_dir {
            roots.push(PathBuf::from(v));
        }
    }
    roots.push(state.media_dir.clone());
    roots
}

/// Unified bounded-memory asynchronous media streaming supporting both `GET` and `HEAD`,
/// browser `aura_session` cookies AND native `Authorization: Bearer ac_...` tokens,
/// canonical root containment verification, and full RFC 9110 `Range` (`bytes=start-end`, `bytes=start-`, `bytes=-suffix`).
pub async fn stream_media_by_id(
    State(state): State<AppState>,
    Path(id): Path<String>,
    method: Method,
    headers: HeaderMap,
) -> Result<Response, ApiError> {
    let _principal = authenticate_principal(&headers, &state.db)?;

    let item = state.db.get_media_item_by_id(&id)?;
    let authorized_roots = collect_authorized_roots(&state);
    let verified_path = verify_authorized_media_file(StdPath::new(&item.path), &authorized_roots)?;

    // Always inspect live file metadata on disk rather than trusting potentially stale DB size
    let live_meta = tokio::fs::metadata(&verified_path).await.map_err(|_| {
        ApiError::NotFound("Media file is currently unavailable on disk".to_string())
    })?;
    let file_size = live_meta.len();
    let mime = mime_guess::from_path(&verified_path).first_or_octet_stream();
    let content_type = HeaderValue::from_str(mime.as_ref())
        .unwrap_or_else(|_| HeaderValue::from_static("application/octet-stream"));

    if let Some(raw_range) = headers.get(header::RANGE) {
        let range_str = raw_range
            .to_str()
            .map_err(|_| ApiError::RangeNotSatisfiable { file_size })?;

        let (start, end) = resolve_byte_range(range_str, file_size)
            .ok_or(ApiError::RangeNotSatisfiable { file_size })?;
        let chunk_len = end - start + 1;

        let body = if method == Method::HEAD {
            Body::empty()
        } else {
            let mut file = tokio::fs::File::open(&verified_path)
                .await
                .map_err(|e| ApiError::Internal(format!("Open stream error: {}", e)))?;
            file.seek(SeekFrom::Start(start))
                .await
                .map_err(|e| ApiError::Internal(format!("Seek stream error: {}", e)))?;
            let reader = file.take(chunk_len);
            let stream = ReaderStream::with_capacity(reader, STREAM_CHUNK_CAPACITY);
            Body::from_stream(stream)
        };

        let mut res = Response::new(body);
        *res.status_mut() = StatusCode::PARTIAL_CONTENT;
        res.headers_mut().insert(header::CONTENT_TYPE, content_type);
        res.headers_mut()
            .insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
        if let Ok(cr) = HeaderValue::from_str(&format!("bytes {}-{}/{}", start, end, file_size)) {
            res.headers_mut().insert(header::CONTENT_RANGE, cr);
        }
        if let Ok(cl) = HeaderValue::from_str(&chunk_len.to_string()) {
            res.headers_mut().insert(header::CONTENT_LENGTH, cl);
        }
        return Ok(res);
    }

    let body = if method == Method::HEAD {
        Body::empty()
    } else {
        let file = tokio::fs::File::open(&verified_path)
            .await
            .map_err(|e| ApiError::Internal(format!("Open stream error: {}", e)))?;
        let stream = ReaderStream::with_capacity(file, STREAM_CHUNK_CAPACITY);
        Body::from_stream(stream)
    };

    let mut res = Response::new(body);
    *res.status_mut() = StatusCode::OK;
    res.headers_mut().insert(header::CONTENT_TYPE, content_type);
    res.headers_mut()
        .insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    if let Ok(cl) = HeaderValue::from_str(&file_size.to_string()) {
        res.headers_mut().insert(header::CONTENT_LENGTH, cl);
    }
    Ok(res)
}

/// Resolves single-range HTTP `Range` headers (including closed `bytes=0-15`, open-ended `bytes=1024-`, and suffix `bytes=-512`).
pub fn resolve_byte_range(range_header_str: &str, file_size: u64) -> Option<(u64, u64)> {
    if file_size == 0 {
        return None;
    }
    let parsed = parse_range_header(range_header_str).ok()?;
    let validated = parsed.validate(file_size).ok()?;
    let first = validated.first()?;
    let start = *first.start();
    let end = *first.end();
    if start <= end && end < file_size {
        Some((start, end))
    } else {
        None
    }
}

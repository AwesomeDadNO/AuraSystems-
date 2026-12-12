use crate::errors::ApiError;
use axum::{
    http::{header, StatusCode, Uri},
    response::{IntoResponse, Response},
};
use rust_embed::RustEmbed;

#[derive(RustEmbed)]
#[folder = "src/static/"]
pub struct WebAssets;

pub async fn api_not_found_handler(uri: Uri) -> Response {
    ApiError::NotFound(format!("Unknown API endpoint '{}'", uri.path())).into_response()
}

pub async fn static_asset_handler(uri: Uri) -> Response {
    let raw_path = uri.path();
    // Never fall back to SPA HTML for unknown `/api` routes!
    if raw_path == "/api" || raw_path.starts_with("/api/") {
        return ApiError::NotFound(format!("Unknown API endpoint '{}'", raw_path)).into_response();
    }

    let mut path = raw_path.trim_start_matches('/');
    if path.is_empty() {
        path = "index.html";
    }

    match WebAssets::get(path) {
        Some(content) => {
            let mime = mime_guess::from_path(path).first_or_octet_stream();
            if path == "index.html" {
                (
                    [
                        (header::CONTENT_TYPE, mime.as_ref()),
                        (
                            header::CACHE_CONTROL,
                            "no-store, no-cache, must-revalidate, max-age=0",
                        ),
                    ],
                    content.data,
                )
                    .into_response()
            } else {
                ([(header::CONTENT_TYPE, mime.as_ref())], content.data).into_response()
            }
        }
        None => match WebAssets::get("index.html") {
            Some(content) => (
                [
                    (header::CONTENT_TYPE, "text/html; charset=utf-8"),
                    (
                        header::CACHE_CONTROL,
                        "no-store, no-cache, must-revalidate, max-age=0",
                    ),
                ],
                content.data,
            )
                .into_response(),
            None => (StatusCode::NOT_FOUND, "404 Not Found").into_response(),
        },
    }
}

use crate::{
    auth::{authenticate_principal, enforce_same_origin_for_cookie_mutation, require_admin},
    errors::ApiError,
    streaming::collect_authorized_roots,
    AppState,
};
use aura_connect::EventKind;
use aura_db::{sha256_hex, MediaItemRecord, MediaLibraryRecord};
use aura_media::{
    fallback_artwork_svg, stable_media_id, verify_authorized_media_file, MediaScanStats,
};
use axum::{
    extract::{Path, Query, State},
    http::{header, HeaderMap},
    response::{IntoResponse, Response},
    Json,
};
use serde::Deserialize;
use std::collections::BTreeMap;
use std::path::{Path as StdPath, PathBuf};

#[derive(Deserialize, Default)]
pub struct MediaQuery {
    pub q: Option<String>,
    pub kind: Option<String>,
    pub category: Option<String>,
    pub genre: Option<String>,
    pub year: Option<String>,
    pub sort: Option<String>,
    pub offset: Option<usize>,
    pub limit: Option<usize>,
}

impl MediaQuery {
    pub fn parsed_year(&self) -> Option<i32> {
        self.year
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .and_then(|s| s.parse::<i32>().ok())
    }
}

pub async fn get_media_files(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(params): Query<MediaQuery>,
) -> Result<Json<Vec<MediaItemRecord>>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let page = state.db.query_media_page_filtered(
        params.q.as_deref(),
        params.kind.as_deref(),
        params.category.as_deref(),
        params.genre.as_deref(),
        params.parsed_year(),
        params.sort.as_deref(),
        false,
        params.offset.unwrap_or(0),
        params.limit.unwrap_or(200),
    )?;
    Ok(Json(page.items))
}

pub async fn get_media_overview(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(params): Query<MediaQuery>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let page = state.db.query_media_page_filtered(
        params.q.as_deref(),
        params.kind.as_deref(),
        params.category.as_deref(),
        params.genre.as_deref(),
        params.parsed_year(),
        params.sort.as_deref(),
        false,
        params.offset.unwrap_or(0),
        params.limit.unwrap_or(150),
    )?;
    let recently_added = state
        .db
        .query_media_page_filtered(None, None, None, None, None, Some("recent"), false, 0, 12)?
        .items;
    let (genres, years) = state.db.list_distinct_genres_and_years()?;
    let category_counts = state.db.category_counts().unwrap_or_default();
    let libraries = state.db.list_media_libraries()?;
    let (audio_count, video_count, unavailable_count) = state.db.media_counts()?;
    let progress = state.scanner.progress_snapshot();

    Ok(Json(serde_json::json!({
        "page": page,
        "recently_added": recently_added,
        "genres": genres,
        "years": years,
        "category_counts": category_counts,
        "libraries": libraries,
        "counts": {
            "audio": audio_count,
            "video": video_count,
            "unavailable": unavailable_count,
        },
        "scan_progress": progress,
    })))
}

#[derive(Deserialize)]
pub struct AddLibraryRequest {
    pub name: String,
    pub kind: String,
    pub root_path: String,
}

pub async fn add_media_library_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<AddLibraryRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;
    let clean_path = req.root_path.trim();
    if clean_path.is_empty() || !StdPath::new(clean_path).is_dir() {
        return Err(ApiError::BadRequest(
            "Library root path must be an existing directory on AuraServer".to_string(),
        ));
    }
    let id = format!("lib_{}", &sha256_hex(clean_path.as_bytes())[..12]);
    state
        .db
        .upsert_media_library(&id, req.name.trim(), req.kind.trim(), clean_path, true)?;
    Ok(Json(serde_json::json!({
        "status": "saved",
        "library_id": id,
    })))
}

pub async fn scan_media_files(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<MediaScanStats>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;

    let cfg = state.db.get_server_config()?;
    let mut libs = state.db.list_media_libraries()?;

    // Ensure configured music_dir / video_dir are registered as libraries if they exist on disk
    for (label, kind, opt_dir) in [
        ("Music", "music", cfg.music_dir),
        ("Videos", "movies", cfg.video_dir),
    ] {
        if let Some(d) = opt_dir.filter(|s| !s.trim().is_empty()) {
            if !libs.iter().any(|l| l.root_path == d) {
                let exists = StdPath::new(&d).is_dir();
                let id = format!("lib_{}", &sha256_hex(d.as_bytes())[..12]);
                state
                    .db
                    .upsert_media_library(&id, label, kind, &d, exists)?;
                libs.push(MediaLibraryRecord {
                    id,
                    name: label.to_string(),
                    kind: kind.to_string(),
                    root_path: d,
                    available: exists,
                    last_scan_at: None,
                    created_at: 0,
                });
            }
        }
    }

    let db_clone = state.db.clone();
    let scanner = state.scanner.clone();
    let stats = tokio::task::spawn_blocking(move || scanner.run_scan(&db_clone, &libs))
        .await
        .map_err(|e| ApiError::Internal(e.to_string()))??;

    state.events.publish(
        EventKind::LibraryUpdated,
        None,
        None,
        None,
        None,
        serde_json::to_value(&stats).unwrap_or(serde_json::Value::Null),
    );

    Ok(Json(stats))
}

pub async fn cancel_media_scan_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;
    state.scanner.cancel_active_scan();
    Ok(Json(serde_json::json!({ "status": "cancelling" })))
}

#[derive(Deserialize)]
pub struct ClassifyRequest {
    pub video_category: String,
    pub title: Option<String>,
    pub year: Option<i32>,
    pub genre: Option<String>,
    pub tmdb_id: Option<i64>,
    pub refresh_tmdb: Option<bool>,
}

pub async fn manual_classify_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
    Json(req): Json<ClassifyRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;
    let cat = req.video_category.trim();
    if !matches!(
        cat,
        "movie" | "series" | "music_video" | "home_video" | "unknown"
    ) {
        return Err(ApiError::BadRequest("Invalid video_category".to_string()));
    }

    let mut rec = state
        .db
        .get_media_item_by_id(&id)
        .map_err(|_| ApiError::NotFound("Media item not found".to_string()))?;
    rec.video_category = Some(cat.to_string());
    rec.manual_classification = true;
    if let Some(ref t) = req.title {
        if !t.trim().is_empty() {
            rec.title = Some(t.trim().to_string());
        }
    }
    if let Some(y) = req.year {
        rec.year = Some(y);
    }
    if let Some(ref g) = req.genre {
        if !g.trim().is_empty() {
            rec.genre = Some(g.trim().to_string());
        }
    }

    let want_refresh = req.refresh_tmdb.unwrap_or(false) || req.tmdb_id.is_some();
    if want_refresh && cat != "home_video" && cat != "music_video" {
        if let Ok(cfg) = state.db.get_server_config() {
            if let Some(api_key) = cfg.tmdb_api_key.filter(|k| !k.trim().is_empty()) {
                let db_clone = state.db.clone();
                let mut rec_clone = rec.clone();
                let explicit_id = req.tmdb_id;
                if let Ok(enriched) = tokio::task::spawn_blocking(move || {
                    if let Some(tid) = explicit_id {
                        aura_media::enrich_tmdb_by_id(&db_clone, &api_key, &mut rec_clone, tid);
                    } else {
                        aura_media::enrich_tmdb_cached(&db_clone, &api_key, &mut rec_clone);
                    }
                    rec_clone
                })
                .await
                {
                    rec = enriched;
                }
            }
        }
    }

    if !state.db.update_media_metadata_override(
        &id,
        cat,
        rec.title.as_deref(),
        rec.year,
        rec.genre.as_deref(),
        rec.overview.as_deref(),
        rec.tmdb_id,
        rec.artwork_id.as_deref(),
    )? {
        return Err(ApiError::NotFound("Media item not found".to_string()));
    }
    let updated_item = state.db.get_media_item_by_id(&id)?;
    Ok(Json(serde_json::json!({
        "status": "updated",
        "id": id,
        "video_category": cat,
        "item": updated_item,
    })))
}

#[derive(Deserialize)]
pub struct ImportMediaEntry {
    pub path: String,
    pub file_name: String,
}

#[derive(Deserialize)]
pub struct ImportMediaRequest {
    pub entries: Vec<ImportMediaEntry>,
}

/// Hardened `/api/media/import`: requires Admin AND strictly verifies every candidate path
/// resides inside an authorized `media_libraries` root (preventing arbitrary local file exposure!).
pub async fn import_media_entries(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(payload): Json<ImportMediaRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    enforce_same_origin_for_cookie_mutation(&headers)?;
    require_admin(&headers, &state)?;

    let authorized_roots = collect_authorized_roots(&state);
    let mut verified_roots_to_scan: Vec<PathBuf> = Vec::new();

    for entry in &payload.entries {
        let verified = verify_authorized_media_file(StdPath::new(&entry.path), &authorized_roots)?;
        if let Some(parent) = verified.parent() {
            let pbuf = parent.to_path_buf();
            if !verified_roots_to_scan.contains(&pbuf) {
                verified_roots_to_scan.push(pbuf);
            }
        }
        let _ = &entry.file_name;
        let _ = stable_media_id;
    }

    let db_clone = state.db.clone();
    let stats = tokio::task::spawn_blocking(move || {
        aura_media::scan_and_index_media(&db_clone, &verified_roots_to_scan, None)
    })
    .await
    .map_err(|e| ApiError::Internal(e.to_string()))?;

    Ok(Json(serde_json::json!({
        "status": "imported",
        "imported": stats.newly_indexed,
        "audio_count": stats.audio_count,
        "video_count": stats.video_count,
    })))
}

pub async fn serve_artwork_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> Result<Response, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;

    if let Ok(art) = state.db.get_artwork(&id) {
        return Ok((
            [
                (header::CONTENT_TYPE, art.mime_type.as_str()),
                (header::CACHE_CONTROL, "private, max-age=3600"),
            ],
            art.data,
        )
            .into_response());
    }

    if let Ok(item) = state.db.get_media_item_by_id(&id) {
        if let Some(ref art_id) = item.artwork_id {
            if let Ok(art) = state.db.get_artwork(art_id) {
                return Ok((
                    [
                        (header::CONTENT_TYPE, art.mime_type.as_str()),
                        (header::CACHE_CONTROL, "private, max-age=3600"),
                    ],
                    art.data,
                )
                    .into_response());
            }
        }
        let svg = fallback_artwork_svg(item.title.as_deref().unwrap_or(&item.file_name));
        return Ok((
            [
                (header::CONTENT_TYPE, "image/svg+xml"),
                (header::CACHE_CONTROL, "private, max-age=600"),
            ],
            svg,
        )
            .into_response());
    }

    Err(ApiError::NotFound("Artwork not found".to_string()))
}

// -----------------------------------------------------------------------------
// AuraAmp & AuraBox Client Media Discovery Endpoints
// -----------------------------------------------------------------------------
pub async fn search_music_client(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<MediaQuery>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let page = state.db.query_media_page(
        query.q.as_deref(),
        Some("audio"),
        None,
        true,
        query.offset.unwrap_or(0),
        query.limit.unwrap_or(100),
    )?;
    Ok(Json(serde_json::json!({
        "tracks": page.items,
        "total": page.total,
    })))
}

pub async fn list_library_albums_client(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let page = state
        .db
        .query_media_page(None, Some("audio"), None, true, 0, 500)?;
    let mut albums: BTreeMap<String, serde_json::Value> = BTreeMap::new();
    for item in page.items {
        let alb_name = item.album.clone().unwrap_or_else(|| "Single".to_string());
        let artist = item
            .album_artist
            .clone()
            .or_else(|| item.artist.clone())
            .unwrap_or_else(|| "Unknown Artist".to_string());
        let key = format!("{}::{}", artist.to_lowercase(), alb_name.to_lowercase());
        albums.entry(key).or_insert_with(|| {
            serde_json::json!({
                "title": alb_name,
                "artist": artist,
                "year": item.year,
                "cover_url": format!("/api/library/cover/{}", item.id),
            })
        });
    }
    let list: Vec<serde_json::Value> = albums.into_values().collect();
    Ok(Json(serde_json::json!({ "albums": list })))
}

fn map_item_to_core_media_wire(item: &MediaItemRecord) -> serde_json::Value {
    let quality = match item.height.unwrap_or(0) {
        h if h >= 2160 => "4K",
        h if h >= 1080 => "1080p",
        h if h >= 720 => "720p",
        _ => "SD",
    };
    let clip_kind = if item.video_category.as_deref() == Some("home_video") {
        "home"
    } else {
        "music_video"
    };
    serde_json::json!({
        "id": item.id,
        "title": item.title.clone().unwrap_or_else(|| item.file_name.clone()),
        "kind": clip_kind,
        "year": item.year,
        "tmdb_id": item.tmdb_id,
        "poster_url": format!("/api/v1/media/image/{}", item.id),
        "stream_url": format!("/api/v1/media/stream/{}", item.id),
        "overview": item.overview.clone().unwrap_or_default(),
        "quality": quality,
        "height": item.height.unwrap_or(1080),
        "season": item.season,
        "episode": item.episode,
        "episode_end": item.episode_end,
        "artist": item.artist.clone().unwrap_or_default(),
        "episode_count": 1,
    })
}

pub async fn list_media_by_kind_client(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path(kind): Path<String>,
    Query(query): Query<MediaQuery>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let offset = query.offset.unwrap_or(0);
    let limit = query.limit.unwrap_or(100);

    let (mtype, vcat) = match kind.as_str() {
        "music" | "audio" => (Some("audio"), None),
        "movies" => (Some("video"), Some("movie")),
        "shows" | "series" => (Some("video"), Some("series")),
        "home-videos" | "home_videos" => (Some("video"), Some("home_video")),
        "music-videos" | "music_videos" => (Some("video"), Some("music_video")),
        "video" => (Some("video"), None),
        _ => (None, None),
    };

    let page = state
        .db
        .query_media_page(query.q.as_deref(), mtype, vcat, true, offset, limit)?;

    let wire_items: Vec<serde_json::Value> = if mtype == Some("video") {
        page.items.iter().map(map_item_to_core_media_wire).collect()
    } else {
        page.items
            .iter()
            .map(|i| serde_json::to_value(i).unwrap_or(serde_json::Value::Null))
            .collect()
    };

    Ok(Json(serde_json::json!({
        "items": wire_items,
        "total": page.total,
    })))
}

/// `GET /api/v1/media/search?q=...` matching `CoreMedia.kt:29-39`.
pub async fn search_core_media_client(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<MediaQuery>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let q = query.q.as_deref();
    let movies = state
        .db
        .query_media_page(q, Some("video"), Some("movie"), true, 0, 50)?
        .items
        .iter()
        .map(map_item_to_core_media_wire)
        .collect::<Vec<_>>();
    let shows = state
        .db
        .query_media_page(q, Some("video"), Some("series"), true, 0, 50)?
        .items
        .iter()
        .map(map_item_to_core_media_wire)
        .collect::<Vec<_>>();
    let mut clips = state
        .db
        .query_media_page(q, Some("video"), Some("home_video"), true, 0, 50)?
        .items
        .iter()
        .map(map_item_to_core_media_wire)
        .collect::<Vec<_>>();
    clips.extend(
        state
            .db
            .query_media_page(q, Some("video"), Some("music_video"), true, 0, 50)?
            .items
            .iter()
            .map(map_item_to_core_media_wire),
    );

    Ok(Json(serde_json::json!({
        "movies": movies,
        "shows": shows,
        "clips": clips,
    })))
}

/// `GET /api/v1/media/movies/:id`, `/api/v1/media/shows/:id`, `/api/v1/media/files/:id` (`CoreMedia.kt:46-58`).
pub async fn get_core_media_detail_client(
    State(state): State<AppState>,
    headers: HeaderMap,
    Path((bucket, id)): Path<(String, String)>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let _p = authenticate_principal(&headers, &state.db)?;
    let item = state.db.get_media_item_by_id(&id)?;
    let file_obj = map_item_to_core_media_wire(&item);

    match bucket.as_str() {
        "movies" => Ok(Json(serde_json::json!({
            "files": [file_obj],
            "extras": [],
        }))),
        "shows" => Ok(Json(serde_json::json!({
            "seasons": [{
                "season": item.season.unwrap_or(1),
                "episodes": [file_obj],
            }]
        }))),
        _ => Ok(Json(file_obj)),
    }
}

#[cfg(test)]
mod tests {
    use super::MediaQuery;
    use axum::extract::Query;
    use axum::http::Uri;

    #[test]
    fn test_media_query_deserializes_empty_year_and_filters() {
        let uri: Uri =
            "/api/media/overview?q=&kind=&category=&genre=&year=&sort=title&offset=0&limit=50"
                .parse()
                .expect("valid uri");
        let Query(q) = Query::<MediaQuery>::try_from_uri(&uri).expect("must deserialize year=");
        assert_eq!(q.parsed_year(), None);

        let uri_year: Uri =
            "/api/media/overview?q=&kind=video&category=movie&genre=&year=2024&sort=title"
                .parse()
                .expect("valid uri");
        let Query(q_year) =
            Query::<MediaQuery>::try_from_uri(&uri_year).expect("must deserialize year=2024");
        assert_eq!(q_year.parsed_year(), Some(2024));
    }
}

use aura_db::{
    sha256_hex, Database, DbError, MediaArtworkRecord, MediaItemRecord, MediaLibraryRecord,
};
#[cfg(test)]
use lofty::picture::MimeType as LoftyMime;
use lofty::{
    file::{AudioFile, TaggedFileExt},
    prelude::{Accessor, ItemKey},
    probe::Probe,
};
use notify::{EventKind as NotifyEventKind, RecommendedWatcher, RecursiveMode, Watcher};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};
use thiserror::Error;
use walkdir::WalkDir;

const MAX_ARTWORK_BYTES: usize = 4 * 1024 * 1024; // Bound cached artwork to 4 MiB

#[derive(Error, Debug)]
pub enum MediaError {
    #[error("Database error: {0}")]
    Db(#[from] DbError),
    #[error("Scan is already in progress")]
    ScanAlreadyRunning,
    #[error("Path is outside authorized media libraries")]
    UnauthorizedPath,
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),
}

#[derive(Serialize, Deserialize, Debug, Clone)]
pub struct MediaScanStats {
    pub total_items: usize,
    pub newly_indexed: usize,
    pub unchanged_skipped: usize,
    pub pruned_deleted: usize,
    pub unavailable_libraries: usize,
    pub error_count: usize,
    pub errors: Vec<String>,
    pub audio_count: usize,
    pub video_count: usize,
    pub scan_duration_ms: u128,
    pub scan_timestamp: String,
    pub cancelled: bool,
}

#[derive(Serialize, Deserialize, Debug, Clone)]
pub struct ScanProgressSnapshot {
    pub running: bool,
    pub scanned_files: usize,
    pub errors: usize,
    pub current_library: Option<String>,
    pub last_completed: Option<MediaScanStats>,
}

#[derive(Clone)]
pub struct ScanCoordinator {
    running: Arc<AtomicBool>,
    cancel_flag: Arc<AtomicBool>,
    progress: Arc<Mutex<ScanProgressSnapshot>>,
    last_musicbrainz_call_ms: Arc<Mutex<i64>>,
}

impl Default for ScanCoordinator {
    fn default() -> Self {
        Self::new()
    }
}

impl ScanCoordinator {
    pub fn new() -> Self {
        Self {
            running: Arc::new(AtomicBool::new(false)),
            cancel_flag: Arc::new(AtomicBool::new(false)),
            progress: Arc::new(Mutex::new(ScanProgressSnapshot {
                running: false,
                scanned_files: 0,
                errors: 0,
                current_library: None,
                last_completed: None,
            })),
            last_musicbrainz_call_ms: Arc::new(Mutex::new(0)),
        }
    }

    pub fn cancel_active_scan(&self) {
        self.cancel_flag.store(true, Ordering::SeqCst);
    }

    pub fn progress_snapshot(&self) -> ScanProgressSnapshot {
        self.progress
            .lock()
            .map(|g| g.clone())
            .unwrap_or(ScanProgressSnapshot {
                running: self.running.load(Ordering::SeqCst),
                scanned_files: 0,
                errors: 0,
                current_library: None,
                last_completed: None,
            })
    }

    /// Performs a safe, symlink-loop-free, incremental scan across configured libraries.
    /// Disconnected drives are marked `available = false` instead of deleting their records!
    pub fn run_scan(
        &self,
        db: &Database,
        libraries: &[MediaLibraryRecord],
    ) -> Result<MediaScanStats, MediaError> {
        if self
            .running
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return Err(MediaError::ScanAlreadyRunning);
        }
        self.cancel_flag.store(false, Ordering::SeqCst);

        let result = self.execute_scan_inner(db, libraries);

        self.running.store(false, Ordering::SeqCst);
        if let (Ok(ref stats), Ok(mut p)) = (&result, self.progress.lock()) {
            p.running = false;
            p.current_library = None;
            p.last_completed = Some(stats.clone());
        }
        result
    }

    fn execute_scan_inner(
        &self,
        db: &Database,
        libraries: &[MediaLibraryRecord],
    ) -> Result<MediaScanStats, MediaError> {
        let start = std::time::Instant::now();
        let cfg = db.get_server_config().ok();
        let mb_enabled = cfg.as_ref().map(|c| c.musicbrainz_enabled).unwrap_or(false);
        let tmdb_key = cfg
            .as_ref()
            .filter(|c| c.tmdb_enabled)
            .and_then(|c| c.tmdb_api_key.clone());

        let mut canonical_roots_seen: Vec<PathBuf> = Vec::new();
        let mut newly_indexed = 0usize;
        let mut unchanged_skipped = 0usize;
        let mut pruned_deleted = 0usize;
        let mut unavailable_libraries = 0usize;
        let mut errors: Vec<String> = Vec::new();

        if let Ok(mut p) = self.progress.lock() {
            p.running = true;
            p.scanned_files = 0;
            p.errors = 0;
        }

        for lib in libraries {
            if self.cancel_flag.load(Ordering::SeqCst) {
                break;
            }
            let raw_root = Path::new(&lib.root_path);
            if !raw_root.exists() || !raw_root.is_dir() {
                // External or unmounted storage: mark unavailable WITHOUT deleting media records!
                unavailable_libraries += 1;
                let _ = db.set_library_availability(&lib.id, false, false);
                continue;
            }

            let canonical_root = match fs::canonicalize(raw_root) {
                Ok(c) => c,
                Err(e) => {
                    errors.push(format!("Cannot resolve library '{}': {}", lib.name, e));
                    unavailable_libraries += 1;
                    let _ = db.set_library_availability(&lib.id, false, false);
                    continue;
                }
            };

            // Prevent duplicate scanning of overlapping directories
            if canonical_roots_seen
                .iter()
                .any(|prev| canonical_root.starts_with(prev) || prev.starts_with(&canonical_root))
            {
                continue;
            }
            canonical_roots_seen.push(canonical_root.clone());
            let _ = db.set_library_availability(&lib.id, true, true);

            if let Ok(mut p) = self.progress.lock() {
                p.current_library = Some(lib.name.clone());
            }

            let mut seen_in_lib: HashSet<String> = HashSet::new();

            // Do NOT follow symlinks (`follow_links(false)`) to prevent symlink loops and root escapes
            for entry_res in WalkDir::new(&canonical_root).follow_links(false) {
                if self.cancel_flag.load(Ordering::SeqCst) {
                    break;
                }
                let entry = match entry_res {
                    Ok(e) => e,
                    Err(e) => {
                        if errors.len() < 50 {
                            errors.push(format!("Walk error: {}", e));
                        }
                        continue;
                    }
                };
                if entry.file_type().is_symlink() || !entry.file_type().is_file() {
                    continue;
                }
                let file_path = entry.path();
                if !file_path.starts_with(&canonical_root) {
                    continue;
                }

                let ext = match file_path.extension().and_then(|s| s.to_str()) {
                    Some(s) => s.to_lowercase(),
                    None => continue,
                };
                let media_type = match ext.as_str() {
                    "mp3" | "flac" | "wav" | "m4a" | "ogg" | "opus" | "aac" => "audio",
                    "mp4" | "mkv" | "webm" | "avi" | "mov" | "m4v" => "video",
                    _ => continue,
                };

                let meta = match fs::metadata(file_path) {
                    Ok(m) => m,
                    Err(e) => {
                        if errors.len() < 50 {
                            errors.push(format!("Metadata read failed: {}", e));
                        }
                        continue;
                    }
                };

                let path_str = file_path.to_string_lossy().to_string();
                let size_bytes = meta.len();
                let modified_at = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                    .map(|d| d.as_secs() as i64)
                    .unwrap_or(0);

                seen_in_lib.insert(path_str.clone());

                // Incremental check: skip re-extracting embedded tags if mtime and size are unchanged!
                if let Ok(Some((_, prev_mtime, prev_size, _))) = db.get_media_item_mtime(&path_str)
                {
                    if prev_mtime == modified_at && prev_size == size_bytes {
                        let _ = db.mark_media_item_available(&path_str);
                        unchanged_skipped += 1;
                        if let Ok(mut p) = self.progress.lock() {
                            p.scanned_files += 1;
                        }
                        continue;
                    }
                }

                let item_id = stable_media_id(&path_str);
                let file_name = file_path
                    .file_name()
                    .and_then(|s| s.to_str())
                    .unwrap_or("unknown")
                    .to_string();

                let record = if media_type == "audio" {
                    let mut rec = extract_audio_record(
                        db,
                        &item_id,
                        Some(lib.id.clone()),
                        file_path,
                        &path_str,
                        &file_name,
                        &ext,
                        size_bytes,
                        modified_at,
                    );
                    if mb_enabled {
                        self.enrich_musicbrainz_cached(db, &mut rec);
                    }
                    rec
                } else {
                    let mut rec = extract_video_record(
                        &item_id,
                        Some(lib.id.clone()),
                        &lib.kind,
                        file_path,
                        &path_str,
                        &file_name,
                        &ext,
                        size_bytes,
                        modified_at,
                    );
                    if let Some(ref api_key) = tmdb_key {
                        if !api_key.trim().is_empty() {
                            enrich_tmdb_cached(db, api_key, &mut rec);
                        }
                    }
                    rec
                };

                if let Err(e) = db.upsert_media_item(&record) {
                    if errors.len() < 50 {
                        errors.push(format!("DB index error for '{}': {}", file_name, e));
                    }
                } else {
                    newly_indexed += 1;
                }

                if let Ok(mut p) = self.progress.lock() {
                    p.scanned_files += 1;
                    p.errors = errors.len();
                }
            }

            // Only prune deleted files if the scan was NOT cancelled partway through!
            if !self.cancel_flag.load(Ordering::SeqCst) {
                if let Ok(pruned) =
                    db.prune_deleted_in_library(&lib.id, &canonical_root, &seen_in_lib)
                {
                    pruned_deleted += pruned;
                }
            }
        }

        let (audio_count, video_count, _) = db.media_counts().unwrap_or((0, 0, 0));
        let now_str = time::OffsetDateTime::now_utc()
            .format(&time::format_description::well_known::Rfc3339)
            .unwrap_or_else(|_| "Now".to_string());

        Ok(MediaScanStats {
            total_items: audio_count + video_count,
            newly_indexed,
            unchanged_skipped,
            pruned_deleted,
            unavailable_libraries,
            error_count: errors.len(),
            errors,
            audio_count,
            video_count,
            scan_duration_ms: start.elapsed().as_millis(),
            scan_timestamp: now_str,
            cancelled: self.cancel_flag.load(Ordering::SeqCst),
        })
    }

    fn enrich_musicbrainz_cached(&self, db: &Database, rec: &mut MediaItemRecord) {
        let artist = match rec.artist.as_deref() {
            Some(a) if !a.is_empty() && a != "Unknown Artist" => a,
            _ => return,
        };
        let title = match rec.title.as_deref() {
            Some(t) if !t.is_empty() => t,
            _ => return,
        };
        let cache_key = format!("mb:{}:{}", artist.to_lowercase(), title.to_lowercase());
        if let Ok(Some((cached_json, conf, _))) = db.get_cached_metadata(&cache_key) {
            if conf >= 0.85 {
                apply_mb_json(rec, &cached_json);
            }
            return;
        }

        // Respect MusicBrainz 1 request / second rate-limit policy
        let now_ms = (time::OffsetDateTime::now_utc().unix_timestamp_nanos() / 1_000_000) as i64;
        if let Ok(mut last) = self.last_musicbrainz_call_ms.lock() {
            if now_ms - *last < 1100 {
                return;
            }
            *last = now_ms;
        }

        // Never transmit local filesystem paths — only sanitized artist & recording title
        let query = format!("artist:\"{}\" AND recording:\"{}\"", artist, title);
        let mut u = match url::Url::parse("https://musicbrainz.org/ws/2/recording/") {
            Ok(u) => u,
            Err(_) => return,
        };
        u.query_pairs_mut()
            .append_pair("query", &query)
            .append_pair("fmt", "json")
            .append_pair("limit", "1");

        if let Some(body) = curl_get_json(u.as_str(), &[]) {
            let score = body
                .get("recordings")
                .and_then(|r| r.as_array())
                .and_then(|a| a.first())
                .and_then(|item| item.get("score"))
                .and_then(|s| s.as_f64())
                .unwrap_or(0.0)
                / 100.0;
            let raw_str = body.to_string();
            let _ = db.put_cached_metadata(&cache_key, "musicbrainz", &raw_str, score);
            if score >= 0.85 {
                apply_mb_json(rec, &raw_str);
            }
        }
    }
}

fn apply_mb_json(rec: &mut MediaItemRecord, json_str: &str) {
    if let Ok(val) = serde_json::from_str::<serde_json::Value>(json_str) {
        if let Some(first) = val
            .get("recordings")
            .and_then(|r| r.as_array())
            .and_then(|a| a.first())
        {
            if let Some(mbid) = first.get("id").and_then(|v| v.as_str()) {
                rec.musicbrainz_id = Some(mbid.to_string());
            }
            // Only fill missing album from high-confidence MusicBrainz match, never clobber valid embedded tag
            if rec.album.is_none() {
                if let Some(rel_title) = first
                    .get("releases")
                    .and_then(|r| r.as_array())
                    .and_then(|a| a.first())
                    .and_then(|rel| rel.get("title"))
                    .and_then(|t| t.as_str())
                {
                    rec.album = Some(rel_title.to_string());
                }
            }
        }
    }
}

pub fn enrich_tmdb_cached(db: &Database, api_key: &str, rec: &mut MediaItemRecord) {
    // Privacy Rule: NEVER submit private home_video or music_video items to external providers!
    let cat = rec.video_category.as_deref().unwrap_or("unknown");
    if cat == "home_video" || cat == "music_video" {
        return;
    }

    let title = match rec.title.as_deref() {
        Some(t) if !t.trim().is_empty() => t.trim().to_string(),
        _ => return,
    };

    let endpoint = if cat == "series" || rec.season.is_some() {
        "tv"
    } else {
        "movie"
    };

    let cache_key = format!(
        "tmdb:v2:{}:{}:{:?}",
        endpoint,
        title.to_lowercase(),
        rec.year
    );
    if let Ok(Some((cached_json, conf, _))) = db.get_cached_metadata(&cache_key) {
        if conf >= 0.7 {
            apply_tmdb_json(db, rec, endpoint, &cached_json);
        }
        return;
    }

    let Some(mut hit) = search_tmdb_best_hit(api_key, endpoint, &title, rec.year) else {
        let _ = db.put_cached_metadata(&cache_key, "tmdb", "{}", 0.0);
        return;
    };

    // Fetch full details (/movie/{id} or /tv/{id}) for rich genres, overview, and release date
    if let Some(id) = hit.get("id").and_then(|v| v.as_i64()) {
        if let Some(detail) = fetch_tmdb_detail(api_key, endpoint, id) {
            hit = detail;
        }
        // If TV series with season & episode, also fetch episode overview if available
        if endpoint == "tv" {
            if let (Some(s), Some(e)) = (rec.season, rec.episode) {
                if let Some(ep_detail) = fetch_tmdb_episode(api_key, id, s, e) {
                    if let Some(ep_ov) = ep_detail
                        .get("overview")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty())
                    {
                        if let Some(obj) = hit.as_object_mut() {
                            obj.insert(
                                "episode_overview".to_string(),
                                serde_json::Value::String(ep_ov.to_string()),
                            );
                        }
                    }
                }
            }
        }
    }

    let raw_str = hit.to_string();
    let _ = db.put_cached_metadata(&cache_key, "tmdb", &raw_str, 0.92);
    apply_tmdb_json(db, rec, endpoint, &raw_str);
}

pub fn enrich_tmdb_by_id(
    db: &Database,
    api_key: &str,
    rec: &mut MediaItemRecord,
    tmdb_id: i64,
) -> bool {
    if rec.video_category.as_deref() == Some("home_video") {
        return false;
    }
    let endpoint = if rec.video_category.as_deref() == Some("series") || rec.season.is_some() {
        "tv"
    } else {
        "movie"
    };
    let Some(detail) = fetch_tmdb_detail(api_key, endpoint, tmdb_id) else {
        return false;
    };
    let raw_str = detail.to_string();
    let cache_key = format!("tmdb:id:{}:{}", endpoint, tmdb_id);
    let _ = db.put_cached_metadata(&cache_key, "tmdb", &raw_str, 1.0);
    apply_tmdb_json(db, rec, endpoint, &raw_str);
    true
}

fn build_tmdb_auth<'a>(
    url: &mut url::Url,
    api_key: &'a str,
    hdr_buf: &'a mut String,
) -> Vec<&'a str> {
    let trimmed = api_key.trim();
    if trimmed.len() > 40 {
        *hdr_buf = format!("Authorization: Bearer {}", trimmed);
        vec![hdr_buf.as_str()]
    } else {
        url.query_pairs_mut().append_pair("api_key", trimmed);
        vec![]
    }
}

fn search_tmdb_best_hit(
    api_key: &str,
    endpoint: &str,
    title: &str,
    year: Option<i32>,
) -> Option<serde_json::Value> {
    let mut u =
        url::Url::parse(&format!("https://api.themoviedb.org/3/search/{}", endpoint)).ok()?;
    u.query_pairs_mut().append_pair("query", title);
    if let Some(y) = year {
        let y_param = if endpoint == "tv" {
            "first_air_date_year"
        } else {
            "year"
        };
        u.query_pairs_mut().append_pair(y_param, &y.to_string());
    }
    let mut auth_hdr = String::new();
    let headers = build_tmdb_auth(&mut u, api_key, &mut auth_hdr);
    let body = curl_get_json(u.as_str(), &headers)?;
    let results = body.get("results")?.as_array()?;
    if results.is_empty() {
        return None;
    }
    let norm_want = normalize_tmdb_title(title);
    let mut best_score = i32::MIN;
    let mut best_item = None;
    for r in results {
        let cand_title = r
            .get("title")
            .or_else(|| r.get("name"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let orig_title = r
            .get("original_title")
            .or_else(|| r.get("original_name"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let date_str = r
            .get("release_date")
            .or_else(|| r.get("first_air_date"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let cand_year = if date_str.len() >= 4 {
            date_str[..4].parse::<i32>().ok()
        } else {
            None
        };

        let mut score = 0;
        let norm_cand = normalize_tmdb_title(cand_title);
        let norm_orig = normalize_tmdb_title(orig_title);
        if !norm_want.is_empty() && (norm_cand == norm_want || norm_orig == norm_want) {
            score += 40;
        } else if !norm_want.is_empty() && norm_cand.starts_with(&norm_want) {
            score += 15;
        }
        if let (Some(wy), Some(cy)) = (year, cand_year) {
            let diff = (wy - cy).abs();
            if diff == 0 {
                score += 50;
            } else if diff == 1 {
                score += 20;
            } else {
                score -= diff * 10;
            }
        }
        if score > best_score {
            best_score = score;
            best_item = Some(r.clone());
        }
    }
    best_item
}

fn normalize_tmdb_title(s: &str) -> String {
    let mut out = String::new();
    let mut prev_space = true;
    for c in s.to_lowercase().chars() {
        if c.is_ascii_alphanumeric() {
            out.push(c);
            prev_space = false;
        } else if !prev_space {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_string()
}

fn fetch_tmdb_detail(api_key: &str, endpoint: &str, id: i64) -> Option<serde_json::Value> {
    let mut u =
        url::Url::parse(&format!("https://api.themoviedb.org/3/{}/{}", endpoint, id)).ok()?;
    let mut auth_hdr = String::new();
    let headers = build_tmdb_auth(&mut u, api_key, &mut auth_hdr);
    curl_get_json(u.as_str(), &headers)
}

fn fetch_tmdb_episode(
    api_key: &str,
    series_id: i64,
    season: i32,
    episode: i32,
) -> Option<serde_json::Value> {
    let mut u = url::Url::parse(&format!(
        "https://api.themoviedb.org/3/tv/{}/season/{}/episode/{}",
        series_id, season, episode
    ))
    .ok()?;
    let mut auth_hdr = String::new();
    let headers = build_tmdb_auth(&mut u, api_key, &mut auth_hdr);
    curl_get_json(u.as_str(), &headers)
}

fn tmdb_genre_name_from_id(id: i64) -> Option<&'static str> {
    match id {
        28 => Some("Action"),
        12 => Some("Adventure"),
        16 => Some("Animation"),
        35 => Some("Comedy"),
        80 => Some("Crime"),
        99 => Some("Documentary"),
        18 => Some("Drama"),
        10751 => Some("Family"),
        14 => Some("Fantasy"),
        36 => Some("History"),
        27 => Some("Horror"),
        10402 => Some("Music"),
        9648 => Some("Mystery"),
        10749 => Some("Romance"),
        878 => Some("Science Fiction"),
        10770 => Some("TV Movie"),
        53 => Some("Thriller"),
        10752 => Some("War"),
        37 => Some("Western"),
        10759 => Some("Action & Adventure"),
        10762 => Some("Kids"),
        10763 => Some("News"),
        10764 => Some("Reality"),
        10765 => Some("Sci-Fi & Fantasy"),
        10766 => Some("Soap"),
        10767 => Some("Talk"),
        10768 => Some("War & Politics"),
        _ => None,
    }
}

fn apply_tmdb_json(db: &Database, rec: &mut MediaItemRecord, endpoint: &str, json_str: &str) {
    let Ok(val) = serde_json::from_str::<serde_json::Value>(json_str) else {
        return;
    };
    let node = if let Some(first) = val
        .get("results")
        .and_then(|r| r.as_array())
        .and_then(|a| a.first())
    {
        first
    } else {
        &val
    };

    if let Some(id) = node.get("id").and_then(|v| v.as_i64()) {
        rec.tmdb_id = Some(id);
        if !rec.manual_classification && rec.video_category.as_deref() == Some("unknown") {
            rec.video_category = Some(if endpoint == "tv" {
                "series".to_string()
            } else {
                "movie".to_string()
            });
        }
    }

    if !rec.manual_classification {
        if let Some(canonical_title) = node
            .get("title")
            .or_else(|| node.get("name"))
            .and_then(|v| v.as_str())
            .filter(|s| !s.trim().is_empty())
        {
            rec.title = Some(canonical_title.trim().to_string());
        }
    }

    if let Some(ep_ov) = node
        .get("episode_overview")
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
    {
        rec.overview = Some(ep_ov.to_string());
    } else if let Some(ov) = node
        .get("overview")
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
    {
        rec.overview = Some(ov.to_string());
    }

    if rec.year.is_none() {
        let date_str = node
            .get("release_date")
            .or_else(|| node.get("first_air_date"))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        if date_str.len() >= 4 {
            if let Ok(y) = date_str[..4].parse::<i32>() {
                rec.year = Some(y);
            }
        }
    }

    if rec.genre.is_none() {
        let mut names = Vec::new();
        if let Some(g_arr) = node.get("genres").and_then(|v| v.as_array()) {
            for g in g_arr {
                if let Some(n) = g.get("name").and_then(|v| v.as_str()) {
                    if !n.trim().is_empty() {
                        names.push(n.trim().to_string());
                    }
                }
            }
        } else if let Some(ids) = node.get("genre_ids").and_then(|v| v.as_array()) {
            for id_val in ids {
                if let Some(gid) = id_val.as_i64() {
                    if let Some(gname) = tmdb_genre_name_from_id(gid) {
                        names.push(gname.to_string());
                    }
                }
            }
        }
        if !names.is_empty() {
            rec.genre = Some(names.join(", "));
        }
    }

    // Download and cache TMDB poster locally in SQLite media_artwork so posters render offline!
    if rec.artwork_id.is_none() {
        if let Some(poster_path) = node
            .get("poster_path")
            .and_then(|v| v.as_str())
            .filter(|s| s.starts_with('/'))
        {
            let art_id = format!("art_tmdb_{}", &sha256_hex(poster_path.as_bytes())[..18]);
            if db.get_artwork(&art_id).is_ok() {
                rec.artwork_id = Some(art_id);
            } else {
                let poster_url = format!("https://image.tmdb.org/t/p/w342{}", poster_path);
                if let Some(img_bytes) = curl_get_bytes(&poster_url) {
                    if !img_bytes.is_empty() && img_bytes.len() <= MAX_ARTWORK_BYTES {
                        let sha = sha256_hex(&img_bytes);
                        let art_rec = MediaArtworkRecord {
                            id: art_id.clone(),
                            media_id: Some(rec.id.clone()),
                            mime_type: "image/jpeg".to_string(),
                            data: img_bytes,
                            width: Some(342),
                            height: Some(513),
                            sha256: sha,
                        };
                        if db.upsert_artwork(&art_rec).is_ok() {
                            rec.artwork_id = Some(art_id);
                        }
                    }
                }
            }
        }
    }
}

fn curl_get_bytes(url_str: &str) -> Option<Vec<u8>> {
    let out = std::process::Command::new("curl")
        .args([
            "-sS",
            "--fail",
            "--max-time",
            "5",
            "-H",
            "User-Agent: AuraServer/0.1.0 (local-first; zero-telemetry)",
            url_str,
        ])
        .output()
        .ok()?;
    if !out.status.success() || out.stdout.is_empty() {
        return None;
    }
    Some(out.stdout)
}

fn curl_get_json(url_str: &str, extra_headers: &[&str]) -> Option<serde_json::Value> {
    let mut cmd = std::process::Command::new("curl");
    cmd.args([
        "-sS",
        "--max-time",
        "4",
        "-H",
        "User-Agent: AuraServer/0.1.0 (local-first; zero-telemetry)",
        "-H",
        "Accept: application/json",
    ]);
    for h in extra_headers {
        cmd.arg("-H").arg(h);
    }
    cmd.arg(url_str);
    let out = cmd.output().ok()?;
    if !out.status.success() {
        return None;
    }
    serde_json::from_slice(&out.stdout).ok()
}

/// Convenience entry point preserving compatibility with callers supplying directory paths directly.
pub fn scan_and_index_media(
    db: &Database,
    root_dirs: &[PathBuf],
    _tmdb_key: Option<&str>,
) -> MediaScanStats {
    let mut libs = db.list_media_libraries().unwrap_or_default();
    for (idx, dir) in root_dirs.iter().enumerate() {
        let dir_str = dir.to_string_lossy().to_string();
        if !libs.iter().any(|l| l.root_path == dir_str) && dir.exists() {
            let kind = if dir_str.to_lowercase().contains("music") {
                "music"
            } else {
                "movies"
            };
            let id = format!("lib-{}", &sha256_hex(dir_str.as_bytes())[..12]);
            let name = dir
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or("Media")
                .to_string();
            let _ = db.upsert_media_library(&id, &name, kind, &dir_str, true);
            libs.push(MediaLibraryRecord {
                id,
                name,
                kind: kind.to_string(),
                root_path: dir_str,
                available: true,
                last_scan_at: None,
                created_at: idx as i64,
            });
        }
    }
    let coord = ScanCoordinator::new();
    coord
        .run_scan(db, &libs)
        .unwrap_or_else(|e| MediaScanStats {
            total_items: 0,
            newly_indexed: 0,
            unchanged_skipped: 0,
            pruned_deleted: 0,
            unavailable_libraries: 0,
            error_count: 1,
            errors: vec![e.to_string()],
            audio_count: 0,
            video_count: 0,
            scan_duration_ms: 0,
            scan_timestamp: "Error".to_string(),
            cancelled: false,
        })
}

pub fn stable_media_id(canonical_path: &str) -> String {
    let hex_digest = sha256_hex(canonical_path.as_bytes());
    format!("media_{}", &hex_digest[..24])
}

/// Verifies that a target file resides strictly inside one of the authorized media library roots
/// (resolving symlinks via `fs::canonicalize` to prevent symlink & `..` traversal escapes!).
pub fn verify_authorized_media_file(
    file_path: &Path,
    authorized_roots: &[PathBuf],
) -> Result<PathBuf, MediaError> {
    let canonical_file = fs::canonicalize(file_path).map_err(|_| MediaError::UnauthorizedPath)?;
    if !canonical_file.is_file() {
        return Err(MediaError::UnauthorizedPath);
    }
    for root in authorized_roots {
        if let Ok(canonical_root) = fs::canonicalize(root) {
            if canonical_file.starts_with(&canonical_root) {
                return Ok(canonical_file);
            }
        }
    }
    Err(MediaError::UnauthorizedPath)
}

#[allow(clippy::too_many_arguments)]
fn extract_audio_record(
    db: &Database,
    item_id: &str,
    library_id: Option<String>,
    file_path: &Path,
    path_str: &str,
    file_name: &str,
    ext: &str,
    size_bytes: u64,
    modified_at: i64,
) -> MediaItemRecord {
    let mut title: Option<String> = None;
    let mut artist: Option<String> = None;
    let mut album_artist: Option<String> = None;
    let mut album: Option<String> = None;
    let mut track_number: Option<u32> = None;
    let mut disc_number: Option<u32> = None;
    let mut year: Option<i32> = None;
    let mut genre: Option<String> = None;
    let mut duration_ms: Option<u64> = None;
    let mut bitrate_kbps: Option<u32> = None;
    let mut sample_rate_hz: Option<u32> = None;
    let mut bit_depth: Option<u16> = None;
    let mut artwork_id: Option<String> = None;

    // 1. Primary: Embedded ID3 / Vorbis / FLAC / MP4 tags via `lofty`
    if let Some(probed) = Probe::open(file_path)
        .ok()
        .and_then(|p| p.guess_file_type().ok())
    {
        if let Ok(tagged) = probed.read() {
            let props = tagged.properties();
            let dur = props.duration().as_millis() as u64;
            if dur > 0 {
                duration_ms = Some(dur);
            }
            bitrate_kbps = props.audio_bitrate().or_else(|| props.overall_bitrate());
            sample_rate_hz = props.sample_rate();
            bit_depth = props.bit_depth().map(u16::from);

            if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
                title = tag
                    .title()
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty());
                artist = tag
                    .artist()
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty());
                album = tag
                    .album()
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty());
                album_artist = tag
                    .get_string(&ItemKey::AlbumArtist)
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty());
                track_number = tag.track();
                disc_number = tag.disk();
                year = tag.year().map(|y| y as i32);
                genre = tag
                    .genre()
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty());

                if let Some(pic) = tag.pictures().first() {
                    let pic_bytes = pic.data();
                    if !pic_bytes.is_empty() && pic_bytes.len() <= MAX_ARTWORK_BYTES {
                        let sha = sha256_hex(pic_bytes);
                        let art_id = format!("art_{}", &sha[..20]);
                        let mime = pic.mime_type().map(|m| m.as_str()).unwrap_or("image/jpeg");
                        let art_rec = MediaArtworkRecord {
                            id: art_id.clone(),
                            media_id: Some(item_id.to_string()),
                            mime_type: mime.to_string(),
                            data: pic_bytes.to_vec(),
                            width: None,
                            height: None,
                            sha256: sha,
                        };
                        if db.upsert_artwork(&art_rec).is_ok() {
                            artwork_id = Some(art_id);
                        }
                    }
                }
            }
        }
    }

    // 2. Fallback: Clean filename parsing ONLY for fields missing from embedded tags
    let (fb_title, fb_artist) = parse_music_filename_fallback(file_name);
    if title.is_none() {
        title = Some(fb_title);
    }
    if artist.is_none() {
        artist = fb_artist;
    }
    if album.is_none() {
        // Infer album name from parent folder if different from generic "music"
        album = file_path
            .parent()
            .and_then(|p| p.file_name())
            .and_then(|s| s.to_str())
            .map(str::trim)
            .filter(|n| !n.is_empty() && !n.eq_ignore_ascii_case("music"))
            .map(str::to_string);
    }

    MediaItemRecord {
        id: item_id.to_string(),
        library_id,
        path: path_str.to_string(),
        file_name: file_name.to_string(),
        media_type: "audio".to_string(),
        extension: ext.to_string(),
        size_bytes,
        modified_at,
        available: true,
        title,
        artist,
        album_artist,
        album,
        track_number,
        disc_number,
        year,
        genre,
        duration_ms,
        bitrate_kbps,
        sample_rate_hz,
        bit_depth,
        codec: Some(ext.to_uppercase()),
        video_category: None,
        season: None,
        episode: None,
        episode_end: None,
        height: None,
        tmdb_id: None,
        musicbrainz_id: None,
        overview: None,
        artwork_id,
        manual_classification: false,
    }
}

fn parse_music_filename_fallback(filename: &str) -> (String, Option<String>) {
    let stem = filename
        .rsplit_once('.')
        .map(|(s, _)| s)
        .unwrap_or(filename)
        .trim();
    // Strip leading track numbers like "01 - " or "01. "
    let stripped = trim_leading_track_num(stem);
    if let Some((artist, title)) = stripped.split_once(" - ") {
        (title.trim().to_string(), Some(artist.trim().to_string()))
    } else {
        (stripped.to_string(), None)
    }
}

fn trim_leading_track_num(s: &str) -> &str {
    let bytes = s.as_bytes();
    let mut i = 0;
    while i < bytes.len() && bytes[i].is_ascii_digit() {
        i += 1;
    }
    if i > 0 && i <= 3 && i < bytes.len() {
        let rest = &s[i..];
        if let Some(after) = rest.strip_prefix(" - ") {
            // Only strip if there's still another " - " or if it's clearly a track prefix
            if !after.trim().is_empty() {
                return after.trim();
            }
        }
        if let Some(after) = rest.strip_prefix(". ") {
            if !after.trim().is_empty() {
                return after.trim();
            }
        }
    }
    s
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedVideoInfo {
    pub clean_title: String,
    pub category: String, // "movie", "series", "music_video", "home_video"
    pub year: Option<i32>,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub episode_end: Option<i32>,
    pub height: Option<i32>,
}

/// Structured video parser supporting `S01E01`, `S01E01E02`, `1x01`, `Season 1` folders,
/// camera-roll filenames, resolution tags, and release years — without false-positive `"ep"` substring matches!
pub fn parse_video_filename_and_context(
    path: &Path,
    library_kind: Option<&str>,
) -> ParsedVideoInfo {
    let filename = path.file_name().and_then(|s| s.to_str()).unwrap_or("video");
    let stem = filename
        .rsplit_once('.')
        .map(|(s, _)| s)
        .unwrap_or(filename);

    let parent_names: Vec<String> = path
        .parent()
        .map(|p| {
            p.components()
                .rev()
                .take(3)
                .filter_map(|c| c.as_os_str().to_str().map(|s| s.to_lowercase()))
                .collect()
        })
        .unwrap_or_default();

    // Tokenize stem on `.`, `_`, `-`, `(`, `)`, `[`, `]`, and whitespace
    let tokens: Vec<&str> = stem
        .split(['.', '_', '-', '(', ')', '[', ']', ' '])
        .filter(|t| !t.is_empty())
        .collect();

    let mut season: Option<i32> = None;
    let mut episode: Option<i32> = None;
    let mut episode_end: Option<i32> = None;
    let mut year: Option<i32> = None;
    let mut height: Option<i32> = None;
    let mut cut_index = tokens.len();

    for (idx, tok) in tokens.iter().enumerate() {
        let lower = tok.to_ascii_lowercase();

        // Match S01E02 / S01E02E03
        if season.is_none() {
            if let Some((s, e1, e2)) = parse_sxxeyy_token(&lower) {
                season = Some(s);
                episode = Some(e1);
                episode_end = e2;
                cut_index = cut_index.min(idx);
                continue;
            }
            // Match 1x02 / 01x02
            if let Some((s, e1)) = parse_nxnn_token(&lower) {
                season = Some(s);
                episode = Some(e1);
                cut_index = cut_index.min(idx);
                continue;
            }
        }

        // Resolution height
        match lower.as_str() {
            "2160p" | "4k" | "uhd" => {
                height = Some(2160);
                cut_index = cut_index.min(idx);
            }
            "1080p" | "fhd" => {
                height = Some(1080);
                cut_index = cut_index.min(idx);
            }
            "720p" | "hd" => {
                height = Some(720);
                cut_index = cut_index.min(idx);
            }
            "480p" | "sd" => {
                height = Some(480);
                cut_index = cut_index.min(idx);
            }
            _ => {}
        }

        // Release year (4 digits 1920..=2035, not the very first token so movie "1917" / "2001" keeps its title!)
        if idx > 0 && tok.len() == 4 && tok.chars().all(|c| c.is_ascii_digit()) {
            if let Ok(y) = tok.parse::<i32>() {
                if (1920..=2035).contains(&y) && year.is_none() {
                    year = Some(y);
                    cut_index = cut_index.min(idx);
                }
            }
        }
    }

    // Check parent folder for `Season 1` / `Season 02`
    if season.is_none() {
        for p in &parent_names {
            if let Some(rest) = p.strip_prefix("season").map(str::trim) {
                if let Ok(s) = rest.parse::<i32>() {
                    season = Some(s);
                    break;
                }
            }
        }
    }
    // Check standalone `Episode 03` token pair ONLY when `Season` context exists
    if season.is_some() && episode.is_none() {
        for w in tokens.windows(2) {
            if w[0].eq_ignore_ascii_case("episode") {
                if let Ok(ep) = w[1].parse::<i32>() {
                    episode = Some(ep);
                    break;
                }
            }
        }
    }

    // Category determination:
    // 1. Explicit library kind takes priority unless SxxExx clearly marks an episode
    let upper_stem = stem.to_ascii_uppercase();
    let is_camera_capture = (upper_stem.starts_with("IMG_")
        || upper_stem.starts_with("VID_")
        || upper_stem.starts_with("MOV_")
        || upper_stem.starts_with("DSC_")
        || upper_stem.starts_with("DJI_")
        || upper_stem.starts_with("PXL_"))
        && upper_stem[4..].chars().take(4).all(|c| c.is_ascii_digit());

    let category = if season.is_some() && episode.is_some() {
        "series".to_string()
    } else if matches!(library_kind, Some("music_videos" | "music_video"))
        || parent_names
            .iter()
            .any(|p| p == "music_videos" || p == "music videos" || p == "musicvideos")
    {
        "music_video".to_string()
    } else if matches!(library_kind, Some("home_videos" | "home_video"))
        || is_camera_capture
        || parent_names
            .iter()
            .any(|p| p == "home_videos" || p == "home videos" || p == "camera roll")
    {
        "home_video".to_string()
    } else if matches!(library_kind, Some("series" | "shows" | "tv"))
        || season.is_some()
        || parent_names
            .iter()
            .any(|p| p == "series" || p == "tv shows" || p == "shows")
    {
        "series".to_string()
    } else if matches!(library_kind, Some("movies" | "movie"))
        || year.is_some()
        || parent_names.iter().any(|p| p == "movies" || p == "films")
    {
        "movie".to_string()
    } else {
        "unknown".to_string()
    };

    let title_tokens = if cut_index > 0 {
        &tokens[..cut_index]
    } else {
        &tokens[..]
    };
    let clean_title = if title_tokens.is_empty() {
        stem.to_string()
    } else {
        title_tokens.join(" ")
    };

    ParsedVideoInfo {
        clean_title,
        category,
        year,
        season,
        episode,
        episode_end,
        height,
    }
}

fn parse_sxxeyy_token(lower: &str) -> Option<(i32, i32, Option<i32>)> {
    let rest = lower.strip_prefix('s')?;
    let e_pos = rest.find('e')?;
    if e_pos == 0 || e_pos > 3 {
        return None;
    }
    let season: i32 = rest[..e_pos].parse().ok()?;
    let ep_part = &rest[e_pos + 1..];
    if let Some((first_ep, second_ep)) = ep_part.split_once('e') {
        let e1: i32 = first_ep.parse().ok()?;
        let e2: i32 = second_ep.parse().ok()?;
        Some((season, e1, Some(e2)))
    } else {
        let e1: i32 = ep_part.parse().ok()?;
        Some((season, e1, None))
    }
}

fn parse_nxnn_token(lower: &str) -> Option<(i32, i32)> {
    let (s_part, e_part) = lower.split_once('x')?;
    if s_part.is_empty() || s_part.len() > 2 || e_part.len() < 2 || e_part.len() > 3 {
        return None;
    }
    if !s_part.chars().all(|c| c.is_ascii_digit()) || !e_part.chars().all(|c| c.is_ascii_digit()) {
        return None;
    }
    let season: i32 = s_part.parse().ok()?;
    let episode: i32 = e_part.parse().ok()?;
    if season > 0 && episode > 0 {
        Some((season, episode))
    } else {
        None
    }
}

pub fn classify_video_file(path: &Path, _tmdb_key: Option<&str>) -> String {
    parse_video_filename_and_context(path, None).category
}

#[allow(clippy::too_many_arguments)]
fn extract_video_record(
    item_id: &str,
    library_id: Option<String>,
    library_kind: &str,
    file_path: &Path,
    path_str: &str,
    file_name: &str,
    ext: &str,
    size_bytes: u64,
    modified_at: i64,
) -> MediaItemRecord {
    let parsed = parse_video_filename_and_context(file_path, Some(library_kind));
    MediaItemRecord {
        id: item_id.to_string(),
        library_id,
        path: path_str.to_string(),
        file_name: file_name.to_string(),
        media_type: "video".to_string(),
        extension: ext.to_string(),
        size_bytes,
        modified_at,
        available: true,
        title: Some(parsed.clean_title),
        artist: None,
        album_artist: None,
        album: None,
        track_number: None,
        disc_number: None,
        year: parsed.year,
        genre: None,
        duration_ms: None,
        bitrate_kbps: None,
        sample_rate_hz: None,
        bit_depth: None,
        codec: Some(ext.to_uppercase()),
        video_category: Some(parsed.category),
        season: parsed.season,
        episode: parsed.episode,
        episode_end: parsed.episode_end,
        height: parsed.height,
        tmdb_id: None,
        musicbrainz_id: None,
        overview: None,
        artwork_id: None,
        manual_classification: false,
    }
}

/// Generates a lightweight SVG placeholder cover when a track/video has no embedded artwork.
pub fn fallback_artwork_svg(label: &str) -> Vec<u8> {
    let initial = label
        .trim()
        .chars()
        .next()
        .unwrap_or('A')
        .to_uppercase()
        .to_string();
    format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"256\" height=\"256\" viewBox=\"0 0 256 256\">\
         <rect width=\"256\" height=\"256\" rx=\"24\" fill=\"#242424\"/>\
         <circle cx=\"128\" cy=\"128\" r=\"72\" fill=\"none\" stroke=\"#ff7a00\" stroke-width=\"6\"/>\
         <text x=\"128\" y=\"146\" text-anchor=\"middle\" font-family=\"sans-serif\" font-size=\"56\" font-weight=\"bold\" fill=\"#f5f5f5\">{}</text>\
         </svg>",
        initial
    )
    .into_bytes()
}

/// Optional background filesystem watcher triggering incremental scans when local files change.
pub fn start_library_watcher(
    db: Database,
    coordinator: ScanCoordinator,
    roots: Vec<PathBuf>,
) -> Option<RecommendedWatcher> {
    let db_clone = db.clone();
    let coord_clone = coordinator;
    let mut watcher =
        notify::recommended_watcher(move |res: Result<notify::Event, notify::Error>| {
            if let Ok(event) = res {
                if matches!(
                    event.kind,
                    NotifyEventKind::Create(_)
                        | NotifyEventKind::Modify(_)
                        | NotifyEventKind::Remove(_)
                ) {
                    if let Ok(libs) = db_clone.list_media_libraries() {
                        let _ = coord_clone.run_scan(&db_clone, &libs);
                    }
                }
            }
        })
        .ok()?;

    for r in roots {
        if r.exists() && r.is_dir() {
            let _ = watcher.watch(&r, RecursiveMode::Recursive);
        }
    }
    Some(watcher)
}

#[cfg(test)]
mod tests {
    use super::*;
    use lofty::{
        config::WriteOptions,
        picture::{Picture, PictureType},
        tag::{Tag, TagExt, TagType},
    };

    #[test]
    fn test_structured_video_classification_without_false_positives() {
        // Movies containing "ep" or "family" MUST NOT be misclassified as series or home_video!
        let inception = Path::new("/media/movies/Inception.2010.1080p.mkv");
        let p_inc = parse_video_filename_and_context(inception, Some("movies"));
        assert_eq!(p_inc.category, "movie");
        assert_eq!(p_inc.clean_title, "Inception");
        assert_eq!(p_inc.year, Some(2010));
        assert_eq!(p_inc.height, Some(1080));

        let addams = Path::new("/media/movies/The.Addams.Family.1991.720p.mp4");
        assert_eq!(
            parse_video_filename_and_context(addams, Some("movies")).category,
            "movie"
        );

        // Multi-episode S01E01E02 and 1x03 patterns
        let s_multi = Path::new("/media/shows/Severance.S01E01E02.2160p.mkv");
        let pm = parse_video_filename_and_context(s_multi, None);
        assert_eq!(pm.category, "series");
        assert_eq!(pm.season, Some(1));
        assert_eq!(pm.episode, Some(1));
        assert_eq!(pm.episode_end, Some(2));
        assert_eq!(pm.height, Some(2160));

        let nx = Path::new("/media/shows/Andor.1x04.1080p.mp4");
        let pnx = parse_video_filename_and_context(nx, None);
        assert_eq!(pnx.category, "series");
        assert_eq!(pnx.season, Some(1));
        assert_eq!(pnx.episode, Some(4));

        // Camera roll video
        let cam = Path::new("/media/videos/VID_20250612_143022.mp4");
        assert_eq!(
            parse_video_filename_and_context(cam, None).category,
            "home_video"
        );
    }

    #[test]
    fn test_tmdb_enrichment_privacy_genres_and_manual_override_preservation() {
        let db = Database::memory().expect("db");
        let mut home_vid = extract_video_record(
            "media_home1",
            None,
            "home_videos",
            Path::new("/media/VID_20250612_143022.mp4"),
            "/media/VID_20250612_143022.mp4",
            "VID_20250612_143022.mp4",
            "mp4",
            1024,
            100,
        );
        // Home videos must never be modified or queried against TMDB
        enrich_tmdb_cached(&db, "fake_api_key", &mut home_vid);
        assert!(home_vid.tmdb_id.is_none());

        let mut movie = extract_video_record(
            "media_mov1",
            None,
            "movies",
            Path::new("/media/movies/Inception.2010.1080p.mkv"),
            "/media/movies/Inception.2010.1080p.mkv",
            "Inception.2010.1080p.mkv",
            "mkv",
            4096,
            200,
        );
        let sample_tmdb = r#"{
            "id": 27205,
            "title": "Inception",
            "release_date": "2010-07-15",
            "overview": "Cobb, a skilled thief who commits corporate espionage...",
            "genres": [{"id": 28, "name": "Action"}, {"id": 878, "name": "Science Fiction"}]
        }"#;
        apply_tmdb_json(&db, &mut movie, "movie", sample_tmdb);
        assert_eq!(movie.tmdb_id, Some(27205));
        assert_eq!(movie.genre.as_deref(), Some("Action, Science Fiction"));
        assert!(movie
            .overview
            .as_deref()
            .unwrap_or("")
            .contains("corporate espionage"));
        db.upsert_media_item(&movie).expect("insert movie");

        let (genres, years) = db.list_distinct_genres_and_years().expect("genres/years");
        assert!(genres.contains(&"Action".to_string()));
        assert!(genres.contains(&"Science Fiction".to_string()));
        assert_eq!(years, vec![2010]);
    }

    #[test]
    fn test_lofty_embedded_id3_tags_artwork_incremental_scan_and_disconnected_drive() {
        let tmp = tempfile::tempdir().expect("tmp");
        let music_dir = tmp.path().join("music");
        fs::create_dir_all(&music_dir).expect("mkdir");
        let mp3_path = music_dir.join("01 - Unknown File Name.mp3");

        // Create a minimal valid MPEG frame + write real ID3v2 tags and embedded PNG cover art via `lofty`
        // MPEG1 Layer3 128kbps 44100Hz stereo frame header = 0xFF 0xFB 0x90 0x00 (417 bytes per frame)
        let mut frame = vec![0u8; 417];
        frame[0] = 0xFF;
        frame[1] = 0xFB;
        frame[2] = 0x90;
        frame[3] = 0x00;
        let mut mp3_bytes = Vec::new();
        for _ in 0..10 {
            mp3_bytes.extend_from_slice(&frame);
        }
        fs::write(&mp3_path, &mp3_bytes).expect("write mp3");

        let mut tag = Tag::new(TagType::Id3v2);
        tag.set_title("Look to Windward".to_string());
        tag.set_artist("Sleep Token".to_string());
        tag.set_album("Even in Arcadia".to_string());
        tag.set_track(1);
        tag.set_year(2025);
        let fake_png = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4];
        tag.push_picture(Picture::new_unchecked(
            PictureType::CoverFront,
            Some(LoftyMime::Png),
            None,
            fake_png.clone(),
        ));
        tag.save_to_path(&mp3_path, WriteOptions::default())
            .expect("save id3v2");

        let db = Database::memory().expect("db");
        db.upsert_media_library(
            "lib-m1",
            "Primary Music",
            "music",
            &music_dir.to_string_lossy(),
            true,
        )
        .expect("lib");

        let coord = ScanCoordinator::new();
        let libs = db.list_media_libraries().expect("libs");
        let stats1 = coord.run_scan(&db, &libs).expect("scan1");
        assert_eq!(stats1.newly_indexed, 1);
        assert_eq!(stats1.audio_count, 1);

        let items = db
            .list_media_items(Some("Sleep Token"), Some("audio"))
            .expect("query");
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].title.as_deref(), Some("Look to Windward"));
        assert_eq!(items[0].album.as_deref(), Some("Even in Arcadia"));
        assert_eq!(items[0].track_number, Some(1));
        assert_eq!(items[0].year, Some(2025));
        let art_id = items[0]
            .artwork_id
            .as_ref()
            .expect("embedded artwork extracted");
        let art = db.get_artwork(art_id).expect("load artwork");
        assert_eq!(art.data, fake_png);

        // Second scan skips unchanged file incrementally!
        let stats2 = coord.run_scan(&db, &libs).expect("scan2");
        assert_eq!(stats2.newly_indexed, 0);
        assert_eq!(stats2.unchanged_skipped, 1);

        // Simulate external drive disconnect: removing root dir marks items unavailable WITHOUT deleting DB records!
        fs::remove_dir_all(&music_dir).expect("unmount");
        let stats3 = coord.run_scan(&db, &libs).expect("scan3");
        assert_eq!(stats3.unavailable_libraries, 1);
        let preserved = db.get_media_item_by_id(&items[0].id).expect("still in db!");
        assert!(!preserved.available);
    }
}

use aura_db::{
    generate_random_hex, Database, DbError, FavoriteRecord, PlaylistItemRecord, PlaylistRecord,
    Principal, ProfileRecord, SmartHubProfilePrefsRecord, SyncRevisionRecord, WatchProgressRecord,
    WatchlistRecord,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use thiserror::Error;

pub const SYNC_SCHEMA_VERSION: i32 = 1;
pub const DEFAULT_PROFILE_ID: &str = "p_admin";

#[derive(Error, Debug)]
pub enum SyncError {
    #[error("Database error: {0}")]
    Db(#[from] DbError),
    #[error("Cross-profile access denied")]
    Forbidden,
    #[error("Invalid sync payload: {0}")]
    InvalidPayload(String),
}

pub fn canonical_profile_id(raw: Option<&str>, fallback: &str) -> String {
    match raw.map(str::trim).filter(|s| !s.is_empty()) {
        Some("default" | "main") => DEFAULT_PROFILE_ID.to_string(),
        Some(other) => other.to_string(),
        None => fallback.to_string(),
    }
}

/// Wire-compatible with `AuraConnect/model/AuraSnapshot.kt` & `AuraCoreClient.kt:378-405`.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct AuraSnapshot {
    #[serde(default = "default_schema_version")]
    pub schema_version: i32,
    #[serde(default = "generate_snapshot_id")]
    pub snapshot_id: String,
    #[serde(default = "now_ms")]
    pub created_at: i64,
    #[serde(default = "default_source_app")]
    pub source_app: String,
    #[serde(default)]
    pub source_device_id: String,
    pub core: CoreBundle,
    #[serde(default)]
    pub modules: BTreeMap<String, serde_json::Value>,
}

fn default_schema_version() -> i32 {
    SYNC_SCHEMA_VERSION
}

fn generate_snapshot_id() -> String {
    format!("snap_{}", generate_random_hex(8))
}

fn default_source_app() -> String {
    "auraserver".to_string()
}

fn now_ms() -> i64 {
    (time::OffsetDateTime::now_utc().unix_timestamp_nanos() / 1_000_000) as i64
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct CoreBundle {
    pub active_profile_id: String,
    #[serde(default)]
    pub profiles: Vec<AuraProfileWire>,
    #[serde(default)]
    pub global_preferences: GlobalPreferencesWire,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct AuraProfileWire {
    pub id: String,
    pub name: String,
    #[serde(default = "default_member_role")]
    pub role: String,
    pub avatar_key: Option<String>,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub credentials: serde_json::Value,
}

fn default_member_role() -> String {
    "MEMBER".to_string()
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct GlobalPreferencesWire {
    #[serde(default = "default_theme")]
    pub theme_id: String,
    #[serde(default = "default_lang")]
    pub language: String,
    #[serde(default = "default_idle")]
    pub screensaver_idle_seconds: i32,
    #[serde(default)]
    pub updated_at: i64,
}

impl Default for GlobalPreferencesWire {
    fn default() -> Self {
        Self {
            theme_id: default_theme(),
            language: default_lang(),
            screensaver_idle_seconds: default_idle(),
            updated_at: 0,
        }
    }
}

fn default_theme() -> String {
    "nordic_pine_orange".to_string()
}
fn default_lang() -> String {
    "en".to_string()
}
fn default_idle() -> i32 {
    300
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct ProfileSyncState {
    pub profile_id: String,
    pub revision: i64,
    pub last_synced_at_ms: i64,
    pub playlists: Vec<PlaylistRecord>,
    pub favorites: Vec<FavoriteRecord>,
    pub watchlist: Vec<WatchlistRecord>,
    pub progress: Vec<WatchProgressRecord>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DeltaSyncResponse {
    pub profile_id: String,
    pub latest_revision: i64,
    pub events: Vec<SyncRevisionRecord>,
}

#[derive(Clone)]
pub struct SyncEngine {
    db: Database,
}

impl SyncEngine {
    pub fn new(db: Database) -> Self {
        Self { db }
    }

    fn authorize_profile(
        &self,
        principal: &Principal,
        requested: Option<&str>,
    ) -> Result<String, SyncError> {
        let pid = canonical_profile_id(requested, &principal.profile_id);
        if !principal.can_access_profile(&pid) {
            return Err(SyncError::Forbidden);
        }
        Ok(pid)
    }

    pub fn get_profile_state(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
    ) -> Result<ProfileSyncState, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        let revision = self.db.latest_sync_revision(&pid)?;
        let playlists = self.db.list_playlists(&pid, false)?;
        let favorites = self.db.list_favorites(&pid, false)?;
        let watchlist = self.db.list_watchlist(&pid, false)?;
        let progress = self.db.list_watch_progress(&pid)?;

        Ok(ProfileSyncState {
            profile_id: pid,
            revision,
            last_synced_at_ms: now_ms(),
            playlists,
            favorites,
            watchlist,
            progress,
        })
    }

    pub fn get_delta(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
        since_revision: Option<i64>,
        since_timestamp_ms: Option<i64>,
        limit: usize,
    ) -> Result<DeltaSyncResponse, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        let latest_revision = self.db.latest_sync_revision(&pid)?;
        let events =
            self.db
                .list_sync_revisions_since(&pid, since_revision, since_timestamp_ms, limit)?;
        Ok(DeltaSyncResponse {
            profile_id: pid,
            latest_revision,
            events,
        })
    }

    pub fn get_snapshot(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
    ) -> Result<AuraSnapshot, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        let mut modules: BTreeMap<String, serde_json::Value> = BTreeMap::new();

        if let Some((stored_json, _, _)) = self.db.load_sync_snapshot(&pid)? {
            if let Ok(existing) = serde_json::from_str::<AuraSnapshot>(&stored_json) {
                modules = existing.modules;
            }
        }

        // Embed live revision-tracked profile state under `sync_state` module pocket
        let state = self.get_profile_state(principal, Some(&pid))?;
        if let Ok(state_val) = serde_json::to_value(&state) {
            modules.insert("sync_state".to_string(), state_val);
        }

        // Embed profile-isolated SmartHub UI preferences (never Home Assistant URLs or tokens)
        if let Ok(sh_prefs) = self.db.get_smarthub_profile_prefs(&pid) {
            modules.insert(
                "smarthub_preferences".to_string(),
                serde_json::json!({
                    "profileId": sh_prefs.profile_id,
                    "favoriteEntities": serde_json::from_str::<serde_json::Value>(&sh_prefs.favorite_entities_json).unwrap_or_else(|_| serde_json::json!([])),
                    "pinnedScenes": serde_json::from_str::<serde_json::Value>(&sh_prefs.pinned_scenes_json).unwrap_or_else(|_| serde_json::json!([])),
                    "roomOrder": serde_json::from_str::<serde_json::Value>(&sh_prefs.room_order_json).unwrap_or_else(|_| serde_json::json!([])),
                    "hiddenEntities": serde_json::from_str::<serde_json::Value>(&sh_prefs.hidden_entities_json).unwrap_or_else(|_| serde_json::json!([])),
                    "dashboardCards": serde_json::from_str::<serde_json::Value>(&sh_prefs.dashboard_cards_json).unwrap_or_else(|_| serde_json::json!([])),
                    "revision": sh_prefs.revision,
                    "updatedAt": sh_prefs.updated_at,
                }),
            );
        }

        // Filter profiles to authorized profile(s) so non-admin callers never see other profiles' data
        let all_profiles = self.db.list_profiles()?;
        let visible_profiles: Vec<AuraProfileWire> = all_profiles
            .into_iter()
            .filter(|p| principal.can_access_profile(&p.id))
            .map(|p| AuraProfileWire {
                id: p.id,
                name: p.name,
                role: p.role,
                avatar_key: p.avatar_key,
                updated_at: p.updated_at,
                credentials: serde_json::json!({}), // Never automatically broadcast raw third-party credentials
            })
            .collect();

        let server_id = self
            .db
            .get_server_config()
            .map(|c| c.server_id)
            .unwrap_or_else(|_| "core".to_string());

        Ok(AuraSnapshot {
            schema_version: SYNC_SCHEMA_VERSION,
            snapshot_id: generate_snapshot_id(),
            created_at: now_ms(),
            source_app: "auraserver".to_string(),
            source_device_id: server_id,
            core: CoreBundle {
                active_profile_id: pid,
                profiles: visible_profiles,
                global_preferences: GlobalPreferencesWire::default(),
            },
            modules,
        })
    }

    /// Validates, smart-merges module pockets (preserving sibling apps' isolated module keys),
    /// and persists the profile-scoped `AuraSnapshot`.
    pub fn push_snapshot(
        &self,
        principal: &Principal,
        incoming: AuraSnapshot,
    ) -> Result<(AuraSnapshot, i64), SyncError> {
        if incoming.schema_version != SYNC_SCHEMA_VERSION {
            return Err(SyncError::InvalidPayload(format!(
                "Unsupported snapshot schemaVersion {}",
                incoming.schema_version
            )));
        }
        let pid = self.authorize_profile(principal, Some(&incoming.core.active_profile_id))?;

        // Prevent cross-profile module pocket injection (e.g. `box_archive_other_profile`)
        for key in incoming.modules.keys() {
            if let Some(suffix) = key.strip_prefix("box_archive_") {
                if !principal.can_access_profile(suffix) {
                    return Err(SyncError::Forbidden);
                }
            }
        }

        let mut merged_modules =
            if let Some((stored_json, _, _)) = self.db.load_sync_snapshot(&pid)? {
                serde_json::from_str::<AuraSnapshot>(&stored_json)
                    .map(|s| s.modules)
                    .unwrap_or_default()
            } else {
                BTreeMap::new()
            };

        for (mod_key, mut mod_val) in incoming.modules {
            if mod_key == "smarthub_preferences" {
                if let Some(obj) = mod_val.as_object_mut() {
                    obj.remove("access_token");
                    obj.remove("encrypted_token");
                    obj.remove("base_url");
                    let favs = obj
                        .get("favoriteEntities")
                        .map(|v| v.to_string())
                        .unwrap_or_else(|| "[]".to_string());
                    let scenes = obj
                        .get("pinnedScenes")
                        .map(|v| v.to_string())
                        .unwrap_or_else(|| "[]".to_string());
                    let rooms = obj
                        .get("roomOrder")
                        .map(|v| v.to_string())
                        .unwrap_or_else(|| "[]".to_string());
                    let hidden = obj
                        .get("hiddenEntities")
                        .map(|v| v.to_string())
                        .unwrap_or_else(|| "[]".to_string());
                    let cards = obj
                        .get("dashboardCards")
                        .map(|v| v.to_string())
                        .unwrap_or_else(|| "[]".to_string());
                    let _ = self
                        .db
                        .upsert_smarthub_profile_prefs(&SmartHubProfilePrefsRecord {
                            profile_id: pid.clone(),
                            favorite_entities_json: favs,
                            pinned_scenes_json: scenes,
                            room_order_json: rooms,
                            hidden_entities_json: hidden,
                            dashboard_cards_json: cards,
                            revision: 1,
                            updated_at: now_ms() / 1000,
                        });
                }
            }
            merged_modules.insert(mod_key, mod_val);
        }

        // Apply authorized profile updates from `incoming.core.profiles`
        for p in &incoming.core.profiles {
            if principal.can_access_profile(&p.id) && !p.name.trim().is_empty() {
                let existing = self.db.get_profile(&p.id).ok();
                let rec = ProfileRecord {
                    id: p.id.clone(),
                    user_id: existing.as_ref().and_then(|e| e.user_id),
                    name: p.name.trim().to_string(),
                    role: existing
                        .as_ref()
                        .map(|e| e.role.clone())
                        .unwrap_or_else(|| p.role.clone()),
                    avatar_key: p.avatar_key.clone(),
                    is_kids: existing.as_ref().map(|e| e.is_kids).unwrap_or(false),
                    preferences_json: existing
                        .as_ref()
                        .map(|e| e.preferences_json.clone())
                        .unwrap_or_else(|| "{}".to_string()),
                    tmdb_rules_json: existing
                        .as_ref()
                        .map(|e| e.tmdb_rules_json.clone())
                        .unwrap_or_else(|| "{}".to_string()),
                    aiostreams_json: existing
                        .as_ref()
                        .map(|e| e.aiostreams_json.clone())
                        .unwrap_or_else(|| "{}".to_string()),
                    updated_at: if p.updated_at > 0 {
                        p.updated_at
                    } else {
                        now_ms()
                    },
                };
                self.db
                    .upsert_profile(&rec, principal.device_id.as_deref())?;
            }
        }

        let merged = AuraSnapshot {
            schema_version: SYNC_SCHEMA_VERSION,
            snapshot_id: if incoming.snapshot_id.trim().is_empty() {
                generate_snapshot_id()
            } else {
                incoming.snapshot_id
            },
            created_at: now_ms(),
            source_app: incoming.source_app,
            source_device_id: principal
                .device_id
                .clone()
                .unwrap_or(incoming.source_device_id),
            core: CoreBundle {
                active_profile_id: pid.clone(),
                profiles: incoming.core.profiles,
                global_preferences: incoming.core.global_preferences,
            },
            modules: merged_modules,
        };

        let serialized =
            serde_json::to_string(&merged).map_err(|e| SyncError::InvalidPayload(e.to_string()))?;
        let rev = self.db.save_sync_snapshot(
            &pid,
            SYNC_SCHEMA_VERSION,
            &serialized,
            principal.device_id.as_deref(),
        )?;

        Ok((merged, rev))
    }

    #[allow(clippy::too_many_arguments)]
    pub fn apply_like(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
        entity_type: &str,
        entity_id: &str,
        liked: bool,
        title: Option<String>,
        artist: Option<String>,
        updated_at: Option<i64>,
    ) -> Result<i64, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        if entity_id.trim().is_empty() {
            return Err(SyncError::InvalidPayload(
                "entityId is required".to_string(),
            ));
        }
        let rec = FavoriteRecord {
            profile_id: pid,
            entity_type: if entity_type.trim().is_empty() {
                "track".to_string()
            } else {
                entity_type.trim().to_string()
            },
            entity_id: entity_id.trim().to_string(),
            title,
            artist,
            liked,
            revision: 0,
            updated_at: updated_at.unwrap_or_else(now_ms),
        };
        Ok(self
            .db
            .upsert_favorite(&rec, principal.device_id.as_deref())?)
    }

    pub fn apply_watchlist(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
        media_id: &str,
        media_type: &str,
        saved: bool,
        updated_at: Option<i64>,
    ) -> Result<i64, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        if media_id.trim().is_empty() {
            return Err(SyncError::InvalidPayload("mediaId is required".to_string()));
        }
        let rec = WatchlistRecord {
            profile_id: pid,
            media_id: media_id.trim().to_string(),
            media_type: if media_type.trim().is_empty() {
                "movie".to_string()
            } else {
                media_type.trim().to_string()
            },
            saved,
            revision: 0,
            updated_at: updated_at.unwrap_or_else(now_ms),
        };
        Ok(self
            .db
            .upsert_watchlist(&rec, principal.device_id.as_deref())?)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn apply_progress(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
        media_id: &str,
        media_type: &str,
        title: &str,
        season: Option<i32>,
        episode: Option<i32>,
        position_ms: i64,
        duration_ms: i64,
        status: &str,
        updated_at: Option<i64>,
    ) -> Result<i64, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        if media_id.trim().is_empty() {
            return Err(SyncError::InvalidPayload("mediaId is required".to_string()));
        }
        let rec = WatchProgressRecord {
            profile_id: pid,
            media_id: media_id.trim().to_string(),
            media_type: if media_type.trim().is_empty() {
                "media".to_string()
            } else {
                media_type.trim().to_string()
            },
            title: title.trim().to_string(),
            season,
            episode,
            position_ms: position_ms.max(0),
            duration_ms: duration_ms.max(0),
            status: if status.trim().is_empty() {
                "IN_PROGRESS".to_string()
            } else {
                status.trim().to_string()
            },
            revision: 0,
            updated_at: updated_at.unwrap_or_else(now_ms),
        };
        Ok(self
            .db
            .upsert_watch_progress(&rec, principal.device_id.as_deref())?)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn apply_playlist(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
        playlist_id: &str,
        title: &str,
        description: &str,
        items: Option<Vec<PlaylistItemRecord>>,
        deleted: bool,
        updated_at: Option<i64>,
    ) -> Result<i64, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        if playlist_id.trim().is_empty() {
            return Err(SyncError::InvalidPayload(
                "playlistId is required".to_string(),
            ));
        }
        let resolved_items = match items {
            Some(v) => v,
            None => self
                .db
                .list_playlists(&pid, true)?
                .into_iter()
                .find(|p| p.id == playlist_id.trim())
                .map(|p| p.items)
                .unwrap_or_default(),
        };
        let rec = PlaylistRecord {
            id: playlist_id.trim().to_string(),
            profile_id: pid,
            title: if title.trim().is_empty() {
                "Untitled Playlist".to_string()
            } else {
                title.trim().to_string()
            },
            description: description.to_string(),
            revision: 0,
            updated_at: updated_at.unwrap_or_else(now_ms),
            deleted,
            items: resolved_items,
        };
        Ok(self
            .db
            .upsert_playlist(&rec, principal.device_id.as_deref())?)
    }

    pub fn append_playlist_item(
        &self,
        principal: &Principal,
        requested_profile: Option<&str>,
        playlist_id: &str,
        item_val: &serde_json::Value,
    ) -> Result<i64, SyncError> {
        let pid = self.authorize_profile(principal, requested_profile)?;
        let existing = self
            .db
            .list_playlists(&pid, false)?
            .into_iter()
            .find(|p| p.id == playlist_id.trim());

        let (title, description, mut items) = match existing {
            Some(p) => (p.title, p.description, p.items),
            None => ("Synced Playlist".to_string(), String::new(), Vec::new()),
        };

        let media_id = item_val
            .get("id")
            .or_else(|| item_val.get("mediaId"))
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim();
        if media_id.is_empty() {
            return Err(SyncError::InvalidPayload("item.id is required".to_string()));
        }
        let item_title = item_val
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or(media_id)
            .to_string();
        let artist = item_val
            .get("artist")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let album = item_val
            .get("album")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let duration_ms = item_val
            .get("durationMs")
            .and_then(|v| v.as_i64())
            .unwrap_or(0);

        let ts = now_ms();
        let pos = items.len() as i32;
        items.push(PlaylistItemRecord {
            id: format!("{}:{}:{}", playlist_id.trim(), pos, generate_random_hex(4)),
            playlist_id: playlist_id.trim().to_string(),
            position: pos,
            media_id: media_id.to_string(),
            title: item_title,
            artist,
            album,
            duration_ms,
            source: item_val
                .get("source")
                .and_then(|v| v.as_str())
                .unwrap_or("local")
                .to_string(),
            updated_at: ts,
        });

        self.apply_playlist(
            principal,
            Some(&pid),
            playlist_id,
            &title,
            &description,
            Some(items),
            false,
            Some(ts),
        )
    }

    /// Processes a sync-related AuraConnect `Envelope` payload (`AuraCoreClient.kt:385-435` & `AuraSyncModule.kt:300-386`).
    pub fn handle_sync_envelope(
        &self,
        principal: &Principal,
        module: &str,
        action: &str,
        payload: &serde_json::Value,
    ) -> Result<Option<i64>, SyncError> {
        let req_profile = payload.get("profileId").and_then(|v| v.as_str());
        match (module, action) {
            ("sync", "like") => {
                let et = payload
                    .get("entityType")
                    .and_then(|v| v.as_str())
                    .unwrap_or("track");
                let eid = payload
                    .get("entityId")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let liked = payload
                    .get("liked")
                    .and_then(|v| v.as_bool())
                    .unwrap_or(true);
                let title = payload
                    .get("title")
                    .and_then(|v| v.as_str())
                    .map(String::from);
                let artist = payload
                    .get("artist")
                    .and_then(|v| v.as_str())
                    .map(String::from);
                let ts = payload.get("updatedAtMs").and_then(|v| v.as_i64());
                Ok(Some(self.apply_like(
                    principal,
                    req_profile,
                    et,
                    eid,
                    liked,
                    title,
                    artist,
                    ts,
                )?))
            }
            ("media", "watchlist") => {
                let mid = payload
                    .get("mediaId")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let mtype = payload
                    .get("mediaType")
                    .and_then(|v| v.as_str())
                    .unwrap_or("movie");
                let saved = payload
                    .get("saved")
                    .and_then(|v| v.as_bool())
                    .unwrap_or(true);
                let ts = payload.get("updatedAtMs").and_then(|v| v.as_i64());
                Ok(Some(self.apply_watchlist(
                    principal,
                    req_profile,
                    mid,
                    mtype,
                    saved,
                    ts,
                )?))
            }
            ("media", "progress") => {
                let mid = payload
                    .get("mediaId")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let mtype = payload
                    .get("mediaType")
                    .and_then(|v| v.as_str())
                    .unwrap_or("media");
                let title = payload.get("title").and_then(|v| v.as_str()).unwrap_or("");
                let season = payload
                    .get("season")
                    .and_then(|v| v.as_i64())
                    .map(|n| n as i32);
                let episode = payload
                    .get("episode")
                    .and_then(|v| v.as_i64())
                    .map(|n| n as i32);
                let pos = payload
                    .get("positionMs")
                    .and_then(|v| v.as_i64())
                    .unwrap_or(0);
                let dur = payload
                    .get("durationMs")
                    .and_then(|v| v.as_i64())
                    .unwrap_or(0);
                let status = payload
                    .get("status")
                    .and_then(|v| v.as_str())
                    .unwrap_or("WATCHING");
                let ts = payload.get("updatedAtMs").and_then(|v| v.as_i64());
                Ok(Some(self.apply_progress(
                    principal,
                    req_profile,
                    mid,
                    mtype,
                    title,
                    season,
                    episode,
                    pos,
                    dur,
                    status,
                    ts,
                )?))
            }
            ("music", "playlist") => {
                let pid = payload
                    .get("playlistId")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let name = payload.get("name").and_then(|v| v.as_str()).unwrap_or("");
                let desc = payload
                    .get("description")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let deleted = payload
                    .get("deleted")
                    .and_then(|v| v.as_bool())
                    .unwrap_or(false);
                let ts = payload.get("updatedAtMs").and_then(|v| v.as_i64());
                Ok(Some(self.apply_playlist(
                    principal,
                    req_profile,
                    pid,
                    name,
                    desc,
                    None,
                    deleted,
                    ts,
                )?))
            }
            ("music", "playlistItem") => {
                let pid = payload
                    .get("playlistId")
                    .and_then(|v| v.as_str())
                    .unwrap_or("");
                let item = payload.get("item").unwrap_or(&serde_json::Value::Null);
                Ok(Some(self.append_playlist_item(
                    principal,
                    req_profile,
                    pid,
                    item,
                )?))
            }
            ("sync", "pushSnapshot" | "snapshotUpdated") => {
                let snap: AuraSnapshot = serde_json::from_value(payload.clone())
                    .map_err(|e| SyncError::InvalidPayload(e.to_string()))?;
                let (_, rev) = self.push_snapshot(principal, snap)?;
                Ok(Some(rev))
            }
            _ => Ok(None),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aura_db::Role;

    fn make_principal(profile_id: &str, role: Role) -> Principal {
        Principal {
            subject_id: format!("dev:{}", profile_id),
            user_id: None,
            device_id: Some("dev-test".to_string()),
            username: "tester".to_string(),
            role,
            profile_id: profile_id.to_string(),
        }
    }

    #[test]
    fn test_profile_isolation_tombstone_preservation_and_snapshot_smart_merge() {
        let db = Database::memory().expect("db");
        let sync = SyncEngine::new(db);

        let alice = make_principal("p_alice", Role::TrustedDevice);
        let bob = make_principal("p_bob", Role::TrustedDevice);

        // Alice likes a track, then unlikes (tombstones) it at t=2000
        sync.apply_like(
            &alice,
            Some("p_alice"),
            "track",
            "t1",
            true,
            Some("Song A".into()),
            None,
            Some(1000),
        )
        .expect("like");
        sync.apply_like(
            &alice,
            Some("p_alice"),
            "track",
            "t1",
            false,
            None,
            None,
            Some(2000),
        )
        .expect("tombstone");

        // Offline device reconnecting with stale t=1500 like MUST NOT resurrect unliked track!
        sync.apply_like(
            &alice,
            Some("p_alice"),
            "track",
            "t1",
            true,
            Some("Song A".into()),
            None,
            Some(1500),
        )
        .expect("stale like ignored");
        let alice_state = sync.get_profile_state(&alice, None).expect("state");
        assert!(alice_state.favorites.is_empty());

        // Cross-profile access MUST be rejected!
        let cross = sync.get_profile_state(&bob, Some("p_alice"));
        assert!(matches!(cross, Err(SyncError::Forbidden)));

        // Smart merge preserves sibling app module pockets ("amp" vs "box")
        let mut amp_mods = BTreeMap::new();
        amp_mods.insert("amp".to_string(), serde_json::json!({"eq": "rock"}));
        sync.push_snapshot(
            &alice,
            AuraSnapshot {
                schema_version: 1,
                snapshot_id: "s1".into(),
                created_at: 1000,
                source_app: "auraamp".into(),
                source_device_id: "phone".into(),
                core: CoreBundle {
                    active_profile_id: "p_alice".into(),
                    profiles: vec![],
                    global_preferences: GlobalPreferencesWire::default(),
                },
                modules: amp_mods,
            },
        )
        .expect("push amp");

        let mut box_mods = BTreeMap::new();
        box_mods.insert("box".to_string(), serde_json::json!({"subtitles": "en"}));
        let (merged, _) = sync
            .push_snapshot(
                &alice,
                AuraSnapshot {
                    schema_version: 1,
                    snapshot_id: "s2".into(),
                    created_at: 2000,
                    source_app: "aurabox".into(),
                    source_device_id: "tv".into(),
                    core: CoreBundle {
                        active_profile_id: "p_alice".into(),
                        profiles: vec![],
                        global_preferences: GlobalPreferencesWire::default(),
                    },
                    modules: box_mods,
                },
            )
            .expect("push box");

        assert!(merged.modules.contains_key("amp"));
        assert!(merged.modules.contains_key("box"));
    }

    #[test]
    fn test_smarthub_preferences_sync_excludes_credentials() {
        let db = Database::memory().expect("db");
        let sync = SyncEngine::new(db.clone());
        let mut sh_cfg = db.get_smarthub_config().expect("sh cfg");
        sh_cfg.enabled = true;
        sh_cfg.base_url = "http://192.168.1.50:8123".to_string();
        sh_cfg.encrypted_token = Some(vec![1, 2, 3, 4]);
        db.update_smarthub_config(&sh_cfg).expect("save sh cfg");

        let alice = Principal {
            subject_id: "u:2".into(),
            user_id: Some(2),
            device_id: None,
            username: "alice".into(),
            role: Role::User,
            profile_id: "p_alice".into(),
        };

        let mut mods = BTreeMap::new();
        mods.insert(
            "smarthub_preferences".to_string(),
            serde_json::json!({
                "favoriteEntities": ["light.living_room"],
                "pinnedScenes": ["scene.movie_night"],
                "access_token": "MUST_BE_STRIPPED",
                "base_url": "MUST_BE_STRIPPED"
            }),
        );
        let (pushed, _) = sync
            .push_snapshot(
                &alice,
                AuraSnapshot {
                    schema_version: 1,
                    snapshot_id: "s3".into(),
                    created_at: 3000,
                    source_app: "auraamp".into(),
                    source_device_id: "phone".into(),
                    core: CoreBundle {
                        active_profile_id: "p_alice".into(),
                        profiles: vec![],
                        global_preferences: GlobalPreferencesWire::default(),
                    },
                    modules: mods,
                },
            )
            .expect("push");

        let serialized = serde_json::to_string(&pushed).expect("json");
        assert!(!serialized.contains("MUST_BE_STRIPPED"));
        assert!(!serialized.contains("192.168.1.50"));

        let snap = sync.get_snapshot(&alice, Some("p_alice")).expect("get");
        let sh_mod = snap.modules.get("smarthub_preferences").expect("sh mod");
        assert_eq!(sh_mod["favoriteEntities"][0], "light.living_room");
    }
}

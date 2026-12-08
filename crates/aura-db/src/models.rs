use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Error, Debug)]
pub enum DbError {
    #[error("Database error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("Password hashing error: {0}")]
    PasswordHash(String),
    #[error("Invalid credentials")]
    InvalidCredentials,
    #[error("Session expired or not found")]
    SessionNotFound,
    #[error("Setup has already been completed")]
    SetupAlreadyCompleted,
    #[error("Invalid or missing bootstrap token")]
    InvalidBootstrapToken,
    #[error("User already exists")]
    UserAlreadyExists,
    #[error("Rate limited: retry after {retry_after_secs}s")]
    RateLimited { retry_after_secs: i64 },
    #[error("Invalid or expired pairing code")]
    InvalidPairingCode,
    #[error("Trusted device already exists and cannot be overwritten without authorization")]
    DeviceConflict,
    #[error("Device is revoked or untrusted")]
    DeviceRevoked,
    #[error("Forbidden: insufficient permissions")]
    Forbidden,
    #[error("Item not found")]
    NotFound,
    #[error("Migration error: {0}")]
    Migration(String),
}

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Role {
    Admin,
    User,
    TrustedDevice,
}

impl Role {
    pub fn as_str(&self) -> &'static str {
        match self {
            Role::Admin => "admin",
            Role::User => "user",
            Role::TrustedDevice => "trusted_device",
        }
    }

    pub fn from_db(s: &str) -> Self {
        match s {
            "admin" | "ADMIN" => Role::Admin,
            "user" | "USER" | "standard" => Role::User,
            _ => Role::TrustedDevice,
        }
    }

    pub fn is_admin(&self) -> bool {
        matches!(self, Role::Admin)
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Principal {
    pub subject_id: String,
    pub user_id: Option<i64>,
    pub device_id: Option<String>,
    pub username: String,
    pub role: Role,
    pub profile_id: String,
}

impl Principal {
    pub fn is_admin(&self) -> bool {
        self.role.is_admin()
    }

    pub fn can_access_profile(&self, target_profile_id: &str) -> bool {
        self.is_admin() || self.profile_id == target_profile_id
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct User {
    pub id: i64,
    pub username: String,
    pub role: Role,
    pub default_profile_id: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Session {
    pub token: String,
    pub user_id: i64,
    pub username: String,
    pub role: Role,
    pub profile_id: String,
    pub expires_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct ProfileRecord {
    pub id: String,
    pub user_id: Option<i64>,
    pub name: String,
    pub role: String,
    pub avatar_key: Option<String>,
    pub is_kids: bool,
    pub preferences_json: String,
    pub tmdb_rules_json: String,
    pub aiostreams_json: String,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct TrustedDeviceRecord {
    pub id: String,
    pub name: String,
    pub platform: String,
    pub device_type: String,
    pub ip: String,
    pub last_seen: String,
    pub last_seen_at: i64,
    pub paired_at: i64,
    pub public_key_spki: Option<Vec<u8>>,
    pub public_key_pin: Option<String>,
    pub capabilities_json: String,
    pub protocol_version: i32,
    pub profile_id: String,
    pub role: Role,
    pub revoked: bool,
    pub cert_der: Option<Vec<u8>>,
    pub cert_not_after: Option<i64>,
    pub epoch: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct ActivePairingCodeInfo {
    pub id: String,
    pub expires_at: i64,
    pub remaining_secs: i64,
    pub profile_id: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct MediaLibraryRecord {
    pub id: String,
    pub name: String,
    pub kind: String,
    pub root_path: String,
    pub available: bool,
    pub last_scan_at: Option<i64>,
    pub created_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct MediaItemRecord {
    pub id: String,
    pub library_id: Option<String>,
    pub path: String,
    pub file_name: String,
    pub media_type: String, // "audio" or "video"
    pub extension: String,
    pub size_bytes: u64,
    pub modified_at: i64,
    pub available: bool,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub album_artist: Option<String>,
    pub album: Option<String>,
    pub track_number: Option<u32>,
    pub disc_number: Option<u32>,
    pub year: Option<i32>,
    pub genre: Option<String>,
    pub duration_ms: Option<u64>,
    pub bitrate_kbps: Option<u32>,
    pub sample_rate_hz: Option<u32>,
    pub bit_depth: Option<u16>,
    pub codec: Option<String>,
    pub video_category: Option<String>, // "movie", "series", "music_video", "home_video"
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub episode_end: Option<i32>,
    pub height: Option<i32>,
    pub tmdb_id: Option<i64>,
    pub musicbrainz_id: Option<String>,
    pub overview: Option<String>,
    pub artwork_id: Option<String>,
    pub manual_classification: bool,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct MediaArtworkRecord {
    pub id: String,
    pub media_id: Option<String>,
    pub mime_type: String,
    pub data: Vec<u8>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub sha256: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct MediaPage {
    pub items: Vec<MediaItemRecord>,
    pub total: usize,
    pub offset: usize,
    pub limit: usize,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct PlaylistRecord {
    pub id: String,
    pub profile_id: String,
    pub title: String,
    pub description: String,
    pub revision: i64,
    pub updated_at: i64,
    pub deleted: bool,
    pub items: Vec<PlaylistItemRecord>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct PlaylistItemRecord {
    pub id: String,
    pub playlist_id: String,
    pub position: i32,
    pub media_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_ms: i64,
    pub source: String,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct FavoriteRecord {
    pub profile_id: String,
    pub entity_type: String,
    pub entity_id: String,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub liked: bool,
    pub revision: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct WatchProgressRecord {
    pub profile_id: String,
    pub media_id: String,
    pub media_type: String,
    pub title: String,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub status: String,
    pub revision: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct WatchlistRecord {
    pub profile_id: String,
    pub media_id: String,
    pub media_type: String,
    pub saved: bool,
    pub revision: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SyncRevisionRecord {
    pub revision: i64,
    pub profile_id: String,
    pub entity_type: String,
    pub entity_id: String,
    pub operation: String,
    pub payload_json: String,
    pub source_device_id: Option<String>,
    pub timestamp_ms: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct BackupRecord {
    pub id: String,
    pub filename: String,
    pub size_bytes: u64,
    pub sha256: String,
    pub encrypted: bool,
    pub format_version: u32,
    pub reason: String,
    pub status: String,
    pub created_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct GuardFindingRecord {
    pub id: String,
    pub severity: String,
    pub component: String,
    pub title: String,
    pub description: String,
    pub remediation: String,
    pub created_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct GuardEventRecord {
    pub id: String,
    pub level: String,
    pub event_type: String,
    pub message: String,
    pub local_only: bool,
    pub created_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct ServerConfigRecord {
    pub server_id: String,
    pub setup_completed: bool,
    pub server_name: String,
    pub jarvis_enabled: bool,
    pub musicbrainz_enabled: bool,
    pub tmdb_enabled: bool,
    pub tailscale_enabled: bool,
    pub tailscale_api_key: Option<String>,
    pub tmdb_api_key: Option<String>,
    pub music_dir: Option<String>,
    pub video_dir: Option<String>,
    pub backup_retention_count: usize,
}

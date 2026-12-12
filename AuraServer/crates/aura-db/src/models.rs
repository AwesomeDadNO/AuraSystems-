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

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisConfigRecord {
    pub enabled: bool,
    pub autonomy_mode: String,
    pub active_model_id: Option<String>,
    pub runtime_backend: String,
    pub runtime_endpoint: String,
    pub runtime_binary_path: Option<String>,
    pub models_dir: Option<String>,
    pub max_context_tokens: usize,
    pub inference_timeout_ms: u64,
    pub max_queue_depth: usize,
    pub learning_started_at: i64,
    pub min_learning_events: i64,
    pub baseline_frozen: bool,
    pub conversation_retention_days: i64,
    pub event_retention_days: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisModelRecord {
    pub id: String,
    pub name: String,
    pub tier: String,
    pub filename: String,
    pub local_path: Option<String>,
    pub expected_sha256: String,
    pub verified_sha256: Option<String>,
    pub size_bytes: u64,
    pub min_ram_gb: u32,
    pub quantization: String,
    pub context_length: u32,
    pub provenance_url: String,
    #[serde(default)]
    pub download_url: String,
    pub license: String,
    #[serde(default)]
    pub recommended: bool,
    pub installed: bool,
    pub verified: bool,
    pub verified_at: Option<i64>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisBaselineRecord {
    pub metric_key: String,
    pub subject_id: String,
    pub sample_count: i64,
    pub mean: f64,
    pub m2: f64,
    pub histogram_json: String,
    pub false_positive_adjustments: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisSecurityEventRecord {
    pub id: String,
    pub category: String,
    pub severity: String,
    pub source: String,
    pub subject_id: Option<String>,
    pub title: String,
    pub summary: String,
    pub evidence_json: String,
    pub anomaly_score: f64,
    pub baseline_confidence: f64,
    pub recommended_action: Option<String>,
    pub status: String,
    pub dedup_key: Option<String>,
    pub occurrence_count: i64,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisConversationRecord {
    pub id: String,
    pub user_id: Option<i64>,
    pub profile_id: String,
    pub title: String,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisMessageRecord {
    pub id: String,
    pub conversation_id: String,
    pub role: String,
    pub content: String,
    pub citations_json: String,
    pub inference_backend: String,
    pub latency_ms: i64,
    pub created_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisRemediationRecord {
    pub id: String,
    pub event_id: Option<String>,
    pub action_type: String,
    pub risk_level: String,
    pub autonomy_mode: String,
    pub status: String,
    pub target_id: Option<String>,
    pub parameters_json: String,
    pub explanation: String,
    pub recovery_backup_id: Option<String>,
    pub validation_report_json: String,
    pub approved_by: Option<String>,
    pub created_at: i64,
    pub executed_at: Option<i64>,
    pub completed_at: Option<i64>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisAuditRecord {
    pub id: String,
    pub actor: String,
    pub action: String,
    pub target: Option<String>,
    pub outcome: String,
    pub details_json: String,
    pub created_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct JarvisNotificationRecord {
    pub id: String,
    pub severity: String,
    pub title: String,
    pub body: String,
    pub dedup_key: String,
    pub event_id: Option<String>,
    pub remediation_id: Option<String>,
    pub read: bool,
    pub occurrence_count: i64,
    pub created_at: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SmartHubConfigRecord {
    pub enabled: bool,
    pub ha_enabled: bool,
    pub provider: String,
    pub base_url: String,
    pub encrypted_token: Option<Vec<u8>>,
    pub verify_tls: bool,
    pub connection_state: String,
    pub ha_version: Option<String>,
    pub location_name: Option<String>,
    pub matter_via_ha_detected: bool,
    pub matter_entity_count: usize,
    pub direct_matter_enabled: bool,
    pub direct_matter_state: String,
    pub direct_matter_fabric_label: String,
    pub direct_matter_nodes_count: usize,
    pub direct_matter_last_error: Option<String>,
    pub last_sync_at: Option<i64>,
    pub last_error: Option<String>,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct MatterNodeRecord {
    pub node_id: String,
    pub name: String,
    pub vendor_name: String,
    pub product_name: String,
    pub serial_number: Option<String>,
    pub room_id: Option<String>,
    pub room_name: Option<String>,
    pub transport: String,
    pub available: bool,
    pub multi_admin_fabrics: i64,
    pub endpoints_json: String,
    pub commissioned_at: i64,
    pub last_seen_at: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct MatterDiscoveredPeerRecord {
    pub instance_name: String,
    pub service_type: String,
    pub hostname: String,
    pub port: u16,
    pub discriminator: Option<i64>,
    pub vendor_id: Option<i64>,
    pub product_id: Option<i64>,
    pub thread_network_name: Option<String>,
    pub thread_version: Option<String>,
    pub txt_json: String,
    pub discovered_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SmartHubRoomRecord {
    pub id: String,
    pub name: String,
    pub icon: Option<String>,
    pub sort_order: i32,
    pub source: String,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SmartHubEntityRecord {
    pub entity_id: String,
    pub domain: String,
    pub device_kind: String,
    pub friendly_name: String,
    pub room_id: Option<String>,
    pub room_name: Option<String>,
    pub protocol_source: String,
    pub available: bool,
    pub is_security_sensitive: bool,
    pub state: String,
    pub capabilities_json: String,
    pub attributes_json: String,
    pub last_changed_at: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SmartHubProfilePrefsRecord {
    pub profile_id: String,
    pub favorite_entities_json: String,
    pub pinned_scenes_json: String,
    pub room_order_json: String,
    pub hidden_entities_json: String,
    pub dashboard_cards_json: String,
    pub revision: i64,
    pub updated_at: i64,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct SystemUpdateRecord {
    pub id: String,
    pub version: String,
    pub channel: String,
    pub platform: String,
    pub arch: String,
    pub artifact_sha256: String,
    pub manifest_signature_valid: bool,
    pub recovery_backup_id: Option<String>,
    pub status: String,
    pub notes: String,
    pub created_at: i64,
    pub updated_at: i64,
}

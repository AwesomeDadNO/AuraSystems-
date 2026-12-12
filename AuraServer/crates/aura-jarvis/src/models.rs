use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Error, Debug)]
pub enum JarvisError {
    #[error("Database error: {0}")]
    Db(#[from] aura_db::DbError),
    #[error("Backup error: {0}")]
    Backup(#[from] aura_backup::BackupError),
    #[error("Security policy violation: {0}")]
    PolicyDenied(String),
    #[error("Invalid model or artifact: {0}")]
    InvalidModel(String),
    #[error("Jarvis inference runtime unavailable: {0}")]
    RuntimeUnavailable(String),
    #[error("Jarvis inference runtime queue is full")]
    RuntimeBusy,
    #[error("Jarvis inference timed out after {0}ms")]
    InferenceTimeout(u64),
    #[error("Jarvis inference cancelled")]
    InferenceCancelled,
    #[error("Invalid input: {0}")]
    InvalidInput(String),
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AutonomyMode {
    Monitor,
    Guardian,
    AdaptiveGuardian,
    Advanced,
}

impl AutonomyMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            AutonomyMode::Monitor => "monitor",
            AutonomyMode::Guardian => "guardian",
            AutonomyMode::AdaptiveGuardian => "adaptive_guardian",
            AutonomyMode::Advanced => "advanced",
        }
    }

    pub fn parse(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "monitor" => Some(AutonomyMode::Monitor),
            "guardian" => Some(AutonomyMode::Guardian),
            "adaptive_guardian" | "adaptive-guardian" => Some(AutonomyMode::AdaptiveGuardian),
            "advanced" => Some(AutonomyMode::Advanced),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RiskLevel {
    Low,
    Medium,
    High,
    Critical,
}

impl RiskLevel {
    pub fn as_str(&self) -> &'static str {
        match self {
            RiskLevel::Low => "low",
            RiskLevel::Medium => "medium",
            RiskLevel::High => "high",
            RiskLevel::Critical => "critical",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RemediationActionType {
    ExpireStaleSessions,
    TightenRateLimitWindow,
    TriggerEncryptedBackup,
    QuarantineRepeatedFailedIp,
    RefreshHealthChecks,
    RotatePairingCode,
    SuspendSuspiciousSession,
    RevokeTrustedDevice,
    RotateServerTlsCertificate,
    RestartSubsystem,
    ApplyVerifiedSourcePatch,
    // Explicitly forbidden actions kept as typed variants so policy tests can prove rejection:
    UnlockSmartHubDoor,
    DisarmSmartHubAlarm,
    DeleteMediaLibraryFiles,
}

impl RemediationActionType {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::ExpireStaleSessions => "expire_stale_sessions",
            Self::TightenRateLimitWindow => "tighten_rate_limit_window",
            Self::TriggerEncryptedBackup => "trigger_encrypted_backup",
            Self::QuarantineRepeatedFailedIp => "quarantine_repeated_failed_ip",
            Self::RefreshHealthChecks => "refresh_health_checks",
            Self::RotatePairingCode => "rotate_pairing_code",
            Self::SuspendSuspiciousSession => "suspend_suspicious_session",
            Self::RevokeTrustedDevice => "revoke_trusted_device",
            Self::RotateServerTlsCertificate => "rotate_server_tls_certificate",
            Self::RestartSubsystem => "restart_subsystem",
            Self::ApplyVerifiedSourcePatch => "apply_verified_source_patch",
            Self::UnlockSmartHubDoor => "unlock_smarthub_door",
            Self::DisarmSmartHubAlarm => "disarm_smarthub_alarm",
            Self::DeleteMediaLibraryFiles => "delete_media_library_files",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s.trim() {
            "expire_stale_sessions" => Some(Self::ExpireStaleSessions),
            "tighten_rate_limit_window" => Some(Self::TightenRateLimitWindow),
            "trigger_encrypted_backup" => Some(Self::TriggerEncryptedBackup),
            "quarantine_repeated_failed_ip" => Some(Self::QuarantineRepeatedFailedIp),
            "refresh_health_checks" => Some(Self::RefreshHealthChecks),
            "rotate_pairing_code" => Some(Self::RotatePairingCode),
            "suspend_suspicious_session" => Some(Self::SuspendSuspiciousSession),
            "revoke_trusted_device" => Some(Self::RevokeTrustedDevice),
            "rotate_server_tls_certificate" => Some(Self::RotateServerTlsCertificate),
            "restart_subsystem" => Some(Self::RestartSubsystem),
            "apply_verified_source_patch" => Some(Self::ApplyVerifiedSourcePatch),
            "unlock_smarthub_door" => Some(Self::UnlockSmartHubDoor),
            "disarm_smarthub_alarm" => Some(Self::DisarmSmartHubAlarm),
            "delete_media_library_files" => Some(Self::DeleteMediaLibraryFiles),
            _ => None,
        }
    }

    pub fn risk_level(&self) -> RiskLevel {
        match self {
            Self::ExpireStaleSessions
            | Self::TightenRateLimitWindow
            | Self::TriggerEncryptedBackup
            | Self::QuarantineRepeatedFailedIp
            | Self::RefreshHealthChecks => RiskLevel::Low,
            Self::RotatePairingCode | Self::SuspendSuspiciousSession => RiskLevel::Medium,
            Self::RevokeTrustedDevice
            | Self::RotateServerTlsCertificate
            | Self::RestartSubsystem
            | Self::ApplyVerifiedSourcePatch => RiskLevel::High,
            Self::UnlockSmartHubDoor
            | Self::DisarmSmartHubAlarm
            | Self::DeleteMediaLibraryFiles => RiskLevel::Critical,
        }
    }

    pub fn is_hard_prohibited(&self) -> bool {
        matches!(
            self,
            Self::UnlockSmartHubDoor | Self::DisarmSmartHubAlarm | Self::DeleteMediaLibraryFiles
        )
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HardwareProfile {
    pub os: String,
    pub arch: String,
    pub cpu_brand: String,
    pub logical_cores: usize,
    pub total_ram_bytes: u64,
    pub total_ram_gb: u32,
    pub apple_metal_supported: bool,
    pub recommended_tier: String,
    pub recommended_model_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RuntimeMetricsSnapshot {
    pub backend_state: String,
    pub active_backend: String,
    pub apple_metal_active: bool,
    pub local_only_enforced: bool,
    pub last_error: Option<String>,
    pub queued_jobs: usize,
    pub max_queue_depth: usize,
    pub completed_jobs: u64,
    pub timed_out_jobs: u64,
    pub cancelled_jobs: u64,
    pub avg_latency_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AuthoritativeJarvisRuntimeStatus {
    pub state: String, // "ready" | "loading" | "installed" | "stopped" | "disabled" | "failed" | "not_installed"
    pub display_state: String,
    pub status_summary: String,
    pub learning_mode: String,
    pub active_model_id: Option<String>,
    pub active_model_name: Option<String>,
    pub apple_metal_active: bool,
    pub runtime_binary_path: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct JarvisStatusReport {
    pub enabled: bool,
    pub autonomy_mode: AutonomyMode,
    pub local_only: bool,
    pub zero_telemetry: bool,
    pub hardware: HardwareProfile,
    pub runtime: RuntimeMetricsSnapshot,
    pub active_model_id: Option<String>,
    pub verified_models_count: usize,
    pub baseline_confidence: f64,
    pub learning_phase: bool,
    pub open_events_count: usize,
    pub pending_remediations_count: usize,
    pub unread_notifications_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatCitation {
    pub source: String,
    pub excerpt: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct JarvisChatReply {
    pub conversation_id: String,
    pub message_id: String,
    pub reply: String,
    pub backend_used: String,
    pub ai_generated: bool,
    pub response_mode: String,
    pub model_id: Option<String>,
    pub autonomy_mode: AutonomyMode,
    pub citations: Vec<ChatCitation>,
    pub proposed_remediation_id: Option<String>,
    pub latency_ms: i64,
}

use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Error, Debug)]
pub enum SmartHubError {
    #[error("Database error: {0}")]
    Db(#[from] aura_db::DbError),
    #[error("Security / vault error: {0}")]
    Guard(#[from] aura_guard::GuardError),
    #[error("SmartHub is not configured")]
    NotConfigured,
    #[error("Invalid Home Assistant URL or configuration: {0}")]
    InvalidConfig(String),
    #[error("Home Assistant authentication failed")]
    InvalidToken,
    #[error("Home Assistant unreachable: {0}")]
    Unreachable(String),
    #[error("Entity '{0}' not found or unavailable")]
    EntityNotFound(String),
    #[error("Elevated confirmation required for sensitive security device")]
    ElevatedConfirmationRequired,
    #[error("Forbidden: {0}")]
    Forbidden(String),
    #[error("Service call rejected: {0}")]
    ServiceRejected(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MatterSupportStatus {
    pub direct_matter_enabled: bool,
    pub direct_matter_state: String,
    pub direct_matter_runtime_available: bool,
    pub direct_matter_fabric_label: String,
    pub direct_matter_nodes_count: usize,
    pub direct_matter_last_error: Option<String>,
    pub matter_via_home_assistant: String,
    pub matter_via_ha_detected: bool,
    pub matter_entity_count: usize,
    pub thread_border_router_commissioning: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SmartHubStatusView {
    pub enabled: bool,
    pub ha_enabled: bool,
    pub provider: String,
    pub base_url: String,
    pub has_token: bool,
    pub verify_tls: bool,
    pub connection_state: String,
    pub ha_version: Option<String>,
    pub location_name: Option<String>,
    pub rooms_count: usize,
    pub entities_count: usize,
    pub security_sensitive_count: usize,
    pub unavailable_count: usize,
    pub last_sync_at: Option<i64>,
    pub last_error: Option<String>,
    pub matter: MatterSupportStatus,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SmartHubCommandRequest {
    pub action: String,
    #[serde(default)]
    pub parameters: serde_json::Value,
    #[serde(default)]
    pub confirm_sensitive: bool,
    #[serde(default)]
    pub actor: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SmartHubCommandResult {
    pub entity_id: String,
    pub domain: String,
    pub service: String,
    pub executed: bool,
    pub new_state: Option<String>,
    pub message: String,
}

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use thiserror::Error;

pub const SDK_PROTOCOL_VERSION: u32 = 1;
pub const UDP_DISCOVERY_PORT: u16 = 47132;
pub const UDP_DISCOVERY_PROBE: &str = "AURA-DISCOVER|1";

#[derive(Error, Debug)]
pub enum SdkError {
    #[error("Incompatible server protocol version {server_version}; expected {expected}")]
    IncompatibleProtocol { server_version: u32, expected: u32 },
    #[error("SPKI pin mismatch: expected {expected}, got {actual}")]
    PinMismatch { expected: String, actual: String },
    #[error("Cryptographic error: {0}")]
    Crypto(String),
    #[error("Invalid URL or argument: {0}")]
    InvalidInput(String),
    #[error("Serialization error: {0}")]
    Json(#[from] serde_json::Error),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TlsDiscoveryTwin {
    pub port: u16,
    pub pin: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LinkInfoResponse {
    pub server_id: String,
    pub server_name: String,
    #[serde(rename = "type")]
    pub node_type: String,
    pub api: u32,
    pub version: String,
    pub local_only: bool,
    pub zero_telemetry: bool,
    pub tls: TlsDiscoveryTwin,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LinkClaimRequest {
    pub code: String,
    pub application: Option<String>,
    pub device_id: Option<String>,
    pub name: Option<String>,
    #[serde(rename = "type")]
    pub device_type: Option<String>,
    pub public_key_base64: Option<String>,
    #[serde(default)]
    pub capabilities: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ClaimServerInfo {
    pub server_id: String,
    pub server_name: String,
    #[serde(rename = "type")]
    pub node_type: String,
    pub api: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ClaimDeviceInfo {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub device_type: String,
    pub can_stream: bool,
    pub can_remote: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LinkClaimResponse {
    pub status: String,
    pub token: String,
    pub device_id: String,
    pub name: String,
    pub server: ClaimServerInfo,
    pub device: ClaimDeviceInfo,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Envelope {
    pub id: String,
    pub timestamp: i64,
    pub sender_id: String,
    pub target_id: String,
    pub module: String,
    pub action: String,
    #[serde(default)]
    pub payload: serde_json::Value,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reply_to: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AuraSnapshot {
    pub schema_version: i32,
    pub snapshot_id: String,
    pub created_at: i64,
    pub source_app: String,
    pub source_device_id: String,
    pub core: serde_json::Value,
    #[serde(default)]
    pub modules: BTreeMap<String, serde_json::Value>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteCommandRequest {
    pub target_device_id: String,
    pub action: String,
    #[serde(default)]
    pub payload: serde_json::Value,
    pub command_id: Option<String>,
    pub expected_queue_revision: Option<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SmartHubCommandRequest {
    pub action: String,
    #[serde(default)]
    pub parameters: serde_json::Value,
    #[serde(default)]
    pub confirm_sensitive: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct JarvisChatRequest {
    pub message: String,
    pub conversation_id: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NegotiatedCapabilities {
    pub protocol_version: u32,
    pub server_id: String,
    pub server_name: String,
    pub spki_pin: String,
    pub local_only: bool,
    pub zero_telemetry: bool,
}

pub fn negotiate_server_info(info: &LinkInfoResponse) -> Result<NegotiatedCapabilities, SdkError> {
    if info.api != SDK_PROTOCOL_VERSION {
        return Err(SdkError::IncompatibleProtocol {
            server_version: info.api,
            expected: SDK_PROTOCOL_VERSION,
        });
    }
    Ok(NegotiatedCapabilities {
        protocol_version: info.api,
        server_id: info.server_id.clone(),
        server_name: info.server_name.clone(),
        spki_pin: info.tls.pin.clone(),
        local_only: info.local_only,
        zero_telemetry: info.zero_telemetry,
    })
}

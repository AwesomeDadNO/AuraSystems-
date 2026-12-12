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

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CertRenewRequest {
    pub spki_base64: String,
    pub challenge_base64: String,
    pub signature_base64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct EpochValidationResult {
    pub valid: bool,
    pub reason: Option<String>,
    pub next_epoch: u64,
}

/// Validates device certificate epoch monotonicity, expiry, and revocation status.
pub fn validate_certificate_epoch(
    last_epoch: u64,
    presented_epoch: u64,
    not_after_unix: i64,
    now_unix: i64,
    revoked: bool,
) -> EpochValidationResult {
    if revoked {
        return EpochValidationResult {
            valid: false,
            reason: Some("device_revoked".to_string()),
            next_epoch: last_epoch,
        };
    }
    if presented_epoch < last_epoch {
        return EpochValidationResult {
            valid: false,
            reason: Some("epoch_downgrade".to_string()),
            next_epoch: last_epoch,
        };
    }
    if not_after_unix <= now_unix {
        return EpochValidationResult {
            valid: false,
            reason: Some("certificate_expired".to_string()),
            next_epoch: last_epoch,
        };
    }
    EpochValidationResult {
        valid: true,
        reason: None,
        next_epoch: presented_epoch,
    }
}

fn endpoint_priority_rank(raw_url: &str) -> Option<(u8, String)> {
    let parsed = url::Url::parse(raw_url.trim()).ok()?;
    let scheme = parsed.scheme();
    if scheme != "https" && scheme != "http" {
        return None;
    }
    let host = parsed.host_str()?.trim_matches(['[', ']']).to_lowercase();
    if host.is_empty() {
        return None;
    }
    let is_tailscale = host.ends_with(".ts.net") || is_cgnat_ipv4(&host);
    let is_lan = is_private_lan_host(&host);
    let tier = match (is_lan, is_tailscale, scheme == "https") {
        (true, false, true) => 0,
        (true, false, false) => 1,
        (false, false, true) => 2,
        (false, false, false) => 3,
        (_, true, true) => 4,
        (_, true, false) => 5,
    };
    Some((tier, raw_url.trim().trim_end_matches('/').to_string()))
}

fn is_cgnat_ipv4(host: &str) -> bool {
    let Ok(ip) = host.parse::<std::net::Ipv4Addr>() else {
        return false;
    };
    let o = ip.octets();
    o[0] == 100 && (64..=127).contains(&o[1])
}

fn is_private_lan_host(host: &str) -> bool {
    if host == "localhost" || host.ends_with(".local") {
        return true;
    }
    if let Ok(ip) = host.parse::<std::net::IpAddr>() {
        return match ip {
            std::net::IpAddr::V4(v4) => v4.is_loopback() || v4.is_private() || v4.is_link_local(),
            std::net::IpAddr::V6(v6) => v6.is_loopback() || v6.is_unique_local(),
        };
    }
    false
}

/// Deduplicates and sorts candidate endpoints, preferring local LAN HTTPS ahead of Tailscale.
pub fn prioritize_endpoints(endpoints: &[String]) -> Vec<String> {
    let mut ranked: Vec<(u8, usize, String)> = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for (idx, raw) in endpoints.iter().enumerate() {
        if let Some((tier, normalized)) = endpoint_priority_rank(raw) {
            if seen.insert(normalized.clone()) {
                ranked.push((tier, idx, normalized));
            }
        }
    }
    ranked.sort_by_key(|(tier, idx, _)| (*tier, *idx));
    ranked.into_iter().map(|(_, _, url)| url).collect()
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum SyncConflictWinner {
    Local,
    Remote,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct SyncConflictResult {
    pub winner: SyncConflictWinner,
    pub reason: &'static str,
}

/// Deterministic AuraSync V1 conflict resolution:
/// higher `revision` -> higher `updated_at_ms` -> tombstone (`deleted == true`) -> higher `device_id`.
#[allow(clippy::too_many_arguments)]
pub fn resolve_sync_conflict(
    local_rev: i64,
    local_ts_ms: i64,
    local_deleted: bool,
    local_device_id: &str,
    remote_rev: i64,
    remote_ts_ms: i64,
    remote_deleted: bool,
    remote_device_id: &str,
) -> SyncConflictResult {
    if remote_rev != local_rev {
        return if remote_rev > local_rev {
            SyncConflictResult {
                winner: SyncConflictWinner::Remote,
                reason: "higher_revision",
            }
        } else {
            SyncConflictResult {
                winner: SyncConflictWinner::Local,
                reason: "higher_revision",
            }
        };
    }
    if remote_ts_ms != local_ts_ms {
        return if remote_ts_ms > local_ts_ms {
            SyncConflictResult {
                winner: SyncConflictWinner::Remote,
                reason: "newer_timestamp",
            }
        } else {
            SyncConflictResult {
                winner: SyncConflictWinner::Local,
                reason: "newer_timestamp",
            }
        };
    }
    if remote_deleted != local_deleted {
        return if remote_deleted {
            SyncConflictResult {
                winner: SyncConflictWinner::Remote,
                reason: "tombstone_precedence",
            }
        } else {
            SyncConflictResult {
                winner: SyncConflictWinner::Local,
                reason: "tombstone_precedence",
            }
        };
    }
    if remote_device_id.trim() > local_device_id.trim() {
        SyncConflictResult {
            winner: SyncConflictWinner::Remote,
            reason: "device_id_tiebreak",
        }
    } else {
        SyncConflictResult {
            winner: SyncConflictWinner::Local,
            reason: "device_id_tiebreak",
        }
    }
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

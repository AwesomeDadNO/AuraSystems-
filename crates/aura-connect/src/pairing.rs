use aura_guard::{
    generate_p256_keypair, hkdf_sha256, hmac_sha256, p256_ecdh_ephemeral, sha256_bytes,
    spki_pin_base64, GuardError, P256KeyMaterial,
};
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use rand::RngCore;
use ring::agreement;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap};
use std::sync::{Arc, Mutex};
use subtle::ConstantTimeEq;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Platform {
    DesktopMacos,
    DesktopLinux,
    DesktopWindows,
    Android,
    AndroidTv,
    Ios,
    Tvos,
    Server,
    LinuxSpeaker,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum NodeRole {
    Core,
    Client,
    Speaker,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DeviceInfo {
    pub id: String,
    pub name: String,
    pub platform: Platform,
    pub role: NodeRole,
    #[serde(default = "default_proto_ver")]
    pub protocol_version: u32,
    #[serde(default)]
    pub capabilities: BTreeSet<String>,
}

fn default_proto_ver() -> u32 {
    1
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct PairingInitRequest {
    pub client_device: DeviceInfo,
    pub client_public_key_base64: String,
    pub client_nonce_base64: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct PairingChallengeResponse {
    pub pairing_token: String,
    pub host_device: DeviceInfo,
    pub host_public_key_base64: String,
    pub host_nonce_base64: String,
    pub host_proof_base64: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct PairingConfirmRequest {
    pub pairing_token: String,
    pub client_device_id: String,
    pub client_proof_base64: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct PairingCompleteResponse {
    pub accepted: bool,
    pub host_device: Option<DeviceInfo>,
    pub token: Option<String>,
    pub error: Option<String>,
}

#[derive(Clone, Debug)]
pub struct VerifiedP2pPair {
    pub client_device: DeviceInfo,
    pub client_public_key_spki: Vec<u8>,
    pub client_public_key_pin: String,
    pub derived_shared_key: [u8; 32],
}

struct PendingHandover {
    client_device: DeviceInfo,
    client_public_key_spki: Vec<u8>,
    expected_client_proof: [u8; 32],
    derived_shared_key: [u8; 32],
    expires_at_ms: i64,
}

struct ActivePinWindow {
    pin: String,
    expires_at_ms: i64,
    failed_attempts: u32,
    pending: HashMap<String, PendingHandover>,
}

/// Wire-compatible implementation of `AuraConnect/transport/PairingEngine.kt` supporting both
/// direct P2P device-to-device pairing (no AuraServer required) and server-assisted pairing!
#[derive(Clone)]
pub struct P2pPairingEngine {
    host_device: DeviceInfo,
    active: Arc<Mutex<Option<ActivePinWindow>>>,
}

fn now_ms() -> i64 {
    (time::OffsetDateTime::now_utc().unix_timestamp_nanos() / 1_000_000) as i64
}

impl P2pPairingEngine {
    pub fn new(host_device: DeviceInfo) -> Self {
        Self {
            host_device,
            active: Arc::new(Mutex::new(None)),
        }
    }

    pub fn activate_pin(&self, pin: &str, ttl_ms: i64) {
        if let Ok(mut guard) = self.active.lock() {
            *guard = Some(ActivePinWindow {
                pin: pin.trim().to_string(),
                expires_at_ms: now_ms() + ttl_ms,
                failed_attempts: 0,
                pending: HashMap::new(),
            });
        }
    }

    pub fn cancel(&self) {
        if let Ok(mut guard) = self.active.lock() {
            *guard = None;
        }
    }

    pub fn handle_init(&self, req: PairingInitRequest) -> Result<PairingChallengeResponse, String> {
        let mut guard = self.active.lock().map_err(|_| "Mutex poisoned")?;
        let active = guard
            .as_mut()
            .ok_or("No active pairing session on this node")?;
        let now = now_ms();
        if now > active.expires_at_ms {
            *guard = None;
            return Err("Pairing PIN expired".to_string());
        }
        if active.pending.len() >= 16 {
            return Err("Too many concurrent pairing handshakes".to_string());
        }

        let client_spki = BASE64_STD
            .decode(req.client_public_key_base64.trim())
            .map_err(|_| "Invalid base64 client public key")?;
        let client_nonce = BASE64_STD
            .decode(req.client_nonce_base64.trim())
            .map_err(|_| "Invalid base64 client nonce")?;
        if client_nonce.len() < 12 || client_nonce.len() > 64 {
            return Err("Invalid client nonce length".to_string());
        }

        let (host_spki, ecdh_secret) =
            p256_ecdh_ephemeral(&client_spki).map_err(|e| e.to_string())?;
        let host_pub_b64 = BASE64_STD.encode(&host_spki);

        let mut host_nonce = [0u8; 16];
        rand::rngs::OsRng.fill_bytes(&mut host_nonce);

        let pin_auth_key = derive_pin_auth_key(&active.pin, &ecdh_secret);
        let host_proof = compute_pairing_proof(
            &pin_auth_key,
            "host",
            &self.host_device.id,
            &req.client_device.id,
            &host_pub_b64,
            req.client_public_key_base64.trim(),
            &host_nonce,
            &client_nonce,
        );
        let expected_client_proof = compute_pairing_proof(
            &pin_auth_key,
            "client",
            &self.host_device.id,
            &req.client_device.id,
            &host_pub_b64,
            req.client_public_key_base64.trim(),
            &host_nonce,
            &client_nonce,
        );

        let mut salt = Vec::with_capacity(host_nonce.len() + client_nonce.len());
        salt.extend_from_slice(&host_nonce);
        salt.extend_from_slice(&client_nonce);
        let info = format!(
            "auraconnect-v1-pair-key|{}|{}",
            self.host_device.id, req.client_device.id
        );
        let derived_shared_key =
            hkdf_sha256(&ecdh_secret, &salt, info.as_bytes()).map_err(|e| e.to_string())?;

        let mut tok_bytes = [0u8; 16];
        rand::rngs::OsRng.fill_bytes(&mut tok_bytes);
        let pairing_token = BASE64_STD.encode(tok_bytes);

        active.pending.insert(
            pairing_token.clone(),
            PendingHandover {
                client_device: req.client_device,
                client_public_key_spki: client_spki,
                expected_client_proof,
                derived_shared_key,
                expires_at_ms: active.expires_at_ms,
            },
        );

        Ok(PairingChallengeResponse {
            pairing_token,
            host_device: self.host_device.clone(),
            host_public_key_base64: host_pub_b64,
            host_nonce_base64: BASE64_STD.encode(host_nonce),
            host_proof_base64: BASE64_STD.encode(host_proof),
        })
    }

    #[allow(clippy::result_large_err)]
    pub fn handle_confirm(
        &self,
        req: PairingConfirmRequest,
    ) -> Result<VerifiedP2pPair, PairingCompleteResponse> {
        let mut guard = self.active.lock().map_err(|_| PairingCompleteResponse {
            accepted: false,
            host_device: None,
            token: None,
            error: Some("Internal lock error".to_string()),
        })?;
        let active = match guard.as_mut() {
            Some(a) => a,
            None => {
                return Err(PairingCompleteResponse {
                    accepted: false,
                    host_device: None,
                    token: None,
                    error: Some("No active pairing session".to_string()),
                })
            }
        };

        let pending = match active.pending.remove(&req.pairing_token) {
            Some(p) => p,
            None => {
                return Err(PairingCompleteResponse {
                    accepted: false,
                    host_device: None,
                    token: None,
                    error: Some("Unknown or expired pairing token".to_string()),
                })
            }
        };

        if now_ms() > pending.expires_at_ms {
            *guard = None;
            return Err(PairingCompleteResponse {
                accepted: false,
                host_device: None,
                token: None,
                error: Some("Pairing session expired".to_string()),
            });
        }

        if pending.client_device.id != req.client_device_id {
            return Err(PairingCompleteResponse {
                accepted: false,
                host_device: None,
                token: None,
                error: Some("Client device mismatch".to_string()),
            });
        }

        let supplied_proof = match BASE64_STD.decode(req.client_proof_base64.trim()) {
            Ok(b) if b.len() == 32 => b,
            _ => {
                return Err(PairingCompleteResponse {
                    accepted: false,
                    host_device: None,
                    token: None,
                    error: Some("Malformed client proof".to_string()),
                })
            }
        };

        let valid: bool = supplied_proof.ct_eq(&pending.expected_client_proof).into();
        if !valid {
            active.failed_attempts += 1;
            if active.failed_attempts >= 5 {
                *guard = None;
            }
            return Err(PairingCompleteResponse {
                accepted: false,
                host_device: None,
                token: None,
                error: Some("Invalid pairing PIN".to_string()),
            });
        }

        // Single-use PIN consumed!
        *guard = None;
        let pin = spki_pin_base64(&pending.client_public_key_spki);

        Ok(VerifiedP2pPair {
            client_device: pending.client_device,
            client_public_key_spki: pending.client_public_key_spki,
            client_public_key_pin: pin,
            derived_shared_key: pending.derived_shared_key,
        })
    }
}

/// Client-side helper for testing and direct P2P node-to-node pairing without AuraServer!
pub fn client_complete_p2p_challenge(
    pin: &str,
    client_device: &DeviceInfo,
    client_ephemeral_priv: agreement::EphemeralPrivateKey,
    client_pub_b64: &str,
    client_nonce: &[u8],
    challenge: &PairingChallengeResponse,
) -> Result<(PairingConfirmRequest, [u8; 32]), GuardError> {
    let host_spki = BASE64_STD
        .decode(challenge.host_public_key_base64.trim())
        .map_err(|_| GuardError::Crypto("Invalid host SPKI base64".to_string()))?;
    let host_nonce = BASE64_STD
        .decode(challenge.host_nonce_base64.trim())
        .map_err(|_| GuardError::Crypto("Invalid host nonce base64".to_string()))?;
    let host_proof = BASE64_STD
        .decode(challenge.host_proof_base64.trim())
        .map_err(|_| GuardError::Crypto("Invalid host proof base64".to_string()))?;

    // Extract raw 65-byte P-256 point from host SPKI DER (last 65 bytes of standard P-256 SPKI)
    if host_spki.len() < 65 {
        return Err(GuardError::Crypto("Host SPKI too short".to_string()));
    }
    let raw_host_point = &host_spki[host_spki.len() - 65..];
    let peer_pub = agreement::UnparsedPublicKey::new(&agreement::ECDH_P256, raw_host_point);
    let ecdh_secret = agreement::agree_ephemeral(client_ephemeral_priv, &peer_pub, |sec| {
        let mut out = [0u8; 32];
        out.copy_from_slice(sec);
        out
    })
    .map_err(|_| GuardError::Crypto("Client ECDH agreement failed".to_string()))?;

    let auth_key = derive_pin_auth_key(pin, &ecdh_secret);
    let expected_host_proof = compute_pairing_proof(
        &auth_key,
        "host",
        &challenge.host_device.id,
        &client_device.id,
        &challenge.host_public_key_base64,
        client_pub_b64,
        &host_nonce,
        client_nonce,
    );
    let ok: bool = host_proof.ct_eq(&expected_host_proof).into();
    if !ok {
        return Err(GuardError::Crypto(
            "Host pairing proof verification failed".to_string(),
        ));
    }

    let client_proof = compute_pairing_proof(
        &auth_key,
        "client",
        &challenge.host_device.id,
        &client_device.id,
        &challenge.host_public_key_base64,
        client_pub_b64,
        &host_nonce,
        client_nonce,
    );

    let mut salt = Vec::with_capacity(host_nonce.len() + client_nonce.len());
    salt.extend_from_slice(&host_nonce);
    salt.extend_from_slice(client_nonce);
    let info = format!(
        "auraconnect-v1-pair-key|{}|{}",
        challenge.host_device.id, client_device.id
    );
    let shared_key = hkdf_sha256(&ecdh_secret, &salt, info.as_bytes())?;

    let _ = generate_p256_keypair as fn() -> Result<P256KeyMaterial, GuardError>;

    Ok((
        PairingConfirmRequest {
            pairing_token: challenge.pairing_token.clone(),
            client_device_id: client_device.id.clone(),
            client_proof_base64: BASE64_STD.encode(client_proof),
        },
        shared_key,
    ))
}

pub fn derive_pin_auth_key(pin: &str, ecdh_secret: &[u8]) -> [u8; 32] {
    let prefix = format!("auraconnect-pin-v1|{}|", pin.trim());
    let mut input = Vec::with_capacity(prefix.len() + ecdh_secret.len());
    input.extend_from_slice(prefix.as_bytes());
    input.extend_from_slice(ecdh_secret);
    sha256_bytes(&input)
}

#[allow(clippy::too_many_arguments)]
pub fn compute_pairing_proof(
    auth_key: &[u8; 32],
    role_tag: &str,
    host_id: &str,
    client_id: &str,
    host_pub_b64: &str,
    client_pub_b64: &str,
    host_nonce: &[u8],
    client_nonce: &[u8],
) -> [u8; 32] {
    let transcript = format!(
        "{}|{}|{}|{}|{}|{}|{}",
        role_tag,
        host_id,
        client_id,
        host_pub_b64,
        client_pub_b64,
        BASE64_STD.encode(host_nonce),
        BASE64_STD.encode(client_nonce)
    );
    hmac_sha256(auth_key, transcript.as_bytes())
}

pub mod discovery;
pub mod events;
pub mod pairing;
pub mod playback;

pub use discovery::*;
pub use events::*;
pub use pairing::*;
pub use playback::*;

use serde::{Deserialize, Serialize};

/// Wire-compatible envelope from `AuraConnect/model/Envelope.kt`.
#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Envelope {
    #[serde(default = "generate_envelope_id")]
    pub id: String,
    #[serde(default = "now_ms")]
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

fn generate_envelope_id() -> String {
    let mut b = [0u8; 8];
    rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut b);
    format!("msg_{}", hex::encode(b))
}

fn now_ms() -> i64 {
    (time::OffsetDateTime::now_utc().unix_timestamp_nanos() / 1_000_000) as i64
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LinkCodeStartResponse {
    pub status: String,
    pub pairing_code: String,
    pub qr_payload: String,
    pub qr_uri: String,
    pub expires_at: i64,
    pub expires_in_secs: i64,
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
pub struct TlsDiscoveryTwin {
    pub port: u16,
    pub pin: String,
}

/// Exact `/api/v1/link/info` wire schema required by `AuraCoreClient.kt:226-234, 308-310`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LinkInfoResponse {
    pub server_id: String,
    pub server_name: String,
    #[serde(rename = "type")]
    pub node_type: String, // "CORE"
    pub api: u32, // 1
    pub version: String,
    pub local_only: bool,
    pub zero_telemetry: bool,
    pub tls: TlsDiscoveryTwin,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ClaimServerInfo {
    pub server_id: String,
    pub server_name: String,
    #[serde(rename = "type")]
    pub node_type: String, // "CORE"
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

/// Exact `/api/v1/link/claim` wire schema required by `AuraCoreClient.kt:287-291` & `collected-api.md:67-73`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LinkClaimResponse {
    pub status: String,
    pub token: String,
    pub device_id: String,
    pub name: String,
    pub server: ClaimServerInfo,
    pub device: ClaimDeviceInfo,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub backup: Option<serde_json::Value>,
}

/// Exact `/api/auraconnect/hello` wire schema required by `AuraCoreClient.kt:373`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ConnectHelloResponse {
    pub status: String,
    pub protocol: String, // "AuraConnect/1.0"
    pub role: String,     // "core"
    pub server_id: String,
    pub server_name: String,
    pub local_only: bool,
}

/// Builds a connection-complete QR payload containing resolvable address, HTTPS port, SPKI pin, and 6-digit code.
pub fn build_qr_payload(
    server_id: &str,
    server_name: &str,
    host_ip_or_dns: &str,
    https_port: u16,
    spki_pin: &str,
    code: &str,
) -> (String, String) {
    let address = format!("https://{}:{}", host_ip_or_dns, https_port);
    let qr_uri = format!(
        "auraconnect://pair?host={}&port={}&pin={}&server_id={}",
        host_ip_or_dns, https_port, code, server_id
    );
    let json_payload = serde_json::json!({
        "protocol": "auraconnect",
        "version": 1,
        "server_id": server_id,
        "server": server_name,
        "address": address,
        "host": host_ip_or_dns,
        "port": https_port,
        "pin": spki_pin,
        "code": code,
        "uri": qr_uri,
    })
    .to_string();
    (json_payload, qr_uri)
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::Engine;
    use ring::{agreement, rand::SystemRandom};
    use std::collections::BTreeSet;

    #[test]
    fn qr_payload_contains_resolvable_address_pin_and_code() {
        let (payload, uri) = build_qr_payload(
            "core-1234abcd",
            "AuraHome",
            "192.168.1.40",
            8443,
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "482199",
        );
        let parsed: serde_json::Value = serde_json::from_str(&payload).expect("json");
        assert_eq!(parsed["code"], "482199");
        assert_eq!(parsed["address"], "https://192.168.1.40:8443");
        assert!(uri.starts_with("auraconnect://pair?host=192.168.1.40&port=8443&pin=482199"));
    }

    #[test]
    fn test_direct_p2p_ecdh_pin_pairing_without_auraserver() {
        // Two peer devices (e.g. AuraAmp Mobile -> AuraAmp Android TV) pair directly P2P without AuraServer!
        let tv_info = DeviceInfo {
            id: "tv-livingroom".into(),
            name: "Living Room TV".into(),
            platform: Platform::AndroidTv,
            role: NodeRole::Client,
            protocol_version: 1,
            capabilities: BTreeSet::from(["play".into(), "remote".into()]),
        };
        let phone_info = DeviceInfo {
            id: "phone-arnfinn".into(),
            name: "Pixel".into(),
            platform: Platform::Android,
            role: NodeRole::Client,
            protocol_version: 1,
            capabilities: BTreeSet::from(["controller".into()]),
        };

        let host_engine = P2pPairingEngine::new(tv_info);
        host_engine.activate_pin("739204", 300_000);

        let rng = SystemRandom::new();
        let client_priv =
            agreement::EphemeralPrivateKey::generate(&agreement::ECDH_P256, &rng).expect("priv");
        let client_pub = client_priv.compute_public_key().expect("pub");
        let client_spki = aura_guard::encode_p256_spki_der(client_pub.as_ref());
        let client_pub_b64 = base64::engine::general_purpose::STANDARD.encode(&client_spki);
        let client_nonce = [0x42u8; 16];

        let challenge = host_engine
            .handle_init(PairingInitRequest {
                client_device: phone_info.clone(),
                client_public_key_base64: client_pub_b64.clone(),
                client_nonce_base64: base64::engine::general_purpose::STANDARD.encode(client_nonce),
            })
            .expect("init challenge");

        // Wrong PIN fails host proof check on client!
        let rng2 = SystemRandom::new();
        let dummy_priv =
            agreement::EphemeralPrivateKey::generate(&agreement::ECDH_P256, &rng2).expect("d");
        assert!(client_complete_p2p_challenge(
            "000000",
            &phone_info,
            dummy_priv,
            &client_pub_b64,
            &client_nonce,
            &challenge
        )
        .is_err());

        // Correct 6-digit PIN succeeds and derives identical 256-bit shared AES-GCM key on both peers!
        let (confirm_req, client_shared_key) = client_complete_p2p_challenge(
            "739204",
            &phone_info,
            client_priv,
            &client_pub_b64,
            &client_nonce,
            &challenge,
        )
        .expect("client challenge ok");

        let verified = host_engine
            .handle_confirm(confirm_req)
            .expect("host confirm ok");
        assert_eq!(verified.derived_shared_key, client_shared_key);
    }

    #[test]
    fn test_playback_queue_revisions_idempotency_capabilities_and_safe_transfer() {
        let bus = EventBus::new(64);
        let mgr = PlaybackSessionManager::new(bus);

        mgr.report_receiver_state(
            "tv-1",
            "p_admin",
            ReceiverStateReport {
                playback_device_id: Some("tv-1".into()),
                media_id: Some("media-track-1".into()),
                title: Some("Northern Lights".into()),
                artist: Some("Aura".into()),
                album: None,
                media_type: Some("audio".into()),
                state: Some(PlaybackState::Playing),
                position_ms: 42_000,
                duration_ms: 180_000,
                queue: Some(vec![]),
                repeat_mode: Some(RepeatMode::All),
                shuffle_mode: Some(true),
                volume_percent: None,
                // Note: tv-1 does NOT advertise "volume" capability
                capabilities: Some(BTreeSet::from([
                    "play".into(),
                    "pause".into(),
                    "queue".into(),
                ])),
            },
        );

        // Volume command rejected when receiver does not advertise "volume" capability
        let vol_err = mgr.dispatch_command(
            Some("phone-1"),
            "p_admin",
            false,
            RemoteCommandRequest {
                command_id: Some("c-vol".into()),
                target_device_id: "tv-1".into(),
                action: "SET_VOLUME".into(),
                expected_queue_revision: None,
                payload: serde_json::json!({"volumePercent": 50}),
            },
        );
        assert_eq!(
            vol_err,
            Err(PlaybackError::UnsupportedCapability("volume".into()))
        );

        // Add to queue increments revision; duplicate command_id is idempotently ignored!
        let add_cmd = RemoteCommandRequest {
            command_id: Some("cmd-unique-1".into()),
            target_device_id: "tv-1".into(),
            action: "ADD_TO_QUEUE".into(),
            expected_queue_revision: None,
            payload: serde_json::json!({"mediaId": "media-track-2", "title": "Next Song"}),
        };
        let ack1 = mgr
            .dispatch_command(Some("phone-1"), "p_admin", false, add_cmd.clone())
            .expect("add1");
        assert!(!ack1.duplicate_ignored);
        let ack2 = mgr
            .dispatch_command(Some("phone-1"), "p_admin", false, add_cmd)
            .expect("add2 dedup");
        assert!(ack2.duplicate_ignored);
        assert_eq!(ack1.queue_revision, ack2.queue_revision);
        assert_eq!(mgr.get_device_session("tv-1").expect("s").queue.len(), 1);

        // Safe transfer to offline/unknown speaker fails WITHOUT stopping `tv-1`!
        let bad_transfer = mgr.dispatch_command(
            Some("phone-1"),
            "p_admin",
            false,
            RemoteCommandRequest {
                command_id: Some("cmd-xfer-bad".into()),
                target_device_id: "speaker-missing".into(),
                action: "TRANSFER_PLAYBACK".into(),
                expected_queue_revision: None,
                payload: serde_json::json!({"sourceDeviceId": "tv-1"}),
            },
        );
        assert!(matches!(
            bad_transfer,
            Err(PlaybackError::TransferTargetUnavailable(_))
        ));
        assert_eq!(
            mgr.get_device_session("tv-1")
                .expect("tv still playing")
                .playback_state,
            PlaybackState::Playing
        );

        // Register speaker-1 online, then transfer preserves media, position, queue, repeat & shuffle!
        mgr.report_receiver_state(
            "speaker-1",
            "p_admin",
            ReceiverStateReport {
                playback_device_id: Some("speaker-1".into()),
                media_id: None,
                title: None,
                artist: None,
                album: None,
                media_type: None,
                state: Some(PlaybackState::Idle),
                position_ms: 0,
                duration_ms: 0,
                queue: None,
                repeat_mode: None,
                shuffle_mode: None,
                volume_percent: Some(60),
                capabilities: Some(BTreeSet::from([
                    "play".into(),
                    "pause".into(),
                    "volume".into(),
                    "audio_only".into(),
                ])),
            },
        );

        mgr.dispatch_command(
            Some("phone-1"),
            "p_admin",
            false,
            RemoteCommandRequest {
                command_id: Some("cmd-xfer-ok".into()),
                target_device_id: "speaker-1".into(),
                action: "TRANSFER_PLAYBACK".into(),
                expected_queue_revision: None,
                payload: serde_json::json!({"sourceDeviceId": "tv-1"}),
            },
        )
        .expect("transfer succeeds");

        let spk = mgr.get_device_session("speaker-1").expect("spk");
        assert_eq!(spk.position_ms, 42_000);
        assert_eq!(spk.queue.len(), 1);
        assert_eq!(spk.repeat_mode, RepeatMode::All);
        assert!(spk.shuffle_mode);
        assert_eq!(
            mgr.get_device_session("tv-1")
                .expect("tv paused")
                .playback_state,
            PlaybackState::Paused
        );
    }
}

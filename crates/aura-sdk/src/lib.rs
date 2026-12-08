pub mod client;
pub mod crypto;
pub mod ffi;
pub mod protocol;
pub mod session;

pub use client::*;
pub use crypto::*;
pub use protocol::*;
pub use session::*;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_p256_identity_spki_pin_and_signature_roundtrip() {
        let id = generate_p256_device_identity().expect("generate identity");
        assert_eq!(id.spki_pin.len(), 44);
        let msg = b"aura-pairing-challenge-v1";
        let sig = sign_p256_message(&id.pkcs8_base64, msg).expect("sign");
        let valid =
            verify_p256_spki_signature(&id.public_key_spki_base64, msg, &sig).expect("verify");
        assert!(valid);
    }

    #[test]
    fn test_protocol_negotiation_and_request_builders() {
        let info = LinkInfoResponse {
            server_id: "core-1".to_string(),
            server_name: "Aura Home".to_string(),
            node_type: "CORE".to_string(),
            api: 1,
            version: "0.1.0".to_string(),
            local_only: true,
            zero_telemetry: true,
            tls: TlsDiscoveryTwin {
                port: 8443,
                pin: "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=".to_string(),
            },
        };
        let cap = negotiate_server_info(&info).expect("negotiate");
        assert_eq!(cap.protocol_version, 1);

        let client = AuraSdkClient::new("https://192.168.1.10:8443")
            .expect("client")
            .with_token("ac_test_token")
            .with_profile("p_admin");

        let stream_req = client.build_media_stream_request("track-1", 0, Some(65535));
        assert_eq!(
            stream_req.headers.get("Range").map(String::as_str),
            Some("bytes=0-65535")
        );

        let sh_req = client
            .build_smarthub_command_request(
                "light.kitchen",
                &SmartHubCommandRequest {
                    action: "turn_on".to_string(),
                    parameters: serde_json::json!({}),
                    confirm_sensitive: false,
                },
            )
            .expect("smarthub req");
        assert!(sh_req
            .url
            .ends_with("/api/v1/smarthub/devices/light.kitchen/command"));
    }

    #[test]
    fn test_sse_parser_and_backoff() {
        let raw = "id: 42\nevent: smarthub.state_changed\ndata: {\"entity_id\":\"light.kitchen\",\"state\":\"on\"}\n\n";
        let parsed = parse_sse_frame(raw).expect("sse");
        assert_eq!(parsed.id.as_deref(), Some("42"));
        assert_eq!(parsed.event, "smarthub.state_changed");

        let mut backoff = ReconnectBackoff::new(500, 4000);
        assert_eq!(backoff.next_delay_ms(), 500);
        assert_eq!(backoff.next_delay_ms(), 1000);
        assert_eq!(backoff.next_delay_ms(), 2000);
        assert_eq!(backoff.next_delay_ms(), 4000);
        backoff.reset();
        assert_eq!(backoff.next_delay_ms(), 500);
    }
}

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
    use base64::Engine;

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

    #[test]
    fn test_p2_1_security_epoch_endpoint_priority_and_ffi() {
        use std::ffi::{CStr, CString};

        assert!(AuraSdkClient::new_secure("http://192.168.1.10:8989").is_err());
        let secure = AuraSdkClient::new_secure("https://192.168.1.10:8443")
            .expect("https client")
            .with_token("ac_tok_123");

        let id = generate_p256_device_identity().expect("identity");
        let pin_c = CString::new(id.spki_pin.clone()).unwrap();
        let spki_c = CString::new(id.public_key_spki_base64.clone()).unwrap();
        let wrong_pin = CString::new("BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=").unwrap();
        unsafe {
            assert_eq!(
                ffi::aura_sdk_verify_spki_pin(pin_c.as_ptr(), spki_c.as_ptr()),
                1
            );
            assert_eq!(
                ffi::aura_sdk_verify_spki_pin(wrong_pin.as_ptr(), spki_c.as_ptr()),
                0
            );
        }

        let challenge_b64 = base64::engine::general_purpose::STANDARD.encode(b"challenge-p21");
        let base_c = CString::new("https://192.168.1.10:8443").unwrap();
        let tok_c = CString::new("ac_tok_123").unwrap();
        let pkcs8_c = CString::new(id.pkcs8_base64.clone()).unwrap();
        let ch_c = CString::new(challenge_b64.clone()).unwrap();
        unsafe {
            let ptr = ffi::aura_sdk_build_cert_renew_request_json(
                base_c.as_ptr(),
                tok_c.as_ptr(),
                pkcs8_c.as_ptr(),
                spki_c.as_ptr(),
                ch_c.as_ptr(),
            );
            let raw = CStr::from_ptr(ptr).to_string_lossy().into_owned();
            ffi::aura_sdk_free_string(ptr);
            let val: serde_json::Value = serde_json::from_str(&raw).expect("renew json");
            assert_eq!(
                val["url"],
                "https://192.168.1.10:8443/api/auraguard/certificate/renew"
            );
            let body: CertRenewRequest =
                serde_json::from_str(val["body_json"].as_str().unwrap()).unwrap();
            assert!(verify_p256_spki_signature(
                &id.public_key_spki_base64,
                b"challenge-p21",
                &body.signature_base64
            )
            .unwrap());

            let bad_sig_c = CString::new("AAAA").unwrap();
            assert_eq!(
                ffi::aura_sdk_verify_p256_signature(
                    spki_c.as_ptr(),
                    ch_c.as_ptr(),
                    bad_sig_c.as_ptr()
                ),
                0
            );
            let malformed_sig_c = CString::new("%%%bad-base64%%%").unwrap();
            assert_eq!(
                ffi::aura_sdk_verify_p256_signature(
                    spki_c.as_ptr(),
                    ch_c.as_ptr(),
                    malformed_sig_c.as_ptr()
                ),
                -1
            );
        }

        assert!(validate_certificate_epoch(2, 3, 2_000_000_000, 1_700_000_000, false).valid);
        assert_eq!(
            validate_certificate_epoch(3, 2, 2_000_000_000, 1_700_000_000, false)
                .reason
                .as_deref(),
            Some("epoch_downgrade")
        );
        assert_eq!(
            validate_certificate_epoch(2, 2, 1_600_000_000, 1_700_000_000, false)
                .reason
                .as_deref(),
            Some("certificate_expired")
        );
        assert_eq!(
            validate_certificate_epoch(2, 3, 2_000_000_000, 1_700_000_000, true)
                .reason
                .as_deref(),
            Some("device_revoked")
        );

        let hello = secure.build_hello_request().expect("hello");
        assert!(hello.url.ends_with("/api/auraconnect/hello"));
        let me = secure.build_link_me_request().expect("me");
        assert!(me.url.ends_with("/api/v1/link/me"));

        let prioritized = prioritize_endpoints(&[
            "https://auraserver.tail6f1818.ts.net:8443".to_string(),
            "https://100.77.182.107:8443".to_string(),
            "https://192.168.1.10:8443".to_string(),
            "https://192.168.1.10:8443/".to_string(),
        ]);
        assert_eq!(
            prioritized,
            vec![
                "https://192.168.1.10:8443",
                "https://auraserver.tail6f1818.ts.net:8443",
                "https://100.77.182.107:8443",
            ]
        );
    }

    #[test]
    fn test_p3_p4_sync_conflict_and_music_builders() {
        assert_eq!(
            resolve_sync_conflict(5, 1000, false, "dev-a", 6, 900, false, "dev-b").winner,
            SyncConflictWinner::Remote
        );
        assert_eq!(
            resolve_sync_conflict(6, 1200, false, "dev-a", 6, 1100, true, "dev-b").winner,
            SyncConflictWinner::Local
        );
        assert_eq!(
            resolve_sync_conflict(6, 1200, false, "dev-a", 6, 1200, true, "dev-a").winner,
            SyncConflictWinner::Remote
        );

        let secure = AuraSdkClient::new_secure("https://192.168.1.10:8443")
            .expect("https client")
            .with_token("ac_tok_sync");

        let delta = secure
            .build_sync_delta_request("p_admin", Some(12), 250)
            .expect("delta");
        assert!(delta
            .url
            .ends_with("/api/v1/sync?profile_id=p_admin&limit=250&since_revision=12"));
        assert_eq!(
            delta.headers.get("X-Profile-ID").map(String::as_str),
            Some("p_admin")
        );

        let dispatch = secure
            .build_sync_dispatch_request(
                "p_admin",
                "dev-1",
                "sync",
                "like",
                r#"{"entityId":"tr_1","liked":true}"#,
                1765276200000,
            )
            .expect("dispatch");
        assert!(dispatch.url.ends_with("/api/auraconnect/dispatch"));
        let env: Envelope = serde_json::from_str(dispatch.body_json.as_deref().unwrap()).unwrap();
        assert_eq!(env.module, "sync");
        assert_eq!(env.action, "like");

        let lib_tracks = secure
            .build_library_tracks_request(Some("Sleep Token"), Some("Metal"), 50, 100)
            .expect("tracks");
        assert!(lib_tracks
            .url
            .contains("/api/library/tracks?limit=50&offset=100"));

        let lib_stream = secure
            .build_library_stream_request("tr_123", Some("bytes=0-65535"))
            .expect("stream");
        assert_eq!(
            lib_stream.headers.get("Range").map(String::as_str),
            Some("bytes=0-65535")
        );
    }
}

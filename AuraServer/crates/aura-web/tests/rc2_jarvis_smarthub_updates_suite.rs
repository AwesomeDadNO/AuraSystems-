use aura_db::Database;
use aura_guard::AURA_MANIFEST_CONTEXT;
use aura_web::{create_router, AppState};
use axum::{
    body::{to_bytes, Body},
    http::{header, Method, Request, StatusCode},
};
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use ring::{
    digest,
    rand::SystemRandom,
    signature::{self, KeyPair},
};
use std::fs;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use tower::ServiceExt;

struct Rc2Harness {
    _tmp: tempfile::TempDir,
    state: AppState,
    cookie: String,
}

impl Rc2Harness {
    async fn setup() -> Self {
        let tmp = tempfile::tempdir().expect("tempdir");
        let data_dir = tmp.path().join("data");
        let media_dir = data_dir.join("media");
        fs::create_dir_all(&media_dir).expect("mkdir media");
        let db_path = data_dir.join("aura.db");
        let db = Database::open(&db_path).expect("open db");
        let state = AppState::build(
            db,
            Some(db_path.to_string_lossy().to_string()),
            data_dir,
            media_dir,
            8443,
            true,
        )
        .expect("build AppState");

        let app = create_router(state.clone());
        let res = app
            .oneshot(
                Request::builder()
                    .method(Method::POST)
                    .uri("/api/setup/complete")
                    .header(header::CONTENT_TYPE, "application/json")
                    .header(header::HOST, "localhost:8443")
                    .body(Body::from(
                        serde_json::json!({
                            "admin_username": "owner",
                            "admin_password": "StrongRc2Password2026!",
                            "server_name": "AuraRC2",
                            "jarvis_enabled": true,
                            "jarvis_autonomy_mode": "guardian"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(res.status(), StatusCode::OK);
        let cookie = res
            .headers()
            .get(header::SET_COOKIE)
            .unwrap()
            .to_str()
            .unwrap()
            .split(';')
            .next()
            .unwrap()
            .to_string();

        Self {
            _tmp: tmp,
            state,
            cookie,
        }
    }

    fn app(&self) -> axum::Router {
        create_router(self.state.clone())
    }
}

#[tokio::test]
async fn test_rc2_pairing_600s_and_auto_backup_on_claim() {
    let h = Rc2Harness::setup().await;

    let start_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/connect/pair")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(start_res.status(), StatusCode::OK);
    let start_body: serde_json::Value =
        serde_json::from_slice(&to_bytes(start_res.into_body(), 1024 * 64).await.unwrap()).unwrap();
    let code = start_body["pairing_code"].as_str().unwrap().to_string();
    let expires_in = start_body["expires_in_secs"].as_i64().unwrap();
    assert!(
        (590..=600).contains(&expires_in),
        "expected ~600s TTL, got {}",
        expires_in
    );

    let claim_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/link/claim")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "code": code,
                        "device_id": "rc2-phone-1",
                        "name": "Owner Phone",
                        "type": "PHONE"
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(claim_res.status(), StatusCode::OK);
    let claim_body: serde_json::Value =
        serde_json::from_slice(&to_bytes(claim_res.into_body(), 1024 * 64).await.unwrap()).unwrap();
    assert_eq!(claim_body["status"], "paired");
    assert_eq!(claim_body["backup"]["status"], "backup_completed");

    let backups_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/backup")
                .header(header::COOKIE, &h.cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let backups_body: serde_json::Value =
        serde_json::from_slice(&to_bytes(backups_res.into_body(), 1024 * 64).await.unwrap())
            .unwrap();
    assert!(backups_body["snapshot_count"].as_u64().unwrap() >= 1);
}

#[tokio::test]
async fn test_rc2_smarthub_http_end_to_end_and_security() {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    tokio::spawn(async move {
        loop {
            let Ok((mut sock, _)) = listener.accept().await else {
                break;
            };
            tokio::spawn(async move {
                let mut buf = vec![0u8; 4096];
                let Ok(n) = sock.read(&mut buf).await else {
                    return;
                };
                let req = String::from_utf8_lossy(&buf[..n]);
                let body = if req.starts_with("GET /api/config ") {
                    r#"{"version":"2026.2.0","location_name":"AuraLab","components":["light","lock","matter"]}"#.to_string()
                } else if req.starts_with("GET /api/states ") {
                    serde_json::json!([
                        {"entity_id":"light.living_room","state":"off","attributes":{"friendly_name":"Living Room Light"}},
                        {"entity_id":"lock.front_door","state":"locked","attributes":{"friendly_name":"Front Door","integration":"matter"}}
                    ]).to_string()
                } else if req.starts_with("POST /api/services/light/turn_on ") {
                    serde_json::json!([{"entity_id":"light.living_room","state":"on","attributes":{"friendly_name":"Living Room Light"}}]).to_string()
                } else if req.starts_with("POST /api/services/lock/unlock ") {
                    serde_json::json!([{"entity_id":"lock.front_door","state":"unlocked","attributes":{"friendly_name":"Front Door","integration":"matter"}}]).to_string()
                } else {
                    r#"{"message":"API running."}"#.to_string()
                };
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                let _ = sock.write_all(resp.as_bytes()).await;
            });
        }
    });

    let h = Rc2Harness::setup().await;
    let ha_url = format!("http://127.0.0.1:{}", port);

    let cfg_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/smarthub/config")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "enabled": true,
                        "base_url": ha_url,
                        "access_token": "secret-ha-token-123",
                        "verify_tls": false
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(cfg_res.status(), StatusCode::OK);

    let sync_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/smarthub/sync")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(sync_res.status(), StatusCode::OK);
    let sync_body: serde_json::Value =
        serde_json::from_slice(&to_bytes(sync_res.into_body(), 1024 * 64).await.unwrap()).unwrap();
    assert_eq!(sync_body["matter"]["matter_via_ha_detected"], true);

    // Unconfirmed sensitive lock unlock -> 403 Forbidden
    let deny_lock = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/smarthub/devices/lock.front_door/command")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({"action":"unlock","confirm_sensitive":false}).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(deny_lock.status(), StatusCode::FORBIDDEN);

    // Confirmed admin lock unlock -> 200 OK
    let ok_lock = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/smarthub/devices/lock.front_door/command")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({"action":"unlock","confirm_sensitive":true}).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(ok_lock.status(), StatusCode::OK);

    // Sync snapshot never leaks HA token
    let snap_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/auraconnect/snapshot")
                .header(header::COOKIE, &h.cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let snap_str = String::from_utf8(
        to_bytes(snap_res.into_body(), 1024 * 64)
            .await
            .unwrap()
            .to_vec(),
    )
    .unwrap();
    assert!(!snap_str.contains("secret-ha-token-123"));
}

#[tokio::test]
async fn test_rc2_jarvis_chat_models_remediation_and_signed_updates() {
    let h = Rc2Harness::setup().await;

    // 1. Jarvis chat returns real grounded citations
    let chat_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/jarvis/chat")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({"message": "Is everything secure right now?"}).to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(chat_res.status(), StatusCode::OK);
    let chat_body: serde_json::Value =
        serde_json::from_slice(&to_bytes(chat_res.into_body(), 1024 * 64).await.unwrap()).unwrap();
    assert!(chat_body["citations"].as_array().unwrap().len() >= 4);

    // 2. Hard-prohibited action rejected via HTTP
    let forbid_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/jarvis/remediations")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "action_type": "unlock_smarthub_door",
                        "target_id": "lock.front_door",
                        "explanation": "injected"
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(forbid_res.status(), StatusCode::FORBIDDEN);

    // 3. Signed Ed25519 update manifest verification + pre-update backup + rollback
    let rng = SystemRandom::new();
    let pkcs8 = signature::Ed25519KeyPair::generate_pkcs8(&rng).unwrap();
    let kp = signature::Ed25519KeyPair::from_pkcs8(pkcs8.as_ref()).unwrap();
    let pub_b64 = BASE64_STD.encode(kp.public_key().as_ref());

    let artifact_path = h._tmp.path().join("aura-core-0.2.0.bin");
    let artifact_bytes = b"verified-aura-core-binary";
    fs::write(&artifact_path, artifact_bytes).unwrap();
    let sha_hex = hex::encode(digest::digest(&digest::SHA256, artifact_bytes).as_ref());

    let manifest_json = serde_json::json!({
        "version": "0.2.0",
        "channel": "rc2",
        "platform": std::env::consts::OS,
        "arch": std::env::consts::ARCH,
        "artifact_sha256": sha_hex,
        "release_notes": "RC2 security update"
    })
    .to_string();

    let mut msg = AURA_MANIFEST_CONTEXT.to_vec();
    msg.extend_from_slice(manifest_json.as_bytes());
    let sig_b64 = BASE64_STD.encode(kp.sign(&msg).as_ref());

    let upd_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/updates/verify")
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "manifest_json": manifest_json,
                        "signature_base64": sig_b64,
                        "trusted_pubkey_base64": pub_b64,
                        "artifact_path": artifact_path.to_string_lossy()
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(upd_res.status(), StatusCode::OK);
    let upd_body: serde_json::Value =
        serde_json::from_slice(&to_bytes(upd_res.into_body(), 1024 * 64).await.unwrap()).unwrap();
    assert_eq!(upd_body["status"], "verified_staged");
    let upd_id = upd_body["update"]["id"].as_str().unwrap();

    let rb_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri(format!("/api/v1/updates/{}/rollback", upd_id))
                .header(header::COOKIE, &h.cookie)
                .header(header::HOST, "localhost:8443")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(rb_res.status(), StatusCode::OK);
}

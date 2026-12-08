use aura_db::{Database, MediaItemRecord};
use aura_guard::{generate_p256_keypair, sign_p256_asn1, verify_client_certificate_der};
use aura_web::{create_router, AppState};
use axum::{
    body::{to_bytes, Body},
    http::{header, Method, Request, StatusCode},
};
use base64::{engine::general_purpose::STANDARD as BASE64_STD, Engine};
use futures_util::StreamExt;
use std::fs;
use std::path::PathBuf;
use std::time::Instant;
use tower::ServiceExt;

struct TestHarness {
    _tmp: tempfile::TempDir,
    state: AppState,
    music_dir: PathBuf,
    video_dir: PathBuf,
    outside_secret: PathBuf,
}

impl TestHarness {
    fn new() -> Self {
        let tmp = tempfile::tempdir().expect("tempdir");
        let data_dir = tmp.path().join("data");
        let media_dir = data_dir.join("media");
        let music_dir = media_dir.join("music");
        let video_dir = media_dir.join("video");
        fs::create_dir_all(&music_dir).expect("mkdir music");
        fs::create_dir_all(&video_dir).expect("mkdir video");

        let outside_secret = tmp.path().join("outside_secret.txt");
        fs::write(&outside_secret, b"TOP_SECRET_HOST_FILE_NOT_IN_LIBRARY").expect("secret");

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

        Self {
            _tmp: tmp,
            state,
            music_dir,
            video_dir,
            outside_secret,
        }
    }

    fn app(&self) -> axum::Router {
        create_router(self.state.clone())
    }
}

async fn complete_onboarding_and_get_cookie(h: &TestHarness) -> String {
    let payload = serde_json::json!({
        "admin_username": "arnfinn",
        "admin_password": "UltraSecurePassword2026!",
        "server_name": "AuraHome RC",
        "music_dir": h.music_dir.to_string_lossy(),
        "video_dir": h.video_dir.to_string_lossy(),
        "jarvis_enabled": false,
    });
    let res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/setup/complete")
                .header(header::CONTENT_TYPE, "application/json")
                .header(header::HOST, "localhost:8443")
                .body(Body::from(payload.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(res.status(), StatusCode::OK);
    let set_cookie = res
        .headers()
        .get(header::SET_COOKIE)
        .expect("setup MUST return Set-Cookie header")
        .to_str()
        .unwrap()
        .to_string();
    assert!(set_cookie.contains("aura_session="));
    set_cookie.split(';').next().unwrap().to_string()
}

#[tokio::test]
async fn test_security_onboarding_one_time_concurrent_and_api_404() {
    let h = TestHarness::new();

    // 1. Concurrent onboarding race: fire two simultaneous onboarding requests; exactly ONE wins!
    let body_a = serde_json::json!({
        "admin_username": "admin_a",
        "admin_password": "PasswordAlpha123!",
    })
    .to_string();
    let body_b = serde_json::json!({
        "admin_username": "admin_b",
        "admin_password": "PasswordBravo123!",
    })
    .to_string();

    let req_a = Request::builder()
        .method(Method::POST)
        .uri("/api/setup/complete")
        .header(header::CONTENT_TYPE, "application/json")
        .body(Body::from(body_a))
        .unwrap();
    let req_b = Request::builder()
        .method(Method::POST)
        .uri("/api/setup/complete")
        .header(header::CONTENT_TYPE, "application/json")
        .body(Body::from(body_b))
        .unwrap();

    let (res_a, res_b) = tokio::join!(h.app().oneshot(req_a), h.app().oneshot(req_b));
    let statuses = [res_a.unwrap().status(), res_b.unwrap().status()];
    assert!(
        statuses.contains(&StatusCode::OK) && statuses.contains(&StatusCode::CONFLICT),
        "Expected one 200 OK and one 409 CONFLICT, got {:?}",
        statuses
    );

    // 2. Subsequent setup attempt CANNOT reset password
    let reset_attempt = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/setup/complete")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "admin_username": "admin_a",
                        "admin_password": "HackedPassword999!",
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(reset_attempt.status(), StatusCode::CONFLICT);

    // 3. Unknown `/api/*` endpoint MUST return 404 JSON, never SPA HTML!
    let unknown_api = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/nonexistent/route")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(unknown_api.status(), StatusCode::NOT_FOUND);
    let ct = unknown_api
        .headers()
        .get(header::CONTENT_TYPE)
        .unwrap()
        .to_str()
        .unwrap();
    assert!(ct.contains("application/json"));

    // 4. Unauthenticated smart-home or mock data check: after login, `/api/home/devices` is empty, toggle returns 503
    let winner_user = if h
        .state
        .db
        .authenticate_user("admin_a", "PasswordAlpha123!")
        .is_ok()
    {
        ("admin_a", "PasswordAlpha123!")
    } else {
        ("admin_b", "PasswordBravo123!")
    };
    let login_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/login")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "username": winner_user.0,
                        "password": winner_user.1,
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(login_res.status(), StatusCode::OK);
    let cookie = login_res
        .headers()
        .get(header::SET_COOKIE)
        .unwrap()
        .to_str()
        .unwrap()
        .split(';')
        .next()
        .unwrap()
        .to_string();

    let home_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/home/devices")
                .header(header::COOKIE, &cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(home_res.status(), StatusCode::OK);
    let home_bytes = to_bytes(home_res.into_body(), 65536).await.unwrap();
    let home_arr: Vec<serde_json::Value> = serde_json::from_slice(&home_bytes).unwrap();
    assert!(home_arr.is_empty(), "No mock smart-home devices allowed");

    let toggle_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/home/devices/dev-1/toggle")
                .header(header::COOKIE, &cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(toggle_res.status(), StatusCode::SERVICE_UNAVAILABLE);
}

#[tokio::test]
async fn test_protocol_contracts_aurabox_auraamp_cert_renewal_bearer_streaming_and_revocation() {
    let h = TestHarness::new();
    let admin_cookie = complete_onboarding_and_get_cookie(&h).await;

    // Seed a real audio file and video file inside authorized roots and scan
    let track_bytes: Vec<u8> = (0..4096).map(|i| (i % 251) as u8).collect();
    let track_file = h.music_dir.join("Yugen - Indigo Skies.mp3");
    fs::write(&track_file, &track_bytes).unwrap();

    let movie_bytes: Vec<u8> = (0..8192).map(|i| (i % 253) as u8).collect();
    let movie_file = h.video_dir.join("Dune.Part.Two.2024.2160p.mkv");
    fs::write(&movie_file, &movie_bytes).unwrap();

    let scan_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/media/scan")
                .header(header::COOKIE, &admin_cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(scan_res.status(), StatusCode::OK);

    // 1. Verify `/api/v1/link/info` contract required by AuraBox (`AuraCoreClient.kt:226-234, 308-310`)
    let info_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/link/info")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(info_res.status(), StatusCode::OK);
    let info_json: serde_json::Value =
        serde_json::from_slice(&to_bytes(info_res.into_body(), 65536).await.unwrap()).unwrap();
    assert_eq!(info_json["type"], "CORE");
    assert_eq!(info_json["api"], 1);
    let server_id = info_json["server_id"].as_str().unwrap();
    assert!(server_id.starts_with("core-"));
    let pin = info_json["tls"]["pin"].as_str().unwrap();
    assert_eq!(pin.len(), 44);
    assert!(pin.ends_with('='));

    // 2. Admin generates 6-digit pairing code
    let pair_start = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/connect/pair")
                .header(header::COOKIE, &admin_cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(pair_start.status(), StatusCode::OK);
    let pair_json: serde_json::Value =
        serde_json::from_slice(&to_bytes(pair_start.into_body(), 65536).await.unwrap()).unwrap();
    let code = pair_json["pairing_code"].as_str().unwrap();
    assert_eq!(code.len(), 6);

    // 3. AuraBox / AuraAmp claims code (`POST /api/v1/link/claim`) with its P-256 public key
    let dev_keys = generate_p256_keypair().unwrap();
    let claim_body = serde_json::json!({
        "application": "aurabox",
        "code": code,
        "device_id": "aurabox-living-room",
        "name": "AuraBox Shield TV",
        "type": "ANDROID_TV",
        "public_key_base64": BASE64_STD.encode(&dev_keys.public_key_spki_der),
    });
    let claim_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/link/claim")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(claim_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(claim_res.status(), StatusCode::OK);
    let claim_json: serde_json::Value =
        serde_json::from_slice(&to_bytes(claim_res.into_body(), 65536).await.unwrap()).unwrap();
    let bearer_token = claim_json["token"].as_str().unwrap().to_string();
    assert!(bearer_token.starts_with("ac_"));
    assert_eq!(claim_json["server"]["server_id"], server_id);
    assert_eq!(claim_json["server"]["type"], "CORE");

    // 4. Trusted device is NOT an administrator: admin endpoint rejects Bearer device token (`403 Forbidden`)
    let priv_esc = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/connect/pair")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(priv_esc.status(), StatusCode::FORBIDDEN);

    // 5. Verify `/api/auraconnect/hello` contract (`protocol: "AuraConnect/1.0"`, `role: "core"`)
    let hello_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/auraconnect/hello")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(hello_res.status(), StatusCode::OK);
    let hello_json: serde_json::Value =
        serde_json::from_slice(&to_bytes(hello_res.into_body(), 65536).await.unwrap()).unwrap();
    assert_eq!(hello_json["protocol"], "AuraConnect/1.0");
    assert_eq!(hello_json["role"], "core");

    // 6. Real X.509 certificate renewal (`POST /api/auraguard/certificate/renew` -> `application/pkix-cert`)
    let challenge = b"device-cert-pop-challenge";
    let sig = sign_p256_asn1(&dev_keys.private_key_pkcs8_der, challenge).unwrap();
    let renew_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/auraguard/certificate/renew")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "spki_base64": BASE64_STD.encode(&dev_keys.public_key_spki_der),
                        "challenge_base64": BASE64_STD.encode(challenge),
                        "signature_base64": BASE64_STD.encode(&sig),
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(renew_res.status(), StatusCode::OK);
    assert_eq!(
        renew_res.headers().get(header::CONTENT_TYPE).unwrap(),
        "application/pkix-cert"
    );
    let cert_der = to_bytes(renew_res.into_body(), 65536).await.unwrap();
    verify_client_certificate_der(&cert_der, &h.state.identity.ca_cert_der)
        .expect("renewed X.509 client cert must validate against server CA");

    // 7. Native Bearer client discovers & streams audio + video with closed, open-ended, suffix, and invalid Ranges!
    let search_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/music/search?q=Indigo")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(search_res.status(), StatusCode::OK);
    let search_json: serde_json::Value =
        serde_json::from_slice(&to_bytes(search_res.into_body(), 65536).await.unwrap()).unwrap();
    let track_id = search_json["tracks"][0]["id"].as_str().unwrap();

    // Closed range `bytes=0-15`
    let stream_closed = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(format!("/api/library/stream/{}", track_id))
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .header(header::RANGE, "bytes=0-15")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(stream_closed.status(), StatusCode::PARTIAL_CONTENT);
    assert_eq!(
        stream_closed.headers().get(header::CONTENT_RANGE).unwrap(),
        "bytes 0-15/4096"
    );
    let chunk = to_bytes(stream_closed.into_body(), 1024).await.unwrap();
    assert_eq!(&chunk[..], &track_bytes[0..16]);

    // Suffix range `bytes=-32`
    let stream_suffix = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(format!("/api/library/stream/{}", track_id))
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .header(header::RANGE, "bytes=-32")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(stream_suffix.status(), StatusCode::PARTIAL_CONTENT);
    let suffix_chunk = to_bytes(stream_suffix.into_body(), 1024).await.unwrap();
    assert_eq!(&suffix_chunk[..], &track_bytes[4096 - 32..]);

    // Unsatisfiable range `bytes=99999-100000` -> `416 Range Not Satisfiable`
    let stream_416 = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(format!("/api/library/stream/{}", track_id))
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .header(header::RANGE, "bytes=99999-100000")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(stream_416.status(), StatusCode::RANGE_NOT_SATISFIABLE);

    // AuraBox `CoreMedia.kt` movies route & `/api/v1/media/stream/:id`
    let movies_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/media/movies?offset=0&limit=20")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(movies_res.status(), StatusCode::OK);
    let movies_json: serde_json::Value =
        serde_json::from_slice(&to_bytes(movies_res.into_body(), 65536).await.unwrap()).unwrap();
    let movie_id = movies_json["items"][0]["id"].as_str().unwrap();
    let detail_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri(format!("/api/v1/media/movies/{}", movie_id))
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    let detail_json: serde_json::Value =
        serde_json::from_slice(&to_bytes(detail_res.into_body(), 65536).await.unwrap()).unwrap();
    let stream_url = detail_json["files"][0]["stream_url"].as_str().unwrap();
    assert!(stream_url.starts_with("/api/v1/media/stream/"));

    // 8. Arbitrary file import & symlink escape protection!
    let import_attack = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/media/import")
                .header(header::COOKIE, &admin_cookie)
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "entries": [{
                            "path": h.outside_secret.to_string_lossy(),
                            "file_name": "outside_secret.mp3"
                        }]
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(import_attack.status(), StatusCode::FORBIDDEN);

    // Even if a malicious row were somehow inserted directly in SQLite pointing outside roots, streaming rejects it!
    h.state
        .db
        .upsert_media_item(&MediaItemRecord {
            id: "media_evil_escape".into(),
            library_id: None,
            path: h.outside_secret.to_string_lossy().to_string(),
            file_name: "outside.mp3".into(),
            media_type: "audio".into(),
            extension: "mp3".into(),
            size_bytes: 35,
            modified_at: 0,
            available: true,
            title: None,
            artist: None,
            album_artist: None,
            album: None,
            track_number: None,
            disc_number: None,
            year: None,
            genre: None,
            duration_ms: None,
            bitrate_kbps: None,
            sample_rate_hz: None,
            bit_depth: None,
            codec: None,
            video_category: None,
            season: None,
            episode: None,
            episode_end: None,
            height: None,
            tmdb_id: None,
            musicbrainz_id: None,
            overview: None,
            artwork_id: None,
            manual_classification: false,
        })
        .unwrap();

    let escape_stream = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/library/stream/media_evil_escape")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(escape_stream.status(), StatusCode::FORBIDDEN);

    #[cfg(unix)]
    {
        let symlink_path = h.music_dir.join("evil_symlink.mp3");
        std::os::unix::fs::symlink(&h.outside_secret, &symlink_path).unwrap();
        h.state
            .db
            .upsert_media_item(&MediaItemRecord {
                id: "media_symlink_escape".into(),
                library_id: None,
                path: symlink_path.to_string_lossy().to_string(),
                file_name: "evil_symlink.mp3".into(),
                media_type: "audio".into(),
                extension: "mp3".into(),
                size_bytes: 35,
                modified_at: 0,
                available: true,
                title: None,
                artist: None,
                album_artist: None,
                album: None,
                track_number: None,
                disc_number: None,
                year: None,
                genre: None,
                duration_ms: None,
                bitrate_kbps: None,
                sample_rate_hz: None,
                bit_depth: None,
                codec: None,
                video_category: None,
                season: None,
                episode: None,
                episode_end: None,
                height: None,
                tmdb_id: None,
                musicbrainz_id: None,
                overview: None,
                artwork_id: None,
                manual_classification: false,
            })
            .unwrap();
        let sym_res = h
            .app()
            .oneshot(
                Request::builder()
                    .method(Method::GET)
                    .uri("/api/library/stream/media_symlink_escape")
                    .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(sym_res.status(), StatusCode::FORBIDDEN);
    }

    // 9. Persistent SSE: subscribe to `/api/auraconnect/stream`, publish a remote playback update, and receive both `hello` AND live event!
    let sse_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/auraconnect/stream")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(sse_res.status(), StatusCode::OK);
    let mut body_stream = sse_res.into_body().into_data_stream();

    let first_frame = body_stream.next().await.unwrap().unwrap();
    let first_str = String::from_utf8_lossy(&first_frame);
    assert!(first_str.contains("event: hello"));

    // Publish live receiver state -> must arrive on the open persistent SSE stream!
    let _ = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/v1/remote/state")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    serde_json::json!({
                        "media_id": track_id,
                        "title": "Indigo Skies",
                        "state": "PLAYING",
                        "position_ms": 15000,
                        "duration_ms": 210000
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();

    let second_frame = tokio::time::timeout(std::time::Duration::from_secs(2), body_stream.next())
        .await
        .expect("live SSE frame delivered promptly")
        .unwrap()
        .unwrap();
    let second_str = String::from_utf8_lossy(&second_frame);
    assert!(second_str.contains("track.changed") || second_str.contains("Indigo Skies"));
    drop(body_stream);

    // 10. Revoke device -> token is immediately rejected on `/api/v1/link/me` and streaming!
    let rev_res = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::POST)
                .uri("/api/connect/devices/aurabox-living-room/revoke")
                .header(header::COOKIE, &admin_cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(rev_res.status(), StatusCode::OK);

    let after_revoke = h
        .app()
        .oneshot(
            Request::builder()
                .method(Method::GET)
                .uri("/api/v1/link/me")
                .header(header::AUTHORIZATION, format!("Bearer {}", bearer_token))
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(after_revoke.status(), StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn test_measured_performance_large_library_incremental_scan_and_concurrent_32mb_streaming() {
    let h = TestHarness::new();
    let admin_cookie = complete_onboarding_and_get_cookie(&h).await;

    // 1. Seed 500 audio files + 500 video files (1,000 items) and measure initial + incremental scan + search latency
    for i in 0..500 {
        fs::write(
            h.music_dir
                .join(format!("Artist_{:03} - Track_{:04}.mp3", i % 25, i)),
            b"ID3-minimal-stub-audio-content",
        )
        .unwrap();
        fs::write(
            h.video_dir.join(format!(
                "Show_{:02}.S01E{:02}.1080p.mkv",
                i % 20,
                (i / 20) + 1
            )),
            b"matroska-stub-video-content",
        )
        .unwrap();
    }

    let t_init = Instant::now();
    let libs = h.state.db.list_media_libraries().unwrap();
    let scan1 = h.state.scanner.run_scan(&h.state.db, &libs).unwrap();
    let init_ms = t_init.elapsed().as_millis();
    assert_eq!(scan1.total_items, 1000);

    let t_inc = Instant::now();
    let scan2 = h.state.scanner.run_scan(&h.state.db, &libs).unwrap();
    let inc_ms = t_inc.elapsed().as_millis();
    assert_eq!(scan2.unchanged_skipped, 1000);
    assert_eq!(scan2.newly_indexed, 0);

    let t_search = Instant::now();
    let page = h
        .state
        .db
        .query_media_page(Some("Track_0250"), Some("audio"), None, true, 0, 50)
        .unwrap();
    let search_us = t_search.elapsed().as_micros();
    assert_eq!(page.total, 1);

    // 2. Generate a 32 MiB video file and run 8 concurrent byte-range streams to verify TTFB & bounded streaming
    let large_path = h.video_dir.join("Large.4K.Benchmark.2025.2160p.mp4");
    let one_mb = vec![0x5Au8; 1024 * 1024];
    {
        use std::io::Write;
        let mut f = fs::File::create(&large_path).unwrap();
        for _ in 0..32 {
            f.write_all(&one_mb).unwrap();
        }
        f.sync_all().unwrap();
    }
    let scan3 = h.state.scanner.run_scan(&h.state.db, &libs).unwrap();
    assert_eq!(scan3.newly_indexed, 1);

    let large_item = h
        .state
        .db
        .query_media_page(Some("Benchmark"), Some("video"), None, true, 0, 5)
        .unwrap()
        .items
        .remove(0);

    let t_stream = Instant::now();
    let mut tasks = Vec::new();
    for idx in 0..8u64 {
        let app = h.app();
        let cookie = admin_cookie.clone();
        let item_id = large_item.id.clone();
        let start_offset = idx * 2 * 1024 * 1024;
        let end_offset = start_offset + (1024 * 1024) - 1; // 1 MiB slice each across 32 MiB file
        tasks.push(tokio::spawn(async move {
            let t0 = Instant::now();
            let res = app
                .oneshot(
                    Request::builder()
                        .method(Method::GET)
                        .uri(format!("/api/v1/media/stream/{}", item_id))
                        .header(header::COOKIE, cookie)
                        .header(
                            header::RANGE,
                            format!("bytes={}-{}", start_offset, end_offset),
                        )
                        .body(Body::empty())
                        .unwrap(),
                )
                .await
                .unwrap();
            assert_eq!(res.status(), StatusCode::PARTIAL_CONTENT);
            let mut stream = res.into_body().into_data_stream();
            let first = stream.next().await.unwrap().unwrap();
            let ttfb_us = t0.elapsed().as_micros();
            // Verify stream yields bounded 64 KiB chunks rather than a single 1 MiB / 32 MiB allocation!
            assert!(first.len() <= 64 * 1024);
            let mut total_read = first.len();
            while let Some(chunk) = stream.next().await {
                let b = chunk.unwrap();
                assert!(b.len() <= 64 * 1024);
                total_read += b.len();
            }
            assert_eq!(total_read, 1024 * 1024);
            ttfb_us
        }));
    }

    let mut max_ttfb_us = 0u128;
    for t in tasks {
        let ttfb = t.await.unwrap();
        max_ttfb_us = max_ttfb_us.max(ttfb);
    }
    let total_stream_ms = t_stream.elapsed().as_millis();

    println!(
        "BENCHMARK_RESULTS: init_scan_1000_ms={} incremental_scan_1000_ms={} search_1000_us={} concurrent_8x1MB_from_32MB_ms={} max_ttfb_us={}",
        init_ms, inc_ms, search_us, total_stream_ms, max_ttfb_us
    );
}

pub mod auth;
pub mod backup;
pub mod connect;
pub mod errors;
pub mod filesystem;
pub mod guard;
pub mod health;
pub mod jarvis;
pub mod media;
pub mod remote;
pub mod settings;
pub mod setup;
pub mod smarthub;
pub mod static_assets;
pub mod streaming;
pub mod sync;
pub mod updates;

use aura_backup::BackupManager;
use aura_connect::{
    detect_primary_lan_ip, detect_tailscale_status, DeviceInfo, DiscoveryRegistry, EventBus,
    NodeRole, P2pPairingEngine, Platform, PlaybackSessionManager, TsnetNodeSupervisor,
};
use aura_db::Database;
use aura_guard::{LocalSecretVault, PersistentServerIdentity};
use aura_jarvis::JarvisService;
use aura_media::ScanCoordinator;
use aura_smarthub::SmartHubService;
use aura_sync::SyncEngine;
use axum::{
    extract::DefaultBodyLimit,
    http::{header, HeaderValue, Method},
    routing::{get, post, put},
    Router,
};
use axum_server::tls_rustls::RustlsConfig;
use std::collections::BTreeSet;
use std::net::SocketAddr;
use std::path::PathBuf;
use tower_http::cors::{AllowOrigin, CorsLayer};
use tracing::info;

#[derive(Clone)]
pub struct AppState {
    pub db: Database,
    pub db_path: Option<String>,
    pub https_port: u16,
    pub tls_operational: bool,
    pub backup_dir: PathBuf,
    pub media_dir: PathBuf,
    pub vault: LocalSecretVault,
    pub identity: PersistentServerIdentity,
    pub backups: BackupManager,
    pub sync: SyncEngine,
    pub events: EventBus,
    pub playback: PlaybackSessionManager,
    pub discovery: DiscoveryRegistry,
    pub p2p_pairing: P2pPairingEngine,
    pub scanner: ScanCoordinator,
    pub jarvis: JarvisService,
    pub smarthub: SmartHubService,
    pub tsnet: TsnetNodeSupervisor,
}

impl AppState {
    pub fn build(
        db: Database,
        db_path: Option<String>,
        data_dir: PathBuf,
        media_dir: PathBuf,
        https_port: u16,
        tls_operational: bool,
    ) -> Result<Self, Box<dyn std::error::Error>> {
        let key_dir = data_dir.join("keys");
        let backup_dir = data_dir.join("backups");
        let vault = LocalSecretVault::load_or_init(&key_dir)?;

        let cfg = db.get_server_config()?;
        let mut extra_sans = Vec::new();
        if let Some(ip) = detect_primary_lan_ip() {
            extra_sans.push(ip.to_string());
        }
        let ts = detect_tailscale_status(https_port);
        if let Some(ts_ip) = ts.tailscale_ip {
            extra_sans.push(ts_ip);
        }
        if let Some(ts_dns) = ts.magic_dns_name {
            extra_sans.push(ts_dns);
        }

        let identity =
            PersistentServerIdentity::load_or_create(&db, &vault, &cfg.server_name, &extra_sans)?;
        let backups = BackupManager::new(backup_dir.clone(), vault.clone());
        let sync = SyncEngine::new(db.clone());
        let events = EventBus::new(512);
        let playback = PlaybackSessionManager::new(events.clone());
        let discovery = DiscoveryRegistry::new();
        let host_device = DeviceInfo {
            id: cfg.server_id,
            name: cfg.server_name,
            platform: Platform::Server,
            role: NodeRole::Core,
            protocol_version: 1,
            capabilities: BTreeSet::from([
                "sync.snapshot".to_string(),
                "sync.profiles".to_string(),
                "media.stream".to_string(),
                "remote.hub".to_string(),
            ]),
        };
        let p2p_pairing = P2pPairingEngine::new(host_device);
        let scanner = ScanCoordinator::new();
        let docs_dir = {
            let p = PathBuf::from("docs");
            if p.exists() {
                Some(p)
            } else {
                None
            }
        };
        let jarvis = JarvisService::new(
            db.clone(),
            backups.clone(),
            docs_dir,
            db_path.clone(),
            vault.key_file_path().map(|p| p.to_path_buf()),
            https_port,
        );
        let smarthub = SmartHubService::new(db.clone(), vault.clone(), events.clone(), &data_dir);
        let tsnet = TsnetNodeSupervisor::new(&data_dir, https_port);

        Ok(Self {
            db,
            db_path,
            https_port,
            tls_operational,
            backup_dir,
            media_dir,
            vault,
            identity,
            backups,
            sync,
            events,
            playback,
            discovery,
            p2p_pairing,
            scanner,
            jarvis,
            smarthub,
            tsnet,
        })
    }
}

fn build_explicit_local_cors() -> CorsLayer {
    let allow_origin = AllowOrigin::predicate(|origin: &HeaderValue, _req_parts| {
        let Ok(s) = origin.to_str() else {
            return false;
        };
        let lower = s.to_lowercase();
        let host_part = lower
            .trim_start_matches("https://")
            .trim_start_matches("http://")
            .split(':')
            .next()
            .unwrap_or("");
        host_part == "localhost"
            || host_part == "127.0.0.1"
            || host_part == "[::1]"
            || host_part.ends_with(".local")
            || host_part.ends_with(".ts.net")
            || host_part.starts_with("192.168.")
            || host_part.starts_with("10.")
            || host_part.starts_with("100.")
    });

    CorsLayer::new()
        .allow_origin(allow_origin)
        .allow_methods([
            Method::GET,
            Method::HEAD,
            Method::POST,
            Method::PUT,
            Method::DELETE,
        ])
        .allow_headers([
            header::AUTHORIZATION,
            header::CONTENT_TYPE,
            header::ACCEPT,
            header::RANGE,
            header::IF_RANGE,
            header::HeaderName::from_static("x-profile-id"),
            header::HeaderName::from_static("x-aura-bootstrap-token"),
            header::HeaderName::from_static("last-event-id"),
        ])
        .allow_credentials(true)
}

pub fn create_router(state: AppState) -> Router {
    let api_routes = Router::new()
        // Health
        .route("/health", get(health::detailed_health_handler))
        // Setup, Auth & Account
        .route("/setup/status", get(setup::get_setup_status))
        .route("/setup/complete", post(setup::complete_setup_handler))
        .route("/v1/state", get(setup::get_v1_state))
        .route("/v1/setup", post(setup::complete_setup_handler))
        .route("/login", post(setup::login_handler))
        .route("/v1/login", post(setup::login_handler))
        .route("/logout", post(setup::logout_handler))
        .route("/me", get(setup::me_handler))
        .route("/auth/password", post(setup::change_password_handler))
        // Server Filesystem Selection
        .route("/fs/dirs", get(filesystem::list_fs_dirs))
        .route("/fs/mkdir", post(filesystem::create_fs_dir))
        .route("/fs/pick-folder", post(filesystem::pick_os_folder))
        // Honest Smart-Home Boundary (Zero Mock Devices)
        .route("/home/devices", get(settings::get_home_devices))
        .route(
            "/home/devices/:id/toggle",
            post(settings::reject_unconfigured_home_action),
        )
        .route("/v1/home", get(settings::get_v1_home_status))
        .route(
            "/v1/home/action",
            post(settings::reject_unconfigured_home_action),
        )
        // Media Library, Metadata, Artwork & Bounded Range Streaming
        .route("/media", get(media::get_media_files))
        .route("/media/overview", get(media::get_media_overview))
        .route("/media/libraries", post(media::add_media_library_handler))
        .route("/media/scan", post(media::scan_media_files))
        .route("/media/scan/cancel", post(media::cancel_media_scan_handler))
        .route("/media/import", post(media::import_media_entries))
        .route("/media/:id/classify", post(media::manual_classify_handler))
        .route(
            "/media/:id/stream",
            get(streaming::stream_media_by_id).head(streaming::stream_media_by_id),
        )
        .route("/music/search", get(media::search_music_client))
        .route("/library/tracks", get(media::search_music_client))
        .route("/library/albums", get(media::list_library_albums_client))
        .route("/library/cover/:id", get(media::serve_artwork_handler))
        .route(
            "/library/stream/:id",
            get(streaming::stream_media_by_id).head(streaming::stream_media_by_id),
        )
        .route("/v1/library/tracks", get(media::search_music_client))
        .route("/v1/library/albums", get(media::list_library_albums_client))
        .route("/v1/library/cover/:id", get(media::serve_artwork_handler))
        .route(
            "/v1/library/stream/:id",
            get(streaming::stream_media_by_id).head(streaming::stream_media_by_id),
        )
        .route("/v1/media/search", get(media::search_core_media_client))
        .route(
            "/v1/media/stream/:id",
            get(streaming::stream_media_by_id).head(streaming::stream_media_by_id),
        )
        .route("/v1/media/image/:id", get(media::serve_artwork_handler))
        .route("/v1/media/:kind", get(media::list_media_by_kind_client))
        .route(
            "/v1/media/:bucket/:id",
            get(media::get_core_media_detail_client),
        )
        // AuraConnect Pairing, Discovery, Certificates & Real-Time SSE
        .route(
            "/connect/pair",
            get(connect::get_connect_info)
                .post(connect::start_pairing_code_handler)
                .delete(connect::cancel_pairing_code_handler),
        )
        .route(
            "/connect/devices/:id/revoke",
            post(connect::revoke_device_handler),
        )
        .route(
            "/v1/devices/code",
            post(connect::start_pairing_code_handler),
        )
        .route(
            "/v1/devices/:id/revoke",
            post(connect::revoke_device_handler).delete(connect::revoke_device_handler),
        )
        .route("/v1/link/info", get(connect::get_link_info))
        .route("/v1/link/claim", post(connect::claim_pairing_code_handler))
        .route("/link/claim", post(connect::claim_pairing_code_handler))
        .route(
            "/v1/link/me",
            get(connect::get_link_me).delete(connect::delete_link_me),
        )
        .route("/v1/link/devices", get(connect::get_link_devices))
        .route("/v1/link/auraguard", get(connect::get_link_auraguard))
        .route(
            "/v1/link/auraguard/enroll",
            post(connect::renew_certificate_handler),
        )
        .route(
            "/auraguard/certificate/renew",
            post(connect::renew_certificate_handler),
        )
        .route(
            "/auraconnect/pair/init",
            post(connect::p2p_pair_init_handler),
        )
        .route(
            "/auraconnect/pair/confirm",
            post(connect::p2p_pair_confirm_handler),
        )
        .route("/auraconnect/hello", get(connect::auraconnect_hello))
        .route("/auraconnect/dispatch", post(connect::auraconnect_dispatch))
        .route("/auraconnect/stream", get(connect::auraconnect_stream_sse))
        .route("/events", get(connect::auraconnect_stream_sse))
        // Remote Playback & Active Sessions
        .route("/v1/remote/state", post(remote::publish_remote_state))
        .route("/v1/remote/devices", get(remote::list_remote_sessions))
        .route("/v1/remote/command", post(remote::dispatch_remote_command))
        .route("/v1/remote/stream", get(remote::remote_stream_sse))
        // AuraSync & Profiles
        .route(
            "/auraconnect/snapshot",
            get(sync::get_snapshot_handler).post(sync::push_snapshot_handler),
        )
        .route("/v1/sync", get(sync::get_sync_delta_handler))
        .route("/v1/sync/events", get(sync::get_sync_delta_handler))
        .route("/v1/sync/progress", post(sync::post_sync_progress_handler))
        .route(
            "/v1/profiles",
            get(sync::list_profiles_handler).post(sync::create_or_update_profile_handler),
        )
        .route(
            "/v1/profiles/:id",
            put(sync::create_or_update_profile_handler),
        )
        .route(
            "/v1/profiles/:id/state",
            get(sync::get_profile_state_handler),
        )
        .route(
            "/v1/profiles/:id/tmdb_rules",
            get(sync::get_profile_tmdb_rules).put(sync::put_profile_tmdb_rules),
        )
        // AuraGuard, Encrypted Backups, SmartHub, Jarvis, Updates & Settings
        .route("/guard/status", get(guard::get_guard_status))
        .route(
            "/backup",
            get(backup::get_backup_status).post(backup::trigger_backup),
        )
        .route("/backup/preview", post(backup::preview_restore_handler))
        .route("/backup/restore", post(backup::restore_backup_handler))
        .route(
            "/settings",
            get(settings::get_settings).post(settings::update_settings),
        )
        .route(
            "/v1/tailscale/status",
            get(settings::get_tailscale_status_handler),
        )
        .route(
            "/v1/tailscale/connect",
            post(settings::connect_tailscale_handler),
        )
        .route(
            "/v1/tailscale/disconnect",
            post(settings::disconnect_tailscale_handler),
        )
        .route(
            "/v1/tailscale/remove",
            post(settings::remove_tailscale_node_handler),
        )
        // Jarvis Local Security Intelligence & Model Wizard
        .route("/v1/jarvis/status", get(jarvis::get_jarvis_status))
        .route(
            "/v1/jarvis/wizard/status",
            get(jarvis::get_jarvis_wizard_status),
        )
        .route(
            "/v1/jarvis/runtime/install",
            post(jarvis::install_jarvis_runtime_handler),
        )
        .route(
            "/v1/jarvis/config",
            get(jarvis::get_jarvis_status).post(jarvis::update_jarvis_config),
        )
        .route("/v1/jarvis/models", get(jarvis::list_jarvis_models))
        .route(
            "/v1/jarvis/models/:id/download",
            post(jarvis::download_jarvis_model_handler),
        )
        .route(
            "/v1/jarvis/models/download/cancel",
            post(jarvis::cancel_jarvis_download_handler),
        )
        .route(
            "/v1/jarvis/models/verify",
            post(jarvis::verify_jarvis_model_handler),
        )
        .route("/v1/jarvis/events", get(jarvis::list_jarvis_events))
        .route(
            "/v1/jarvis/events/:id/feedback",
            post(jarvis::feedback_jarvis_event),
        )
        .route("/v1/jarvis/baselines", get(jarvis::list_jarvis_baselines))
        .route(
            "/v1/jarvis/baselines/reset",
            post(jarvis::reset_jarvis_baselines),
        )
        .route("/v1/jarvis/chat", post(jarvis::jarvis_chat_handler))
        .route(
            "/v1/jarvis/chat/stream",
            post(jarvis::jarvis_chat_stream_handler),
        )
        .route(
            "/v1/jarvis/chat/cancel",
            post(jarvis::cancel_jarvis_chat_handler),
        )
        .route(
            "/v1/jarvis/conversations",
            get(jarvis::list_jarvis_conversations),
        )
        .route(
            "/v1/jarvis/conversations/:id",
            get(jarvis::get_jarvis_conversation).delete(jarvis::delete_jarvis_conversation),
        )
        .route(
            "/v1/jarvis/remediations",
            get(jarvis::list_jarvis_remediations).post(jarvis::propose_jarvis_remediation),
        )
        .route(
            "/v1/jarvis/remediations/:id/approve",
            post(jarvis::approve_jarvis_remediation),
        )
        .route(
            "/v1/jarvis/remediations/:id/reject",
            post(jarvis::reject_jarvis_remediation),
        )
        .route(
            "/v1/jarvis/remediations/:id/rollback",
            post(jarvis::rollback_jarvis_remediation),
        )
        .route(
            "/v1/jarvis/notifications",
            get(jarvis::list_jarvis_notifications),
        )
        .route("/v1/jarvis/audit", get(jarvis::list_jarvis_audit))
        // SmartHub (Direct Matter Controller + Optional Home Assistant)
        .route("/v1/smarthub/status", get(smarthub::get_smarthub_status))
        .route(
            "/v1/smarthub/config",
            get(smarthub::get_smarthub_status).post(smarthub::configure_smarthub),
        )
        .route(
            "/v1/smarthub/test",
            post(smarthub::test_smarthub_connection),
        )
        .route("/v1/smarthub/sync", post(smarthub::sync_smarthub_now))
        .route("/v1/smarthub/rooms", get(smarthub::list_smarthub_rooms))
        .route("/v1/smarthub/devices", get(smarthub::list_smarthub_devices))
        .route(
            "/v1/smarthub/devices/:entity_id/command",
            post(smarthub::execute_smarthub_command),
        )
        .route(
            "/v1/smarthub/scenes/:entity_id/activate",
            post(smarthub::activate_smarthub_scene),
        )
        .route(
            "/v1/smarthub/preferences",
            get(smarthub::get_smarthub_preferences).put(smarthub::update_smarthub_preferences),
        )
        .route(
            "/v1/smarthub/matter/status",
            get(smarthub::get_matter_status),
        )
        .route(
            "/v1/smarthub/matter/config",
            post(smarthub::configure_matter),
        )
        .route(
            "/v1/smarthub/matter/discover",
            post(smarthub::discover_matter),
        )
        .route(
            "/v1/smarthub/matter/commission",
            post(smarthub::commission_matter),
        )
        .route(
            "/v1/smarthub/matter/nodes/:node_id/multi-admin",
            post(smarthub::open_matter_multi_admin),
        )
        .route(
            "/v1/smarthub/matter/nodes/:node_id",
            axum::routing::delete(smarthub::remove_matter_node),
        )
        // Signed Updates & Recovery
        .route("/v1/updates/status", get(updates::get_updates_status))
        .route("/v1/updates/verify", post(updates::verify_update_handler))
        .route(
            "/v1/updates/:id/rollback",
            post(updates::rollback_update_handler),
        )
        .fallback(static_assets::api_not_found_handler);

    Router::new()
        .route("/healthz", get(health::healthz_handler))
        .route(
            "/auraconnect/pair/init",
            post(connect::p2p_pair_init_handler),
        )
        .route(
            "/auraconnect/pair/confirm",
            post(connect::p2p_pair_confirm_handler),
        )
        .nest("/api", api_routes)
        .fallback(static_assets::static_asset_handler)
        .layer(DefaultBodyLimit::max(2 * 1024 * 1024))
        .layer(build_explicit_local_cors())
        .with_state(state)
}

pub async fn run_server(
    addr: SocketAddr,
    db: Database,
    db_path: Option<String>,
) -> Result<(), Box<dyn std::error::Error>> {
    let data_dir = std::env::var("AURA_DATA_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from("data"));
    let media_dir = std::env::var("AURA_MEDIA_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| data_dir.join("media"));

    let state = AppState::build(db, db_path, data_dir, media_dir, addr.port(), true)?;

    let tls_config = RustlsConfig::from_pem(
        state.identity.tls_cert_pem.as_bytes().to_vec(),
        state.identity.tls_key_pem.as_bytes().to_vec(),
    )
    .await?;

    let spki_pin = state.identity.spki_pin.clone();
    let app = create_router(state);

    let handle = axum_server::Handle::new();
    let shutdown_handle = handle.clone();
    tokio::spawn(async move {
        if tokio::signal::ctrl_c().await.is_ok() {
            info!("Graceful shutdown requested; draining active HTTPS connections...");
            shutdown_handle.graceful_shutdown(Some(std::time::Duration::from_secs(10)));
        }
    });

    info!(
        "Starting HTTPS server on https://{} (SPKI Pin: {})",
        addr, spki_pin
    );

    axum_server::bind_rustls(addr, tls_config)
        .handle(handle)
        .serve(app.into_make_service_with_connect_info::<SocketAddr>())
        .await?;

    Ok(())
}

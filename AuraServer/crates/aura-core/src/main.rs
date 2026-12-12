use aura_connect::{spawn_udp_discovery_responder, DeviceInfo, NodeRole, Platform};
use aura_db::Database;
use aura_media::start_library_watcher;
use aura_web::{create_router, AppState};
use axum_server::tls_rustls::RustlsConfig;
use std::collections::BTreeSet;
use std::net::SocketAddr;
use std::path::PathBuf;
use tokio::sync::watch;
use tracing::info;

fn resolve_default_data_dir() -> PathBuf {
    if let Ok(custom) = std::env::var("AURA_DATA_DIR") {
        if !custom.trim().is_empty() {
            return PathBuf::from(custom);
        }
    }
    #[cfg(target_os = "macos")]
    if let Ok(home) = std::env::var("HOME") {
        return PathBuf::from(home)
            .join("Library")
            .join("Application Support")
            .join("AuraServer");
    }
    #[cfg(target_os = "windows")]
    if let Ok(appdata) = std::env::var("LOCALAPPDATA") {
        return PathBuf::from(appdata).join("AuraServer");
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    if let Ok(home) = std::env::var("HOME") {
        return PathBuf::from(home)
            .join(".local")
            .join("share")
            .join("aura-server");
    }
    PathBuf::from("data")
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info")),
        )
        .init();

    let data_dir = resolve_default_data_dir();
    std::fs::create_dir_all(&data_dir)?;

    let db_path = std::env::var("AURA_DB_PATH")
        .unwrap_or_else(|_| data_dir.join("aura.db").to_string_lossy().to_string());
    let media_dir = std::env::var("AURA_MEDIA_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|_| data_dir.join("media"));
    let bind_str = std::env::var("AURA_BIND_ADDR").unwrap_or_else(|_| "0.0.0.0:8443".to_string());
    let addr: SocketAddr = bind_str.parse()?;

    let db = Database::open(&db_path)?;

    // Generate one-time bootstrap credential ONLY if initial onboarding has not been completed
    if let Some(boot_token) = db.ensure_bootstrap_token()? {
        println!("========================================================================");
        println!("AuraServer First-Run Onboarding Active");
        println!(
            "Local setup on https://localhost:{} requires no bootstrap token.",
            addr.port()
        );
        println!(
            "Remote headless setup requires Bootstrap Token: {}",
            boot_token
        );
        println!("========================================================================");
    }

    let state = AppState::build(
        db.clone(),
        Some(db_path),
        data_dir,
        media_dir,
        addr.port(),
        true,
    )?;

    let (shutdown_tx, shutdown_rx) = watch::channel(false);

    // Spawn local LAN UDP discovery responder (`AURA-DISCOVER|1` on port 47132)
    let cfg = db.get_server_config()?;
    let server_dev = DeviceInfo {
        id: cfg.server_id,
        name: cfg.server_name,
        platform: Platform::Server,
        role: NodeRole::Core,
        protocol_version: 1,
        capabilities: BTreeSet::from([
            "sync.snapshot".to_string(),
            "media.stream".to_string(),
            "remote.hub".to_string(),
        ]),
    };
    tokio::spawn(spawn_udp_discovery_responder(
        server_dev,
        addr.port(),
        state.identity.spki_pin.clone(),
        state.discovery.clone(),
        shutdown_rx,
    ));

    // Start background filesystem watcher on configured library roots
    let watch_roots: Vec<PathBuf> = db
        .list_media_libraries()
        .unwrap_or_default()
        .into_iter()
        .map(|l| PathBuf::from(l.root_path))
        .collect();
    let _fs_watcher = start_library_watcher(db, state.scanner.clone(), watch_roots);

    let tls_config = RustlsConfig::from_pem(
        state.identity.tls_cert_pem.as_bytes().to_vec(),
        state.identity.tls_key_pem.as_bytes().to_vec(),
    )
    .await?;

    let spki_pin = state.identity.spki_pin.clone();
    state.smarthub.start_live_sync();

    // Auto-reconnect Mode B managed tsnet node on startup if enabled and identity or vault key is present
    if let Ok(scfg) = state.db.get_server_config() {
        let persisted = state.tsnet.identity_persisted();
        let stored_key =
            aura_web::settings::open_tailscale_key(&state.vault, scfg.tailscale_api_key.as_deref());
        if scfg.tailscale_enabled && (persisted || stored_key.is_some()) {
            let tsnet_bg = state.tsnet.clone();
            let reconnect_key = if persisted { None } else { stored_key };
            tokio::spawn(async move {
                let _ = tsnet_bg.connect(reconnect_key, "auraserver").await;
            });
        }
    }

    let app = create_router(state);

    let handle = axum_server::Handle::new();
    let shutdown_handle = handle.clone();
    tokio::spawn(async move {
        if tokio::signal::ctrl_c().await.is_ok() {
            info!("Received shutdown signal; stopping background services and draining connections...");
            let _ = shutdown_tx.send(true);
            shutdown_handle.graceful_shutdown(Some(std::time::Duration::from_secs(10)));
        }
    });

    info!(
        "AuraServer listening on https://{} (Persistent TLS SPKI Pin: {})",
        addr, spki_pin
    );

    axum_server::bind_rustls(addr, tls_config)
        .handle(handle)
        .serve(app.into_make_service_with_connect_info::<SocketAddr>())
        .await?;

    Ok(())
}

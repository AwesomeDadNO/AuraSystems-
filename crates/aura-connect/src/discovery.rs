use crate::pairing::{DeviceInfo, NodeRole, Platform};
use rand::Rng;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::UdpSocket as AsyncUdpSocket;
use tokio::sync::watch;

pub const UDP_DISCOVER_PORT: u16 = 47132; // AuraAmp/API.md:9 (`AURA-DISCOVER|1`)
pub const LAN_ANNOUNCE_PORT: u16 = 47291; // DiscoveryProvider.kt:40
pub const MDNS_SERVICE_TYPE: &str = "_auraconnect._tcp.local.";

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum ConnectionState {
    Discovered,
    Connecting,
    Authenticating,
    Connected,
    Synchronizing,
    Ready,
    Reconnecting,
    Offline,
    Revoked,
    Error,
}

/// Bounded exponential backoff with CSPRNG jitter for automatic reconnection (Section 7.6).
#[derive(Clone, Debug)]
pub struct ReconnectBackoff {
    pub base_ms: u64,
    pub max_ms: u64,
}

impl Default for ReconnectBackoff {
    fn default() -> Self {
        Self {
            base_ms: 500,
            max_ms: 30_000,
        }
    }
}

impl ReconnectBackoff {
    pub fn next_delay_ms(&self, attempt: u32) -> u64 {
        let exp = attempt.min(10);
        let raw = self.base_ms.saturating_mul(1u64 << exp).min(self.max_ms);
        let jitter_range = (raw / 4).max(1);
        let jitter = rand::thread_rng().gen_range(0..=jitter_range);
        (raw.saturating_sub(jitter_range / 2) + jitter).min(self.max_ms)
    }
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct DiscoveredPeer {
    pub device_id: String,
    pub name: String,
    pub platform: Platform,
    pub role: NodeRole,
    pub host: String,
    pub port: u16,
    pub is_tailscale: bool,
    pub capabilities: Vec<String>,
    pub discovered_at_ms: i64,
    pub trusted: bool, // Discovery NEVER implies authentication or trust!
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct TailscaleRuntimeStatus {
    pub installed: bool,
    pub connected: bool,
    pub mode: String, // "mode_a_host_daemon" | "mode_b_managed_node" | "none"
    pub node_name: Option<String>,
    pub backend_state: String,
    pub tailscale_ip: Option<String>,
    pub magic_dns_name: Option<String>,
    pub tailscale_url: Option<String>,
}

pub fn is_tailscale_host(host: &str) -> bool {
    let clean = host.trim().to_lowercase();
    if clean.ends_with(".ts.net") {
        return true;
    }
    if let Ok(IpAddr::V4(v4)) = clean.parse::<IpAddr>() {
        let oct = v4.octets();
        return oct[0] == 100 && (64..=127).contains(&oct[1]);
    }
    false
}

/// Detects actual local non-loopback IPv4 address via OS routing table lookup without sending packets.
pub fn detect_primary_lan_ip() -> Option<IpAddr> {
    // Non-transmitting UDP connect queries OS kernel routing table for preferred outbound interface
    for probe in ["192.168.1.1:80", "10.0.0.1:80", "1.1.1.1:80"] {
        if let Ok(sock) = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)) {
            if sock.connect(probe).is_ok() {
                if let Ok(local) = sock.local_addr() {
                    let ip = local.ip();
                    if !ip.is_loopback()
                        && !ip.is_unspecified()
                        && !is_tailscale_host(&ip.to_string())
                    {
                        return Some(ip);
                    }
                }
            }
        }
    }
    None
}

/// Inspects real local Tailscale daemon status (`tailscale status --json`) rather than faking hardcoded IPs.
/// Mode A only reads the host daemon and never modifies host Tailscale configuration.
pub fn detect_tailscale_status(https_port: u16) -> TailscaleRuntimeStatus {
    let candidates = [
        "tailscale",
        "/usr/local/bin/tailscale",
        "/opt/homebrew/bin/tailscale",
        "/Applications/Tailscale.app/Contents/MacOS/Tailscale",
        "/usr/bin/tailscale",
    ];

    for bin in candidates {
        let out = match std::process::Command::new(bin)
            .args(["status", "--json"])
            .output()
        {
            Ok(o) => o,
            Err(_) => continue,
        };
        if !out.status.success() {
            return TailscaleRuntimeStatus {
                installed: true,
                connected: false,
                mode: "mode_a_host_daemon".to_string(),
                node_name: None,
                backend_state: "Stopped".to_string(),
                tailscale_ip: None,
                magic_dns_name: None,
                tailscale_url: None,
            };
        }

        if let Ok(val) = serde_json::from_slice::<serde_json::Value>(&out.stdout) {
            let backend_state = val
                .get("BackendState")
                .and_then(|v| v.as_str())
                .unwrap_or("Unknown")
                .to_string();
            let running = backend_state == "Running";

            let ts_ip = val
                .get("TailscaleIPs")
                .and_then(|v| v.as_array())
                .and_then(|arr| {
                    arr.iter()
                        .filter_map(|x| x.as_str())
                        .find(|ip| ip.contains('.'))
                        .map(str::to_string)
                });

            let dns_name = val
                .get("Self")
                .and_then(|s| s.get("DNSName"))
                .and_then(|d| d.as_str())
                .map(|d| d.trim_end_matches('.').to_string())
                .filter(|d| !d.is_empty());

            let tailscale_url = if running {
                dns_name
                    .as_ref()
                    .map(|dns| format!("https://{}:{}", dns, https_port))
                    .or_else(|| {
                        ts_ip
                            .as_ref()
                            .map(|ip| format!("https://{}:{}", ip, https_port))
                    })
            } else {
                None
            };

            let node_name = val
                .get("Self")
                .and_then(|s| s.get("HostName"))
                .and_then(|h| h.as_str())
                .map(str::to_string);

            return TailscaleRuntimeStatus {
                installed: true,
                connected: running && (ts_ip.is_some() || dns_name.is_some()),
                mode: "mode_a_host_daemon".to_string(),
                node_name,
                backend_state,
                tailscale_ip: if running { ts_ip } else { None },
                magic_dns_name: if running { dns_name } else { None },
                tailscale_url,
            };
        }
    }

    TailscaleRuntimeStatus {
        installed: false,
        connected: false,
        mode: "none".to_string(),
        node_name: None,
        backend_state: "Not installed".to_string(),
        tailscale_ip: None,
        magic_dns_name: None,
        tailscale_url: None,
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, Default)]
pub struct ManagedTsnetStateSnapshot {
    pub running: bool,
    pub connected: bool,
    pub backend_state: String,
    pub hostname: String,
    #[serde(default)]
    pub tailscale_ip: String,
    #[serde(default)]
    pub magic_dns: String,
    #[serde(default)]
    pub tailscale_url: String,
    #[serde(default)]
    pub error: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct CombinedTailscaleStatus {
    pub active_mode: String, // "mode_b_managed_node" | "mode_a_host_daemon" | "none"
    pub installed: bool,
    pub connected: bool,
    pub node_name: Option<String>,
    pub backend_state: String,
    pub tailscale_ip: Option<String>,
    pub magic_dns_name: Option<String>,
    pub tailscale_url: Option<String>,
    pub host_daemon: TailscaleRuntimeStatus,
    pub managed_node_available: bool,
    pub managed_node_identity_persisted: bool,
    pub managed_node_running: bool,
    pub managed_node_connected: bool,
    pub managed_node_backend_state: String,
    pub managed_node_hostname: String,
    pub managed_node_ip: Option<String>,
    pub managed_node_magic_dns: Option<String>,
    pub managed_node_url: Option<String>,
    pub managed_node_error: Option<String>,
}

fn locate_tsnet_helper_binary() -> Option<PathBuf> {
    if let Ok(custom) = std::env::var("AURA_TSNET_HELPER_BIN") {
        let p = PathBuf::from(custom);
        if p.is_file() {
            return Some(p);
        }
    }
    let mut candidates = vec![
        PathBuf::from("tsnet-helper/aura-tsnet-helper"),
        PathBuf::from("../AuraServer/tsnet-helper/aura-tsnet-helper"),
    ];
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            candidates.push(dir.join("aura-tsnet-helper"));
            candidates.push(dir.join("../tsnet-helper/aura-tsnet-helper"));
            candidates.push(dir.join("../../tsnet-helper/aura-tsnet-helper"));
        }
    }
    candidates.into_iter().find(|p| p.is_file())
}

pub fn has_persisted_tsnet_identity(state_dir: &Path) -> bool {
    let state_file = state_dir.join("tailscaled.state");
    if let Ok(content) = std::fs::read_to_string(&state_file) {
        return content.contains("\"_current-profile\"") || content.contains("\"_profiles\"");
    }
    false
}

/// Manages an independent Tailscale Mode B userspace `tsnet` node via `aura-tsnet-helper`.
/// Never modifies or disconnects the host's existing Tailscale installation, never passes Auth Keys
/// on command-line arguments, and persists node identity in an isolated `0700` state directory.
#[derive(Clone)]
pub struct TsnetNodeSupervisor {
    state_dir: PathBuf,
    https_port: u16,
    helper_bin: Option<PathBuf>,
    snapshot: Arc<Mutex<ManagedTsnetStateSnapshot>>,
    shutdown_tx: Arc<Mutex<Option<watch::Sender<bool>>>>,
}

impl TsnetNodeSupervisor {
    pub fn new(data_dir: &Path, https_port: u16) -> Self {
        let state_dir = data_dir.join("tailscale-tsnet");
        let helper_bin = locate_tsnet_helper_binary();
        let initial_state = if has_persisted_tsnet_identity(&state_dir) {
            "Stopped (Identity Persisted)".to_string()
        } else {
            "Not Connected".to_string()
        };
        Self {
            state_dir,
            https_port,
            helper_bin,
            snapshot: Arc::new(Mutex::new(ManagedTsnetStateSnapshot {
                running: false,
                connected: false,
                backend_state: initial_state,
                hostname: "auraserver".to_string(),
                ..Default::default()
            })),
            shutdown_tx: Arc::new(Mutex::new(None)),
        }
    }

    pub fn helper_available(&self) -> bool {
        self.helper_bin.is_some() || locate_tsnet_helper_binary().is_some()
    }

    pub fn identity_persisted(&self) -> bool {
        has_persisted_tsnet_identity(&self.state_dir)
    }

    pub fn state_dir(&self) -> &Path {
        &self.state_dir
    }

    pub fn combined_status(&self) -> CombinedTailscaleStatus {
        let host = detect_tailscale_status(self.https_port);
        let snap = self.snapshot.lock().map(|g| g.clone()).unwrap_or_default();
        let persisted = self.identity_persisted();
        let helper_ok = self.helper_available();

        let mode_b_active = snap.running || snap.connected || persisted || !snap.error.is_empty();
        let (
            active_mode,
            installed,
            connected,
            node_name,
            backend_state,
            tailscale_ip,
            magic_dns_name,
            tailscale_url,
        ) = if snap.connected || snap.running || (mode_b_active && !host.connected) {
            (
                "mode_b_managed_node".to_string(),
                helper_ok,
                snap.connected,
                if snap.hostname.is_empty() {
                    Some("auraserver".to_string())
                } else {
                    Some(snap.hostname.clone())
                },
                if snap.backend_state.is_empty() {
                    "Stopped".to_string()
                } else {
                    snap.backend_state.clone()
                },
                (!snap.tailscale_ip.is_empty()).then(|| snap.tailscale_ip.clone()),
                (!snap.magic_dns.is_empty()).then(|| snap.magic_dns.clone()),
                (!snap.tailscale_url.is_empty()).then(|| snap.tailscale_url.clone()),
            )
        } else if host.installed {
            (
                "mode_a_host_daemon".to_string(),
                host.installed,
                host.connected,
                host.node_name.clone(),
                host.backend_state.clone(),
                host.tailscale_ip.clone(),
                host.magic_dns_name.clone(),
                host.tailscale_url.clone(),
            )
        } else {
            (
                "none".to_string(),
                helper_ok,
                false,
                None,
                if helper_ok {
                    "Ready (Mode B Available)".to_string()
                } else {
                    "Not installed".to_string()
                },
                None,
                None,
                None,
            )
        };

        CombinedTailscaleStatus {
            active_mode,
            installed,
            connected,
            node_name,
            backend_state,
            tailscale_ip,
            magic_dns_name,
            tailscale_url,
            host_daemon: host,
            managed_node_available: helper_ok,
            managed_node_identity_persisted: persisted,
            managed_node_running: snap.running,
            managed_node_connected: snap.connected,
            managed_node_backend_state: if snap.backend_state.is_empty() {
                if persisted {
                    "Stopped (Identity Persisted)".to_string()
                } else {
                    "Not Connected".to_string()
                }
            } else {
                snap.backend_state
            },
            managed_node_hostname: if snap.hostname.is_empty() {
                "auraserver".to_string()
            } else {
                snap.hostname
            },
            managed_node_ip: (!snap.tailscale_ip.is_empty()).then_some(snap.tailscale_ip),
            managed_node_magic_dns: (!snap.magic_dns.is_empty()).then_some(snap.magic_dns),
            managed_node_url: (!snap.tailscale_url.is_empty()).then_some(snap.tailscale_url),
            managed_node_error: (!snap.error.is_empty()).then_some(snap.error),
        }
    }

    /// Starts or reconnects the isolated Mode B `tsnet` node.
    /// If `auth_key` is `None` or empty, reconnects using the persisted identity in `state_dir`.
    pub async fn connect(
        &self,
        auth_key: Option<String>,
        hostname: &str,
    ) -> Result<CombinedTailscaleStatus, String> {
        self.disconnect();

        let Some(bin) = self.helper_bin.clone().or_else(locate_tsnet_helper_binary) else {
            return Err(
                "aura-tsnet-helper binary not found; build AuraServer/tsnet-helper first."
                    .to_string(),
            );
        };

        let clean_key = auth_key
            .map(|k| k.trim().to_string())
            .filter(|k| !k.is_empty());
        if clean_key.is_none() && !self.identity_persisted() {
            return Err(
                "Tailscale Auth Key is required to register a new Mode B managed node.".to_string(),
            );
        }

        std::fs::create_dir_all(&self.state_dir)
            .map_err(|e| format!("Failed to create isolated tsnet state directory: {}", e))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if let Ok(meta) = std::fs::metadata(&self.state_dir) {
                let mut p = meta.permissions();
                p.set_mode(0o700);
                let _ = std::fs::set_permissions(&self.state_dir, p);
            }
        }

        let clean_host = if hostname.trim().is_empty() {
            "auraserver".to_string()
        } else {
            hostname.trim().to_lowercase()
        };

        if let Ok(mut g) = self.snapshot.lock() {
            g.running = true;
            g.connected = false;
            g.backend_state = "Starting".to_string();
            g.hostname = clean_host.clone();
            g.error.clear();
        }

        let (tx, mut rx) = watch::channel(false);
        if let Ok(mut g) = self.shutdown_tx.lock() {
            *g = Some(tx);
        }

        let mut child = tokio::process::Command::new(&bin)
            .stdin(std::process::Stdio::piped())
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::null())
            .kill_on_drop(true)
            .spawn()
            .map_err(|e| format!("Failed to launch aura-tsnet-helper: {}", e))?;

        let init_payload = serde_json::json!({
            "state_dir": self.state_dir.to_string_lossy(),
            "hostname": clean_host,
            "auth_key": clean_key.unwrap_or_default(),
            "https_port": self.https_port,
            "target_addr": format!("127.0.0.1:{}", self.https_port),
        })
        .to_string();

        if let Some(mut stdin) = child.stdin.take() {
            stdin
                .write_all(init_payload.as_bytes())
                .await
                .map_err(|e| format!("Failed to write tsnet config to helper stdin: {}", e))?;
            stdin
                .write_all(b"\n")
                .await
                .map_err(|e| format!("Failed to flush tsnet helper stdin: {}", e))?;
            // Keep `stdin` open inside the supervisor task so closing it cleanly signals shutdown
            let stdout = child
                .stdout
                .take()
                .ok_or_else(|| "Failed to capture aura-tsnet-helper stdout".to_string())?;
            let snap_arc = self.snapshot.clone();

            tokio::spawn(async move {
                let _stdin_guard = stdin;
                let mut lines = BufReader::new(stdout).lines();
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                let _ = child.kill().await;
                                break;
                            }
                        }
                        line_res = lines.next_line() => {
                            match line_res {
                                Ok(Some(line)) => {
                                    if let Ok(ev) = serde_json::from_str::<ManagedTsnetStateSnapshot>(&line) {
                                        if let Ok(mut g) = snap_arc.lock() {
                                            *g = ev;
                                        }
                                    }
                                }
                                _ => {
                                    let _ = child.wait().await;
                                    if let Ok(mut g) = snap_arc.lock() {
                                        g.running = false;
                                        g.connected = false;
                                        if g.backend_state == "Starting" || g.backend_state == "Running" {
                                            g.backend_state = "Stopped".to_string();
                                        }
                                    }
                                    break;
                                }
                            }
                        }
                    }
                }
            });
        }

        // Wait briefly (up to 4 seconds) for initial state transition or immediate error
        for _ in 0..16 {
            tokio::time::sleep(std::time::Duration::from_millis(250)).await;
            if let Ok(g) = self.snapshot.lock() {
                if g.connected || !g.error.is_empty() || !g.running {
                    break;
                }
            }
        }

        Ok(self.combined_status())
    }

    /// Disconnects the running Mode B `tsnet` node while preserving its persisted node identity on disk.
    pub fn disconnect(&self) -> CombinedTailscaleStatus {
        if let Ok(mut g) = self.shutdown_tx.lock() {
            if let Some(tx) = g.take() {
                let _ = tx.send(true);
            }
        }
        let persisted = self.identity_persisted();
        if let Ok(mut g) = self.snapshot.lock() {
            g.running = false;
            g.connected = false;
            g.backend_state = if persisted {
                "Stopped (Identity Persisted)".to_string()
            } else {
                "Disconnected".to_string()
            };
            g.tailscale_ip.clear();
            g.magic_dns.clear();
            g.tailscale_url.clear();
        }
        self.combined_status()
    }

    /// Stops the Mode B `tsnet` node and permanently removes its persisted state directory.
    pub fn remove_node(&self) -> CombinedTailscaleStatus {
        self.disconnect();
        if self.state_dir.exists() {
            let _ = std::fs::remove_dir_all(&self.state_dir);
        }
        if let Ok(mut g) = self.snapshot.lock() {
            *g = ManagedTsnetStateSnapshot {
                running: false,
                connected: false,
                backend_state: "Not Connected".to_string(),
                hostname: "auraserver".to_string(),
                ..Default::default()
            };
        }
        self.combined_status()
    }
}

#[derive(Clone)]
pub struct DiscoveryRegistry {
    peers: Arc<Mutex<HashMap<String, DiscoveredPeer>>>,
    connection_states: Arc<Mutex<HashMap<String, ConnectionState>>>,
}

impl Default for DiscoveryRegistry {
    fn default() -> Self {
        Self::new()
    }
}

impl DiscoveryRegistry {
    pub fn new() -> Self {
        Self {
            peers: Arc::new(Mutex::new(HashMap::new())),
            connection_states: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    pub fn record_discovered(&self, mut peer: DiscoveredPeer) {
        // Discovery alone never sets trusted = true
        peer.trusted = false;
        if let Ok(mut map) = self.peers.lock() {
            map.insert(peer.device_id.clone(), peer.clone());
        }
        if let Ok(mut states) = self.connection_states.lock() {
            states
                .entry(peer.device_id)
                .or_insert(ConnectionState::Discovered);
        }
    }

    pub fn set_connection_state(&self, device_id: &str, state: ConnectionState) {
        if let Ok(mut states) = self.connection_states.lock() {
            states.insert(device_id.to_string(), state);
        }
    }

    pub fn get_connection_state(&self, device_id: &str) -> ConnectionState {
        self.connection_states
            .lock()
            .ok()
            .and_then(|m| m.get(device_id).copied())
            .unwrap_or(ConnectionState::Offline)
    }

    pub fn list_discovered(&self) -> Vec<DiscoveredPeer> {
        self.peers
            .lock()
            .map(|m| m.values().cloned().collect())
            .unwrap_or_default()
    }
}

/// Spawns the local UDP discovery responder (`AURA-DISCOVER|1` on port 47132) for AuraAmp/AuraBox LAN discovery.
pub async fn spawn_udp_discovery_responder(
    server_info: DeviceInfo,
    https_port: u16,
    spki_pin: String,
    registry: DiscoveryRegistry,
    mut shutdown_rx: watch::Receiver<bool>,
) {
    let bind_addr = SocketAddr::from(([0, 0, 0, 0], UDP_DISCOVER_PORT));
    let sock = match AsyncUdpSocket::bind(bind_addr).await {
        Ok(s) => s,
        Err(e) => {
            tracing::warn!("UDP discovery listener on {} unavailable: {}", bind_addr, e);
            return;
        }
    };

    let mut buf = [0u8; 2048];
    loop {
        tokio::select! {
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
            }
            recv = sock.recv_from(&mut buf) => {
                let (len, peer_addr) = match recv {
                    Ok(v) => v,
                    Err(_) => continue,
                };
                let msg = String::from_utf8_lossy(&buf[..len]);
                let trimmed = msg.trim();
                if trimmed.starts_with("AURA-DISCOVER") {
                    let reply = serde_json::json!({
                        "protocol": "AuraConnect/1.0",
                        "service": MDNS_SERVICE_TYPE,
                        "server_id": server_info.id,
                        "server_name": server_info.name,
                        "type": "CORE",
                        "api": 1,
                        "https_port": https_port,
                        "pin": spki_pin,
                    })
                    .to_string();
                    let _ = sock.send_to(reply.as_bytes(), peer_addr).await;
                } else if let Ok(peer) = serde_json::from_str::<DiscoveredPeer>(trimmed) {
                    if peer.device_id != server_info.id {
                        let mut p = peer;
                        p.host = peer_addr.ip().to_string();
                        p.is_tailscale = is_tailscale_host(&p.host);
                        registry.record_discovered(p);
                    }
                }
            }
        }
    }
}

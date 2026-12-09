use crate::pairing::{DeviceInfo, NodeRole, Platform};
use rand::Rng;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::{Arc, Mutex};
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

/// Connects or registers an independent managed Tailscale node using an auth key (`--authkey`), state dir isolation, and `--hostname auraserver`.
pub fn connect_tailscale_managed_node(
    auth_key: &str,
    hostname: &str,
    state_dir: Option<&std::path::Path>,
) -> Result<TailscaleRuntimeStatus, String> {
    let candidates = [
        "tailscale",
        "/usr/local/bin/tailscale",
        "/opt/homebrew/bin/tailscale",
        "/Applications/Tailscale.app/Contents/MacOS/Tailscale",
        "/usr/bin/tailscale",
    ];

    let mut found_bin = None;
    for bin in candidates {
        if std::process::Command::new(bin)
            .arg("version")
            .output()
            .is_ok()
        {
            found_bin = Some(bin);
            break;
        }
    }

    let Some(bin) = found_bin else {
        return Err("Tailscale binary (CLI or tsnet helper) is required for Mode B managed node registration.".to_string());
    };

    let mut cmd = std::process::Command::new(bin);
    cmd.args([
        "up",
        "--authkey",
        auth_key,
        "--hostname",
        hostname,
        "--accept-routes=false",
        "--shields-up=true",
    ]);

    if let Some(s_dir) = state_dir {
        let state_path = s_dir.join("tailscaled.state");
        cmd.arg(format!("--state={}", state_path.display()));
    }

    let out = cmd
        .output()
        .map_err(|e| format!("Failed to execute tailscale up: {}", e))?;

    if !out.status.success() {
        let err_msg = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return Err(format!("tailscale up failed: {}", err_msg));
    }

    let mut st = detect_tailscale_status(8443);
    st.mode = "mode_b_managed_node".to_string();
    Ok(st)
}

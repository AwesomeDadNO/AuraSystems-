use crate::models::SmartHubError;
use aura_connect::{EventBus, EventKind};
use aura_db::{
    generate_random_hex, Database, MatterDiscoveredPeerRecord, MatterNodeRecord,
    SmartHubEntityRecord,
};
use http_body_util::{BodyExt, Empty, Full};
use hyper::body::Bytes;
use hyper::{Method, Request};
use hyper_util::rt::TokioIo;
use serde::{Deserialize, Serialize};
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use tokio::net::TcpStream;
use tokio::sync::watch;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MatterSetupCodeKind {
    pub format: String, // "qr" | "manual_11" | "manual_21"
    pub normalized: String,
}

pub fn parse_matter_setup_code(raw: &str) -> Result<MatterSetupCodeKind, SmartHubError> {
    let trimmed = raw.trim();
    if trimmed.to_ascii_uppercase().starts_with("MT:") {
        let upper = trimmed.to_ascii_uppercase();
        if upper.len() < 12
            || !upper[3..]
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == '_')
        {
            return Err(SmartHubError::InvalidConfig(
                "Malformed Matter MT: QR setup payload".to_string(),
            ));
        }
        return Ok(MatterSetupCodeKind {
            format: "qr".to_string(),
            normalized: upper,
        });
    }
    let digits: String = trimmed.chars().filter(|c| c.is_ascii_digit()).collect();
    if digits.len() == 11 {
        return Ok(MatterSetupCodeKind {
            format: "manual_11".to_string(),
            normalized: digits,
        });
    }
    if digits.len() == 21 {
        return Ok(MatterSetupCodeKind {
            format: "manual_21".to_string(),
            normalized: digits,
        });
    }
    Err(SmartHubError::InvalidConfig(
        "Matter setup code must be an MT:... QR string or an 11/21-digit manual pairing code"
            .to_string(),
    ))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ThreadBorderRouterInfo {
    pub name: String,
    pub hostname: String,
    pub port: u16,
    pub network_name: Option<String>,
    pub thread_version: Option<String>,
}

/// Scans local mDNS (`_matter._tcp`, `_matterc._udp`, `_meshcop._udp`) using macOS `dns-sd`
/// with a strict bounded timeout. Persists discovered peers and Thread Border Routers.
pub async fn scan_local_matter_and_thread_mdns(db: &Database) -> Vec<MatterDiscoveredPeerRecord> {
    let mut all_peers = Vec::new();
    for svc in ["_matter._tcp", "_matterc._udp", "_meshcop._udp"] {
        let peers = run_dns_sd_browse_once(svc).await;
        all_peers.extend(peers);
    }
    let _ = db.replace_matter_discovered_peers(&all_peers);
    all_peers
}

async fn run_dns_sd_browse_once(service_type: &str) -> Vec<MatterDiscoveredPeerRecord> {
    let now = time::OffsetDateTime::now_utc().unix_timestamp();
    #[cfg(target_os = "macos")]
    {
        let Ok(mut child) = tokio::process::Command::new("/usr/bin/dns-sd")
            .args(["-Z", service_type, "local"])
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::null())
            .kill_on_drop(true)
            .spawn()
        else {
            return Vec::new();
        };

        let stdout = child.stdout.take();
        tokio::time::sleep(std::time::Duration::from_millis(900)).await;
        let _ = child.kill().await;
        let _ = child.wait().await;

        let mut buf = Vec::new();
        if let Some(mut out) = stdout {
            use tokio::io::AsyncReadExt;
            let _ = out.read_to_end(&mut buf).await;
        }
        let text = String::from_utf8_lossy(&buf);
        parse_dns_sd_zone_output(service_type, &text, now)
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = (service_type, now);
        Vec::new()
    }
}

pub fn parse_dns_sd_zone_output(
    service_type: &str,
    zone_text: &str,
    now: i64,
) -> Vec<MatterDiscoveredPeerRecord> {
    let mut map: std::collections::BTreeMap<String, MatterDiscoveredPeerRecord> =
        std::collections::BTreeMap::new();
    let suffix = format!(".{}", service_type);

    for line in zone_text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with(';') || trimmed.starts_with("DATE:") {
            continue;
        }
        let Some((lhs, rhs)) = trimmed.split_once(&suffix) else {
            continue;
        };
        let instance_name = lhs.trim().replace("\\032", " ");
        if instance_name.is_empty() || instance_name == "_services" {
            continue;
        }
        let rest = rhs.trim();
        let entry =
            map.entry(instance_name.clone())
                .or_insert_with(|| MatterDiscoveredPeerRecord {
                    instance_name: instance_name.clone(),
                    service_type: service_type.to_string(),
                    hostname: String::new(),
                    port: 0,
                    discriminator: None,
                    vendor_id: None,
                    product_id: None,
                    thread_network_name: None,
                    thread_version: None,
                    txt_json: "{}".to_string(),
                    discovered_at: now,
                });

        if let Some(srv_part) = rest.strip_prefix("SRV") {
            let parts: Vec<&str> = srv_part.split_whitespace().collect();
            if parts.len() >= 4 {
                if let Ok(p) = parts[2].parse::<u16>() {
                    entry.port = p;
                }
                entry.hostname = parts[3].trim_end_matches('.').to_string();
            }
        } else if let Some(txt_part) = rest.strip_prefix("TXT") {
            let mut txt_map = serde_json::Map::new();
            for token in txt_part.split('"').filter(|s| !s.trim().is_empty()) {
                if let Some((k, v)) = token.split_once('=') {
                    txt_map.insert(k.to_string(), serde_json::Value::String(v.to_string()));
                    match k {
                        "D" => entry.discriminator = v.parse::<i64>().ok(),
                        "nn" => entry.thread_network_name = Some(v.to_string()),
                        "tv" => entry.thread_version = Some(v.to_string()),
                        "VP" => {
                            if let Some((vid, pid)) = v.split_once('+') {
                                entry.vendor_id = vid.parse::<i64>().ok();
                                entry.product_id = pid.parse::<i64>().ok();
                            }
                        }
                        _ => {}
                    }
                }
            }
            entry.txt_json = serde_json::Value::Object(txt_map).to_string();
        }
    }

    map.into_values()
        .filter(|p| !p.hostname.is_empty() || p.port > 0)
        .collect()
}

#[derive(Debug, Clone, Deserialize)]
pub struct MatterHelperEndpoint {
    pub id: String,
    pub endpoint: i64,
    pub node_id: String,
    pub name: String,
    pub domain: String,
    pub device_kind: String,
    pub state: String,
    pub available: bool,
    pub is_security_sensitive: bool,
    pub capabilities: Vec<String>,
    pub attributes: serde_json::Value,
}

#[derive(Debug, Clone, Deserialize)]
pub struct MatterHelperNode {
    pub node_id: String,
    pub name: String,
    #[serde(default)]
    pub vendor_name: String,
    #[serde(default)]
    pub product_name: String,
    pub serial_number: Option<String>,
    #[serde(default)]
    pub available: bool,
    #[serde(default)]
    pub endpoints: Vec<MatterHelperEndpoint>,
}

#[derive(Clone)]
pub struct DirectMatterSupervisor {
    db: Database,
    events: EventBus,
    fabric_dir: PathBuf,
    controller_script: Option<PathBuf>,
    node_binary: Option<PathBuf>,
    endpoint_and_token: Arc<Mutex<Option<(u16, String)>>>,
    shutdown_tx: Arc<Mutex<Option<watch::Sender<bool>>>>,
}

impl DirectMatterSupervisor {
    pub fn new(db: Database, events: EventBus, data_dir: &Path) -> Self {
        let fabric_dir = data_dir.join("matter-fabric");
        let node_binary = find_node_binary();
        let controller_script = locate_matter_controller_script();
        Self {
            db,
            events,
            fabric_dir,
            controller_script,
            node_binary,
            endpoint_and_token: Arc::new(Mutex::new(None)),
            shutdown_tx: Arc::new(Mutex::new(None)),
        }
    }

    pub fn runtime_available(&self) -> bool {
        self.node_binary.is_some() && self.controller_script.is_some()
    }

    pub fn start(&self) {
        self.stop();
        let Ok(mut cfg) = self.db.get_smarthub_config() else {
            return;
        };
        if !cfg.direct_matter_enabled {
            cfg.direct_matter_state = "disabled".to_string();
            let _ = self.db.update_smarthub_config(&cfg);
            return;
        }
        let (Some(node_bin), Some(script)) =
            (self.node_binary.clone(), self.controller_script.clone())
        else {
            cfg.direct_matter_state = "not_bundled".to_string();
            cfg.direct_matter_last_error = Some(
                "Node.js runtime or matter/aura-matter-controller.mjs (+ node_modules/@project-chip) not found"
                    .to_string(),
            );
            let _ = self.db.update_smarthub_config(&cfg);
            return;
        };

        let _ = std::fs::create_dir_all(&self.fabric_dir);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if let Ok(meta) = std::fs::metadata(&self.fabric_dir) {
                let mut p = meta.permissions();
                p.set_mode(0o700);
                let _ = std::fs::set_permissions(&self.fabric_dir, p);
            }
        }

        cfg.direct_matter_state = "starting".to_string();
        cfg.direct_matter_last_error = None;
        let _ = self.db.update_smarthub_config(&cfg);

        let (tx, mut rx) = watch::channel(false);
        if let Ok(mut g) = self.shutdown_tx.lock() {
            *g = Some(tx);
        }

        let sup = self.clone();
        let fabric_label = cfg.direct_matter_fabric_label.clone();

        tokio::spawn(async move {
            let mut backoff_secs = 2u64;
            loop {
                if *rx.borrow() {
                    return;
                }
                let Ok(port) = TcpListener::bind("127.0.0.1:0")
                    .and_then(|l| l.local_addr())
                    .map(|a| a.port())
                else {
                    return;
                };
                let token = generate_random_hex(32);
                if let Ok(mut g) = sup.endpoint_and_token.lock() {
                    *g = Some((port, token.clone()));
                }

                let work_dir = script.parent().unwrap_or_else(|| Path::new("."));
                let mut child = match tokio::process::Command::new(&node_bin)
                    .arg(&script)
                    .current_dir(work_dir)
                    .env("AURA_MATTER_PORT", port.to_string())
                    .env("AURA_MATTER_TOKEN", &token)
                    .env("AURA_MATTER_DATA", &sup.fabric_dir)
                    .env("AURA_MATTER_FABRIC_LABEL", &fabric_label)
                    .stdout(std::process::Stdio::null())
                    .stderr(std::process::Stdio::piped())
                    .kill_on_drop(true)
                    .spawn()
                {
                    Ok(c) => c,
                    Err(e) => {
                        if let Ok(mut c) = sup.db.get_smarthub_config() {
                            c.direct_matter_state = "error".to_string();
                            c.direct_matter_last_error = Some(e.to_string());
                            let _ = sup.db.update_smarthub_config(&c);
                        }
                        return;
                    }
                };

                let mut ready = false;
                for _ in 0..40 {
                    if *rx.borrow() {
                        let _ = child.kill().await;
                        return;
                    }
                    if helper_http_get(port, &token, "/health").await.is_ok() {
                        ready = true;
                        break;
                    }
                    tokio::time::sleep(std::time::Duration::from_millis(250)).await;
                }

                if ready {
                    if let Ok(mut c) = sup.db.get_smarthub_config() {
                        c.direct_matter_state = "running".to_string();
                        c.direct_matter_last_error = None;
                        let _ = sup.db.update_smarthub_config(&c);
                    }
                    let _ = sup.sync_nodes_from_helper().await;

                    let sup_sse = sup.clone();
                    let rx_sse = rx.clone();
                    let sse_handle = tokio::spawn(async move {
                        let _ = subscribe_helper_sse(&sup_sse, port, &token, rx_sse).await;
                    });

                    tokio::select! {
                        _ = rx.changed() => {
                            let _ = child.kill().await;
                            sse_handle.abort();
                            return;
                        }
                        _ = child.wait() => {
                            sse_handle.abort();
                        }
                    }
                } else {
                    let _ = child.kill().await;
                }

                if *rx.borrow() {
                    return;
                }
                if let Ok(mut c) = sup.db.get_smarthub_config() {
                    c.direct_matter_state = "error".to_string();
                    c.direct_matter_last_error =
                        Some("Matter controller restarted; retrying...".to_string());
                    let _ = sup.db.update_smarthub_config(&c);
                }
                tokio::time::sleep(std::time::Duration::from_secs(backoff_secs)).await;
                backoff_secs = (backoff_secs * 2).min(30);
            }
        });
    }

    pub fn stop(&self) {
        if let Ok(mut g) = self.shutdown_tx.lock() {
            if let Some(tx) = g.take() {
                let _ = tx.send(true);
            }
        }
        if let Ok(mut g) = self.endpoint_and_token.lock() {
            *g = None;
        }
    }

    fn current_conn(&self) -> Result<(u16, String), SmartHubError> {
        self.endpoint_and_token
            .lock()
            .ok()
            .and_then(|g| g.clone())
            .ok_or_else(|| {
                SmartHubError::Unreachable("Direct Matter controller is not running".to_string())
            })
    }

    pub async fn sync_nodes_from_helper(&self) -> Result<Vec<MatterNodeRecord>, SmartHubError> {
        let (port, token) = self.current_conn()?;
        let val = helper_http_get(port, &token, "/nodes").await?;
        let nodes: Vec<MatterHelperNode> =
            serde_json::from_value(val["nodes"].clone()).unwrap_or_default();
        self.persist_helper_nodes(&nodes, None)
    }

    pub async fn discover_commissionable(&self) -> Result<serde_json::Value, SmartHubError> {
        let (port, token) = self.current_conn()?;
        helper_http_get(port, &token, "/discover").await
    }

    pub async fn commission(
        &self,
        code: &str,
        custom_name: Option<&str>,
        room_name: Option<&str>,
    ) -> Result<MatterNodeRecord, SmartHubError> {
        let parsed = parse_matter_setup_code(code)?;
        let (port, token) = self.current_conn()?;
        let resp = helper_http_post(
            port,
            &token,
            "/commission",
            &serde_json::json!({ "code": parsed.normalized }),
        )
        .await?;
        let mut node: MatterHelperNode = serde_json::from_value(resp["node"].clone())
            .map_err(|e| SmartHubError::ServiceRejected(format!("Invalid node payload: {}", e)))?;
        if let Some(n) = custom_name.map(str::trim).filter(|s| !s.is_empty()) {
            node.name = n.to_string();
        }
        let persisted = self.persist_helper_nodes(&[node], room_name)?;
        persisted
            .into_iter()
            .next()
            .ok_or_else(|| SmartHubError::ServiceRejected("Node missing after commission".into()))
    }

    pub async fn send_command(
        &self,
        matter_ep_id: &str,
        action: &str,
        parameters: &serde_json::Value,
    ) -> Result<Vec<SmartHubEntityRecord>, SmartHubError> {
        let (port, token) = self.current_conn()?;
        let resp = helper_http_post(
            port,
            &token,
            "/command",
            &serde_json::json!({
                "id": matter_ep_id,
                "action": action,
                "parameters": parameters,
            }),
        )
        .await?;
        let node: MatterHelperNode = serde_json::from_value(resp["node"].clone())
            .map_err(|e| SmartHubError::ServiceRejected(e.to_string()))?;
        let _ = self.persist_helper_nodes(std::slice::from_ref(&node), None)?;
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        Ok(node_to_entities(&node, None, now))
    }

    pub async fn open_multi_admin(
        &self,
        node_id: &str,
    ) -> Result<serde_json::Value, SmartHubError> {
        let (port, token) = self.current_conn()?;
        helper_http_post(
            port,
            &token,
            &format!("/nodes/{}/multi-admin", node_id),
            &serde_json::json!({}),
        )
        .await
    }

    pub async fn remove_node(&self, node_id: &str) -> Result<(), SmartHubError> {
        if let Ok((port, token)) = self.current_conn() {
            let _ = helper_http_delete(port, &token, &format!("/nodes/{}", node_id)).await;
        }
        self.db.delete_matter_node(node_id)?;
        if let Ok(mut cfg) = self.db.get_smarthub_config() {
            cfg.direct_matter_nodes_count = self.db.list_matter_nodes()?.len();
            let _ = self.db.update_smarthub_config(&cfg);
        }
        Ok(())
    }

    fn persist_helper_nodes(
        &self,
        nodes: &[MatterHelperNode],
        room_override: Option<&str>,
    ) -> Result<Vec<MatterNodeRecord>, SmartHubError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let mut out_nodes = Vec::new();
        let mut out_entities = Vec::new();
        for n in nodes {
            let rec = MatterNodeRecord {
                node_id: n.node_id.clone(),
                name: n.name.clone(),
                vendor_name: n.vendor_name.clone(),
                product_name: n.product_name.clone(),
                serial_number: n.serial_number.clone(),
                room_id: room_override.map(|r| r.to_ascii_lowercase().replace(' ', "_")),
                room_name: room_override.map(|r| r.to_string()),
                transport: "ip".to_string(),
                available: n.available,
                multi_admin_fabrics: 1,
                endpoints_json: serde_json::to_string(
                    &n.endpoints
                        .iter()
                        .map(|e| &e.device_kind)
                        .collect::<Vec<_>>(),
                )
                .unwrap_or_else(|_| "[]".to_string()),
                commissioned_at: now,
                last_seen_at: now,
                updated_at: now,
            };
            self.db.upsert_matter_node(&rec)?;
            out_nodes.push(rec);
            out_entities.extend(node_to_entities(n, room_override, now));
        }

        for e in &out_entities {
            self.db.upsert_smarthub_entity(e)?;
        }
        if let Ok(mut cfg) = self.db.get_smarthub_config() {
            cfg.direct_matter_nodes_count = self.db.list_matter_nodes()?.len();
            let _ = self.db.update_smarthub_config(&cfg);
        }
        Ok(out_nodes)
    }
}

fn node_to_entities(
    node: &MatterHelperNode,
    room_override: Option<&str>,
    now: i64,
) -> Vec<SmartHubEntityRecord> {
    node.endpoints
        .iter()
        .map(|ep| {
            let mut attrs = match ep.attributes.as_object() {
                Some(m) => m.clone(),
                None => serde_json::Map::new(),
            };
            attrs.insert(
                "matter_ep_id".to_string(),
                serde_json::Value::String(ep.id.clone()),
            );
            attrs.insert(
                "matter_node_id".to_string(),
                serde_json::Value::String(node.node_id.clone()),
            );
            SmartHubEntityRecord {
                entity_id: format!("matter.{}.{}", node.node_id, ep.endpoint),
                domain: ep.domain.clone(),
                device_kind: ep.device_kind.clone(),
                friendly_name: ep.name.clone(),
                room_id: room_override.map(|r| r.to_ascii_lowercase().replace(' ', "_")),
                room_name: room_override.map(|r| r.to_string()),
                protocol_source: "direct_matter".to_string(),
                available: ep.available,
                is_security_sensitive: ep.is_security_sensitive,
                state: ep.state.clone(),
                capabilities_json: serde_json::to_string(&ep.capabilities)
                    .unwrap_or_else(|_| "[]".to_string()),
                attributes_json: serde_json::Value::Object(attrs).to_string(),
                last_changed_at: now,
                updated_at: now,
            }
        })
        .collect()
}

fn find_node_binary() -> Option<PathBuf> {
    for candidate in [
        "/usr/local/bin/node",
        "/opt/homebrew/bin/node",
        "/usr/bin/node",
    ] {
        let p = Path::new(candidate);
        if p.is_file() {
            return Some(p.to_path_buf());
        }
    }
    if let Ok(path_var) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_var) {
            let p = dir.join("node");
            if p.is_file() {
                return Some(p);
            }
        }
    }
    None
}

fn locate_matter_controller_script() -> Option<PathBuf> {
    if let Ok(dir) = std::env::var("AURA_MATTER_DIR") {
        let p = PathBuf::from(dir).join("aura-matter-controller.mjs");
        if p.is_file() && p.parent()?.join("node_modules/@project-chip").is_dir() {
            return Some(p);
        }
    }
    let mut candidates = vec![PathBuf::from("matter")];
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            candidates.push(dir.join("matter"));
            candidates.push(dir.join("../matter"));
            candidates.push(dir.join("../../matter"));
            candidates.push(dir.join("../../../matter"));
        }
    }
    for root in candidates {
        let script = root.join("aura-matter-controller.mjs");
        if script.is_file() && root.join("node_modules/@project-chip").is_dir() {
            return Some(script);
        }
    }
    None
}

async fn helper_http_get(
    port: u16,
    token: &str,
    path: &str,
) -> Result<serde_json::Value, SmartHubError> {
    let addr = format!("127.0.0.1:{}", port);
    let stream = TcpStream::connect(&addr)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let io = TokioIo::new(stream);
    let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    tokio::spawn(async move {
        let _ = conn.await;
    });
    let req = Request::builder()
        .method(Method::GET)
        .uri(path)
        .header("Host", addr)
        .header("Authorization", format!("Bearer {}", token))
        .body(Empty::<Bytes>::new())
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let resp = sender
        .send_request(req)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let status = resp.status();
    let raw = resp
        .into_body()
        .collect()
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?
        .to_bytes();
    let parsed: serde_json::Value = serde_json::from_slice(&raw).unwrap_or_default();
    if !status.is_success() {
        return Err(SmartHubError::ServiceRejected(
            parsed["error"]
                .as_str()
                .unwrap_or("Matter helper error")
                .to_string(),
        ));
    }
    Ok(parsed)
}

async fn helper_http_post(
    port: u16,
    token: &str,
    path: &str,
    body: &serde_json::Value,
) -> Result<serde_json::Value, SmartHubError> {
    let addr = format!("127.0.0.1:{}", port);
    let stream = TcpStream::connect(&addr)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let io = TokioIo::new(stream);
    let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    tokio::spawn(async move {
        let _ = conn.await;
    });
    let req = Request::builder()
        .method(Method::POST)
        .uri(path)
        .header("Host", addr)
        .header("Authorization", format!("Bearer {}", token))
        .header("Content-Type", "application/json")
        .body(Full::new(Bytes::from(body.to_string())))
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let resp = sender
        .send_request(req)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let status = resp.status();
    let raw = resp
        .into_body()
        .collect()
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?
        .to_bytes();
    let parsed: serde_json::Value = serde_json::from_slice(&raw).unwrap_or_default();
    if !status.is_success() {
        return Err(SmartHubError::ServiceRejected(
            parsed["error"]
                .as_str()
                .unwrap_or("Matter helper error")
                .to_string(),
        ));
    }
    Ok(parsed)
}

async fn helper_http_delete(
    port: u16,
    token: &str,
    path: &str,
) -> Result<serde_json::Value, SmartHubError> {
    let addr = format!("127.0.0.1:{}", port);
    let stream = TcpStream::connect(&addr)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let io = TokioIo::new(stream);
    let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    tokio::spawn(async move {
        let _ = conn.await;
    });
    let req = Request::builder()
        .method(Method::DELETE)
        .uri(path)
        .header("Host", addr)
        .header("Authorization", format!("Bearer {}", token))
        .body(Empty::<Bytes>::new())
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let resp = sender
        .send_request(req)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let raw = resp
        .into_body()
        .collect()
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?
        .to_bytes();
    Ok(serde_json::from_slice(&raw).unwrap_or_default())
}

async fn subscribe_helper_sse(
    sup: &DirectMatterSupervisor,
    port: u16,
    token: &str,
    mut rx: watch::Receiver<bool>,
) -> Result<(), SmartHubError> {
    let addr = format!("127.0.0.1:{}", port);
    let stream = TcpStream::connect(&addr)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let io = TokioIo::new(stream);
    let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    tokio::spawn(async move {
        let _ = conn.await;
    });
    let req = Request::builder()
        .method(Method::GET)
        .uri("/events")
        .header("Host", addr)
        .header("Authorization", format!("Bearer {}", token))
        .body(Empty::<Bytes>::new())
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let resp = sender
        .send_request(req)
        .await
        .map_err(|e| SmartHubError::Unreachable(e.to_string()))?;
    let mut body = resp.into_body();
    let mut buf = String::new();
    loop {
        tokio::select! {
            _ = rx.changed() => {
                if *rx.borrow() {
                    return Ok(());
                }
            }
            frame = body.frame() => {
                let Some(Ok(f)) = frame else {
                    return Ok(());
                };
                if let Some(bytes) = f.data_ref() {
                    buf.push_str(&String::from_utf8_lossy(bytes));
                    while let Some(pos) = buf.find("\n\n") {
                        let block = buf[..pos].to_string();
                        buf.drain(..pos + 2);
                        for line in block.lines() {
                            if let Some(json_str) = line.strip_prefix("data:") {
                                if let Ok(v) = serde_json::from_str::<serde_json::Value>(json_str.trim()) {
                                    if let Some(nid) = v["node_id"].as_str() {
                                        let _ = sup.sync_nodes_from_helper().await;
                                        sup.events.publish(
                                            EventKind::SmartHubStateChanged,
                                            None,
                                            None,
                                            None,
                                            None,
                                            serde_json::json!({
                                                "protocol_source": "direct_matter",
                                                "node_id": nid,
                                            }),
                                        );
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

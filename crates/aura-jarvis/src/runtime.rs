use crate::models::{JarvisError, RuntimeMetricsSnapshot};
use http_body_util::{BodyExt, Empty, Full};
use hyper::body::Bytes;
use hyper::{Method, Request};
use hyper_util::rt::TokioIo;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::{IpAddr, TcpListener};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};
use tokio::net::TcpStream;
use tokio::sync::{mpsc, watch, Semaphore};
use url::Url;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InferenceRequest {
    pub request_id: Option<String>,
    pub system_prompt: String,
    pub user_prompt: String,
    pub max_tokens: usize,
    pub temperature: f32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InferenceOutput {
    pub text: String,
    pub backend_id: String,
    pub latency_ms: u64,
}

#[derive(Clone)]
pub enum InferenceBackend {
    /// Connects to a local llama.cpp HTTP server (`llama-server`) or local Ollama on loopback/RFC1918/Tailscale.
    LlamaServerHttp {
        endpoint: String,
        model_name: String,
        apple_metal: bool,
    },
    /// Spawns a dedicated local `llama-cli` subprocess with bounded threads and token count.
    LlamaCliSubprocess {
        binary_path: PathBuf,
        model_path: PathBuf,
        threads: usize,
        apple_metal: bool,
    },
    /// Honest live state when disabled, not configured, loading, or failed.
    Unavailable {
        state: String, // "disabled" | "not_configured" | "loading" | "failed"
        reason: String,
        last_error: Option<String>,
    },
    /// Explicit deterministic test double for automated unit/integration tests.
    TestDouble {
        label: String,
        simulated_delay_ms: u64,
    },
}

/// Validates that an inference endpoint is strictly local/private and never a cloud AI API.
pub fn validate_local_inference_url(raw: &str) -> Result<Url, JarvisError> {
    let parsed = Url::parse(raw.trim())
        .map_err(|e| JarvisError::PolicyDenied(format!("Invalid inference endpoint URL: {}", e)))?;
    let scheme = parsed.scheme();
    if scheme != "http" && scheme != "https" {
        return Err(JarvisError::PolicyDenied(format!(
            "Unsupported inference URL scheme '{}'; only http/https allowed",
            scheme
        )));
    }
    let host = parsed
        .host_str()
        .ok_or_else(|| JarvisError::PolicyDenied("Missing host in inference URL".to_string()))?
        .to_ascii_lowercase();

    let is_local_name =
        host == "localhost" || host.ends_with(".local") || host.ends_with(".ts.net");
    let is_private_ip = if let Ok(ip) = host.trim_matches(['[', ']']).parse::<IpAddr>() {
        match ip {
            IpAddr::V4(v4) => {
                v4.is_loopback()
                    || v4.is_private()
                    || v4.is_link_local()
                    || (v4.octets()[0] == 100 && (v4.octets()[1] & 0b1100_0000) == 64)
            }
            IpAddr::V6(v6) => v6.is_loopback() || v6.is_unique_local(),
        }
    } else {
        false
    };

    if !is_local_name && !is_private_ip {
        return Err(JarvisError::PolicyDenied(format!(
            "External/cloud inference host '{}' is forbidden; Jarvis enforces local-only execution",
            host
        )));
    }
    Ok(parsed)
}

#[derive(Clone)]
pub struct JarvisRuntimeSupervisor {
    backend: Arc<RwLock<InferenceBackend>>,
    semaphore: Arc<Semaphore>,
    max_queue_depth: usize,
    timeout_ms: Arc<AtomicU64>,
    queued_jobs: Arc<AtomicUsize>,
    completed_jobs: Arc<AtomicU64>,
    timed_out_jobs: Arc<AtomicU64>,
    cancelled_jobs: Arc<AtomicU64>,
    total_latency_ms: Arc<AtomicU64>,
    active_cancellations: Arc<Mutex<HashMap<String, watch::Sender<bool>>>>,
    managed_shutdown: Arc<Mutex<Option<watch::Sender<bool>>>>,
}

impl JarvisRuntimeSupervisor {
    pub fn new(max_queue_depth: usize, timeout_ms: u64) -> Self {
        Self {
            backend: Arc::new(RwLock::new(InferenceBackend::Unavailable {
                state: "disabled".to_string(),
                reason: "Jarvis is disabled".to_string(),
                last_error: None,
            })),
            semaphore: Arc::new(Semaphore::new(2)),
            max_queue_depth: max_queue_depth.max(1),
            timeout_ms: Arc::new(AtomicU64::new(timeout_ms.max(50))),
            queued_jobs: Arc::new(AtomicUsize::new(0)),
            completed_jobs: Arc::new(AtomicU64::new(0)),
            timed_out_jobs: Arc::new(AtomicU64::new(0)),
            cancelled_jobs: Arc::new(AtomicU64::new(0)),
            total_latency_ms: Arc::new(AtomicU64::new(0)),
            active_cancellations: Arc::new(Mutex::new(HashMap::new())),
            managed_shutdown: Arc::new(Mutex::new(None)),
        }
    }

    pub fn set_backend(&self, backend: InferenceBackend) -> Result<(), JarvisError> {
        if let InferenceBackend::LlamaServerHttp { ref endpoint, .. } = backend {
            validate_local_inference_url(endpoint)?;
        }
        if let Ok(mut guard) = self.backend.write() {
            *guard = backend;
        }
        Ok(())
    }

    pub fn set_timeout_ms(&self, timeout_ms: u64) {
        self.timeout_ms.store(timeout_ms.max(50), Ordering::Relaxed);
    }

    pub fn backend_snapshot(&self) -> InferenceBackend {
        self.backend
            .read()
            .map(|g| g.clone())
            .unwrap_or(InferenceBackend::Unavailable {
                state: "failed".to_string(),
                reason: "Runtime lock unavailable".to_string(),
                last_error: Some("Runtime lock unavailable".to_string()),
            })
    }

    pub fn stop_managed_server(&self) {
        if let Ok(mut g) = self.managed_shutdown.lock() {
            if let Some(tx) = g.take() {
                let _ = tx.send(true);
            }
        }
    }

    /// Launches and supervises a local `llama-server` process for `model_path`, transitioning
    /// backend state `loading` -> `ready` (with Apple Metal `-ngl 99` on macOS ARM64) or `failed`.
    pub fn start_managed_llama_server(
        &self,
        binary_path: &Path,
        model_path: &Path,
        model_name: &str,
        ctx_tokens: usize,
    ) {
        self.stop_managed_server();

        let port = match TcpListener::bind("127.0.0.1:0").and_then(|l| l.local_addr()) {
            Ok(a) => a.port(),
            Err(e) => {
                let _ = self.set_backend(InferenceBackend::Unavailable {
                    state: "failed".to_string(),
                    reason: format!("Failed to allocate local port for llama-server: {}", e),
                    last_error: Some(e.to_string()),
                });
                return;
            }
        };

        let endpoint = format!("http://127.0.0.1:{}", port);
        let apple_metal = cfg!(all(target_os = "macos", target_arch = "aarch64"));

        let _ = self.set_backend(InferenceBackend::Unavailable {
            state: "loading".to_string(),
            reason: format!("Loading {} into local runtime...", model_name),
            last_error: None,
        });

        let (tx, mut rx) = watch::channel(false);
        if let Ok(mut g) = self.managed_shutdown.lock() {
            *g = Some(tx);
        }

        let sup = self.clone();
        let bin = binary_path.to_path_buf();
        let mpath = model_path.to_path_buf();
        let mname = model_name.to_string();

        tokio::spawn(async move {
            let mut cmd = tokio::process::Command::new(&bin);
            cmd.arg("-m")
                .arg(&mpath)
                .arg("--host")
                .arg("127.0.0.1")
                .arg("--port")
                .arg(port.to_string())
                .arg("-c")
                .arg(ctx_tokens.clamp(1024, 16384).to_string())
                .arg("-t")
                .arg("4")
                .kill_on_drop(true);
            if apple_metal {
                cmd.arg("-ngl").arg("99");
            }

            let mut child = match cmd.spawn() {
                Ok(c) => c,
                Err(e) => {
                    let _ = sup.set_backend(InferenceBackend::Unavailable {
                        state: "failed".to_string(),
                        reason: format!("Failed to launch llama-server: {}", e),
                        last_error: Some(e.to_string()),
                    });
                    return;
                }
            };

            let mut ready = false;
            for _ in 0..120 {
                if *rx.borrow() {
                    let _ = child.kill().await;
                    return;
                }
                if let Ok(Some(exit)) = child.try_wait() {
                    let _ = sup.set_backend(InferenceBackend::Unavailable {
                        state: "failed".to_string(),
                        reason: format!("llama-server exited early ({})", exit),
                        last_error: Some(format!("Exit status {}", exit)),
                    });
                    return;
                }
                if probe_llama_server_health(&endpoint).await {
                    ready = true;
                    break;
                }
                tokio::time::sleep(Duration::from_millis(500)).await;
            }

            if !ready {
                let _ = child.kill().await;
                let _ = sup.set_backend(InferenceBackend::Unavailable {
                    state: "failed".to_string(),
                    reason: "Timed out waiting for llama-server /health readiness".to_string(),
                    last_error: Some("Startup health timeout (60s)".to_string()),
                });
                return;
            }

            let _ = sup.set_backend(InferenceBackend::LlamaServerHttp {
                endpoint: endpoint.clone(),
                model_name: mname,
                apple_metal,
            });

            loop {
                tokio::select! {
                    _ = rx.changed() => {
                        if *rx.borrow() {
                            let _ = child.kill().await;
                            return;
                        }
                    }
                    status = child.wait() => {
                        let msg = match status {
                            Ok(s) => format!("llama-server stopped ({})", s),
                            Err(e) => format!("llama-server wait error: {}", e),
                        };
                        let _ = sup.set_backend(InferenceBackend::Unavailable {
                            state: "failed".to_string(),
                            reason: msg.clone(),
                            last_error: Some(msg),
                        });
                        return;
                    }
                }
            }
        });
    }

    pub fn cancel_request(&self, request_id: &str) -> bool {
        if let Ok(mut map) = self.active_cancellations.lock() {
            if let Some(tx) = map.remove(request_id) {
                let _ = tx.send(true);
                self.cancelled_jobs.fetch_add(1, Ordering::Relaxed);
                return true;
            }
        }
        false
    }

    pub fn metrics(&self) -> RuntimeMetricsSnapshot {
        let b = self.backend_snapshot();
        let (state, name, metal, last_err) = match b {
            InferenceBackend::LlamaServerHttp {
                model_name,
                apple_metal,
                ..
            } => (
                "ready".to_string(),
                format!("llama_server:{}", model_name),
                apple_metal,
                None,
            ),
            InferenceBackend::LlamaCliSubprocess {
                model_path,
                apple_metal,
                ..
            } => (
                "ready".to_string(),
                format!(
                    "llama_cli:{}",
                    model_path
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or("model.gguf")
                ),
                apple_metal,
                None,
            ),
            InferenceBackend::Unavailable {
                state,
                reason,
                last_error,
            } => (state, reason, false, last_error),
            InferenceBackend::TestDouble { label, .. } => (
                "ready".to_string(),
                format!("test_double:{}", label),
                false,
                None,
            ),
        };
        let completed = self.completed_jobs.load(Ordering::Relaxed);
        let total_lat = self.total_latency_ms.load(Ordering::Relaxed);
        RuntimeMetricsSnapshot {
            backend_state: state,
            active_backend: name,
            apple_metal_active: metal,
            local_only_enforced: true,
            last_error: last_err,
            queued_jobs: self.queued_jobs.load(Ordering::Relaxed),
            max_queue_depth: self.max_queue_depth,
            completed_jobs: completed,
            timed_out_jobs: self.timed_out_jobs.load(Ordering::Relaxed),
            cancelled_jobs: self.cancelled_jobs.load(Ordering::Relaxed),
            avg_latency_ms: total_lat.checked_div(completed).unwrap_or(0),
        }
    }

    pub async fn generate(&self, req: InferenceRequest) -> Result<InferenceOutput, JarvisError> {
        let (tx, mut rx) = mpsc::channel::<String>(128);
        let req_id = req.request_id.clone();
        let (backend_id, latency_ms) = self
            .generate_stream_inner(req, tx, req_id.as_deref())
            .await?;
        let mut full = String::new();
        while let Some(tok) = rx.recv().await {
            full.push_str(&tok);
        }
        Ok(InferenceOutput {
            text: full.trim().to_string(),
            backend_id,
            latency_ms,
        })
    }

    pub async fn generate_stream(
        &self,
        req: InferenceRequest,
        token_tx: mpsc::Sender<String>,
    ) -> Result<InferenceOutput, JarvisError> {
        let req_id = req.request_id.clone();
        let (backend_id, latency_ms) = self
            .generate_stream_inner(req, token_tx, req_id.as_deref())
            .await?;
        Ok(InferenceOutput {
            text: String::new(),
            backend_id,
            latency_ms,
        })
    }

    async fn generate_stream_inner(
        &self,
        req: InferenceRequest,
        token_tx: mpsc::Sender<String>,
        request_id: Option<&str>,
    ) -> Result<(String, u64), JarvisError> {
        let current_q = self.queued_jobs.fetch_add(1, Ordering::SeqCst);
        if current_q >= self.max_queue_depth {
            self.queued_jobs.fetch_sub(1, Ordering::SeqCst);
            return Err(JarvisError::RuntimeBusy);
        }

        struct QueueGuard(Arc<AtomicUsize>);
        impl Drop for QueueGuard {
            fn drop(&mut self) {
                self.0.fetch_sub(1, Ordering::SeqCst);
            }
        }
        let _q_guard = QueueGuard(self.queued_jobs.clone());

        let (cancel_tx, mut cancel_rx) = watch::channel(false);
        if let Some(rid) = request_id {
            if let Ok(mut map) = self.active_cancellations.lock() {
                map.insert(rid.to_string(), cancel_tx);
            }
        }
        struct CancelCleanup {
            id: Option<String>,
            map: Arc<Mutex<HashMap<String, watch::Sender<bool>>>>,
        }
        impl Drop for CancelCleanup {
            fn drop(&mut self) {
                if let Some(ref rid) = self.id {
                    if let Ok(mut m) = self.map.lock() {
                        m.remove(rid);
                    }
                }
            }
        }
        let _cancel_cleanup = CancelCleanup {
            id: request_id.map(|s| s.to_string()),
            map: self.active_cancellations.clone(),
        };

        let timeout_ms = self.timeout_ms.load(Ordering::Relaxed);
        let permit =
            tokio::time::timeout(Duration::from_millis(timeout_ms), self.semaphore.acquire())
                .await
                .map_err(|_| {
                    self.timed_out_jobs.fetch_add(1, Ordering::Relaxed);
                    JarvisError::InferenceTimeout(timeout_ms)
                })?
                .map_err(|_| JarvisError::InferenceCancelled)?;
        let _permit = permit;

        let backend = self.backend_snapshot();
        let started = Instant::now();
        let fut = execute_backend_stream(backend, req, token_tx);

        tokio::select! {
            _ = cancel_rx.changed() => {
                if *cancel_rx.borrow() {
                    return Err(JarvisError::InferenceCancelled);
                }
                Err(JarvisError::InferenceCancelled)
            }
            res = tokio::time::timeout(Duration::from_millis(timeout_ms), fut) => {
                match res {
                    Ok(Ok(backend_id)) => {
                        let elapsed = started.elapsed().as_millis() as u64;
                        self.completed_jobs.fetch_add(1, Ordering::Relaxed);
                        self.total_latency_ms.fetch_add(elapsed, Ordering::Relaxed);
                        Ok((backend_id, elapsed))
                    }
                    Ok(Err(e)) => Err(e),
                    Err(_) => {
                        self.timed_out_jobs.fetch_add(1, Ordering::Relaxed);
                        Err(JarvisError::InferenceTimeout(timeout_ms))
                    }
                }
            }
        }
    }
}

async fn probe_llama_server_health(endpoint: &str) -> bool {
    let Ok(url) = Url::parse(endpoint) else {
        return false;
    };
    let host = url.host_str().unwrap_or("127.0.0.1");
    let port = url.port_or_known_default().unwrap_or(8091);
    let addr = format!("{}:{}", host, port);
    let Ok(Ok(stream)) =
        tokio::time::timeout(Duration::from_millis(400), TcpStream::connect(&addr)).await
    else {
        return false;
    };
    let io = TokioIo::new(stream);
    let Ok(Ok((mut sender, conn))) = tokio::time::timeout(
        Duration::from_millis(400),
        hyper::client::conn::http1::handshake(io),
    )
    .await
    else {
        return false;
    };
    tokio::spawn(async move {
        let _ = conn.await;
    });
    let Ok(req) = Request::builder()
        .method(Method::GET)
        .uri("/health")
        .header("Host", addr)
        .body(Empty::<Bytes>::new())
    else {
        return false;
    };
    match tokio::time::timeout(Duration::from_millis(600), sender.send_request(req)).await {
        Ok(Ok(resp)) => resp.status().is_success(),
        _ => false,
    }
}

async fn execute_backend_stream(
    backend: InferenceBackend,
    req: InferenceRequest,
    token_tx: mpsc::Sender<String>,
) -> Result<String, JarvisError> {
    match backend {
        InferenceBackend::Unavailable { reason, .. } => {
            Err(JarvisError::RuntimeUnavailable(reason))
        }
        InferenceBackend::TestDouble {
            label,
            simulated_delay_ms,
        } => {
            if simulated_delay_ms > 0 {
                tokio::time::sleep(Duration::from_millis(simulated_delay_ms)).await;
            }
            let text = format!(
                "[{}] Local analysis synthesized for query ({} chars).",
                label,
                req.user_prompt.len()
            );
            for word in text.split_inclusive(' ') {
                let _ = token_tx.send(word.to_string()).await;
            }
            Ok(format!("test_double:{}", label))
        }
        InferenceBackend::LlamaCliSubprocess {
            binary_path,
            model_path,
            threads,
            ..
        } => {
            let prompt = format!(
                "{}\n\nUser: {}\nAssistant:",
                req.system_prompt, req.user_prompt
            );
            let max_tokens = req.max_tokens.clamp(32, 1024).to_string();
            let threads_str = threads.clamp(1, 8).to_string();
            let out = tokio::process::Command::new(&binary_path)
                .arg("-m")
                .arg(&model_path)
                .arg("-p")
                .arg(prompt)
                .arg("-n")
                .arg(max_tokens)
                .arg("-t")
                .arg(threads_str)
                .arg("--no-display-prompt")
                .kill_on_drop(true)
                .output()
                .await?;
            if !out.status.success() {
                let stderr = String::from_utf8_lossy(&out.stderr);
                return Err(JarvisError::RuntimeUnavailable(format!(
                    "llama-cli exited with {}: {}",
                    out.status,
                    stderr.trim()
                )));
            }
            let text = String::from_utf8_lossy(&out.stdout).trim().to_string();
            let _ = token_tx.send(text).await;
            Ok("llama_cli".to_string())
        }
        InferenceBackend::LlamaServerHttp {
            endpoint,
            model_name,
            ..
        } => {
            let url = validate_local_inference_url(&endpoint)?;
            let host = url.host_str().unwrap_or("127.0.0.1");
            let port = url.port_or_known_default().unwrap_or(8091);
            let addr = format!("{}:{}", host, port);
            let stream = TcpStream::connect(&addr).await.map_err(|e| {
                JarvisError::RuntimeUnavailable(format!(
                    "Local llama-server unreachable at {}: {}",
                    addr, e
                ))
            })?;
            let io = TokioIo::new(stream);
            let (mut sender, conn) = hyper::client::conn::http1::handshake(io)
                .await
                .map_err(|e| JarvisError::RuntimeUnavailable(e.to_string()))?;
            tokio::spawn(async move {
                let _ = conn.await;
            });

            let body_json = serde_json::json!({
                "model": model_name,
                "messages": [
                    {"role": "system", "content": req.system_prompt},
                    {"role": "user", "content": req.user_prompt}
                ],
                "max_tokens": req.max_tokens.clamp(32, 1024),
                "temperature": req.temperature,
                "stream": true
            });
            let path = format!("{}/v1/chat/completions", url.path().trim_end_matches('/'));
            let http_req = Request::builder()
                .method(Method::POST)
                .uri(path)
                .header("Host", addr)
                .header("Content-Type", "application/json")
                .body(Full::new(Bytes::from(body_json.to_string())))
                .map_err(|e| JarvisError::RuntimeUnavailable(e.to_string()))?;

            let resp = sender
                .send_request(http_req)
                .await
                .map_err(|e| JarvisError::RuntimeUnavailable(e.to_string()))?;
            let status = resp.status();
            if !status.is_success() {
                return Err(JarvisError::RuntimeUnavailable(format!(
                    "llama-server returned HTTP {}",
                    status
                )));
            }

            let mut body = resp.into_body();
            let mut buf = String::new();
            while let Some(frame) = body.frame().await {
                let frame = frame.map_err(|e| JarvisError::RuntimeUnavailable(e.to_string()))?;
                if let Some(bytes) = frame.data_ref() {
                    buf.push_str(&String::from_utf8_lossy(bytes));
                    while let Some(nl_pos) = buf.find('\n') {
                        let line = buf[..nl_pos].trim().to_string();
                        buf.drain(..=nl_pos);
                        if let Some(data) = line.strip_prefix("data:") {
                            let payload = data.trim();
                            if payload == "[DONE]" {
                                continue;
                            }
                            if let Ok(v) = serde_json::from_str::<serde_json::Value>(payload) {
                                if let Some(tok) = v["choices"][0]["delta"]["content"].as_str() {
                                    if !tok.is_empty() {
                                        let _ = token_tx.send(tok.to_string()).await;
                                    }
                                } else if let Some(tok) = v["content"].as_str() {
                                    if !tok.is_empty() {
                                        let _ = token_tx.send(tok.to_string()).await;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Ok(format!("llama_server:{}", model_name))
        }
    }
}

use crate::models::{JarvisError, RuntimeMetricsSnapshot};
use http_body_util::{BodyExt, Full};
use hyper::body::Bytes;
use hyper::{Method, Request};
use hyper_util::rt::TokioIo;
use serde::{Deserialize, Serialize};
use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, RwLock};
use std::time::{Duration, Instant};
use tokio::net::TcpStream;
use tokio::sync::Semaphore;
use url::Url;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InferenceRequest {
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
    /// Connects to a local llama.cpp HTTP server (`llama-server`) on loopback/RFC1918/Tailscale.
    LlamaServerHttp {
        endpoint: String,
        model_name: String,
    },
    /// Spawns a dedicated local `llama-cli` subprocess with bounded threads and token count.
    LlamaCliSubprocess {
        binary_path: PathBuf,
        model_path: PathBuf,
        threads: usize,
    },
    /// Honest live state when no local GGUF model or llama.cpp runtime is configured.
    Unavailable { reason: String },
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
}

impl JarvisRuntimeSupervisor {
    pub fn new(max_queue_depth: usize, timeout_ms: u64) -> Self {
        Self {
            backend: Arc::new(RwLock::new(InferenceBackend::Unavailable {
                reason: "No local GGUF model or llama.cpp runtime configured".to_string(),
            })),
            semaphore: Arc::new(Semaphore::new(2)),
            max_queue_depth: max_queue_depth.max(1),
            timeout_ms: Arc::new(AtomicU64::new(timeout_ms.max(50))),
            queued_jobs: Arc::new(AtomicUsize::new(0)),
            completed_jobs: Arc::new(AtomicU64::new(0)),
            timed_out_jobs: Arc::new(AtomicU64::new(0)),
            cancelled_jobs: Arc::new(AtomicU64::new(0)),
            total_latency_ms: Arc::new(AtomicU64::new(0)),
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
                reason: "Runtime lock unavailable".to_string(),
            })
    }

    pub fn metrics(&self) -> RuntimeMetricsSnapshot {
        let b = self.backend_snapshot();
        let (state, name) = match b {
            InferenceBackend::LlamaServerHttp { model_name, .. } => {
                ("ready".to_string(), format!("llama_server:{}", model_name))
            }
            InferenceBackend::LlamaCliSubprocess { model_path, .. } => (
                "ready".to_string(),
                format!(
                    "llama_cli:{}",
                    model_path
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or("model.gguf")
                ),
            ),
            InferenceBackend::Unavailable { reason } => ("not_configured".to_string(), reason),
            InferenceBackend::TestDouble { label, .. } => {
                ("test_double".to_string(), format!("test_double:{}", label))
            }
        };
        let completed = self.completed_jobs.load(Ordering::Relaxed);
        let total_lat = self.total_latency_ms.load(Ordering::Relaxed);
        RuntimeMetricsSnapshot {
            backend_state: state,
            active_backend: name,
            local_only_enforced: true,
            queued_jobs: self.queued_jobs.load(Ordering::Relaxed),
            max_queue_depth: self.max_queue_depth,
            completed_jobs: completed,
            timed_out_jobs: self.timed_out_jobs.load(Ordering::Relaxed),
            cancelled_jobs: self.cancelled_jobs.load(Ordering::Relaxed),
            avg_latency_ms: total_lat.checked_div(completed).unwrap_or(0),
        }
    }

    pub async fn generate(&self, req: InferenceRequest) -> Result<InferenceOutput, JarvisError> {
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
        let fut = execute_backend(backend, req);
        let result = tokio::time::timeout(Duration::from_millis(timeout_ms), fut).await;
        match result {
            Ok(Ok(mut out)) => {
                let elapsed = started.elapsed().as_millis() as u64;
                out.latency_ms = elapsed;
                self.completed_jobs.fetch_add(1, Ordering::Relaxed);
                self.total_latency_ms.fetch_add(elapsed, Ordering::Relaxed);
                Ok(out)
            }
            Ok(Err(e)) => Err(e),
            Err(_) => {
                self.timed_out_jobs.fetch_add(1, Ordering::Relaxed);
                Err(JarvisError::InferenceTimeout(timeout_ms))
            }
        }
    }
}

async fn execute_backend(
    backend: InferenceBackend,
    req: InferenceRequest,
) -> Result<InferenceOutput, JarvisError> {
    match backend {
        InferenceBackend::Unavailable { reason } => Err(JarvisError::RuntimeUnavailable(reason)),
        InferenceBackend::TestDouble {
            label,
            simulated_delay_ms,
        } => {
            if simulated_delay_ms > 0 {
                tokio::time::sleep(Duration::from_millis(simulated_delay_ms)).await;
            }
            Ok(InferenceOutput {
                text: format!(
                    "[{}] Local analysis synthesized for query ({} chars).",
                    label,
                    req.user_prompt.len()
                ),
                backend_id: format!("test_double:{}", label),
                latency_ms: simulated_delay_ms,
            })
        }
        InferenceBackend::LlamaCliSubprocess {
            binary_path,
            model_path,
            threads,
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
            Ok(InferenceOutput {
                text,
                backend_id: "llama_cli".to_string(),
                latency_ms: 0,
            })
        }
        InferenceBackend::LlamaServerHttp {
            endpoint,
            model_name,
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
                "stream": false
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
            let raw = resp
                .into_body()
                .collect()
                .await
                .map_err(|e| JarvisError::RuntimeUnavailable(e.to_string()))?
                .to_bytes();
            if !status.is_success() {
                return Err(JarvisError::RuntimeUnavailable(format!(
                    "llama-server returned HTTP {}",
                    status
                )));
            }
            let parsed: serde_json::Value = serde_json::from_slice(&raw)
                .map_err(|e| JarvisError::RuntimeUnavailable(e.to_string()))?;
            let content = parsed["choices"][0]["message"]["content"]
                .as_str()
                .or_else(|| parsed["content"].as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            Ok(InferenceOutput {
                text: content,
                backend_id: format!("llama_server:{}", model_name),
                latency_ms: 0,
            })
        }
    }
}

use crate::catalog::{ensure_catalog_seeded, verify_local_gguf_file};
use crate::models::JarvisError;
use aura_db::{Database, JarvisModelRecord};
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use tokio::sync::watch;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DetectedRuntimes {
    pub llama_server_binary: Option<String>,
    pub llama_cli_binary: Option<String>,
    pub ollama_binary: Option<String>,
    pub homebrew_available: bool,
    pub homebrew_binary: Option<String>,
    pub apple_metal_acceleration: bool,
    pub can_auto_install_runtime: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WizardProgressSnapshot {
    pub phase: String, // "idle" | "installing_runtime" | "downloading" | "verifying_sha256" | "loading_model" | "ready" | "cancelled" | "failed"
    pub active_model_id: Option<String>,
    pub downloaded_bytes: u64,
    pub total_bytes: u64,
    pub percent: f64,
    pub message: String,
    pub last_error: Option<String>,
}

impl Default for WizardProgressSnapshot {
    fn default() -> Self {
        Self {
            phase: "idle".to_string(),
            active_model_id: None,
            downloaded_bytes: 0,
            total_bytes: 0,
            percent: 0.0,
            message: "Ready for setup".to_string(),
            last_error: None,
        }
    }
}

fn find_binary_in_standard_paths(name: &str, extra_dirs: &[PathBuf]) -> Option<PathBuf> {
    for dir in extra_dirs {
        let p = dir.join(name);
        if p.is_file() {
            return Some(p);
        }
    }
    for dir in ["/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/bin"] {
        let p = Path::new(dir).join(name);
        if p.is_file() {
            return Some(p);
        }
    }
    if let Ok(path_var) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_var) {
            let p = dir.join(name);
            if p.is_file() {
                return Some(p);
            }
        }
    }
    None
}

pub fn detect_local_runtimes(models_dir: Option<&Path>) -> DetectedRuntimes {
    let mut extra = Vec::new();
    if let Some(d) = models_dir {
        if let Some(parent) = d.parent() {
            extra.push(parent.join("bin"));
        }
    }
    let llama_server = find_binary_in_standard_paths("llama-server", &extra);
    let llama_cli = find_binary_in_standard_paths("llama-cli", &extra);
    let ollama = find_binary_in_standard_paths("ollama", &extra);
    let brew = find_binary_in_standard_paths("brew", &extra);
    let apple_metal = cfg!(all(target_os = "macos", target_arch = "aarch64"));

    DetectedRuntimes {
        llama_server_binary: llama_server.map(|p| p.to_string_lossy().to_string()),
        llama_cli_binary: llama_cli.map(|p| p.to_string_lossy().to_string()),
        ollama_binary: ollama.map(|p| p.to_string_lossy().to_string()),
        homebrew_available: brew.is_some(),
        homebrew_binary: brew.as_ref().map(|p| p.to_string_lossy().to_string()),
        apple_metal_acceleration: apple_metal,
        can_auto_install_runtime: cfg!(target_os = "macos") && brew.is_some(),
    }
}

#[derive(Clone)]
pub struct JarvisInstaller {
    progress: Arc<Mutex<WizardProgressSnapshot>>,
    cancel_tx: Arc<Mutex<Option<watch::Sender<bool>>>>,
}

impl Default for JarvisInstaller {
    fn default() -> Self {
        Self::new()
    }
}

impl JarvisInstaller {
    pub fn new() -> Self {
        Self {
            progress: Arc::new(Mutex::new(WizardProgressSnapshot::default())),
            cancel_tx: Arc::new(Mutex::new(None)),
        }
    }

    pub fn progress(&self) -> WizardProgressSnapshot {
        self.progress.lock().map(|g| g.clone()).unwrap_or_default()
    }

    pub fn set_progress(&self, snap: WizardProgressSnapshot) {
        if let Ok(mut g) = self.progress.lock() {
            *g = snap;
        }
    }

    pub fn cancel_active(&self) -> bool {
        if let Ok(mut g) = self.cancel_tx.lock() {
            if let Some(tx) = g.take() {
                let _ = tx.send(true);
                return true;
            }
        }
        false
    }

    /// Explicitly installs `llama.cpp` via Homebrew on macOS when approved by an admin.
    pub async fn install_local_runtime(
        &self,
        db: &Database,
        models_dir: Option<&Path>,
        approved: bool,
    ) -> Result<DetectedRuntimes, JarvisError> {
        if !approved {
            return Err(JarvisError::PolicyDenied(
                "Explicit administrator approval (`approved: true`) is required to install local AI runtime"
                    .to_string(),
            ));
        }

        let detected = detect_local_runtimes(models_dir);
        if detected.llama_server_binary.is_some() {
            self.set_progress(WizardProgressSnapshot {
                phase: "ready".to_string(),
                message: "Compatible llama-server runtime already installed".to_string(),
                percent: 100.0,
                ..Default::default()
            });
            return Ok(detected);
        }

        let Some(brew_bin) = detected.homebrew_binary else {
            return Err(JarvisError::RuntimeUnavailable(
                "Homebrew is not available for automated runtime installation; install llama.cpp manually and set runtime_binary_path"
                    .to_string(),
            ));
        };

        self.set_progress(WizardProgressSnapshot {
            phase: "installing_runtime".to_string(),
            message: "Installing llama.cpp with Apple Metal acceleration via Homebrew..."
                .to_string(),
            percent: 10.0,
            ..Default::default()
        });

        let out = tokio::process::Command::new(&brew_bin)
            .args(["install", "llama.cpp"])
            .kill_on_drop(true)
            .output()
            .await?;

        if !out.status.success() {
            let err_msg = String::from_utf8_lossy(&out.stderr).trim().to_string();
            self.set_progress(WizardProgressSnapshot {
                phase: "failed".to_string(),
                message: "Homebrew llama.cpp installation failed".to_string(),
                last_error: Some(err_msg.clone()),
                ..Default::default()
            });
            return Err(JarvisError::RuntimeUnavailable(format!(
                "brew install llama.cpp failed: {}",
                err_msg
            )));
        }

        let after = detect_local_runtimes(models_dir);
        if let Some(ref srv_path) = after.llama_server_binary {
            if let Ok(mut cfg) = db.get_jarvis_config() {
                cfg.runtime_backend = "llama_server".to_string();
                cfg.runtime_binary_path = Some(srv_path.clone());
                let _ = db.update_jarvis_config(&cfg);
            }
            let _ = db.record_jarvis_audit(
                "admin",
                "install_local_runtime",
                Some(srv_path),
                "installed",
                r#"{"provider":"homebrew","package":"llama.cpp"}"#,
            );
            self.set_progress(WizardProgressSnapshot {
                phase: "ready".to_string(),
                message: "Installed llama.cpp (Apple Metal enabled)".to_string(),
                percent: 100.0,
                ..Default::default()
            });
            Ok(after)
        } else {
            Err(JarvisError::RuntimeUnavailable(
                "llama.cpp installed but llama-server binary was not found".to_string(),
            ))
        }
    }

    /// Downloads a curated GGUF model after explicit admin approval, monitors progress,
    /// supports cancellation, verifies GGUF header + SHA-256 digest, and updates SQLite.
    pub async fn download_and_verify_model(
        &self,
        db: &Database,
        models_dir: &Path,
        model_id: &str,
        approved: bool,
    ) -> Result<JarvisModelRecord, JarvisError> {
        if !approved {
            return Err(JarvisError::PolicyDenied(
                "Explicit administrator approval (`approved: true`) is required to download AI models"
                    .to_string(),
            ));
        }
        let models = ensure_catalog_seeded(db)?;
        let mut model = models
            .into_iter()
            .find(|m| m.id == model_id)
            .ok_or_else(|| JarvisError::InvalidModel(format!("Unknown model id '{}'", model_id)))?;

        if model.download_url.trim().is_empty() {
            return Err(JarvisError::InvalidModel(
                "Model has no configured download URL".to_string(),
            ));
        }

        tokio::fs::create_dir_all(models_dir).await?;
        let final_path = models_dir.join(&model.filename);
        let part_path = models_dir.join(format!("{}.part", model.filename));

        let (tx, mut rx) = watch::channel(false);
        if let Ok(mut g) = self.cancel_tx.lock() {
            *g = Some(tx);
        }

        self.set_progress(WizardProgressSnapshot {
            phase: "downloading".to_string(),
            active_model_id: Some(model.id.clone()),
            downloaded_bytes: 0,
            total_bytes: model.size_bytes,
            percent: 0.0,
            message: format!("Downloading {}...", model.filename),
            last_error: None,
        });

        let mut child = tokio::process::Command::new("/usr/bin/curl")
            .args(["-L", "--fail", "--silent", "--show-error", "-o"])
            .arg(&part_path)
            .arg(&model.download_url)
            .kill_on_drop(true)
            .spawn()?;

        let expected_size = model.size_bytes.max(1);
        loop {
            tokio::select! {
                _ = rx.changed() => {
                    if *rx.borrow() {
                        let _ = child.kill().await;
                        let _ = tokio::fs::remove_file(&part_path).await;
                        self.set_progress(WizardProgressSnapshot {
                            phase: "cancelled".to_string(),
                            active_model_id: Some(model.id.clone()),
                            message: "Model download cancelled".to_string(),
                            ..Default::default()
                        });
                        return Err(JarvisError::InferenceCancelled);
                    }
                }
                status = child.wait() => {
                    let exit = status?;
                    if !exit.success() {
                        let _ = tokio::fs::remove_file(&part_path).await;
                        let msg = format!("Model download failed (curl exit {})", exit);
                        self.set_progress(WizardProgressSnapshot {
                            phase: "failed".to_string(),
                            active_model_id: Some(model.id.clone()),
                            message: msg.clone(),
                            last_error: Some(msg.clone()),
                            ..Default::default()
                        });
                        return Err(JarvisError::InvalidModel(msg));
                    }
                    break;
                }
                _ = tokio::time::sleep(std::time::Duration::from_millis(500)) => {
                    let bytes = tokio::fs::metadata(&part_path).await.map(|m| m.len()).unwrap_or(0);
                    let pct = ((bytes as f64 / expected_size as f64) * 100.0).min(99.9);
                    self.set_progress(WizardProgressSnapshot {
                        phase: "downloading".to_string(),
                        active_model_id: Some(model.id.clone()),
                        downloaded_bytes: bytes,
                        total_bytes: model.size_bytes,
                        percent: pct,
                        message: format!(
                            "Downloading {} ({:.1}%)",
                            model.filename, pct
                        ),
                        last_error: None,
                    });
                }
            }
        }

        if let Ok(mut g) = self.cancel_tx.lock() {
            *g = None;
        }

        self.set_progress(WizardProgressSnapshot {
            phase: "verifying_sha256".to_string(),
            active_model_id: Some(model.id.clone()),
            downloaded_bytes: model.size_bytes,
            total_bytes: model.size_bytes,
            percent: 99.9,
            message: format!("Verifying GGUF header & SHA-256 for {}...", model.filename),
            last_error: None,
        });

        let expected_sha = model.expected_sha256.clone();
        let part_clone = part_path.clone();
        let verify_res = tokio::task::spawn_blocking(move || {
            verify_local_gguf_file(&part_clone, Some(&expected_sha))
        })
        .await
        .map_err(|e| JarvisError::InvalidModel(e.to_string()))?;

        let (actual_sha, size_bytes) = match verify_res {
            Ok(v) => v,
            Err(e) => {
                let _ = tokio::fs::remove_file(&part_path).await;
                self.set_progress(WizardProgressSnapshot {
                    phase: "failed".to_string(),
                    active_model_id: Some(model.id.clone()),
                    message: "Model verification failed".to_string(),
                    last_error: Some(e.to_string()),
                    ..Default::default()
                });
                return Err(e);
            }
        };

        tokio::fs::rename(&part_path, &final_path).await?;
        model.local_path = Some(final_path.to_string_lossy().to_string());
        model.verified_sha256 = Some(actual_sha);
        model.size_bytes = size_bytes;
        model.installed = true;
        model.verified = true;
        model.verified_at = Some(time::OffsetDateTime::now_utc().unix_timestamp());
        db.upsert_jarvis_model(&model)?;

        if let Ok(mut cfg) = db.get_jarvis_config() {
            cfg.active_model_id = Some(model.id.clone());
            cfg.enabled = true;
            let _ = db.update_jarvis_config(&cfg);
        }

        let _ = db.record_jarvis_audit(
            "admin",
            "download_and_verify_gguf_model",
            Some(&model.id),
            "verified",
            &serde_json::json!({"size_bytes": size_bytes, "sha256": model.verified_sha256})
                .to_string(),
        );

        self.set_progress(WizardProgressSnapshot {
            phase: "loading_model".to_string(),
            active_model_id: Some(model.id.clone()),
            downloaded_bytes: size_bytes,
            total_bytes: size_bytes,
            percent: 100.0,
            message: format!("Model '{}' verified; loading runtime...", model.name),
            last_error: None,
        });

        Ok(model)
    }
}

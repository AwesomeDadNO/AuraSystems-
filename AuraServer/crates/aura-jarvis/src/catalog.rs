use crate::models::{HardwareProfile, JarvisError};
use aura_db::{Database, JarvisModelRecord};
use sha2::{Digest, Sha256};
use std::fs::File;
use std::io::Read;
use std::path::Path;

pub fn detect_hardware_profile() -> HardwareProfile {
    let os = std::env::consts::OS.to_string();
    let arch = std::env::consts::ARCH.to_string();
    let logical_cores = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4);
    let total_ram_bytes = detect_total_ram_bytes();
    let total_ram_gb = (total_ram_bytes / (1024 * 1024 * 1024)) as u32;
    let cpu_brand = detect_cpu_brand();
    let apple_metal_supported = cfg!(all(target_os = "macos", target_arch = "aarch64"));

    let (recommended_tier, recommended_model_id) = if total_ram_gb >= 32 {
        ("large_server", "qwen2.5-coder-32b-q4_k_m")
    } else if total_ram_gb >= 14 {
        // 16 GB Apple Silicon (unified memory + Metal) fits 7B Q4_K_M (~4.68 GB) comfortably
        // while leaving >=10 GB headroom for OS, AuraMedia streaming, and SmartHub.
        ("standard", "qwen2.5-7b-q4_k_m")
    } else if total_ram_gb >= 6 {
        ("lightweight", "llama-3.2-3b-q4_k_m")
    } else {
        ("lightweight", "qwen2.5-1.5b-q4_k_m")
    };

    HardwareProfile {
        os,
        arch,
        cpu_brand,
        logical_cores,
        total_ram_bytes,
        total_ram_gb,
        apple_metal_supported,
        recommended_tier: recommended_tier.to_string(),
        recommended_model_id: recommended_model_id.to_string(),
    }
}

fn detect_cpu_brand() -> String {
    #[cfg(target_os = "macos")]
    {
        if let Ok(out) = std::process::Command::new("sysctl")
            .args(["-n", "machdep.cpu.brand_string"])
            .output()
        {
            if out.status.success() {
                if let Ok(s) = std::str::from_utf8(&out.stdout) {
                    let trimmed = s.trim();
                    if !trimmed.is_empty() {
                        return trimmed.to_string();
                    }
                }
            }
        }
    }
    #[cfg(target_os = "linux")]
    {
        if let Ok(cpuinfo) = std::fs::read_to_string("/proc/cpuinfo") {
            for line in cpuinfo.lines() {
                if let Some(rest) = line.strip_prefix("model name") {
                    if let Some((_, val)) = rest.split_once(':') {
                        return val.trim().to_string();
                    }
                }
            }
        }
    }
    format!("{}/{}", std::env::consts::OS, std::env::consts::ARCH)
}

fn detect_total_ram_bytes() -> u64 {
    #[cfg(target_os = "macos")]
    {
        if let Ok(out) = std::process::Command::new("sysctl")
            .args(["-n", "hw.memsize"])
            .output()
        {
            if out.status.success() {
                if let Ok(s) = std::str::from_utf8(&out.stdout) {
                    if let Ok(bytes) = s.trim().parse::<u64>() {
                        return bytes;
                    }
                }
            }
        }
    }
    #[cfg(target_os = "linux")]
    {
        if let Ok(meminfo) = std::fs::read_to_string("/proc/meminfo") {
            for line in meminfo.lines() {
                if let Some(rest) = line.strip_prefix("MemTotal:") {
                    let kb_str = rest.split_whitespace().next().unwrap_or("0");
                    if let Ok(kb) = kb_str.parse::<u64>() {
                        return kb * 1024;
                    }
                }
            }
        }
    }
    8 * 1024 * 1024 * 1024
}

pub fn default_curated_models() -> Vec<JarvisModelRecord> {
    let hw = detect_hardware_profile();
    vec![
        JarvisModelRecord {
            id: "qwen2.5-1.5b-q4_k_m".to_string(),
            name: "Qwen 2.5 1.5B Instruct (Lightweight)".to_string(),
            tier: "lightweight".to_string(),
            filename: "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf".to_string(),
            local_path: None,
            expected_sha256: "1adf0b11065d8ad2e8123ea110d1ec956dab4ab038eab665614adba04b6c3370"
                .to_string(),
            verified_sha256: None,
            size_bytes: 986_048_768,
            min_ram_gb: 4,
            quantization: "Q4_K_M".to_string(),
            context_length: 8192,
            provenance_url: "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF"
                .to_string(),
            download_url: "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf".to_string(),
            license: "Apache-2.0".to_string(),
            recommended: hw.recommended_model_id == "qwen2.5-1.5b-q4_k_m",
            installed: false,
            verified: false,
            verified_at: None,
        },
        JarvisModelRecord {
            id: "llama-3.2-3b-q4_k_m".to_string(),
            name: "Llama 3.2 3B Instruct (Lightweight)".to_string(),
            tier: "lightweight".to_string(),
            filename: "Llama-3.2-3B-Instruct-Q4_K_M.gguf".to_string(),
            local_path: None,
            expected_sha256: "6c1a2b41161032677be168d354123594c0e6e67d2b9227c84f296ad037c728ff"
                .to_string(),
            verified_sha256: None,
            size_bytes: 2_019_377_696,
            min_ram_gb: 6,
            quantization: "Q4_K_M".to_string(),
            context_length: 8192,
            provenance_url: "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF"
                .to_string(),
            download_url: "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf".to_string(),
            license: "Llama-3.2".to_string(),
            recommended: hw.recommended_model_id == "llama-3.2-3b-q4_k_m",
            installed: false,
            verified: false,
            verified_at: None,
        },
        JarvisModelRecord {
            id: "qwen2.5-7b-q4_k_m".to_string(),
            name: "Qwen 2.5 7B Instruct (Standard — 16 GB Metal)".to_string(),
            tier: "standard".to_string(),
            filename: "Qwen2.5-7B-Instruct-Q4_K_M.gguf".to_string(),
            local_path: None,
            expected_sha256: "65b8fcd92af6b4fefa935c625d1ac27ea29dcb6ee14589c55a8f115ceaaa1423"
                .to_string(),
            verified_sha256: None,
            size_bytes: 4_683_074_240,
            min_ram_gb: 12,
            quantization: "Q4_K_M".to_string(),
            context_length: 8192,
            provenance_url: "https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF"
                .to_string(),
            download_url: "https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF/resolve/main/Qwen2.5-7B-Instruct-Q4_K_M.gguf".to_string(),
            license: "Apache-2.0".to_string(),
            recommended: hw.recommended_model_id == "qwen2.5-7b-q4_k_m",
            installed: false,
            verified: false,
            verified_at: None,
        },
        JarvisModelRecord {
            id: "qwen2.5-coder-14b-q4_k_m".to_string(),
            name: "Qwen 2.5 Coder 14B Instruct (Advanced Security)".to_string(),
            tier: "advanced_security".to_string(),
            filename: "Qwen2.5-Coder-14B-Instruct-Q4_K_M.gguf".to_string(),
            local_path: None,
            expected_sha256: "2946d28c9e1bb2bcae6d42e8678863a31775df6f740315c7d7e6d6b6411f5937"
                .to_string(),
            verified_sha256: None,
            size_bytes: 8_988_111_072,
            min_ram_gb: 16,
            quantization: "Q4_K_M".to_string(),
            context_length: 16384,
            provenance_url: "https://huggingface.co/bartowski/Qwen2.5-Coder-14B-Instruct-GGUF"
                .to_string(),
            download_url: "https://huggingface.co/bartowski/Qwen2.5-Coder-14B-Instruct-GGUF/resolve/main/Qwen2.5-Coder-14B-Instruct-Q4_K_M.gguf".to_string(),
            license: "Apache-2.0".to_string(),
            recommended: hw.recommended_model_id == "qwen2.5-coder-14b-q4_k_m",
            installed: false,
            verified: false,
            verified_at: None,
        },
        JarvisModelRecord {
            id: "qwen2.5-coder-32b-q4_k_m".to_string(),
            name: "Qwen 2.5 Coder 32B Instruct (Large Server)".to_string(),
            tier: "large_server".to_string(),
            filename: "Qwen2.5-Coder-32B-Instruct-Q4_K_M.gguf".to_string(),
            local_path: None,
            expected_sha256: "8e2fd78ff55e7cdf577fda257bac2776feb7d73d922613caf35468073807e815"
                .to_string(),
            verified_sha256: None,
            size_bytes: 19_851_336_672,
            min_ram_gb: 32,
            quantization: "Q4_K_M".to_string(),
            context_length: 16384,
            provenance_url: "https://huggingface.co/bartowski/Qwen2.5-Coder-32B-Instruct-GGUF"
                .to_string(),
            download_url: "https://huggingface.co/bartowski/Qwen2.5-Coder-32B-Instruct-GGUF/resolve/main/Qwen2.5-Coder-32B-Instruct-Q4_K_M.gguf".to_string(),
            license: "Apache-2.0".to_string(),
            recommended: hw.recommended_model_id == "qwen2.5-coder-32b-q4_k_m",
            installed: false,
            verified: false,
            verified_at: None,
        },
    ]
}

pub fn ensure_catalog_seeded(db: &Database) -> Result<Vec<JarvisModelRecord>, JarvisError> {
    ensure_catalog_seeded_with_dir(db, None)
}

pub fn ensure_catalog_seeded_with_dir(
    db: &Database,
    models_dir: Option<&Path>,
) -> Result<Vec<JarvisModelRecord>, JarvisError> {
    let existing = db.list_jarvis_models()?;
    let curated = default_curated_models();
    for mut m in curated {
        if let Some(prev) = existing.iter().find(|e| e.id == m.id) {
            m.local_path = prev.local_path.clone();
            m.verified_sha256 = prev.verified_sha256.clone();
            m.installed = prev.installed;
            m.verified = prev.verified;
            m.verified_at = prev.verified_at;
        }
        if !m.verified {
            if let Some(dir) = models_dir {
                let candidate = dir.join(&m.filename);
                if candidate.is_file() {
                    if let Ok((sha, sz)) =
                        verify_local_gguf_file(&candidate, Some(&m.expected_sha256))
                    {
                        m.local_path = Some(candidate.to_string_lossy().to_string());
                        m.verified_sha256 = Some(sha);
                        m.size_bytes = sz;
                        m.installed = true;
                        m.verified = true;
                        m.verified_at = Some(time::OffsetDateTime::now_utc().unix_timestamp());
                    }
                }
            }
        } else if let Some(ref lp) = m.local_path {
            if !Path::new(lp).is_file() {
                m.installed = false;
                m.verified = false;
            }
        }
        db.upsert_jarvis_model(&m)?;
    }
    Ok(db.list_jarvis_models()?)
}

/// Validates a local GGUF file's magic header (`b"GGUF"` + version 2 or 3) and computes
/// its streaming SHA-256 digest, verifying against `expected_sha256` when provided.
pub fn verify_local_gguf_file(
    path: &Path,
    expected_sha256: Option<&str>,
) -> Result<(String, u64), JarvisError> {
    let canon = std::fs::canonicalize(path)
        .map_err(|e| JarvisError::InvalidModel(format!("Cannot access GGUF path: {}", e)))?;
    let meta = std::fs::metadata(&canon)?;
    if !meta.is_file() || meta.len() < 8 {
        return Err(JarvisError::InvalidModel(
            "Model path is not a valid non-empty file".to_string(),
        ));
    }

    let mut file = File::open(&canon)?;
    let mut header = [0u8; 8];
    file.read_exact(&mut header)?;
    if &header[0..4] != b"GGUF" {
        return Err(JarvisError::InvalidModel(
            "Invalid GGUF magic header (expected 'GGUF')".to_string(),
        ));
    }
    let version = u32::from_le_bytes([header[4], header[5], header[6], header[7]]);
    if version != 2 && version != 3 {
        return Err(JarvisError::InvalidModel(format!(
            "Unsupported GGUF format version: {}",
            version
        )));
    }

    let mut hasher = Sha256::new();
    hasher.update(header);
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    let actual_sha = hex::encode(hasher.finalize());

    if let Some(expected) = expected_sha256 {
        let exp = expected.trim().to_ascii_lowercase();
        if !exp.is_empty() && exp != "unpinned_verify_local_sha256" && exp != actual_sha {
            return Err(JarvisError::InvalidModel(format!(
                "GGUF SHA-256 mismatch: expected {}, got {}",
                exp, actual_sha
            )));
        }
    }

    Ok((actual_sha, meta.len()))
}

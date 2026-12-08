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
    let recommended_tier = if total_ram_gb >= 32 {
        "large_server"
    } else if total_ram_gb >= 16 {
        "standard"
    } else {
        "lightweight"
    }
    .to_string();

    HardwareProfile {
        os,
        arch,
        logical_cores,
        total_ram_bytes,
        total_ram_gb,
        recommended_tier,
    }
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
    vec![
        JarvisModelRecord {
            id: "qwen2.5-1.5b-q4_k_m".to_string(),
            name: "Qwen 2.5 1.5B Instruct (Lightweight)".to_string(),
            tier: "lightweight".to_string(),
            filename: "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf".to_string(),
            local_path: None,
            expected_sha256: "unpinned_verify_local_sha256".to_string(),
            verified_sha256: None,
            size_bytes: 1_120_000_000,
            min_ram_gb: 4,
            quantization: "Q4_K_M".to_string(),
            context_length: 8192,
            provenance_url: "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF".to_string(),
            license: "Apache-2.0".to_string(),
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
            expected_sha256: "unpinned_verify_local_sha256".to_string(),
            verified_sha256: None,
            size_bytes: 2_020_000_000,
            min_ram_gb: 6,
            quantization: "Q4_K_M".to_string(),
            context_length: 8192,
            provenance_url: "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF"
                .to_string(),
            license: "Llama-3.2".to_string(),
            installed: false,
            verified: false,
            verified_at: None,
        },
        JarvisModelRecord {
            id: "qwen2.5-7b-q4_k_m".to_string(),
            name: "Qwen 2.5 7B Instruct (Standard)".to_string(),
            tier: "standard".to_string(),
            filename: "Qwen2.5-7B-Instruct-Q4_K_M.gguf".to_string(),
            local_path: None,
            expected_sha256: "unpinned_verify_local_sha256".to_string(),
            verified_sha256: None,
            size_bytes: 4_680_000_000,
            min_ram_gb: 12,
            quantization: "Q4_K_M".to_string(),
            context_length: 8192,
            provenance_url: "https://huggingface.co/Qwen/Qwen2.5-7B-Instruct-GGUF".to_string(),
            license: "Apache-2.0".to_string(),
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
            expected_sha256: "unpinned_verify_local_sha256".to_string(),
            verified_sha256: None,
            size_bytes: 8_990_000_000,
            min_ram_gb: 16,
            quantization: "Q4_K_M".to_string(),
            context_length: 16384,
            provenance_url: "https://huggingface.co/Qwen/Qwen2.5-Coder-14B-Instruct-GGUF"
                .to_string(),
            license: "Apache-2.0".to_string(),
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
            expected_sha256: "unpinned_verify_local_sha256".to_string(),
            verified_sha256: None,
            size_bytes: 19_850_000_000,
            min_ram_gb: 32,
            quantization: "Q4_K_M".to_string(),
            context_length: 16384,
            provenance_url: "https://huggingface.co/Qwen/Qwen2.5-Coder-32B-Instruct-GGUF"
                .to_string(),
            license: "Apache-2.0".to_string(),
            installed: false,
            verified: false,
            verified_at: None,
        },
    ]
}

pub fn ensure_catalog_seeded(db: &Database) -> Result<Vec<JarvisModelRecord>, JarvisError> {
    let existing = db.list_jarvis_models()?;
    if existing.is_empty() {
        for m in default_curated_models() {
            db.upsert_jarvis_model(&m)?;
        }
        return Ok(db.list_jarvis_models()?);
    }
    Ok(existing)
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

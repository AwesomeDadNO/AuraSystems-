# AuraJarvis Architecture

`crates/aura-jarvis` provides local-first security intelligence, behavioral anomaly detection, grounded operational Q&A, and controlled remediation without cloud AI dependencies or telemetry.

## Components

1. **Runtime Supervisor (`runtime.rs`):**
   - Supports `LlamaServerHttp` (local loopback/LAN/Tailscale only), `LlamaCliSubprocess` (`kill_on_drop(true)` child process), honest `Unavailable` (default when no GGUF runtime is installed), and `TestDouble` (tests only).
   - Enforces a bounded `Semaphore` queue (`max_queue_depth`) and per-request timeout so inference never starves `aura-web` media streaming.
2. **Model Catalog & Verifier (`catalog.rs`):**
   - Detects host OS, architecture, CPU cores, and RAM (`sysctl hw.memsize` / `/proc/meminfo`) to recommend a suitable model tier.
   - Verifies local `.gguf` files by canonical path, `GGUF` magic header (v2/v3), and streaming SHA-256 digest.
3. **Behavioral Baseline Engine (`baseline.rs`):**
   - Maintains Welford online mean/variance and 24-hour UTC device connection histograms in `jarvis_baselines`.
   - Computes `baseline_confidence` and distinguishes learning phase (`< 0.60`) from active detection.
4. **Knowledge Retriever (`knowledge.rs`) & Assistant (`assistant.rs`):**
   - Gathers sanitized live state from `AuraGuard`, `aura_db.paired_devices`, `aura_backup.status`, `aura_smarthub.status`, `aura_jarvis.events`, `aura_updates.history`, and `docs/*.md`.
   - Answers security, backup, device, SmartHub, and update questions deterministically even when no GGUF model is installed, optionally synthesizing via local LLM when configured.
5. **Remediation & Self-Healing (`remediation.rs`, `self_healing.rs`):**
   - Typed `RemediationActionType` registry governed by `Monitor`, `Guardian`, `AdaptiveGuardian`, and `Advanced` autonomy modes.

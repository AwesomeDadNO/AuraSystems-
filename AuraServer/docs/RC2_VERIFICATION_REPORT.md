# AuraServer RC2 Verification Report

**Date:** 2026-12-09  
**Branch:** `feat/auraserver-rc2-jarvis-matter-acceptance`  
**Baseline Commit:** `0671dadfd0c5c7498248e80a9e4200f3613e4ce8`  
**Status:** **BASELINE LOCKED — Physical Acceptance & Tailscale Mode B Acceptance Passed**  
**Next Milestone:** `AuraAmp` V1 Integration Baseline

## Product Owner Physical Acceptance Sign-Off (All Retest Criteria & Tailscale Mode B Passed)

Physical acceptance testing on macOS ARM64 (Apple M2, 16 GB RAM, Apple Metal) completed and passed all core retest criteria plus physical Tailscale Mode B remote access and streaming:

1. **Core Server & Onboarding:** HTTPS bootstrap, first-run onboarding, session authentication, and web UI navigation.
2. **Aura Design System:** Global application of original Aura color tokens and radial spotlight card gradients across all AuraWeb views.
3. **Media Library Restoration & Browsing:** Existing SQLite media records (`All`, `Movies`, `Music Videos`, `Music`, `Needs Review`, and `Recently Added`) render and filter cleanly (`HTTP 200`) without requiring a database reset or rescan.
4. **Media Playback & Streaming:** Authenticated HTTP `Range` (`206 Partial Content`) audio and video playback, seeking, and external storage resilience.
5. **Jarvis Authoritative Runtime State:** Unified `Ready (Apple Metal)` status across AuraGuard, Overview, Health, Settings, and Jarvis views.
6. **Jarvis Restart Persistence:** Automatic discovery of verified GGUF models (`Qwen2.5-1.5B-Instruct-Q4_K_M.gguf`) and automatic `llama-server` (`-ngl 99`) launch on server restart.
7. **Jarvis Live Inference & Concurrency:** Real local LLM token streaming over SSE alongside uninterrupted concurrent music streaming.
8. **SmartHub & Direct Matter Foundation:** Supervised `@project-chip/matter.js` (`0.18.1`) controller sidecar and SmartHub status integration.
9. **Tailscale Mode B Independent Managed Node (Physical Acceptance Passed):**
   - Independent `tsnet` managed node works without host Tailscale installed (`Mode A` accurately reports `"Not installed"`).
   - Node appears online in Tailscale Admin (`auraserver-1.tail6f1818.ts.net` / `100.77.182.107`).
   - Remote HTTPS access (`https://auraserver-1.tail6f1818.ts.net:8443`) from another device works.
   - Remote authenticated media streaming over the tailnet works.
   - Automatic reconnection after AuraServer restart works without re-entering the Auth Key.
   - Local AuraServer access remains available when Tailscale is connected or disconnected.
   - Credentials (`vault_v1:` AES-256-GCM in SQLite via `LocalSecretVault`, `master.key` `0600`) and persistent node identity (`tailscale-tsnet/tailscaled.state`, `0700`) are securely stored, and `bin/aura-tsnet-helper` is compiled and packaged by `packaging/scripts/package-release.sh`.

## Summary of Physical Acceptance Blocker Resolutions

### P0 — Media Library Empty `year=` Query Deserialization Regression (`e3821208`)

- **Root Cause:** `fetchMedia()` sent `/api/media/overview?...&year=&...` when the Year filter dropdown was at its default `"All Years"` (`value=""`), causing Axum's `Query<MediaQuery>` (`year: Option<i32>`) to fail with `HTTP 400 Bad Request: Failed to deserialize query string: cannot parse integer from empty string`.
- **Fix:** Changed `MediaQuery.year` to `Option<String>` with `parsed_year(&self) -> Option<i32>` and updated `openMediaItemDetail(id)` to search both `mediaCurrentItems` and `mediaRecentItems`.

### P0 — Authoritative Jarvis Runtime Status & Restart Persistence (`e7fba766`)

- **Root Cause:** `collect_guard_status` and `get_settings` returned hardcoded `"Not installed"` strings instead of querying `JarvisService`, and `ensure_catalog_seeded_with_dir` did not auto-restore verified GGUF files on disk after restart.
- **Fix:** Added `JarvisService::authoritative_runtime_status()`, synchronized `server_config.jarvis_enabled` with `jarvis_config.enabled`, and auto-restored verified GGUF models into `llama-server` (`-ngl 99`) on startup.

### P0 — Jarvis Runtime Installation

- **Root Cause:** When `install_local_runtime` spawned `/opt/homebrew/bin/brew install llama.cpp`, Homebrew attempted interactive prompts or auto-update behavior in an environment where standard terminal PATH (`/opt/homebrew/bin`) and non-interactive variables were unset, causing stdout/stderr pipes to block indefinitely.
- **Fix:**
  - Implemented non-interactive environment setup (`NONINTERACTIVE=1`, `HOMEBREW_NO_AUTO_UPDATE=1`, explicit PATH, null stdin, removed invalid `-y` flag).
  - Added async line-by-line stdout/stderr streaming into a ring-buffer log array (`logs`) inside `WizardProgressSnapshot`.
  - Enforced a 10-minute timeout bound and process cancellation.
  - Implemented the full 10-stage installation state machine (`checking_requirements`, `checking_existing_runtime`, `detecting_homebrew`, `installing_runtime`, `verifying_runtime`, `downloading`, `verifying_sha256`, `loading_model`, `ready`, `failed`).
  - Updated web UI (`index.html`) with an expandable live log viewer, elapsed time counter, stage indicator, and explicit Retry/Cancel actions.

### P0 — Tailscale Integration (Mode A Read-Only Host & Mode B Independent `tsnet` Node)

- **Root Cause:** Previous Mode B helper invoked the host `tailscale` CLI rather than running an independent userspace `tsnet` node, stored the Auth Key in plaintext SQLite, and lacked Connect / Disconnect / Remove Node lifecycle endpoints.
- **Fix:**
  - Built `AuraServer/tsnet-helper` using official `tailscale.com/tsnet` (`v1.106.4`) and supervised it from Rust (`TsnetNodeSupervisor` in `crates/aura-connect/src/discovery.rs`).
  - Mode A (`detect_tailscale_status`) strictly inspects the host daemon read-only (`tailscale status --json`) and never modifies or disconnects host Tailscale.
  - Mode B runs an independent userspace WireGuard/Tailscale node storing its state in `<data_dir>/tailscale-tsnet` (`0700`), receives configuration over `stdin` (never CLI args or logs), forwards `:8443` and `:443` in userspace to local AuraServer HTTPS (`127.0.0.1:8443`) without enabling Funnel, exit nodes, or subnet routing, and auto-reconnects across AuraServer restarts.
  - Sealed stored Tailscale Auth Keys in SQLite using `LocalSecretVault` AES-256-GCM (`vault_v1:`) and redacted secrets from all status/error outputs.
  - Added `GET /api/v1/tailscale/status` and `POST /api/v1/tailscale/{connect,disconnect,remove}` plus Connect, Disconnect, and Remove Node buttons in AuraWeb Settings.
  - Live verification on the physical host confirmed `aura-tsnet-helper` previously registered `auraserver.tail6f1818.ts.net` (`100.98.225.64`) and, when tested against the stored single-use key `tskey-***gfjL` (`kEQ7DSz8i421CNTRL`) after state reset, honestly reports `NeedsLogin` (`API key kEQ7DSz8i421CNTRL not valid`) rather than simulating connectivity.
  - Fixed Linux CI failure in `crates/aura-web/src/filesystem.rs` by gating `use std::path::Path as StdPath;` with `#[cfg(target_os = "macos")]`.

## Outstanding Tasks (Deferred Beyond RC2 Baseline Lock)

1. **Tailscale Mode A & Coexistence:** Mode A accurately reports `"Not installed"` on the physical test host; actual Mode A connectivity and coexistence with an existing host Tailscale installation remain unverified.
2. **Full-Library Auto Discovery:** Large-library multi-folder mixed media scanning and classification verification at scale.
3. **TMDB Verification:** Live multi-title TMDB API metadata enrichment, poster/backdrop caching, and TV series/season/episode verification against a full video library.
4. **Physical Matter Testing:** Commissioning and controlling physical Matter-over-Wi-Fi and Matter-over-Thread devices with Thread Border Router provisioning.
5. **Advanced Jarvis Security Verification:** End-to-end verification of autonomous threat detection, remediation playbooks, rollback flows, and 7B–8B GGUF model benchmarking.

## Automated Test Results & Release Packaging

- `cargo fmt --all -- --check`: **Passed** (0 diffs)
- `cargo check --workspace --all-targets`: **Passed**
- `cargo clippy --workspace --all-targets -- -D warnings`: **Passed** (0 warnings on macOS & Linux CI)
- `cargo test --workspace`: **41 passed (0 failed)**
- `scripts/verify-changelog.sh --base f21db016`: **Passed**
- `packaging/scripts/package-release.sh`: **Passed** (`bin/aura-core` + `bin/aura-tsnet-helper` + `SHA256SUMS.txt` packaged in `dist/auraserver-0.1.0-rc2-darwin-arm64`)

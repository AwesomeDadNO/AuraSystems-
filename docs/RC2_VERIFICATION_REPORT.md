# AuraServer RC2 Verification Report

**Date:** 2026-12-09  
**Branch:** `feat/auraserver-rc2-jarvis-matter-acceptance`  
**Baseline Commit:** `e38212085a684a85d30f09902ca8af595cf75c79`  
**Status:** **BASELINE LOCKED — Physical Acceptance Passed (8/8 Criteria)**  
**Next Milestone:** `AuraAmp` V1 Integration Baseline

## Product Owner Physical Acceptance Sign-Off (8/8 Retest Criteria Passed)

Physical acceptance testing on macOS ARM64 (Apple M2, 16 GB RAM, Apple Metal) completed and passed all 8 retest criteria at commit `e38212085a684a85d30f09902ca8af595cf75c79`:

1. **Core Server & Onboarding:** HTTPS bootstrap, first-run onboarding, session authentication, and web UI navigation.
2. **Aura Design System:** Global application of original Aura color tokens and radial spotlight card gradients across all AuraWeb views.
3. **Media Library Restoration & Browsing:** Existing SQLite media records (`All`, `Movies`, `Music Videos`, `Music`, `Needs Review`, and `Recently Added`) render and filter cleanly (`HTTP 200`) without requiring a database reset or rescan.
4. **Media Playback & Streaming:** Authenticated HTTP `Range` (`206 Partial Content`) audio and video playback, seeking, and external storage resilience.
5. **Jarvis Authoritative Runtime State:** Unified `Ready (Apple Metal)` status across AuraGuard, Overview, Health, Settings, and Jarvis views.
6. **Jarvis Restart Persistence:** Automatic discovery of verified GGUF models (`Qwen2.5-1.5B-Instruct-Q4_K_M.gguf`) and automatic `llama-server` (`-ngl 99`) launch on server restart.
7. **Jarvis Live Inference & Concurrency:** Real local LLM token streaming over SSE alongside uninterrupted concurrent music streaming.
8. **SmartHub & Direct Matter Foundation:** Supervised `@project-chip/matter.js` (`0.18.1`) controller sidecar and SmartHub status integration.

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

### P0 — Tailscale Integration

- **Root Cause:** Tailscale configuration previously stored the API key without distinguishing between an existing host daemon (Mode A) and an independent managed node (Mode B), displaying generic backend state strings without node identity.
- **Fix:**
  - Added explicit Mode A (`mode_a_host_daemon`) vs Mode B (`mode_b_managed_node`) status resolution in `detect_tailscale_status()` and isolated `--state` storage support in `connect_tailscale_managed_node()`.
  - Extracted node hostname (`node_name`) and MagicDNS FQDN (`magic_dns_name`) from `tailscale status --json`.
  - Exposed connection mode, node identity, and MagicDNS in `GET /api/settings` and web UI.
  - Ensured local network access remains 100% functional without Tailscale enabled.

## Outstanding Tasks (Deferred Beyond RC2 Baseline Lock)

1. **Tailscale:** End-to-end physical verification of Mode A / Mode B managed-node remote connectivity and incoming authenticated client connections.
2. **Full-Library Auto Discovery:** Large-library multi-folder mixed media scanning and classification verification at scale.
3. **TMDB Verification:** Live multi-title TMDB API metadata enrichment, poster/backdrop caching, and TV series/season/episode verification against a full video library.
4. **Physical Matter Testing:** Commissioning and controlling physical Matter-over-Wi-Fi and Matter-over-Thread devices with Thread Border Router provisioning.
5. **Advanced Jarvis Security Verification:** End-to-end verification of autonomous threat detection, remediation playbooks, rollback flows, and 7B–8B GGUF model benchmarking.

## Automated Test Results (Baseline `e38212085a684a85d30f09902ca8af595cf75c79`)

- `cargo fmt --all -- --check`: **Passed** (0 diffs)
- `cargo check --workspace --all-targets`: **Passed**
- `cargo clippy --workspace --all-targets -- -D warnings` (macOS host): **Passed** (0 warnings)
- `cargo test --workspace`: **40 passed (0 failed)**
- `scripts/verify-changelog.sh --base f21db016`: **Passed**

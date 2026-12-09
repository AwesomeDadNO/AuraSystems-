# AuraServer Changelog

All notable changes to **AuraServer** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

See the repository-wide changelog at [../CHANGELOG.md](../CHANGELOG.md) and current verification state at [../STATUS.md](../STATUS.md).

## [Unreleased]

### Added

- **Independent Mode B `tsnet` Managed Tailscale Helper & Lifecycle Controls (`tsnet-helper`, `aura-connect`, `aura-web`, `packaging`):** Implemented `AuraServer/tsnet-helper` (official `tailscale.com/tsnet` userspace node) supervised by `TsnetNodeSupervisor` with isolated `0700` state directory (`tailscale-tsnet`), stdin-only credential passing, AES-256-GCM vault sealing (`vault_v1:`), automatic startup reconnect, userspace HTTPS TCP forwarding (`:8443` / `:443`), read-only Mode A host daemon reporting, `POST /api/v1/tailscale/{connect,disconnect,remove}` + `GET /api/v1/tailscale/status` UI controls, and `bin/aura-tsnet-helper` release bundling in `packaging/scripts/package-release.sh`. Physical Mode B acceptance passed (Tailscale Admin registration, remote access, remote media streaming, and restart auto-reconnect).

### Fixed

- **Linux CI `StdPath` Import Gate (`aura-web`):** Gated `use std::path::Path as StdPath;` with `#[cfg(target_os = "macos")]` in `crates/aura-web/src/filesystem.rs` so Linux `cargo clippy -- -D warnings` passes cleanly.

### Changed

- **AuraServer RC2 Baseline Lock (`STATUS.md`, `docs/RC2_VERIFICATION_REPORT.md`):** Recorded product owner physical acceptance sign-off (8/8 retest criteria passed at commit `e38212085a684a85d30f09902ca8af595cf75c79`), locked `AuraServer` RC2 as the `AuraAmp` V1 integration baseline, and recorded Tailscale, full-library Auto Discovery, TMDB verification, physical Matter testing, and advanced Jarvis security verification as outstanding tasks.

### Added

- **TMDB Metadata Enrichment, Poster Caching & Grouped Media Browsing (`aura-media`, `aura-db`, `aura-web`):** Added automatic TMDB search/detail matching, genre extraction, local SQLite poster caching (`media_artwork`), Genre/Year/Sort filters, `Recently Added` section, TV Series -> Season -> Episode grouping, Music Artist -> Album -> Track grouping, and Detail/Metadata Override modals (`POST /api/media/:id/classify`) while preserving privacy for `home_video` files.
- **Global Aura Design System Original Color Tokens & Gradients (`aura-web`, `index.html`, `DESIGN_SYSTEM.md`):** Applied exact original Aura CSS palette tokens (`--bg-left: #062922`, `--bg-mid: #072722`, `--bg-right: #082922`, `--canvas-bottom: #0d0d0f`, `--card: #322d2a`, `--card-hi: #3a3430`, `--accent: #ff7a1a`) and radial card spotlight gradients across cards, sidebar navigation, headers, and modals.

- **Plex/Jellyfin Media Poster Grid & Category Tabs (`aura-web`, `index.html`):** Added responsive poster grid UI, category tabs (Movies, TV Shows, Music, Music Videos, Home Videos, Needs Review), Grid/Table layout toggles, artwork fallback rendering, and one-click playback streaming.

- **Mixed-Content Media Auto-Discovery ("Needs Review" Category):** Refined auto-classification in `aura-media` to categorize low-confidence videos as `"unknown"` ("Needs Review") rather than defaulting to home videos, paired with UI category filter support.
- **Tailscale Managed Node Connection Helper (`aura-connect`):** Added `connect_tailscale_managed_node` for active CLI `--authkey` registration.

- **Modular Rust Workspace (`v0.1.0-rc2` foundation):** `aura-core`, `aura-db`, `aura-guard`, `aura-connect`, `aura-sync`, `aura-media`, `aura-backup`, `aura-jarvis`, `aura-smarthub`, `aura-sdk`, and `aura-web` replacing legacy Go/demo stubs.
  - **Why:** Deliver production-ready local-first media, pairing, security, synchronization, AI security intelligence, and smart-home control with zero telemetry and no Docker requirement.
  - **Affected components:** `Cargo.toml`, `crates/*`, `packaging/*`.
  - **Compatibility:** Implements frozen `AuraAmp` & `AuraBox` V1 HTTP/TLS/Range/SSE/pairing contracts (`docs/fixtures/auraamp_v1/01..08_*.json`).
  - **Migration requirements:** Automatic SQLite schema migrations `V1`–`V6` (`crates/aura-db/src/migrations.rs`).
  - **Verification status:** `cargo fmt --check`, `cargo check`, `cargo clippy -- -D warnings`, `cargo test --workspace` (37 tests), and `cargo build --release` passing.

- **AuraJarvis Local Inference & Model Wizard (`aura-jarvis`, `aura-web`):**
  - **What:** Hardware/Metal detection, curated GGUF catalog with SHA-256 verification, admin-approved `llama.cpp` install & GGUF download/cancel endpoints, isolated `llama-server` process manager (`-ngl 99`), strict 5-state runtime status (`disabled`, `not_configured`, `loading`, `ready`, `failed`), SSE token streaming + cancellation, explicit `ai_generated` attribution, and `Monitor` default mode.
  - **Why:** Satisfy RC2 acceptance requirements for real user-manageable local AI inference without terminal setup.
  - **Affected components:** `crates/aura-jarvis/src/*`, `crates/aura-web/src/jarvis.rs`, `crates/aura-web/src/static/index.html`, `crates/aura-db/src/jarvis_store.rs`.
  - **Compatibility:** Additive V1 Jarvis routes (`docs/fixtures/auraamp_v1/08_smarthub_and_jarvis_v1.json`).
  - **Migration requirements:** SQLite `V5` + `V6`; optional `llama-server` + GGUF model.
  - **Verification status:** Automated tests + live HTTPS E2E (concurrent audio streaming + SSE streaming + remediation/rollback). Real 7B GGUF model download/benchmark on user hardware pending manual run.

- **Independent Direct Matter Controller (`aura-smarthub`, `matter/`):**
  - **What:** Supervised `@project-chip/matter.js` (`0.18.1`) controller (`127.0.0.1` + 256-bit per-run token + `0700` fabric state), `MT:...` QR & 11/21-digit setup code commissioning, mDNS `_matter._tcp`/`_matterc._udp`/`_meshcop._udp` Thread Border Router discovery, live SSE attribute updates, Multi-Admin windows, and separate Direct Matter vs Home Assistant UI.
  - **Why:** Enable direct Matter device control without requiring Home Assistant.
  - **Affected components:** `matter/*`, `crates/aura-smarthub/src/matter_controller.rs`, `crates/aura-web/src/smarthub.rs`, `crates/aura-db/src/smarthub_store.rs`.
  - **Compatibility:** Preserves optional Home Assistant REST/WebSocket integration under normalized `SmartHubEntity`.
  - **Migration requirements:** SQLite `V6`; Node.js `>= 20` + `npm install` in `matter/`.
  - **Verification status:** Verified end-to-end against `matter/test/virtual-matter-device.mjs` (`ServerNode` virtual light commissioning, `brightness: 75`, Multi-Admin `180s`, restart persistence, removal). Physical Thread/Wi-Fi Matter device commissioning pending hardware.

### Changed

- **Onboarding, Media Scanning, Range Streaming & Auth (`aura-web`, `aura-media`):**
  - **What:** Unified `Principal` auth (cookie + Bearer), atomic first-run onboarding (`setup_completed`), `Cache-Control: no-store` on HTML, native macOS `osascript` folder picker, bounded HTTP `Range` (`206`/`416`), MusicBrainz/TMDB enrichment, and encrypted `AURABAK1` snapshots.
  - **Why:** Fix client Bearer streaming regressions and eliminate demo/hardcoded data.
  - **Affected components:** `crates/aura-web/src/*`, `crates/aura-media/src/lib.rs`, `crates/aura-backup/src/lib.rs`.
  - **Compatibility:** Compatible with `AuraAmp` and `AuraBox` V1 routes.
  - **Migration requirements:** First-run onboarding required on empty DB.
  - **Verification status:** Verified via workspace suites and isolated live HTTPS `curl` E2E test.

### Fixed

- **Media Library `year=` Query String Deserialization Regression (`aura-web`):** Fixed `HTTP 400 Bad Request` (`cannot parse integer from empty string`) on `/api/media/overview` and `/api/media` when `year=` is empty by changing `MediaQuery.year` to `Option<String>` with `parsed_year() -> Option<i32>` and resolving `Recently Added` detail modal lookups in `index.html`.
- **Authoritative Jarvis Runtime Status & Restart Persistence (`aura-jarvis`, `aura-guard`, `aura-web`):** Unified Jarvis runtime reporting (`ready`, `loading`, `installed`, `stopped`, `disabled`, `failed`, `not_installed`) across `/api/guard/status`, `/api/health`, `/api/settings`, and `/api/v1/jarvis/status`, synchronized `server_config.jarvis_enabled` with `jarvis_config.enabled`, auto-restored verified GGUF models on server restart, and removed invalid `-y` flag from `brew install llama.cpp`.

- **Jarvis Loading State Polish & Tailscale Mode B State Isolation (`aura-jarvis`, `aura-connect`):**
  - **What:** Clean transition to `"ready"` phase upon model verification completion and isolated `--state` storage path for Mode B managed nodes.
  - **Verification status:** Workspace tests passing.

- **Jarvis Homebrew Non-Interactive Installer Supervisor (`aura-jarvis`, `index.html`):**
  - **What:** Non-interactive `NONINTERACTIVE=1` Homebrew execution, explicit PATH propagation, 10-minute timeout, stdout/stderr line streaming into snapshot `logs`, elapsed time tracking, and UI live log inspector & retry action.
  - **Why:** Prevent installation hangs when running under background daemon processes without terminal TTY.
  - **Affected components:** `crates/aura-jarvis/src/installer.rs`, `crates/aura-web/src/static/index.html`.
  - **Verification status:** Workspace tests passing.

- **Tailscale Connection Mode & Node Identity Transparency (`aura-connect`, `aura-web`, `index.html`):**
  - **What:** Added Mode A (Host Daemon) vs Mode B (Managed Node) reporting, HostName / DNSName mapping, and real-time backend state display.
  - **Why:** Provide accurate Tailscale network identity and eliminate deceptive saved-key connection statuses.
  - **Affected components:** `crates/aura-connect/src/discovery.rs`, `crates/aura-web/src/settings.rs`, `crates/aura-web/src/static/index.html`.
  - **Verification status:** Workspace tests passing.
  - **What:** Added 5s timeout bound on Matter commissionable discovery, 200ms subscription settle wait after commands in `aura-matter-controller.mjs`, and generic synthetic test fixture strings in `crates/aura-smarthub/src/lib.rs`.
  - **Why:** Prevent discovery hangs, stale immediate readbacks, and non-synthetic LAN names in test fixtures.
  - **Affected components:** `crates/aura-web/src/smarthub.rs`, `matter/aura-matter-controller.mjs`, `crates/aura-smarthub/src/lib.rs`.
  - **Compatibility:** Non-breaking.
  - **Migration requirements:** None.
  - **Verification status:** Verified via `cargo test --workspace` and live virtual Matter E2E test.

### Security

- **AuraGuard Crypto, Pairing TTL & Encrypted Vault (`aura-guard`, `aura-db`, `aura-web`):**
  - **What:** Argon2id password hashes, SHA-256 hashed 256-bit tokens, atomic 600s single-use 6-digit pairing codes with automatic `.aurabak` backup on claim, persistent CA/TLS/SPKI pin, X.509 cert renewal (`application/pkix-cert`), P-256 ECDH/ECDSA verification, `LocalSecretVault`, and device revocation.
  - **Why:** Harden trust establishment, secret storage, and admin onboarding against replay and privilege escalation.
  - **Affected components:** `crates/aura-guard/src/lib.rs`, `crates/aura-db/src/*`, `crates/aura-web/src/*`.
  - **Compatibility:** Invalidates insecure legacy tokens; clients re-pair via `/api/v1/link/claim`.
  - **Migration requirements:** Automatic via `V1`–`V6` migrations.
  - **Verification status:** Verified via `aura-guard` tests, `production_readiness_suite.rs`, and live HTTPS E2E test.

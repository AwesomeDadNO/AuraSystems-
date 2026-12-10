# Aura Systems — Project Status

**Last updated:** 2026-12-09  
**Release target:** Aura V1 Production Release Candidate 2 (RC2) — **`AuraAmp` V1 P0–P6 Complete & Overnight Delivery Packaged (P7 Deferred; Physical Acceptance Pending)**  
**Baseline commit:** `0671dadfd0c5c7498248e80a9e4200f3613e4ce8` (tagged `auraamp-v1-p0-baseline`)  
**Active feature branch:** `feat/auraamp-v1-core-integration`  
**SQLite schema version:** `V6` (`v6_direct_matter_and_jarvis_installer`)

## Physical Acceptance Testing Status (Product Owner Sign-Off)

- **Physical Acceptance Retest & Tailscale Mode B Acceptance:** **PASSED** on macOS ARM64 (Apple M2, 16 GB RAM, Apple Metal).
- **Verified Capabilities:**
  1. Server bootstrap, onboarding, authentication, and web navigation.
  2. Aura Design System original color tokens and radial spotlight card gradients across all AuraWeb panels.
  3. Media Library restoration and rendering against existing SQLite database (`All`, `Movies`, `Music Videos`, `Music`, `Needs Review`, and `Recently Added`) without database reset or rescan.
  4. Media scanning, metadata display, search, sorting, filtering, playback, seeking, and external storage support.
  5. Authoritative Jarvis runtime status (`Ready (Apple Metal)`) unified across AuraGuard, Overview, Health, Settings, and Jarvis dashboard.
  6. Automatic Jarvis model discovery and `llama-server` (`-ngl 99`) restoration across server restarts.
  7. Live Jarvis conversational SSE inference with concurrent HTTP `Range` music playback.
  8. Direct Matter controller sidecar supervision (`@project-chip/matter.js` `0.18.1`) and SmartHub integration.
  9. **Tailscale Mode B Physical Acceptance (Passed):**
     - Independent managed `tsnet` node (`aura-tsnet-helper`) operates without host Tailscale (`Mode A` accurately reports `"Not installed"`).
     - Node registers and appears online in Tailscale Admin (`auraserver-1.tail6f1818.ts.net` / `100.77.182.107`).
     - Remote access and authenticated remote media streaming from a second tailnet device verified.
     - Automatic reconnection after AuraServer restart verified using persisted node identity (`tailscale-tsnet/tailscaled.state`, `0700`) and AES-256-GCM vault-sealed Auth Key (`vault_v1:`).
     - Local AuraServer access (`https://127.0.0.1:8443` / LAN) verified operational both while connected and when Tailscale is disconnected.

## Subsystem & Crate Verification Matrix

| Component | Scope / Responsibility | Status | Verification Evidence | Outstanding Tasks |
| :--- | :--- | :--- | :--- | :--- |
| `AuraServer/crates/aura-core` | Runtime bootstrap, TLS/HTTP wiring, service lifecycle | Baseline Locked (RC2) | Physical acceptance passed, release build & `package-release.sh` verified | Long-run soak & code signing |
| `AuraServer/crates/aura-db` | SQLite WAL persistence, `V1`–`V6` transactional migrations | Baseline Locked (RC2) | Unit/integration tests, live populated SQLite DB verified | — |
| `AuraServer/crates/aura-guard` | Argon2id, SHA-256 tokens, P-256 ECDH/ECDSA, X.509 CA/cert renewal, `LocalSecretVault` | Baseline Locked (RC2) | Unit tests, `production_readiness_suite.rs`, physical acceptance, `vault_v1:` key sealing verified | Physical client P-256 pin check & advanced Jarvis security verification |
| `AuraServer/crates/aura-connect` + `AuraServer/tsnet-helper` | 6-digit/QR pairing (600s TTL), device trust/revocation, mDNS, SSE event bus, remote playback, Mode A read-only host Tailscale detection & Mode B independent `tsnet` managed node supervisor | Baseline Locked (RC2) | Physical Mode B acceptance passed (Tailscale Admin registration, second-device remote access & media streaming, auto-reconnect on restart, `0700` state & `vault_v1:` storage, packaged in `bin/aura-tsnet-helper`) | Mode A host-daemon connectivity & Mode A/Mode B coexistence on a host with existing Tailscale installed |
| `AuraServer/crates/aura-sync` | Profile-isolated delta sync, snapshots, deletion tombstones, conflict resolution | Baseline Locked (RC2) | Unit tests, `production_readiness_suite.rs` | Multi-device physical sync |
| `AuraServer/crates/aura-media` | Recursive disk scan, MusicBrainz enrichment, TMDB matching & local poster caching, grouped Series/Season/Episode & Artist/Album/Track browsing, Genre/Year filtering | Baseline Locked (RC2) | Unit tests, physical acceptance 8/8 passed against existing 12-item DB (`All`, `Movies`, `Music Videos`, `Music`, `Needs Review`) | Full-library Auto Discovery & live TMDB verification at scale |
| `AuraServer/crates/aura-backup` | Encrypted `AURABAK1` (Gzip + AES-256-GCM) snapshots, preview, restore | Baseline Locked (RC2) | Unit tests, automatic post-pairing & pre-patch trigger | — |
| `AuraServer/crates/aura-jarvis` | Authoritative runtime status, model wizard, Apple Metal/`llama-server` supervisor, automatic model restart restoration, live SSE & chat inference | Baseline Locked (RC2) | Physical acceptance passed on Apple M2 host (`llama-server` + `Qwen2.5-1.5B-Instruct-Q4_K_M.gguf` `-ngl 99` auto-restored; unified `Ready (Apple Metal)` across all views) | Advanced Jarvis security verification & 7B model benchmark |
| `AuraServer/crates/aura-smarthub` + `AuraServer/matter` | Direct Matter (`@project-chip/matter.js` `0.18.1`) + optional Home Assistant REST/WS | Baseline Locked (RC2) | Unit tests, live `ServerNode` virtual light commissioning + `brightness: 75` + Multi-Admin + removal + mDNS scan | Physical Matter hardware testing (Thread/Wi-Fi devices) |
| `AuraServer/crates/aura-sdk` | Shared protocol client, C-ABI (`aura_sdk.h`), Swift & Kotlin JNA bindings | P2.1 Extended (Desktop, Mobile & TV APK `jniLibs`) | 4 Rust unit tests + 8 golden V1 fixtures + `production_readiness_suite` contract test passed; `cargo clippy --workspace --all-targets -- -D warnings` clean; Android `arm64-v8a` & `armeabi-v7a` cross-compile + macOS `.dylib` verified | P2.2/P2.3 integration & physical Android TV runtime |
| `AuraServer/crates/aura-web` | Axum transport, auth middleware, bounded `Range` (`206`), web dashboard (`index.html`), onboarding, Aura Design System | Baseline Locked (RC2) | Physical acceptance passed, integration suites, official radial gradient theme verified | — |
| `AuraAmp` (`AuraAmp Desktop`, `androidTv`, `android`) | Mobile, Google TV & Desktop clients | P0–P6 Automated Gates Complete; Overnight Delivery Staged (P7 Deferred) | Rollback tag `auraamp-v1-p0-baseline` locked; Rust `--locked` workspace 43/43 + release build passing; Mobile `:app:testDebugUnitTest` (26/26) + signed `:app:assembleRelease` (`10325`, `4c753e5b...`, 16 KB aligned); Desktop `:desktop:test` (48 ran: 47 passed, 1 pre-existing skip), `:desktop:snapshot` (23 PNGs), `:desktop:vlcSmoke`, `:androidTv:assembleRelease` (`3`, 16 KB aligned), `:desktop:packageDmg` (`1.0.9`, `AuraSdkBridge: isNativeLoaded=true`, 8 animated MP4s bundled) | Morning physical acceptance on phone, Mac DMG live Ambient visual playback, and physical Android TV |

## Remaining Blockers & Outstanding Tasks (Post-RC2 Baseline Lock)

1. **Tailscale Mode A & Coexistence Verification:** Mode A accurately reports `"Not installed"` on the current test host; actual Mode A connectivity and Mode A + Mode B coexistence on a host with an existing Tailscale daemon remain unverified.
2. **Full-Library Auto Discovery:** Large-library mixed-media scan verification across multi-folder Movies, TV Series, Music, Music Videos, Home Videos, and Needs Review datasets.
3. **TMDB Verification:** Live multi-title TMDB API key matching, poster/backdrop caching, and season/episode metadata enrichment across a full video library.
4. **Physical Matter Testing:** Commissioning and controlling physical Matter-over-Wi-Fi and Matter-over-Thread hardware devices and Thread Border Router credential provisioning.
5. **Advanced Jarvis Security Verification:** End-to-end verification of Jarvis anomaly detection, autonomous threat remediation playbooks, rollback safety, and larger quantized model (`7B–8B`) benchmarking.
6. **AuraAmp V1 Integration:** P1.1 signed off by Product Owner (Mobile **8/8 PASS**, macOS ARM64 **7/7 PASS**, Android TV deferred/pending; zero design regressions or data loss); P2 authorized; P3–P6 awaiting approval; `x86_64` emulator ABI support pending.

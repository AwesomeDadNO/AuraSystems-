# AuraServer Rust Architecture (RC2)

AuraServer is a local-first, zero-telemetry media, sync, smart-home, and security server written in Rust.

## Workspace Crates (11 Members)

- `crates/aura-core`: Binary entrypoint (`aura-core`), configuration resolution, TLS server startup, UDP LAN discovery responder (`47132`), library filesystem watcher, and SmartHub live sync lifecycle.
- `crates/aura-db`: SQLite persistence layer with versioned migrations `V1..V5`, Argon2id password hashing, SHA-256 hashed session & device tokens, atomic onboarding and pairing claim transactions, and SQLite Online Backup API support.
- `crates/aura-guard`: `LocalSecretVault` (macOS Keychain / protected 0600 keyfile + HKDF-SHA256 + AES-256-GCM), persistent Root CA + TLS leaf identity, X.509 client certificate issuance/renewal, P-256 ECDH/ECDSA primitives, `EpochRecordSession`, Ed25519 `"AuraStore manifest v1\x00"` update verification, and deterministic security posture checks.
- `crates/aura-backup`: `AURABAK1` Gzip + AES-256-GCM encrypted SQLite backup creation, manifest AAD verification, retention pruning, preview, and revocation-preserving restore.
- `crates/aura-connect`: `Envelope` routing, 6-digit + P-256 ECDH pairing engine, UDP LAN discovery, Tailscale status detection, `EventBus` (512-event replay ring), and authoritative `PlaybackSessionManager`.
- `crates/aura-media`: `lofty` embedded tag and artwork extraction, symlink-safe `WalkDir` incremental scanning, disconnected-drive preservation, structured episode/movie classification, and cached optional MusicBrainz/TMDB enrichment.
- `crates/aura-sync`: Profile-isolated `AuraSnapshot` smart-merge, playlists, favorites, watchlists, progress, monotonic `sync_revisions`, and credential-free SmartHub UI preferences.
- `crates/aura-jarvis`: Local-only AI/statistical security intelligence (`InferenceBackend` with `llama-server` / `llama-cli` / honest `Unavailable`), Welford + 24h histogram behavioral baselines with anti-poisoning, BM25 local knowledge retriever, prompt-injection sanitizer, typed remediation registry, and 13-step isolated source-patch sandbox.
- `crates/aura-smarthub`: Home Assistant HTTP REST + WebSocket (`tokio-tungstenite`) integration, normalized device/room/capability model, Matter-via-HA attribution, `AuraGuard` sensitive-device authorization, and profile-isolated dashboard preferences.
- `crates/aura-sdk`: Server-independent client foundation (`rlib`, `staticlib`, `cdylib`) with protocol models, P-256 identity & SPKI pinning, reconnect backoff, SSE parser, request builders, and C-ABI FFI bindings (`aura_sdk.h`, Swift, Kotlin).
- `crates/aura-web`: Axum HTTPS router, cookie/Bearer auth, bounded 64 KiB `Range` media streaming, SSE streams, and embedded single-page dashboard (`src/static/index.html`).

## Concurrency & Isolation

- Blocking SQLite backup/restore, media scans, and GGUF SHA-256 hashing run on `tokio::task::spawn_blocking` so HTTP/SSE and `Range` streaming tasks are never blocked.
- Jarvis inference runs behind a bounded semaphore queue with strict per-request timeout and cancellation.
- SmartHub WebSocket sync runs in an isolated background task with exponential reconnect backoff.

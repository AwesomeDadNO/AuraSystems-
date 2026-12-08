# Phase 0 — Reference Extraction & Compatibility Report

**Status:** Phase 0 Complete (Pending Joint Review)  
**Scope:** `AuraServer` (Rust), `AuraGuard` / `AuraConnect` (Go reference), `AuraAmp` & `AuraBox` (Clients)  
**Verification Rule:** No production Rust, frontend, or client code was modified during Phase 0.

---

## 1. Git Repository Inventory

All inspected directories reside in the unified monorepo `/Users/awesomedad/Documents/GitHub/AuraSystems `:

| Repository / Subtree | Branch | HEAD Commit | Working-Tree Status |
|---|---|---|---|
| `AuraSystems` (root) | `main` | `548f114f` | Legacy `Aura/` Go files deleted (`D Aura/...`), `AuraServer/` & `docs/` untracked/modified |
| `AuraServer/` | `main` | `548f114f` | Active Rust workspace (`crates/aura-*`) |
| `AuraAmp/` | `main` | `548f114f` | Clean relative to `AuraAmp/` subtree |
| `AuraBox/` | `main` | `548f114f` | Clean relative to `AuraBox/` subtree |

**Existing Docs Audit:** Preliminary `docs/phase0-reference-extraction.md` existed at repo root `docs/`. This document (`AuraServer/docs/PHASE_0_REFERENCE_EXTRACTION.md`) supersedes it with source-pinned `file:line` citations, cryptographic wire formats, and verification-ladder classifications.

---

## 2. Existing Rust Workspace Architecture (`AuraServer/crates/`)

| Crate | Current Scope | Preservation / Refactor Plan |
|---|---|---|
| `aura-core` | Core config & server binary | **Preserve**; keep as thin composition root. |
| `aura-db` | SQLite (`rusqlite`): `users`, `sessions`, `server_config`, `media_items`, `paired_devices`, `pairing_codes`, `guard_findings`, `guard_events`, `jarvis_profiles` | **Preserve & Extend**; add `device_certs`, `sync_revisions`, `sync_tombstones` via migrations. |
| `aura-guard` | Local security checks (`collect_guard_status`: DB/session checks, file permissions, port readiness, zero telemetry) | **Expand**; port `AuraGuard` P-256 ECDH, certificate enrollment/renewal, epoch tracking, and revocation. |
| `aura-media` | Recursive disk scan, audio metadata (`title`, `artist`, `album`), video classification (`movie`, `series`, `music_video`, `home_video`) | **Preserve**; add MusicBrainz/TMDB enrichment. |
| `aura-web` | Axum HTTP/HTTPS router, `no-store` static assets, onboarding, native macOS `osascript` folder picker, Range 206 streaming, local backup snapshots | **Refactor**; extract `aura-connect` and `aura-sync` domain logic out of `aura-web` so `AuraConnect` has zero Axum/SQLite/UI coupling. |

---

## 3. Go Reference Inventory (`AuraGuard/`)

| File | Role | Status |
|---|---|---|
| `AuraGuard/pairing_p256.go:23-82` | P-256 ECDH & `p256PairingDigest` signing/verification | **Implemented** (with unit tests) |
| `AuraGuard/enrollment.go:20-34` | `QRPairing.ClaimCertificate` & `issueDeviceCertificate` (X.509) | **Implemented** |
| `AuraGuard/renewal.go` | Certificate renewal | **Implemented** |
| `AuraGuard/codepairing.go:55-174` | 6-digit SRP (`NewCodePairing`, `AnswerCodePairing`, `Finish`, `Open`) | **Implemented** |
| `AuraGuard/session.go:39-93` | AEAD record transport (`newSession`, `recordCipher`, `recordNonce`, `Seal`, `Open`) | **Implemented** |
| `AuraGuard/epoch.go:39-150` | Epoch key rotation (`epochSessionFromTLS`, `prepare`, `activate`, `seal`, `open`, `discardPrevious`) | **Implemented** |
| `AuraGuard/device_store.go`, `device_http.go` | Device persistence & HTTP handlers | **Implemented** |

---

## 4. Client Implementations (`AuraAmp` & `AuraBox`)

### Source-Declared vs. Runtime-Active Endpoints
- **Pairing (`AuraAmp/API.md:12`, `AuraBox/corelink/.../AuraCoreClient.kt:579-585`)**:
  - `POST /api/v1/link/claim` (6-digit code claim -> Bearer `ac_...` token) — **Runtime-active**.
  - `GET /api/v1/link/info` — **Runtime-active** (server discovery/verification).
- **AuraConnect Hub (`AuraBox/corelink/.../AuraCoreClient.kt:364-382`)**:
  - `GET /api/auraconnect/hello`, `GET/POST /api/auraconnect/snapshot`, `POST /api/auraconnect/dispatch`, `GET /api/auraconnect/stream?deviceId=...` — **Runtime-active** in `AuraBox`.
- **Media & Streaming (`AuraAmp/API.md:30-37`, `AuraBox/corelink/.../CoreMedia.kt:83`)**:
  - `GET /api/music/search?q=...`, `GET /api/library/stream/{track_id}` (HTTP `Range` 206) — **Runtime-active** in `AuraAmp`.
  - `GET /api/v1/media/{kind}/...` — **Runtime-active** in `AuraBox`.
- **Remote & Sync (`AuraAmp/API.md:62-101`, `AuraBox/corelink/.../AuraCoreClient.kt:407-492`)**:
  - `GET /api/v1/remote/stream`, `POST /api/v1/remote/command` — **Runtime-active**.
  - `POST /api/v1/sync/progress`, `GET /api/v1/sync?since=...` — **Runtime-active**.

---

## 5. Security Findings & Required Hardening

1. **Bearer Token Fallback Without P-256/Cert Binding**: Current Rust `aura-web` issues `ac_<timestamp>` tokens on 6-digit claim without P-256 ECDH or X.509 device certificate binding. **Hardening:** Port `AuraGuard` P-256 + X.509 enrollment and epoch session transport in Phase 1.
2. **Legacy `pairing_codes` Replay Window**: Must enforce single-use atomic `DELETE ... RETURNING` / `claim_pairing_code` and strict 600s TTL.
3. **Zero Telemetry & No Default Credentials**: Enforced in `aura-db` (no `admin`/`admin123` seed) and `aura-web` (`Cache-Control: no-store` on `/`).

---

## 6. Required Protocol Fixtures & Integration Tests (Before Phase 1 Coding)

1. `p256_pairing_digest.json`: Canonical TLS exporter + `PairingOffer` + SPKI bytes -> SHA-256 digest fixture matching `AuraGuard/pairing_p256.go:82`.
2. `srp_code_pairing.json`: 6-digit SRP challenge/answer/confirmation AEAD fixture matching `AuraGuard/codepairing.go:70-174`.
3. `epoch_record_transport.json`: Epoch key derivation + 12-byte nonce + AEAD `Seal`/`Open` fixture matching `AuraGuard/session.go:68-93` and `epoch.go:52-143`.
4. `client_contract_tests`: Integration tests for `POST /api/v1/link/claim`, `GET /api/library/stream/:id` (Range 206), and `GET /api/auraconnect/hello`.

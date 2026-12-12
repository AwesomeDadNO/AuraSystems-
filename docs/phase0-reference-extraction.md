# Phase 0 — Reference Extraction & Compatibility Report

**Date:** 2026-12-08  
**Scope:** `AuraServer` (Rust), `AuraGuard` / `AuraConnect` (Go reference), `AuraAmp` & `AuraBox` (clients).

---

## 1. Existing Rust Architecture (`AuraServer/crates/`)

| Crate | Role | Current State |
|---|---|---|
| `aura-core` | Core domain types & server binary | Config/startup types. |
| `aura-db` | SQLite persistence (`rusqlite`) | `users`, `sessions`, `server_config`, `media_items`, `paired_devices`, `pairing_codes`, `guard_findings`, `guard_events`, `jarvis_profiles`. |
| `aura-guard` | Local security & Jarvis checks | `collect_guard_status` (DB/session checks, file permissions, local port readiness, zero telemetry). |
| `aura-media` | Media scanning & metadata | Recursive disk scan, audio metadata (`title`, `artist`, `album`), video classification (`movie`, `series`, `music_video`, `home_video`). |
| `aura-web` | Axum HTTP/HTTPS API + embedded UI | Auth, onboarding, native macOS folder picker, media streaming (`Range` 206), AuraConnect pairing/claim, backup snapshots. |

**Preserve:** `aura-db` schema/connection layer, `aura-media` scanner/classifier, `aura-guard` local-only checks, `aura-web` Range streaming and `no-store` asset serving.

---

## 2. Go Package Inventory

- **`AuraGuard/`**:
  - `pairing_p256.go`, `pairing_http.go`: P-256 ECDH key exchange & pairing HTTP handlers.
  - `codepairing.go`, `codepairing_http.go`: 6-digit pairing code generation/claim.
  - `enrollment.go`, `renewal.go`: Device certificate enrollment and renewal.
  - `session.go`, `epoch.go`, `record_transport_test.go`: Epoch tracking and encrypted session transport.
  - `device_store.go`, `device_http.go`: Device persistence, trust, and revocation.
  - `guard.go`, `cmd/auraguard-client`, `cmd/sentinel-ffi`: Guard client & FFI.

---

## 3. API Endpoint Inventory

### Web & Onboarding (`aura-web`)
- `GET /api/setup/status`, `POST /api/setup/complete`
- `POST /api/login`, `POST /api/logout`, `GET /api/me`
- `POST /api/fs/pick-folder`, `GET /api/fs/dirs`, `POST /api/fs/mkdir`
- `GET /api/media`, `POST /api/media/scan`, `GET /api/media/:id/stream`
- `GET /api/guard/status`
- `GET /api/backup`, `POST /api/backup`
- `GET /api/settings`, `POST /api/settings`

### AuraConnect & Client Contracts (`AuraAmp` / `AuraBox`)
- `POST /api/connect/pair` (Web UI 6-digit code + QR payload)
- `POST /api/v1/link/claim` & `POST /api/link/claim` (6-digit code claim -> Bearer `ac_...` token)
- `GET /api/v1/link/info`, `GET /api/v1/link/me`
- `GET /api/auraconnect/hello`, `GET/POST /api/auraconnect/snapshot`, `POST /api/auraconnect/dispatch`, `GET /api/auraconnect/stream`
- `GET /api/music/search?q=...`, `GET /api/library/stream/:track_id` (HTTP Range 206)
- `GET /api/v1/media/:kind`
- `GET /api/v1/remote/stream`, `POST /api/v1/remote/command`
- `POST /api/v1/sync/progress`, `GET /api/v1/sync?since=<unix_millis>`

---

## 4. AuraConnect & AuraGuard Handshake Flows

1. **6-Digit / QR Pairing**: Server generates 6-digit code (`pairing_codes`, TTL 600s) + QR JSON (`{"server":"AuraServer","code":"...","protocol":"auraconnect"}`). Client calls `POST /api/v1/link/claim` with `{code, device_id, name, type}` -> receives Bearer `ac_...` token.
2. **P-256 & Certificate Enrollment (Go Reference)**: Client and server perform P-256 ECDH key exchange (`pairing_p256.go`), challenge-response verification, certificate enrollment (`enrollment.go`), and epoch-tracked session transport (`epoch.go`, `session.go`).

---

## 5. Database Schema Comparison

- **Rust `aura-db`**: Has `users`, `sessions`, `server_config`, `media_items`, `paired_devices` (with `token`), `pairing_codes`, `guard_findings`, `guard_events`, `jarvis_profiles`.
- **Missing for Full Sync & Guard**: Device certificates/public keys (`device_certs`), epoch/revocation state, and revision-based sync tables (`sync_revisions`, `sync_tombstones`, `sync_profiles`).

---

## 6. AuraAmp & AuraBox Compatibility Matrix

| Capability | AuraAmp | AuraBox | Current Rust Status |
|---|---|---|---|
| 6-digit claim (`POST /api/v1/link/claim`) | Required | Required | Wired (Bearer token) |
| Link info/me (`GET /api/v1/link/info`, `/me`) | Required | Required | Wired |
| Music search & Range stream (`/api/music/search`, `/api/library/stream/:id`) | Required | Optional | Wired |
| Media by kind (`/api/v1/media/:kind`) | Optional | Required | Wired |
| AuraConnect Hub (`/api/auraconnect/hello`, `/snapshot`, `/dispatch`, `/stream`) | Optional | Required | `hello` wired; `snapshot`/`dispatch`/`stream` pending `aura-sync` |
| Remote control (`/api/v1/remote/stream`, `/command`) | Required | Required | Pending `aura-connect` |
| Sync (`/api/v1/sync/progress`, `/api/v1/sync`) | Required | Required | Pending `aura-sync` |
| P-256 / Cert Enrollment / Epoch | Optional | Required (AuraGuard) | Pending `aura-guard` |

---

## 7. Security Findings

1. **No P-256 / Certificate Verification Yet**: `aura-web` currently issues Bearer `ac_...` tokens on 6-digit claim; full `AuraGuard` P-256 ECDH + cert enrollment/revocation is not yet ported.
2. **Session Cookies**: `aura_session` uses `HttpOnly`, `SameSite=Lax`, `Secure=true`.
3. **Zero Telemetry**: Enforced across `aura-guard`, `aura-web`, and `index.html`.

---

## 8. Recommended Implementation Sequence

1. **Extract `aura-connect` crate**: Decouple pairing, device registry, and `/api/auraconnect/*` + `/api/v1/remote/*` from `aura-web`.
2. **Expand `aura-guard` crate**: Port P-256 ECDH, challenge-response, certificate enrollment/renewal, epoch tracking, and revocation from `AuraGuard/*.go` with contract test fixtures.
3. **Create `aura-sync` crate**: Implement revision-based delta sync, full snapshots, idempotency, tombstones, and profile isolation (`/api/v1/sync*`, `/api/auraconnect/snapshot`).
4. **Wire `aura-web`**: Mount `aura-connect`, `aura-guard`, and `aura-sync` routers; run integration tests against real AuraAmp and AuraBox clients.

---

## 9. Files Requiring Changes (Next Phases)

- `AuraServer/Cargo.toml` (add `aura-connect`, `aura-sync` workspace members)
- `AuraServer/crates/aura-db/src/lib.rs` (add `device_certs`, `sync_revisions`, `sync_tombstones`)
- `AuraServer/crates/aura-guard/src/lib.rs` (P-256, enrollment, epoch, revocation)
- `AuraServer/crates/aura-connect/` (new crate)
- `AuraServer/crates/aura-sync/` (new crate)
- `AuraServer/crates/aura-web/src/lib.rs` (delegate to `aura-connect`, `aura-sync`, `aura-guard`)

---

## 10. Open Architectural Decisions

1. **P-256 & TLS Pinning**: Whether `aura-guard` terminates TLS directly or wraps `rustls` with custom peer certificate verification matching `AuraGuard/session.go`.
2. **Sync Conflict Policy**: Last-write-wins by revision vs. per-profile merge for `watchlist` and `likes`.
3. **SSE vs. WebSocket**: `AuraAmp` and `AuraBox` use `text/event-stream` (SSE) for `/api/auraconnect/stream` and `/api/v1/remote/stream`; confirm keepalive interval.

# Aura Protocol Contracts (Canonical Wire Reference)

**Status:** RC2 Frozen V1 Reference (Golden fixtures: `docs/fixtures/auraamp_v1/`)  
**Rule:** Do not duplicate canonical protocol definitions elsewhere. All crates and clients must conform to these contracts. Any changes require cross-repo coordination before client modification.

---

## 1. Device Pairing & Link Contracts

### `POST /api/connect/pair` (Admin)
- **Response (`200 OK`):** Issues a strict **600-second** (10-minute) single-use 6-digit code, QR JSON payload, and `auraconnect://` URI.

### `POST /api/v1/link/claim` (`AuraAmp/API.md:12-22`)
- **Request:**
  ```json
  {
    "code": "482199",
    "device_id": "auraamp-phone-guid",
    "name": "My Phone",
    "type": "PHONE"
  }
  ```
- **Response (`200 OK`):**
  ```json
  {
    "status": "paired",
    "token": "ac_...",
    "device_id": "auraamp-phone-guid",
    "name": "My Phone",
    "server": { "server_id": "...", "server_name": "...", "type": "CORE", "api": 1 },
    "device": { "id": "...", "name": "...", "type": "PHONE", "can_stream": true, "can_remote": true },
    "backup": { "status": "backup_completed", "filename": "..." }
  }
  ```
- **Errors:** `401 Unauthorized` (`{"error": "Invalid or expired pairing code"}`).

### `GET /api/v1/link/info` (`AuraBox/.../AuraCoreClient.kt:579-585`)
- **Response (`200 OK`):** `{"server_id": "...", "server_name": "...", "type": "CORE", "api": 1, "version": "0.1.0", "local_only": true, "zero_telemetry": true, "tls": {"port": 8443, "pin": "..."}}`

### `GET /api/v1/link/me`
- **Auth:** `Authorization: Bearer ac_...`
- **Response (`200 OK`):** `{"status": "ok", ...}`

---

## 2. AuraConnect Hub (`AuraBox/.../AuraCoreClient.kt:364-382`)

- `GET /api/auraconnect/hello` -> `{"status": "ok", "protocol": "AuraConnect/1.0", "role": "core", ...}`
- `GET /api/auraconnect/snapshot` / `POST /api/auraconnect/snapshot` (profile-scoped state snapshot, including credential-free `smarthub_preferences`)
- `POST /api/auraconnect/dispatch` (`202 Accepted` or `200 OK`)
- `GET /api/auraconnect/stream?deviceId=...` (`text/event-stream` SSE; emits `playback.*`, `device.*`, `smarthub.state_changed`, `jarvis.alert`)

---

## 3. Media & HTTP Range Streaming

- `GET /api/music/search?q=<query>` -> `{"tracks": [...]}`
- `GET /api/library/stream/{track_id}` -> `Range: bytes=start-end` (`206 Partial Content`, `416 Range Not Satisfiable`)
- `GET /api/v1/media/{kind}` -> `{"items": [...]}`

---

## 4. AuraGuard Cryptographic Formats

- **P-256 Pairing Digest (`AuraGuard/pairing_p256.go:82`)**: `SHA-256(TLS_Exporter || PairingOffer || SPKI_DER)` signed with ECDSA P-256.
- **Epoch Record Transport (`AuraGuard/session.go:68-93`)**: 12-byte nonce from `uint64` sequence, directional AEAD, epoch rotation.
- **Signed Update Manifest (`AuraGuard/guard.go:72-85`)**: Ed25519 signature over `"AuraStore manifest v1\x00" || payload_json`.

---

## 5. SmartHub & Jarvis RC2 Endpoints (`/api/v1/...`)

- **SmartHub:** `GET/POST /api/v1/smarthub/config`, `GET /api/v1/smarthub/status`, `POST /api/v1/smarthub/test`, `POST /api/v1/smarthub/sync`, `GET /api/v1/smarthub/rooms`, `GET /api/v1/smarthub/devices`, `POST /api/v1/smarthub/devices/:entity_id/command`, `POST /api/v1/smarthub/scenes/:entity_id/activate`, `GET/PUT /api/v1/smarthub/preferences`
- **Jarvis:** `GET /api/v1/jarvis/status`, `POST /api/v1/jarvis/config`, `GET /api/v1/jarvis/models`, `POST /api/v1/jarvis/models/verify`, `GET /api/v1/jarvis/events`, `POST /api/v1/jarvis/events/:id/feedback`, `GET /api/v1/jarvis/baselines`, `POST /api/v1/jarvis/baselines/reset`, `POST /api/v1/jarvis/chat`, `GET /api/v1/jarvis/conversations`, `GET/DELETE /api/v1/jarvis/conversations/:id`, `GET/POST /api/v1/jarvis/remediations`, `POST /api/v1/jarvis/remediations/:id/{approve,reject,rollback}`, `GET /api/v1/jarvis/notifications`, `GET /api/v1/jarvis/audit`
- **Updates:** `GET /api/v1/updates/status`, `POST /api/v1/updates/verify`, `POST /api/v1/updates/:id/rollback`

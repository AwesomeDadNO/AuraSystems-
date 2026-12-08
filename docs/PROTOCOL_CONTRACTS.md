# Aura Protocol Contracts (Canonical Wire Reference)

**Status:** Phase 0 Locked Reference  
**Rule:** Do not duplicate canonical protocol definitions elsewhere. All crates and clients must conform to these contracts.

---

## 1. Device Pairing & Link Contracts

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
    "backup": { "status": "backup_completed", "filename": "..." }
  }
  ```
- **Errors:** `401 Unauthorized` (`{"error": "Invalid or expired pairing code"}`).

### `GET /api/v1/link/info` (`AuraBox/.../AuraCoreClient.kt:579-585`)
- **Response (`200 OK`):** `{"server_name": "...", "version": "1.0.0", "local_only": true, "zero_telemetry": true}`

### `GET /api/v1/link/me`
- **Auth:** `Authorization: Bearer ac_...`
- **Response (`200 OK`):** `{"status": "ok"}`

---

## 2. AuraConnect Hub (`AuraBox/.../AuraCoreClient.kt:364-382`)

- `GET /api/auraconnect/hello` -> `{"status": "ok", "server_name": "...", "local_only": true}`
- `GET /api/auraconnect/snapshot` / `POST /api/auraconnect/snapshot` (profile-scoped state snapshot)
- `POST /api/auraconnect/dispatch` (`202 Accepted` or `200 OK` for envelope dispatch)
- `GET /api/auraconnect/stream?deviceId=...` (`text/event-stream` SSE)

---

## 3. Media & HTTP Range Streaming

- `GET /api/music/search?q=<query>` (`AuraAmp/API.md:30-33`) -> `{"tracks": [...]}`
- `GET /api/library/stream/{track_id}` (`AuraAmp/API.md:37-40`) -> Supports `Range: bytes=start-end` (`206 Partial Content`, `Content-Range`, `Accept-Ranges: bytes`).
- `GET /api/v1/media/{kind}` (`AuraBox/.../CoreMedia.kt:83`) -> `{"items": [...]}`

---

## 4. AuraGuard Cryptographic Formats (`AuraGuard/`)

- **P-256 Pairing Digest (`AuraGuard/pairing_p256.go:82`)**: `SHA-256(TLS_Exporter || PairingOffer || SPKI_DER)` signed with ECDSA P-256.
- **6-Digit SRP (`AuraGuard/codepairing.go:55-174`)**: SRP-6a key exchange -> AEAD `codeCipher` with `codeAAD(challenge, answer)`.
- **Epoch Record Transport (`AuraGuard/session.go:68-93`, `epoch.go:39-143`)**: 12-byte nonce from `uint64` sequence, directional AEAD `Seal`/`Open`, epoch rotation with `prepare` -> `activate` -> `discardPrevious`.

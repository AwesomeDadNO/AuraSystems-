# AuraAmp Next Steps (Physical Android & Google TV Integration Readiness)

**Contract Status:** V1 Frozen (`docs/fixtures/auraamp_v1/01..08_*.json` verified by `aura-sdk` contract tests).  
Do not modify `AuraAmp`, `AuraBox`, or `AuraOS` during AuraServer RC2; use this guide when starting physical client testing.

## 1. Frozen Server Contracts Ready for Physical Testing

- **Discovery & TLS Pinning:** UDP `AURA-DISCOVER|1` on `47132` + `GET /api/v1/link/info` returning `tls.pin` (44-char Base64 SHA-256 SPKI pin).
- **Pairing (600s TTL + Auto-Backup):** `POST /api/v1/link/claim` returns `ac_...` Bearer token + `backup` summary.
- **Certificate Renewal:** `POST /api/auraguard/certificate/renew` returns `application/pkix-cert` DER.
- **Media & Seeking:** `GET /api/music/search?q=...`, `GET /api/v1/media/:kind`, and `GET /api/library/stream/:id` with `Range: bytes=start-end` (`206 Partial Content`).
- **Remote & AuraSync:** `POST /api/v1/remote/state`, `GET /api/v1/remote/devices`, `POST /api/v1/remote/command`, `GET/POST /api/auraconnect/snapshot`, `GET /api/v1/sync`, `POST /api/v1/sync/progress`, and `GET /api/auraconnect/stream` SSE.
- **SmartHub & Jarvis:** `/api/v1/smarthub/*` (including `/api/v1/smarthub/matter/*`) and `/api/v1/jarvis/chat/stream` SSE.

## 2. Physical Android / Google TV Checklist

1. Connect Android phone and Google TV to the same local subnet as AuraServer (or via Tailscale).
2. Pin `tls.pin` from `GET /api/v1/link/info` in `AuraCoreTls.kt` / `AuraSdkBridge.kt`.
3. Pair via 6-digit code or QR in `AuraWeb` -> `Devices` and verify `GET /api/v1/link/me` returns `200 OK`.
4. Verify ExoPlayer / Media3 seeking triggers `206 Partial Content` on `/api/library/stream/:id`.
5. Subscribe to `/api/auraconnect/stream` with `Last-Event-ID` for live `playback.*`, `smarthub.state_changed`, and `jarvis.alert` events.

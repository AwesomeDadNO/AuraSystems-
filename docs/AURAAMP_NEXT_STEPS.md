# AuraAmp Next Steps (RC2 Client Integration Guide)

This document outlines the next integration steps for **AuraAmp** (`AuraAmp Desktop/`, Android, Android Auto, Google TV, iOS/CarPlay) based on the inspected RC2 codebase without modifying `AuraAmp` during AuraServer RC2.

## Existing AuraAmp Modules to Align

- **Core & Pairing:** `AuraCoreService.kt`, `AuraCoreTls.kt`, `DesktopAuraCoreRepository`, `MobileAuraGuard`
- **AuraConnect & Playback:** `AuraConnectManager.kt`, `DesktopAuraPlayGateway.kt`, `AudioPlayerManager`, `AuraMediaService`
- **Platform Targets:** `AndroidAutoSourceLoader.kt`, `AuraTvFocus.kt`, `ios/CarPlay`, `ios/Widget`

## Recommended RC2 Integration Steps

1. **Adopt `aura-sdk` (`crates/aura-sdk/bindings/`):**
   - Replace duplicate SPKI pin computation and pairing JSON builders in `AuraCoreTls.kt` / iOS Swift layers with `AuraSdkBridge.kt` (JNA) and `AuraSdk.swift` (C-ABI).
   - Consume `GET /api/v1/link/info` and `POST /api/v1/link/claim` (now returning `backup` status alongside the `ac_...` Bearer token and 600-second pairing TTL).
2. **Consume Real-Time SmartHub & Jarvis SSE Events:**
   - Subscribe to `GET /api/auraconnect/stream?deviceId=...` with `Last-Event-ID` cursor replay and handle `smarthub.state_changed` and `jarvis.alert` event frames.
   - Add a lightweight SmartHub Quick Controls sheet (scenes & room lights/switches) using `GET /api/v1/smarthub/devices` and `POST /api/v1/smarthub/devices/:entity_id/command` (prompting explicit user confirmation if `is_security_sensitive == true`).
3. **Sync SmartHub Profile Preferences:**
   - Read/write `AuraSnapshot.modules["smarthub_preferences"]` via `GET/POST /api/auraconnect/snapshot` so pinned scenes and favorites follow the active `AuraCoreProfile`.
4. **Surface Jarvis Security Notifications:**
   - Display `GET /api/v1/jarvis/notifications` and link to the AuraServer Security/Jarvis dashboard for remediation approvals.

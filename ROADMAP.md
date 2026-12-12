# Aura Systems — Ecosystem Roadmap

For historical Norwegian V1 notes, see [ROADMAP-V1.md](ROADMAP-V1.md).  
For live subsystem status and verification gates, see [STATUS.md](STATUS.md) and [CHANGELOG.md](CHANGELOG.md).

## Core Foundation (Active — AuraServer Rust RC2)

- **Architecture:** Local-first, zero-telemetry, no-Docker Rust workspace (`aura-core`, `aura-db`, `aura-guard`, `aura-connect`, `aura-sync`, `aura-media`, `aura-backup`, `aura-jarvis`, `aura-smarthub`, `aura-sdk`, `aura-web`).
- **Frozen V1 Contracts:** `AuraServer/docs/PROTOCOL_CONTRACTS.md` and `AuraServer/docs/fixtures/auraamp_v1/` lock HTTP/TLS/pairing/sync/streaming compatibility for `AuraAmp` and `AuraBox`.

## Phase 1 — Core, Remote Control & SmartHub

1. **`AuraServer` RC2 Hardening & Physical Verification:**
   - Complete physical `AuraAmp` & `AuraBox` integration testing against the frozen V1 contracts.
   - Verify physical Matter-over-Thread / Matter-over-Wi-Fi device commissioning via `AuraSmartHub` Direct Matter (`AuraServer/matter/`).
   - Benchmark admin-installed `llama.cpp` + 7–8B GGUF models with Apple Metal acceleration under concurrent media streaming.
2. **`AuraRemote`:**
   - Low-latency D-pad, text input, volume/CEC, and app launch over `AuraConnect` + `AuraGuard` sessions.
3. **`AuraSmartHub` Ecosystem Integration:**
   - Direct Matter 1.x controller + optional Home Assistant REST/WebSocket bridge, room/favorite organization, and cinema lighting/scene triggers during playback.

## Phase 2 — Personal Cloud & Family Sharing (`AuraCore` + `AuraSync`)

1. **`AuraSync` Expansion:**
   - Extend revision-based delta synchronization and deletion tombstones across `AuraMemo` (notes, checklists, calendar, reminders) and cross-device playback queues.
2. **`AuraPhotos` / `AuraDisk` & `AuraBackup`:**
   - Automatic encrypted local-first media backup from mobile/desktop clients (`AURABAK1`) with Jarvis QoS bandwidth throttling during active playback.

## Phase 3 — Social & Shared Client Unification (`aura-sdk`)

1. **`aura-sdk` Adoption:**
   - Embed shared Rust protocol/crypto core via UniFFI / C-ABI into `AuraAmp`, `AuraBox`, and `AuraCompanion` Android/iOS/Desktop clients.
2. **`AuraDiscovery`:**
   - Shared synchronized movie/series matching tied to local TMDB/AuraBox catalogs and AuraMemo scheduling.

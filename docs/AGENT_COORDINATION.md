# Aura Agent Coordination & Verification Standard

## 1. Ownership Map

| Domain | Owner | Scope |
|---|---|---|
| `aura-connect` | **ChatGPT** | Discovery, P2P & server-assisted transport, pairing, active playback sessions, remote control, client compatibility |
| `aura-sync` | **ChatGPT** | Profile-scoped synchronization, revisions, snapshots, delta updates, conflict resolution, tombstones |
| `aura-core`, `aura-media`, `aura-web` | **Antigravity/Gemini** | Server core, media engine, MusicBrainz/TMDB enrichment, Web UI, native OS integration, onboarding/config |
| `aura-guard`, `aura-db` migrations, Security, Integration Tests | **Shared** | Cryptographic identity, trust, enrollment, schema migrations, security policy, contract/integration testing |

## 2. Architecture Boundaries

- `AuraConnect` must support both **server-assisted** (`AuraServer`) and **direct device-to-device** operation.
- `AuraConnect` must NOT depend on Axum, the Web UI, or SQLite-specific types.
- `AuraBackup` (snapshots/recovery) is strictly separated from `AuraSync` (live revision-based delta sync).

## 3. Verification Ladder

Never report a feature as working solely because its endpoint exists or compiles. Every feature must state its exact level:

1. **Implemented** — Code written.
2. **Compiles** — `cargo check --workspace` & `cargo clippy --workspace --all-targets -- -D warnings` pass.
3. **Unit tested** — `cargo test --workspace` unit tests pass.
4. **Contract tested** — Protocol fixtures (P-256, SRP, Range 206, JSON envelopes) pass.
5. **Integration tested** — End-to-end HTTP/TLS/SSE tests against real server instance pass.
6. **Verified on a real client device** — Tested live against `AuraAmp` and `AuraBox`.

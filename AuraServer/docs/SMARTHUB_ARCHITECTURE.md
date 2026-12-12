# AuraSmartHub Architecture

`Home` has been officially renamed to **SmartHub** (`crates/aura-smarthub`) and backed by real Home Assistant REST + WebSocket integration. Zero mock/fake devices are ever returned.

## Core Capabilities

- **Encrypted Credential Storage:** Home Assistant Long-Lived Access Tokens are sealed with `LocalSecretVault` (`AES-256-GCM`, AAD `smarthub-ha-token-v1`) in `smarthub_config.encrypted_token`, zeroized after use, and never returned in API responses or `AuraSync` snapshots.
- **REST & Live WebSocket Sync:**
  - `GET /api/`, `GET /api/config`, `GET /api/states`, `POST /api/services/<domain>/<service>` over `hyper`.
  - Real-time `/api/websocket` (`tokio-tungstenite`) subscribing to `state_changed` events, updating SQLite `smarthub_entities`, and publishing `smarthub.state_changed` on `EventBus` SSE.
- **Normalized Model:** Normalizes HA domains into `light`, `switch`, `plug`, `climate`, `cover`, `lock`, `fan`, `media_player`, `scene`, `automation`, `alarm_control_panel`, `temperature_sensor`, `humidity_sensor`, `motion_sensor`, `contact_sensor`, and `energy_sensor`.
- **AuraGuard Authorization:** Locks, alarm control panels, and entry/garage covers require `Admin` role + `confirm_sensitive: true`; `actor == "jarvis"` is permanently blocked.
- **Profile Preferences (`AuraSync`):** Per-profile favorites, pinned scenes, room ordering, and hidden entities sync under `AuraSnapshot.modules["smarthub_preferences"]` without exposing HA URLs or tokens.

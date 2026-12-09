# AuraServer RC2 Verification Report (Acceptance Corrections)

## 1. Automated Rust Quality Gates

- `cargo fmt --all -- --check`: Passed (0 diffs)
- `cargo check --workspace --all-targets`: Passed
- `cargo clippy --workspace --all-targets -- -D warnings`: Passed (`No issues found` across all 11 crates)
- `cargo test --workspace`: **37 passed across 24 suites** (including DB V6 migration, Jarvis streaming/cancellation/AI-vs-fallback/anti-poisoning/sandbox, SmartHub HA+Direct Matter setup code & mDNS Thread Border Router parser, `aura-sdk` frozen `AuraAmp` V1 golden fixtures, and `aura-web` integration suites)
- `cargo build --workspace --release`: Passed (`target/release/aura-core`)
- Swift C-ABI FFI Smoke Test (`/usr/bin/swiftc` + `libaura_sdk.dylib`): Passed (`SWIFT_AURA_SDK_FFI_OK version=1`)
- macOS `launchd` Plist Lint (`/usr/bin/plutil -lint`): Passed (`OK`)

## 2. Live Isolated HTTPS & Virtual-Device Verification

- **Jarvis Onboarding & Honest Status:** Confirmed default `Monitor` autonomy mode and `not_configured` status when no model is loaded (never green/`ready` without an active model). Confirmed `GET /api/v1/jarvis/wizard/status` detects Apple Silicon Metal and recommends `qwen2.5-7b-q4_k_m` (4.68 GB) for 16 GB RAM, and rejects unapproved runtime install (`403 Forbidden`).
- **Concurrent Media Range Streaming + Jarvis SSE Inference:** Executed parallel `Range: bytes=0-63` (`206 Partial Content`) audio streaming concurrently while streaming `POST /api/v1/jarvis/chat/stream` SSE tokens from a simulated local `127.0.0.1` OpenAI-compatible SSE server.
- **Direct Matter Controller (Zero Home Assistant):**
  - Live mDNS scan discovered **18** local mDNS records and **1** Thread Border Router (`_meshcop._udp`).
  - Commissioned a real `matter.js` `ServerNode` virtual dimmable light (`matter/test/virtual-matter-device.mjs`, pairing code `34970112332`) over PASE/CASE (`200 OK`), toggled ON with `brightness: 75` (`new_state: "on"`), opened a 180s Multi-Admin window (`manual_code` + `qr_code`), and removed the node (`DELETE /api/v1/smarthub/matter/nodes/1`).
- **Restart Persistence:** Confirmed login, paired devices, and Jarvis conversation history persisted across `aura-core` restart on the same temporary `AURA_DATA_DIR`.

## 3. Pending Physical Hardware / Explicit User Approval

- **Local GGUF Model & `llama.cpp` Runtime Download:** Deliberately not auto-installed/auto-downloaded during development (`brew install llama.cpp` + `Qwen2.5-7B-Instruct-Q4_K_M.gguf` 4.68 GB require explicit user approval in the new AuraWeb Jarvis Model Wizard).
- **Physical Matter Devices & Physical Android / Google TV Clients:** Real physical Matter bulbs/plugs/locks and physical `AuraAmp` / `AuraBox` hardware testing are pending outside this server workspace.

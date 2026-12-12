# Aura SDK (`crates/aura-sdk`)

`aura-sdk` is a server-independent shared client foundation (`rlib`, `staticlib`, `cdylib`) containing **zero** server dependencies (`aura-db`, `aura-web`, `axum`, `aura-media`, `aura-backup`).

## Capabilities

- **Protocol & Negotiation (`protocol.rs`):** `SDK_PROTOCOL_VERSION = 1`, `negotiate_server_info`, canonical structs for Pairing, `Envelope`, `AuraSnapshot`, Remote Playback, SmartHub, and Jarvis.
- **Cryptography (`crypto.rs`):** P-256 ECDSA keypair generation (`ring`), SPKI DER encoding, 44-character Base64 SHA-256 SPKI pin calculation matching `AuraCoreTls.kt`, and signature verification.
- **Session & SSE (`session.rs`):** `ClientConnectionState`, `ReconnectBackoff`, and `parse_sse_frame`.
- **Request Builders (`client.rs`):** `AuraSdkClient` produces ready-to-execute `HttpRequestDescriptor` values for mobile/desktop HTTP stacks (`OkHttp`, `URLSession`, `hyper`).

## Native Bindings & Verified Toolchains

- **C-ABI Header:** `crates/aura-sdk/bindings/aura_sdk.h` (`aura_sdk_version`, `aura_sdk_generate_device_identity_json`, `aura_sdk_compute_spki_pin`, `aura_sdk_build_claim_request_json`, `aura_sdk_parse_sse_frame_json`, `aura_sdk_free_string`).
- **Swift Binding (Verified Live):** `crates/aura-sdk/bindings/swift/AuraSdk.swift` + `smoke_test.swift`, compiled and executed with `/usr/bin/swiftc` against `libaura_sdk.dylib`.
- **Kotlin / Android JNA Bridge:** `crates/aura-sdk/bindings/kotlin/AuraSdkBridge.kt` (ready for Gradle/JNA integration; `uniffi-bindgen`, `cargo-ndk`, and `kotlinc` are not installed on this build host).

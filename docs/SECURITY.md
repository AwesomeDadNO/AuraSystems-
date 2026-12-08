# AuraServer Security Architecture

## Authentication & Secret Storage

- **Zero Hardcoded Credentials:** Initial setup requires interactive onboarding (`POST /api/setup/complete`). Remote headless onboarding requires a one-time console bootstrap token.
- **Password Hashing:** Argon2id with per-user cryptographic salt (`aura-db`).
- **Token Hashing:** Session cookies (`aura_session`, `HttpOnly`, `SameSite=Lax`, `Secure`) and paired device tokens (`ac_...`) are stored only as SHA-256 digests in SQLite and compared in constant time.
- **LocalSecretVault:** Derives purpose-scoped subkeys via HKDF-SHA256 from a 256-bit master key stored in macOS Keychain (or `0600` `master.key` inside a `0700` directory) and seals secrets (device P-256 shared keys, Home Assistant access tokens) with AES-256-GCM.

## Transport & Device Identity (`AuraGuard`)

- **Persistent Server Identity:** Generates and persists an ECDSA P-256 Root CA and server TLS leaf certificate with SANs for localhost, LAN IP, and Tailscale IP/MagicDNS, exposing a 44-character Base64 SHA-256 SPKI pin (`GET /api/v1/link/info`).
- **Device Pairing:** Strict 600-second single-use pairing codes with atomic SQLite `BEGIN IMMEDIATE` claim, rate-limiting, device-hijack conflict rejection, and automatic post-pairing encrypted `.aurabak` backup.
- **Client Certificates:** `POST /api/auraguard/certificate/renew` issues real CA-signed X.509 v3 client certificates verified via `rustls-webpki`, checking device revocation and incrementing key epochs.

## Authorization & Web Defenses

- **RBAC & Profile Isolation:** `Admin`, `User`, and `TrustedDevice` roles; non-admin principals are restricted to their own `profile_id` across `AuraSync`, `Jarvis` conversations, and `SmartHub` preferences.
- **Physical Security Controls:** SmartHub locks, alarm control panels, and entry doors/garages require `Admin` role plus explicit `confirm_sensitive: true`. Jarvis is hard-prohibited from actuating physical security devices.
- **CSRF & CORS:** Cookie-authenticated state mutations enforce same-origin `Origin`/`Referer` checks; CORS explicitly permits only local loopback, RFC1918 LAN, `.local`, and `.ts.net` origins.

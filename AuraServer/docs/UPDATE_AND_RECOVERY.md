# Secure Update & Recovery Architecture

AuraServer RC2 enforces cryptographic verification and automatic recovery points before staging any system update.

## Verification Pipeline (`POST /api/v1/updates/verify`)

1. **Ed25519 Manifest Signature:** Verifies the manifest payload with `ring::signature::ED25519` using the canonical Aura domain separator `"AuraStore manifest v1\x00"` (matching `AuraGuard/guard.go:72-85`).
2. **Platform & Architecture Check:** Rejects manifests targeting a different OS or CPU architecture.
3. **Anti-Downgrade Check:** Rejects semantic versions older than `CARGO_PKG_VERSION`.
4. **Artifact Digest Check:** Streams the package binary through SHA-256 and compares against `manifest.artifact_sha256`.
5. **Pre-Update Recovery Point:** Automatically creates an encrypted `AURABAK1` `.aurabak` SQLite snapshot before recording `verified_staged` in `system_update_records`.

## Rollback

- Administrators can trigger `POST /api/v1/updates/:id/rollback` and restore the pre-update `.aurabak` snapshot via `POST /api/backup/restore`.
- No silent or automatic cloud downloads are ever performed.

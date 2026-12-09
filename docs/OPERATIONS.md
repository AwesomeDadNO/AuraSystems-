# AuraServer Operations Runbook

## Health & Readiness

- **Unauthenticated Liveness Probe:** `GET /healthz` returns `200 OK` with `{"liveness": "ok", "readiness": "ready"}` and zero sensitive paths.
- **Authenticated Subsystem Health:** `GET /api/health` returns DB schema version, media library availability, `AuraConnect` sessions, `AuraGuard` TLS/Jarvis state, `SmartHub` connection state, and `Backup` snapshot counts.

## Backups & Restore

- Encrypted `.aurabak` snapshots (`AURABAK1`: Gzip + AES-256-GCM with manifest AAD) are created automatically after device pairing, before source-patch/remediation execution, before staged updates, and on manual trigger (`POST /api/backup`).
- Use `POST /api/backup/preview` to verify integrity before calling `POST /api/backup/restore`. Revoked devices remain revoked across restores.

## Device Revocation & Certificate Renewal

- Revoke compromised devices via `POST /api/connect/devices/:id/revoke` (or `DELETE /api/v1/link/me` from the device itself).
- Devices renew CA-signed X.509 certificates via `POST /api/auraguard/certificate/renew`.

## Changelog, Status & CI Gate

- Production changes under `AuraServer/` require updating `../CHANGELOG.md` (and `CHANGELOG.md` in `AuraServer/`) plus `../STATUS.md` before pushing.
- Validate locally before pushing with `../scripts/verify-changelog.sh --base main` and full Rust checks (`cargo fmt --all -- --check`, `cargo check --workspace --all-targets`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace`).
- Pull requests are gated by `.github/workflows/changelog-and-ci.yml`.

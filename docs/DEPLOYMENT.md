# AuraServer Deployment Guide (Native, Zero-Docker)

AuraServer runs directly as a native single binary (`aura-core`) on macOS, Linux, and Windows without Docker or Docker Compose.

## Environment Variables

- `AURA_BIND_ADDR`: Listen address and port (default `0.0.0.0:8443`).
- `AURA_DATA_DIR`: Persistent data directory for `aura.db`, `keys/`, `backups/`, and `media/`.
- `AURA_DB_PATH`: Optional explicit SQLite path.
- `AURA_MEDIA_DIR`: Optional default media root.
- `AURA_DISABLE_KEYCHAIN`: Set `1` to use `0600` protected `master.key` instead of macOS Keychain (useful in headless/CI environments).

## Packaging & Service Templates (`packaging/`)

- **macOS (`launchd`):** `packaging/macos/com.aurasystems.auraserver.plist` (validated with `plutil -lint`).
- **Linux (`systemd`):** `packaging/linux/auraserver.service` (`NoNewPrivileges=true`, `ProtectSystem=strict`).
- **Windows Service:** `packaging/windows/install-auraserver-service.ps1`.
- **Release Archive:** Run `./packaging/scripts/package-release.sh` to build `--release`, stage `bin/aura-core`, `packaging/`, `docs/`, and generate `SHA256SUMS.txt` under `dist/`.

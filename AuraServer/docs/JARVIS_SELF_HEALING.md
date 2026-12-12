# AuraJarvis Autonomy Modes & 13-Step Self-Healing Pipeline

## Autonomy Modes

| Mode | Automatic Execution | Admin Approval Required |
|------|---------------------|-------------------------|
| `monitor` | None (observe & explain only) | All actions |
| `guardian` | `Low` risk (`expire_stale_sessions`, `tighten_rate_limit_window`, `trigger_encrypted_backup`, `quarantine_repeated_failed_ip`, `refresh_health_checks`) | `Medium` and `High` risk |
| `adaptive_guardian` | `Low` + `Medium` (`rotate_pairing_code`, `suspend_suspicious_session`) when `baseline_confidence >= 0.75` | `High` risk (`revoke_trusted_device`, `rotate_server_tls_certificate`, `restart_subsystem`) |
| `advanced` | `Low` + `Medium` (`confidence >= 0.70`), plus 13-step isolated source-patch validation | `High` risk & all verified source patches |

## 13-Step Isolated Self-Healing Pipeline (`self_healing.rs`)

1. Create structured diagnosis from security/health event.
2. Verify local Rust workspace (`Cargo.toml` present; binary-only deployments report unavailability).
3. Create mandatory encrypted `.aurabak` recovery backup via `BackupManager`.
4. Copy workspace into isolated `/tmp/aura-jarvis-sandbox-<id>` (never mutating live source directly).
5. Apply bounded patch inside sandbox (rejecting path traversal, `aura-guard` trust-anchor edits, `unsafe`, or shell injection).
6. Run `cargo check` inside sandbox.
7. Run `cargo test` inside sandbox.
8. Complete security diff & invariant scan.
9. Persist `SelfHealingValidationReport` into `jarvis_remediations`.
10. Transition to `pending_approval` and notify administrator.
11. Upon `POST /api/v1/jarvis/remediations/:id/approve`, apply verified remediation under recovery point.
12. Run post-apply integrity check (`db.integrity_check()`).
13. Support explicit rollback (`POST /api/v1/jarvis/remediations/:id/rollback`) recorded in `jarvis_audit_log`.

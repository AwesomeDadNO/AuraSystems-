# AuraJarvis Security Model

## 1. Local-Only Inference Enforcement

`validate_local_inference_url` strictly permits only `localhost`, `127.0.0.1`, `[::1]`, RFC1918 private LAN IPs, `.local`, and `.ts.net` addresses. Cloud AI APIs (`api.openai.com`, `api.anthropic.com`, etc.) are rejected with `JarvisError::PolicyDenied`.

## 2. Prompt-Injection Defenses

- External/untrusted strings (device names, entity names, filenames, user queries) are sanitized via `sanitize_untrusted_text` (control-char stripping and override-phrase neutralization) and wrapped in `<untrusted_data>...</untrusted_data>` delimiters before entering any prompt context.
- LLM text output can never execute arbitrary shell commands; only typed `RemediationActionType` variants checked by deterministic Rust policy gates can be proposed.

## 3. Anti-Poisoning Baseline Protection

- Events with `anomaly_score >= 0.70` (or when `baseline_frozen` is enabled) are **excluded from updating normal baseline statistics**.
- Repeated anomalies cannot gradually shift the household baseline into treating an ongoing attack as normal.
- Administrators can inspect baselines, mark specific events as `false_positive`, or reset all baselines.

## 4. Hard Safety Prohibitions

Regardless of autonomy mode or prompt input, `enforce_action_safety_gate` permanently blocks:
- `unlock_smarthub_door` (unlocking physical doors or opening entry covers)
- `disarm_smarthub_alarm` (disarming physical security alarms)
- `delete_media_library_files` (deleting user media files)

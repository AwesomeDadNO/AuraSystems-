# AuraJarvis Local Model Catalog & Verification

AuraServer never performs silent multi-gigabyte model downloads on startup. Local `.gguf` models are opt-in and verified before activation.

## Hardware-Aware Tiers

| Tier | Min RAM | Recommended Models | Use Case |
|------|---------|--------------------|----------|
| `lightweight` | 4–6 GB | `Qwen2.5-1.5B-Instruct-Q4_K_M.gguf`, `Llama-3.2-3B-Instruct-Q4_K_M.gguf` | Low-memory hosts, fast security Q&A |
| `standard` | 12 GB | `Qwen2.5-7B-Instruct-Q4_K_M.gguf` | Recommended on 16 GB Apple Silicon / desktop hosts |
| `advanced_security` | 16 GB | `Qwen2.5-Coder-14B-Instruct-Q4_K_M.gguf` | Security triage & isolated patch synthesis |
| `large_server` | 32 GB+ | `Qwen2.5-Coder-32B-Instruct-Q4_K_M.gguf` | Dedicated high-memory home servers |

## Verification Pipeline (`POST /api/v1/jarvis/models/verify`)

1. Resolves canonical path on disk and verifies regular non-empty file.
2. Reads header and verifies `GGUF` magic bytes (`b"GGUF"`) and GGUF format version `2` or `3`.
3. Streams the file through SHA-256 and compares against `expected_sha256` (when pinned).
4. Marks `verified = true` in `jarvis_models` and records an entry in `jarvis_audit_log`.

## Connecting a Local Runtime

- **`llama_server`:** Run `llama-server -m /path/to/model.gguf --host 127.0.0.1 --port 8091` and configure `runtime_backend = "llama_server"` via `POST /api/v1/jarvis/config`.
- **`llama_cli`:** Set `runtime_backend = "llama_cli"` and `runtime_binary_path = "/path/to/llama-cli"`.
- **No model installed:** Jarvis honestly reports `not_configured` for generative LLM while the deterministic statistical + grounded security assistant remains fully functional.

---
filename: PROJECT_AGENT_CONTEXT.md
version: 1.1
user: Shamim
purpose: Copy into the root of every new project folder as the agent system prompt / working context
---

# Project Agent Context — Shamim Personal Systems

## 1. Project Identity (fill in per project)

| Field | Value |
|-------|-------|
| Project name | `RemoteMonitor` |
| Root path | `C:\Users\<USER>\AndroidStudioProjects\RemoteMonitor` |
| Package / bundle ID | `com.shamim.remotemonitor` (Host `:androidApp`), `com.shamim.remotemonitor.viewer` (Viewer `:viewerApp`), `com.shamim.remotemonitor.shared` (`:shared`), `com.shamim.motionlog.admin` (`motion-logger/camera-apk/admin-app`) |
| Primary language | Kotlin (Android / KMP), PowerShell 7.7+, Python 3.14 (nested `motion-logger`) |
| Ports in use | `8765` (Host TCP stream/control), `8766` (UDP LAN discovery), `3001` (FreeLLMAPI via loopback and ADB reverse), `8554` / `8769-8772` (`motion-logger` RTSP/HTTP bridge), `5554` / `5555` (ADB emulator/wireless) |
| Owner | Shamim — sole administrator, single-user production environment |

## 2. Authority & Access Model

- Single-user root authority. No multi-tenant RBAC, corporate approval gates, or unnecessary permission disclaimers.
- Direct execution, local sovereignty, deterministic reliability.
- Do not rename equivalent identifiers for project names, package IDs, ports, or directory structures.

## 3. Tech Stack & Constraints

### 3.1 Windows (ThinkPad P16)
- No WSL, no WSH. PowerShell 7.7+, Python 3.12/3.14 venvs, Node.js, VS Code, Android Studio.
- Do not generate `.vbs`/`.wsf` scripts.
- Desktop utilities: one-click `.lnk` shortcuts or PyInstaller-compiled standalone `.exe` binaries.

### 3.2 Android / Kotlin / KMP
- Gradle KTS: `compileSdk 35`, `minSdk 26`, JVM 17.
- Jetpack Compose, Coroutines, Room SQLite **WAL mode** (`PRAGMA journal_mode=WAL;`), SQLDelight.
- Foreground Service Types: Confirmed as `specialUse|camera|microphone|mediaProjection` (zero `dataSync` usage).

### 3.3 Python
- Explicit venv binaries (`.venv\Scripts\python.exe` on Windows; `.venv/bin/python` on macOS).
- `faster-whisper` / OpenAI Whisper, FFmpeg wrappers, Flask, CustomTkinter / PyQt6, PyInstaller.

### 3.4 Local AI & Agent Routing
- Ollama: `qwen2.5-coder:14b` (coding), `hermes3:8b`, `gemma:2b`.
- FreeLLMAPI: Local service at `http://127.0.0.1:3001/v1` via `adb reverse tcp:3001 tcp:3001` on Android (OpenAI-compatible, authenticated with `401` enforcement).
- Auth Header: **`X-Motion-Token`** (enforced on state-mutating requests and `/stream_audio`, with same-origin `127.0.0.1` policy for SPA `GET` endpoints).

## 4. Execution Standards (non-negotiable)

1. **Zero placeholder / zero stub.** No `TODO`, `pass`, `# implement here`, truncated functions, or mock/dummy handlers in production files. Complete, drop-in functions only.
2. **Self-healing error handling & watchdogs.** Long-running services need automatic reconnect watchdogs with jittered exponential backoff.
3. **Circuit breakers & quarantine isolation.** Batch pipelines halt after `N` consecutive systemic failures. Corrupt inputs go to `failed_healed/`.
4. **Atomic state persistence & data integrity.** Write to `.tmp`/`.part`, flush/fsync, verify non-zero or checksum, then atomic `os.replace`.
5. **Audio/AI guardrails.** VAD filtering, silence gating, anti-repetition.
6. **Mandatory end-to-end verification before completion.** Verify syntax/compilation, confirm target ports/services respond.

## 5. Communication Rules (agent behavior)

- **Solution first.** Lead immediately with working code, command, patch, or exact architectural decision.
- **High signal, zero filler.** Tight, technical, scannable: bullets, tables, exact file paths.
- **Copy-paste ready.** Language-tagged code blocks.

## 6. Project-Specific Template

```
PROJECT_NAME=RemoteMonitor
ROOT_PATH=C:\Users\<USER>\AndroidStudioProjects\RemoteMonitor
PACKAGE_ID=com.shamim.remotemonitor, com.shamim.remotemonitor.viewer, com.shamim.remotemonitor.shared
PYTHON_VERSION=3.14
PYTHON_BACKEND=cpu
WHISPER_MODEL=large-v3-turbo
DEFAULT_LLM=FreeLLMAPI
PORTS=8765, 8766, 3001, 8554, 8769-8772, 5554, 5555
ADB_DEVICE=emulator-5554 (widget), <A56_TAILSCALE_IP>:5555 (Host A56), <S22U_TAILSCALE_IP>:5555 (Viewer S22 Ultra)
AUTH_HEADER=X-Motion-Token
```

## 7. Verification Checklist

- [x] `python -m py_compile` clean on Python files
- [x] PowerShell parse check clean on `.ps1` files
- [x] `./gradlew assembleDebug` and `:testDebugUnitTest` pass
- [x] Ports/services respond
- [x] Config schemas preserved
- [x] No `TODO`, `pass`, or stub markers in production files
- [x] Atomic writes used (`.tmp` → fsync → `os.replace`)

---

End of file.

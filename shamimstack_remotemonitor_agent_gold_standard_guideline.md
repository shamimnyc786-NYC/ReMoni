# ShamimStack & RemoteMonitor — Gold-Standard Agent Guideline

Operational standards, backup architecture, security rules, and runtime guardrails for human operators and autonomous coding/operations agents working across **ShamimStack** and **RemoteMonitor**.

---

## 1. Core Agent Mandates (Non-Negotiable)

All agents operating on this machine or workspace must follow these baseline engineering rules:

1. **PowerShell 7+ (`pwsh.exe`) Only:** Always target `#requires -Version 7.0` and `pwsh.exe`. Never use Windows Script Host (`.vbs`/`.js` WSH) or legacy Windows PowerShell assumptions when `pwsh.exe` is available.
2. **Strict Mode & Explicit Error Handling:** Use `Set-StrictMode -Version Latest`, explicit error handling (`$ErrorActionPreference`), and `$PSNativeCommandUseErrorActionPreference = $false` when inspecting native CLI exit codes (`$LASTEXITCODE`) deliberately.
3. **UTF-8 Without BOM:** Write text, JSON, JSONL, Markdown, and script files using UTF-8 without BOM (`[System.Text.UTF8Encoding]::new($false)`).
4. **AST Syntax Verification:** Validate generated or modified PowerShell scripts with `[System.Management.Automation.Language.Parser]::ParseFile(...)` and confirm zero parser errors before executing or deploying them.
5. **Safe Backups Before Mutation:** Back up existing scripts or configuration artifacts with a timestamp (`yyyyMMdd-HHmmss`) under `D:\SystemOptBackups` before overwriting them.
6. **Secret Redaction & Zero Plaintext Leaks:** Never write raw API keys, OAuth client secrets, tokens, passwords, or encryption keys into mirrored backup directories, logs, commits, or prompts.

---

## 2. System Topology, Ports & Paths

### Key Local Directories & Paths

| Purpose | Path | Notes |
| :--- | :--- | :--- |
| User Tools & Scripts | `$env:USERPROFILE\Tools` | Houses `Upgrade-ShamimStack-Improvements-And-Backups.ps1` and `Invoke-Rclone20MinBackup.ps1` |
| System Optimization Backups | `D:\SystemOptBackups` | Timestamped `.bak` copies and backup artifacts (excludes `*.raw`, `*.vhdx`; handles `adb-keys` separately) |
| Local Rclone Staging Mirror | `D:\Backups\RcloneMirror` | Staged files (`Configs`, `ReMoniTools`) prior to remote sync |
| Telemetry & Backup Logs | `E:\Telemetry\JarvisLogs` | `rclone_20min_sync.log`, `rclone_20min_status.json`, `rclone_20min_history.jsonl` |
| Stack Policy & Router Config | `$env:USERPROFILE\.shamimstack` | `email_policy.json`, `jarvis_hybrid_router.json` |
| Stack Runtime & HUD | `$env:USERPROFILE\ShamimStack` | `hud_engine.py`, `stack_runtime.py` |
| Hermes Local State | `$env:USERPROFILE\AppData\Local\hermes` | `config.yaml`, `SOUL.md` |
| ReMoni Workspace & Logs | `E:\Workspaces\ReMoni` / `E:\Workspaces\ReMoni\logs` | Digest watchdog, transcript summary mailer, optimization docs, and runtime logs |

### Service Port Contract (`127.0.0.1`)

Agents verifying local service health should check these expected port states:

| Service | Port | Expected State |
| :--- | :--- | :--- |
| JARVIS HUD | `8771` | Listening (`True`) |
| FreeLLMAPI | `3001` | Listening (`True`) |
| Ollama Vulkan | `11434` | Listening (`True`) |
| ChatGPT Relay | `8773` | Listening (`True`) |
| Retired Port| Closed / Not Listening (`False`)

---

## 3. Email Policy & Recipient Guardrails

Outbound or policy-governed email workflows must enforce a strict owner-only allowlist:

- **User Environment Variable:** `SHAMIMSTACK_ALLOWED_EMAIL` set in the `User` scope and current session (`$env:SHAMIMSTACK_ALLOWED_EMAIL`).
- **Policy File:** `$env:USERPROFILE\.shamimstack\email_policy.json` structured with:
  - `updated_at` (ISO 8601 timestamp with offset)
  - `allowed_recipients` (array containing the permitted owner address, e.g., `Shamimnyc786@gmail.com`)
  - `allow_external_recipients` (`false`)
  - `enforcement` (`strict-owner-only`)

Agents must **never** widen `allowed_recipients` or flip `allow_external_recipients` to `true` unless explicitly instructed by the system owner.

---

## 4. 20-Minute Rclone Backup & Redaction Pipeline

The backup pipeline (`Invoke-Rclone20MinBackup.ps1`, scheduled via `ShamimStack-Rclone-20Min-Backup`) follows a deterministic lifecycle:

### Concurrency & Locking
- Acquires a system-wide mutex (`Global\ShamimStack-Rclone-20Min-Backup`).
- If another instance holds the mutex, exits cleanly with `[SKIP]` rather than colliding on logs, staging folders, or remote syncs.
- Always releases and disposes the mutex in a `finally` block.

### Secret Redaction Rules (`Write-RedactedCopy`)
Before staging sensitive config or script files into `D:\Backups\RcloneMirror`, content is scrubbed for:
- Key/value assignments matching `API_KEY`, `SECRET`, `TOKEN`, `PASSWORD`, `ENCRYPTION_KEY`, `REFRESH_TOKEN`, or `ACCESS_TOKEN` (replaced with `<REDACTED>`)
- Google OAuth client secrets (`GOCSPX-...` $\rightarrow$ `<REDACTED_GOCSPX>`)
- Secret keys (`sk-...` $\rightarrow$ `<REDACTED_SK>`)
- Google API keys (`AIza...` $\rightarrow$ `<REDACTED_GOOGLE_KEY>`)
- AI Studio keys (`AQ....` $\rightarrow$ `<REDACTED_AI_STUDIO_KEY>`)
- FreeLLMAPI keys (`freellmapi-...` $\rightarrow$ `<REDACTED_FREELLMAPI_KEY>`)

Agents adding new files to `$configSources` or `$remoniSources` must pass them through `Write-RedactedCopy` so unredacted credentials are never staged for cloud upload.

### Retention Pruning
- When `$KeepDays -gt 0`, files with `LastWriteTime` older than `(Get-Date).AddDays(-$KeepDays)` under `D:\SystemOptBackups` and `$MirrorDir` are pruned.
- **Protected Exclusions:** Pruning must never delete files under `\adb-keys\` or files named `.smtp_cred.xml`.

### Remote Sync Targets & Exclusions
- `Configs` $\rightarrow$ `$RemoteRoot/Configs`
- `ReMoniTools` $\rightarrow$ `$RemoteRoot/ReMoniTools`
- `DriveD_Backups` $\rightarrow$ `$RemoteRoot/DriveD_Backups` with `--exclude adb-keys/**`, `--exclude *.raw`, `--exclude *.vhdx`
- `AdbKeys` (when `D:\SystemOptBackups\adb-keys` exists) $\rightarrow$ `gdrive:ShamimStack-Backups/adb-keys` (`copy` operation)

### Telemetry & Status Artifacts
Every run updates:
- `E:\Telemetry\JarvisLogs\rclone_20min_sync.log` (rclone transfer log)
- `E:\Telemetry\JarvisLogs\rclone_20min_status.json` (latest run summary: UTC timestamp, `ok`, `elapsed_sec`, `staged_files`, `keep_days`, `jobs`, or `error`)
- `E:\Telemetry\JarvisLogs\rclone_20min_history.jsonl` (append-only JSON Lines history)

---

## 5. RemoteMonitor Project Context

When working inside the **RemoteMonitor** repository alongside ShamimStack tooling:

- **`:shared` (`com.shamim.remotemonitor.shared`):** Wire protocol, AES-256-GCM session crypto (`SEC_V1`), SQLCipher + SQLDelight WAL database (`FamilyDatabase`), Tink preference encryption (`SecurePrefsCipher`), atomic file/quarantine operations (`AtomicFileOps`), ByteTrack, presence fusion, adaptive room memory, and ROVER transcript ensemble.
- **`:androidApp` (`com.shamim.remotemonitor`):** Host device app streaming camera/screen/16 kHz PCM audio over TCP `8765` (UDP discovery `8766`), on-device ML Kit / ONNX face analysis, SHA-256-verified 60s WAV segments, and per-IP failed-auth lockout.
- **`:viewerApp` (`com.shamim.remotemonitor.viewer`):** Viewer device app over LAN/Tailscale with Silero VAD, speaker diarization, multi-provider transcription (`Gemini`, `FreeLLMAPI`, `HuggingFace`, `NVIDIA`, `Muse`) with circuit breakers, archive/family sync, and `ViewerWatchdogService`.
- **`tools/` & `motion-logger/`:** PowerShell 7+ automation (`tools/widget/`, `tools/debug/`) and Python camera bridge (`camera_bridge.py` with `.python-version`, `requirements.txt`, and `.venv`).
- **Build & Test Baseline:** Gradle KTS, JVM 17, `minSdk 26`. Never commit plaintext secrets (`local.properties`, `transcribe-settings.json` remain gitignored).

---

## 6. Agent Verification Checklist

Before finishing any infrastructure, backup, or policy change:

1. Confirm PowerShell AST parse errors count is `0`.
2. Verify `SHAMIMSTACK_ALLOWED_EMAIL` and `$env:USERPROFILE\.shamimstack\email_policy.json` match the intended owner-only policy.
3. Run a dry-run (`-DryRun`) or targeted sync (`-SkipSync` when only validating upgrade/wiring) and inspect `rclone_20min_status.json`.
4. Scan `$MirrorDir` for unredacted secret patterns (`GOCSPX-`, `AIza`, `AQ.`, `freellmapi-`) and confirm `0` matches.
5. Verify expected TCP ports (`8771`, `3001`, `11434`, `8773` open.

RemoteMonitor & ShamimStack
## Gold-Standard Engineering, Security, and Operations Standard

**Status:** Normative
**Scope:** RemoteMonitor Android/Kotlin Multiplatform and adjacent ShamimStack operations
**Audience:** Human operators, developers, reviewers, and autonomous agents
**Baseline:** Gradle Kotlin DSL, JVM 17, Android `minSdk 26`, PowerShell 7+

This document is the single operating standard for building, testing, securing, backing up, and operating RemoteMonitor alongside ShamimStack. Where a local repository or system policy is stricter, the stricter rule applies.

## 1. Mission and operating principles

RemoteMonitor is a consent-based, local-first remote audio/video monitoring and family-memory platform. It combines live media transport, forensic archiving, biometric and presence analysis, synchronized family records, and multi-provider transcription.

All work must uphold these principles:

1. **Consent and privacy first.** Capture, analysis, retention, sharing, and remote access require explicit authorization. Do not add covert capture, stealth persistence, or undisclosed biometric processing.
2. **Least privilege.** Request only the Android permissions, network reachability, filesystem access, credentials, and model-provider access required for the current feature.
3. **Local first, cloud by policy.** Prefer on-device or local services; route data to external providers only when configured, necessary, and permitted.
4. **Fail closed.** Authentication, pairing, authorization, certificate validation, redaction, and backup protection must fail closed. A provider outage must never weaken access controls.
5. **Evidence over assumption.** Verify files, ports, processes, test results, and service health before reporting them.
6. **Reversible change.** Back up before mutation, make changes atomic, preserve rollback paths, and record material operational changes.

## 2. Product architecture

### 2.1 Shared module — `:shared`

Package: `com.shamim.remotemonitor.shared`

Responsibilities include:

- Versioned wire protocol and AES-256-GCM session encryption (`SEC_V1`), with authenticated metadata and explicit nonce handling.
- SQLCipher + SQLDelight WAL persistence through `FamilyDatabase`.
- Android Keystore/Tink preference protection through `SecurePrefsCipher`.
- Atomic writes, quarantine, integrity checks, and recovery through `AtomicFileOps`.
- ByteTrack tracking, presence fusion, adaptive room memory, and ROVER transcript ensembling.

Shared code must remain platform-neutral where practical. Protocol, database, and crypto changes require compatibility notes, migration tests, and rollback consideration.

### 2.2 Host application — `:androidApp`

Package: `com.shamim.remotemonitor`

The Host device (for example, a Galaxy A56) may:

- Stream H.264/JPEG video, screen capture, and 16 kHz PCM audio over authenticated TCP `8765`.
- Offer LAN discovery over UDP `8766` only when discovery is enabled and authorized.
- Run on-device ML Kit/ONNX face analysis with clear consent and retention controls.
- Record SHA-256-verifiable 60-second forensic WAV segments.
- Enforce per-IP failed-authentication lockout and rate limiting.

The Host must expose capture state to the user, stop cleanly, avoid background capture outside an authorized session, and never treat discovery as authentication.

### 2.3 Viewer application — `:viewerApp`

Package: `com.shamim.remotemonitor.viewer`

The Viewer device (for example, a Galaxy S22 Ultra) may:

- Connect over the local network or an authorized Tailscale route.
- Decode live video/audio and apply Silero VAD, speaker diarization, and transcription.
- Use configured providers including Gemini, FreeLLMAPI, HuggingFace, NVIDIA, and Muse.
- Synchronize the forensic archive and family database with integrity and conflict handling.
- Run `ViewerWatchdogService` for health monitoring and recoverable supervision.

Provider calls must be policy-controlled, redacted where necessary, observable, bounded by timeouts, and isolated by per-provider circuit breakers. Raw media must not be sent to a provider unless the configured data policy explicitly permits it.

### 2.4 Tooling and companion bridge

- `tools/`: PowerShell 7+ utilities for the persistent `emulator-5554` desktop widget (`tools/widget/`) and one-shot diagnostics (`tools/debug/`).
- `motion-logger/`: local Python/web camera bridge (`camera_bridge.py`) with a pinned `.python-version`, `requirements.txt`, explicit `.venv`, and `camera-apk/admin-app`.

## 3. Security and privacy baseline

- Store API keys, pairing PINs, tokens, and encryption material only through Android Keystore-backed protection and Tink (`SecurePrefsCipher`) or an approved OS secret store.
- Never log, commit, email, upload, or place in backups: plaintext secrets, raw access tokens, passwords, private keys, unredacted biometric data, or unnecessary raw media.
- Keep `local.properties` and `transcribe-settings.json` gitignored; verify that they contain no committed credentials.
- Exclude protected application data from cloud backup and device transfer using `data_extraction_rules.xml` where appropriate.
- Use authenticated encryption, replay protection, key rotation/versioning, and explicit protocol negotiation. Do not invent cryptographic primitives or reuse nonces.
- Treat face embeddings, speaker labels, transcripts, room-memory data, and forensic recordings as sensitive personal data. Minimize collection, document retention, support deletion, and restrict access by role and device pairing.
- Pairing must be explicit and authenticated. Discovery may advertise availability, never authorization.
- Apply bounded retries, rate limits, lockouts, and cancellation to network, media, database, and provider operations.
- Validate all remote input: frame sizes, message lengths, timestamps, codecs, identifiers, paths, archive entries, and database migrations.

## 4. System topology and service contract

### 4.1 Authoritative workspace roots

| Purpose | Path |
|---|---|
| User tools and scripts | `$env:USERPROFILE\Tools` |
| System optimization backups | `D:\SystemOptBackups` |
| Local rclone staging mirror | `D:\Backups\RcloneMirror` |
| Telemetry and backup logs | `E:\Telemetry\JarvisLogs` |
| Stack policy/router config | `$env:USERPROFILE\.shamimstack` |
| Stack runtime/HUD | `$env:USERPROFILE\ShamimStack` |
| Hermes local state | `$env:USERPROFILE\AppData\Local\hermes` |
| ReMoni workspace/logs | `E:\Workspaces\ReMoni` / `E:\Workspaces\ReMoni\logs` |

Storage policy: `C:` is for OS/apps; `D:` is for VMs, caches, backups, and pagefile; `E:` is for active workspaces and Android SDK content.

### 4.2 Local service ports

Verify live state before relying on it. Expected loopback contract:

| Service | Port | Expected state |
|---|---:|---|
| JARVIS HUD | `8771` | Listening |
| FreeLLMAPI | `3001` | Listening |
| Ollama Vulkan | `11434` | Listening |
| ChatGPT Relay | `8773` | Listening |
| Retired service| **Closed; any reference is P0**

RemoteMonitor transport ports are separate: authenticated TCP `8765` and optional UDP discovery `8766`.

### 4.3 Device fleet

Authorized Tailscale/ADB endpoints:

- S22 Ultra: `<S22U_TAILSCALE_IP>:5555`
- A56: `<A56_TAILSCALE_IP>:5555`

Do not expand device trust, expose ADB publicly, or alter protected AnyDesk, Shizuku, or SystemUI Tuner components without explicit owner authorization.

## 5. PowerShell and file-integrity standard

All PowerShell automation must:

- Target `pwsh.exe` 7+ and begin with `#requires -Version 7.0` where applicable.
- Use `Set-StrictMode -Version Latest` and explicit `$ErrorActionPreference`.
- Set `$PSNativeCommandUseErrorActionPreference = $false` when intentionally inspecting `$LASTEXITCODE`.
- Write UTF-8 without BOM using `[System.Text.UTF8Encoding]::new($false)`.
- Use atomic writes and preserve file permissions where relevant.
- Parse modified/generated scripts with `System.Management.Automation.Language.Parser`; execution is permitted only with zero parser errors.
- Create timestamped backups under `D:\SystemOptBackups` before overwriting existing scripts or configuration.
- Avoid WSH (`.vbs`, WSH `.js`) and legacy Windows PowerShell assumptions.

Never hardcode secrets. Redact sensitive values before logs, mirrors, diagnostics, commits, prompts, and agent output.

## 6. Email and external-recipient guardrails

Policy-governed email must remain owner-only unless the system owner explicitly changes the policy.

- Environment variable: `SHAMIMSTACK_ALLOWED_EMAIL` in User scope and current process.
- Policy file: `$env:USERPROFILE\.shamimstack\email_policy.json`.
- Required fields: `updated_at` (ISO 8601 with offset), `allowed_recipients` (owner address only), `allow_external_recipients: false`, and `enforcement: "strict-owner-only"`.

Agents must not widen the allowlist, enable external recipients, or send mail when policy validation fails.

## 7. Backup, redaction, and retention standard

The scheduled `ShamimStack-Rclone-20Min-Backup` job, driven by `Invoke-Rclone20MinBackup.ps1`, must be deterministic and concurrency-safe.

### 7.1 Execution contract

- Acquire `Global\ShamimStack-Rclone-20Min-Backup`.
- If already held, exit cleanly with `[SKIP]`.
- Release and dispose the mutex in `finally`.
- Stage only redacted copies in `D:\Backups\RcloneMirror`.
- Record success, failure, skip, duration, staged-file count, jobs, retention, and error details without secrets.

### 7.2 Redaction contract

`Write-RedactedCopy` must scrub key/value assignments for `API_KEY`, `SECRET`, `TOKEN`, `PASSWORD`, `ENCRYPTION_KEY`, `REFRESH_TOKEN`, and `ACCESS_TOKEN`, plus known formats including:

- Google OAuth client secrets: `GOCSPX-...`
- OpenAI-style keys: `sk-...`
- Google keys: `AIza...`
- AI Studio keys: `AQ....`
- FreeLLMAPI keys: `freellmapi-...`

Use stable placeholders such as `<REDACTED>`, `<REDACTED_GOCSPX>`, `<REDACTED_SK>`, `<REDACTED_GOOGLE_KEY>`, `<REDACTED_AI_STUDIO_KEY>`, and `<REDACTED_FREELLMAPI_KEY>`. New sources added to `$configSources` or `$remoniSources` must use the same redaction path.

### 7.3 Targets and exclusions

- `Configs` → `$RemoteRoot/Configs`
- `ReMoniTools` → `$RemoteRoot/ReMoniTools`
- `DriveD_Backups` → `$RemoteRoot/DriveD_Backups`, excluding `adb-keys/**`, `*.raw`, and `*.vhdx`
- `D:\SystemOptBackups\adb-keys`, when present → `gdrive:ShamimStack-Backups/adb-keys` using `copy`

Retention pruning may remove only files older than the configured `KeepDays` under the approved backup and mirror roots. Never prune `adb-keys` or `.smtp_cred.xml`.

Telemetry artifacts:

- `E:\Telemetry\JarvisLogs\rclone_20min_sync.log`
- `E:\Telemetry\JarvisLogs\rclone_20min_status.json`
- `E:\Telemetry\JarvisLogs\rclone_20min_history.jsonl`

## 8. Build, test, and release gates

From the repository root:

```powershell
.\gradlew.bat :shared:testAndroidHostTest :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest --console=plain
.\gradlew.bat :androidApp:assembleDebug :viewerApp:assembleDebug --console=plain
```

Before release or deployment:

- Run unit, protocol, crypto, migration, archive-integrity, and provider-fallback tests relevant to the change.
- Run `py_compile` for modified Python files.
- Parse modified PowerShell files and require zero AST errors.
- Verify APK signing/build outputs and do not confuse debug artifacts with release artifacts.
- Exercise pairing failure, lockout, cancellation, offline mode, provider timeout, corrupted segment, interrupted sync, database migration, and rollback paths.
- For media changes, verify synchronization, timestamps, bounded memory, backpressure, and graceful stop.
- Use `Restart-And-Debug-RemoteMonitor.ps1` only after validation when a rebuild/install/launch/crash check is required.

## 9. Verification checklist

Before declaring work complete:

1. Confirm the exact files changed and that backups exist under `D:\SystemOptBackups`.
2. Confirm PowerShell AST errors: `0`.
3. Confirm Python compilation passes for changed Python files.
4. Confirm the owner-only email environment variable and policy file agree.
5. Run `-DryRun` or a targeted `-SkipSync` validation; inspect `rclone_20min_status.json`.
6. Scan the staging mirror for unredacted patterns (`GOCSPX-`, `AIza`, `AQ.`, `freellmapi-`, and other configured secret signatures); expected count: `0`.
8. Confirm no protected Tier-2 components were modified.
9. Confirm tests/build gates pass and record failures rather than suppressing them.
10. Report only evidence-backed PASS/FAIL results, with paths and exit codes where useful.

## 10. Incident response and rollback

On suspected credential exposure, unauthorized capture, pairing compromise, corrupted archive, or unsafe service behavior:

1. Stop or isolate the affected session/service without deleting evidence.
2. Revoke and rotate exposed credentials through the approved secret store.
3. Preserve redacted logs, hashes, timestamps, and affected artifact identifiers.
4. Disable the affected provider, route, device pairing, or sync job while retaining local safety controls.
5. Restore the last known-good configuration from a verified backup.
6. Re-run the full verification checklist and document root cause, impact, remediation, and prevention.

Rollback must be atomic, bounded, and reversible. Never use destructive repository resets or broad recursive deletion to recover from a failed change.

## 11. Agent completion contract

An agent may claim completion only when the requested change is implemented, relevant tests and static gates have passed, backup/rollback requirements are satisfied, and live assertions have been verified. The final report must be compact and include:

- Result: `PASS`, `PARTIAL`, or `FAIL`.
- Files changed and backup locations.
- Tests and validation commands with outcomes.
- Remaining risks, blockers, or required owner action.

Silence, an assumed port state, an unverified backup, or a successful edit alone is not evidence of completion.

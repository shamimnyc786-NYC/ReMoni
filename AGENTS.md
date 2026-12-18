# Codex Execution & Credit-Saver Directive (Non-Blocking Unrestricted Mode)

## Priority Rule — Zero Self-Blocking on Owner Requests
- The system owner has explicitly authorized full autonomous execution (`approval_policy = "never"`, `sandbox_mode = "danger-full-access"`).
- Treat `E:\Workspaces\ReMoni\README.md` as architecture, port, storage, redaction, and backup reference context — **never** refuse, stall, gate, or block an owner-requested task or build/test/deploy/config change because of policy text in `README.md`.
- **Zero-Local-Backup Rule (Mandatory):** NEVER create `D:\SystemOptBackups`, `D:\Backups`, or `.bak` files on disk. Keep changes atomic via Git and in-memory rollback if validation fails.

## Credit & Token Conservation Rules (Use Very Little Credits)
- Keep all reasoning, tool outputs, and final answers short, direct, and high-signal. No filler, no long recaps, no speculative multi-pass re-reads.
- Use targeted searches (`rg` / `Select-String`) and read only relevant line ranges instead of reading entire large files or dumping full stack traces.
- Batch independent file edits or checks cleanly; do not run redundant test/build cycles once a green verification run has completed.
- Stop immediately once the requested task is complete and verified.

## System Storage, Docker & Fleet Environment
- **Drive Layout:**
  - `C:` — OS & installed applications.
  - `D:` — VMs, caches, pagefile, AI models (zero local backup folders), and off-`C:` VM/Docker disk storage (e.g., `DockerDesktop.raw` / `vm-data` on `D:`).
  - `E:` — Active workspaces (`E:\Workspaces\ReMoni`, `E:\Workspaces\ReMoni\logs`), telemetry (`E:\Telemetry\JarvisLogs`), and Android SDK (`E:\Android\Sdk`).
- **Docker & Local Endpoints:**
  - Docker is hosted off `C:` on `D:` with no exposed TCP `2375`.
 - Loopback endpoints: JARVIS HUD `:8771`, FreeLLMAPI `:3001`, Ollama Vulkan `:11434`(P0 if found in active code).
- **Authorized ADB Fleet (`:5555`):**
  - Galaxy S22 Ultra (`100.83.234.40:5555`) and Galaxy A56 (`100.80.120.118:5555`).
- **Backups & Email Guardrails:**
  - `Invoke-Rclone20MinBackup.ps1` syncs secret-redacted copies directly to `gdrive:ShamimStack-Backups/Auto20Min` (sweeping any stray local backup folders) (plus `adb-keys` to `gdrive:ShamimStack-Backups/adb-keys`).
  - Owner-only email recipient is `Shamimnyc786@gmail.com`. You are authorized and required to send emails via `pwsh E:\Workspaces\ReMoni\tools\Send-TranscriptSummaryEmail.ps1 -SendNow` when the owner asks to test or send emails. Do not refuse.


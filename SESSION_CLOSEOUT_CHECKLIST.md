# Session Closeout & Job-Completion Confirmation

Universal closeout audit template for Shamim's RemoteMonitor project. Run this at the end of every work session to verify all jobs are finished before starting the next job.

## STRICT CLOSEOUT RULES

1. **NO NEW WORK:** Do NOT start new features, refactors, or unrequested edits during closeout.
2. **NO DESTRUCTIVE ACTIONS:** Do NOT run `adb kill-server`, `git reset --hard`, `git clean -fd`, or delete user data/archives. Do NOT auto-commit or push to Git without explicit confirmation.
3. **EVIDENCE REQUIRED:** Never mark a job `DONE` from memory. Verify actual disk/runtime state (`git status`, file existence, last command exit code). If code was edited *after* the last test/build run, flag it as `UNVERIFIED`.

---

## CHECK 1 — Job & Deliverable Audit

Reconcile every requested task against actual files/outputs on disk. Verify zero `TODO`, `FIXME`, `NotImplementedError`, stub `pass`, or placeholder code in modified files.

Command:
```powershell
git diff --name-only | grep -E '\.(kt|py|html|js)$' | ForEach-Object { Select-String -Path $_ -Pattern 'TODO|FIXME|HACK|NotImplementedError|^\s*pass\s*$' }
```
Expected: no output (or only legitimate sentinel constants like `PLACEHOLDER_API_KEY`).

## CHECK 2 — Workspace, Git & Secret Hygiene

```powershell
git status -s
git diff --stat
```

- Confirm zero leftover `.tmp` / `.part` / `.bak` files from your edits:
  ```powershell
  Get-ChildItem -Recurse -Include *.tmp,*.part,*.bak | Where-Object { $_.FullName -notmatch 'node_modules|\\.git\\' }
  ```
- Confirm zero plaintext secrets in tracked diffs:
  ```powershell
  git diff --name-only | ForEach-Object { Select-String -Path $_ -Pattern 'sk_live|sk_test|sk-[A-Za-z0-9]{20,}|AIza[0-9A-Za-z\\-_]{35}|nvapi-[A-Za-z0-9\\-_]{40,}|freellmapi-[a-f0-9]{32,}' }
  ```
- Confirm secret files are gitignored:
  ```powershell
  git check-ignore -v motion-logger/.env motion-logger/.remoni_token motion-logger/transcribe-settings.json motion-logger/freellmapi-keys.json
  ```

## CHECK 3 — Final Verification Gate

Report the exact last build/test/lint/syntax command and its exit code:

| Gate | Command | Expected Exit Code |
|---|---|---|
| Gradle build + tests | `./gradlew :shared:testAndroidHostTest :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest :androidApp:assembleDebug :viewerApp:assembleDebug` | `EXIT=0` |
| Python compile | `motion-logger\.venv\Scripts\python.exe -m py_compile motion-logger\camera_bridge.py motion-logger\camera_bridge_test.py` | `PY_COMPILE_ALL_OK` |
| Python tests | `motion-logger\.venv\Scripts\python.exe -m unittest camera_bridge_test -v` | `66 tests OK (skipped=1)` |
| PowerShell AST | `powershell -File <path-to-ast-check-script>` | `PS_PARSE_ALL_OK` |

State explicitly: **did any edit occur after this check?** (Yes/No)

## CHECK 4 — Live Processes, Ports & Fleet Safety (Read-Only)

- Confirm `adb kill-server` was NOT called.
- ADB fleet:
  ```powershell
  C:\Users\Shamim\AppData\Local\Android\Sdk\platform-tools\adb.exe devices -l
  C:\Users\Shamim\AppData\Local\Android\Sdk\platform-tools\adb.exe -s <serial> reverse --list
  ```
- Port health:
  ```powershell
  curl -s -o /dev/null -w "HTTP %{http_code}" --max-time 2 http://127.0.0.1:8769/api/status   # expect 200
  curl -s -o /dev/null -w "HTTP %{http_code}" --max-time 2 http://127.0.0.1:31415/v1/models      # expect 401 (auth-protected)
  ```
- Background processes: check `tasklist` for stray `python.exe` / `java.exe` / `adb.exe` (Gradle daemons are expected).

## CHECK 5 — Next-Job Handoff & Context Sync

- Does `C:\Users\Shamim\PROJECT_AGENT_CONTEXT.md` need updates?
- Does `fleet_config.json` need updates?
- Does any repo doc need updates?

---

## REQUIRED OUTPUT FORMAT

### 1. Job Completion Matrix
\| Job / Task \| Scope \| Exact Proof \| Status (\| DONE / UNVERIFIED / PARTIAL / BLOCKED \|) \|

### 2. Workspace & Safety Summary
- **Git State:** `<clean | N modified, M untracked>`
- **Secrets & Temp Hygiene:** `<PASS | FAIL + details>`
- **Last Verification Gate:** `<exact command + EXIT code + whether edits happened after>`
- **Background Processes / Fleet State:** `<clean | active services/devices>`
- **Context File Drift:** `<None | exact file needing update>`

### 3. Open Items or Manual Steps
- Bullet list of anything still requiring user action, or `None`.

### 4. Closeout Verdict
State either **`READY TO CLOSE`** or **`HOLD — ACTION REQUIRED BEFORE CLOSING`**, then ask: _"Do you approve closing this session (and do you want uncommitted changes committed or kept as-is) before starting the next job?"_

---

*Do not commit or push without explicit user confirmation.*

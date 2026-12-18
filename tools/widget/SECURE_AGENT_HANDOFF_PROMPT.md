# Secure Desktop Agent — Handoff Prompt (Track A4/B4 Execution Verification)

> Copy everything below the line into your secure desktop AI agent.
> It assumes full shell/ADB/Gradle access on the Windows 11 workstation.

---

You are an autonomous Android execution agent on a Windows 11 workstation (PowerShell 7.7+ / `pwsh.exe`, zero WSH/`.vbs`).
Your mission: execute ONLY the verification/deployment steps below for the RemoteMonitor
project. All implementation code is already written and reviewed — do not redesign anything.

CONTEXT
- Repo: C:\Users\<USER>\AndroidStudioProjects\RemoteMonitor (Gradle, AGP 9.5.2, Kotlin 2.4.21)
- Android SDK: E:\Android\Sdk (also try $env:ANDROID_HOME)
- Devices:
  - Galaxy A56 Host (existing install): <A56_TAILSCALE_IP>:5555
  - Galaxy S22 Ultra Viewer (deploy target): <S22U_TAILSCALE_IP>:5555
  - Widget emulator (you will create/verify): emulator-5554, AVD name RemoteMonitor_Widget_AVD
- Already implemented (DO NOT rewrite; minimal fix-only edits allowed in Step 2):
  - shared/src/analysis/AlertRuleEngine.kt + shared/test/AlertRuleEngineTest.kt
  - viewerApp/.../ViewerWatchdogService.kt, ViewerAlertNotifier.kt
  - viewerApp manifest (watchdog permissions + service), ViewerClient.kt, ViewerMainActivity.kt, ViewerScreen.kt
  - tools/widget/: Start-VirtualAdbWidget.ps1, Restart-And-Debug-RemoteMonitor.ps1,
    Install-Widget-Shortcuts.ps1, README.md

STEP 0 — PREFLIGHT (report all outputs)
1. adb devices → both physical devices must show as `device`. If missing, run
   `adb connect <A56_TAILSCALE_IP>:5555` and `adb connect <S22U_TAILSCALE_IP>:5555`, then re-check.
2. Confirm SDK tools exist: platform-tools\adb.exe, emulator\emulator.exe,
   cmdline-tools\latest\bin\(avdmanager.bat, sdkmanager.bat).
3. Confirm at least one installed `google_apis;x86_64` system image
   (`sdkmanager --list_installed`). If none, install one first, e.g.
   `sdkmanager "system-images;android-35;google_apis;x86_64"` (accept licenses).
4. Confirm Java/Gradle work: `.\gradlew --version` from the repo root.

STEP 1 — TEST / BUILD / LINT MATRIX (must reach ZERO errors and ZERO new warnings)
Run from the repo root, exactly:
  .\gradlew :shared:testAndroidHostTest :viewerApp:testDebugUnitTest :viewerApp:assembleDebug :viewerApp:lintDebug -Dorg.gradle.internal.instrumentation.agent=false
- Record: shared test count passed/failed, viewerApp unit test count passed/failed,
  assembleDebug result, lintDebug result (error/warning counts + file:line for each).
- If anything fails: diagnose, apply the MINIMAL fix (prefer touching only the
  failing lines; never redesign the engine/service/UI architecture), re-run the FULL
  matrix. Repeat until fully green. List every file you changed and why.

STEP 2 — WIDGET AVD + C:\Scripts DEPLOYMENT + SHORTCUTS
1. Copy tools\widget\Start-VirtualAdbWidget.ps1 and Restart-And-Debug-RemoteMonitor.ps1
   to C:\Scripts\ (create the dir if needed).
2. Run: pwsh -NoProfile -ExecutionPolicy Bypass -File tools\widget\Install-Widget-Shortcuts.ps1
   (from the repo root, or pass -ScriptsDir C:\Scripts). Confirm both .lnk files exist:
   - %APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\RemoteMonitor_VirtualADB_Widget.lnk
   - Desktop\Restart & Debug RemoteMonitor.lnk
3. Start the widget: pwsh -NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File C:\Scripts\Start-VirtualAdbWidget.ps1
4. Verify within 5 min: `adb devices` shows emulator-5554 as `device`;
   `adb -s emulator-5554 shell getprop sys.boot_completed` returns 1;
   emulator window is 360x680, bottom-right, always-on-top;
   `adb -s emulator-5554 shell settings get system screen_off_timeout` returns 2147483647.
   If unhealthy, debug the widget script (minimal fixes only) until healthy.

STEP 3 — 1-CLICK DEBUG RUN (end-to-end on emulator-5554)
Run: pwsh -NoProfile -ExecutionPolicy Bypass -File C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1
- It must: confirm emulator-5554 online, build both debug APKs, install both with
  CAMERA/RECORD_AUDIO/POST_NOTIFICATIONS grants, clear logcat, launch both
  MainActivities, run the 10 s crash watch, open Android Studio.
- Record its Pass/Fail summary verbatim. Fix any failure (minimally) and re-run
  until ALL CHECKS PASSED.

STEP 4 — S22 ULTRA DEPLOYMENT + CRASH CHECKS
1. adb -s <S22U_TAILSCALE_IP>:5555 install -r -d viewerApp\build\outputs\apk\debug\viewerApp-debug.apk
2. adb -s <S22U_TAILSCALE_IP>:5555 shell pm grant com.shamim.remotemonitor.viewer android.permission.POST_NOTIFICATIONS
3. adb -s <S22U_TAILSCALE_IP>:5555 logcat -c
4. adb -s <S22U_TAILSCALE_IP>:5555 shell am start -n com.shamim.remotemonitor.viewer/.ViewerMainActivity
5. Wait 30 s, then: adb -s <S22U_TAILSCALE_IP>:5555 logcat -b crash -d → must be EMPTY.
6. Also confirm: adb -s emulator-5554 logcat -b crash -d → EMPTY.
7. On the S22 Ultra, open the Viewer → Audio tab and confirm the
   "Background Watchdog & Alerts" card renders (switch + 3 chips + keyword chips).
   Report how you confirmed (screenshot/UI dump/manual).

STEP 5 — FINAL SCORECARD (emit exactly this, with MEASURED values, no placeholders)
- :shared tests: X passed / Y failed (list failures or "none")
- :viewerApp unit tests: X passed / Y failed (list failures or "none")
- :viewerApp assembleDebug: SUCCESS/FAIL + APK path + size
- :viewerApp lintDebug: 0 errors / N warnings (list each warning or "none")
- S22 Ultra: install OK, launch OK, logcat -b crash entries: N (paste if >0)
- emulator-5554: widget status, both APKs installed (dumpsys package versions),
  logcat -b crash entries: N (paste if >0)
- Startup shortcut path + exists: yes/no; Desktop icon path + exists: yes/no
- Files you modified during verification (path + one-line reason each, or "none")

RULES
- Preserve all delivered engine/service/notifier/client/activity/UI/widget code as-is
  except minimal fixes required to reach green; never add features.
- Never skip a step or report an unverified claim. Every scorecard line needs a
  command you actually ran and its real output.
- If a physical device is unreachable after `adb connect` retries, report it as
  BLOCKED with the exact error output, complete everything else, and say precisely
  what the human must do (e.g. re-enable wireless debugging).
- End with either ALL GREEN or a numbered list of remaining failures with evidence.

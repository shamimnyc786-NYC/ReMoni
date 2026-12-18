# RemoteMonitor — Project State (2026-11-24)

## Overview
Multi-module Android project (KMP + Compose) with three modules:
- **shared** — Kotlin Multiplatform library (Android, Desktop, iOS targets)
- **androidApp** — KonnectedHost monitoring agent (package: `com.shamim.remotemonitor`, TCP `8765` / UDP `8766`)
- **viewerApp** — KonnectedMilon viewer/control UI (package: `com.shamim.remotemonitor.viewer`)

Also contains **motion-logger/** subdirectory with Python bridge and legacy/experimental APKs.

## Build & Test Status (2026-11-24)
| Task                            | Status  | Notes                                                                                                    |
|---------------------------------|---------|----------------------------------------------------------------------------------------------------------|
| `:androidApp:assembleDebug`     | ✅ PASS | `androidApp/build/outputs/apk/debug/KonnectedHost.apk` (`166,826,462` B, SHA-256 `7250F693...`)          |
| `:viewerApp:assembleDebug`      | ✅ PASS | `viewerApp/build/outputs/apk/debug/KonnectedMilon.apk` (`131,426,027` B, SHA-256 `7385FE86...`)          |
| `:shared:testAndroidHostTest`   | ✅ PASS | `254 / 254` passing across 32 suites (`0` failed, `0` skipped)                                           |
| `:androidApp:testDebugUnitTest` | ✅ PASS | `19 / 19` passing across 2 suites (`0` failed, `0` skipped)                                              |
| `:viewerApp:testDebugUnitTest`  | ✅ PASS | `32 / 32` passing across 1 suite (`0` failed, `0` skipped)                                               |

> **CLI Note:** When running Gradle directly from Windows PowerShell, pass `--no-daemon`
> (`.\gradlew.bat :androidApp:assembleDebug :viewerApp:assembleDebug :shared:testAndroidHostTest :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest --no-daemon`)
> to prevent Windows JAR file locking. Android Studio's Gradle Tooling API ran all tasks cleanly
> without `--no-daemon`.

## Latest Pass — Adaptive H.264 Stabilization, Nighttime Cricket/Posture Audio Heuristics & Dead-Code Cleanup (2026-11-24, commit `895c244` + post-commit cleanup)

- **H.264 Adaptive Streaming Stabilization (`:shared`, `:androidApp`, `:viewerApp`)**:
    - `shared/src/analysis/AdaptiveStreamController.kt` & `shared/test/AdaptiveStreamControllerTest.kt` — Added asymmetric RTT enter/exit hysteresis (`L1`: `240/190 ms`, `L2`: `520/400 ms`, `L3`: `900/720 ms`), kept `L2` width cap at `540px` for in-place bitrate/FPS scaling without MediaCodec teardowns, and added `stabilizeCameraWidth` (`resolutionRecoveryHoldMs >= 30s`) while preserving immediate manual quality overrides (+3 regression tests).
    - `androidApp/src/host/H264HardwareEncoder.kt` — Passed `timeoutUs` directly into `dequeueOutputBuffer` so post-CSD IDR frames wait `STEADY_DEQUEUE_TIMEOUT_US` cleanly.
    - `viewerApp/.../H264HardwareDecoder.kt` — Scoped cached `lastCsd` to `(lastCsdWidth, lastCsdHeight)` so resolution transitions never replay stale SPS/PPS.
- **Ambient Cricket Filtering, Posture & Distant Speaker Heuristics (`:shared`, `:androidApp`, `:viewerApp`)**:
    - `shared/src/analysis/AudioDsp.kt`, `HysteresisSpeechVad.kt`, `TranscriptEnsemble.kt`, `AmbientDriftObserver.kt`, `AlertRuleEngine.kt`, `AdaptiveMemoryEngine.kt`, `AudioSourceAndSpeakerClassifier.kt`, `EdgeAcousticPreFilter.kt`, `DistilledHintsEngine.kt` — Cascaded `4 kHz` low-pass biquad filtering to attenuate `4.2–8 kHz` crickets, gated VAD/speech-band energy to `80–4000 Hz`, preserved quiet distant speech via `voicedLowZcrFrames`, suppressed steady cricket alert spam, and updated audio/fusion prompts + speaker corroboration.
    - `shared/src/analysis/PostureHeuristic.kt`, `shared/src/neural/NeuralModels.kt`, `androidApp/src/host/SceneVisionAnalyzer.kt`, `viewerApp/.../FaceLabelDialog.kt` — Added shared head-roll/eye/aspect-ratio posture classifier and preserved `"(laying down)"` / `"(resting)"` labels on recognized face HUD boxes.
- **Dead-Code, StreamHub Telemetry & Git Hygiene Cleanup**:
    - Deleted unreferenced duplicate directory `androidApp/src/ui/screens/tactical/` (all 5 active screens live under `androidApp/src/ui/screens/host/`).
    - Bound real `HostServer` backpressure (`droppedVideoFrames`, `pendingVideoFrames`) and `AdaptiveStreamController` bitrate/FPS into `HostUiState` (`HostController.kt`) & `StreamHubScreen.kt` (`0` `TODO` markers remain across production Kotlin sources).
    - Added `.cxx/` / `**/.cxx/` to `.gitignore`, untracked `local.properties` and `androidApp/.cxx/` via `git rm --cached` (local files preserved on disk), and removed empty `New Text Document.txt`.

## Previous Pass — Multi-Module Hardening, Glance Widget, Tactical UI & Code-Review Fixes (2026-11-23 / 2026-11-24)

Changes span `:androidApp`, `:viewerApp`, `:shared`, Gradle build scripts, and docs:

- **`:androidApp` (KonnectedHost)**:
    - `androidApp/src/AndroidManifest.xml` — Added
      `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize"` on
      `.MainActivity` to stop tilt/orientation Activity recreation and CameraX teardowns.
    - `androidApp/src/host/BackgroundCameraPolicy.kt` — Pure background camera routing, FGS type
      mask calculation, `CameraRequestTracker` sequence tracking, and
      `resolveApi34ForegroundPromotion` fallback preservation.
    - `androidApp/src/host/HostController.kt` — Lazy `hostPrefs` & `forensicArchiver`, IO-thread PIN
      loading/rotation & telemetry, and request-scoped `CameraRequestTracker` so superseded
      callbacks cannot clear active camera state.
    - `androidApp/src/host/HostMonitorService.kt` — API 34+ explicit
      `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` initial promotion with `resolveApi34ForegroundPromotion`
      so failed background upgrades preserve already-granted `CAMERA`/`MICROPHONE` FGS capabilities
      (never `dataSync`).
    - `androidApp/src/host/TelemetryCollector.kt`, `CameraStreamer.kt`, `H264HardwareEncoder.kt`,
      `HostServer.kt`, `HostScreen.kt`, `MainActivity.kt`, and `androidApp/src/ui/screens/host/` —
      Background camera/H.264 hardening and Tactical Host UI screens.
    - `androidApp/build.gradle.kts` — Outputs `KonnectedHost.apk` (with variant/ABI suffixing for
      non-debug/split outputs) and parameterized `deployKonnectedHost` (`deploy.host.serial` /
      `deploy.host.expectedModel`, `--no-streaming`).
- **`:viewerApp` (KonnectedMilon)**:
    - `viewerApp/.../ViewerMainActivity.kt` — Consumes deep-link actions/extras
      (`ACTION_WIDGET_LIVE_VIEW`, `EXTRA_HOST`, `EXTRA_PORT`, `EXTRA_PIN`) once without replaying on
      recreation or forwarding duplicate `connectTrigger` to child routes.
    - `viewerApp/.../widget/KonnectedStatusWidget.kt`, `ViewerClient.kt`, `H264HardwareDecoder.kt`,
      `ViewerScreen.kt`, `DevicesScreen.kt`, `MotionAlertsScreen.kt`,
      `WatchdogAlertTriageDialog.kt` — Glance 4x2 quick-status widget, viewer H.264/failover/triage
      updates.
    - `viewerApp/build.gradle.kts` — Outputs `KonnectedMilon.apk` (with variant/ABI suffixing for
      non-debug/split outputs) and parameterized `deployKonnectedMilon` (`deploy.viewer.serial` /
      `deploy.viewer.expectedModel`, `--no-streaming`).
- **`:shared`**:
    - `shared/src@android/security/SecurePrefsCipher.kt` — Formatting/whitespace cleanup alongside
      shared protocol/sync/analysis hardening.

## Live Device Verification (2026-11-24)

- **Galaxy A56 (`<A56_TAILSCALE_IP>:5555`, `SM-A566B`, Android 17 / SDK 37) ↔ Galaxy S22 Ultra (`<OLD_TAILSCALE_IP_3>:5555`, `SM-S908U1`)**: ✅ Deployed both debug APKs via `--no-streaming` (`KonnectedHost.apk` over international Tailscale + `KonnectedMilon.apk` over Tailscale/LAN). Verified locked/background remote `Start Camera` (`473ms` ACK, `HostMonitorService` `types=0x400000C0` = `SPECIAL_USE | CAMERA | MICROPHONE`), followed by 7+ minutes of continuous live encrypted `CAMERA_H264` streaming (`#3450+` frames) alongside Forensic Sync (`301–437 ms` RTT) with **0** encoder reconfigures, **0** decoder teardowns, **0** `StrictMode` app violations, **0** FGS type warnings, and **0** crashes on both phones.

## Dependencies & Toolchain
- AGP `9.5.2`, Kotlin `2.4.21`, Compose Multiplatform `1.12.2`, CameraX `1.7.0`
- Android SDK: `compileSdk 37`, `targetSdk 36`, `minSdk 26`, JVM `17`
- SQLDelight `2.4.1`, SQLCipher `4.20.0`, Tink `1.24.0`, ONNX Runtime `1.32.0`, Glance `1.2.0`

## Known Issues & Open Items

1. **Historical `local.properties` in Git history** — `local.properties` is now untracked from the index and ignored, but earlier commits (`6a41ddd`, `e1afdbf`, and `origin/main`) still contain `local.properties` blobs. Rotate any exposed API keys / scrub history if this repository is shared or public.
2. **Windows Gradle daemon file locking** — Use `--no-daemon` when invoking `gradlew.bat` from CLI.
3. **`motion-logger/` duplicates** — Legacy camera-apk directory cleanup deferred to a separate session.

## Next Steps

- [x] Delete unreferenced `androidApp/src/ui/screens/tactical/` directory and re-verify full build + `305 / 305` unit tests.
- [x] Deploy `KonnectedHost.apk` to Galaxy A56 and `KonnectedMilon.apk` to Galaxy S22 Ultra via `--no-streaming` and confirm 0 resolution flaps, 0 `StrictMode` violations, 0 FGS type warnings, and 0 crashes.
- [x] Untrack `local.properties` and `androidApp/.cxx/` (added `.cxx/` to `.gitignore`) and remove empty `New Text Document.txt`.
- [x] Bind real `HostServer` backpressure (`droppedVideoFrames`, `pendingVideoFrames`) and `AdaptiveStreamController` bitrate/FPS into `HostUiState` & `StreamHubScreen.kt` (0 `TODO(ViewModel)` comments remaining).
- [ ] Commit the cleanup & doc sync changes once approved (and push `main` to `origin/main` when ready).


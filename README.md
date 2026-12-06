# RemoteMonitor

Android / Kotlin Multiplatform remote audio-video monitoring, forensic archiving, biometric family-memory sync, and multi-provider AI transcription suite.

## Modules

- **`:shared`** (`com.shamim.remotemonitor.shared`) — Shared wire protocol, AES-256-GCM session crypto (`SEC_V1`), SQLCipher + SQLDelight WAL database (`FamilyDatabase`), Tink preference encryption (`SecurePrefsCipher`), atomic file & quarantine utilities (`AtomicFileOps`), ByteTrack, presence fusion, adaptive room memory, and ROVER transcript ensemble.
- **`:androidApp`** (`com.shamim.remotemonitor`) — **Host** device app (e.g., Galaxy A56): streams H.264/JPEG camera, screen capture, and 16 kHz PCM audio over TCP port `8765` (UDP LAN discovery `8766`), runs on-device ML Kit / ONNX face analysis, records SHA-256-verified 60s forensic WAV segments, and enforces per-IP failed-auth lockout.
- **`:viewerApp`** (`com.shamim.remotemonitor.viewer`) — **Viewer** device app (e.g., Galaxy S22 Ultra): connects over LAN or Tailscale, decodes live video/audio, runs Silero VAD + speaker diarization + multi-provider transcription (`Gemini`, `FreeLLMAPI`, `HuggingFace`, `NVIDIA`, `Muse`) with per-provider circuit breakers, syncs forensic archive & family database, and runs `ViewerWatchdogService`.
- **`tools/`** — PowerShell 7+ (`pwsh.exe`, zero WSH/`.vbs`) utilities for the persistent `emulator-5554` desktop widget (`tools/widget/`) and one-shot device debug (`tools/debug/`).
- **`motion-logger/`** — Companion local Python/web camera bridge (`camera_bridge.py`, pinned `.python-version` & `requirements.txt`, explicit `.venv`) and `camera-apk/admin-app`.

## Build & Test (Gradle KTS, JVM 17, minSdk 26)

```powershell
# Run all unit tests across :shared, :androidApp, and :viewerApp
.\gradlew.bat :shared:testAndroidHostTest :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest --console=plain

# Assemble debug APKs for Host and Viewer
.\gradlew.bat :androidApp:assembleDebug :viewerApp:assembleDebug --console=plain
```

## Analysis Reliability Contracts

The [shared analysis components](shared/src/analysis/) use bounded, validated evidence rather than
manufacturing certainty from missing sensor readings or malformed provider output.

- DSP validates sample rates and finite filter inputs before changing filter state. Hum-filter time
  constants follow sample rate while retaining the calibrated 16 kHz response; forensic Path A PCM
  remains untouched.
- VAD and ambient drift treat `nowUtcMs` as the **chunk end**. The first chunk anchors a sample clock;
  subsequent arrival jitter does not move segment/window timestamps. Reset on stream discontinuity.
  VAD flush includes partial frames, enforces minimum speech duration in samples, and timestamps only
  retained audio, not discarded trailing silence.
- Motion resets tracking on frame geometry changes, clock rollback, or excessive frame gaps. Invalid
  detections and duplicate output IDs are suppressed; stale semantic attribution is cleared. Presence
  fusion excludes future/stale sensor evidence and duplicate visual frames from sway history.
- Unknown RTT/thermal readings do not prove recovery. Transport FPS caps and ceiling-rounded capture
  intervals remain enforced; duplicate socket disconnects do not extend handoff grace.
- Silent/short clips classify as `UNKNOWN`; a full speaker-cluster pool never forces a poor match.
  Invalid adaptation probabilities cannot mutate enrolled voiceprints. Bengali raw text is not
  duplicated into the English translation field.
- Refinement requires the six declared JSON fields with valid types and finite confidence in `[0,1]`;
  non-speech origins cannot carry captions. JSON parsing rejects truncation, duplicate keys, invalid
  numbers/escapes and excessive nesting. ROVER accepts at most 16 hypotheses of 512 tokens each.
  XML-escaped prompt fences are bounded data, not a guarantee against model-level prompt injection.

These are deterministic robustness guarantees, not measured ASR, speaker, or vision accuracy claims.
Focused regressions live in [AnalysisReliabilityTest](shared/test/AnalysisReliabilityTest.kt):

```powershell
.\gradlew.bat :shared:testAndroidHostTest --tests '*AnalysisReliabilityTest' --tests '*DistilledHintsEngineTest' --console=plain
```

## Windows Tooling (PowerShell 7+)

```powershell
# Preview shortcut installation (dry-run)
pwsh -NoProfile -ExecutionPolicy Bypass -File tools\widget\Install-Widget-Shortcuts.ps1 -WhatIf

# 1-click rebuild, SHA-256 verify, install, launch, and crash-check on emulator-5554
pwsh -NoProfile -ExecutionPolicy Bypass -File tools\widget\Restart-And-Debug-RemoteMonitor.ps1
```

## Security Notes

- API keys and pairing PINs are encrypted at rest via Android Keystore + Tink (`SecurePrefsCipher`).
- Database and internal files are excluded from cloud backup and device transfer (`data_extraction_rules.xml`).
- `local.properties` and `transcribe-settings.json` are gitignored; never commit plaintext secrets.

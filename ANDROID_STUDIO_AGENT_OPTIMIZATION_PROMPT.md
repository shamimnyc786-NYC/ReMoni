# MISSION: Full-Project Gold-Standard Optimization & Hardening for ReMoni (RemoteMonitor)

You are acting as the Senior Staff Android/KMP Systems Engineer in **Android Studio Agent Mode** working directly inside `E:\Workspaces\ReMoni`.

## Live Project Context
- **Workspace:** `E:\Workspaces\ReMoni` (Branch: `main` @ `2111559` | Kotlin source files: `231`)
- **Modules:** `:shared` (KMP core, DSP/VAD, transcriber consensus, protocol, SQLDelight), `:androidApp` (KonnectedHost capture/streaming/watchdog), `:viewerApp` (KonnectedMilon dashboard/playback/transcription)
- **Android SDK:** `E:\Android\Sdk` (locked in `local.properties` — do not change to `C:`)
- **Target Fleet (Tailscale static `:5555`):**
  - Host: **Galaxy A56** (`100.80.120.118:5555`)
  - Viewer: **Galaxy S22 Ultra** (`100.83.234.40:5555`)
  - Live ADB Snapshot: `100.80.120.118:5555	device; 100.83.234.40:5555	device`
- **Local AI & Guardrail Invariants (DO NOT BREAK):**
  - Standardize gateway endpoints on `http://127.0.0.1:3001/v1` (FreeLLMAPI) with optional `http://127.0.0.1:11434` (Ollama Vulkan) / `http://127.0.0.1:1339` fallback. **Retired port `:31415` must never appear anywhere.**
  - Never hardcode API keys, tokens, passwords, or external email addresses. Owner-only email policy is strictly `Shamimnyc786@gmail.com`. You are authorized to send test emails to this address via `pwsh E:\\Workspaces\\ReMoni\\tools\\Send-TranscriptSummaryEmail.ps1 -SendNow` when requested.
  - Preserve UTF-8 (no BOM) and existing public interfaces unless updating all call sites cleanly.

---

## Execution Plan (Work Through All 5 Phases Systematically)

### Phase 1 — Project-Wide Audit, Gradle & Build Performance
1. Inspect `settings.gradle.kts`, root `build.gradle.kts`, module `build.gradle.kts` files, and `gradle.properties`.
2. Fix deprecated Gradle/AGP/Kotlin APIs, redundant dependencies, and Compose compiler/stability issues without breaking existing builds.
3. Verify zero references to retired port `31415`, stale Tailscale IPs (e.g., `100.85.157.74`), or hardcoded `C:\` SDK paths.
4. Ensure R8/ProGuard rules, coroutine dispatchers, and structured concurrency are clean across `:shared`, `:androidApp`, and `:viewerApp`.

### Phase 2 — Bengali Audio Transcriber, VAD & Quality Classification Hardening
Audit and optimize:
- `shared/src/analysis/AudioDsp.kt`
- `shared/src/analysis/HysteresisSpeechVad.kt`
- `shared/src/analysis/AudioSourceAndSpeakerClassifier.kt`
- `shared/src/analysis/TranscriptEnsemble.kt`
- `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/MultiProviderTranscriber.kt`
- `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/MotionAndAudioExport.kt`

Required improvements:
1. **Eliminate Low-SNR Bengali Hallucinations:** Ensure quiet ambient noise (footsteps, door knocks, fan hum) is cleanly gated before ASR; keep `Sound:` cues intact while preventing phonetic gibberish, glued Bengali+Latin mixed-script tokens (e.g., `কোথায়isko`), 3x+ syllable stutter loops (e.g., `সিসিসি`), untranslated Romanized Banglish walls in `BENGALI_ONLY` mode, and dangling empty `Sound` / `Speaker` lines.
2. **Always Populate `qualityFlag` & `avgDbfs`:** Ensure every persisted transcript row writes an explicit `qualityFlag` (`VERIFIED`, `LOW_CONFIDENCE`, `SUSPECTED_FALLBACK`, or `GARBLED` — never leaving valid rows as `UNKNOWN`) and accurate `avgDbfs` / `roomSource` metadata so downstream digest emails aggregate accurately.
3. **Resilient Provider Failover:** Ensure timeouts, HTTP 429/5xx, or blank responses from any provider fall back cleanly without stalling live audio playback or leaking coroutines/HTTP connections.

### Phase 3 — Host Streaming, Video Codec & Connection Resilience (`:androidApp` & `:viewerApp`)
Audit and optimize:
- `CameraStreamer.kt`, `CameraEglPipeline.kt`, `H264HardwareEncoder.kt`, `BackgroundCameraPolicy.kt`
- `HostController.kt`, `HostServer.kt`, `HostTelemetryCollector.kt`, `KonnectedKeepAliveAccessibilityService.kt`
- `ViewerScreen.kt`, `ViewerClient.kt`, `ResilientConnectionStateMachine.kt`, `H264HardwareDecoder.kt`, `DecoderFailurePolicy.kt`, `AudioPlayer.kt`

Required improvements:
1. **Zero Leaks & Zero Main-Thread Stalls:** Audit all `MediaCodec`, `AudioRecord`, `AudioTrack`, EGL surfaces, sockets, and `CoroutineScope` lifecycles for deterministic cleanup on disconnect, rotation, or background/foreground transitions. Move any blocking disk/network I/O off `Dispatchers.Main`.
2. **Stale-State & Backpressure Guardrails:** Surface explicit telemetry freshness (`lastUpdatedEpochMs`, `isStale`), battery/thermal health, and transport mode (Tailscale `:5555` vs LAN vs Offline). Handle encoder/decoder backpressure and frame drops with bounded queues and automatic codec recovery.
3. **Compose UI Performance:** Minimize unnecessary recompositions in `ViewerScreen.kt` and `TranscriberCard.kt` (use `remember`, `derivedStateOf`, stable state holders, and immutable collections where appropriate).

### Phase 4 — Persistence, SQLDelight & Forensic Export Integrity
Audit and optimize:
- `FamilyInteractionRepository.kt`, `AdaptiveMemoryEngine.kt`, `Interactions.sq`, `ForensicSegmentArchiver.kt`

Required improvements:
1. Add missing SQLite indexes on timestamp/room/session queries and enforce bounded retention/pruning so long-running sessions never degrade or bloat storage.
2. Add defensive null/empty/malformed-JSON guards during transcript/event sync and export.

### Phase 5 — Mandatory Verification Gate (Do Not Stop Until Green)
1. Add or update unit tests covering every bug fix and optimization (including Bengali hallucination filtering, `qualityFlag` classification, dangling `Sound` line stripping, and stale-telemetry handling).
2. Run the full Gradle verification suite:
   `.\gradlew.bat --no-daemon :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest :androidApp:assembleDebug :viewerApp:assembleDebug --console=plain`
3. Fix any compiler warnings, test failures, or lint blockers introduced by your changes.
4. Provide a concise final engineering report listing:
   - Exact files modified and why
   - Measurable reliability/performance/transcription improvements
   - Full test & debug APK build results (PASS/FAIL)
   - Any remaining risks or follow-up items

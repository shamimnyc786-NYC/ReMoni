# AGENTS.md — RemoteMonitor & Konnected Engineering Guide

This guide defines how AI coding agents and contributors should inspect, modify, and verify code across the **RemoteMonitor** and **Konnected** multi-module repository (`:androidApp`, `:viewerApp`, motion-logger/relay modules, and tooling).

---

## 1. Repository & Tooling Context

- **Host Application (`:androidApp`):** `com.shamim.remotemonitor` — runs on host devices such as Samsung SM-A566B (Android 17 / API 37, ADB/Tailscale `<A56_TAILSCALE_IP>:5555`).
- **Viewer Application (`:viewerApp`):** `com.shamim.remotemonitor.viewer` — runs on viewer devices such as Samsung SM-S908U1 (Android 16 / API 36, LAN/ADB `192.168.1.242:34579`).
- **Relay / Stream Targets & Identifiers:** Preserve existing package names (`com.shamim.remotemonitor`, `com.shamim.remotemonitor.viewer`), stream/relay endpoints (such as `<OLD_TAILSCALE_IP_3>`), notification IDs/channels (such as ID `1001`, channel `remotemonitor_host_service`), and existing test suites unless explicitly asked to change them.
- **MCP & IDE Tooling:** Check available workspace MCP/index servers (such as Android Studio Index MCP at `127.0.0.1:29171`, `mcp.json`, or configured Gemini/local proxy routes) and list the exact files and symbols inspected before editing code.

---

## 2. Core Engineering Priorities (Logcat-Driven)

Always ground changes in concrete runtime symptoms rather than speculative refactoring:

### A. Zero-Copy / Pooled Frame Path & ML Backpressure
- **Avoid per-frame `Bitmap` conversion in ML paths:** Do not allocate or convert full `Bitmap` objects on every frame for ML Kit or vision detectors (`StreamingFormatChecker` / `CameraEglPipeline` / `PipelineManager`). Prefer `YUV_420_888` byte buffers/arrays with `ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST` (or non-blocking latest-frame conflation) and bounded reusable byte buffers/pools.
- **Prevent Large Object Space (`LOS`) GC stalls:** Large repeated allocations in ART cause multi-millisecond to tens-of-milliseconds GC pauses (`~37–70 ms` in observed captures). Reuse buffers where safe, keep object lifetimes short, and avoid allocating large arrays inside hot frame or encoder loops.
- **Isolate live streaming from heavy work:** Keep live H.264/video frame streaming (`CAMERA_H264`) decoupled from ML inference latency, preview frame spikes (`[[@]]Monitor` frame delays), and forensic segment writes/pruning I/O.

### B. Thermal- & SIOP-Aware Adaptive Pacing
- **Respect thermal state and headroom:** Read and incorporate `thermalStatus` (`MODERATE`, `SEVERE`, or worse), `thermalHeadroom` (e.g., `~0.927–0.963`), battery/sensor temperatures, and Samsung SIOP throttling (`siop_level` / CPU & GPU frequency caps).
- **Adapt dynamically:** Under elevated thermal load or tight headroom, increase ML detection frame skip/stride, lower non-essential analysis cadence, and defer background maintenance or non-urgent I/O without dropping critical stream health signals.

### C. Audio Capture & Session Hygiene
- **Configure audio deliberately:** For capture pipelines using `AUDIO_SOURCE_UNPROCESSED` (e.g., `16000 Hz`, `AudioFormat.CHANNEL_IN_MONO`, `AudioFormat.ENCODING_PCM_16BIT`), guard `AcousticEchoCanceler` and `NoiseSuppressor` with `isAvailable()` checks and proper release on teardown.
- **Avoid redundant restarts & churn:** Guard `AudioRecord` / audio session initialization and state transitions so transient HAL/routing noise or secondary audio path messages do not trigger repeated open/close loops or leak native/audio resources.

### D. Network Handoff & Viewer Resilience
- **Handle link transitions gracefully:** In `:viewerApp` (`HostHealthTelemetry`, live video/audio consumers, reconnect/failover controllers), handle `IWLAN` (`networkType=18`), cellular (`rmnet_data0`) drops, `wlan0` link property changes, and Tailscale (`com.tailscale.ipn`) interface updates cleanly.
- **Keep UI/main threads unblocked:** Run socket/network I/O and reconnect backoff off the main thread, cancel stale jobs cleanly on handoff, and prevent socket, coroutine, or file descriptor leaks.

### E. Notification & UI Update Discipline
- **Coalesce high-frequency updates:** Debounce or coalesce foreground service notification updates (`1001` / `remotemonitor_host_service`) and UI/telemetry state emissions so rapid sensor/heartbeat ticks do not spam `NotificationManager`, `ExpandableNotifRow`, or Compose/View layout passes.

---

## 3. Mandatory Workflow for Agents

1. **Map Root Causes to Files First:** Before making edits, produce a concise **Root-Cause-to-File Mapping Table** linking each logcat symptom/bottleneck to the exact files and symbols you inspected.
2. **Make Minimal, High-Signal Edits:** Keep changes scoped to the task. Preserve public contracts, package names, and existing behavior outside the targeted fix.
3. **Run Verification Checks:** Execute relevant Gradle unit tests and debug build tasks:
   - `:androidApp:testDebugUnitTest`
   - `:viewerApp:testDebugUnitTest`
   - Debug APK assemble tasks (e.g., `:androidApp:assembleDebug`, `:viewerApp:assembleDebug`)
4. **Provide an ADB Verification Checklist:** Conclude with exact commands/logcat tags to verify behavior on SM-A566B (`<A56_TAILSCALE_IP>:5555`) and SM-S908U1 (`192.168.1.242:34579`).

---

## 4. Definition of Done

- Root-cause-to-file mapping is documented clearly.
- Zero-copy / pooled frame handling, thermal pacing, audio/network resilience, and notification throttling are addressed without introducing leaks or blocking UI calls.
- Gradle unit tests and debug APK builds pass (or any pre-existing environment/ADB/offline failures are clearly reported with exact output).
- Focused ADB logcat verification steps for both host and viewer are included.
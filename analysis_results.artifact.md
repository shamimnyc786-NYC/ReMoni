# RemoteMonitor UI/UX & Architecture Audit Report

This report evaluates the Jetpack Compose and Material 3 implementation across `:androidApp` (KonnectedHost) and `:viewerApp` (KonnectedMilon) against the unified Stitch design specs (`stitch_milonmela_material_3_theme/` and `stitch_konnectedmilon_stream_hub/`).

---

## 1. Quick Wins (Low Effort / High Impact)

### A. Tabular Numerals for High-Frequency Telemetry
- **Files**: `shared/src/ui/TelemetryComponents.kt`, `androidApp/src/ui/screens/host/HostTacticalChrome.kt`, `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ViewerScreen.kt`
- **Current Issue**: Telemetry metrics (Bitrate kbps, RTT ms, FPS, temperature °C) use standard proportional fonts, causing layout jitter and visual jumping as numbers tick up and down.
- **Proposed Improvement**: Apply tabular font settings (`FontFeature("tnum")`) to all live telemetry text styles.
- **Code Snippet**:
  ```kotlin
  val TelemetryTextStyle = TextStyle(
      fontFamily = FontFamily.Monospace,
      fontWeight = FontWeight.Medium,
      fontSize = 14.sp,
      fontFeatureSettings = "tnum"
  )
  ```

### B. Standardizing Semantic Status Chip Colors
- **Files**: `shared/src@android/ui/KonnectedTheme.kt`, `androidApp/src/ui/theme/Theme.kt`, `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ui/theme/Theme.kt`
- **Current Issue**: Multiple competing theme definitions (`RemoteMonitorTheme`, `KonnectedTheme`, `KonnectedHostTheme`) define slightly different status tints for Tailscale Direct (`#00E676` vs `#6DD4F5`), leading to visual drift between host and viewer.
- **Proposed Improvement**: Centralize `KonnectedStatusColors` and expose via `CompositionLocalProvider` in both apps so all connection badges (Direct, DERP, Fallback, Reconnecting, Offline) share identical design tokens.

### C. Touch Target Compliance (48x48 dp Minimum)
- **Files**: `androidApp/src/ui/screens/streamhub/StreamHubScreen.kt`, `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ViewerScreen.kt`
- **Current Issue**: Some compact icon buttons (such as mute, zoom toggle, and flash buttons) have touch bounding boxes under 48 dp, making them hard to tap under tactical or field usage.
- **Proposed Improvement**: Wrap action icons in `Modifier.minimumInteractiveComponentSize()` or enforce explicit 48x48.dp minimum touch bounds.

---

## 2. Architecture & Layout Improvements

### A. Monolithic Screen Decomposition
- **Files**: `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ViewerScreen.kt` (5408 lines), `androidApp/src/ui/screens/streamhub/StreamHubScreen.kt` (2372 lines)
- **Current Issue**: These files bundle socket state management, drawing logic, complex UI routing, and massive nested Column/Box trees into single files, resulting in high recomposition scope and difficult maintenance.
- **Proposed Improvement**: Decompose into modular, single-responsibility composable layers:
  - `StreamHeaderBar` (Title, connection status badge, latency pill)
  - `StreamViewportPane` (Video surface, gesture overlay, zoom controls)
  - `TelemetryMetricsGrid` (Bitrate, FPS, RTT, thermal stats)
  - `TranscriberCardPanel` (Live captions, speaker diarization, audio controls)

### B. Robust State Handling & Empty/Error Recovery
- **Files**: `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/alerts/WatchdogAlertTriageDialog.kt`, `androidApp/src/ui/screens/host/PairingPermissionsScreen.kt`
- **Current Issue**: When streams disconnect or permission checks fail, UI states sometimes fall back to generic loading spinners or frozen frames without clear recovery actions.
- **Proposed Improvement**: Implement standardized error/reconnecting banner states featuring explicit primary actions (`Retry Connection`, `Request Permissions`, `Re-probe Endpoint`).

---

## 3. Design System & Polish

### A. Tactical Slate Glass Surface Hierarchy
- **Files**: `androidApp/src/ui/theme/Color.kt`, `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ui/theme/Theme.kt`
- **Current Issue**: Card elevation and surface layering do not consistently reflect the Stitch "Tactical Slate Glass" spec (`#121316` canvas, `#1B1B1F` level-1 cards, `#202024` default cards, `#2A2A2F` elevated sheets).
- **Proposed Improvement**: Update surface container tokens to use M3 tonal elevation containers consistently across all dialogs and bottom sheets.

### B. Accessibility & Live Region Announcements
- **Files**: `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ui/accessibility/ViewerAccessibility.kt`, `viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ViewerScreen.kt`
- **Current Issue**: Real-time incoming captions and critical thermal/watchdog alerts lack accessibility live-region semantics, meaning screen readers miss rapid text updates.
- **Proposed Improvement**: Add accessibility live regions and semantic descriptions for dynamic overlays:
  ```kotlin
  Modifier.semantics {
      liveRegion = LiveRegionMode.Polite
      contentDescription = "Live caption: $captionText"
  }
  ```

### C. Performance & Recomposition Hygiene
- **Current Issue**: High-frequency telemetry updates (RTO, bitrate, frame drops, accelerometer) trigger recompositions across entire parent screens.
- **Proposed Improvement**: Isolate volatile state updates using `derivedStateOf {}` and pass immutable data classes or stable lambdas to leaf UI components.

# RemoteMonitor Multi-Area UI/UX Audit & Improvement Plan

This document provides a comprehensive audit and structured improvement plan across the entire RemoteMonitor codebase (`androidApp`, `viewerApp`, and `shared` UI layers), aligned with Stitch design assets (`stitch_milonmela_material_3_theme/` and `stitch_konnectedmilon_stream_hub/`).

---

## 1. Host & Stream Hub UI (`androidApp`)

### A. Stream Hub Monolith Decomposition (`StreamHubScreen.kt`)
- **File**: [StreamHubScreen.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/androidApp/src/ui/screens/streamhub/StreamHubScreen.kt)
- **Current Issue**: At 2,372 lines, `StreamHubScreen` combines video preview container, camera lens toggles, zoom sliders, FPS/bitrate selectors, backpressure telemetry metrics, and viewer management into a single giant composition tree. High-frequency telemetry updates cause unnecessary full-screen recompositions.
- **Proposed Improvement**: Decompose into single-responsibility sub-composables backed by stable UI state holders:
  - `StreamHubHeader` (Title, running status badge, active viewer count)
  - `StreamViewportPane` (Video preview surface, thermal warning banner, quick action overlay)
  - `CameraControlActionRow` (Lens switcher, zoom controls, flashlight, quality selector)
  - `StreamTelemetryGrid` (Tabular FPS, RTT, dropped frames, bitrate metrics)
- **Priority**: **Architecture**
- **Code Snippet**:
  ```kotlin
  @Composable
  fun StreamViewportPane(
      uiState: HostUiState,
      modifier: Modifier = Modifier,
      onToggleFlashlight: () -> Unit
  ) {
      Box(modifier = modifier.fillMaxWidth().height(320.dp).background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
          // Preview Surface / Placeholder
          if (uiState.cameraStreaming) {
              // Active camera preview
          } else {
              Text("Camera Offline", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
          }
          if (uiState.survivalProfileActive || uiState.batteryTempC >= 40f) {
              ThermalWarningBadge(
                  tempC = uiState.batteryTempC,
                  modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
              )
          }
      }
  }
  ```

### B. Thermal & Battery Survival Sheet (`ThermalBatterySurvivalSheet.kt`)
- **File**: [ThermalBatterySurvivalSheet.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/androidApp/src/ui/screens/host/ThermalBatterySurvivalSheet.kt)
- **Current Issue**: Displays thermal headroom and battery conservation toggles without clear visual urgency when devices cross thermal warning thresholds (~40°C+).
- **Proposed Improvement**: Integrate Stitch warning amber/coral status tokens and provide explicit one-tap load shedding toggles (e.g., "Shed Local Preview", "Reduce Vision FPS").
- **Priority**: **Quick Win**

### C. Pairing & Permissions Flow (`PairingPermissionsScreen.kt`)
- **File**: [PairingPermissionsScreen.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/androidApp/src/ui/screens/host/PairingPermissionsScreen.kt)
- **Current Issue**: Permission requests and PIN pairing status lack progressive disclosure and clear empty/error states.
- **Proposed Improvement**: Standardize card surfaces using `surfaceContainer` tokens and add clear status banners with step-by-step guidance.
- **Priority**: **Polish**

---

## 2. Viewer, Alerts, Transcription, Family & Inventory UI (`viewerApp`)

### A. Viewer Screen Decomposition (`ViewerScreen.kt`)
- **File**: [ViewerScreen.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ViewerScreen.kt)
- **Current Issue**: At 5,408 lines, `ViewerScreen` is the largest file in the project, bundling full screen video playback, transcription cards, navigation state, alert triggers, and settings sheets.
- **Proposed Improvement**: Extract modular feature screens and tabs:
  - `ViewerStreamViewport` (Fullscreen video stream, gesture controls, captions overlay)
  - `ViewerTranscriptionTab` (Powered by `TranscriberCard.kt` and MultiProviderTranscriber)
  - `ViewerFamilyInventoryTab` (Consolidating `FamilyTab.kt` and `AppInventoryTab.kt`)
- **Priority**: **Architecture**

### B. Alert Triage & Motion Alerts (`WatchdogAlertTriageDialog.kt` & `MotionAlertsScreen.kt`)
- **Files**: [WatchdogAlertTriageDialog.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/alerts/WatchdogAlertTriageDialog.kt), [MotionAlertsScreen.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ui/screens/alerts/MotionAlertsScreen.kt)
- **Current Issue**: Triage dialogs lack immediate snapshot preview scaling and fast snooze/dismiss buttons suitable for one-handed operation.
- **Proposed Improvement**: Adopt Material 3 Expressive shapes (16.dp corner radius for cards, full circle for action buttons) and explicit alert severity chips.
- **Priority**: **Polish**

### C. Accessibility & Live Region Semantics (`ViewerAccessibility.kt`)
- **File**: [ViewerAccessibility.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/viewerApp/src/main/kotlin/com/shamim/remotemonitor/viewer/ui/accessibility/ViewerAccessibility.kt)
- **Current Issue**: Real-time incoming captions and critical thermal/watchdog warnings do not announce updates via accessibility live regions.
- **Proposed Improvement**: Expand `ViewerAccessibility` helpers to inject `LiveRegionMode.Polite` and clear `contentDescription` strings for screen reader users.
- **Priority**: **Quick Win**
- **Code Snippet**:
  ```kotlin
  fun Modifier.accessibleLiveCaption(text: String): Modifier = this.semantics {
      liveRegion = LiveRegionMode.Polite
      contentDescription = "Live caption updated: $text"
  }
  ```

---

## 3. Stitch Design-System Alignment & Cross-App Polish

### A. Theme Token Unification (`Theme.kt`, `KonnectedTheme.kt`, `RemoteMonitorTheme.kt`)
- **Files**: [Theme.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/androidApp/src/ui/theme/Theme.kt), [KonnectedTheme.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/shared/src@android/ui/KonnectedTheme.kt), [RemoteMonitorTheme.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/shared/src/ui/RemoteMonitorTheme.kt)
- **Current Issue**: Multiple competing theme definitions across `androidApp` and `viewerApp` cause token drift and inconsistent styling between host and viewer nodes.
- **Proposed Improvement**: Reconcile all color schemes with the Stitch Precision Telemetry M3 tokens (`#121316` dark canvas, `#00E5C9` primary electric teal, `#FFB951` warning amber, `#FFB4AB` error coral) and establish a unified `KonnectedStatusColors` composition local.
- **Priority**: **Architecture**

### B. Telemetry Typography & Tabular Numerals (`TelemetryComponents.kt`)
- **Files**: [TelemetryComponents.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/shared/src/ui/TelemetryComponents.kt), [Type.kt](file:///C:/Users/Shamim/AndroidStudioProjects/RemoteMonitor/androidApp/src/ui/theme/Type.kt)
- **Current Issue**: Telemetry counters (RTT, bitrate, FPS) shift horizontally when updating due to proportional font rendering.
- **Proposed Improvement**: Add `fontFeatureSettings = "tnum"` to all monospace telemetry typography styles.
- **Priority**: **Quick Win**

### C. Performance & Recomposition Hygiene via `derivedStateOf`
- **Current Issue**: High-frequency updates from socket state, sensor fusion, and frame pacing trigger broad UI redraws.
- **Proposed Improvement**: Wrap high-frequency telemetry derived states in `derivedStateOf {}` inside ViewModels and UI state collectors.
- **Priority**: **Architecture**

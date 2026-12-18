# Android Studio AI Agent Prompt - Stitch MCP Material 3 UI & Type-Safe Navigation

> Paste this prompt directly into Android Studio Agent Mode (with the `com.googleapis.stitch/mcp` server connected) inside `C:\Users\<USER>\AndroidStudioProjects\RemoteMonitor`.
> Pair it with the two drop-in Jetpack Compose reference files (`KonnectedTheme.kt` and `KonnectedNavigation.kt`).

---

## Prompt to Paste into Android Studio AI Agent

```text
# Role: Principal Android UI/UX Architect & Jetpack Compose Engineer
# Workspace: C:\Users\<USER>\AndroidStudioProjects\RemoteMonitor
# Modules: :viewerApp (KonnectedMilon) and :androidApp (KonnectedHost)
# Tools Available: Stitch MCP Server

## Objective
Using the connected Stitch MCP server, inspect the generated UI designs for `RemoteMonitor` and implement a sophisticated, hardened Material 3 user interface across `:viewerApp` and `:androidApp`. Ensure every window/screen is deterministically linked via a type-safe Jetpack Compose Navigation graph with proper state preservation, responsive adaptive layouts, and zero UI-thread blocking.

## Step 1: Stitch MCP Design Extraction
1. Query the Stitch MCP server (`list_projects` / `list_screens` / `get_screen`) to retrieve the layout structure, color tokens, typography, and component hierarchy for all screens in the `RemoteMonitor` project.
2. Map Stitch design tokens into centralized Material 3 `Theme.kt`, `Color.kt`, and `Type.kt` (using `KonnectedTheme.kt` as the baseline structure), supporting dark/high-contrast telemetry styling with semantic status tokens for:
   - `Tailscale Direct` (Emerald)
   - `Tailscale DERP/VPN` (Cyan)
   - `Fallback Active` (Amber)
   - `Reconnecting` (Orange/Amber pulse)
   - `Offline` (Coral Red)

## Step 2: Inter-Window Linking & Type-Safe Navigation Architecture
1. Implement a single-source-of-truth Jetpack Compose `NavHost` using type-safe `@Serializable` routes (Navigation Compose 2.8+, `kotlinx-serialization-json`) based on `KonnectedNavigation.kt`:
   - Top-level destinations: `DashboardRoute`, `DevicesRoute`, `DiagnosticLogsRoute(filter = "ALL")`, `SettingsRoute`
   - Secondary detail destinations: `DeviceDetailRoute(peerId)` (e.g., `<OLD_TAILSCALE_IP_3>:8765`, `<A56_TAILSCALE_IP>:8765`)
2. Link all screens bidirectionally with zero dead-end views:
   - **Adaptive Primary Shell:** `NavigationBar` on compact width (`< 600.dp`) and `NavigationRail` on medium/expanded width (`>= 600.dp`, tablets/foldables/landscape), using `launchSingleTop = true`, `restoreState = true`, and `popUpTo(findStartDestination().id) { saveState = true }`.
   - **Contextual Deep Links:** Tapping a peer IP or latency pill on `Dashboard` navigates to `DeviceDetailRoute(peerId)`; tapping an error banner or disconnect reason navigates to `DiagnosticLogsRoute(filter = "ERROR")`.
   - **Unified TopAppBar:** Shows contextual `navigateUp()` back button on secondary screens and a live clickable transport status pill (bound to `ResilientConnectionStateMachine.telemetry`) visible across all windows.

## Step 3: UI Hardening & Resilience Standards
1. **Unidirectional Data Flow (UDF) & Lifecycle Safety:**
   - Collect all `StateFlow` UI states with `collectAsStateWithLifecycle()`.
   - Emit one-off snackbars, dialogs, and navigation events via a buffered `Channel` exposed as `receiveAsFlow()` so rotation/fold/split-screen never replays events or loses state.
2. **Defensive Rendering & Edge-to-Edge Compliance:**
   - Call `enableEdgeToEdge()` in `MainActivity.onCreate()` and apply `WindowInsets.safeDrawing` cleanly across scaffolds so controls never overlap status/navigation bars or cutouts.
   - Provide explicit loading skeletons, empty states, and bounded error cards on every screen so missing telemetry or disconnected Tailscale states never cause crashes or layout jumps.
   - Enforce minimum `48.dp` touch targets and `contentDescription` semantics on all interactive controls.

## Verification Steps
1. Verify every Stitch MCP screen is mapped and every route in `NavHost` has an active UI trigger and working back-stack path.
2. Run:
   `.\gradlew.bat testDebugUnitTest assembleDebug --no-daemon`
   and fix all compiler warnings, Compose lint issues, or broken previews.
3. Deploy built APKs with the locked supervisor script:
   `.\Invoke-HermesAdbSupervisor.ps1 -Action Deploy -Module androidApp -Target <OLD_TAILSCALE_IP_3>:5555 -SkipBuild`
   `.\Invoke-HermesAdbSupervisor.ps1 -Action Deploy -Module viewerApp  -Target <A56_TAILSCALE_IP>:5555 -SkipBuild`
4. Output a concise navigation map (every screen and its links) and list of modified files.
```

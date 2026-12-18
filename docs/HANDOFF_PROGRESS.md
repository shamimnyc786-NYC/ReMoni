# RemoteMonitor Hardening & Improvement Handoff Log

**Last Updated (Local):** 2026-11-24 13:25 EST  
**Reference Standard:** `PROJECT_AGENT_CONTEXT.md`  
**Status:** Complete — All 5 hardening tracks, the 2026-11-23 `:androidApp` / `:viewerApp` feature &
fault-fix pass, the 2026-11-24 background camera + adaptive H.264 + ambient audio/posture pass
(commit `895c244`), and the `tactical/` dead-code cleanup pass implemented and verified
(`:androidApp:assembleDebug` -> `KonnectedHost.apk`, `:viewerApp:assembleDebug` ->
`KonnectedMilon.apk`, `:shared:testAndroidHostTest` 254/254, `:androidApp:testDebugUnitTest` 19/19,
`:viewerApp:testDebugUnitTest` 32/32; **305 / 305** passing).

---

## Completed Changes

### Track 1 — SQLCipher Key Lifecycle, WAL Mode, Safe FKs, Sync Atomicity & Driver Leak (DONE)
- **`shared/src@android/storage/AtomicFileOps.kt`** *(NEW)*: Added shared atomic persistence helper (`writeBytesAtomically`, `writeTextAtomically`, `atomicReplace`, `fsyncFile`, `sha256Hex`, `deleteIfSha256Matches`, and `quarantine` into `failed_healed/` with paired `*_YYYYMMDD_HHMMSS_diagnostic.txt`).
- **`shared/src@android/family/DbPassphraseProvider.kt`**: Switched newly created SQLCipher passphrase persistence from async `.apply()` to synchronous `.commit()` with fail-fast check + buffer zeroing on failure.
- **`shared/src@android/family/FamilyDatabaseDriverFactory.kt`**:
  - Confirmed via `javap` on `sqlcipher-android-4.20.0.aar` that `SupportOpenHelperFactory(byte[])` retains the array reference without copying and defaults `enableWriteAheadLogging = false`.
  - Added automatic `migrateLegacyZeroKeyIfNeeded` (`SQLiteDatabase.changePassword(passphrase)`) to seamlessly rekey existing installs that were previously encrypted with `0x00 * 32`.
  - Enabled SQLite WAL mode (`enableWriteAheadLogging = true` + `onConfigure`), `PRAGMA busy_timeout = 5000;`, and `PRAGMA foreign_keys = ON;`.
  - Eagerly opens driver (`driver.execute(null, "SELECT 1", 0)`) inside `try` before `finally { passphrase.fill(0) }`.
- **`shared/src/commonMain/sqldelight/com/example/remotemonitor/family/db/Rooms.sq`**: Converted `upsertRoom` to SQLite 3.18-compatible grouped statement (`INSERT OR IGNORE ...; UPDATE ...;`) so enabling `PRAGMA foreign_keys = ON` does not cascade-wipe `room_static_objects` / `room_label_aliases`.
- **`shared/src/commonMain/sqldelight/com/example/remotemonitor/family/db/FamilyMembers.sq`**: Added `selectWorstTemplateIdsForMemberModality`.
- **`shared/src/family/FamilyInteractionRepository.kt`**:
  - Added `setMetaBatch` transactional helper.
  - Recorded `deleted_templates` tombstones in `enrollTemplate` before evicting worst templates.
  - Fixed `applyRemoteMemberDelete` to call `deleteTemplatesForMember(memberId)`.
  - Guarded `applyRemoteTemplate` on parent member existence (FK-safe).
  - Wrapped `getNodeId()` write in `db.transaction`.
- **`shared/src/sync/SyncEngine.kt` & `SyncJson.kt`**:
  - Sorted `applyBatch` rows in dependency order (`MEMBERS -> TEMPLATES -> MEMBER_TOMBSTONES -> TEMPLATE_TOMBSTONES`).
  - Prevented malformed/failed rows from advancing sync watermarks (`RowApplyOutcome.FAILED`); committed watermarks atomically via `setMetaBatch`.
  - Added `SyncJson.rowsFromJsonLenient`.
- **`viewerApp/.../AdaptiveMemoryStore.kt` & `ViewerClient.kt`**:
  - Reused `ViewerClient.familyRepo` in `launchLegacyMigrationIfNeeded { familyRepo }` (eliminated leaked second SQLCipher driver & `SQLITE_BUSY` contention).
  - Switched `AdaptiveMemoryStore` writes to `AtomicFileOps.writeTextAtomically` and quarantined corrupt `adaptive_memory.json` into `failed_healed/`.
  - Logged `FamilyDatabase` init failures in `ViewerClient`.

### Track 2 — Secrets Lockdown, Crypto Hardening & Android 14+ FGS Crash (DONE)
- **`.gitignore`**: Added `transcribe-settings.json` and `motion-logger/transcribe-settings.json`.
- **`motion-logger/camera_bridge.py`**: Stopped writing plaintext `apiKey` into repo `ROOT / "transcribe-settings.json"` (atomic write via `.tmp` + `fsync` + `os.replace`); upgraded Google speech API fallback from `http://` to `https://`.
- **FreeLLMAPI Unified Key Rotation**: Rotated the previously exposed `unified_api_key` via `POST http://127.0.0.1:31415/api/settings/api-key/regenerate` (verified old key returns HTTP `401` and new key returns HTTP `200` on `/v1/models`), updated gitignored `local.properties` and local agent configs, and left `motion-logger/**/transcribe-settings.json` with `"apiKey": ""`.
- **`shared/src@android/security/SecurePrefsCipher.kt`** *(NEW)*: Tink `AES256_GCM` + Android Keystore preference sealer with transparent `enc_v1:` migration from plaintext.
- **`viewerApp/.../SavedHostStore.kt`**, **`MultiProviderTranscriber.kt`**, **`androidApp/.../HostController.kt`**: Encrypted saved host PINs, all 5 transcriber API keys (clearing legacy plaintext Gemini key), and Host pairing PIN at rest using `SecurePrefsCipher`.
- **`viewerApp/.../ViewerMainActivity.kt`**: Restricted external `EXTRA_PIN` Intent auto-connect to `BuildConfig.DEBUG` only and clamped port range.
- **`viewerApp/src/main/AndroidManifest.xml` & `ViewerWatchdogService.kt`**: Added `CHANGE_NETWORK_STATE` permission for Android 14+ `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` and added automatic fallback to `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` on `SecurityException`.
- **`androidApp/res/xml/data_extraction_rules.xml` & `viewerApp/src/main/res/xml/data_extraction_rules.xml`**: Excluded `database` and `files` from `cloud-backup` and `device-transfer`.
- **`shared/src@android/network/SessionCrypto.kt`**: Added defensive key copy and `SessionSecurityChannel.close()` key zeroization.
- **`androidApp/src/host/HostServer.kt`**:
  - Hardened `accept()` loop against transient errors (backoff + retry instead of permanent silent death; clean `_isRunning`/`startingOrRunning` reset in `finally`).
  - Added per-IP progressive failed-auth lockout (`5` failures -> `30s`..`300s`).
  - Zeroed `securityChannel` on `ClientSession.close()`.

### Track 3 — Silent Correctness Bugs & AI Provider Guardrails (DONE)
- **`shared/src/tracking/ByteTracker.kt`**: Fixed birth-aging (`lostFrames=1` on birth frame) and index-shift bug during `it.remove()` by tracking immutable `track.id`.
- **`shared/src/analysis/TranscriptEnsemble.kt`**: Fixed `roverMerge`/`alignToPivot` (no longer backfills unmatched deletions with pivot tokens; emits voted winner); reconciled `buildGoldFusionPrompt` Rule 3 vs Rule 7 and added prompt-injection delimiters (`<untrusted_hints>`, `<previous_context>`, `<candidate>`).
- **`shared/src/neural/FusionSessionLogger.kt`**: Synchronized `lastVoiceByMember`, recorded `SPEAKER` role + turn deltas, and added `recordSpokenTranscript(...)` (`InteractionType.CONVERSATION`) for FTS5 indexing.
- **`androidApp/src/host/SceneVisionAnalyzer.kt`**: Extracted `runByteTrackAndEmitFaces` so thermal throttling (`skipHeavyPasses`) keeps ByteTrack and face recognition alive.
- **`viewerApp/.../MultiProviderTranscriber.kt`**:
  - Fixed `AudioSpeechGate` bypass on manual captures (`vadPeakProb: Float? = null`, enforces gate strictly when absent).
  - Implemented per-provider circuit breaker (`recordProviderOutcome`: immediate open on `401`/`403`/`402`, rate-limit cooldown on `429`, exponential cooldown after `3` consecutive `5xx`/network/timeout failures; cleared on `saveConfig`).
  - Added `executeProviderAudioWithTimeout` and consistent open-circuit enforcement across `SINGLE`, `FAILOVER`, and parallel modes.
  - Fixed `callNvidiaAudio` dead branch/NVCF routing order and aligned `NVCF-POLL-SECONDS` to `"30"`.
  - Logged `Log.w` when Whisper HTTP 400/422 drops anti-hallucination multipart fields.
  - Added `readStreamBounded` (2 MiB cap) across all HTTP helpers and removed dead `WHISPER_ALLOWED_ENGLISH_ONLY_LANGS`.

### Track 4 — Resilience, Watchdogs, Concurrency, Quarantine & Atomic I/O (DONE)
- **`shared/src@android/neural/OrtSessionManager.kt`**: Added `@Synchronized` to `closeAll()`.
- **`viewerApp/.../H264HardwareDecoder.kt`**: Fixed 32-bit `Int` overflow in YUV bitmap OOM guard (`width.toLong() * height.toLong() > 8_000_000L`).
- **`shared/src/analysis/AdaptiveMemoryEngine.kt`**: Capped `learnedWordSightings` at 512 entries (evicting lowest-count entry).
- **`viewerApp/.../MotionAndAudioExport.kt` & `SnapshotSaver.kt`**: Switched pre-Q writes to `AtomicFileOps.writeBytesAtomically`; fixed MediaStore `IS_PENDING=1` leak on sidecar failure.
- **`androidApp/src/host/AudioStreamer.kt`**: Added 5ms backoff sleep + 40-iteration consecutive zero-read circuit breaker/restart trigger.
- **`androidApp/src/host/ForensicSegmentArchiver.kt`**: Records to `.wav.part`, calls `fd.sync()`, atomically replaces to `.wav`, writes sidecars via `JSONObject` + `AtomicFileOps.writeTextAtomically`, quarantines corrupt partials/sidecars into `failed_healed/`, and adds jittered exponential backoff + 8-failure circuit breaker.
- **`androidApp/src/host/HostController.kt`**: Logged `FamilyDatabase` init failures; `AtomicInteger` for `savedEdgeClipsCount`; conflated `onFacesAnalyzedFrame` via `faceInferenceBusy` + 60s TTL / 64-entry cap on `recentFaceEmbeddings`; lenient sync batch parsing; `OrtSessionManager.closeAll()` on `stopServer()`; split audio/camera watchdog cooldowns + escalating backoff (30s..240s) + 5-failure circuit breaker + stopped-camera recovery (`!cameraStreamer.isStreaming || camStalled`) + startup/6h periodic retention TTL sweep; `AtomicFileOps` for edge clips & diagnostic exports.
- **`viewerApp/.../ViewerClient.kt`**:
  - Tracked and unregistered `NetworkCallback`, serialized network-available reconnects.
  - Wired `fusionSessionLogger?.recordSpokenTranscript(...)`, quarantined failed utterance WAVs into `failed_healed/`, added 5-failure batch circuit breaker (`MAX_CONTINUOUS_TRANSCRIBE_FAILURES`).
  - Fixed `Int` overflow in camera/screen bitmap OOM guards (`toLong()`).
  - Offloaded `onFaceObservationReport`, `onSyncRequest`, and `onSyncBatch` off `readerJob` under `syncDispatchMutex` + `SyncJson.rowsFromJsonLenient`.
  - Serialized `setRetentionDays`, `downloadForensicSegment`, and `finalizeDownloadedForensicSegment` under `forensicStorageLock`; verified sidecar SHA-256 before retention pruning; capped `downloadingSegmentMeta`; quarantined corrupt downloads into `failed_healed/`; `fsyncFile` + `atomicReplace` without deleting `finalWav` first; wrote `JSONObject` sidecar atomically before `ACK_FORENSIC_SEGMENT`.
  - Closed/zeroized `activeSecurityChannel` on socket close and disconnect; added ±25% jitter (`ThreadLocalRandom`) to exponential reconnect backoff.

### Track 5 — Tooling, WSH Ban, `motion-logger/`, Build Parity, Regression Tests & Full Verification (DONE)
- **`PROJECT_AGENT_CONTEXT.md`**: Populated §1 (verified repo paths, SDK/JVM/AGP versions, Python/PowerShell toolchain) and §6 (RemoteMonitor-specific architecture, build commands, and security invariants).
- **WSH / `.vbs` Elimination**: Deleted `tools/widget/Launch-VirtualAdbWidget.vbs` and `tools/widget/Start-VirtualAdbWidget.ps1.bak` (`0` `.vbs`/`.wsf` files remain under `tools/`).
- **PowerShell 7 Tooling Hardening (`tools/`)**:
  - `tools/widget/Install-Widget-Shortcuts.ps1`: Upgraded to PowerShell 7 (`pwsh.exe` targets), replaced `WScript.Shell` COM with native C# `IShellLinkW` (`NativeShortcutCreator`), added `-WhatIf` dry-run support.
  - `tools/widget/Start-VirtualAdbWidget.ps1`: Upgraded to PS 7, fixed `Test-AvdExists` (`\s*` regex) and `$rxMatches` vs `$Matches` collision, per-API variant matching, clean stderr handling, `-WhatIf`, atomic `config.ini` updates, timeout-guarded §8 ADB recovery chain, and jittered exponential backoff.
  - `tools/widget/Restart-And-Debug-RemoteMonitor.ps1` & `tools/debug/Debug-AppsOnDevice.ps1`: Upgraded to PS 7 (`pwsh.exe`), added `-WhatIf`, §8 ADB recovery chain, and APK SHA-256 verification.
  - `tools/widget/README.md` & `tools/widget/SECURE_AGENT_HANDOFF_PROMPT.md`: Updated to AGP `9.5.2`, PS 7 / native `.lnk` workflow, and removed all `.vbs` references.
- **`motion-logger/` Hardening**:
  - Added `motion-logger/.python-version` (`3.14`) and pinned `motion-logger/requirements.txt`.
  - Updated `motion-logger/Start Motion Log.ps1` to prefer `.venv`, avoid unguarded global `pip install`, and apply jittered watchdog restart backoff.
  - Updated `motion-logger/camera-apk/admin-app/build.gradle.kts` (`applicationId`, `minSdk = 26`, `targetSdk = 36`, JVM 17), hardened `admin-app/src/main/AndroidManifest.xml` (`allowBackup="false"`, `networkSecurityConfig`), and added `admin-app/src/main/res/xml/network_security_config.xml` (loopback-only cleartext).
- **Root Build, Packaging & Hygiene**:
  - `gradle/libs.versions.toml`: Set `android-minSdk = "26"`; kept `android-compileSdk = "37"` / `targetSdk = "37"` (required by AGP `9.5.2`, `androidx-activity-compose:1.13.0`, and `camerax:1.7.0`).
  - Standardized JVM 17 across `shared/build.gradle.kts`, `androidApp/build.gradle.kts`, and `viewerApp/build.gradle.kts`; removed `compose-hot-reload-runtime-api` from `shared/build.gradle.kts`.
  - Enabled `buildConfig = true` in `androidApp/build.gradle.kts`, added `ndk.abiFilters` to `viewerApp/build.gradle.kts`, and guarded `StrictMode` behind `if (BuildConfig.DEBUG)` in `androidApp/src/App.kt` and `viewerApp/.../ViewerApplication.kt`.
  - Populated concrete R8/ProGuard keep rules in `androidApp/proguard-rules.pro` and `viewerApp/proguard-rules.pro`.
  - Removed unused `androidx.core.net.toUri` import in `androidApp/src/host/AppInventoryManager.kt`; updated stale root `README.md`.
- **Regression Unit Tests Added**:
  - `shared/test@android/tracking/ByteTrackTest.kt`: Verifies newborn track `lostFrames == 0` and simultaneous expiry + aging without index shift.
  - `shared/test/TranscriptEnsembleTest.kt`: Verifies `roverMerge` real disagreement / no pivot backfill on deletions and `buildGoldFusionPrompt` XML delimiters + prompt-injection boundary rule.
  - `shared/test@android/family/FamilyDatabaseTest.kt`: Verifies `upsertRoom` with `PRAGMA foreign_keys = ON` preserves child rows and `enrollTemplate` eviction records `deleted_templates` tombstones.
  - `shared/test@android/sync/SyncEngineTest.kt`: Verifies out-of-order `[TEMPLATES, MEMBERS]` batch with FKs ON, remote member delete cleaning child templates, and failed rows not advancing watermarks.

---

## Final Verification Scorecard (2026-11-22 04:41 EST)

| Check | Result | Details |
| :--- | :---: | :--- |
| `:shared:testAndroidHostTest` | **PASS** | `223 / 223` tests across 30 suites (`0` failed, `0` errors, `0` skipped) |
| `:androidApp:testDebugUnitTest` | **PASS** | `8 / 8` tests across 1 suite (`0` failed, `0` errors, `0` skipped) |
| `:viewerApp:testDebugUnitTest` | **PASS** | `21 / 21` tests across 1 suite (`0` failed, `0` errors, `0` skipped) |
| **Total Unit Tests** | **PASS** | **`252 / 252` passing** (`BUILD SUCCESSFUL`) |
| `:androidApp:assembleDebug` | **PASS** | `158.36 MB` (`166,054,158` B), SHA-256 `BA13A9B1F244E5A6764FF535F964F78178C0F61B8B19B5A113E0C00B6A86113E` |
| `:viewerApp:assembleDebug` | **PASS** | Rebuilt with rotated FreeLLMAPI key in `BuildConfig.DEFAULT_FREELLMAPI_API_KEY` |
| FreeLLMAPI Key Rotation | **PASS** | Old key returns HTTP `401`; rotated key returns HTTP `200` on `http://127.0.0.1:31415/v1/models` |
| PowerShell 7.7.0 AST Parse + `-WhatIf` | **PASS** | All 5 `.ps1` scripts parsed cleanly; `Install-Widget-Shortcuts.ps1 -WhatIf` compiled C# `IShellLinkW` and printed dry-run targets |
| WSH / `.vbs` Audit (`tools/`) | **PASS** | `0` `.vbs` / `.wsf` files remain |
| `python -m py_compile` | **PASS** | `motion-logger/camera_bridge.py` exit code `0` (Python 3.14.7) |
| ADB Device Check | **PASS** | `<OLD_TAILSCALE_IP_4>:5555` (`device`) and `emulator-5554` (`device`) online |

---

## 2026-11-23 — `:androidApp` (KonnectedHost) Galaxy A56 Runtime Fault Bugfix Pass (DONE)

**Fault Log Source:** `reports/a56_fault_20261123_224701.txt`  
**Scope Discipline:** Modified **ONLY 4 files** in `:androidApp` (zero edits to `:viewerApp`, `motion-logger/`, Stitch UI files, `HostServer.kt`, `H264HardwareEncoder.kt`, `AudioStreamer.kt`, or `ForensicSegmentArchiver.kt`; zero `StrictMode.allowThreadDiskReads()` hacks; zero `dataSync` FGS types).

### Resolved Runtime Faults
1. **Prevent `MainActivity` recreation on orientation changes**
   - **`androidApp/src/AndroidManifest.xml`**: Declared `android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize"` on `.MainActivity` so Compose reacts to orientation/inset updates without tearing down the Activity, CameraX sessions, or SurfaceFlinger layers.
2. **Eliminate `StrictMode` main-thread disk & crypto I/O**
   - **`androidApp/src/host/TelemetryCollector.kt`**: Added `suspend fun collectAsync(...) = withContext(Dispatchers.IO) { collect(...) }` while preserving synchronous `collect(...)` for existing IO-thread callers (`HostServer.onInitialSnapshot`).
   - **`androidApp/src/host/HostController.kt`**:
     - Converted `hostPrefs` and `forensicArchiver` to `by lazy` so neither triggers main-thread disk I/O during `HostController.<init>`; initialized `forensicArchiver` on `Dispatchers.IO` and dispatched `setForensicArchiveEnabled()` onto `Dispatchers.IO`.
     - Replaced synchronous `loadOrCreatePairingPin()` and `FrameSocket.getLocalIpv4Addresses()` in `HostController.<init>` with lock-separated async PIN loading (`pinIoLock`, `pinStateLock`, `pinGeneration`): `init` launches `ensurePairingPinLoaded()` on `Dispatchers.IO`, `HostServer.pairingTokenProvider` invokes `resolvePairingPinBlocking()` (on `HostServer`'s `Dispatchers.IO` client thread so immediate viewer connections block until the PIN loads and never see `""` / bypass auth), and `regeneratePairingPin()` updates in-memory state immediately and persists atomically on `Dispatchers.IO` without init clobbering.
     - Wrapped `hostPrefs.edit` in `setRetentionTtlDays()` in `withContext(Dispatchers.IO)`.
     - Dispatched `refreshTelemetryLocal()` and `publishImmediateTelemetry()` onto `Dispatchers.IO` using `collectSnapshotAsync()` with lock-free coalescing (`immediateTelemetryPending` / `immediateTelemetryRunning`) so `CameraStreamer.emitStatus` and UI toggles never execute `StatFs`/proc/thermal reads on the main thread.
3. **Explicit initial Foreground Service type in `HostMonitorService`**
   - **`androidApp/src/host/HostMonitorService.kt`**:
     - Added `@Volatile private var foregroundPromoted: Boolean = false` (reset in `onDestroy()` and `stopForegroundAndSelf()`).
     - Lowered API gate from `>= 35` to `>= Build.VERSION_CODES.UPSIDE_DOWN_CAKE` (API 34+).
     - Explicitly calls `ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)` on initial start before dynamically OR'ing `CAMERA`, `MICROPHONE`, and `MEDIA_PROJECTION` when active (checking `CAMERA` / `RECORD_AUDIO` runtime permissions and falling back to `SPECIAL_USE` on `SecurityException`; never using `dataSync`).

### Verification Scorecard (2026-11-23 23:08 EST)

| Gate | Result | Details |
| :--- | :---: | :--- |
| Static Analysis (`studio_analyze_file`) | **PASS** | 0 errors, 0 new warnings across all 4 modified files |
| `:androidApp:assembleDebug` | **PASS** | Gradle Tooling API (`7s`); APK `166,585,212` bytes, SHA-256 `4db3bfdef44c46741909ad21cb3a338ccc8a713fb68d5f665cc8cf43e29c3cd7` |
| `:shared:testAndroidHostTest` | **PASS** | `246 / 246` passing (`0` failed, `0` skipped) |
| `:androidApp:testDebugUnitTest` | **PASS** | `8 / 8` passing (`0` failed, `0` skipped; no Windows file locking) |
| Hygiene Audit (`studio_grep` / `studio_find_files`) | **PASS** | `0` `TODO`/`FIXME`/`HACK`/`NotImplementedError`/`allowThreadDisk`/`dataSync` code matches, `0` leaked secrets, `0` `.tmp`/`.part`/`.bak` files in `androidApp/src` |
| Live ADB Verification — Galaxy S22 Ultra (`adb-R5CRC2648TF-ZTGPRo._adb-tls-connect._tcp`) | **PASS** | Installed `4db3bfde...`, cold start (`1020ms`), verified async PIN load (`909 - 008`), `Rotate PIN`, `720p` toggle, and `Restart Host Daemon` (`HostServer bound on 0.0.0.0:8765`). **0** `com.shamim.remotemonitor` `StrictMode` violations (only 3rd-party ONNX Runtime & Samsung `IdsController`), **0** `ForegroundServiceTypeLoggerModule` / `does not have any types` warnings in `system` logcat, **0** app crashes in `crash` buffer |
| Remote ADB Install — Galaxy A56 (`<OLD_TAILSCALE_IP_4>:5555`) | **BLOCKED (WAN Stream Drop)** | `SM_A566B` online (`device`, `0` lines in `crash` buffer); `rea:install_adb_package` streamed install of 166 MB APK over international Tailscale TCP dropped at 63s (`Performing Streamed Install`, `exit_code=1`). Deploy manually via `adb -s <OLD_TAILSCALE_IP_4>:5555 install -r --no-streaming` |

> **Note on Gradle `--no-daemon`**: `studio_gradle_build` uses the Android Studio Gradle Tooling
> API, which rejects `--no-daemon`. For standalone Windows PowerShell runs, use
>
`.\gradlew.bat :androidApp:assembleDebug :viewerApp:assembleDebug :shared:testAndroidHostTest :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest --no-daemon`.

---

## 2026-11-24 — Commit Scope Reconciliation & Code-Review Fix Pass (DONE)

**Scope Note:** Commit `ff0de05` expanded beyond the 4-file A56 fault-log pass above to include
`:androidApp` background-camera/H.264/tactical UI changes, `:viewerApp` Glance status widget &
viewer fixes, custom debug APK filenames (`KonnectedHost.apk` / `KonnectedMilon.apk`), and `:shared`
cleanup. The following review fixes were applied on top:

1. **`androidApp/src/host/BackgroundCameraPolicy.kt` & `HostController.kt`**: Replaced the shared
   `cameraStartInFlight` boolean with request-scoped `CameraRequestTracker` tokens so superseded or
   canceled camera requests cannot clear in-flight status or clobber active streaming state.
2. **`androidApp/src/host/BackgroundCameraPolicy.kt` & `HostMonitorService.kt`**: Extracted
   `resolveApi34ForegroundPromotion()` so failed API 34+ background FGS upgrades preserve
   already-granted `CAMERA`/`MICROPHONE` capabilities instead of downgrading to `SPECIAL_USE`.
3. **`viewerApp/.../ViewerMainActivity.kt`**: Stopped forwarding `connectTrigger` / `initialHost` /
   `initialPort` to `DevicesRoute` and `ViewerScreen`, guarded initial `applyIntent(intent)` with
   `savedInstanceState == null`, and consumed `ACTION_WIDGET_LIVE_VIEW`, `EXTRA_HOST`, `EXTRA_PORT`,
   `EXTRA_PIN`, and alert extras to prevent duplicate or replayed connects.
4. **`androidApp/build.gradle.kts` & `viewerApp/build.gradle.kts`**: Parameterized
   `deployKonnectedHost` and `deployKonnectedMilon` via Gradle/`local.properties` (`deploy.host.*` /
   `deploy.viewer.*`), checked `getprop` exit codes, removed the no-op `pm list packages` command,
   added `--no-streaming`, and guarded variant/ABI APK filenames (`KonnectedHost.apk` /
   `KonnectedMilon.apk` for debug universal, suffixed for other variants/splits).
5. **Cleanup & Tests**: Removed stray leading whitespace in `SecurePrefsCipher.kt`, confirmed unused
   accessibility strings removed from `androidApp/res/values/strings.xml`, added unit tests in
   `BackgroundCameraPolicyTest.kt`, and reconciled `PROJECT_STATE.md` / `docs/HANDOFF_PROGRESS.md`.
   *(Unreferenced duplicate `androidApp/src/ui/screens/tactical/` deleted in the 2026-11-24 cleanup
   pass below.)*

### Verification Scorecard (2026-11-24)

| Gate                            |  Result  | Details                                                       |
|:--------------------------------|:--------:|:--------------------------------------------------------------|
| `:androidApp:assembleDebug`     | **PASS** | Output `androidApp/build/outputs/apk/debug/KonnectedHost.apk` |
| `:viewerApp:assembleDebug`      | **PASS** | Output `viewerApp/build/outputs/apk/debug/KonnectedMilon.apk` |
| `:shared:testAndroidHostTest`   | **PASS** | `246 / 246` passing (`0` failed, `0` skipped)                 |
| `:androidApp:testDebugUnitTest` | **PASS** | `19 / 19` passing (`0` failed, `0` skipped)                   |
| `:viewerApp:testDebugUnitTest`  | **PASS** | `25 / 25` passing (`0` failed, `0` skipped)                   |

---

## 2026-11-24 — `:androidApp` Background/Locked `Start Camera` Reliability Fix & Live Two-Phone Verification (DONE)

**Problem Source:** `RemoteMonitor_Diagnostics_20261124_011146.md` — `KonnectedHost`
(`com.shamim.remotemonitor` on Galaxy A56 `SM-A566B`, `<OLD_TAILSCALE_IP_4>:8765`) streamed live audio
over Tailscale while remote `Start Camera` commands repeatedly failed with
`Host screen is locked or backgrounded - wake/open Host app to start camera`.  
**Scope Discipline:** Edited ONLY `:androidApp` camera start / FGS / wake-lock / watchdog /
command-ACK files + `:androidApp` unit tests + handoff docs (`0` edits to `:viewerApp`,
`motion-logger/`, `Deploy-Apps.ps1`, or Stitch UI; preserved `com.shamim.remotemonitor`,
`KonnectedHost.apk`, port `8765`, `X-Motion-Token`, and `SM-A566B` guard).

### Implemented Changes (`:androidApp`)

1. **Allow Foreground-Service Camera Start When Locked or Backgrounded**
    - **`androidApp/src/host/BackgroundCameraPolicy.kt`**: Added pure `resolveStartRoute(...)`,
      `computeForegroundServiceMask(...)`, `resolveApi34ForegroundPromotion(...)`,
      `classifyCameraOpenError(...)`, `shouldTriggerCameraWatchdogRecovery(...)`, and
      `CameraRequestTracker`.
    - **`androidApp/src/host/CameraStreamer.kt`**: Replaced the hard locked/backgrounded rejection
      with `BackgroundCameraPolicy.resolveStartRoute(...)`, permitting background CameraX/Camera2
      start whenever `HostMonitorService` holds `FOREGROUND_SERVICE_TYPE_CAMERA` and `CAMERA`
      permission is granted while preserving explicit errors for missing permission, inactive
      service, and real Camera2/HAL conflicts (`CAMERA_IN_USE`, `MAX_CAMERAS_IN_USE`,
      `CAMERA_DISABLED`, `CAMERA_DISCONNECTED`, `CAMERA_ERROR`, `SecurityException`).
2. **Foreground Service Type & Wake-Lock Safety (API 29–37 / Android 17)**
    - **`androidApp/src/host/HostMonitorService.kt`**: Added 10s-bounded `PARTIAL_WAKE_LOCK`
      (`RemoteMonitor:FgsPromote`, released in `finally`), delegated FGS mask calculation to
      `BackgroundCameraPolicy.computeForegroundServiceMask(...)`
      (`SPECIAL_USE | CAMERA | MICROPHONE`, never `dataSync`), preserved granted `CAMERA`/
      `MICROPHONE` capabilities on failed background upgrades via
      `resolveApi34ForegroundPromotion(...)`, and exposed `hasCameraFgsCapability`.
    - **`androidApp/src/host/CameraStreamer.kt` & `HostController.kt`**: Added 15s-bounded
      `PARTIAL_WAKE_LOCK`s (`RemoteMonitor:CameraInit` / `RemoteMonitor:CameraStart`, released in
      `finally`) and `ensureCameraForegroundServiceReady()` (refreshes/starts `HostMonitorService`
      and waits up to 400ms for camera FGS capability before opening the camera).
3. **Aligned Watchdog & Command ACK**
    - **`androidApp/src/host/CameraStreamer.kt` & `HostController.kt`**: Returned positive
      `"Camera started: ..."` / `"Camera started (Camera2): ..."` ACKs without requiring screen
      unlock, reset stale `lastFrameElapsedMs` across stop/start, tracked request-scoped in-flight
      camera starts via `CameraRequestTracker`, and gated Watchdog camera recovery through
      `shouldTriggerCameraWatchdogRecovery(...)` (12s startup grace, stale-frame protection,
      exponential backoff, and 5-failure circuit breaker).
4. **Unit Tests**
    - **`androidApp/test/BackgroundCameraPolicyTest.kt`**: Added 11 unit tests verifying
      locked/background service FGS routing, screen-off preference, Camera2 fallback, missing
      `CAMERA` permission and Camera2/OS exception classification, API 30/34/37 FGS masks (zero
      `dataSync`), request tracker isolation, Watchdog grace/backoff/circuit-breaker gating, and
      live `HostServer` `CommandAction.START_CAMERA` wire ACK round-trip.

### Verification Scorecard (2026-11-24 12:51 EST)

| Gate                                                                                                                                                     |  Result  | Details                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|:---------------------------------------------------------------------------------------------------------------------------------------------------------|:--------:|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `.\gradlew.bat :androidApp:testDebugUnitTest :androidApp:assembleDebug --no-daemon --no-configuration-cache`                                             | **PASS** | `EXIT=0` (`BUILD SUCCESSFUL in 16s`); **0** Kotlin code edits after this run (docs only)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `:androidApp:testDebugUnitTest`                                                                                                                          | **PASS** | **`19 / 19` passing** (`BackgroundCameraPolicyTest` `11/11`, `HostServerAndTelemetryTest` `8/8`, `0` failed, `0` skipped)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Output APK Guard (`androidApp\build\outputs\apk\debug\`)                                                                                                 | **PASS** | ONLY `KonnectedHost.apk` (`166,914,427` B, SHA-256 `A309CCEE40929085DC9CA7F52DC4C98CF3431F8E68EF5F65B51FAE0B7943DBC3`) + `output-metadata.json` (`411` B)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Hygiene Audit (`:androidApp`)                                                                                                                            | **PASS** | `0` `TODO`/`FIXME`/`HACK`/`NotImplementedError` hits, `0` `.tmp`/`.part`/`.bak` files, `0` plaintext secrets, `.gitignore` covers secret files                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| Live Two-Phone Verification — Galaxy A56 (`<OLD_TAILSCALE_IP_4>:5555`, `SM-A566B`, Android 17 / SDK 37) ↔ Galaxy S22 Ultra (`192.168.1.242:5555`, `SM-S908U1`) | **PASS** | Deployed with `SM-A566B` guard (`lastUpdateTime=2026-11-24 23:48:48`). With A56 backgrounded + screen off (`mWakefulness=Dozing`), `HostMonitorService` held `isForeground=true foregroundId=1001 types=0x400000C0` (`SPECIAL_USE \| CAMERA \| MICROPHONE`) on `*:8765`. Remote camera start ACK'd in `473ms` (`Camera started: ID 2 · Rear Ultra-Wide 14mm (Med, Auto Boost, background)`), `c2.exynos.h264.encoder` (`480x640 @ 358 kbps, 10fps`) emitted 600+ encrypted `CAMERA_H264` frames, and S22 `c2.qti.avc.decoder` rendered live room video (`5.0 fps • 33 KB`) with live audio & `MultiTranscriber` (`FreeLLMAPI whisper-1` + `NVIDIA nemotron-3-nano-omni-30b-a3b-reasoning`). **0** locked-screen rejections, **0** false Watchdog recoveries, **0** crashes on both devices |

---

## 2026-11-24 — Adaptive H.264 Stabilization, Nighttime Cricket/Posture Heuristics (`895c244`) & `tactical/` Dead-Code Cleanup (DONE)

### Implemented Changes
1. **H.264 Adaptive Streaming Stabilization (commit `895c244`)**
   - **`shared/src/analysis/AdaptiveStreamController.kt` & `shared/test/AdaptiveStreamControllerTest.kt`**: Added asymmetric RTT enter/exit hysteresis (`L1`: `240/190 ms`, `L2`: `520/400 ms`, `L3`: `900/720 ms`), kept `L2` width cap at `StreamQuality.MEDIUM.cameraMaxWidth` (`540px`) so `L1 ↔ L2` adapts bitrate and FPS in-place with zero `MediaCodec` restarts, and added `stabilizeCameraWidth` (`resolutionRecoveryHoldMs >= 30s`) while preserving immediate manual `requestedQuality` overrides (+3 regression tests).
   - **`androidApp/src/host/H264HardwareEncoder.kt`**: Passed `timeoutUs` directly into `dequeueOutputBuffer(bufferInfo, timeoutUs)` so `INFO_OUTPUT_FORMAT_CHANGED`/CSD waits `STEADY_DEQUEUE_TIMEOUT_US` for the immediately following IDR frame; marked `loggedFirstEncodedPacket` on the first non-config frame.
   - **`viewerApp/.../H264HardwareDecoder.kt`**: Scoped cached `lastCsd` to `(lastCsdWidth, lastCsdHeight)` so resolution changes never replay stale SPS/PPS.
2. **Nighttime Cricket Filtering, Posture & Distant Speaker Heuristics (commit `895c244`)**
   - **`shared/src/analysis/AudioDsp.kt`**, **`HysteresisSpeechVad.kt`**, **`TranscriptEnsemble.kt`**, **`AmbientDriftObserver.kt`**, **`AlertRuleEngine.kt`**, **`AdaptiveMemoryEngine.kt`**, **`AudioSourceAndSpeakerClassifier.kt`**, **`EdgeAcousticPreFilter.kt`**, **`DistilledHintsEngine.kt`**: Cascaded 4th-order `4 kHz` Butterworth low-pass filtering after the `115 Hz` high-pass, filtered VAD energy/ZCR/noise-floor to `80–4000 Hz`, rejected pure cricket clips while preserving quiet distant speech via `voicedLowZcrFrames`, suppressed steady nighttime cricket alert spam, and updated audio/fusion prompts & distant-speaker corroboration.
   - **`shared/src/analysis/PostureHeuristic.kt`** *(NEW)*, **`shared/src/neural/NeuralModels.kt`**, **`androidApp/src/host/SceneVisionAnalyzer.kt`**, **`viewerApp/.../FaceLabelDialog.kt`**: Added pure-Kotlin posture classifier (`|rollDeg| >= 35°`, closed eyes, horizontal person aspect ratio, calm bed/pillow/blanket scene labels) and preserved `"(laying down)"` / `"(resting)"` labels on recognized face HUD boxes.
3. **Dead-Code, StreamHub Telemetry & Git Hygiene Cleanup (post-`895c244`)**
   - Verified zero references to `com.shamim.remotemonitor.ui.screens.tactical` across all Kotlin/Java/XML/Gradle files and deleted the unreferenced duplicate `androidApp/src/ui/screens/tactical/` directory (5 duplicate files superseded by `androidApp/src/ui/screens/host/`).
   - Wired real `droppedVideoFrames`, `pendingVideoFrames`, `effectiveBitrateKbps`, and `effectiveFps` into `HostUiState` (`HostController.kt`) and `StreamHubScreen.kt` (**0** `TODO`/`FIXME`/`HACK` markers remain across `androidApp/src`, `viewerApp/src/main`, and `shared/src`).
   - Added `.cxx/` and `**/.cxx/` to `.gitignore`, untracked `local.properties` and `androidApp/.cxx/` from the Git index via `git rm --cached` (preserving both on disk), and removed the empty `New Text Document.txt`.

### Verification Scorecard (2026-11-24 13:31 EST)

| Gate | Result | Details |
| :--- | :---: | :--- |
| Full Suite (`:androidApp:assembleDebug :viewerApp:assembleDebug :shared:testAndroidHostTest :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest --no-daemon`) + post-edit `:androidApp:assembleDebug :androidApp:testDebugUnitTest --no-daemon` | **PASS** | `EXIT=0` (`31s` full suite + `21s` `:androidApp` re-verify); **0** Kotlin/Java/Gradle edits after the last run (docs only) |
| `:shared:testAndroidHostTest` | **PASS** | `254 / 254` passing across 32 suites (`0` failed, `0` errors, `0` skipped) |
| `:androidApp:testDebugUnitTest` | **PASS** | `19 / 19` passing across 2 suites (`0` failed, `0` errors, `0` skipped) |
| `:viewerApp:testDebugUnitTest` | **PASS** | `32 / 32` passing across 1 suite (`0` failed, `0` errors, `0` skipped) |
| **Total Unit Tests** | **PASS** | **`305 / 305` passing** (`0` failed, `0` errors, `0` skipped) |
| Output APK Guard (`androidApp` & `viewerApp`) | **PASS** | `KonnectedHost.apk` (`166,826,462` B, SHA-256 `7250F693F2ED59FCDBEEEC61E837C2410A8C35588B9C50B7937C7A9292FD6C7A`); `KonnectedMilon.apk` (`131,426,027` B, SHA-256 `7385FE8605622B07C145E777F42CF1198313BFDE18C055A232C55D0E3D473E0F`); only target APK + `output-metadata.json` in each debug folder |
| Live Two-Phone Stability (`SM-A566B` ↔ `SM-S908U1`) | **PASS** | 7+ minutes continuous encrypted `CAMERA_H264` streaming (`#3450+` frames) across `301–437 ms` Forensic Sync RTT: **0** encoder reconfigures, **0** decoder teardowns, **0** crashes on both phones |
| Hygiene Audit | **PASS** | `0` `TODO`/`FIXME`/`HACK`/`NotImplementedError`, `0` `.tmp`/`.part`/`.bak` files, `0` plaintext secrets in tracked index, `0` `dataSync` usages; `local.properties` & `androidApp/.cxx/` untracked & gitignored (note: rotate keys / scrub history if pushing `origin/main` to a shared/public remote since older commits `6a41ddd`/`e1afdbf` still contain `local.properties`) |


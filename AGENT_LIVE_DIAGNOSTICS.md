# RemoteMonitor — Live Systems & Connection Diagnostic Report

**Generated:** 2026-11-27 00:38:00 UTC  
**Project:** RemoteMonitor (Multi-Module Android Agent & Viewer System)  
**Modules:** `:androidApp` (KonnectedHost), `:viewerApp` (KonnectedMilon), `:shared` (KMP Core)  

---

## 1. System & Architecture Overview

| Module | App Name | Package ID | Primary Target / Serial | Ports | Role |
|---|---|---|---|---|---|
| `:androidApp` | **KonnectedHost** | `com.shamim.remotemonitor` | Galaxy A56 (`SM-A566B`) / Emulator | `8765` (TCP Server), `8766` (UDP LAN) | Foreground Agent & Sensor Server |
| `:viewerApp` | **KonnectedMilon** | `com.shamim.remotemonitor.viewer` | Galaxy S22 Ultra (`SM-S908U1`) / Emulator | Client | Stream Hub, Remote Control & HUD |
| `:shared` | **Core Protocol & DSP** | `com.shamim.remotemonitor.shared` | Cross-platform | N/A | WireCodec, SessionCrypto, Audio Dsp, Motion Tracking |

---

## 2. Network Transport & Connection Failover Matrix

### 2.1 Endpoint Resolution & Alias Fallback
- **Tailscale CGNAT Range**: Matches `100.64.0.0/10` (`100.64.x.x` – `100.127.x.x`).
- **Active Tailscale Mesh IPs**:
  - `<A56_TAILSCALE_IP>`, `<OLD_TAILSCALE_IP_2>` (Galaxy A56 Host)
  - `<EMULATOR_TAILSCALE_IP>` (Android Emulator `sdk_gphone64_x86_64` Host)
  - `<S22U_TAILSCALE_IP>` (Galaxy S22 Ultra Viewer)
  - `<WORKSTATION_TAILSCALE_IP>` (Windows Workstation)
- **MagicDNS Alias Handling**: `android-device` and `android-device.tailscale.net` automatically expand to include verified Tailscale IPv4 addresses (`<A56_TAILSCALE_IP>`, `<OLD_TAILSCALE_IP_2>`, `<EMULATOR_TAILSCALE_IP>`).
- **Emulator Environment Detection**: `isEmulator()` detects Android Emulator hardware (`sdk_gphone64`, `goldfish`, `ranchu`) and injects host loopbacks `<EMULATOR_TAILSCALE_IP>`, `10.0.2.2:8765`, and `127.0.0.1:8765` as high-priority candidates.
- **ADB Reverse Port Bridge**: `adb -s emulator-5554 reverse tcp:8765 tcp:8765` and `tcp:8766 tcp:8766` active.

### 2.2 TCP Socket Hardening
- **Candidate Connect Timeout**: Increased from `3,000ms` to **`8,000ms`** to eliminate premature timeouts over Tailscale DERP relays or high-latency cellular links.
- **ENONET & Stale `netId` Self-Healing**:
  - `ConnectivityManager.NetworkCallback.onLost(network)` executes `cm.bindProcessToNetwork(null)`.
  - When a socket connect throws `ENONET` or `Binding socket to network` (e.g. dead `Network 228`), `ViewerClient` immediately unbinds process network state and falls back to system default socket routing (`SocketFactory.getDefault()`).

---

## 3. Cryptographic Security & Authentication Protocol (`SEC_V1`)

### 3.1 PIN Normalization
- **Central Normalizer**: `AuthHandshake.normalizePin(pin)` converts inputs like `158 - 389` or `028 - 185` to clean 6-digit strings (`158389`, `028185`).
- **Normalizer Implementation**: `pin.replace("-", "").replace(" ", "").trim()`.

### 3.2 Handshake & Session Encryption Flow
1. **Challenge**: Host sends `WireMessage.AuthChallenge(nonce)` with 16-byte random hex nonce.
2. **HMAC Response**: Viewer computes `AuthHandshake.computeHmacHex(normalizedPin, nonce)` and sends `WireMessage.AuthResponse`.
3. **Key Derivation**: Both sides invoke `SessionCrypto.deriveDirectionalKeys(normalizedPin, nonce)`:
   - Stretches clean PIN via PBKDF2-HMAC-SHA256 (210,000 iterations).
   - Generates distinct `hostToViewerKey` and `viewerToHostKey` (AES-256-GCM).
4. **Envelope Framing**: All control commands, H.264 video frames, and 16kHz PCM audio packets transmit inside `FrameType.SECURE_ENVELOPE` with 12-byte GCM IV and 128-bit authentication tag.

---

## 4. Foreground Service & System Persistence Grants

- **Foreground Service Types**: `FOREGROUND_SERVICE_TYPE_SPECIAL_USE | CAMERA | MICROPHONE` (zero `dataSync` usage, compliant with Android 14+ OS limits).
- **Device Admin**: Active admin component `com.shamim.remotemonitor/.host.KonnectedDeviceAdminReceiver`.
- **Accessibility Stay-Alive**: Service component `com.shamim.remotemonitor/.host.KonnectedKeepAliveAccessibilityService`.
- **Power Management**: Whitelisted in `dumpsys deviceidle whitelist +com.shamim.remotemonitor` with `active` standby bucket.

---

## 5. Verification & Test Suite Results

```text
================================================================================
                              BUILD & TEST SUMMARY
================================================================================
  :androidApp:assembleDebug          -> SUCCESS (KonnectedHost.apk)
  :viewerApp:assembleDebug           -> SUCCESS (KonnectedMilon.apk)
  :shared:testAndroidHostTest        -> 268 / 268 PASSED (32 test suites)
  :androidApp:testDebugUnitTest      -> 44 / 44 PASSED (6 test suites)
  :viewerApp:testDebugUnitTest       -> 54 / 54 PASSED (2 test suites)
--------------------------------------------------------------------------------
  TOTAL UNIT TESTS PASSING           -> 366 / 366 PASSED (0 failures, 0 skipped)
================================================================================
```

---

End of Report.

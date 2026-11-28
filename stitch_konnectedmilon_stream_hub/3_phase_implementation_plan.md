# KonnectedMilon & KonnectedHost — 3-Phase Implementation Plan

## Overview
This checklist maps every Stitch design artifact to its target Android Compose module for export and integration.

| Phase | Target Module | Stitch Screens & Artifacts | Goal |
| :--- | :--- | :--- | :--- |
| **Phase A** | `:viewerApp` | `DESIGN.md`, `Host`, `Telemetry`, `Zones`, `Devices`, `Host Details`, `Motion Alerts`, `Settings` | Sync M3 theme tokens + replace the fallback `ViewerMainActivity.kt` tab routing with dedicated Compose screens |
| **Phase B** | `:viewerApp` | `Live Captions`, `S22 Ultra Landscape Split-View`, `Camera Control Drawer`, `Speaker Diarization`, `Transcription Settings`, `Watchdog Alert Triage`, `Forensic Recordings`, `Quick-Status Widget (4×2)` | Wire live stream overlays, S22 Ultra landscape split-view, modals, and the 4×2 home screen widget |
| **Phase C** | `:androidApp` | `Host Control Panel`, `Host Agent Dashboard`, `Pairing & Permissions`, `Sensor Fusion Diagnostics`, `Thermal & Battery Survival` | Upgrade KonnectedHost screens on Galaxy A56 with hardened Tactical Slate Glass contrast and `48.dp` targets |

---

## Phase A — `:viewerApp` Core & M3 Theme Sync
- [x] Sync `DESIGN.md` Material 3 dark mode tokens (`#141218` surface, `#005046` active pill, `#66FFE6` active icon, `#0D0E11` dock)
- [x] `Host` — Featured live preview, Tailscale-to-LAN failover banner, 5 active camera streams, 5-tab bottom bar
- [x] `Telemetry` — Bitrate, RTT, FPS, and frame-drop telemetry cards
- [x] `Zones` — Multi-zone live grid and PTZ controls
- [x] `Devices` — Tailscale & LAN node discovery and pairing status
- [x] `Host Details` — Host hardware, uptime, and stream capabilities
- [x] `Motion Alerts` — Event feed with timestamps and zone filters
- [x] `Settings` — Viewer preferences and alert thresholds

## Phase B — `:viewerApp` Overlays, Modals & Widget
- [x] `Live Captions` — Bilingual Bengali/English caption overlay with speaker pills
- [x] `S22 Ultra Landscape Split-View` — 60/40 live H.264 viewport + `#0D0E11` scrolling bilingual transcript
- [x] `Camera Control Drawer` — Lens hot-swap (`Front`, `Wide`, `Ultrawide`), low-light gain slider, Torch & H.264 bitrate lock
- [x] `Speaker Diarization` — `#292A2D` modal sheet with 48px waveform clip, `#70FFE5` confidence score, and selectable speaker rows
- [x] `Transcription Settings` — `FreeLLMAPI`, `Gemini API`, `Local Whisper` radio cards + Verbatim & VAD toggles
- [x] `Watchdog Alert Triage` — `#292A2D` modal with `2px #FFB4AB` border, `MOTION + SPEECH` badge, and 3 stacked 48dp actions
- [x] `Forensic Recordings` — 48dp filter chips (`All`, `Motion`, `Speech`, `Quarantined`) and WAV/MP4 export cards
- [x] `Quick-Status Widget (4×2)` — `#1B1B1F` Glance widget with `ONLINE • 8765` pill, telemetry chips, and `Live View` CTA

## Phase C — `:androidApp` Tactical Slate Glass (Galaxy A56)
- [x] Sync `design-systems/tactical-slate-glass/DESIGN.md` (`#0B1326` surface, `#171F33` cards, `#3E484F` borders, `#8ED5FF` primary, `#4DE082` listening, `#FFC42F` warning)
- [x] `Host Control Panel` — `HostMonitorService` daemon card, 56dp hardware capture rows, H.264 encoder chips
- [x] `Host Agent Dashboard` — Tailscale/LAN copyable identity card, 2×2 health grid, `#060E20` live agent log
- [x] `Pairing & Permissions` — 6-digit pairing PIN card and Android runtime permission rows
- [x] `Sensor Fusion Diagnostics` — Fused `ACTIVE` presence hero card + IMU Tilt, VAD dB, and Vision Person Count
- [x] `Thermal & Battery Survival` — `#FFC42F` warning header, 56dp survival switches, and `Apply Survival Profile` CTA

# RemoteMonitor Virtual ADB Desktop Widget

Always-active `emulator-5554` desktop widget + 1-click rebuild/install/crash-check
for Windows 11.

## Files

| File | Deploy target |
|---|---|
| `Start-VirtualAdbWidget.ps1` | `C:\Scripts\Start-VirtualAdbWidget.ps1` |
| `Restart-And-Debug-RemoteMonitor.ps1` | `C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1` |
| `Install-Widget-Shortcuts.ps1` | run once (creates Startup + Desktop `.lnk` shortcuts via native `IShellLinkW`, zero WSH/`.vbs`) |

## One-time setup (PowerShell 7+, normal privileges)

```powershell
New-Item -ItemType Directory C:\Scripts -Force
Copy-Item tools\widget\Start-VirtualAdbWidget.ps1 C:\Scripts\
Copy-Item tools\widget\Restart-And-Debug-RemoteMonitor.ps1 C:\Scripts\
pwsh -NoProfile -ExecutionPolicy Bypass -File tools\widget\Install-Widget-Shortcuts.ps1 -WhatIf
pwsh -NoProfile -ExecutionPolicy Bypass -File tools\widget\Install-Widget-Shortcuts.ps1
```

Prerequisite: PowerShell 7+ (`pwsh.exe`) and at least one `google_apis;x86_64` system image installed
(`sdkmanager "system-images;android-35;google_apis;x86_64"` or via SDK Manager).

## Daily use

- **Widget**: starts automatically at logon (Startup `.lnk` shortcut invoking `pwsh.exe -WindowStyle Hidden`). Manual start:
  `pwsh -NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File C:\Scripts\Start-VirtualAdbWidget.ps1`
- **1-click debug**: double-click desktop icon **Restart & Debug RemoteMonitor**,
  or run `pwsh -NoProfile -ExecutionPolicy Bypass -File C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1`

## Verification

```powershell
& "$env:ANDROID_HOME\platform-tools\adb.exe" devices   # expect emulator-5554 device
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s emulator-5554 shell getprop sys.boot_completed  # expect 1
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s emulator-5554 logcat -b crash -d  # expect empty
```

## Design notes

- Single-instance via `Global\RemoteMonitor_VirtualAdbWidget` mutex.
- Fixed `-port 5554` guarantees the `emulator-5554` ADB serial.
- Widget pinned 360x680 bottom-right above the taskbar, `HWND_TOPMOST`.
- Self-healing watchdog uses jittered exponential backoff and ADB recovery (`kill-server -> disconnect -> start-server -> get-state`) and relaunches only the stale `RemoteMonitor_Widget_AVD` QEMU process.

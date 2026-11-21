# RemoteMonitor Virtual ADB Desktop Widget

Always-active `emulator-5554` desktop widget + 1-click rebuild/install/crash-check
for Windows 11.

## Files

| File | Deploy target |
|---|---|
| `Start-VirtualAdbWidget.ps1` | `C:\Scripts\Start-VirtualAdbWidget.ps1` |
| `Launch-VirtualAdbWidget.vbs` | `C:\Scripts\Launch-VirtualAdbWidget.vbs` |
| `Restart-And-Debug-RemoteMonitor.ps1` | `C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1` |
| `Install-Widget-Shortcuts.ps1` | run once (creates Startup + Desktop shortcuts) |

## One-time setup (PowerShell, normal privileges)

```powershell
New-Item -ItemType Directory C:\Scripts -Force
Copy-Item tools\widget\Start-VirtualAdbWidget.ps1 C:\Scripts\
Copy-Item tools\widget\Launch-VirtualAdbWidget.vbs C:\Scripts\
Copy-Item tools\widget\Restart-And-Debug-RemoteMonitor.ps1 C:\Scripts\
powershell -ExecutionPolicy Bypass -File tools\widget\Install-Widget-Shortcuts.ps1
```

Prerequisite: at least one `google_apis;x86_64` system image installed
(`sdkmanager "system-images;android-35;google_apis;x86_64"` or via SDK Manager).

## Daily use

- **Widget**: starts automatically at logon (Startup shortcut). Manual start:
  `wscript.exe C:\Scripts\Launch-VirtualAdbWidget.vbs`
- **1-click debug**: double-click desktop icon **Restart & Debug RemoteMonitor**,
  or run `powershell -ExecutionPolicy Bypass -File C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1`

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
- 15 s watchdog relaunches only the stale `RemoteMonitor_Widget_AVD` QEMU process.

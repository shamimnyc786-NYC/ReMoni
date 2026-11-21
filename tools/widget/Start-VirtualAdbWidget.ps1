#Requires -Version 5.1
<#
.SYNOPSIS
    Always-on-top Virtual ADB desktop widget for RemoteMonitor.

.DESCRIPTION
    Ensures the lightweight RemoteMonitor_Widget_AVD emulator is running on the
    fixed ADB serial emulator-5554, pins it as a compact 360x680 always-on-top
    widget in the bottom-right work area once at startup (unless -FreeWindow),
    then leaves it alone, disables screen
    sleep, and runs a 15-second self-healing watchdog loop. Single-instance via
    a named mutex. Emulator RAM/disk state persists across restarts via
    quickboot snapshots. Use -ColdBoot to ignore the saved snapshot once
    (e.g. after graphics glitches from stale snapshot state).

    Deploy target: C:\Scripts\Start-VirtualAdbWidget.ps1 (launched hidden via
    Launch-VirtualAdbWidget.vbs, auto-started from the Windows Startup folder).
#>

[CmdletBinding()]
param(
    [switch]$FreeWindow,
    [switch]$ColdBoot
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$AvdName = 'RemoteMonitor_Widget_AVD'
$AdbSerial = 'emulator-5554'
$EmulatorPort = 5554
$WidgetWidth = 360
$WidgetHeight = 680
$WatchdogIntervalSec = 15
$BootTimeoutSec = 300
$MutexName = 'Global\RemoteMonitor_VirtualAdbWidget'
$script:pinFailStreak = 0
$script:pinnedOnce = $false

# --- Single-instance guard (named mutex held for the script lifetime) ---
$mutex = New-Object System.Threading.Mutex($false, $MutexName)
$mutexAcquired = $false
try {
    $mutexAcquired = $mutex.WaitOne(0)
} catch [System.Threading.AbandonedMutexException] {
    # Previous watchdog was killed instead of exiting cleanly; ownership passes to us.
    $mutexAcquired = $true
}
if (-not $mutexAcquired) {
    Write-Host 'VirtualAdbWidget watchdog already running - exiting duplicate.' -ForegroundColor Yellow
    exit 0
}

function Resolve-AndroidSdk {
    $candidates = @(
        $env:ANDROID_HOME,
        $env:ANDROID_SDK_ROOT,
        'C:\Users\Shamim\AppData\Local\Android\Sdk'
    )
    foreach ($candidate in $candidates) {
        if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
        $adb = Join-Path $candidate 'platform-tools\adb.exe'
        $emu = Join-Path $candidate 'emulator\emulator.exe'
        $avd = Join-Path $candidate 'cmdline-tools\latest\bin\avdmanager.bat'
        if ((Test-Path $adb -ErrorAction SilentlyContinue) -and (Test-Path $emu -ErrorAction SilentlyContinue)) {
            return [pscustomobject]@{
                SdkRoot  = $candidate
                Adb      = $adb
                Emulator = $emu
                AvdManager = $avd
                SdkManager = (Join-Path $candidate 'cmdline-tools\latest\bin\sdkmanager.bat')
            }
        }
    }
    throw 'Android SDK not found. Set $env:ANDROID_HOME or install to C:\Users\Shamim\AppData\Local\Android\Sdk'
}

function Test-JavaExe($javaHome) {
    if ([string]::IsNullOrWhiteSpace($javaHome)) { return $false }
    try {
        return (Test-Path (Join-Path $javaHome 'bin\java.exe') -ErrorAction SilentlyContinue)
    } catch {
        return $false
    }
}

function Resolve-JavaHome {
    if (Test-JavaExe $env:JAVA_HOME) { return $env:JAVA_HOME }
    $badJavaHome = $env:JAVA_HOME
    $candidates = @(
        'C:\Program Files\Android\Android Studio\jbr',
        (Join-Path ${env:ProgramFiles} 'Android\Android Studio\jbr'),
        $env:JAVA_HOME
    )
    foreach ($candidate in $candidates) {
        if (Test-JavaExe $candidate) {
            $env:JAVA_HOME = $candidate
            if ([string]::IsNullOrWhiteSpace($badJavaHome)) {
                Write-Host "JAVA_HOME was unset - using '$candidate'." -ForegroundColor Yellow
            } else {
                Write-Host "JAVA_HOME '$badJavaHome' is invalid - using '$candidate'." -ForegroundColor Yellow
            }
            return $candidate
        }
    }
    try {
        $onPath = (Get-Command java.exe -ErrorAction SilentlyContinue).Source
        if (-not [string]::IsNullOrWhiteSpace($onPath)) {
            $guessed = (Get-Item (Split-Path (Split-Path $onPath -Parent) -Parent)).FullName
            if (Test-JavaExe $guessed) {
                $env:JAVA_HOME = $guessed
                Write-Host "JAVA_HOME '$badJavaHome' is invalid - using '$guessed' from PATH." -ForegroundColor Yellow
                return $guessed
            }
        }
    } catch { }
    if (-not [string]::IsNullOrWhiteSpace($badJavaHome)) {
        Write-Host "WARNING: JAVA_HOME '$badJavaHome' is invalid and no replacement Java was found. avdmanager/sdkmanager calls may fail." -ForegroundColor Yellow
    }
    return $env:JAVA_HOME
}

function Test-AvdOnDisk {
    $ini = Join-Path $env:USERPROFILE ".android\avd\$AvdName.ini"
    $avdDir = Join-Path $env:USERPROFILE ".android\avd\$AvdName.avd"
    $config = Join-Path $avdDir 'config.ini'
    try {
        return ((Test-Path $ini -ErrorAction SilentlyContinue) -and (Test-Path $avdDir -ErrorAction SilentlyContinue) -and (Test-Path $config -ErrorAction SilentlyContinue))
    } catch {
        return $false
    }
}

function Get-AvdExists($tools) {
    $onDisk = Test-AvdOnDisk
    if (-not (Test-Path $tools.AvdManager -ErrorAction SilentlyContinue)) { return $onDisk }
    $out = ''
    try {
        $out = & $tools.AvdManager list avd 2>&1 | Out-String
    } catch {
        Write-Host "avdmanager list avd failed: $($_.Exception.Message)" -ForegroundColor Yellow
        return $onDisk
    }
    if ($out -match 'ERROR|Exception|requires|not found|invalid directory') {
        Write-Host "avdmanager list avd reported an error; falling back to on-disk check (found=$onDisk)." -ForegroundColor Yellow
        Write-Host ($out.Trim()) -ForegroundColor DarkGray
        return $onDisk
    }
    $escaped = [regex]::Escape($AvdName)
    # Use a pattern that works with CRLF line endings - don't rely on multiline ^
    $pattern = ("\\s*Name:\\s*" + $escaped + "\\s*")
    if ($out -match $pattern) { return $true }
    return $onDisk
}

function Get-BestSystemImage($tools) {
    if (-not (Test-Path $tools.SdkManager -ErrorAction SilentlyContinue)) { return $null }
    $prevEAP = $ErrorActionPreference; $ErrorActionPreference = "Continue"; $installed = & $tools.SdkManager --list_installed 2>&1 | Out-String; $ErrorActionPreference = $prevEAP
    if ($installed -match 'ERROR: JAVA_HOME|invalid directory|Java version 17 or higher') {
        throw "sdkmanager failed - Java problem. Output:`n$($installed.Trim())"
    }
    $matches = [regex]::Matches($installed, 'system-images/android-(\d+)/google_apis(?:_playstore)?/x86_64')
    if ($matches.Count -eq 0) { return $null }
    $bestApi = ($matches | ForEach-Object { [int]$_.Groups[1].Value } | Sort-Object -Descending | Select-Object -First 1)
    $imageVariant = if ($installed -match 'system-images/android-\d+/google_apis_playstore/x86_64') { 'google_apis_playstore' } else { 'google_apis' }
    return "system-images;android-$bestApi;$imageVariant;x86_64"
}

function Set-AvdConfigValue($configPath, $key, $value) {
    $lines = @()
    if (Test-Path $configPath) { $lines = Get-Content $configPath }
    $updated = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match "^\s*$([regex]::Escape($key))\s*=") {
            $lines[$i] = "$key=$value"
            $updated = $true
        }
    }
    if (-not $updated) { $lines += "$key=$value" }
    Set-Content -Path $configPath -Value $lines -Encoding Ascii
}

function Ensure-WidgetAvd($tools) {
    Resolve-JavaHome | Out-Null
    if (Get-AvdExists $tools) {
        Write-Host "AVD '$AvdName' already exists - skipping creation." -ForegroundColor Green
    } else {
        $image = Get-BestSystemImage $tools
        if ([string]::IsNullOrWhiteSpace($image)) {
            throw 'No google_apis;x86_64 system image installed. Install one via sdkmanager first.'
        }
        Write-Host "Creating AVD '$AvdName' with image $image ..." -ForegroundColor Cyan
        $deviceId = 'pixel_7'
        $createOut = 'no' | & $tools.AvdManager create avd -n $AvdName -k $image -d $deviceId --force 2>&1 | Out-String
        Write-Host $createOut
        if ($createOut -match 'Unknown device|invalid device|Error:.*device') {
            $deviceId = 'pixel'
            Write-Host "Device 'pixel_7' not recognized - retrying with '$deviceId' ..." -ForegroundColor Yellow
            $createOut = 'no' | & $tools.AvdManager create avd -n $AvdName -k $image -d $deviceId --force 2>&1 | Out-String
            Write-Host $createOut
        }
        if (Get-AvdExists $tools) {
            Write-Host "AVD '$AvdName' created." -ForegroundColor Green
        } elseif (Test-AvdOnDisk) {
            Write-Host "AVD '$AvdName' files exist on disk but 'avdmanager list avd' does not report it (likely a Java/tooling issue) - continuing with on-disk AVD." -ForegroundColor Yellow
        } else {
            throw "AVD creation failed for '$AvdName'. Output:`n$($createOut.Trim())"
        }
    }
    $configPath = Join-Path $env:USERPROFILE ".android\avd\$AvdName.avd\config.ini"
    $settings = [ordered]@{
        'hw.ramSize'          = '3072'
        'hw.gpu.enabled'      = 'yes'
        'hw.gpu.mode'         = 'host'
        'hw.audioInput'       = 'yes'
        'hw.audioOutput'      = 'yes'
        'hw.camera.back'      = 'virtualscene'
        'hw.camera.front'     = 'emulated'
        'showDeviceFrame'     = 'no'
        'fastboot.forceFastBoot' = 'yes'
    }
    foreach ($entry in $settings.GetEnumerator()) {
        Set-AvdConfigValue $configPath $entry.Key $entry.Value
    }
    Write-Host 'AVD config.ini tuned for lightweight widget use.' -ForegroundColor Green
}

function Get-AdbDeviceState($tools) {
    $out = & $tools.Adb devices 2>$null | Out-String
    foreach ($line in $out -split "`r?`n") {
        if ($line -match "^\s*$([regex]::Escape($AdbSerial))\s+(\S+)\s*$") { return $Matches[1] }
    }
    return $null
}

function Start-WidgetEmulator($tools) {
    Write-Host "Launching emulator '$AvdName' on port $EmulatorPort ..." -ForegroundColor Cyan
    # Snapshots stay enabled so RAM/disk state is saved on exit and restored on relaunch.
    $args = @('-avd', $AvdName, '-port', $EmulatorPort, '-no-boot-anim', '-gpu', 'host')
    if ($ColdBoot) {
        $args += '-no-snapshot-load'
        Write-Host 'ColdBoot requested: ignoring the saved snapshot for this launch (a fresh one is saved on exit).' -ForegroundColor Yellow
    }
    Start-Process -FilePath $tools.Emulator -ArgumentList $args -WindowStyle Minimized | Out-Null
}

function Wait-ForBoot($tools) {
    Write-Host 'Waiting for sys.boot_completed=1 ...' -ForegroundColor Cyan
    $deadline = (Get-Date).AddSeconds($BootTimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $state = Get-AdbDeviceState $tools
        if ($state -eq 'device') {
            $boot = & $tools.Adb -s $AdbSerial shell getprop sys.boot_completed 2>$null |
                Out-String
            if ($boot.Trim() -eq '1') {
                Write-Host 'emulator-5554 booted.' -ForegroundColor Green
                return $true
            }
        }
        Start-Sleep -Seconds 5
    }
    Write-Host 'Boot wait timed out.' -ForegroundColor Red
    return $false
}

function Set-ScreenStayAwake($tools) {
    & $tools.Adb -s $AdbSerial shell settings put system screen_off_timeout 2147483647 *> $null
    & $tools.Adb -s $AdbSerial shell svc power stayon true *> $null
    # Fresh AVDs can boot with media volume at zero; press volume-up a few times.
    for ($i = 0; $i -lt 5; $i++) {
        & $tools.Adb -s $AdbSerial shell input keyevent 24 *> $null
    }
    Write-Host 'Screen sleep disabled and media volume raised on emulator-5554.' -ForegroundColor Green
}

$pinWindowSource = @'
using System;
using System.Runtime.InteropServices;
using System.Text;

public static class WidgetPinner {
    private const int SWP_NOACTIVATE = 0x0010;
    private const uint SPI_GETWORKAREA = 0x0030;
    private static readonly IntPtr HWND_TOPMOST = new IntPtr(-1);

    [StructLayout(LayoutKind.Sequential)]
    private struct RECT { public int Left; public int Top; public int Right; public int Bottom; }

    private delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);

    [DllImport("user32.dll")] private static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll")] private static extern bool SystemParametersInfo(uint uiAction, uint uiParam, ref RECT pvParam, uint fWinIni);

    private static string _match;
    private static IntPtr _found = IntPtr.Zero;

    public static bool PinBottomRight(string titleMatch, int width, int height) {
        _match = titleMatch;
        _found = IntPtr.Zero;
        EnumWindows(EnumCallback, IntPtr.Zero);
        if (_found == IntPtr.Zero) return false;
        RECT work = new RECT();
        if (!SystemParametersInfo(SPI_GETWORKAREA, 0, ref work, 0)) return false;
        int x = Math.Max(work.Left, work.Right - width);
        int y = Math.Max(work.Top, work.Bottom - height);
        return SetWindowPos(_found, HWND_TOPMOST, x, y, width, height, SWP_NOACTIVATE);
    }

    public static bool PinHandleBottomRight(IntPtr hWnd, int width, int height) {
        if (hWnd == IntPtr.Zero) return false;
        RECT work = new RECT();
        if (!SystemParametersInfo(SPI_GETWORKAREA, 0, ref work, 0)) return false;
        int x = Math.Max(work.Left, work.Right - width);
        int y = Math.Max(work.Top, work.Bottom - height);
        return SetWindowPos(hWnd, HWND_TOPMOST, x, y, width, height, SWP_NOACTIVATE);
    }

    private static bool EnumCallback(IntPtr hWnd, IntPtr lParam) {
        if (!IsWindowVisible(hWnd)) return true;
        StringBuilder sb = new StringBuilder(512);
        GetWindowText(hWnd, sb, sb.Capacity);
        if (sb.ToString().IndexOf(_match, StringComparison.OrdinalIgnoreCase) >= 0) {
            _found = hWnd;
            return false;
        }
        return true;
    }
}
'@

function Pin-WidgetWindow {
    if ($FreeWindow) { return }
    try {
        if (-not ([System.Management.Automation.PSTypeName]'WidgetPinner').Type) {
            Add-Type -TypeDefinition $pinWindowSource -Language CSharp | Out-Null
        }
        $pinned = [WidgetPinner]::PinBottomRight($AvdName, $WidgetWidth, $WidgetHeight)
        $via = 'title'
        if (-not $pinned) {
            $found = Get-WidgetEmulatorWindow
            if ($found.Hwnd -ne [IntPtr]::Zero) {
                $pinned = [WidgetPinner]::PinHandleBottomRight($found.Hwnd, $WidgetWidth, $WidgetHeight)
                $via = $found.Via
            } elseif (($found.Candidates.Count -gt 0) -and ([int]$script:pinFailStreak -eq 0)) {
                Write-Host ('Visible windows: ' + (($found.Candidates | Select-Object -First 12) -join ' | ')) -ForegroundColor DarkGray
            }
        }
        if ($pinned) {
            $script:pinFailStreak = 0
            Write-Host "Widget pinned via ${via}: ${WidgetWidth}x${WidgetHeight} bottom-right, always-on-top." -ForegroundColor Green
        } else {
            $script:pinFailStreak = ([int]$script:pinFailStreak) + 1
            if ($script:pinFailStreak -eq 2) {
                Write-Host 'emulator-5554 is online but has NO desktop window to pin. Likely causes: (1) it is embedded in the Android Studio emulator tool window - uncheck Settings > Tools > Emulator > "Launch in a tool window", then kill emulator-5554 so the watchdog relaunches it standalone; (2) it was started with -no-window. It will NOT be killed automatically while you may be debugging on it.' -ForegroundColor Yellow
            } else {
                Write-Host 'Emulator window not found for pinning (will retry next loop).' -ForegroundColor Yellow
            }
        }
    } catch {
        Write-Host "Window pinning failed: $($_.Exception.Message)" -ForegroundColor Yellow
    }
}

function Get-WidgetEmulatorWindow {
    $qemuPids = @{}
    try {
        Get-CimInstance Win32_Process -Filter "Name = 'qemu-system-x86_64.exe'" -ErrorAction SilentlyContinue |
            Where-Object { $_.CommandLine -like "*$AvdName*" } |
            ForEach-Object { $qemuPids[$_.ProcessId] = $true }
    } catch { }
    $cands = @()
    foreach ($p in (Get-Process -ErrorAction SilentlyContinue)) {
        try {
            if ($p.MainWindowHandle -eq [IntPtr]::Zero) { continue }
            $title = $p.MainWindowTitle
            if ([string]::IsNullOrWhiteSpace($title)) { continue }
            $cands += [pscustomobject]@{ Pid = $p.Id; Proc = $p.ProcessName; Hwnd = $p.MainWindowHandle; Title = $title }
        } catch { }
    }
    $hit = $cands | Where-Object { $qemuPids.ContainsKey($_.Pid) } | Select-Object -First 1
    if ($null -ne $hit) { return @{ Hwnd = $hit.Hwnd; Via = "qemu window '$($hit.Title)'" } }
    $hit = $cands | Where-Object { $_.Proc -like 'qemu*' -or $_.Proc -like 'emulator*' } | Select-Object -First 1
    if ($null -ne $hit) { return @{ Hwnd = $hit.Hwnd; Via = "emulator process window '$($hit.Title)'" } }
    $hit = $cands | Where-Object { $_.Title -like "*$AvdName*" } | Select-Object -First 1
    if ($null -ne $hit) { return @{ Hwnd = $hit.Hwnd; Via = "title match '$($hit.Title)'" } }
    return @{ Hwnd = [IntPtr]::Zero; Via = ''; Candidates = @($cands | ForEach-Object { "$($_.Proc)/$($_.Pid): $($_.Title)" }) }
}

function Stop-StaleWidgetQemu {
    $procs = Get-CimInstance Win32_Process -Filter "Name = 'qemu-system-x86_64.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -like "*$AvdName*" }
    foreach ($proc in $procs) {
        Write-Host "Terminating stale QEMU pid $($proc.ProcessId) for '$AvdName' ..." -ForegroundColor Yellow
        try {
            $p = Get-Process -Id $proc.ProcessId -ErrorAction SilentlyContinue
            if ($null -ne $p) {
                $p.CloseMainWindow() | Out-Null
                if (-not $p.WaitForExit(5000)) { Stop-Process -Id $proc.ProcessId -Force }
            }
        } catch {
            Stop-Process -Id $proc.ProcessId -Force -ErrorAction SilentlyContinue
        }
    }
}

function Start-HealthyWidget($tools) {
    Start-WidgetEmulator $tools
    if (-not (Wait-ForBoot $tools)) { return $false }
    Set-ScreenStayAwake $tools
    Start-Sleep -Seconds 2
    Pin-WidgetWindow
    return $true
}

try {
    $tools = Resolve-AndroidSdk
    Write-Host "Android SDK: $($tools.SdkRoot)" -ForegroundColor Cyan
    & $tools.Adb start-server *> $null
    Ensure-WidgetAvd $tools

    $state = Get-AdbDeviceState $tools
    if ($ColdBoot -and ($state -eq 'device')) {
        Write-Host 'ColdBoot requested: terminating the running emulator for a fresh cold boot ...' -ForegroundColor Yellow
        & $tools.Adb -s $AdbSerial emu kill *> $null
        Start-Sleep -Seconds 3
        Stop-StaleWidgetQemu
        $state = $null
    }
    if ($state -ne 'device') {
        Stop-StaleWidgetQemu
        if (-not (Start-HealthyWidget $tools)) {
            throw 'Initial widget launch failed.'
        }
    } else {
        Set-ScreenStayAwake $tools
        Pin-WidgetWindow
    }

    if ($FreeWindow) {
        Write-Host 'FreeWindow mode: the emulator window is left alone - move, resize, or maximize it as you like.' -ForegroundColor Cyan
    }
    Write-Host "Watchdog loop every ${WatchdogIntervalSec}s - emulator-5554 widget active." -ForegroundColor Green
    # Pin once at startup, then leave the window alone so user moves/resizes stick.
    $script:pinnedOnce = ([int]$script:pinFailStreak -eq 0)
    while ($true) {
        Start-Sleep -Seconds $WatchdogIntervalSec
        $state = Get-AdbDeviceState $tools
        if ($state -eq 'device') {
            if (-not $script:pinnedOnce) {
                Pin-WidgetWindow
                if ([int]$script:pinFailStreak -eq 0) { $script:pinnedOnce = $true }
            }
            continue
        }
        Write-Host "emulator-5554 unhealthy (state='$state') - relaunching ..." -ForegroundColor Yellow
        Stop-StaleWidgetQemu
        & $tools.Adb start-server *> $null
        Start-Sleep -Seconds 2
        if (-not (Start-HealthyWidget $tools)) {
            Write-Host 'Relaunch failed - retrying next loop.' -ForegroundColor Red
            $script:pinnedOnce = $false
        } else {
            $script:pinnedOnce = ([int]$script:pinFailStreak -eq 0)
        }
    }
} finally {
    $mutex.ReleaseMutex()
    $mutex.Dispose()
}

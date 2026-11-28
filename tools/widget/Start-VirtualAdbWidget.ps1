#Requires -Version 7.0
<#
.SYNOPSIS
    Always-on-top Virtual ADB desktop widget for RemoteMonitor (PowerShell 7+, zero WSH).

.DESCRIPTION
    Ensures the lightweight RemoteMonitor_Widget_AVD emulator is running on the
    fixed ADB serial emulator-5554, pins it as a compact 360x680 always-on-top
    widget in the bottom-right work area once at startup (unless -FreeWindow),
    then leaves it alone, disables screen sleep, and runs a self-healing
    watchdog loop with jittered exponential backoff and ADB recovery.
    Single-instance via a named mutex. Emulator RAM/disk state persists across
    restarts via quickboot snapshots. Use -ColdBoot to ignore the saved snapshot
    once (e.g. after graphics glitches from stale snapshot state).

    Deploy target: C:\Scripts\Start-VirtualAdbWidget.ps1 (launched hidden via
    pwsh.exe -NoProfile -WindowStyle Hidden -File ..., auto-started from the
    Windows Startup folder .lnk shortcut — zero .vbs/WSH).
#>

[CmdletBinding(SupportsShouldProcess)]
param(
    [switch]$FreeWindow,
    [switch]$ColdBoot
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false

$AvdName = 'RemoteMonitor_Widget_AVD'
$AdbSerial = 'emulator-5554'
$EmulatorPort = 5554
$WidgetWidth = 360
$WidgetHeight = 680
$WatchdogIntervalSec = 15
$MaxBackoffSec = 120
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
    $mutex.Dispose()
    exit 0
}

function Invoke-NativeQuiet {
    param(
        [Parameter(Mandatory)][string]$FilePath,
        [string[]]$Arguments = @(),
        [int]$TimeoutMs = 15000
    )
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $FilePath
    foreach ($arg in $Arguments) {
        [void]$psi.ArgumentList.Add($arg)
    }
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true

    $proc = [System.Diagnostics.Process]::new()
    $proc.StartInfo = $psi
    try {
        [void]$proc.Start()
        $stdoutTask = $proc.StandardOutput.ReadToEndAsync()
        $stderrTask = $proc.StandardError.ReadToEndAsync()
        if (-not $proc.WaitForExit($TimeoutMs)) {
            try { $proc.Kill($true) } catch { }
            return [pscustomobject]@{
                ExitCode = -1
                TimedOut = $true
                Output   = 'Timed out'
            }
        }
        $combined = ($stdoutTask.GetAwaiter().GetResult() + "`n" + $stderrTask.GetAwaiter().GetResult()).Trim()
        return [pscustomobject]@{
            ExitCode = $proc.ExitCode
            TimedOut = $false
            Output   = $combined
        }
    } finally {
        $proc.Dispose()
    }
}

function Invoke-AdbRecovery {
    param(
        [Parameter(Mandatory)]$Tools,
        [Parameter(Mandatory)][string]$Serial
    )
    Write-Host "Running ADB recovery chain for '$Serial' (kill-server -> disconnect -> start-server -> connect -> get-state)..." -ForegroundColor Yellow
    [void](Invoke-NativeQuiet -FilePath $Tools.Adb -Arguments @('kill-server') -TimeoutMs 10000)
    Start-Sleep -Milliseconds 750
    [void](Invoke-NativeQuiet -FilePath $Tools.Adb -Arguments @('start-server') -TimeoutMs 15000)
    if ($Serial -match ':\d+$') {
        [void](Invoke-NativeQuiet -FilePath $Tools.Adb -Arguments @('disconnect', $Serial) -TimeoutMs 8000)
        Start-Sleep -Milliseconds 500
        [void](Invoke-NativeQuiet -FilePath $Tools.Adb -Arguments @('connect', $Serial) -TimeoutMs 10000)
    }
    $stateRes = Invoke-NativeQuiet -FilePath $Tools.Adb -Arguments @('-s', $Serial, 'get-state') -TimeoutMs 8000
    $stateText = $stateRes.Output.Trim()
    Write-Host "ADB get-state after recovery: '$stateText' (exit=$($stateRes.ExitCode))" -ForegroundColor DarkGray
    return ($stateRes.ExitCode -eq 0 -and $stateText -eq 'device')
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
        if ((Test-Path -LiteralPath $adb -ErrorAction SilentlyContinue) -and (Test-Path -LiteralPath $emu -ErrorAction SilentlyContinue)) {
            return [pscustomobject]@{
                SdkRoot    = $candidate
                Adb        = $adb
                Emulator   = $emu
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
        return (Test-Path -LiteralPath (Join-Path $javaHome 'bin\java.exe') -ErrorAction SilentlyContinue)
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
        return ((Test-Path -LiteralPath $ini -ErrorAction SilentlyContinue) -and
            (Test-Path -LiteralPath $avdDir -ErrorAction SilentlyContinue) -and
            (Test-Path -LiteralPath $config -ErrorAction SilentlyContinue))
    } catch {
        return $false
    }
}

function Get-AvdExists($tools) {
    $onDisk = Test-AvdOnDisk
    if (-not (Test-Path -LiteralPath $tools.AvdManager -ErrorAction SilentlyContinue)) { return $onDisk }
    $out = ''
    try {
        $prevEAP = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        try {
            $out = & $tools.AvdManager list avd 2>&1 | Out-String
        } finally {
            $ErrorActionPreference = $prevEAP
        }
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
    # Match AVD Name cleanly across CRLF/LF line endings without double-escaping \s
    $pattern = "\s*Name:\s*$escaped\s*"
    if ($out -match $pattern) { return $true }
    return $onDisk
}

function Get-BestSystemImage($tools) {
    if (-not (Test-Path -LiteralPath $tools.SdkManager -ErrorAction SilentlyContinue)) { return $null }
    $prevEAP = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $installed = & $tools.SdkManager --list_installed 2>&1 | Out-String
    } finally {
        $ErrorActionPreference = $prevEAP
    }
    if ($installed -match 'ERROR: JAVA_HOME|invalid directory|Java version 17 or higher') {
        throw "sdkmanager failed - Java problem. Output:`n$($installed.Trim())"
    }
    # Use a distinct variable name so PowerShell's automatic $Matches variable is never shadowed
    $rxMatches = [regex]::Matches($installed, 'system-images[;/]android-(\d+)[;/](google_apis(?:_playstore)?)[;/]x86_64')
    if ($rxMatches.Count -eq 0) { return $null }
    $bestApi = ($rxMatches | ForEach-Object { [int]$_.Groups[1].Value } | Sort-Object -Descending | Select-Object -First 1)
    # Check variant specifically for $bestApi (never mix API level from one row and variant from another)
    $variantsForBest = $rxMatches |
        Where-Object { [int]$_.Groups[1].Value -eq $bestApi } |
        ForEach-Object { $_.Groups[2].Value }
    $imageVariant = if ($variantsForBest -contains 'google_apis_playstore') { 'google_apis_playstore' } else { 'google_apis' }
    return "system-images;android-$bestApi;$imageVariant;x86_64"
}

function Set-AvdConfigValue($configPath, $key, $value) {
    $lines = @()
    if (Test-Path -LiteralPath $configPath) { $lines = @(Get-Content -LiteralPath $configPath) }
    $updated = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match "^\s*$([regex]::Escape($key))\s*=") {
            $lines[$i] = "$key=$value"
            $updated = $true
        }
    }
    if (-not $updated) { $lines += "$key=$value" }
    $tmpPath = "$configPath.tmp"
    Set-Content -LiteralPath $tmpPath -Value $lines -Encoding Ascii
    Move-Item -LiteralPath $tmpPath -Destination $configPath -Force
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
        if ($PSCmdlet.ShouldProcess($AvdName, "Create AVD using $image")) {
            Write-Host "Creating AVD '$AvdName' with image $image ..." -ForegroundColor Cyan
            $deviceId = 'pixel_7'
            $prevEAP = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            try {
                $createOut = 'no' | & $tools.AvdManager create avd -n $AvdName -k $image -d $deviceId --force 2>&1 | Out-String
                Write-Host $createOut
                if ($createOut -match 'Unknown device|invalid device|Error:.*device') {
                    $deviceId = 'pixel'
                    Write-Host "Device 'pixel_7' not recognized - retrying with '$deviceId' ..." -ForegroundColor Yellow
                    $createOut = 'no' | & $tools.AvdManager create avd -n $AvdName -k $image -d $deviceId --force 2>&1 | Out-String
                    Write-Host $createOut
                }
            } finally {
                $ErrorActionPreference = $prevEAP
            }
            if (Get-AvdExists $tools) {
                Write-Host "AVD '$AvdName' created." -ForegroundColor Green
            } elseif (Test-AvdOnDisk) {
                Write-Host "AVD '$AvdName' files exist on disk but 'avdmanager list avd' does not report it (likely a Java/tooling issue) - continuing with on-disk AVD." -ForegroundColor Yellow
            } else {
                throw "AVD creation failed for '$AvdName'. Output:`n$($createOut.Trim())"
            }
        }
    }
    $configPath = Join-Path $env:USERPROFILE ".android\avd\$AvdName.avd\config.ini"
    $settings = [ordered]@{
        'hw.ramSize'             = '3072'
        'hw.gpu.enabled'         = 'yes'
        'hw.gpu.mode'            = 'host'
        'hw.audioInput'          = 'yes'
        'hw.audioOutput'         = 'yes'
        'hw.camera.back'         = 'virtualscene'
        'hw.camera.front'        = 'emulated'
        'showDeviceFrame'        = 'no'
        'fastboot.forceFastBoot' = 'yes'
    }
    if ((Test-Path -LiteralPath $configPath) -and $PSCmdlet.ShouldProcess($configPath, 'Tune AVD config.ini for widget')) {
        foreach ($entry in $settings.GetEnumerator()) {
            Set-AvdConfigValue $configPath $entry.Key $entry.Value
        }
        Write-Host 'AVD config.ini tuned for lightweight widget use.' -ForegroundColor Green
    }
}

function Get-AdbDeviceState($tools) {
    $res = Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('devices') -TimeoutMs 10000
    if ($res.TimedOut) { return 'timeout' }
    foreach ($line in $res.Output -split "`r?`n") {
        if ($line -match "^\s*$([regex]::Escape($AdbSerial))\s+(\S+)\s*$") { return $Matches[1] }
    }
    return $null
}

function Start-WidgetEmulator($tools) {
    if (-not $PSCmdlet.ShouldProcess($AvdName, "Launch emulator on port $EmulatorPort")) { return }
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
            $bootRes = Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('-s', $AdbSerial, 'shell', 'getprop', 'sys.boot_completed') -TimeoutMs 8000
            if ($bootRes.Output.Trim() -eq '1') {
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
    [void](Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('-s', $AdbSerial, 'shell', 'settings', 'put', 'system', 'screen_off_timeout', '2147483647') -TimeoutMs 8000)
    [void](Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('-s', $AdbSerial, 'shell', 'svc', 'power', 'stayon', 'true') -TimeoutMs 8000)
    # Fresh AVDs can boot with media volume at zero; press volume-up a few times.
    for ($i = 0; $i -lt 5; $i++) {
        [void](Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('-s', $AdbSerial, 'shell', 'input', 'keyevent', '24') -TimeoutMs 5000)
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
    if ($null -ne $hit) { return @{ Hwnd = $hit.Hwnd; Via = "qemu window '$($hit.Title)'"; Candidates = @() } }
    $hit = $cands | Where-Object { $_.Proc -like 'qemu*' -or $_.Proc -like 'emulator*' } | Select-Object -First 1
    if ($null -ne $hit) { return @{ Hwnd = $hit.Hwnd; Via = "emulator process window '$($hit.Title)'"; Candidates = @() } }
    $hit = $cands | Where-Object { $_.Title -like "*$AvdName*" } | Select-Object -First 1
    if ($null -ne $hit) { return @{ Hwnd = $hit.Hwnd; Via = "title match '$($hit.Title)'"; Candidates = @() } }
    return @{ Hwnd = [IntPtr]::Zero; Via = ''; Candidates = @($cands | ForEach-Object { "$($_.Proc)/$($_.Pid): $($_.Title)" }) }
}

function Stop-StaleWidgetQemu {
    $procs = Get-CimInstance Win32_Process -Filter "Name = 'qemu-system-x86_64.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -like "*$AvdName*" }
    foreach ($proc in $procs) {
        if (-not $PSCmdlet.ShouldProcess("PID $($proc.ProcessId)", "Terminate stale QEMU process for '$AvdName'")) {
            continue
        }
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
    if ($WhatIfPreference) { return $true }
    if (-not (Wait-ForBoot $tools)) { return $false }
    Set-ScreenStayAwake $tools
    Start-Sleep -Seconds 2
    Pin-WidgetWindow
    return $true
}

try {
    $tools = Resolve-AndroidSdk
    Write-Host "Android SDK: $($tools.SdkRoot)" -ForegroundColor Cyan
    [void](Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('start-server') -TimeoutMs 15000)
    Ensure-WidgetAvd $tools

    if ($WhatIfPreference) {
        Write-Host 'WhatIf dry-run complete — no destructive actions executed.' -ForegroundColor Cyan
        return
    }

    $state = Get-AdbDeviceState $tools
    if ($ColdBoot -and ($state -eq 'device')) {
        if ($PSCmdlet.ShouldProcess($AdbSerial, 'Terminate running emulator for cold boot')) {
            Write-Host 'ColdBoot requested: terminating the running emulator for a fresh cold boot ...' -ForegroundColor Yellow
            [void](Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('-s', $AdbSerial, 'emu', 'kill') -TimeoutMs 10000)
            Start-Sleep -Seconds 3
            Stop-StaleWidgetQemu
            $state = $null
        }
    }
    if ($state -ne 'device') {
        if ($state -in @('offline', 'unauthorized', 'timeout')) {
            if (Invoke-AdbRecovery -Tools $tools -Serial $AdbSerial) {
                $state = 'device'
            }
        }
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
    Write-Host "Watchdog loop active (base=${WatchdogIntervalSec}s, jittered exponential backoff up to ${MaxBackoffSec}s)." -ForegroundColor Green
    # Pin once at startup, then leave the window alone so user moves/resizes stick.
    $script:pinnedOnce = ([int]$script:pinFailStreak -eq 0)
    $consecutiveFailures = 0
    while ($true) {
        $baseSleep = if ($consecutiveFailures -le 0) {
            $WatchdogIntervalSec
        } else {
            [Math]::Min($WatchdogIntervalSec * [Math]::Pow(2, [Math]::Min($consecutiveFailures, 4)), $MaxBackoffSec)
        }
        $jitteredSleep = [int][Math]::Max(5, [Math]::Round($baseSleep * (0.75 + (Get-Random -Minimum 0.0 -Maximum 0.5))))
        Start-Sleep -Seconds $jitteredSleep

        $state = Get-AdbDeviceState $tools
        if ($state -eq 'device') {
            $consecutiveFailures = 0
            if (-not $script:pinnedOnce) {
                Pin-WidgetWindow
                if ([int]$script:pinFailStreak -eq 0) { $script:pinnedOnce = $true }
            }
            continue
        }
        Write-Host "emulator-5554 unhealthy (state='$state') - attempting ADB recovery before relaunch ..." -ForegroundColor Yellow
        if (Invoke-AdbRecovery -Tools $tools -Serial $AdbSerial) {
            $consecutiveFailures = 0
            Write-Host 'emulator-5554 recovered via ADB restart without relaunching QEMU.' -ForegroundColor Green
            continue
        }
        Stop-StaleWidgetQemu
        [void](Invoke-NativeQuiet -FilePath $tools.Adb -Arguments @('start-server') -TimeoutMs 15000)
        Start-Sleep -Seconds 2
        if (-not (Start-HealthyWidget $tools)) {
            $consecutiveFailures++
            Write-Host "Relaunch failed (streak=$consecutiveFailures) - backing off with jitter." -ForegroundColor Red
            $script:pinnedOnce = $false
        } else {
            $consecutiveFailures = 0
            $script:pinnedOnce = ([int]$script:pinFailStreak -eq 0)
        }
    }
} finally {
    if ($mutexAcquired) {
        try { $mutex.ReleaseMutex() } catch { }
    }
    $mutex.Dispose()
}

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCALRDc71/W7A8ju
# kGJb3mag9JN7vhLLBde1D8TqPFpGyKCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
# iEFMlYaJNqsqMA0GCSqGSIb3DQEBCwUAMCQxIjAgBgNVBAMMGVNoYW1pbSBMb2Nh
# bCBDb2RlIFNpZ25pbmcwHhcNMjYxMTI3MDcyNjA1WhcNMzYxMTI3MDczNjA1WjAk
# MSIwIAYDVQQDDBlTaGFtaW0gTG9jYWwgQ29kZSBTaWduaW5nMIIBIjANBgkqhkiG
# 9w0BAQEFAAOCAQ8AMIIBCgKCAQEAwi8xicwI5sUiFL3P9xT0Il9hbLzmUTDo7dWg
# E13/4F/N4ylFukdpH8+Br12+M8A5vrM3rSVX6BTVjgkhsT3OvtOs5UcxwokxNFOr
# GSP2JMdJVUSqUJ8BjMY9ATXeLpiVHk8uTy22hPgG82STRziEZ2oFhcQWzxE73Y9d
# 4ukwAsgZiIDZwGhyqv5rJthixxRhAveE+6f9effUDQqgDmCWCN5uz1sNxRZSrB9v
# IKoXt+jvGQ54EQP7MXx5t5at/eb0p2UVy33bgQebg3LwpVEJhcIfQi2vCVU7Ie1v
# HOWOAT/WRq0eoIlR2izgqNFHikDwKw8MTfql2vSh11ekwNrQ3QIDAQABo0YwRDAO
# BgNVHQ8BAf8EBAMCB4AwEwYDVR0lBAwwCgYIKwYBBQUHAwMwHQYDVR0OBBYEFNyN
# f9TjtjqCsh/mwYBgvqJPVdzPMA0GCSqGSIb3DQEBCwUAA4IBAQBA7dA6BNFk83Hc
# 96nSYlWYTW+krI8Na0hMOKtRrNZ2XbeoalNkpLIGl1nyJIT2EjnNmHwtI9OBzLnr
# Nmu/O422a2Z5nBk6S7+LGdHuiZHAqusouQKrrhFrLK5uGy5qSVKFLeh2KbnDHZWI
# jkDFEl0+Vbss+r9ecSCgkcHZ/44nBaa3D/MDxlsrKdqCg7JGaAiA+z2HHOpQrdTp
# s68kopii8mWi9dZlc4ucawj9OHmhXDDiOjWNS/KE7w4S6YVt9X1cYzF/YGBJKUJX
# 96UcI9LpjY8sZWkX9YQGBxfFHGX2aHvH9c6/NyAAm910aEUKxPQcZvp55J3wnyWC
# 4scK3qL4MYIB6jCCAeYCAQEwODAkMSIwIAYDVQQDDBlTaGFtaW0gTG9jYWwgQ29k
# ZSBTaWduaW5nAhAX0RPNTP1XiEFMlYaJNqsqMA0GCWCGSAFlAwQCAQUAoIGEMBgG
# CisGAQQBgjcCAQwxCjAIoAKAAKECgAAwGQYJKoZIhvcNAQkDMQwGCisGAQQBgjcC
# AQQwHAYKKwYBBAGCNwIBCzEOMAwGCisGAQQBgjcCARUwLwYJKoZIhvcNAQkEMSIE
# INNXxf75GlEUrUfDJMxbbtyMZNOQe2knRLYW5ev3sDonMA0GCSqGSIb3DQEBAQUA
# BIIBAA6Gnou7dc1NbdmOhdvQ6RXeossdmxgMFPtX8bPslCGuQ/n0v6Evg5EFtBpr
# ufn1jy2biKtFXupKdRj6/1IxEnYLaZXzLbwQFcpa56QrnGcesRV4pzp4WxDW7xY8
# opznlLo0QoKmxGB3h2SEKYiasbcWNWyTUzZZlO76f8XOLcX3uE7RzNSxxrlvB2vm
# Rb0uScOoztqSBAoJ4eaD2DgTyMn47dYsqKINwqebleVs28vKa6MhUuEtqxtisDh9
# nbXNzqe8ji0fKY3us8OhOUE8buMvAWFO5Mnr+K9tIYNqrmH38Ty0Z+HrNPkJFRZS
# JV7zMlbLn+34xWOCcFmzVgJ6Nr8=
# SIG # End signature block

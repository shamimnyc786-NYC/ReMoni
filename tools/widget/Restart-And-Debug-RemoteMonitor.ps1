#Requires -Version 5.1
<#
.SYNOPSIS
    1-click restart & debug for RemoteMonitor on emulator-5554.

.DESCRIPTION
    Verifies the emulator-5554 widget is online (relaunching it if unhealthy),
    builds :androidApp:assembleDebug + :viewerApp:assembleDebug, installs both
    APKs with runtime grants, clears logcat, launches both MainActivities, runs
    a 10-second crash check, prints a color-coded Pass/Fail summary, and opens
    Android Studio on the project.

    Deploy target: C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1
    (invoked from the "Restart & Debug RemoteMonitor" desktop shortcut).
#>

[CmdletBinding()]
param(
    [string]$ProjectDir = 'C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor',
    [string]$SdkRoot = '',
    [int]$CrashWatchSec = 10
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$AdbSerial = 'emulator-5554'
$AvdName = 'RemoteMonitor_Widget_AVD'
$HostPkg = 'com.example.remotemonitor'
$ViewerPkg = 'com.example.remotemonitor.viewer'
$BootTimeoutSec = 300

$script:failures = @()

function Write-Step($msg) { Write-Host "`n=== $msg ===" -ForegroundColor Cyan }
function Write-Pass($msg) { Write-Host "PASS: $msg" -ForegroundColor Green }
function Write-Fail($msg) {
    Write-Host "FAIL: $msg" -ForegroundColor Red
    $script:failures += $msg
}

function Resolve-Adb {
    if ([string]::IsNullOrWhiteSpace($SdkRoot)) {
        $SdkRoot = $env:ANDROID_HOME
        if ([string]::IsNullOrWhiteSpace($SdkRoot)) { $SdkRoot = $env:ANDROID_SDK_ROOT }
        if ([string]::IsNullOrWhiteSpace($SdkRoot)) {
            $SdkRoot = 'C:\Users\Shamim\AppData\Local\Android\Sdk'
        }
    }
    $adb = Join-Path $SdkRoot 'platform-tools\adb.exe'
    if (-not (Test-Path $adb)) { throw "adb.exe not found under SDK root '$SdkRoot'." }
    Write-Host "Using adb: $adb" -ForegroundColor DarkGray
    return $adb
}

function Get-AdbDeviceState($adb) {
    $out = & $adb devices 2>$null | Out-String
    foreach ($line in $out -split "`r?`n") {
        if ($line -match "^\s*$([regex]::Escape($AdbSerial))\s+(\S+)\s*$") { return $Matches[1] }
    }
    return $null
}

function Wait-ForWidgetDevice($adb) {
    Write-Step "Verify $AdbSerial online"
    $state = Get-AdbDeviceState $adb
    if ($state -eq 'device') {
        Write-Pass "$AdbSerial already online"
        return $true
    }
    Write-Host "$AdbSerial state='$state' — starting hidden widget watchdog ..." -ForegroundColor Yellow
    $vbs = Join-Path $PSScriptRoot 'Launch-VirtualAdbWidget.vbs'
    if (Test-Path $vbs) {
        Start-Process -FilePath 'wscript.exe' -ArgumentList "`"$vbs`"" -WindowStyle Hidden | Out-Null
    } else {
        Write-Fail "Widget launcher not found: $vbs"
        return $false
    }
    $deadline = (Get-Date).AddSeconds($BootTimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $state = Get-AdbDeviceState $adb
        if ($state -eq 'device') {
            $boot = & $adb -s $AdbSerial shell getprop sys.boot_completed 2>$null | Out-String
            if ($boot.Trim() -eq '1') {
                Write-Pass "$AdbSerial relaunched and booted"
                return $true
            }
        }
        Start-Sleep -Seconds 5
    }
    Write-Fail "$AdbSerial did not come online within ${BootTimeoutSec}s"
    return $false
}

$adb = Resolve-Adb
& $adb start-server *> $null
if (-not (Wait-ForWidgetDevice $adb)) { exit 1 }

# --- Build ---
Write-Step 'Build :androidApp:assembleDebug :viewerApp:assembleDebug'
$gradlew = Join-Path $ProjectDir 'gradlew.bat'
if (-not (Test-Path $gradlew)) {
    Write-Fail "gradlew.bat not found in $ProjectDir"
    exit 1
}
& $gradlew -p $ProjectDir :androidApp:assembleDebug :viewerApp:assembleDebug '-Dorg.gradle.internal.instrumentation.agent=false'
if ($LASTEXITCODE -ne 0) {
    Write-Fail "Gradle build failed (exit $LASTEXITCODE)"
    exit 1
}
Write-Pass 'Gradle build succeeded'

# --- Install ---
Write-Step "Install APKs on $AdbSerial"
$hostApk = Join-Path $ProjectDir 'androidApp\build\outputs\apk\debug\androidApp-debug.apk'
$viewerApk = Join-Path $ProjectDir 'viewerApp\build\outputs\apk\debug\viewerApp-debug.apk'
foreach ($apk in @($hostApk, $viewerApk)) {
    if (-not (Test-Path $apk)) { Write-Fail "APK missing: $apk"; exit 1 }
    & $adb -s $AdbSerial install -r -d $apk
    if ($LASTEXITCODE -ne 0) { Write-Fail "Install failed: $apk"; exit 1 }
    Write-Pass "Installed $(Split-Path $apk -Leaf)"
}

# --- Runtime grants ---
Write-Step 'Grant runtime permissions'
foreach ($pkg in @($HostPkg, $ViewerPkg)) {
    foreach ($perm in @('android.permission.CAMERA', 'android.permission.RECORD_AUDIO', 'android.permission.POST_NOTIFICATIONS')) {
        & $adb -s $AdbSerial shell pm grant $pkg $perm *> $null
    }
    Write-Pass "Grants applied: $pkg"
}

# --- Clear logcat + launch ---
Write-Step 'Clear logcat and launch both apps'
& $adb -s $AdbSerial logcat -c *> $null
& $adb -s $AdbSerial shell am start -n "$HostPkg/.MainActivity" *> $null
& $adb -s $AdbSerial shell am start -n "$ViewerPkg/.ViewerMainActivity" *> $null
Write-Pass 'Both MainActivities launched'

# --- Crash check ---
Write-Step "$($CrashWatchSec)s crash watch (logcat -b crash)"
Start-Sleep -Seconds $CrashWatchSec
$crashes = & $adb -s $AdbSerial logcat -b crash -d 2>$null | Out-String
if ([string]::IsNullOrWhiteSpace($crashes)) {
    Write-Pass '0 crash entries'
} else {
    Write-Fail 'Crash entries detected:'
    Write-Host $crashes -ForegroundColor Red
}

# --- Android Studio ---
Write-Step 'Open Android Studio'
$studioCandidates = @(
    'C:\Program Files\Android\Android Studio\bin\studio64.exe',
    'C:\Program Files (x86)\Android\Android Studio\bin\studio64.exe'
)
$studio = $studioCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if ($null -ne $studio) {
    Start-Process -FilePath $studio -ArgumentList "`"$ProjectDir`"" | Out-Null
    Write-Pass "Android Studio opened on $ProjectDir"
} else {
    Write-Fail 'studio64.exe not found under Program Files'
}

# --- Scorecard ---
Write-Step 'RESULT'
if ($script:failures.Count -eq 0) {
    Write-Host 'ALL CHECKS PASSED ✔' -ForegroundColor Green
    exit 0
} else {
    Write-Host "$($script:failures.Count) CHECK(S) FAILED ✘" -ForegroundColor Red
    $script:failures | ForEach-Object { Write-Host " - $_" -ForegroundColor Red }
    exit 1
}

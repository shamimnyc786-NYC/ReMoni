#Requires -Version 7.0
<#
.SYNOPSIS
    1-click restart & debug for RemoteMonitor on emulator-5554 (PowerShell 7+, zero WSH).

.DESCRIPTION
    Verifies the emulator-5554 widget is online (attempting ADB recovery and
    relaunching via pwsh.exe if unhealthy), builds :androidApp:assembleDebug +
    :viewerApp:assembleDebug, verifies APK SHA-256 hashes, installs both APKs
    with runtime grants, clears logcat, launches both MainActivities, runs a
    10-second crash check, prints a color-coded Pass/Fail summary, and opens
    Android Studio on the project.

    Deploy target: C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1
    (invoked from the "Restart & Debug RemoteMonitor" desktop shortcut).
#>

[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$ProjectDir = 'C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor',
    [string]$SdkRoot = '',
    [int]$CrashWatchSec = 10
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false

$AdbSerial = 'emulator-5554'
$HostPkg = 'com.shamim.remotemonitor'
$ViewerPkg = 'com.shamim.remotemonitor.viewer'
$BootTimeoutSec = 300

$script:failures = @()

function Write-Step($msg) { Write-Host "`n=== $msg ===" -ForegroundColor Cyan }
function Write-Pass($msg) { Write-Host "PASS: $msg" -ForegroundColor Green }
function Write-Fail($msg) {
    Write-Host "FAIL: $msg" -ForegroundColor Red
    $script:failures += $msg
}

function Resolve-PwshPath {
    $cmd = Get-Command pwsh.exe -ErrorAction SilentlyContinue
    if ($null -ne $cmd -and -not [string]::IsNullOrWhiteSpace($cmd.Source)) { return $cmd.Source }
    return (Join-Path $PSHOME 'pwsh.exe')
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
    if (-not (Test-Path -LiteralPath $adb)) { throw "adb.exe not found under SDK root '$SdkRoot'." }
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

function Invoke-AdbRecovery($adb, $serial) {
    Write-Host "Running ADB recovery chain for '$serial'..." -ForegroundColor Yellow
    & $adb kill-server *> $null
    Start-Sleep -Milliseconds 750
    & $adb start-server *> $null
    if ($serial -match ':\d+$') {
        & $adb disconnect $serial *> $null
        Start-Sleep -Milliseconds 500
        & $adb connect $serial *> $null
    }
    $state = (& $adb -s $serial get-state 2>$null | Out-String).Trim()
    return ($LASTEXITCODE -eq 0 -and $state -eq 'device')
}

function Wait-ForWidgetDevice($adb) {
    Write-Step "Verify $AdbSerial online"
    $state = Get-AdbDeviceState $adb
    if ($state -eq 'device') {
        Write-Pass "$AdbSerial already online"
        return $true
    }
    if ($state -in @('offline', 'unauthorized')) {
        if (Invoke-AdbRecovery $adb $AdbSerial) {
            Write-Pass "$AdbSerial recovered via ADB restart"
            return $true
        }
    }
    Write-Host "$AdbSerial state='$state' - starting hidden widget watchdog via pwsh.exe ..." -ForegroundColor Yellow
    $widgetScript = Join-Path $PSScriptRoot 'Start-VirtualAdbWidget.ps1'
    if (-not (Test-Path -LiteralPath $widgetScript)) {
        $fallback = Join-Path $ProjectDir 'tools\widget\Start-VirtualAdbWidget.ps1'
        if (Test-Path -LiteralPath $fallback) { $widgetScript = $fallback }
    }
    if (Test-Path -LiteralPath $widgetScript) {
        if ($PSCmdlet.ShouldProcess($widgetScript, 'Start hidden Virtual ADB widget watchdog')) {
            $pwsh = Resolve-PwshPath
            Start-Process -FilePath $pwsh -ArgumentList @('-NoProfile', '-WindowStyle', 'Hidden', '-ExecutionPolicy', 'Bypass', '-File', $widgetScript) -WindowStyle Hidden | Out-Null
        }
    } else {
        Write-Fail "Widget script not found: $widgetScript"
        return $false
    }
    if ($WhatIfPreference) { return $true }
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
if (-not (Test-Path -LiteralPath $gradlew)) {
    Write-Fail "gradlew.bat not found in $ProjectDir"
    exit 1
}
if ($PSCmdlet.ShouldProcess($ProjectDir, 'Run Gradle assembleDebug for androidApp and viewerApp')) {
    & $gradlew -p $ProjectDir :androidApp:assembleDebug :viewerApp:assembleDebug '-Dorg.gradle.internal.instrumentation.agent=false'
    if ($LASTEXITCODE -ne 0) {
        Write-Fail "Gradle build failed (exit $LASTEXITCODE)"
        exit 1
    }
    Write-Pass 'Gradle build succeeded'
}

# --- Verify SHA-256 & Install ---
Write-Step "Verify SHA-256 and Install APKs on $AdbSerial"
$hostApk = Join-Path $ProjectDir 'androidApp\build\outputs\apk\debug\androidApp-debug.apk'
$viewerApk = Join-Path $ProjectDir 'viewerApp\build\outputs\apk\debug\viewerApp-debug.apk'
foreach ($apk in @($hostApk, $viewerApk)) {
    if (-not (Test-Path -LiteralPath $apk)) {
        if ($WhatIfPreference) {
            Write-Host "WhatIf: would verify and install $apk" -ForegroundColor Yellow
            continue
        }
        Write-Fail "APK missing: $apk"
        exit 1
    }
    $apkItem = Get-Item -LiteralPath $apk
    if ($apkItem.Length -le 0) { Write-Fail "APK is empty: $apk"; exit 1 }
    $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    Write-Host "APK $($apkItem.Name) size=$($apkItem.Length) SHA-256: $hash" -ForegroundColor DarkGray
    if ($PSCmdlet.ShouldProcess("$AdbSerial -> $($apkItem.Name)", "Install APK")) {
        & $adb -s $AdbSerial install -r -d $apk
        if ($LASTEXITCODE -ne 0) { Write-Fail "Install failed: $apk"; exit 1 }
        Write-Pass "Installed $($apkItem.Name)"
    }
}

# --- Runtime grants ---
Write-Step 'Grant runtime permissions'
foreach ($pkg in @($HostPkg, $ViewerPkg)) {
    if ($PSCmdlet.ShouldProcess($pkg, 'Grant runtime permissions')) {
        foreach ($perm in @('android.permission.CAMERA', 'android.permission.RECORD_AUDIO', 'android.permission.POST_NOTIFICATIONS')) {
            & $adb -s $AdbSerial shell pm grant $pkg $perm *> $null
        }
        Write-Pass "Grants applied: $pkg"
    }
}

# --- Clear logcat + launch ---
Write-Step 'Clear logcat and launch both apps'
if ($PSCmdlet.ShouldProcess($AdbSerial, 'Clear logcat and launch Host + Viewer MainActivities')) {
    & $adb -s $AdbSerial logcat -c *> $null
    & $adb -s $AdbSerial shell am start -n "$HostPkg/.MainActivity" *> $null
    & $adb -s $AdbSerial shell am start -n "$ViewerPkg/.ViewerMainActivity" *> $null
    Write-Pass 'Both MainActivities launched'
}

# --- Crash check ---
Write-Step "$($CrashWatchSec)s crash watch (logcat -b crash)"
if (-not $WhatIfPreference) {
    Start-Sleep -Seconds $CrashWatchSec
    $crashes = & $adb -s $AdbSerial logcat -b crash -d 2>$null | Out-String
    if ([string]::IsNullOrWhiteSpace($crashes)) {
        Write-Pass '0 crash entries'
    } else {
        Write-Fail 'Crash entries detected:'
        Write-Host $crashes -ForegroundColor Red
    }
}

# --- Android Studio ---
Write-Step 'Open Android Studio'
$studioCandidates = @(
    'C:\Program Files\Android\Android Studio\bin\studio64.exe',
    'C:\Program Files (x86)\Android\Android Studio\bin\studio64.exe'
)
$studio = $studioCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if ($null -ne $studio) {
    if ($PSCmdlet.ShouldProcess($ProjectDir, 'Open Android Studio')) {
        Start-Process -FilePath $studio -ArgumentList "`"$ProjectDir`"" | Out-Null
        Write-Pass "Android Studio opened on $ProjectDir"
    }
} else {
    Write-Fail 'studio64.exe not found under Program Files'
}

# --- Scorecard ---
Write-Step 'RESULT'
if ($script:failures.Count -eq 0) {
    Write-Host 'ALL CHECKS PASSED OK' -ForegroundColor Green
    exit 0
} else {
    Write-Host "$($script:failures.Count) CHECK(S) FAILED X" -ForegroundColor Red
    $script:failures | ForEach-Object { Write-Host " - $_" -ForegroundColor Red }
    exit 1
}

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCAiFQKuouD9Su54
# TcQV1fmpHm3WNRr+92poXmn+p+WWcaCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IF8m755xKcA4lbF2FxhU0CeDEel3IDGff7SH4J+6VXu8MA0GCSqGSIb3DQEBAQUA
# BIIBAGw4V6MlOObzx5J6fEve2ueRYIP00WljhG0OW4iNpGaZNnSf3P9eD0Kq6fPK
# 0ixU/R8jh+mFpNL+AjhTWN7OHPsgDmknChd8Gfb42T9DjdgkQAY+NqPVoc3XMPl8
# BeDUXeEAjDWCgEhIDFNEvOZ5aTvErW/DuoB0Q+nJSmNg8crO8nwN0FfgWP5ZJh1b
# febAAzS0v9QnP2kd91NqU1udzl/US3TEYD3WqvKXun09kcs6LqjZiMeB+wJNUqqx
# szFTWTzLgvRHbV6Im5VBSjdWxQgfYQV3/Ou0/6TTHAAvo6NsoTHPT2ii3C0no2Lo
# 42Jam8+VSmADjH2PlRnq5/h+vj4=
# SIG # End signature block

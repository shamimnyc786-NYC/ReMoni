#Requires -Version 7.0
<#
.SYNOPSIS
    One-shot on-device debug for RemoteMonitor host + viewer apps (PowerShell 7+).

.DESCRIPTION
    Builds both debug APKs, verifies APK SHA-256 hashes, installs them on the
    target device (prefers emulator-5554, else the first online device; attempts
    ADB recovery if offline), grants runtime permissions, launches both launcher
    activities, and captures PIDs + logcat into .tmp-adb/debug/<timestamp>/.

.EXAMPLE
    pwsh -NoProfile -ExecutionPolicy Bypass -File tools\debug\Debug-AppsOnDevice.ps1
    pwsh -NoProfile -ExecutionPolicy Bypass -File tools\debug\Debug-AppsOnDevice.ps1 -Serial emulator-5554 -SkipBuild -WhatIf
#>

[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$Serial = 'emulator-5554',
    [switch]$SkipBuild,
    [switch]$SkipTests,
    [int]$SettleSeconds = 10
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false

$RepoRoot = (Get-Item (Join-Path $PSScriptRoot '..\..')).FullName
$RunDir = Join-Path $RepoRoot ('.tmp-adb\debug\' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $RunDir -Force | Out-Null
$Transcript = Join-Path $RunDir 'debug-run.log'
Start-Transcript -Path $Transcript -Append | Out-Null

try {
    function Resolve-AndroidSdk {
        $candidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, 'C:\Users\Shamim\AppData\Local\Android\Sdk')
        foreach ($candidate in $candidates) {
            if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
            $adb = Join-Path $candidate 'platform-tools\adb.exe'
            if (Test-Path -LiteralPath $adb) { return $adb }
        }
        throw 'Android SDK platform-tools\adb.exe not found.'
    }

    function Resolve-JavaHome {
        $candidates = @(
            $env:JAVA_HOME,
            'C:\Program Files\Android\Android Studio\jbr',
            'C:\Program Files\Eclipse Adoptium\jdk-17.0.21.9-hotspot'
        )
        foreach ($candidate in $candidates) {
            if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
            if (Test-Path -LiteralPath (Join-Path $candidate 'bin\java.exe')) {
                if ($candidate -ne $env:JAVA_HOME) {
                    Write-Host "Using JAVA_HOME='$candidate' (was '$($env:JAVA_HOME)')." -ForegroundColor Yellow
                    $env:JAVA_HOME = $candidate
                }
                return $candidate
            }
        }
        throw "No working Java found (JAVA_HOME='$($env:JAVA_HOME)')."
    }

    function Invoke-AdbRecovery($adbPath, $targetSerial) {
        Write-Host "Running ADB recovery chain for '$targetSerial'..." -ForegroundColor Yellow
        & $adbPath kill-server *> $null
        Start-Sleep -Milliseconds 750
        & $adbPath start-server *> $null
        if ($targetSerial -match ':\d+$') {
            & $adbPath disconnect $targetSerial *> $null
            Start-Sleep -Milliseconds 500
            & $adbPath connect $targetSerial *> $null
        }
        $state = (& $adbPath -s $targetSerial get-state 2>$null | Out-String).Trim()
        return ($LASTEXITCODE -eq 0 -and $state -eq 'device')
    }

    $testSummary = @()
    if (-not $SkipTests) {
        Resolve-JavaHome | Out-Null
        Write-Host 'Running unit tests :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest :shared:testAndroidHostTest ...' -ForegroundColor Cyan
        Push-Location $RepoRoot
        try {
            & (Join-Path $RepoRoot 'gradlew.bat') :androidApp:testDebugUnitTest :viewerApp:testDebugUnitTest :shared:testAndroidHostTest --continue 2>&1 |
                Tee-Object -FilePath (Join-Path $RunDir 'test.log') -Encoding utf8
            $testExit = $LASTEXITCODE
        } finally {
            Pop-Location
        }
        Write-Host "Unit tests exit code: $testExit" -ForegroundColor $(if ($testExit -eq 0) { 'Green' } else { 'Red' })
        $testSummary += "unittests exit=$testExit"
        foreach ($resDir in @('androidApp\build\test-results\testDebugUnitTest', 'viewerApp\build\test-results\testDebugUnitTest', 'shared\build\test-results\testAndroidHostTest')) {
            $xmls = Get-ChildItem (Join-Path $RepoRoot $resDir) -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue
            $t = 0; $f = 0; $e = 0; $s = 0
            foreach ($x in $xmls) {
                try {
                    $doc = [xml](Get-Content $x.FullName -Raw)
                    $t += [int]$doc.testsuite.tests; $f += [int]$doc.testsuite.failures
                    $e += [int]$doc.testsuite.errors; $s += [int]$doc.testsuite.skipped
                } catch { }
            }
            $testSummary += "$resDir files=$($xmls.Count) tests=$t failures=$f errors=$e skipped=$s"
        }
        $testSummary | ForEach-Object { Write-Host $_ }
    } else {
        $testSummary += 'unittests skipped (-SkipTests)'
    }

    $Adb = Resolve-AndroidSdk
    Write-Host "adb: $Adb" -ForegroundColor Cyan
    & $Adb start-server | Out-Null

    $devices = & $Adb devices | Out-String
    Write-Host $devices
    $online = @()
    foreach ($line in $devices -split "`r?`n") {
        if ($line -match '^\s*(\S+)\s+device\s*$') { $online += $Matches[1] }
    }
    if ($online.Count -eq 0 -or ($online -notcontains $Serial)) {
        if (Invoke-AdbRecovery $Adb $Serial) {
            $devices = & $Adb devices | Out-String
            $online = @()
            foreach ($line in $devices -split "`r?`n") {
                if ($line -match '^\s*(\S+)\s+device\s*$') { $online += $Matches[1] }
            }
        }
    }
    if ($online.Count -eq 0) { throw 'No online adb devices. Start the widget emulator first.' }
    if ($online -notcontains $Serial) {
        Write-Host "Preferred '$Serial' not online - using '$($online[0])'." -ForegroundColor Yellow
        $Serial = $online[0]
    }
    Write-Host "Target device: $Serial" -ForegroundColor Green
    $devInfo = & $Adb -s $Serial shell 'getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk' 2>&1 | Out-String
    Write-Host "Device: $($devInfo.Trim() -replace '\s+', ' ')"
    Set-Content -LiteralPath (Join-Path $RunDir 'device.txt') -Value "serial=$Serial`n$($devInfo.Trim())`n"

    if (-not $SkipBuild) {
        Resolve-JavaHome | Out-Null
        Write-Host 'Building :androidApp:assembleDebug :viewerApp:assembleDebug ...' -ForegroundColor Cyan
        Push-Location $RepoRoot
        try {
            & (Join-Path $RepoRoot 'gradlew.bat') :androidApp:assembleDebug :viewerApp:assembleDebug 2>&1 |
                Tee-Object -FilePath (Join-Path $RunDir 'build.log') -Encoding utf8
            if ($LASTEXITCODE -ne 0) { throw "Gradle build failed (exit $LASTEXITCODE). See build.log." }
        } finally {
            Pop-Location
        }
        Write-Host 'Build OK.' -ForegroundColor Green
    }

    $apps = @(
        @{ Module = 'androidApp'; ApkDir = 'androidApp\build\outputs\apk\debug'; Pkg = 'com.shamim.remotemonitor'; Activity = 'com.shamim.remotemonitor/.MainActivity' },
        @{ Module = 'viewerApp'; ApkDir = 'viewerApp\build\outputs\apk\debug'; Pkg = 'com.shamim.remotemonitor.viewer'; Activity = 'com.shamim.remotemonitor.viewer/.ViewerMainActivity' }
    )
    $summary = @()
    $summary += "serial=$Serial"
    $summary += "device=$($devInfo.Trim() -replace '\s+', ' ')"
    $summary += $testSummary

    if ($PSCmdlet.ShouldProcess($Serial, 'Clear logcat')) {
        & $Adb -s $Serial logcat -c 2>$null | Out-Null
    }
    foreach ($app in $apps) {
        $apk = Get-ChildItem (Join-Path $RepoRoot $app.ApkDir) -Filter '*.apk' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($null -eq $apk) { throw "No APK in $($app.ApkDir). Run without -SkipBuild." }
        if ($apk.Length -le 0) { throw "APK is empty (0 bytes): $($apk.FullName)" }
        $sha256 = (Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
        Write-Host "Installing $($app.Pkg) from $($apk.Name) ($($apk.Length) bytes, SHA-256: $sha256) ..." -ForegroundColor Cyan
        $summary += "$($app.Pkg) apk_sha256=$sha256"

        if ($PSCmdlet.ShouldProcess("$Serial <- $($apk.Name)", "Install $($app.Pkg) and launch $($app.Activity)")) {
            $installOut = & $Adb -s $Serial install -r -t $apk.FullName 2>&1 | Out-String
            Write-Host $installOut.Trim()
            $summary += "$($app.Pkg) install: $($installOut.Trim() -replace '\s+', ' ')"

            $ver = & $Adb -s $Serial shell dumpsys package $app.Pkg 2>$null |
                Select-String 'versionName|versionCode' | Select-Object -First 2 | Out-String
            $summary += "$($app.Pkg) $($ver.Trim() -replace '\s+', ' ')"

            if ($app.Pkg -eq 'com.shamim.remotemonitor') {
                foreach ($perm in @('android.permission.CAMERA', 'android.permission.RECORD_AUDIO', 'android.permission.POST_NOTIFICATIONS')) {
                    & $Adb -s $Serial shell pm grant $app.Pkg $perm 2>&1 | Out-Null
                }
                Write-Host 'Host runtime permissions granted (best effort).' -ForegroundColor DarkGray
            } else {
                & $Adb -s $Serial shell pm grant $app.Pkg android.permission.POST_NOTIFICATIONS 2>&1 | Out-Null
            }

            $launch = & $Adb -s $Serial shell am start -n $app.Activity 2>&1 | Out-String
            Write-Host "Launch $($app.Activity): $($launch.Trim() -replace '\s+', ' ')"
            $summary += "$($app.Pkg) launch: $($launch.Trim() -replace '\s+', ' ')"
        }
    }

    if (-not $WhatIfPreference) {
        Write-Host "Waiting ${SettleSeconds}s for apps to settle ..." -ForegroundColor Cyan
        Start-Sleep -Seconds $SettleSeconds

        foreach ($app in $apps) {
            $procId = (& $Adb -s $Serial shell pidof $app.Pkg 2>$null | Out-String).Trim()
            if ([string]::IsNullOrWhiteSpace($procId)) { $procId = '<NOT RUNNING>' }
            Write-Host "$($app.Pkg) pid: $procId"
            $summary += "$($app.Pkg) pid: $procId"
        }

        Write-Host 'Capturing logcat ...' -ForegroundColor Cyan
        & $Adb -s $Serial logcat -d | Out-File -Encoding utf8 -FilePath (Join-Path $RunDir 'logcat-full.txt')
        & $Adb -s $Serial logcat -d '*:E' | Out-File -Encoding utf8 -FilePath (Join-Path $RunDir 'logcat-errors.txt')
        & $Adb -s $Serial shell dumpsys activity activities | Out-File -Encoding utf8 -FilePath (Join-Path $RunDir 'dumpsys-activities.txt')
    }
    Set-Content -LiteralPath (Join-Path $RunDir 'summary.txt') -Value ($summary -join "`n")

    Write-Host ''
    Write-Host '=== DEBUG SUMMARY ===' -ForegroundColor Green
    $summary | ForEach-Object { Write-Host $_ }
    Write-Host "Logs: $RunDir" -ForegroundColor Green
} finally {
    Stop-Transcript | Out-Null
}

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCASwzBw6HfaXyBR
# T1c0LoWWHO47VIDA74Fm8Tj8yXpW+KCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IFRCXKFerlu8yVqnS9uDZHlnCNBPe9PcouR/jdsGY3UUMA0GCSqGSIb3DQEBAQUA
# BIIBAFrnoMim8orAKHhJTcIQ90hvrsOjrIrqxaZahgoIbtOfdG9uiZthw/HEfadU
# DKpb8VUP25q7VW/7hR+w4u2r6W2UErPBczWkktmk/XdK3gE5fcmiXGeEMiwH9Lg4
# fUheNXc+hBTkHQsqa3PpPZDzMmIXqAAvuG/dQz4fmMwRkxZVwv9wz9WTBiRrSL39
# I3uKzbhHVw6lnjwS4KTVpF2bUXEeqIl52Ozv3rJKMdU3hC0PdXYghJR2eZvIS+MW
# oXVq48/U93I7N8UQfoanD4pp1JVQyNCI/VS3+QffSE8Uq8lcthQ5fYK3F/Hjvi9I
# QUfLt3K/ZZJ+WxIktBLgLMb+w90=
# SIG # End signature block

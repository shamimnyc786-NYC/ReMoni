#Requires -Version 5.1
<#
.SYNOPSIS
    One-shot on-device debug for RemoteMonitor host + viewer apps.

.DESCRIPTION
    Builds both debug APKs, installs them on the target device (prefers
    emulator-5554, else the first online device), grants runtime permissions,
    launches both launcher activities, and captures PIDs + logcat into
    .tmp-adb/debug/<timestamp>/ for analysis. Run from the IDE (like
    Start-VirtualAdbWidget.ps1) or a normal terminal - NOT from a sandboxed
    agent shell, since adb needs loopback sockets.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\debug\Debug-AppsOnDevice.ps1
    powershell -ExecutionPolicy Bypass -File tools\debug\Debug-AppsOnDevice.ps1 -Serial emulator-5554 -SkipBuild
#>

[CmdletBinding()]
param(
    [string]$Serial = 'emulator-5554',
    [switch]$SkipBuild,
    [switch]$SkipTests,
    [int]$SettleSeconds = 10
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$RepoRoot = (Get-Item (Join-Path $PSScriptRoot '..\..')).FullName
$RunDir = Join-Path $RepoRoot ('.tmp-adb/debug\' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Path $RunDir -Force | Out-Null
$Transcript = Join-Path $RunDir 'debug-run.log'
Start-Transcript -Path $Transcript -Append | Out-Null

try {
    function Resolve-AndroidSdk {
        $candidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, 'C:\Users\Shamim\AppData\Local\Android\Sdk')
        foreach ($candidate in $candidates) {
            if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
            $adb = Join-Path $candidate 'platform-tools\adb.exe'
            if (Test-Path $adb) { return $adb }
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
            if (Test-Path (Join-Path $candidate 'bin\java.exe')) {
                if ($candidate -ne $env:JAVA_HOME) {
                    Write-Host "Using JAVA_HOME='$candidate' (was '$($env:JAVA_HOME)')." -ForegroundColor Yellow
                    $env:JAVA_HOME = $candidate
                }
                return $candidate
            }
        }
        throw "No working Java found (JAVA_HOME='$($env:JAVA_HOME)')."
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
    if ($online.Count -eq 0) { throw 'No online adb devices. Start the widget emulator first.' }
    if ($online -notcontains $Serial) {
        Write-Host "Preferred '$Serial' not online - using '$($online[0])'." -ForegroundColor Yellow
        $Serial = $online[0]
    }
    Write-Host "Target device: $Serial" -ForegroundColor Green
    $devInfo = & $Adb -s $Serial shell 'getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk' 2>&1 | Out-String
    Write-Host "Device: $($devInfo.Trim() -replace '\s+', ' ')"
    Set-Content -Path (Join-Path $RunDir 'device.txt') -Value "serial=$Serial`n$($devInfo.Trim())`n"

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
        @{ Module = 'androidApp'; ApkDir = 'androidApp\build\outputs\apk\debug'; Pkg = 'com.example.remotemonitor'; Activity = 'com.example.remotemonitor/.MainActivity' },
        @{ Module = 'viewerApp'; ApkDir = 'viewerApp\build\outputs\apk\debug'; Pkg = 'com.example.remotemonitor.viewer'; Activity = 'com.example.remotemonitor.viewer/.ViewerMainActivity' }
    )
    $summary = @()
    $summary += "serial=$Serial"
    $summary += "device=$($devInfo.Trim() -replace '\s+', ' ')"
    $summary += $testSummary

    & $Adb -s $Serial logcat -c 2>$null | Out-Null
    foreach ($app in $apps) {
        $apk = Get-ChildItem (Join-Path $RepoRoot $app.ApkDir) -Filter '*.apk' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($null -eq $apk) { throw "No APK in $($app.ApkDir). Run without -SkipBuild." }
        Write-Host "Installing $($app.Pkg) from $($apk.Name) ..." -ForegroundColor Cyan
        $installOut = & $Adb -s $Serial install -r -t $apk.FullName 2>&1 | Out-String
        Write-Host $installOut.Trim()
        $summary += "$($app.Pkg) install: $($installOut.Trim() -replace '\s+', ' ')"

        $ver = & $Adb -s $Serial shell dumpsys package $app.Pkg 2>$null |
            Select-String 'versionName|versionCode' | Select-Object -First 2 | Out-String
        $summary += "$($app.Pkg) $($ver.Trim() -replace '\s+', ' ')"

        if ($app.Pkg -eq 'com.example.remotemonitor') {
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
    Set-Content -Path (Join-Path $RunDir 'summary.txt') -Value ($summary -join "`n")

    Write-Host ''
    Write-Host '=== DEBUG SUMMARY ===' -ForegroundColor Green
    $summary | ForEach-Object { Write-Host $_ }
    Write-Host "Logs: $RunDir" -ForegroundColor Green
} finally {
    Stop-Transcript | Out-Null
}

[CmdletBinding()]
param(
    [switch]$Build,
    [switch]$Deploy,
    [switch]$LaunchApps,
    [switch]$ClearLogs,
    [switch]$SkipModelGuard,
    [int]$DurationSeconds    = 30,
    [string]$HostSerial      = "",
    [string]$ViewerSerial    = "",
    [string]$HostPackage     = "com.shamim.remotemonitor",
    [string]$ViewerPackage   = "com.shamim.remotemonitor.viewer",
    [string]$HostApkPath     = "",
    [string]$ViewerApkPath   = "",
    [string]$OutputDir       = ".\logs\video-verify"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

. (Join-Path (Join-Path $PSScriptRoot 'tools') 'FleetConfig.ps1')
$Fleet = Get-FleetConfig
if (-not $HostSerial) { $HostSerial = $Fleet.HostSerial }
if (-not $ViewerSerial) { $ViewerSerial = $Fleet.ViewerSerial }
Assert-FleetValue $HostSerial "Host device (-HostSerial)"
Assert-FleetValue $ViewerSerial "Viewer device (-ViewerSerial)"

function Resolve-ApkPath {
    param([string]$ExplicitPath, [string]$SearchDir, [string]$PreferredName)
    if ($ExplicitPath) {
        if (-not (Test-Path $ExplicitPath)) { throw "Specified APK not found: $ExplicitPath" }
        return (Resolve-Path $ExplicitPath).Path
    }
    $preferred = Join-Path $SearchDir $PreferredName
    if (Test-Path $preferred) { return (Resolve-Path $preferred).Path }

    $fallback = Get-ChildItem -Path $SearchDir -Filter "*.apk" -Recurse -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $fallback) {
        throw "No APK found in '$SearchDir' (expected '$PreferredName'). Re-run with -Build."
    }
    Write-Warning "Preferred '$PreferredName' not found; using newest APK: $($fallback.FullName)"
    return $fallback.FullName
}

function Assert-DeviceIdentity {
    param([string]$Serial, [string]$Role, [string]$RequiredModelRegex, [bool]$HardFail)

    & adb connect $Serial | Out-Null
    $state = (& adb -s $Serial get-state 2>&1 | Out-String).Trim()
    if ($state -ne "device") {
        throw "[$Role] ADB device '$Serial' is not ready (state='$state'). Run .\Recover-RemoteMonitor.ps1 first."
    }

    $model   = (& adb -s $Serial shell getprop ro.product.model).Trim()
    $android = (& adb -s $Serial shell getprop ro.build.version.release).Trim()
    $sdk     = (& adb -s $Serial shell getprop ro.build.version.sdk).Trim()

    if (-not $SkipModelGuard -and ($model -notmatch $RequiredModelRegex)) {
        $msg = "[$Role] CROSS-INSTALL GUARD TRIPPED on $Serial! Found model '$model', expected regex '$RequiredModelRegex'."
        if ($HardFail) { throw $msg } else { Write-Warning $msg }
    }

    [PSCustomObject]@{
        Role    = $Role
        Serial  = $Serial
        Model   = $model
        Android = "Android $android (API $sdk)"
    }
}

Write-Host "`n=== Konnected / RemoteMonitor Deploy & Verify Pipeline ===" -ForegroundColor Cyan

if ($Build) {
    Write-Host "`n[1/4] Building :androidApp and :viewerApp debug APKs..." -ForegroundColor Yellow
    & .\gradlew.bat :androidApp:assembleDebug :viewerApp:assembleDebug
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed with exit code $LASTEXITCODE." }
}

Write-Host "`n[2/4] Verifying ADB connections and ro.product.model guards..." -ForegroundColor Yellow
$hostDev   = Assert-DeviceIdentity -Serial $HostSerial   -Role "HOST"   -RequiredModelRegex "^SM-A566" -HardFail:$Deploy.IsPresent
$viewerDev = Assert-DeviceIdentity -Serial $ViewerSerial -Role "VIEWER" -RequiredModelRegex "^SM-S908" -HardFail:$Deploy.IsPresent
$hostDev, $viewerDev | Format-Table Role, Serial, Model, Android -AutoSize

if ($Deploy) {
    $resolvedHostApk   = Resolve-ApkPath -ExplicitPath $HostApkPath   -SearchDir ".\androidApp\build\outputs\apk\debug" -PreferredName "KonnectedHost.apk"
    $resolvedViewerApk = Resolve-ApkPath -ExplicitPath $ViewerApkPath -SearchDir ".\viewerApp\build\outputs\apk\debug"  -PreferredName "KonnectedMilon.apk"

    Write-Host "[3/4] Installing guarded APKs..." -ForegroundColor Yellow
    Write-Host "  HOST   ($($hostDev.Model))   <- $resolvedHostApk" -ForegroundColor Gray
    & adb -s $HostSerial install -r -d $resolvedHostApk
    if ($LASTEXITCODE -ne 0) { throw "Host APK install failed on $HostSerial." }

    Write-Host "  VIEWER ($($viewerDev.Model)) <- $resolvedViewerApk" -ForegroundColor Gray
    & adb -s $ViewerSerial install -r -d $resolvedViewerApk
    if ($LASTEXITCODE -ne 0) { throw "Viewer APK install failed on $ViewerSerial." }
}

if ($LaunchApps) {
    Write-Host "Launching Host ($HostPackage) and Viewer ($ViewerPackage)..." -ForegroundColor DarkCyan
    & adb -s $HostSerial   shell monkey -p $HostPackage   -c android.intent.category.LAUNCHER 1 | Out-Null
    Start-Sleep -Seconds 2
    & adb -s $ViewerSerial shell monkey -p $ViewerPackage -c android.intent.category.LAUNCHER 1 | Out-Null
    Start-Sleep -Seconds 2
}

$hostIp = ($HostSerial -split ":")[0]
$pingOut = (& adb -s $ViewerSerial shell "ping -c 4 -W 2 $hostIp" 2>&1 | Out-String)
$rttLine = ($pingOut -split "`n" | Where-Object { $_ -match "rtt|round-trip|packet loss" }) -join " | "
Write-Host "Link Baseline (S22U -> A56 $hostIp): $rttLine" -ForegroundColor Gray

New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
$stamp     = Get-Date -Format "yyyyMMdd_HHmmss"
$hostLog   = Join-Path $OutputDir "host_A56_$stamp.log"
$viewerLog = Join-Path $OutputDir "viewer_S22U_$stamp.log"

if ($ClearLogs) {
    & adb -s $HostSerial   logcat -c
    & adb -s $ViewerSerial logcat -c
}

$filterRegex = "HardwareVideoEncoder|H264HardwareEncoder|HardwareVideoDecoder|H264HardwareDecoder|HardwareCodecSelector|UdpRtpTransport|RtpAeadCipher|AbrController|CameraEglPipeline|EglAnalysisBridge|LowLightController|CameraStreamer|SceneVisionAnalyzer|HostServer|ViewerClient|MediaCodec|CCodec|EGL"

Write-Host "`n[4/4] Capturing dual-device telemetry for $DurationSeconds seconds (stream live video now)..." -ForegroundColor Yellow

$captureBlock = {
    param($Serial, $LogPath, $Regex)
    & adb -s $Serial logcat -v time *:V 2>&1 |
        Where-Object { $_ -match $Regex } |
        Out-File -FilePath $LogPath -Encoding utf8
}

$hostJob   = Start-Job -ScriptBlock $captureBlock -ArgumentList $HostSerial,   $hostLog,   $filterRegex
$viewerJob = Start-Job -ScriptBlock $captureBlock -ArgumentList $ViewerSerial, $viewerLog, $filterRegex

try {
    for ($i = $DurationSeconds; $i -gt 0; $i--) {
        Write-Progress -Activity "Capturing A56 + S22 Ultra Telemetry" -Status "$i s remaining..." -PercentComplete ((($DurationSeconds - $i) / $DurationSeconds) * 100)
        Start-Sleep -Seconds 1
    }
    Write-Progress -Activity "Capturing A56 + S22 Ultra Telemetry" -Completed
}
finally {
    Stop-Job   -Job $hostJob, $viewerJob -ErrorAction SilentlyContinue
    Remove-Job -Job $hostJob, $viewerJob -Force -ErrorAction SilentlyContinue
}

$hLines = if (Test-Path $hostLog)   { @(Get-Content $hostLog) }   else { @() }
$vLines = if (Test-Path $viewerLog) { @(Get-Content $viewerLog) } else { @() }

function Test-Signal {
    param([string[]]$Lines, [string]$Pattern)
    $hits = @($Lines | Where-Object { $_ -match $Pattern })
    [PSCustomObject]@{
        Count  = $hits.Count
        Sample = if ($hits.Count -gt 0) { $hits[-1].Trim() } else { "NONE" }
    }
}

$checks = @(
    @{ Phase="P1";  Label="Host Hardware HEVC (video/hevc)";       Sig=(Test-Signal $hLines "video/hevc|HEVC");                                    IsErr=$false }
    @{ Phase="P1";  Label="Host Intra Refresh Active";             Sig=(Test-Signal $hLines "intra-refresh|INTRA_REFRESH");                        IsErr=$false }
    @{ Phase="P1";  Label="Viewer Zero-Copy Low Latency";          Sig=(Test-Signal $vLines "low-latency|LOW_LATENCY|HardwareVideoDecoder");       IsErr=$false }
    @{ Phase="P1";  Label="[WARN] Software Codec Fallback";        Sig=(Test-Signal ($hLines + $vLines) "c2\.android\.|OMX\.google\.");            IsErr=$true  }
    @{ Phase="P1";  Label="[WARN] Legacy CPU YUV-to-RGB Copy";     Sig=(Test-Signal $vLines "yuvImageToBitmap|YuvImage");                          IsErr=$true  }
    @{ Phase="P2";  Label="Encrypted UDP RTP Active";              Sig=(Test-Signal ($hLines + $vLines) "UDP_RTP");                                IsErr=$false }
    @{ Phase="P2";  Label="TCP Fallback Activated";                Sig=(Test-Signal ($hLines + $vLines) "TCP_FALLBACK");                           IsErr=$false }
    @{ Phase="P2";  Label="ABR / NACK / PLI Events";               Sig=(Test-Signal ($hLines + $vLines) "AbrController|NACK|PLI");                 IsErr=$false }
    @{ Phase="P2";  Label="[FAIL] AEAD Auth / Replay Rejects";     Sig=(Test-Signal ($hLines + $vLines) "AEADBadTagException|ReplayRejected");     IsErr=$true  }
    @{ Phase="P3";  Label="EGL Single-Stream Fan-Out";             Sig=(Test-Signal $hLines "CameraEglPipeline");                                  IsErr=$false }
    @{ Phase="P3";  Label="Low-Light Tier Telemetry";              Sig=(Test-Signal $hLines "TIER1_HW_LLB|TIER2_GMS_LLB|TIER3_STEPPED_AE");        IsErr=$false }
    @{ Phase="ERR"; Label="[FAIL] Codec / EGL / ImageReader Err";  Sig=(Test-Signal ($hLines + $vLines) "CodecException|EGL_BAD_|maxImages");      IsErr=$true  }
)

Write-Host "`n================ TELEMETRY VERDICT ================" -ForegroundColor Cyan
foreach ($item in $checks) {
    $count = $item.Sig.Count
    $color = if ($item.IsErr) {
        if ($count -gt 0) { "Red" } else { "Green" }
    } else {
        if ($count -gt 0) { "Green" } else { "DarkYellow" }
    }
    Write-Host ("[{0,-3}] {1,-38} Hits: {2,4}" -f $item.Phase, $item.Label, $count) -ForegroundColor $color
    if ($item.Sig.Sample -ne "NONE") {
        $s = $item.Sig.Sample
        if ($s.Length -gt 125) { $s = $s.Substring(0, 122) + "..." }
        Write-Host "      -> $s" -ForegroundColor DarkGray
    }
}

Write-Host "`nSaved raw logs:" -ForegroundColor Cyan
Write-Host "  Host   (A56)  : $hostLog ($($hLines.Count) lines)"
Write-Host "  Viewer (S22U) : $viewerLog ($($vLines.Count) lines)"

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCDF8fbEb++7mkX9
# 9YGakhJeqfFnGqtK00ju6+AMiu6HwqCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IP6ZVTax7g4uaWNrtL8JYdwPb70gDh8WZoiveypjYgQZMA0GCSqGSIb3DQEBAQUA
# BIIBAI7bxJFlaHgxlPl8Sj7diuHIi22YRB3FxjCQpSSskGc7q9q+G/Q2hxMkJdjg
# Pv2l5nF+szYKLHl51eFLJsK0fSykiGOr4s1GqCXM3l5jQPSmGlyQwRpLswZeFA4U
# 8Y3hasNVpPnGLlR0+Es+BhN+QV8uVSltP+gy+UwMNbQ1cScAwYNBooyy0fzall1F
# /h8VHmGjOTmi2O/vSwW5tl1hnO0fTrvbhvClJhZZwhwKM8j79pf7PpwnQy3y3obP
# rfke8uRP8GNHvMc9rIKUuFhARx8mI1k7fRZ8fxT0WlQy2sMdHXcUq+yyrjESYRJS
# P8wXJNPpE82YL9PfDoyVaf52r4g=
# SIG # End signature block

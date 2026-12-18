[CmdletBinding()]
param(
    [string]$HostDeviceSerial = "",
    [string]$ViewerDeviceSerial = ""
)
Set-StrictMode -Version Latest

. (Join-Path (Join-Path $PSScriptRoot 'tools') 'FleetConfig.ps1')
$Fleet = Get-FleetConfig
if (-not $HostDeviceSerial) { $HostDeviceSerial = $Fleet.HostSerial }
if (-not $ViewerDeviceSerial) { $ViewerDeviceSerial = $Fleet.ViewerSerial }
Assert-FleetValue $HostDeviceSerial "Host device (-HostDeviceSerial)"
Assert-FleetValue $ViewerDeviceSerial "Viewer device (-ViewerDeviceSerial)"


$ErrorActionPreference = "Stop"
$repoRoot = $PSScriptRoot

$androidApk = Join-Path $repoRoot "androidApp/build/outputs/apk/debug/KonnectedHost.apk"
$viewerApk = Join-Path $repoRoot "viewerApp/build/outputs/apk/debug/KonnectedMilon.apk"

if (-not (Test-Path $androidApk))
{
    throw "Host app APK not found at $androidApk. Build first with ./gradlew assembleDebug --no-daemon"
}
if (-not (Test-Path $viewerApk))
{
    throw "Viewer app APK not found at $viewerApk. Build first with ./gradlew assembleDebug --no-daemon"
}

function Test-And-InstallApp
{
    param(
        [string]$serial,
        [string]$expectedModel,
        [string]$apkPath,
        [string]$roleName
    )
    Write-Host "`n[ROLE: $roleName] Inspecting device $serial..." -ForegroundColor Cyan

    $modelRaw = (& adb -s $serial shell getprop ro.product.model)
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($modelRaw))
    {
        throw "Failed to query ro.product.model from device $serial"
    }
    $modelClean = $modelRaw.Trim()
    $modelNorm = $modelClean.Replace('_', '-')
    $expectedNorm = $expectedModel.Replace('_', '-')

    Write-Host "  -> Device model reported: '$modelClean' (normalized: '$modelNorm')" -ForegroundColor Gray

    if ($modelNorm -ne $expectedNorm)
    {
        throw "CRITICAL ERROR: $roleName APK ($apkPath) is strictly restricted to device model $expectedModel. Target device $serial reported model '$modelClean'."
    }
    Write-Host "  -> Cross-install guard PASSED: Model matches $expectedModel." -ForegroundColor Green

    Write-Host "  -> Verifying package database (--user 0)..." -ForegroundColor Gray
    & adb -s $serial shell pm list packages --user 0 > $null

    Write-Host "  -> Installing $apkPath on $serial..." -ForegroundColor Yellow
    & adb -s $serial install -r $apkPath
    if ($LASTEXITCODE -eq 0)
    {
        Write-Host "  -> Successfully installed $roleName on $serial" -ForegroundColor Green
    }
    else
    {
        throw "Failed to install $roleName on $serial"
    }
}

function Grant-KonnectedHostPersistence
{
    param(
        [string]$serial
    )
    $pkg = "com.shamim.remotemonitor"
    $adminComponent = "$pkg/.host.KonnectedDeviceAdminReceiver"
    $a11yComponent = "$pkg/com.shamim.remotemonitor.host.KonnectedKeepAliveAccessibilityService"

    Write-Host "  -> Configuring Restricted Settings, Device Admin, and Accessibility Stay-Alive on $serial..." -ForegroundColor Cyan

    & adb -s $serial shell appops set $pkg ACCESS_RESTRICTED_SETTINGS allow
    & adb -s $serial shell appops set $pkg RUN_ANY_IN_BACKGROUND allow
    & adb -s $serial shell dumpsys deviceidle whitelist +$pkg | Out-Null
    & adb -s $serial shell am set-standby-bucket $pkg active | Out-Null

    $dpmOut = (& adb -s $serial shell dpm set-active-admin --user 0 $adminComponent 2>&1) -join "`n"
    if ($LASTEXITCODE -eq 0)
    {
        Write-Host "  -> Device Admin GRANTED: $adminComponent" -ForegroundColor Green
    }
    else
    {
        Write-Warning "  -> dpm set-active-admin returned exit $LASTEXITCODE : $dpmOut"
    }

    $existingRaw = (& adb -s $serial shell settings get secure enabled_accessibility_services)
    $existing = if ($null -eq $existingRaw)
    {
        ""
    }
    else
    {
        ($existingRaw -join "").Trim()
    }
    $entries = @()
    if (-not [string]::IsNullOrWhiteSpace($existing) -and $existing -ne "null")
    {
        $entries = $existing.Split(':') | ForEach-Object { $_.Trim() } | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
    }
    $shortA11y = "$pkg/.host.KonnectedKeepAliveAccessibilityService"
    if (($entries -notcontains $a11yComponent) -and ($entries -notcontains $shortA11y))
    {
        $entries = @($entries) + $a11yComponent
    }
    $merged = ($entries -join ":")
    & adb -s $serial shell settings put secure enabled_accessibility_services "$merged"
    & adb -s $serial shell settings put secure accessibility_enabled 1
    if ($LASTEXITCODE -eq 0)
    {
        Write-Host "  -> Accessibility Stay-Alive ENABLED: $a11yComponent" -ForegroundColor Green
    }
    else
    {
        Write-Warning "  -> Failed to update enabled_accessibility_services on $serial"
    }
}

Test-And-InstallApp -serial $HostDeviceSerial -expectedModel "SM-A566B" -apkPath $androidApk -roleName "KonnectedHost (Galaxy A56)"
Grant-KonnectedHostPersistence -serial $HostDeviceSerial
Test-And-InstallApp -serial $ViewerDeviceSerial -expectedModel "SM-S908U1" -apkPath $viewerApk -roleName "KonnectedMilon (Galaxy S22 Ultra)"

Write-Host "`n=== Safe Cross-Guard Deployment Complete ===" -ForegroundColor Green

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCDhLWxfg9o3YjYw
# eN3C0UWiKw2Yl7znem5m25uSgMc7j6CCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IOKzXE3h2FZhF2sbIYTEPmuspBJfBdRwbd/SkdGCCKyPMA0GCSqGSIb3DQEBAQUA
# BIIBAKcuYp6AXEdZhW0kSbduvyH8tfIPuPC8IhQwLDArOO/rMH7FaDX6POAdWRBA
# 1iPKM05JxEqLsykG/0jtPcTh5wADwRpSWwrc40XbE+yoUy8hRxKEy5Dl5Odq3pdK
# 9kZ7SrVE1hYBkiFVnzjw46kA4eOhP3l3w8xzHfHcPjRgypRrkvT9x6LdkxaOalAI
# Rl+eNbdoR5zfQYhkxdC/1n6/kXRWHakvclJhTqbJdFOK7zjR25v1v4XFi9cvlzI7
# G93JaNVF733TVGbsiURE59PlVo9/QuGLSe19LmjKCEcqdXfERLGn71sXj2qjxOhY
# 1a9dsFgVfCSWSH+ZbCrH2cIx52Q=
# SIG # End signature block

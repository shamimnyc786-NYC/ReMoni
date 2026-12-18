<#
.SYNOPSIS
    Automated ADB reconnect & port persistence helper for RemoteMonitor physical devices (A56 Host & S22 Viewer).
.DESCRIPTION
    Checks connected ADB devices, reconnects configured wireless/Tailscale IPs,
    sets ADB TCP/IP mode on port 5555, and ensures devices are online without manual port entry.
    Compatible with Windows PowerShell 5.1 and PowerShell 7+.
#>

[CmdletBinding()]
param(
    [string]$SdkRoot = 'E:\Android\Sdk'
)
Set-StrictMode -Version Latest


$ErrorActionPreference = 'Stop'

. (Join-Path (Split-Path -Parent $PSScriptRoot) 'FleetConfig.ps1')
$Fleet = Get-FleetConfig
$DeviceIps = @($Fleet.HostIp, $Fleet.ViewerIp) | Where-Object { $_ }
if (-not $DeviceIps) { Assert-FleetValue '' 'Device IPs (REMONI_HOST_IP / REMONI_VIEWER_IP)' }

$adb = Join-Path $SdkRoot 'platform-tools\adb.exe'
if (-not (Test-Path -LiteralPath $adb)) {
    throw "adb.exe not found at '$adb'."
}

Write-Host "=== RemoteMonitor ADB Auto-Connect & Port 5555 Persistence ===" -ForegroundColor Cyan

& $adb start-server | Out-Null

foreach ($targetIp in $DeviceIps) {
    Write-Host "Connecting to device at $($targetIp):5555..." -ForegroundColor Yellow
    $serial = "$($targetIp):5555"
    & $adb connect $serial
    if ((& $adb -s $serial get-state) -eq 'device' -and -not ((& $adb -s $serial reverse --list) -match ' tcp:3001 tcp:3001$')) {
        & $adb -s $serial reverse --no-rebind tcp:3001 tcp:3001
    }
}

Start-Sleep -Seconds 2
Write-Host "`nCurrent ADB Devices:" -ForegroundColor Green
& $adb devices -l

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCAZtsLmspW/Y2QS
# jl5GeiFbMZZYJZOcoqk6gIIEaB5SZqCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IN6AZAE1St2GQveLJgUJ542lbJ7PsMVDMkmqnPErIuXeMA0GCSqGSIb3DQEBAQUA
# BIIBAHvGfFL5M3mxUb+Iox6TQT5C5PgGzTAx9EmhDd9fMK2b/sRYyUFe767YMHvC
# t0kYGWkKh1LGgdFRD5Lcb1Y1liVNmJiUMrYNvEmGBT93DOFjK9tAOHWVFWn5Y8Q8
# t+JTOcWc/p7D0uyUl8S1Ylf2J8xghfvM0YhQo2m0bcdmEz0FaKQzwyHU3fscu0NJ
# x8dNJdYOR4zDYFm/3RS17iexcG556ygM/WmldJ+w8oOq9jwR3XKbP7VjttE+FRc+
# AXFG4Gv0qWgg+yP3mgADgQuznFC6fetMfh2zhXV15QKJPEkZBaskyB2hFsyOMbpM
# d7svDRPBLpU/VK+42pb6Z2uMvwg=
# SIG # End signature block

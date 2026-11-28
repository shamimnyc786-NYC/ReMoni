<#
.SYNOPSIS
    Registers KonnectedMeshWatchdog.ps1 in Windows Task Scheduler with Highest Privileges
    (zero UAC prompts at logon or on-demand launch).

.PARAMETER ScriptPath
    Destination path where KonnectedMeshWatchdog.ps1 is installed.
    Default: $env:USERPROFILE\KonnectedWatchdog\KonnectedMeshWatchdog.ps1

.PARAMETER WorkspaceRoot
    RemoteMonitor project root passed to the watchdog.
    Default: C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor

.PARAMETER Headless
    If set, schedules the watchdog in -Headless background mode (no WinForms GUI).
#>
#Requires -Version 5.1
[CmdletBinding()]
param(
    [string]$ScriptPath    = (Join-Path $env:USERPROFILE "KonnectedWatchdog\KonnectedMeshWatchdog.ps1"),
    [string]$WorkspaceRoot = "C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor",
    [switch]$Headless
)

$ErrorActionPreference = "Stop"

# --- Mandatory Self-Elevation ---
$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $hostExe = try { (Get-Process -Id $PID).Path } catch { "powershell.exe" }
    $argList = "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" -ScriptPath `"$ScriptPath`" -WorkspaceRoot `"$WorkspaceRoot`""
    if ($Headless.IsPresent) { $argList += " -Headless" }
    Start-Process -FilePath $hostExe -ArgumentList $argList -Verb RunAs
    exit 0
}

# Copy sibling KonnectedMeshWatchdog.ps1 into install dir if needed
$installDir = Split-Path -Parent $ScriptPath
New-Item -ItemType Directory -Path $installDir -Force | Out-Null
$localSource = Join-Path (Split-Path -Parent $PSCommandPath) "KonnectedMeshWatchdog.ps1"
if ((Test-Path $localSource) -and ($localSource -ne $ScriptPath)) {
    Copy-Item -Path $localSource -Destination $ScriptPath -Force
}

if (-not (Test-Path $ScriptPath)) {
    throw "KonnectedMeshWatchdog.ps1 not found at '$ScriptPath'. Place it next to this script or pass -ScriptPath."
}

$pwshCmd = Get-Command "pwsh.exe" -ErrorAction SilentlyContinue
$shellExe = if ($pwshCmd) { $pwshCmd.Source } else { "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" }

$taskArgs = if ($Headless.IsPresent) {
    "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$ScriptPath`" -WorkspaceRoot `"$WorkspaceRoot`" -Headless"
} else {
    "-STA -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$ScriptPath`" -WorkspaceRoot `"$WorkspaceRoot`""
}

$taskName  = "KonnectedMeshWatchdogAdmin"
$currentId = [Security.Principal.WindowsIdentity]::GetCurrent().Name

$action    = New-ScheduledTaskAction -Execute $shellExe -Argument $taskArgs -WorkingDirectory $installDir
$trigger   = New-ScheduledTaskTrigger -AtLogOn -User $currentId
$taskPrin  = New-ScheduledTaskPrincipal -UserId $currentId -LogonType Interactive -RunLevel Highest
$settings  = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable `
    -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -RestartCount 3 `
    -RestartInterval (New-TimeSpan -Minutes 1) `
    -MultipleInstances IgnoreNew

Register-ScheduledTask `
    -TaskName $taskName `
    -Action $action `
    -Trigger $trigger `
    -Principal $taskPrin `
    -Settings $settings `
    -Description "Konnected Mesh Watchdog v3.0 (Admin / Highest Privileges, zero UAC prompt)" `
    -Force | Out-Null

# Export XML backup alongside script
$xmlPath = Join-Path $installDir "KonnectedMeshWatchdogAdmin.xml"
$xmlText = Export-ScheduledTask -TaskName $taskName
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($xmlPath, $xmlText, $utf8NoBom)

Write-Host "Registered Scheduled Task '$taskName' (RunLevel: Highest, User: $currentId)." -ForegroundColor Green
Write-Host "Exported XML backup to: $xmlPath" -ForegroundColor Cyan
Write-Host "To launch immediately without UAC: Start-ScheduledTask -TaskName '$taskName'" -ForegroundColor Yellow

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCBcR0nGQQDQPrUh
# g7+PrIh4B+bhLDPY0Mgo+QIt8Fm1faCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IJDga6BGEO95AgPUc/ywQR3pTyC/TzPOQDB/ojCFGkdgMA0GCSqGSIb3DQEBAQUA
# BIIBAARofnswC2mlvoFfJRQ+y9lBS4degjYTgx6zhBlI3WVxcOsKf6MoHXtSHooa
# nBz47NlQbq0vJDb53WFA6VpfRNIg8DocY4mlMGzuLNNviL63UdMd/u3PhEiO6Y3H
# rgph5ehR4auiiihjPxbjZB8B+NpVKgZkQBK7YbtBwZ6eL+mwGMn2XdE/yG8fuf2i
# FpQDcbO8eTIZFbD6zc7ICdYMKeEOZCrTF0xgGfMYouDyjp2l5FtzZfGIOClN2fYW
# ebHz7B3yb7sVfWeHjGQlwMOxK1USzVc0KnWoygwhwF8Y8znq+ilGe0XHgdgoIaVf
# cDxborTDa1f//GE7WMydgsM1q8g=
# SIG # End signature block

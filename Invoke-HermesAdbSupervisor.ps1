<#
.SYNOPSIS
    Hermes Agent Helper: Persistent ADB & Tailscale Connection Supervisor.

.DESCRIPTION
    Implements all 4 Hermes operational rules for RemoteMonitor on Windows:
    1. Preflight : Verifies elevated watchdog status, Tailscale direct/DERP peers, and ADB state.
    2. Deploy    : Acquires $env:TEMP\adb_deploy.lock in try/finally, builds optional Gradle APK,
                   and installs explicitly via adb -s <target> install -r -t.
    3. Health    : Non-invasive dumpsys battery (level/temp/status) + tailscale0 IPv4 check.
    4. Triage    : Non-blocking filtered logcat dump (*:E + optional package/tag) to logs/.
    5. Recover   : Single-device adb disconnect -> adb connect -> get-state=device verification.
                   Never calls adb kill-server globally.
#>
#Requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('Preflight', 'Deploy', 'Health', 'Triage', 'Recover', 'StreamAudit')]
    [string]$Action,

    [string]$Target,

    [ValidateSet('androidApp', 'viewerApp')]
    [string]$Module,

    [string]$ApkPath,
    [switch]$SkipBuild,
    [string]$Package,
    [string]$WorkspaceRoot = 'E:\Workspaces\ReMoni',
    [string[]]$AllTargets = @()
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$LockFile  = Join-Path $env:TEMP 'adb_deploy.lock'
$LogDir    = Join-Path $WorkspaceRoot 'logs'
$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
New-Item -ItemType Directory -Path $LogDir -Force | Out-Null

. (Join-Path (Join-Path $PSScriptRoot 'tools') 'FleetConfig.ps1')
$Fleet = Get-FleetConfig
if (-not $AllTargets -or $AllTargets.Count -eq 0) { $AllTargets = @($Fleet.ViewerSerial, $Fleet.HostSerial) | Where-Object { $_ } }
if ($Target -and ($Target -notin $AllTargets)) {
    throw "Target '$Target' is not a configured device. Configured: $($AllTargets -join ', ')."
}

function Get-ToolExe([string]$Name, [string[]]$Fallbacks) {
    $cmd = Get-Command $Name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($f in $Fallbacks) { if (Test-Path $f) { return $f } }
    throw "Required tool '$Name' not found."
}

$AdbExe = Get-ToolExe 'adb' @("$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe", 'C:\platform-tools\adb.exe')
$TsExe  = Get-ToolExe 'tailscale' @('C:\Program Files\Tailscale\tailscale.exe', 'C:\Program Files (x86)\Tailscale\tailscale.exe')

function Invoke-NativeCmd([string]$Exe, [string[]]$ArgList, [int]$TimeoutMs = 15000, [string]$WorkingDir = $WorkspaceRoot) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName               = $Exe
    $psi.WorkingDirectory       = $WorkingDir
    $psi.Arguments              = ($ArgList | ForEach-Object { if ($_ -match '\s') { '"' + $_.Replace('"', '\"') + '"' } else { $_ } }) -join ' '
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError  = $true
    $psi.UseShellExecute        = $false
    $psi.CreateNoWindow         = $true

    $p = New-Object System.Diagnostics.Process
    $p.StartInfo = $psi
    [void]$p.Start()
    $outTask = $p.StandardOutput.ReadToEndAsync()
    $errTask = $p.StandardError.ReadToEndAsync()

    if (-not $p.WaitForExit($TimeoutMs)) {
        try { $p.Kill() } catch {}
        $p.Dispose()
        return [PSCustomObject]@{ Ok = $false; ExitCode = -2; StdOut = ''; StdErr = "Timed out (${TimeoutMs}ms)" }
    }
    [void]$outTask.Wait(1000)
    [void]$errTask.Wait(1000)
    $res = [PSCustomObject]@{
        Ok       = ($p.ExitCode -eq 0)
        ExitCode = $p.ExitCode
        StdOut   = if ($outTask.IsCompleted) { $outTask.Result.Trim() } else { '' }
        StdErr   = if ($errTask.IsCompleted) { $errTask.Result.Trim() } else { '' }
    }
    $p.Dispose()
    return $res
}

function Invoke-Preflight {
    $watchdogRunning = $false
    $watchdogDetail  = 'Not detected'
    try {
        $task = Get-ScheduledTask -TaskName 'KonnectedMeshWatchdogAdmin' -ErrorAction SilentlyContinue
        if ($task -and ($task.State -eq 'Running' -or $task.State -eq 'Ready')) {
            $watchdogRunning = $true
            $watchdogDetail  = "ScheduledTask KonnectedMeshWatchdogAdmin is $($task.State)"
        }
    } catch {}
    if (-not $watchdogRunning) {
        $proc = Get-CimInstance Win32_Process -Filter "Name='pwsh.exe' OR Name='powershell.exe'" -ErrorAction SilentlyContinue |
            Where-Object { $_.CommandLine -like '*KonnectedMeshWatchdog*' } |
            Select-Object -First 1
        if ($proc) {
            $watchdogRunning = $true
            $watchdogDetail  = "Watchdog process active (PID $($proc.ProcessId))"
        }
    }

    $tsRes = Invoke-NativeCmd $TsExe @('status', '--json') 6000
    if (-not $tsRes.Ok -or -not $tsRes.StdOut) {
        throw "tailscale status --json failed: $($tsRes.StdErr)"
    }
    $tsJson = $tsRes.StdOut | ConvertFrom-Json

    $nodeReport = @()
    foreach ($t in $AllTargets) {
        $ip = ($t -split ':')[0]
        $peerMatch = $null
        if ($tsJson.Peer) {
            foreach ($prop in $tsJson.Peer.PSObject.Properties) {
                if ($prop.Value.TailscaleIPs -contains $ip) {
                    $peerMatch = $prop.Value
                    break
                }
            }
        }
        $tsOnline = if ($peerMatch) { [bool]$peerMatch.Online } else { $false }
        $routeMode = if (-not $peerMatch) {
            'Missing'
        } elseif ($peerMatch.CurAddr) {
            "direct ($($peerMatch.CurAddr))"
        } elseif ($peerMatch.Relay) {
            "derp ($($peerMatch.Relay))"
        } else {
            'unknown'
        }

        $adbState = Invoke-NativeCmd $AdbExe @('-s', $t, 'get-state') 3000
        $stateTxt = if ($adbState.Ok -and $adbState.StdOut) { $adbState.StdOut } else { "FAILED ($($adbState.StdErr))" }

        $nodeReport += [PSCustomObject]@{
            Target    = $t
            HostName  = if ($peerMatch) { $peerMatch.HostName } else { 'Unknown' }
            TsOnline  = $tsOnline
            TsRoute   = $routeMode
            AdbState  = $stateTxt
            Ready     = ($tsOnline -and $stateTxt -eq 'device')
        }
    }

    $summary = [PSCustomObject]@{
        Timestamp       = (Get-Date).ToString('o')
        WatchdogActive  = $watchdogRunning
        WatchdogDetail  = $watchdogDetail
        BackendState    = $tsJson.BackendState
        DeployLockFound = (Test-Path $LockFile)
        Nodes           = $nodeReport
    }
    $summary | ConvertTo-Json -Depth 5
}

function Invoke-SafeDeploy {
    if (-not $Target) { throw "Explicit -Target (one of: $($AllTargets -join ', ')) is required for Deploy." }
    if (-not $Module -and -not $ApkPath) { throw "Specify -Module (androidApp or viewerApp) or -ApkPath." }

    # Verify target state before locking
    $st = Invoke-NativeCmd $AdbExe @('-s', $Target, 'get-state') 3000
    if (-not ($st.Ok -and $st.StdOut -eq 'device')) {
        throw "Target $Target is not ready (get-state: '$($st.StdOut) $($st.StdErr)'). Run -Action Recover -Target $Target first."
    }

    # Acquire deployment lockfile inside try/finally
    [System.IO.File]::WriteAllText($LockFile, "HermesDeploy Target=$Target Module=$Module PID=$PID Time=$((Get-Date).ToString('o'))", $Utf8NoBom)
    Write-Host "[LOCK] Acquired $LockFile" -ForegroundColor Yellow

    try {
        if (-not $SkipBuild.IsPresent -and $Module) {
            $gradlew = Join-Path $WorkspaceRoot 'gradlew.bat'
            if (-not (Test-Path $gradlew)) { throw "gradlew.bat not found in $WorkspaceRoot" }
            Write-Host "[BUILD] Running :${Module}:assembleDebug..." -ForegroundColor Cyan
            $buildRes = Invoke-NativeCmd 'cmd.exe' @('/c', $gradlew, ":${Module}:assembleDebug", '--no-daemon') 300000 $WorkspaceRoot
            if (-not $buildRes.Ok) {
                throw "Gradle build failed (Exit $($buildRes.ExitCode)): $($buildRes.StdErr)`n$($buildRes.StdOut)"
            }
        }

        $resolvedApk = $ApkPath
        if (-not $resolvedApk) {
            $apkDir = Join-Path $WorkspaceRoot "$Module\build\outputs\apk\debug"
            $prefName = if ($Module -eq 'androidApp') { 'KonnectedHost.apk' } else { 'KonnectedMilon.apk' }
            $prefPath = Join-Path $apkDir $prefName
            if (Test-Path $prefPath) {
                $resolvedApk = $prefPath
            } else {
                $latest = Get-ChildItem -Path $apkDir -Filter '*.apk' -ErrorAction SilentlyContinue |
                    Sort-Object LastWriteTime -Descending | Select-Object -First 1
                if ($latest) { $resolvedApk = $latest.FullName }
            }
        }
        if (-not $resolvedApk -or -not (Test-Path $resolvedApk)) {
            throw "APK not found for module '$Module'."
        }

        Write-Host "[INSTALL] adb -s $Target install -r -g --user 0 -t $resolvedApk" -ForegroundColor Cyan
        $instRes = Invoke-NativeCmd $AdbExe @('-s', $Target, 'install', '-r', '-g', '--user', '0', '-t', $resolvedApk) 300000
        if (-not $instRes.Ok -or ($instRes.StdOut -notmatch 'Success')) {
            throw "APK install failed on ${Target}: $($instRes.StdOut) $($instRes.StdErr)"
        }
        Write-Host "[OK] Installed $resolvedApk -> $Target" -ForegroundColor Green
    } finally {
        if (Test-Path $LockFile) {
            Remove-Item -Path $LockFile -Force -ErrorAction SilentlyContinue
            Write-Host "[UNLOCK] Removed $LockFile" -ForegroundColor Yellow
        }
    }
}

function Invoke-HealthCheck {
    $targetsToCheck = if ($Target) { @($Target) } else { $AllTargets }
    $results = @()

    foreach ($t in $targetsToCheck) {
        $bat = Invoke-NativeCmd $AdbExe @('-s', $t, 'shell', 'dumpsys battery') 5000
        $ipr = Invoke-NativeCmd $AdbExe @('-s', $t, 'shell', 'ip -f inet addr show tailscale0') 5000

        $level = if ($bat.StdOut -match 'level:\s*(\d+)') { [int]$Matches[1] } else { $null }
        $tempC = if ($bat.StdOut -match 'temperature:\s*(\d+)') { [math]::Round(([int]$Matches[1]) / 10.0, 1) } else { $null }
        $ac    = if ($bat.StdOut -match 'AC powered:\s*(\w+)') { $Matches[1] } else { 'unknown' }
        $usb   = if ($bat.StdOut -match 'USB powered:\s*(\w+)') { $Matches[1] } else { 'unknown' }
        $tsIp  = if ($ipr.StdOut -match 'inet\s+(100\.\d+\.\d+\.\d+/\d+)') { $Matches[1] } else { 'none' }

        $results += [PSCustomObject]@{
            Target      = $t
            BatteryPct  = $level
            TempC       = $tempC
            AcPowered   = $ac
            UsbPowered  = $usb
            Tailscale0  = $tsIp
            ThermalWarn = ($null -ne $tempC -and $tempC -ge 42.0)
        }
    }
    $results | ConvertTo-Json -Depth 4
}

function Invoke-LogcatTriage {
    if (-not $Target) { throw "Explicit -Target is required for Triage." }
    $safeIp  = ($Target -replace '[:\.]', '_')
    $stamp   = (Get-Date).ToString('yyyyMMdd_HHmmss')
    $outFile = Join-Path $LogDir ("logcat_{0}_{1}.log" -f $safeIp, $stamp)

    $adbArgs = @('-s', $Target, 'logcat', '-d', '-v', 'time', '*:E')
    if ($Package) {
        $pidRes = Invoke-NativeCmd $AdbExe @('-s', $Target, 'shell', "pidof $Package") 4000
        $appPid = ($pidRes.StdOut -split '\s+')[0]
        if ($appPid -match '^\d+$') {
            $adbArgs = @('-s', $Target, 'logcat', '-d', '-v', 'time', "--pid=$appPid")
        }
    }

    $lc = Invoke-NativeCmd $AdbExe $adbArgs 15000
    if (-not $lc.Ok) {
        throw "Logcat dump failed on ${Target}: $($lc.StdErr)"
    }
    [System.IO.File]::WriteAllText($outFile, $lc.StdOut, $Utf8NoBom)
    Write-Host "[TRIAGE] Saved non-blocking logcat dump to: $outFile ($(($lc.StdOut -split "`n").Count) lines)" -ForegroundColor Green
}

function Invoke-SingleRecover {
    if (-not $Target) { throw "Explicit -Target is required for Recover." }
    if (Test-Path $LockFile) {
        throw "Deployment lockfile ($LockFile) is active. Aborting single-device disconnect/reconnect."
    }

    Write-Host "[RECOVER] Disconnecting $Target..." -ForegroundColor Yellow
    [void](Invoke-NativeCmd $AdbExe @('disconnect', $Target) 4000)
    Start-Sleep -Seconds 1

    Write-Host "[RECOVER] Reconnecting $Target..." -ForegroundColor Cyan
    $conn = Invoke-NativeCmd $AdbExe @('connect', $Target) 5000
    Start-Sleep -Seconds 2

    $st = Invoke-NativeCmd $AdbExe @('-s', $Target, 'get-state') 3000
    if ($st.Ok -and $st.StdOut -eq 'device') {
        Write-Host "[RECOVER] SUCCESS: $Target get-state=device ($($conn.StdOut))" -ForegroundColor Green
    } else {
        throw "Recovery verification failed for ${Target}: get-state='$($st.StdOut) $($st.StdErr)'"
    }
}

function Invoke-StreamAudit {
    $auditResults = @()
    $timestamp = (Get-Date).ToString('o')

    foreach ($t in $AllTargets) {
        $ip = ($t -split ':')[0]

        # 1. Tailscale ping
        $pingRes = Invoke-NativeCmd $TsExe @('ping', '--c', '3', $ip) 15000
        $routeInfo = 'unknown'
        $rttMs = $null
        if ($pingRes.Ok -and $pingRes.StdOut) {
            if ($pingRes.StdOut -match 'via\s+([^\s]+)\s+in\s+(\d+)ms') {
                $routeInfo = $Matches[1]
                $rttMs = [int]$Matches[2]
            } elseif ($pingRes.StdOut -match 'in\s+(\d+)ms') {
                $routeInfo = 'direct'
                $rttMs = [int]$Matches[1]
            }
        }

        # 2. ADB battery & thermal check
        $bat = Invoke-NativeCmd $AdbExe @('-s', $t, 'shell', 'dumpsys battery') 5000
        $level = if ($bat.StdOut -match 'level:\s*(\d+)') { [int]$Matches[1] } else { $null }
        $tempC = if ($bat.StdOut -match 'temperature:\s*(\d+)') { [math]::Round(([int]$Matches[1]) / 10.0, 1) } else { $null }
        $thermalWarn = ($null -ne $tempC -and $tempC -ge 40.0)
        $thermalCrit = ($null -ne $tempC -and $tempC -ge 42.0)

        # 3. Socket listeners on target device (the configured host or viewer device)
        $netstatRes = Invoke-NativeCmd $AdbExe @('-s', $t, 'shell', 'ss -tuln') 5000
        if (-not $netstatRes.Ok -or -not $netstatRes.StdOut) {
            $netstatRes = Invoke-NativeCmd $AdbExe @('-s', $t, 'shell', 'netstat -an') 5000
        }
        $tcp8765Bound = ($netstatRes.StdOut -match '8765')
        $udp8766Bound = ($netstatRes.StdOut -match '8766')

        # 4. TCP 8765 control plane reachability check from host
        $tcpControlReachable = $false
        try {
            $tcpClient = New-Object System.Net.Sockets.TcpClient
            $iar = $tcpClient.BeginConnect($ip, 8765, $null, $null)
            $success = $iar.AsyncWaitHandle.WaitOne(2000, $false)
            if ($success) {
                $tcpClient.EndConnect($iar)
                $tcpControlReachable = $true
            }
            $tcpClient.Close()
        } catch {}

        $auditResults += [PSCustomObject]@{
            Target              = $t
            IP                  = $ip
            PingRoute           = $routeInfo
            RttMs               = $rttMs
            BatteryPct          = $level
            TempC               = $tempC
            ThermalWarn         = $thermalWarn
            ThermalCrit         = $thermalCrit
            Tcp8765Bound        = $tcp8765Bound
            Udp8766Bound        = $udp8766Bound
            TcpControlReachable = $tcpControlReachable
        }
    }

    $auditRecord = [PSCustomObject]@{
        Timestamp       = $timestamp
        DeployLockFound = (Test-Path $LockFile)
        Audits          = $auditResults
    }

    $auditLogFile = Join-Path $LogDir "stream_audit.log"
    if (Test-Path $auditLogFile) {
        $fi = Get-Item $auditLogFile
        if ($fi.Length -gt 5 * 1024 * 1024) {
            $archiveLog = $auditLogFile + "." + (Get-Date -Format "yyyyMMdd_HHmmss") + ".bak"
            Move-Item $auditLogFile $archiveLog -Force
        }
    }

    $jsonLine = $auditRecord | ConvertTo-Json -Compress
    Add-Content -Path $auditLogFile -Value $jsonLine -Encoding utf8
    Write-Output $jsonLine
}

switch ($Action) {
    'Preflight'   { Invoke-Preflight }
    'Deploy'      { Invoke-SafeDeploy }
    'Health'      { Invoke-HealthCheck }
    'Triage'      { Invoke-LogcatTriage }
    'Recover'     { Invoke-SingleRecover }
    'StreamAudit' { Invoke-StreamAudit }
}

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCAq69H31ShC0jdS
# 8idRBsKncAbED79viOKvjNNYfddbV6CCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IChE5RK6T2LW8ZU2vQcJ/KGxDqt9/hKU6YpFuWq+p7MlMA0GCSqGSIb3DQEBAQUA
# BIIBAIdkXpC+Fpqi5fVhXHUqEa9NUSm21WSxIMtgJdn34OoOQp8BgqVC5wqICltY
# ZhHe2l2KO30BoJpmTDCXAFHDXLzKDtyIKtQYrWf3Ik2MBKrGmPCSrRod95bC11TC
# xpgNr5T0UYP8vhvixl/7p38K+FgOkCFfn/Lpcn1CKmEo/h5dTH/+yVyh35PilTY5
# H7eQMJLgIvdyFoLGXxdVewp9y8a7VwWfp0hQyw1aGIMg5gBZwwMdVc9OBseWDNe/
# zp995TUNVXqdqU6sVxn3aCsOrQsbNqI/9CtzaBnh/clxLjrtzZ9m9Xpdz/6wFQLy
# KT6Bp/CvTA70GohrrVV/D9QN9/o=
# SIG # End signature block

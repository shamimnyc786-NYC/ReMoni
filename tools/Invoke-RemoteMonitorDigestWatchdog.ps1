param(
    [switch]$RegisterTask,
    [switch]$ForceRun,
    [switch]$ReportDigestResult
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# Jarvis's live data folder (same rule as stack_runtime.py), not the retired ~\ShamimStack copy.
$script:StackRoot = if ($env:SHAMIMSTACK_DATA_DIR) { $env:SHAMIMSTACK_DATA_DIR } else { Join-Path $HOME '.shamimstack' }
$script:ToolRoot = $PSScriptRoot
$script:StatePath = Join-Path $ToolRoot 'state\digest_watchdog_state.json'
$script:AuditPath = Join-Path $ToolRoot 'state\digest_watchdog.jsonl'
$script:DigestPath = Join-Path $ToolRoot 'Send-TranscriptSummaryEmail.ps1'
$script:TestPath = Join-Path $ToolRoot 'Test-TranscriptSummaryEmail.ps1'
$script:CredentialPath = Join-Path $ToolRoot '.smtp_cred.xml'
$script:FleetPath = Join-Path $HOME 'Tools\fleet-ips.json'
$script:JarvisHistory = Join-Path $StackRoot 'jarvis_chat_history.jsonl'
$script:HealAudit = Join-Path $StackRoot 'heal_audit.jsonl'
$script:WatchIntervalMinutes = 15
$script:DigestIntervalHours = 2
$script:FailureCooldownMinutes = 30

function Write-WatchdogLog([string]$Action, [string]$Result, [string]$Detail) {
    $now = Get-Date
    $clean = ($Detail -replace '[\r\n]+', ' ').Trim()
    $record = [ordered]@{
        ts = $now.ToString('yyyy-MM-dd HH:mm:ss')
        role = 'DIGEST_WATCHDOG'
        text = "$Action [$Result] $clean"
    }
    $line = ($record | ConvertTo-Json -Compress -Depth 5) + "`n"
    foreach($path in @($script:AuditPath,$script:JarvisHistory)) {
        [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($path))
        [IO.File]::AppendAllText($path,$line,[Text.UTF8Encoding]::new($false))
    }
    $heal = [ordered]@{
        ts = $now.ToString('yyyy-MM-dd HH:mm:ss')
        tier = 0
        fault = 'remonidigest'
        action = $Action
        result = $Result
    }
    [IO.File]::AppendAllText($script:HealAudit,(($heal | ConvertTo-Json -Compress -Depth 5) + "`n"),[Text.UTF8Encoding]::new($false))
    if ($ReportDigestResult -and $Action -in 'digest-run','digest-delivery','digest-script') {
        Write-Output "REMONI_DIGEST_RESULT=$Result"
    }
    [pscustomobject]@{Time=$now;Action=$Action;Result=$Result;Detail=$clean}
}

function Save-WatchdogState([hashtable]$State) {
    [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($script:StatePath))
    $tmp = "$($script:StatePath).$([guid]::NewGuid().ToString('N')).tmp"
    [IO.File]::WriteAllText($tmp,($State | ConvertTo-Json -Depth 6),[Text.UTF8Encoding]::new($false))
    Move-Item -LiteralPath $tmp -Destination $script:StatePath -Force
}

function Load-WatchdogState {
    if(Test-Path -LiteralPath $script:StatePath) {
        try { return (Get-Content -LiteralPath $script:StatePath -Raw | ConvertFrom-Json -AsHashtable) }
        catch { Write-WatchdogLog 'state-read' 'WARN' 'Invalid watchdog state; starting with bounded defaults.' }
    }
    return @{}
}

function Test-TcpPort([string]$HostName,[int]$Port,[int]$TimeoutMs=500) {
    $client=[Net.Sockets.TcpClient]::new()
    try {
        $task=$client.ConnectAsync($HostName,$Port)
        return $task.Wait($TimeoutMs) -and $client.Connected
    } catch { return $false }
    finally { $client.Dispose() }
}

function Invoke-BoundedProcess([string]$FilePath,[string[]]$Arguments,[int]$TimeoutSeconds=8) {
    $info=[Diagnostics.ProcessStartInfo]::new()
    $info.FileName=$FilePath
    $info.UseShellExecute=$false
    $info.CreateNoWindow=$true
    $info.RedirectStandardOutput=$true
    $info.RedirectStandardError=$true
    foreach($arg in $Arguments) { [void]$info.ArgumentList.Add($arg) }
    $process=[Diagnostics.Process]::new()
    $process.StartInfo=$info
    if(-not $process.Start()) { throw "Could not start $([IO.Path]::GetFileName($FilePath))" }
    $stdoutTask=$process.StandardOutput.ReadToEndAsync()
    $stderrTask=$process.StandardError.ReadToEndAsync()
    if(-not $process.WaitForExit($TimeoutSeconds*1000)) {
        try { $process.Kill($true) } catch { }
        throw "$([IO.Path]::GetFileName($FilePath)) timed out after $TimeoutSeconds seconds"
    }
    [pscustomobject]@{ExitCode=$process.ExitCode;Stdout=$stdoutTask.Result;Stderr=$stderrTask.Result}
}

function Get-FleetTargets {
    $fleet=Get-Content -LiteralPath $script:FleetPath -Raw | ConvertFrom-Json
    @(
        [pscustomobject]@{Name='Galaxy A56 Host';Target="$($fleet.GalaxyA56.IPv4):$($fleet.GalaxyA56.AdbPort)"},
        [pscustomobject]@{Name='Galaxy S22 Ultra Viewer';Target="$($fleet.S22Ultra.IPv4):$($fleet.S22Ultra.AdbPort)"}
    )
}

function Get-AdbDevices([string]$AdbPath) {
    $result=Invoke-BoundedProcess $AdbPath @('devices','-l') 8
    if($result.ExitCode -ne 0) { throw 'adb devices failed' }
    $result.Stdout
}

function Invoke-FleetHeal {
    $adb=Get-Command adb -ErrorAction SilentlyContinue
    if(-not $adb) { Write-WatchdogLog 'adb-check' 'FAIL' 'adb executable is not on PATH'; return $false }
    $allOk=$true
    foreach($device in Get-FleetTargets) {
        try {
            $devices=Get-AdbDevices $adb.Source
            if($devices -notmatch "(?m)^$([regex]::Escape($device.Target))\s+device\b") {
                $connect=Invoke-BoundedProcess $adb.Source @('connect',$device.Target) 8
                $devices=Get-AdbDevices $adb.Source
                if($devices -notmatch "(?m)^$([regex]::Escape($device.Target))\s+device\b") {
                    $allOk=$false
                    Write-WatchdogLog 'adb-reconnect' 'FAIL' "$($device.Name) remains unavailable after one reconnect attempt"
                } else {
                    Write-WatchdogLog 'adb-reconnect' 'PASS' "$($device.Name) reconnected"
                }
            } else {
                Write-WatchdogLog 'adb-check' 'PASS' "$($device.Name) connected"
            }
        } catch {
            $allOk=$false
            Write-WatchdogLog 'adb-check' 'FAIL' "$($device.Name): $($_.Exception.GetType().Name)"
        }
    }
    $allOk
}

function Register-DigestTask {
    $pwsh=(Get-Command pwsh -ErrorAction Stop).Source
    $args="-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    $action=New-ScheduledTaskAction -Execute $pwsh -Argument $args -WorkingDirectory $script:ToolRoot
    $trigger=New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) `
        -RepetitionInterval (New-TimeSpan -Minutes $script:WatchIntervalMinutes) `
        -RepetitionDuration (New-TimeSpan -Days 3650)
    $settings=New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 8)
    $principal=New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" `
        -LogonType Interactive -RunLevel Limited
    Register-ScheduledTask -TaskName 'RemoteMonitor-Digest-Watchdog' -Action $action `
        -Trigger $trigger -Settings $settings -Principal $principal -Force | Out-Null
    Write-WatchdogLog 'register-task' 'PASS' '15-minute watchdog registered with StartWhenAvailable'
}

if($RegisterTask) { Register-DigestTask; return }

$state=Load-WatchdogState
$stamp=[DateTimeOffset]::UtcNow
Write-WatchdogLog 'diagnostic-start' 'RUNNING' 'Beginning bounded RemoteMonitor digest health check'

$ports=@{
    jarvis=(Test-TcpPort '127.0.0.1' 8771)
    freellm=(Test-TcpPort '127.0.0.1' 3001)
    telemetry=(Test-TcpPort '127.0.0.1' 8772)
    retired31415=(Test-TcpPort '127.0.0.1' 31415)
    retired11434=(Test-TcpPort '127.0.0.1' 11434)
    retired1339=(Test-TcpPort '127.0.0.1' 1339)
    retired8773=(Test-TcpPort '127.0.0.1' 8773)
    retired10100=(Test-TcpPort '127.0.0.1' 10100)
}
foreach($key in @('jarvis','freellm','telemetry')) {
    Write-WatchdogLog "port-$key" $(if($ports[$key]){'PASS'}else{'FAIL'}) $(if($ports[$key]){'listening'}else{'closed'})
}
foreach($rp in @(@('31415','retired31415'), @('11434','retired11434'), @('1339','retired1339'), @('8773','retired8773'), @('10100','retired10100'))) {
    if($ports[$rp[1]]) { Write-WatchdogLog "port-$($rp[0])" 'P0' 'Retired port unexpectedly has a listener' }
    else { Write-WatchdogLog "port-$($rp[0])" 'PASS' 'retired port remains closed' }
}

$apiOk=$false
try { $health=Invoke-RestMethod 'http://127.0.0.1:8771/health' -TimeoutSec 3; $apiOk=($health.ok -eq $true) } catch { }
Write-WatchdogLog 'jarvis-health' $(if($apiOk){'PASS'}else{'FAIL'}) 'JARVIS /health probe'

$adbOk=Invoke-FleetHeal
try {
    $syncTok = [Environment]::GetEnvironmentVariable('SHAMIMSTACK_API_TOKEN', 'User')
    if ([string]::IsNullOrWhiteSpace($syncTok)) { $syncTok = [Environment]::GetEnvironmentVariable('SHAMIMSTACK_API_TOKEN', 'Process') }
    $syncHeaders = if (-not [string]::IsNullOrWhiteSpace($syncTok)) { @{ Authorization = "Bearer $syncTok" } } else { @{} }
    $null=Invoke-RestMethod 'http://127.0.0.1:8771/sync-wires' -Method Post `
        -Headers $syncHeaders -ContentType 'application/json' -Body '{}' -TimeoutSec 20
    Write-WatchdogLog 'wire-sync' 'PASS' 'JARVIS sync-wires completed'
} catch { Write-WatchdogLog 'wire-sync' 'FAIL' $_.Exception.GetType().Name }

$sdkFile=Join-Path (Split-Path -Parent $ToolRoot) 'local.properties'
$sdkValue=''
if(Test-Path -LiteralPath $sdkFile) {
    $sdkLine=Get-Content -LiteralPath $sdkFile | Where-Object {$_ -match '^sdk\.dir='} | Select-Object -First 1
    if($sdkLine) { $sdkValue=$sdkLine.Substring(8).Replace('\\','\').Replace('\:',':') }
}
$sdkOk=($sdkValue -and (Test-Path -LiteralPath $sdkValue))
Write-WatchdogLog 'remoni-sdk' $(if($sdkOk){'PASS'}else{'FAIL'}) $(if($sdkOk){'local.properties SDK path exists'}else{'local.properties SDK path missing or invalid'})

$taskInfo=Get-ScheduledTaskInfo -TaskName 'RemoteMonitor-Digest-Watchdog' -ErrorAction SilentlyContinue
$lastSuccess=$null
if($state.ContainsKey('LastSuccessUtc') -and $state['LastSuccessUtc']) { try {$lastSuccess=[DateTimeOffset]::Parse([string]$state['LastSuccessUtc']).ToUniversalTime()}catch{} }
$lastAttempt=$null
if($state.ContainsKey('LastAttemptUtc') -and $state['LastAttemptUtc']) { try {$lastAttempt=[DateTimeOffset]::Parse([string]$state['LastAttemptUtc']).ToUniversalTime()}catch{} }
$digestDue=$ForceRun -or -not $lastSuccess -or ($stamp-$lastSuccess).TotalHours -ge $script:DigestIntervalHours
$retryAllowed=$ForceRun -or -not $lastAttempt -or ($stamp-$lastAttempt).TotalMinutes -ge $script:FailureCooldownMinutes

if(-not (Test-Path -LiteralPath $script:DigestPath)) {
    Write-WatchdogLog 'digest-script' 'FAIL' 'Send-TranscriptSummaryEmail.ps1 missing from active workspace'
} elseif(-not (Test-Path -LiteralPath $script:CredentialPath)) {
    Write-WatchdogLog 'digest-delivery' 'BLOCKED' 'SMTP DPAPI credential file is missing; report generation is allowed but email delivery is not'
} elseif($digestDue -and $retryAllowed) {
    try {
        $test=Invoke-BoundedProcess (Get-Command pwsh).Source @('-NoProfile','-File',$script:TestPath) 90
        if($test.ExitCode -ne 0) { throw 'digest regression tests failed' }
        Write-WatchdogLog 'digest-tests' 'PASS' 'offline digest regression suite passed'
        $digestArgs=@('-NoProfile','-ExecutionPolicy','Bypass','-File',$script:DigestPath,
            '-SendNow','-HostTargets','100.80.120.118:5555','-ViewerTarget','100.83.234.40:5555','-HoursBack','2')
        $run=Invoke-BoundedProcess (Get-Command pwsh).Source $digestArgs 180
        $combined=$run.Stdout + ' ' + $run.Stderr
        if($run.ExitCode -ne 0) { throw 'digest runner returned a nonzero exit code' }
        if($combined -match 'Digest email sent:') {
            $state.LastSuccessUtc=$stamp.ToString('o')
            $state.LastAttemptUtc=$stamp.ToString('o')
            Write-WatchdogLog 'digest-run' 'PASS' 'SMTP accepted the digest; checkpoint updated by digest runner'
        } else {
            $state.LastAttemptUtc=$stamp.ToString('o')
            Write-WatchdogLog 'digest-run' 'FAIL' 'Runner finished without SMTP acceptance; inspect local report and runner output'
        }
    } catch {
        $state.LastAttemptUtc=$stamp.ToString('o')
        Write-WatchdogLog 'digest-run' 'FAIL' $_.Exception.Message
    }
} elseif(-not $digestDue) {
    Write-WatchdogLog 'digest-run' 'SKIP' 'Last successful delivery is within the two-hour interval'
} elseif(-not $retryAllowed) {
    Write-WatchdogLog 'digest-run' 'COOLDOWN' 'A failed attempt occurred within the 30-minute retry window'
}

$state.LastCheckUtc=$stamp.ToString('o')
Save-WatchdogState $state
Write-WatchdogLog 'diagnostic-end' 'PASS' "ADB=$adbOk; ReMoniSdk=$sdkOk; JARVIS=$apiOk; ScheduledTask=$([bool]$taskInfo)"

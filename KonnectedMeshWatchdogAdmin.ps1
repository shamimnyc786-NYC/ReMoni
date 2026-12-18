<#
.SYNOPSIS
    Konnected Mesh Watchdog v3.5 (Gold Standard - Port 8765 Only + Auto TCP/5555 + scrcpy 4.0+)
    Elevated Self-Healing ADB / Tailscale Watchdog with Sole-Host Enforcement
    (configured via fleet.hostIp), Dynamic Wireless-ADB -> :5555 Promotion, Tailscale-Only IPv4 Routing,
    Deploy Lockouts, scrcpy 4.0+ Mirroring, and StrictMode Safety.
#>
#Requires -Version 5.1
[CmdletBinding()]
param(
    [string]$WorkspaceRoot = "E:\Workspaces\ReMoni",
    [string[]]$Targets = @(),
    [string]$SoleHostIp = "",
    [int]$IntervalSeconds = 20,
    [switch]$Headless
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Continue"

. (Join-Path (Join-Path $PSScriptRoot 'tools') 'FleetConfig.ps1')
$Fleet = Get-FleetConfig
if (-not $Targets -or $Targets.Count -eq 0) { $Targets = @($Fleet.ViewerSerial, $Fleet.HostSerial) | Where-Object { $_ } }
if (-not $SoleHostIp) { $SoleHostIp = $Fleet.HostIp }
Assert-FleetValue $SoleHostIp "Sole host IP (-SoleHostIp)"

#region Helpers & Elevation
function Get-SafeProp {
    param([object]$Object, [string]$PropertyName, [object]$Default = $null)
    if ($null -eq $Object) { return $Default }
    $prop = $Object.PSObject.Properties[$PropertyName]
    if ($null -eq $prop) { return $Default }
    return $prop.Value
}

function Test-IsAdministrator {
    try {
        $identity  = [Security.Principal.WindowsIdentity]::GetCurrent()
        $principal = New-Object Security.Principal.WindowsPrincipal($identity)
        return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    } catch { return $false }
}

function Build-RelaunchArguments {
    param([string]$ScriptFile, [hashtable]$BoundParams, [object[]]$UnboundArgs, [bool]$RequireSta)
    $argTokens = New-Object System.Collections.Generic.List[string]
    if ($RequireSta) { $argTokens.Add("-STA") }
    $argTokens.Add("-NoProfile")
    $argTokens.Add("-ExecutionPolicy")
    $argTokens.Add("Bypass")
    $argTokens.Add("-File")
    $argTokens.Add('"' + $ScriptFile.Replace('"', '\"') + '"')
    if ($BoundParams) {
        foreach ($key in $BoundParams.Keys) {
            $val = $BoundParams[$key]
            if ($val -is [System.Management.Automation.SwitchParameter]) {
                if ($val.IsPresent) { $argTokens.Add("-$key") }
            } elseif ($val -is [System.Array]) {
                $argTokens.Add("-$key")
                $argTokens.Add((($val | ForEach-Object { '"' + ([string]$_).Replace('"', '\"') + '"' }) -join ","))
            } else {
                $argTokens.Add("-$key")
                $argTokens.Add('"' + ([string]$val).Replace('"', '\"') + '"')
            }
        }
    }
    if ($UnboundArgs -and @($UnboundArgs).Count -gt 0) {
        foreach ($ua in $UnboundArgs) {
            $s = [string]$ua
            if ($s -match '\s') { $argTokens.Add('"' + $s.Replace('"', '\"') + '"') } else { $argTokens.Add($s) }
        }
    }
    return ($argTokens -join " ")
}

$scriptFile = $PSCommandPath
if ([string]::IsNullOrWhiteSpace($scriptFile)) {
    $scriptFile = [string](Get-SafeProp -Object $MyInvocation.MyCommand -PropertyName "Path" -Default "")
}

$isInteractivePaste = [string]::IsNullOrWhiteSpace($scriptFile)
$needSta = (-not $Headless.IsPresent) -and ([System.Threading.Thread]::CurrentThread.ApartmentState -ne [System.Threading.ApartmentState]::STA)
$isAdmin = Test-IsAdministrator

if (-not $isAdmin -or $needSta) {
    if ($isInteractivePaste) {
        Write-Warning "Cannot auto-relaunch from interactive paste. Run from an elevated STA PowerShell session."
        if (-not $isAdmin) { return }
    } else {
        $currentHostExe = try { (Get-Process -Id $PID -ErrorAction Stop).Path } catch { $null }
        if ([string]::IsNullOrWhiteSpace($currentHostExe)) {
            $pwshCmd = Get-Command "pwsh.exe" -ErrorAction SilentlyContinue
            $currentHostExe = if ($pwshCmd) { $pwshCmd.Source } else { "powershell.exe" }
        }
        $argString = Build-RelaunchArguments -ScriptFile $scriptFile -BoundParams $PSBoundParameters -UnboundArgs $args -RequireSta (-not $Headless.IsPresent)
        try {
            if (-not $isAdmin) { Start-Process -FilePath $currentHostExe -ArgumentList $argString -Verb RunAs -ErrorAction Stop | Out-Null }
            else { Start-Process -FilePath $currentHostExe -ArgumentList $argString -ErrorAction Stop | Out-Null }
            exit 0
        } catch { Write-Error "Elevation required or cancelled: $($_.Exception.Message)"; exit 1 }
    }
}

try { [System.Diagnostics.Process]::GetCurrentProcess().PriorityClass = [System.Diagnostics.ProcessPriorityClass]::AboveNormal } catch {}

$script:MutexOwned = $false
$script:AppMutex   = $null
try {
    $createdNew = $false
    $script:AppMutex = New-Object System.Threading.Mutex($false, "Global\KonnectedMeshWatchdogV3AdminMutex", [ref]$createdNew)
    try { $script:MutexOwned = $script:AppMutex.WaitOne(0, $false) }
    catch [System.Threading.AbandonedMutexException] { $script:MutexOwned = $true }
} catch { $script:MutexOwned = $true }

if (-not $script:MutexOwned) {
    if (-not $Headless.IsPresent) {
        Add-Type -AssemblyName System.Windows.Forms
        [System.Windows.Forms.MessageBox]::Show("Konnected Mesh Watchdog v3.5 (Admin) is already running.", "Already Running", "OK", "Information") | Out-Null
    }
    if ($script:AppMutex) { try { $script:AppMutex.Dispose() } catch {} }
    if ($isInteractivePaste) { return } else { exit 0 }
}

if (-not $Headless.IsPresent) {
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing
    [System.Windows.Forms.Application]::EnableVisualStyles()
}
#endregion

#region Paths, Config & Tool Discovery
$InstallDir = if (-not $isInteractivePaste) { Split-Path -Parent $scriptFile } else { Join-Path $env:USERPROFILE "KonnectedWatchdog" }
if (-not (Test-Path $InstallDir)) { New-Item -ItemType Directory -Path $InstallDir -Force | Out-Null }
$ConfigFile = Join-Path $InstallDir "config.json"

$ProjectRoot = $WorkspaceRoot
if (Test-Path $ConfigFile) {
    try {
        $cfg = Get-Content $ConfigFile -Raw | ConvertFrom-Json
        $cfgRoot = [string](Get-SafeProp $cfg "ProjectRoot" "")
        if ($cfgRoot -and (Test-Path $cfgRoot)) { $ProjectRoot = $cfgRoot }
    } catch {}
}

$LogBaseDir = if (Test-Path $ProjectRoot) { Join-Path $ProjectRoot "logs" } else { Join-Path $InstallDir "logs" }
New-Item -ItemType Directory -Path $LogBaseDir -Force | Out-Null
$AdminLogFile = Join-Path $LogBaseDir "watchdog_admin.log"

$DiagDir = Join-Path ([Environment]::GetFolderPath("MyDocuments")) "RemoteMonitor"
New-Item -ItemType Directory -Path $DiagDir -Force | Out-Null
$DiagMd   = Join-Path $DiagDir "AGENT_LIVE_DIAGNOSTICS.md"
$DiagJson = Join-Path $DiagDir "AGENT_LIVE_DIAGNOSTICS.json"
$LockFile = Join-Path $env:TEMP "adb_deploy.lock"

function Get-ToolPath([string]$name, [string[]]$fallbacks) {
    foreach ($f in $fallbacks) { if (Test-Path $f) { return $f } }
    $cmd = Get-Command $name -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    return $null
}

$TsExe     = Get-ToolPath "tailscale" @("C:\Program Files\Tailscale\tailscale.exe", "C:\Program Files (x86)\Tailscale\tailscale.exe")
$AdbExe    = Get-ToolPath "adb" @("$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe", "C:\platform-tools\adb.exe", "C:\Tools\scrcpy\adb.exe")
$ScrcpyExe = Get-ToolPath "scrcpy" @("C:\Tools\scrcpy\scrcpy.exe", "C:\scrcpy\scrcpy.exe")

function Save-Config([string]$root) {
    try {
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        [System.IO.File]::WriteAllText($ConfigFile, (@{ ProjectRoot = $root } | ConvertTo-Json), $utf8NoBom)
    } catch {}
}

function Resolve-ProjectRootUI([string]$currentRoot) {
    if ($currentRoot -and (Test-Path (Join-Path $currentRoot "androidApp")) -and (Test-Path (Join-Path $currentRoot "viewerApp"))) { return $currentRoot }
    $searchRoots = @((Join-Path $env:USERPROFILE "AndroidStudioProjects"), $env:USERPROFILE) | Select-Object -Unique | Where-Object { $_ -and (Test-Path $_) }
    foreach ($base in $searchRoots) {
        foreach ($d in (Get-ChildItem -Path $base -Directory -ErrorAction SilentlyContinue)) {
            if ((Test-Path (Join-Path $d.FullName "androidApp")) -and (Test-Path (Join-Path $d.FullName "viewerApp"))) {
                Save-Config $d.FullName
                return $d.FullName
            }
        }
    }
    if (-not $Headless.IsPresent) {
        $dlg = New-Object System.Windows.Forms.FolderBrowserDialog
        $dlg.Description = "Select RemoteMonitor / Konnected project root"
        if ($dlg.ShowDialog() -eq [System.Windows.Forms.DialogResult]::OK) { Save-Config $dlg.SelectedPath; return $dlg.SelectedPath }
    }
    return $null
}
#endregion

#region Shared State
$sync = [hashtable]::Synchronized(@{
    Busy                  = $false
    SelfHealEnabled       = $true
    Headless              = $Headless.IsPresent
    TsExe                 = $TsExe
    AdbExe                = $AdbExe
    ScrcpyExe             = $ScrcpyExe
    DiagMd                = $DiagMd
    DiagJson              = $DiagJson
    AdminLogFile          = $AdminLogFile
    LockFile              = $LockFile
    StaleLockSeconds      = 180
    LogRotateBytes        = 5242880
    ProjectRoot           = $ProjectRoot
    SoleHostIp            = $SoleHostIp
    PrimaryTargets        = @($Targets)
    BothTargetsFailStreak = 0
    FirewallReady         = $false
    TailscaleInterface    = "Tailscale"
    DeployLockActive      = $false
    DeployLockReason      = "None"
    LogQueue              = [System.Collections.Concurrent.ConcurrentQueue[string]]::new()
    UiDirty               = $false
    Rows                  = @()
    LastReport            = ""
    StatusText            = "Initializing (Admin / Sole Host: $SoleHostIp)..."
    KpiMesh               = "SCANNING"
    KpiMeshColor          = "Amber"
    KpiHost               = "SCANNING"
    KpiHostColor          = "Amber"
    KpiAdb                = "0"
    KpiAdbColor           = "Amber"
    KpiLock               = "CLEAR"
    KpiLockColor          = "Green"
    KpiIde                = "CHECKING"
    KpiIdeColor           = "Amber"
    HealCount             = 0
    IssueCount            = 0
    CircuitBreaker        = @{}
    Cooldowns             = @{}
    DetectedPeers         = @()
    DetectedAdb           = @()
})
#endregion

#region Background Worker
$WorkerBlock = {
    param($sync, $Action, $ExtraParam)

    Set-StrictMode -Version Latest
    $ErrorActionPreference = "Continue"

    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    $soleHost  = [string]$sync.SoleHostIp
    $hostPkg   = "com.shamim.remotemonitor"
    $viewerPkg = "com.shamim.remotemonitor.viewer"

    function Get-SafeProp {
        param([object]$Object, [string]$PropertyName, [object]$Default = $null)
        if ($null -eq $Object) { return $Default }
        $prop = $Object.PSObject.Properties[$PropertyName]
        if ($null -eq $prop) { return $Default }
        return $prop.Value
    }

    function Write-StructuredLog {
        param([string]$Level, [string]$Component, [string]$Message, [hashtable]$Data = @{})
        $tsIso   = (Get-Date).ToString("o")
        $tsShort = (Get-Date).ToString("HH:mm:ss")
        $uiLine  = "[$tsShort] [$Level] [$Component] $Message"
        $sync.LogQueue.Enqueue($uiLine)
        if ($sync.Headless) { Write-Host $uiLine }

        $record = [ordered]@{ timestamp = $tsIso; level = $Level; component = $Component; message = $Message }
        if ($Data -and $Data.Count -gt 0) { $record["data"] = $Data }
        $jsonLine = ($record | ConvertTo-Json -Compress -Depth 4)

        $logMutex = $null; $acquired = $false
        try {
            $logMutex = New-Object System.Threading.Mutex($false, "Global\KonnectedWatchdogLogMutex")
            try { $acquired = $logMutex.WaitOne(2000) } catch [System.Threading.AbandonedMutexException] { $acquired = $true }
            $logPath = $sync.AdminLogFile
            $logDir  = Split-Path -Parent $logPath
            if (-not (Test-Path $logDir)) { New-Item -ItemType Directory -Path $logDir -Force | Out-Null }
            if (Test-Path $logPath) {
                $fi = Get-Item $logPath -ErrorAction SilentlyContinue
                if ($fi -and $fi.Length -ge $sync.LogRotateBytes) {
                    $archive = Join-Path $logDir ("watchdog_admin_{0}.log" -f (Get-Date).ToString("yyyyMMdd_HHmmss"))
                    Move-Item -Path $logPath -Destination $archive -Force -ErrorAction SilentlyContinue
                    Get-ChildItem -Path $logDir -Filter "watchdog_admin_*.log" -ErrorAction SilentlyContinue |
                        Sort-Object LastWriteTime -Descending | Select-Object -Skip 5 | Remove-Item -Force -ErrorAction SilentlyContinue
                }
            }
            [System.IO.File]::AppendAllText($logPath, ($jsonLine + [Environment]::NewLine), $utf8NoBom)
        } catch {} finally {
            if ($acquired -and $logMutex) { try { $logMutex.ReleaseMutex() } catch {} }
            if ($logMutex) { try { $logMutex.Dispose() } catch {} }
        }
    }

    function Write-AtomicFile([string]$path, [string]$content) {
        $tmp = "$path.tmp"
        [System.IO.File]::WriteAllText($tmp, $content, $utf8NoBom)
        Move-Item -Path $tmp -Destination $path -Force
    }

    function Test-Ipv4Literal([string]$ip) { return ($ip -match '^(?:\d{1,3}\.){3}\d{1,3}$') }

    function Test-TcpFast([string]$TargetHost, [int]$Port, [int]$TimeoutMs = 700) {
        if ([string]::IsNullOrWhiteSpace($TargetHost)) { return $false }
        $c = $null
        try {
            $c = New-Object System.Net.Sockets.TcpClient
            $iar = $c.BeginConnect($TargetHost, $Port, $null, $null)
            $ok = $iar.AsyncWaitHandle.WaitOne($TimeoutMs, $false)
            if ($ok -and $c.Connected) { $c.EndConnect($iar); return $true }
            return $false
        } catch { return $false }
        finally { if ($c) { try { $c.Close(); $c.Dispose() } catch {} } }
    }

    function Invoke-Cmd([string]$Exe, [string[]]$ArgsList, [int]$TimeoutMs = 5000) {
        if (-not $Exe) { return @{ Ok = $false; ExitCode = -1; StdOut = ""; StdErr = "Executable not found"; Out = "Executable not found" } }
        $p = $null
        try {
            $psi = New-Object System.Diagnostics.ProcessStartInfo
            $psi.FileName = $Exe
            $psi.Arguments = ($ArgsList | ForEach-Object { if ($_ -match '\s') { '"' + $_.Replace('"', '\"') + '"' } else { $_ } }) -join " "
            $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
            $psi.UseShellExecute = $false; $psi.CreateNoWindow = $true
            $p = New-Object System.Diagnostics.Process
            $p.StartInfo = $psi
            [void]$p.Start()
            $stdoutTask = $p.StandardOutput.ReadToEndAsync()
            $stderrTask = $p.StandardError.ReadToEndAsync()
            if (-not $p.WaitForExit($TimeoutMs)) {
                try { $p.Kill() } catch {}
                return @{ Ok = $false; ExitCode = -2; StdOut = ""; StdErr = "Timed out ($TimeoutMs ms)"; Out = "Timed out ($TimeoutMs ms)" }
            }
            [void]$stdoutTask.Wait(1000); [void]$stderrTask.Wait(1000)
            $stdout = if ($stdoutTask.IsCompleted) { $stdoutTask.Result.Trim() } else { "" }
            $stderr = if ($stderrTask.IsCompleted) { $stderrTask.Result.Trim() } else { "" }
            $combined = (@($stdout, $stderr) | Where-Object { $_ -ne "" }) -join "`n"
            return @{ Ok = ($p.ExitCode -eq 0); ExitCode = $p.ExitCode; StdOut = $stdout; StdErr = $stderr; Out = $combined }
        } catch {
            return @{ Ok = $false; ExitCode = -3; StdOut = ""; StdErr = $_.Exception.Message; Out = $_.Exception.Message }
        } finally { if ($p) { try { $p.Dispose() } catch {} } }
    }

    function Test-CooldownReady([string]$key, [int]$seconds) {
        $until = $sync.Cooldowns[$key]
        if ($until -and (Get-Date) -lt $until) { return $false }
        $sync.Cooldowns[$key] = (Get-Date).AddSeconds($seconds)
        return $true
    }

    function Can-Heal([string]$key) {
        $cb = $sync.CircuitBreaker[$key]
        if (-not $cb) { return $true }
        if ($cb.Fails -ge 3 -and (Get-Date) -lt $cb.NextTry) { return $false }
        if ((Get-Date) -ge $cb.NextTry) { $sync.CircuitBreaker[$key] = @{ Fails = 0; NextTry = (Get-Date) } }
        return $true
    }

    function Record-HealResult([string]$key, [bool]$success) {
        if ($success) {
            $sync.CircuitBreaker[$key] = @{ Fails = 0; NextTry = (Get-Date) }
            $sync.HealCount++
        } else {
            $prev  = if ($sync.CircuitBreaker[$key]) { $sync.CircuitBreaker[$key].Fails } else { 0 }
            $fails = $prev + 1
            $nextTry = if ($fails -ge 3) { (Get-Date).AddMinutes(5) } else { (Get-Date).AddSeconds(30) }
            $sync.CircuitBreaker[$key] = @{ Fails = $fails; NextTry = $nextTry }
            if ($fails -eq 3) { Write-StructuredLog "WARN" "CircuitBreaker" "Circuit breaker tripped for '$key' (3 failures). Backing off 5 min." @{ key = $key } }
        }
    }

    function Ensure-TailscaleServiceRunning {
        $svc = Get-Service -Name "Tailscale" -ErrorAction SilentlyContinue
        if (-not $svc) { return @{ Ok = $false; Note = "Tailscale service not installed" } }
        if ($svc.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
            Write-StructuredLog "WARN" "TailscaleSvc" "Tailscale service status is '$($svc.Status)'. Restarting..."
            try {
                Restart-Service -Name "Tailscale" -Force -ErrorAction Stop
                $svc.WaitForStatus([System.ServiceProcess.ServiceControllerStatus]::Running, [TimeSpan]::FromSeconds(15))
                $sync.HealCount++
            } catch { return @{ Ok = $false; Note = "Restart-Service failed: $($_.Exception.Message)" } }
        }
        if ($sync.TsExe) {
            $deadline = (Get-Date).AddSeconds(30)
            while ((Get-Date) -lt $deadline) {
                $st = Invoke-Cmd $sync.TsExe @("status", "--json") 4000
                if ($st.Ok -and $st.StdOut) {
                    try {
                        $j = $st.StdOut | ConvertFrom-Json
                        if ((Get-SafeProp $j "BackendState" "") -eq "Running") { return @{ Ok = $true; Note = "BackendState: Running"; StatusJson = $j } }
                    } catch {}
                }
                Start-Sleep -Milliseconds 1500
            }
            return @{ Ok = $false; Note = "BackendState timeout" }
        }
        return @{ Ok = $true; Note = "Service Running (CLI missing)" }
    }

    function Ensure-TailscaleFirewallRules {
        try {
            $tsAdapter = Get-NetAdapter -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -like "*Tailscale*" -or $_.InterfaceDescription -like "*Tailscale*" } |
                Select-Object -First 1
            $ifaceAlias = if ($tsAdapter) { $tsAdapter.Name } else { "Tailscale" }
            $sync.TailscaleInterface = $ifaceAlias

            # Strictly Ports 5555, 8765 (Tailscale) + 41641 P2P (Any). Zero Port 8766 rules.
            $rules = @(
                @{ Name = "Konnected-ADB-Tailscale-Inbound-5555";      DisplayName = "Konnected Watchdog - ADB TCP 5555 Inbound (Tailscale)";      Direction = "Inbound";  Protocol = "TCP"; PortParam = "LocalPort";  Port = 5555;  ScopeToTs = $true  },
                @{ Name = "Konnected-ADB-Tailscale-Outbound-5555";     DisplayName = "Konnected Watchdog - ADB TCP 5555 Outbound (Tailscale)";     Direction = "Outbound"; Protocol = "TCP"; PortParam = "RemotePort"; Port = 5555;  ScopeToTs = $true  },
                @{ Name = "Konnected-Control-Tailscale-Inbound-8765";  DisplayName = "Konnected Watchdog - Control TCP 8765 Inbound (Tailscale)";  Direction = "Inbound";  Protocol = "TCP"; PortParam = "LocalPort";  Port = 8765;  ScopeToTs = $true  },
                @{ Name = "Konnected-Control-Tailscale-Outbound-8765"; DisplayName = "Konnected Watchdog - Control TCP 8765 Outbound (Tailscale)"; Direction = "Outbound"; Protocol = "TCP"; PortParam = "RemotePort"; Port = 8765;  ScopeToTs = $true  },
                @{ Name = "Konnected-Tailscale-P2P-Inbound-41641";     DisplayName = "Konnected Watchdog - Tailscale P2P UDP 41641 Inbound";       Direction = "Inbound";  Protocol = "UDP"; PortParam = "LocalPort";  Port = 41641; ScopeToTs = $false },
                @{ Name = "Konnected-Tailscale-P2P-Outbound-41641";    DisplayName = "Konnected Watchdog - Tailscale P2P UDP 41641 Outbound";      Direction = "Outbound"; Protocol = "UDP"; PortParam = "RemotePort"; Port = 41641; ScopeToTs = $false }
            )

            foreach ($r in $rules) {
                $existing = Get-NetFirewallRule -Name $r.Name -ErrorAction SilentlyContinue
                $targetIface = if ($r.ScopeToTs) { $ifaceAlias } else { "Any" }
                if (-not $existing) {
                    $params = @{ Name = $r.Name; DisplayName = $r.DisplayName; Direction = $r.Direction; Action = "Allow"; Protocol = $r.Protocol; InterfaceAlias = $targetIface; Profile = "Any"; Enabled = "True"; ErrorAction = "Stop" }
                    $params[$r.PortParam] = $r.Port
                    New-NetFirewallRule @params | Out-Null
                    $sync.HealCount++
                } else {
                    Set-NetFirewallRule -Name $r.Name -Enabled True -Action Allow -InterfaceAlias $targetIface -Profile Any -ErrorAction Stop
                }
            }
            $sync.FirewallReady = $true
            return $true
        } catch {
            Write-StructuredLog "WARN" "Firewall" "Firewall reconciliation failed: $($_.Exception.Message)"
            $sync.FirewallReady = $false
            return $false
        }
    }

    function Get-DeploymentLockStatus {
        if (Test-Path $sync.LockFile) {
            try {
                $item   = Get-Item $sync.LockFile -ErrorAction Stop
                $ageSec = [math]::Round(((Get-Date) - $item.LastWriteTime).TotalSeconds, 1)
                if ($ageSec -gt $sync.StaleLockSeconds) {
                    Remove-Item -Path $sync.LockFile -Force -ErrorAction SilentlyContinue
                    Write-StructuredLog "WARN" "DeployLock" "Removed stale deployment lockfile (${ageSec}s > $($sync.StaleLockSeconds)s)."
                } else {
                    return @{ Active = $true; Reason = "Lockfile active (${ageSec}s / $($sync.StaleLockSeconds)s)" }
                }
            } catch { return @{ Active = $true; Reason = "Lockfile present" } }
        }
        try {
            $procs = @(Get-CimInstance Win32_Process -Filter "Name='adb.exe' OR Name='java.exe' OR Name='javaw.exe'" -ErrorAction SilentlyContinue)
            foreach ($proc in $procs) {
                $cmd = [string](Get-SafeProp $proc "CommandLine" "")
                if ([string]::IsNullOrWhiteSpace($cmd)) { continue }
                if ($proc.Name -ieq "adb.exe" -and $cmd -match '(^|\s)(install|install-multiple|install-multi-package|sync|push)(\s|$)') {
                    return @{ Active = $true; Reason = "Active adb.exe deployment (PID $($proc.ProcessId))" }
                }
                if ($proc.Name -match '^java(w)?\.exe$') {
                    $isGradle      = ($cmd -match 'gradle')
                    $isIdleDaemon  = ($cmd -match 'org\.gradle\.launcher\.daemon\.bootstrap\.GradleDaemon') -and ($cmd -notmatch 'install(Debug|Release|\w*Debug|\w*Release)')
                    $isInstallTask = ($cmd -match '\b(installDebug|installRelease|install\w*Debug|install\w*Release|connected\w*AndroidTest|uninstall\w*)\b')
                    if ($isGradle -and $isInstallTask -and -not $isIdleDaemon) { return @{ Active = $true; Reason = "Active Gradle deployment (PID $($proc.ProcessId))" } }
                }
            }
        } catch {}
        return @{ Active = $false; Reason = "Clear" }
    }

    function Get-ActiveAdbSerials {
        $list = New-Object System.Collections.Generic.List[string]
        $res = Invoke-Cmd $sync.AdbExe @("devices", "-l") 5000
        if ($res.Ok -and $res.StdOut) {
            foreach ($line in ($res.StdOut -split "`r?`n")) {
                if ($line -match '^\s*(\S+)\s+device(\s|$)') {
                    $list.Add($Matches[1].Trim())
                }
            }
        }
        return $list.ToArray()
    }

    function Test-AdbTargetState([string]$target) {
        $res   = Invoke-Cmd $sync.AdbExe @("-s", $target, "get-state") 3000
        $state = $res.StdOut.Trim()
        return @{ Healthy = ($res.Ok -and $state -eq "device"); State = if ($state) { $state } else { $res.Out } }
    }

    function Promote-DynamicSerialTo5555([string]$dynamicSerial, [string]$baseIp, [int]$targetPort = 5555) {
        $canonical = "${baseIp}:${targetPort}"
        Write-StructuredLog "HEAL" "AdbTcp5555" "Promoting dynamic ADB endpoint $dynamicSerial -> $canonical (adb tcpip $targetPort)..."
        $rTcp = Invoke-Cmd $sync.AdbExe @("-s", $dynamicSerial, "tcpip", "$targetPort") 5000
        if (-not $rTcp.Ok) {
            Write-StructuredLog "WARN" "AdbTcp5555" "adb -s $dynamicSerial tcpip $targetPort failed: $($rTcp.Out)"
            return $false
        }

        Start-Sleep -Milliseconds 2200
        for ($i = 1; $i -le 3; $i++) {
            [void](Invoke-Cmd $sync.AdbExe @("connect", $canonical) 3500)
            Start-Sleep -Milliseconds 800
            if ((Test-AdbTargetState $canonical).Healthy) {
                # Only drop the old dynamic transport AFTER :5555 is confirmed healthy
                [void](Invoke-Cmd $sync.AdbExe @("disconnect", $dynamicSerial) 2500)
                Write-StructuredLog "HEAL" "AdbTcp5555" "Promoted $dynamicSerial -> $canonical and disconnected stale dynamic port."
                return $true
            }
        }

        Write-StructuredLog "WARN" "AdbTcp5555" "Could not verify $canonical after tcpip $targetPort; preserving $dynamicSerial."
        return $false
    }

    function Repair-PrimaryTarget([string]$target, [string[]]$attachedSerials, [bool]$allowHeal, [bool]$deployLocked) {
        $targetParts = $target -split ":"
        $baseIp  = $targetParts[0]
        $portInt = if ($targetParts.Count -gt 1 -and ($targetParts[1] -as [int])) { [int]$targetParts[1] } else { 5555 }
        $canonical = "${baseIp}:${portInt}"

        # 1. Already healthy on canonical :5555
        $probe = Test-AdbTargetState $canonical
        if ($probe.Healthy) {
            # Clean up any leftover dynamic port for the SAME IP if :5555 is already active
            if ($allowHeal -and (-not $deployLocked)) {
                $sameIpDynamics = @($attachedSerials | Where-Object { $_ -like "${baseIp}:*" -and $_ -ne $canonical })
                foreach ($dyn in $sameIpDynamics) {
                    [void](Invoke-Cmd $sync.AdbExe @("disconnect", $dyn) 2500)
                    Write-StructuredLog "HEAL" "AdbTcp5555" "Pruned duplicate dynamic endpoint $dyn (already healthy on $canonical)."
                }
            }
            return @{ Target = $canonical; ActiveSerial = $canonical; Healthy = $true; Action = "OK"; Note = "get-state=device" }
        }

        # 2. Check if THIS EXACT IP is already attached on a dynamic Wireless Debugging port (e.g. :39743 / :38169)
        $dynamicForSameIp = @($attachedSerials | Where-Object { $_ -like "${baseIp}:*" -and $_ -ne $canonical } | Select-Object -First 1)
        if ($dynamicForSameIp.Count -gt 0) {
            $dynSerial = $dynamicForSameIp[0]
            if ($allowHeal -and (-not $deployLocked) -and (Can-Heal "tcpip5555_$baseIp") -and (Test-CooldownReady "tcpip5555_cd_$baseIp" 45)) {
                $promoted = Promote-DynamicSerialTo5555 -dynamicSerial $dynSerial -baseIp $baseIp -targetPort $portInt
                Record-HealResult "tcpip5555_$baseIp" $promoted
                if ($promoted) {
                    return @{ Target = $canonical; ActiveSerial = $canonical; Healthy = $true; Action = "PromotedTcp5555"; Note = "Switched $dynSerial -> $canonical" }
                }
            }
            # Even if promotion is paused/cooling down, recognize the live dynamic transport instead of triggering a disconnect storm
            if ((Test-AdbTargetState $dynSerial).Healthy) {
                return @{ Target = $canonical; ActiveSerial = $dynSerial; Healthy = $true; Action = "DynamicPortActive"; Note = "Attached on $dynSerial (pending :$portInt switch)" }
            }
        }

        if (-not $allowHeal) { return @{ Target = $canonical; ActiveSerial = $null; Healthy = $false; Action = "MonitorOnly"; Note = "Probe failed ($($probe.State)); self-heal paused" } }
        if ($deployLocked)   { return @{ Target = $canonical; ActiveSerial = $null; Healthy = $false; Action = "DeferredLockout"; Note = "Probe failed ($($probe.State)); paused by deploy lock" } }

        # 3. Strictly target ONLY this device's IP — NEVER try other peers (e.g. the emulator)
        $backoffs = @(2, 5)
        for ($attempt = 1; $attempt -le $backoffs.Count; $attempt++) {
            Write-StructuredLog "WARN" "AdbHeal" "Target $canonical failed get-state ('$($probe.State)'). Backoff attempt $attempt/2..."
            [void](Invoke-Cmd $sync.AdbExe @("connect", $canonical) 3000)
            Start-Sleep -Seconds $backoffs[$attempt - 1]
            if ((Get-DeploymentLockStatus).Active) { return @{ Target = $canonical; ActiveSerial = $null; Healthy = $false; Action = "DeferredLockout"; Note = "Paused mid-recovery by deploy lock" } }
            if ((Test-AdbTargetState $canonical).Healthy) {
                $sync.HealCount++
                Write-StructuredLog "HEAL" "AdbHeal" "Recovered $canonical on connect attempt $attempt."
                return @{ Target = $canonical; ActiveSerial = $canonical; Healthy = $true; Action = "ConnectAttempt$attempt"; Note = "Recovered $canonical (#$attempt)" }
            }
        }

        if ((Get-DeploymentLockStatus).Active) { return @{ Target = $canonical; ActiveSerial = $null; Healthy = $false; Action = "DeferredLockout"; Note = "Paused before disconnect by deploy lock" } }
        Write-StructuredLog "WARN" "AdbHeal" "Connect attempts failed for $canonical. Issuing adb disconnect + reconnect..."
        [void](Invoke-Cmd $sync.AdbExe @("disconnect", $canonical) 3000)
        Start-Sleep -Milliseconds 1000
        [void](Invoke-Cmd $sync.AdbExe @("connect", $canonical) 3000)
        Start-Sleep -Milliseconds 1500
        if ((Test-AdbTargetState $canonical).Healthy) {
            $sync.HealCount++
            Write-StructuredLog "HEAL" "AdbHeal" "Recovered $canonical after disconnect + reconnect."
            return @{ Target = $canonical; ActiveSerial = $canonical; Healthy = $true; Action = "DisconnectReconnect"; Note = "Recovered $canonical (disconnect+reconnect)" }
        }

        Write-StructuredLog "ERROR" "AdbHeal" "Target $canonical still unreachable (rebooted without Wireless Debugging / :5555 closed)."
        return @{ Target = $canonical; ActiveSerial = $null; Healthy = $false; Action = "Failed"; Note = "Unreachable" }
    }

    function Get-IdeHealth {
        $imeOverride = try { [string](Get-SafeProp (Get-WinDefaultInputMethodOverride -ErrorAction SilentlyContinue) "InputMethodTip" "Unset") } catch { "Unknown" }
        $perWindow   = try { $opt = Get-WinLanguageBarOption -ErrorAction SilentlyContinue; ([bool](Get-SafeProp $opt "IsLegacySwitchingMode" $false) -or [bool](Get-SafeProp $opt "IsLegacySwitchMode" $false)) } catch { $false }
        $vmFile      = Get-ChildItem "$env:APPDATA\Google\AndroidStudio*\studio64.exe.vmoptions" -ErrorAction SilentlyContinue | Select-Object -Last 1
        $imeDisabled = $false
        if ($vmFile) {
            $raw = Get-Content $vmFile.FullName -Raw -ErrorAction SilentlyContinue
            if ($raw -match "-Dawt\.ime\.disabled=true") { $imeDisabled = $true }
        }
        return [PSCustomObject]@{ PerWindowInput = $perWindow; DefaultTip = $imeOverride; StudioVmFile = if ($vmFile) { $vmFile.FullName } else { "Not Found" }; AwtImeDisabled = $imeDisabled }
    }

    function Run-ScanAndHeal([bool]$allowHeal) {
        $lock = Get-DeploymentLockStatus
        $sync.DeployLockActive = $lock.Active
        $sync.DeployLockReason = $lock.Reason

        if ($lock.Active) {
            $sync.StatusText = "PASSIVE MODE (Deploy Lockout: $($lock.Reason)) | Sole Host: $soleHost"
            $sync.KpiLock = "LOCKED (PASSIVE)"; $sync.KpiLockColor = "Amber"
        } else {
            $sync.StatusText = if ($allowHeal) { "Scanning & Enforcing Sole Host $soleHost..." } else { "Scanning Mesh (Sole Host: $soleHost)..." }
            $sync.KpiLock = "CLEAR (ACTIVE)"; $sync.KpiLockColor = "Green"
        }

        $rows   = New-Object System.Collections.Generic.List[object]
        $peers  = New-Object System.Collections.Generic.List[object]
        $adbs   = New-Object System.Collections.Generic.List[object]
        $issues = New-Object System.Collections.Generic.List[string]
        $heals  = New-Object System.Collections.Generic.List[string]

        $tsSvc = Ensure-TailscaleServiceRunning
        if (-not $tsSvc.Ok) { $issues.Add("Tailscale Windows service unhealthy: $($tsSvc.Note)") }
        if (-not $sync.FirewallReady) { [void](Ensure-TailscaleFirewallRules) }

        $tsSelfIp = "N/A"; $magicDns = "Unknown"; $onlinePeerCount = 0; $totalPeerCount = 0
        $soleHostPeerOnline = $false
        $soleHost8765       = $false

        if (-not $sync.TsExe) {
            $issues.Add("Tailscale CLI not found on Windows workstation.")
        } else {
            $ts = $null
            if ($tsSvc.ContainsKey("StatusJson") -and $tsSvc.StatusJson) { $ts = $tsSvc.StatusJson }
            else {
                $res = Invoke-Cmd $sync.TsExe @("status", "--json") 6000
                if ($res.Ok -and $res.StdOut) { try { $ts = $res.StdOut | ConvertFrom-Json } catch { $issues.Add("Tailscale JSON parse error: $($_.Exception.Message)") } }
                else { $issues.Add("Tailscale daemon unreachable: $($res.Out)") }
            }

            if ($ts) {
                $curTailnet = Get-SafeProp $ts "CurrentTailnet" $null
                $magicOn    = [bool](Get-SafeProp $curTailnet "MagicDNSEnabled" $false)
                $magicSfx   = [string](Get-SafeProp $ts "MagicDNSSuffix" "")
                $magicDns   = if ($magicOn) { "Enabled ($magicSfx)" } else { "DISABLED" }

                $selfObj  = Get-SafeProp $ts "Self" $null
                $selfIps  = @((Get-SafeProp $selfObj "TailscaleIPs" @()) | Where-Object { Test-Ipv4Literal $_ })
                $tsSelfIp = if ($selfIps.Count -gt 0) { $selfIps[0] } else { "None" }
                $selfName = [string](Get-SafeProp $selfObj "HostName" $env:COMPUTERNAME)
                $selfOn   = [bool](Get-SafeProp $selfObj "Online" $false)

                $s8765   = Test-TcpFast $tsSelfIp 8765 500
                $fwLabel = if ($sync.FirewallReady) { "FW:OK" } else { "FW:WARN" }
                $rows.Add(@("$selfName (This PC)", "Tailscale Self", $tsSelfIp, $(if ($selfOn) { "ONLINE" } else { "OFFLINE" }), $(if ($s8765) { "OPEN" } else { "closed" }), "N/A", "MagicDNS: $magicDns | $fwLabel | SoleHost=$soleHost"))

                $peerMap = Get-SafeProp $ts "Peer" $null
                if ($peerMap) {
                    foreach ($prop in $peerMap.PSObject.Properties) {
                        $peer = $prop.Value
                        $totalPeerCount++
                        $peerName  = [string](Get-SafeProp $peer "HostName" "unknown")
                        $peerOs    = [string](Get-SafeProp $peer "OS" "unknown")
                        $peerRelay = [string](Get-SafeProp $peer "Relay" "direct")
                        $peerIpv4s = @((Get-SafeProp $peer "TailscaleIPs" @()) | Where-Object { Test-Ipv4Literal $_ })
                        $ip4       = if ($peerIpv4s.Count -gt 0) { $peerIpv4s[0] } else { $null }

                        $online = [bool](Get-SafeProp $peer "Online" $false)
                        if ($online) { $onlinePeerCount++ }
                        $isEmuPeer  = $peerName -like "sdk_gphone*"
                        $isSoleHost = ($ip4 -eq $soleHost) -or ($peerIpv4s -contains $soleHost)

                        $p8765 = $false; $p5555 = $false
                        $note = if ($online) { "Relay: $peerRelay" } else { "OFFLINE in Tailnet" }
                        if ($online -and $ip4) {
                            $p8765 = Test-TcpFast $ip4 8765 800
                            $p5555 = Test-TcpFast $ip4 5555 500
                            if ($isSoleHost) {
                                $soleHostPeerOnline = $true
                                $soleHost8765 = $p8765
                                $note += " | SOLE HOST"
                                if (-not $p8765) { $issues.Add("Sole host $soleHost missing port 8765 listener.") }
                            } else {
                                $note += " | Non-Host"
                                if ($p8765 -and -not $isEmuPeer) { $issues.Add("Non-host peer '$peerName' ($ip4) has port 8765 open; sole host must be $soleHost.") }
                            }
                        } else {
                            $issues.Add("Tailscale peer '$peerName' ($ip4) is OFFLINE.")
                        }

                        $peers.Add([PSCustomObject]@{ Name = $peerName; OS = $peerOs; IP = $ip4; AllIPv4 = $peerIpv4s; Online = $online; IsEmu = $isEmuPeer; IsSoleHost = $isSoleHost; P8765 = $p8765; P5555 = $p5555; Note = $note })
                        $rows.Add(@("$peerName [$peerOs]", "Tailscale Peer", $(if ($ip4) { $ip4 } else { "N/A" }), $(if ($online) { "ONLINE" } else { "OFFLINE" }), $(if ($p8765) { "OPEN" } else { "CLOSED" }), $(if ($p5555) { "OPEN" } else { "closed" }), $note))
                    }
                }
            }
        }

        if ($sync.AdbExe) {
            $attachedSnapshot = Get-ActiveAdbSerials
            $primaryFailCount = 0
            $primaryTotal     = @($sync.PrimaryTargets).Count

            foreach ($t in @($sync.PrimaryTargets)) {
                $tr = Repair-PrimaryTarget -target $t -attachedSerials $attachedSnapshot -allowHeal $allowHeal -deployLocked $lock.Active
                if (-not $tr.Healthy) { $primaryFailCount++; $issues.Add("Primary ADB target $t unhealthy: $($tr.Note)") }
                elseif ($tr.Action -ne "OK") { $heals.Add("Target $t -> $($tr.Note)") }
            }

            if ($primaryTotal -gt 0 -and $primaryFailCount -eq $primaryTotal) {
                if (-not $lock.Active) {
                    $sync.BothTargetsFailStreak++
                    if ($allowHeal -and $sync.BothTargetsFailStreak -ge 3) {
                        Write-StructuredLog "WARN" "AdbHeal" "3 consecutive dual-target failures reached. Restarting ADB server..."
                        [void](Invoke-Cmd $sync.AdbExe @("kill-server") 5000); Start-Sleep -Seconds 2
                        [void](Invoke-Cmd $sync.AdbExe @("start-server") 6000)
                        foreach ($t in @($sync.PrimaryTargets)) { [void](Invoke-Cmd $sync.AdbExe @("connect", $t) 3000) }
                        $sync.BothTargetsFailStreak = 0; $sync.HealCount++
                        $heals.Add("Restarted ADB server after 3 consecutive dual-target failures")
                    }
                }
            } else { $sync.BothTargetsFailStreak = 0 }

            $adbRes = Invoke-Cmd $sync.AdbExe @("devices", "-l") 6000
            if ($adbRes.Ok) {
                $allAdb = @($adbRes.StdOut -split "`r?`n" | Where-Object { $_ -match "\s+(device|offline|unauthorized)(\s|$)" })

                foreach ($bad in @($allAdb | Where-Object { $_ -match "\s+(offline|unauthorized)(\s|$)" })) {
                    $bParts = $bad.Trim() -split "\s+"; $bSerial = $bParts[0]; $bState = $bParts[1]
                    if ($allowHeal -and (-not $lock.Active) -and $bState -eq "offline" -and $bSerial -match ":\d+$" -and ($sync.PrimaryTargets -notcontains $bSerial)) {
                        [void](Invoke-Cmd $sync.AdbExe @("disconnect", $bSerial) 2500)
                        $heals.Add("Disconnected stale offline ADB transport $bSerial"); $sync.HealCount++; continue
                    }
                    $adbs.Add([PSCustomObject]@{ Serial = $bSerial; Model = $bSerial; IsEmu = ($bSerial -like "emulator-*"); IsSoleHost = $false; IP = "N/A"; Listening8765 = $false; Procs = 0; Note = "ADB: $bState" })
                    $rows.Add(@($bSerial, "ADB", "N/A", $bState.ToUpper(), "none", "USB/TCP", "ADB state: $bState"))
                    $issues.Add("ADB device $bSerial is $bState.")
                }

                $activeLines = @($allAdb | Where-Object { $_ -match "\s+device(\s|$)" })
                $hasLocalEmu = @($activeLines | Where-Object { $_ -match "^emulator-\d+" }).Count -gt 0

                foreach ($line in $activeLines) {
                    $serial = ($line.Trim() -split "\s+")[0]
                    $model  = if ($line -match "model:(\S+)") { $Matches[1] } else { $serial }
                    $isEmu  = ($serial -like "emulator-*") -or ($model -like "sdk_gphone*")

                    if ($allowHeal -and (-not $lock.Active) -and $hasLocalEmu -and $isEmu -and $serial -match ":\d+$") {
                        [void](Invoke-Cmd $sync.AdbExe @("disconnect", $serial) 2500)
                        $heals.Add("Removed duplicate ADB emulator transport $serial"); $sync.HealCount++; continue
                    }

                    $ipOut   = (Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "ip -4 -o addr show dev tun0 2>/dev/null || ip -4 -o addr show | grep -E 'tun[0-9]|tailscale'") 3500).StdOut
                    $tsMatch = [regex]::Match($ipOut, '100\.\d+\.\d+\.\d+')
                    $devIp   = if ($tsMatch.Success) { $tsMatch.Value } elseif ($isEmu) { "10.0.2.16 (Emu)" } else { "No Tailscale IP" }

                    $isDesignatedSoleHost = ($serial -like "${soleHost}:*") -or ($ipOut -match [regex]::Escape($soleHost))

                    $sockOut = (Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "ss -tln 2>/dev/null || netstat -tln 2>/dev/null") 3500).StdOut
                    $has8765 = ($sockOut -match ":8765\b") -or ($isDesignatedSoleHost -and (Test-TcpFast $soleHost 8765 500))

                    $psOut       = (Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "ps -A | grep -iE 'remotemonitor|konnected|openkids'") 3500).StdOut
                    $psLines     = @($psOut -split "`r?`n" | Where-Object { $_.Trim() -ne "" })
                    $procCount   = $psLines.Count
                    $hostRunning = @($psLines | Where-Object { $_ -match "(^|\s)$([regex]::Escape($hostPkg))($|\s)" }).Count -gt 0
                    $adbPortTag  = if ($serial -match ":5555$") { "TCP:5555" } elseif ($serial -match ":(\d+)$") { "TCP:$($Matches[1])" } else { "USB/EMU" }
                    $adbNote     = if ($isDesignatedSoleHost) { "SOLE-HOST | Procs=$procCount" } else { "NON-HOST | Procs=$procCount" }

                    if ($isEmu -and $serial -like "emulator-*") {
                        $revOut = (Invoke-Cmd $sync.AdbExe @("-s", $serial, "reverse", "--list") 2500).StdOut
                        if ($revOut -match "tcp:8766" -and $allowHeal -and (-not $lock.Active)) {
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "reverse", "--remove", "tcp:8766") 2500)
                            $heals.Add("Removed forbidden adb reverse tcp:8766 on $serial")
                        }
                        $hasRev = ($revOut -match "tcp:8765")
                        if (-not $hasRev -and $allowHeal -and (-not $lock.Active) -and (Can-Heal "emu_rev_$serial")) {
                            $r1 = Invoke-Cmd $sync.AdbExe @("-s", $serial, "reverse", "tcp:8765", "tcp:8765") 2500
                            $hasRev = $r1.Ok
                            Record-HealResult "emu_rev_$serial" $hasRev
                            if ($hasRev) { $heals.Add("Restored adb reverse tcp:8765 on $serial") }
                        }
                        $adbNote += if ($hasRev) { " | Reverse 8765 OK" } else { " | MISSING adb reverse 8765" }
                        if (-not $hasRev) { $issues.Add("Emulator $serial missing adb reverse 8765.") }
                    }

                    if (-not $isEmu -and (-not $lock.Active)) {
                        if ($allowHeal -and (Test-CooldownReady "doze_$serial" 900)) {
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "dumpsys deviceidle whitelist +$hostPkg") 2500)
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "dumpsys deviceidle whitelist +$viewerPkg") 2500)
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "dumpsys deviceidle whitelist +com.tailscale.ipn") 2500)
                        }
                        if (-not $tsMatch.Success) {
                            if ($allowHeal -and (Can-Heal "ts_wake_$serial") -and (Test-CooldownReady "ts_wake_cd_$serial" 60)) {
                                [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "monkey -p com.tailscale.ipn -c android.intent.category.LAUNCHER 1") 3500)
                                Write-StructuredLog "HEAL" "Device" "Launched Tailscale on $model ($serial)."
                                $heals.Add("Woke Tailscale app on $model ($serial)")
                                Record-HealResult "ts_wake_$serial" $false
                            }
                            $adbNote += " | No 100.x Tailscale IP"
                            $issues.Add("ADB device $model ($serial) has no active 100.x Tailscale IP.")
                        }

                        if ($isDesignatedSoleHost) {
                            if ((-not $has8765) -and $allowHeal -and (Can-Heal "sole_host_wake_$serial") -and (Test-CooldownReady "sole_host_wake_cd_$serial" 60)) {
                                [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "am force-stop $viewerPkg") 2500)
                                [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "monkey -p $hostPkg -c android.intent.category.LAUNCHER 1") 3500)
                                Write-StructuredLog "HEAL" "SoleHost" "Enforced sole host $hostPkg on $soleHost ($serial); 8765=$has8765."
                                $heals.Add("Woke sole host $hostPkg on $soleHost ($serial)")
                                $sync.HealCount++
                            }
                        } else {
                            if ($hostRunning -and $allowHeal -and (Can-Heal "nonhost_stop_$serial")) {
                                [void](Invoke-Cmd $sync.AdbExe @("-s", $serial, "shell", "am force-stop $hostPkg") 2500)
                                Write-StructuredLog "HEAL" "SoleHost" "Stopped rogue $hostPkg running on non-host $model ($serial)."
                                $heals.Add("Stopped rogue host package on non-host $model ($serial)")
                                Record-HealResult "nonhost_stop_$serial" $true
                            }
                        }
                    }

                    $adbs.Add([PSCustomObject]@{ Serial = $serial; Model = $model; IsEmu = $isEmu; IsSoleHost = $isDesignatedSoleHost; IP = $devIp; Listening8765 = $has8765; Procs = $procCount; Note = $adbNote })
                    $rows.Add(@("$model ($serial)", "ADB", $devIp, "ATTACHED", $(if ($has8765) { "LISTENING" } else { "none" }), $adbPortTag, $adbNote))
                }
            }
        }

        $ide = Get-IdeHealth
        if ($allowHeal -and (-not $ide.PerWindowInput -or $ide.DefaultTip -ne "0409:00000409") -and (Can-Heal "win_ime")) {
            try {
                $curLangBar = Get-WinLanguageBarOption -ErrorAction SilentlyContinue
                $legacyBar  = [bool](Get-SafeProp $curLangBar "IsLegacyLanguageBar" $false)
                Set-WinLanguageBarOption -UseLegacySwitchMode -UseLegacyLanguageBar:$legacyBar
                Set-WinDefaultInputMethodOverride -InputTip "0409:00000409"
                $ide = Get-IdeHealth
                $fixed = ($ide.PerWindowInput -and $ide.DefaultTip -eq "0409:00000409")
                Record-HealResult "win_ime" $fixed
                if ($fixed) { $heals.Add("Restored Windows 11 IME isolation") }
            } catch { Record-HealResult "win_ime" $false }
        }
        if (-not $ide.PerWindowInput -or $ide.DefaultTip -ne "0409:00000409") { $issues.Add("Windows 11 IME isolation not fully applied.") }
        if (-not $ide.AwtImeDisabled) { $issues.Add("Android Studio vmoptions missing '-Dawt.ime.disabled=true'.") }

        $sync.KpiMesh      = "$onlinePeerCount / $totalPeerCount Online"
        $sync.KpiMeshColor = if ($onlinePeerCount -gt 0 -and $onlinePeerCount -eq $totalPeerCount) { "Green" } elseif ($onlinePeerCount -gt 0) { "Amber" } else { "Red" }
        $sync.KpiHost      = if ($soleHost8765) { "SOLE OPEN ($soleHost)" } else { "CLOSED ($soleHost)" }
        $sync.KpiHostColor = if ($soleHost8765) { "Green" } else { "Red" }
        $sync.KpiAdb       = "$($adbs.Count) Device(s)"
        $sync.KpiAdbColor  = if ($adbs.Count -gt 0) { "Green" } else { "Amber" }
        $ideOk             = ($ide.PerWindowInput -and $ide.DefaultTip -eq "0409:00000409" -and $ide.AwtImeDisabled)
        $sync.KpiIde       = if ($ideOk) { "HEALTHY" } else { "NEEDS FIX" }
        $sync.KpiIdeColor  = if ($ideOk) { "Green" } else { "Amber" }

        $sb = New-Object System.Text.StringBuilder
        [void]$sb.AppendLine("# Konnected / RemoteMonitor - Live AI Agent Diagnostics (v3.5 Admin Sole-Host / Auto TCP:5555 / Port 8765 Only)")
        [void]$sb.AppendLine(('- **Generated:** {0}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss')))
        [void]$sb.AppendLine(('- **Sole Host Policy:** Enforced (`{0}` is the sole host; Port 8765 only; Port 8766 disabled)' -f $soleHost))
        [void]$sb.AppendLine(('- **Sole Host Port 8765:** `8765={0}` (PeerOnline={1})' -f $soleHost8765, $soleHostPeerOnline))
        [void]$sb.AppendLine(('- **Deployment Lockout:** `{0}` ({1})' -f $sync.DeployLockActive, $sync.DeployLockReason))
        [void]$sb.AppendLine(('- **Tailscale Firewall (5555/8765 + P2P 41641):** `{0}` (Interface: `{1}`)' -f $sync.FirewallReady, $sync.TailscaleInterface))
        [void]$sb.AppendLine(('- **Workstation Tailscale IP:** `{0}` | **MagicDNS:** `{1}`' -f $tsSelfIp, $magicDns))
        [void]$sb.AppendLine(('- **Primary ADB Targets:** `{0}` (Dual-Fail Streak: {1}/3)' -f ($sync.PrimaryTargets -join ', '), $sync.BothTargetsFailStreak))
        [void]$sb.AppendLine(('- **scrcpy Binary:** `{0}`' -f $(if ($sync.ScrcpyExe) { $sync.ScrcpyExe } else { "Not Found" })))
        [void]$sb.AppendLine(('- **Self-Heal Actions This Cycle:** {0} (Session Total: {1})' -f $heals.Count, $sync.HealCount))
        [void]$sb.AppendLine("")
        [void]$sb.AppendLine("## 1. Tailscale Mesh Peers")
        [void]$sb.AppendLine("| Hostname | OS | Tailscale IP | Online | Port 8765 | ADB 5555 | Notes |")
        [void]$sb.AppendLine("|---|---|---|---|---|---|---|")
        foreach ($p in $peers) { [void]$sb.AppendLine(('| {0} | {1} | `{2}` | {3} | {4} | {5} | {6} |' -f $p.Name, $p.OS, $p.IP, $p.Online, $p.P8765, $p.P5555, $p.Note)) }
        [void]$sb.AppendLine("")
        [void]$sb.AppendLine("## 2. ADB Attached Devices & Emulators")
        [void]$sb.AppendLine("| Serial | Model | Tailscale IP | Listening 8765 | Notes |")
        [void]$sb.AppendLine("|---|---|---|---|---|")
        foreach ($d in $adbs) { [void]$sb.AppendLine(('| `{0}` | {1} | `{2}` | {3} | {4} |' -f $d.Serial, $d.Model, $d.IP, $d.Listening8765, $d.Note)) }
        [void]$sb.AppendLine("")
        [void]$sb.AppendLine(("## 3. Detected Blocking Issues ({0})" -f $issues.Count))
        if ($issues.Count -eq 0) { [void]$sb.AppendLine("- All systems nominal. No blocking issues detected.") }
        else { foreach ($iss in $issues) { [void]$sb.AppendLine("- $iss") } }

        $mdText = $sb.ToString()
        Write-AtomicFile $sync.DiagMd $mdText
        $jsonObj = @{
            generated = (Get-Date -Format "o"); elevated = $true; soleHostEnforced = $true; soleHostIp = $soleHost
            soleHostPort8765Open = $soleHost8765; deployLockActive = $sync.DeployLockActive; deployLockReason = $sync.DeployLockReason
            firewallReady = $sync.FirewallReady; tailscaleInterface = $sync.TailscaleInterface; primaryTargets = $sync.PrimaryTargets
            workstationIp = $tsSelfIp; magicDns = $magicDns; scrcpyExe = $sync.ScrcpyExe; peers = $peers; adb = $adbs; ide = $ide; issues = $issues; totalHeals = $sync.HealCount
        } | ConvertTo-Json -Depth 5
        Write-AtomicFile $sync.DiagJson $jsonObj

        $sync.DetectedPeers = $peers.ToArray()
        $sync.DetectedAdb   = $adbs.ToArray()
        $sync.Rows          = $rows.ToArray()
        $sync.LastReport    = $mdText
        $sync.IssueCount    = $issues.Count
        $modeTag            = if ($lock.Active) { "PASSIVE LOCKOUT" } else { "SOLE-HOST $soleHost" }
        $sync.StatusText    = "$modeTag | $(Get-Date -Format 'HH:mm:ss') | Issues: $($issues.Count) | Heals: $($sync.HealCount)"
        $sync.UiDirty       = $true

        Write-StructuredLog "INFO" "Cycle" "SoleHost=$soleHost (8765=$soleHost8765), Peers=$onlinePeerCount/$totalPeerCount, ADB=$($adbs.Count), Issues=$($issues.Count)"
    }

    function Run-Deploy([string]$proj) {
        if (-not $sync.AdbExe) { Write-StructuredLog "ERROR" "Deploy" "adb.exe not found."; return }
        try {
            [System.IO.File]::WriteAllText($sync.LockFile, "KonnectedWatchdogDeploy PID=$PID $(Get-Date -Format 'o')", $utf8NoBom)
            $findApk = {
                param($modDir, $pref)
                $d = Join-Path $modDir "build\outputs\apk\debug"
                if (-not (Test-Path $d)) { return $null }
                $p = Join-Path $d $pref
                if (Test-Path $p) { return $p }
                $f = Get-ChildItem -Path $d -Filter "*.apk" -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
                if ($f) { return $f.FullName } else { return $null }
            }
            $hostApk   = & $findApk (Join-Path $proj "androidApp") "KonnectedHost.apk"
            $viewerApk = & $findApk (Join-Path $proj "viewerApp") "KonnectedMilon.apk"
            [void](Invoke-Cmd $sync.AdbExe @("start-server") 5000)
            foreach ($t in @($sync.PrimaryTargets)) {
                $ipOnly = ($t -split ":")[0]
                if (Test-TcpFast $ipOnly 5555 500) { [void](Invoke-Cmd $sync.AdbExe @("connect", $t) 3000) }
            }
            $devOut  = (Invoke-Cmd $sync.AdbExe @("devices") 5000).StdOut
            # Prefer canonical :5555 or emulator-* transports before dynamic ports
            $serials = @($devOut -split "`r?`n" | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { ($_ -split "\t")[0].Trim() } |
                Sort-Object { if ($_ -match ":5555$" -or $_ -like "emulator-*") { 0 } else { 1 } })
            $doneHw  = New-Object System.Collections.Generic.HashSet[string]

            foreach ($s in $serials) {
                $isEmu = $s -like "emulator-*"
                $hwId  = (Invoke-Cmd $sync.AdbExe @("-s", $s, "shell", "getprop", "ro.serialno") 3000).StdOut.Trim()
                if ([string]::IsNullOrWhiteSpace($hwId)) { $hwId = $s }
                if ($doneHw.Contains($hwId)) { continue }
                $ipOut      = Invoke-Cmd $sync.AdbExe @("-s", $s, "shell", "ip -4 -o addr show dev tun0 2>/dev/null || ip -4 -o addr show | grep -E 'tun[0-9]|tailscale'") 3000
                $isSoleHost = ($s -like "${soleHost}:*") -or ($ipOut.StdOut -match [regex]::Escape($soleHost))

                if (-not $isEmu -and $isSoleHost) {
                    if ($hostApk) {
                        $r = Invoke-Cmd $sync.AdbExe @("-s", $s, "install", "-r", $hostApk) 60000
                        if ($r.Ok -and $r.Out -match "Success") {
                            [void]$doneHw.Add($hwId)
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $s, "shell", "am force-stop $viewerPkg") 2500)
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $s, "shell", "monkey -p $hostPkg -c android.intent.category.LAUNCHER 1") 4000)
                            Write-StructuredLog "INFO" "Deploy" "Deployed KonnectedHost to sole host $s."
                        }
                    }
                } else {
                    if ($viewerApk) {
                        $r = Invoke-Cmd $sync.AdbExe @("-s", $s, "install", "-r", $viewerApk) 60000
                        if ($r.Ok -and $r.Out -match "Success") {
                            [void]$doneHw.Add($hwId)
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $s, "shell", "am force-stop $hostPkg") 3000)
                            [void](Invoke-Cmd $sync.AdbExe @("-s", $s, "shell", "monkey -p $viewerPkg -c android.intent.category.LAUNCHER 1") 4000)
                            Write-StructuredLog "INFO" "Deploy" "Deployed KonnectedMilon to viewer $s."
                        }
                    }
                }
            }
        } finally { if (Test-Path $sync.LockFile) { Remove-Item -Path $sync.LockFile -Force -ErrorAction SilentlyContinue } }
        Run-ScanAndHeal $sync.SelfHealEnabled
    }

    function Run-PromoteTcp5555([string]$requestedSerial) {
        if (-not $sync.AdbExe) { Write-StructuredLog "ERROR" "AdbTcp5555" "adb.exe not found."; return }
        $attached = Get-ActiveAdbSerials
        if (-not [string]::IsNullOrWhiteSpace($requestedSerial) -and $requestedSerial -match '^(\d+\.\d+\.\d+\.\d+):(\d+)$' -and $Matches[2] -ne "5555") {
            [void](Promote-DynamicSerialTo5555 -dynamicSerial $requestedSerial -baseIp $Matches[1] -targetPort 5555)
        } else {
            foreach ($s in $attached) {
                if ($s -match '^(\d+\.\d+\.\d+\.\d+):(\d+)$' -and $Matches[2] -ne "5555") {
                    [void](Promote-DynamicSerialTo5555 -dynamicSerial $s -baseIp $Matches[1] -targetPort 5555)
                }
            }
        }
        Run-ScanAndHeal $sync.SelfHealEnabled
    }

    function Run-CrossPing {
        foreach ($p in @($sync.DetectedPeers | Where-Object { $_.Online -and $_.IP })) {
            if ($sync.TsExe) {
                $r = Invoke-Cmd $sync.TsExe @("ping", "--c", "1", $p.IP) 4000
                Write-StructuredLog "INFO" "Ping" "PC -> $($p.Name) ($($p.IP)): $(($r.Out -split "`r?`n" | Select-Object -First 2) -join ' | ')"
            }
            foreach ($d in @($sync.DetectedAdb | Where-Object { -not $_.IsEmu -and $_.IP -ne $p.IP })) {
                $dr = Invoke-Cmd $sync.AdbExe @("-s", $d.Serial, "shell", "ping -c 1 -W 2 $($p.IP)") 3500
                $ok = $dr.Out -match "1 received|1 packets received"
                Write-StructuredLog "INFO" "Ping" "$($d.Model) -> $($p.Name) ($($p.IP)): $(if ($ok) { 'REACHABLE' } else { 'UNREACHABLE' })"
            }
        }
    }

    try {
        switch ($Action) {
            "Scan"           { Run-ScanAndHeal $sync.SelfHealEnabled }
            "ForceHeal"      { $sync.CircuitBreaker.Clear(); $sync.Cooldowns.Clear(); $sync.FirewallReady = $false; Run-ScanAndHeal $true }
            "Deploy"         { Run-Deploy $ExtraParam }
            "CrossPing"      { Run-CrossPing }
            "PromoteTcp5555" { Run-PromoteTcp5555 ([string]$ExtraParam) }
        }
    } catch {
        Write-StructuredLog "ERROR" "Worker" "Worker exception (line $($_.InvocationInfo.ScriptLineNumber)): $($_.Exception.Message)"
    } finally { $sync.Busy = $false }
}
#endregion

if ($Headless.IsPresent) {
    try { while ($true) { & $WorkerBlock $sync "Scan" $null; Start-Sleep -Seconds $IntervalSeconds } }
    finally { if ($script:AppMutex) { if ($script:MutexOwned) { try { $script:AppMutex.ReleaseMutex() } catch {} }; try { $script:AppMutex.Dispose() } catch {} } }
    if ($isInteractivePaste) { return } else { exit 0 }
}

$script:CurrentPS = $null; $script:CurrentAR = $null
function Complete-WorkerIfDone {
    if ($script:CurrentPS -and $script:CurrentAR -and $script:CurrentAR.IsCompleted) {
        try { [void]$script:CurrentPS.EndInvoke($script:CurrentAR) } catch {}
        try { $script:CurrentPS.Dispose() } catch {}
        $script:CurrentPS = $null; $script:CurrentAR = $null
    }
}
function Start-Worker([string]$action, $extra = $null) {
    Complete-WorkerIfDone
    if ($sync.Busy) { return }
    $sync.Busy = $true
    $ps = [PowerShell]::Create()
    [void]$ps.AddScript($WorkerBlock).AddArgument($sync).AddArgument($action).AddArgument($extra)
    $script:CurrentPS = $ps; $script:CurrentAR = $ps.BeginInvoke()
}

function Launch-ScrcpyForSerial([string]$serial, [string]$label) {
    if (-not $sync.ScrcpyExe -or (-not (Test-Path $sync.ScrcpyExe))) {
        [System.Windows.Forms.MessageBox]::Show("scrcpy.exe not found (expected C:\Tools\scrcpy\scrcpy.exe or in PATH).", "scrcpy Missing", "OK", "Warning") | Out-Null
        return
    }
    if ([string]::IsNullOrWhiteSpace($serial)) {
        [System.Windows.Forms.MessageBox]::Show("No attached ADB device found to mirror.", "No ADB Device", "OK", "Information") | Out-Null
        return
    }
    $title = if ($label) { "scrcpy 4.0+ | $label ($serial)" } else { "scrcpy 4.0+ | $serial" }
    $scrcpyArgs = @(
        "-s", $serial,
        "--max-size=1080",
        "--max-fps=30",
        "--video-bit-rate=4M",
        "--keep-active",
        "--window-title=`"$title`""
    )
    try {
        Start-Process -FilePath $sync.ScrcpyExe -ArgumentList $scrcpyArgs -WorkingDirectory (Split-Path -Parent $sync.ScrcpyExe) | Out-Null
        $sync.StatusText = "Launched scrcpy 4.0+ for $serial"
    } catch {
        [System.Windows.Forms.MessageBox]::Show("Failed to launch scrcpy: $($_.Exception.Message)", "scrcpy Error", "OK", "Error") | Out-Null
    }
}

#region WinForms UI
$bgMain  = [System.Drawing.Color]::FromArgb(15, 18, 24); $bgPanel = [System.Drawing.Color]::FromArgb(24, 28, 37)
$bgCard  = [System.Drawing.Color]::FromArgb(30, 35, 46); $bgInput = [System.Drawing.Color]::FromArgb(19, 22, 30)
$fgText  = [System.Drawing.Color]::FromArgb(236, 241, 249); $fgMuted = [System.Drawing.Color]::FromArgb(148, 160, 178)
$cBlue   = [System.Drawing.Color]::FromArgb(56, 139, 253); $cGreen = [System.Drawing.Color]::FromArgb(35, 134, 54)
$cTeal   = [System.Drawing.Color]::FromArgb(13, 148, 136); $cAmber = [System.Drawing.Color]::FromArgb(187, 128, 9)
$cPurp   = [System.Drawing.Color]::FromArgb(137, 87, 229)

$fontTitle = New-Object System.Drawing.Font("Segoe UI", 12, [System.Drawing.FontStyle]::Bold)
$fontUI    = New-Object System.Drawing.Font("Segoe UI", 9.5)
$fontBold  = New-Object System.Drawing.Font("Segoe UI", 9, [System.Drawing.FontStyle]::Bold)
$fontKpi   = New-Object System.Drawing.Font("Segoe UI", 10.5, [System.Drawing.FontStyle]::Bold)
$fontMono  = New-Object System.Drawing.Font("Cascadia Mono", 9)

$form = New-Object System.Windows.Forms.Form
$form.Text = "Konnected Mesh Watchdog v3.5 [ADMIN] - Sole Host $SoleHostIp (Port 8765 Only)"
$form.Size = New-Object System.Drawing.Size(1340, 810); $form.MinimumSize = New-Object System.Drawing.Size(1080, 620)
$form.StartPosition = "CenterScreen"; $form.BackColor = $bgMain; $form.ForeColor = $fgText; $form.Font = $fontUI

$header = New-Object System.Windows.Forms.Panel; $header.Dock = "Top"; $header.Height = 52; $header.BackColor = $bgPanel; $form.Controls.Add($header)
$lblTitle = New-Object System.Windows.Forms.Label; $lblTitle.UseMnemonic = $false; $lblTitle.Text = "KONNECTED MESH WATCHDOG v3.5 [ADMIN]  |  Sole Host: $SoleHostIp (Port 8765)"; $lblTitle.Font = $fontTitle; $lblTitle.ForeColor = $fgText; $lblTitle.AutoSize = $true; $lblTitle.Location = New-Object System.Drawing.Point(14, 14); $header.Controls.Add($lblTitle)
$lblStatus = New-Object System.Windows.Forms.Label; $lblStatus.UseMnemonic = $false; $lblStatus.Text = "Starting..."; $lblStatus.Font = $fontBold; $lblStatus.ForeColor = [System.Drawing.Color]::FromArgb(88, 166, 255); $lblStatus.AutoSize = $false; $lblStatus.TextAlign = "MiddleRight"; $lblStatus.Width = 520; $lblStatus.Height = 24; $lblStatus.Anchor = "Top, Right"; $lblStatus.Location = New-Object System.Drawing.Point(($form.ClientSize.Width - 534), 14); $header.Controls.Add($lblStatus)

$kpiPanel = New-Object System.Windows.Forms.TableLayoutPanel; $kpiPanel.Dock = "Top"; $kpiPanel.Height = 64; $kpiPanel.ColumnCount = 6; $kpiPanel.RowCount = 1; $kpiPanel.BackColor = $bgMain; $kpiPanel.Padding = New-Object System.Windows.Forms.Padding(12, 6, 12, 4)
for ($i = 0; $i -lt 6; $i++) { [void]$kpiPanel.ColumnStyles.Add((New-Object System.Windows.Forms.ColumnStyle([System.Windows.Forms.SizeType]::Percent, 16.66))) }
$form.Controls.Add($kpiPanel)

function New-KpiCard($title) {
    $p = New-Object System.Windows.Forms.Panel; $p.Dock = "Fill"; $p.BackColor = $bgCard; $p.Margin = New-Object System.Windows.Forms.Padding(4, 0, 4, 0)
    $t = New-Object System.Windows.Forms.Label; $t.UseMnemonic = $false; $t.Text = $title; $t.ForeColor = $fgMuted; $t.Font = New-Object System.Drawing.Font("Segoe UI", 8, [System.Drawing.FontStyle]::Bold); $t.Location = New-Object System.Drawing.Point(10, 6); $t.AutoSize = $true
    $v = New-Object System.Windows.Forms.Label; $v.UseMnemonic = $false; $v.Text = "..."; $v.ForeColor = $fgText; $v.Font = $fontKpi; $v.Location = New-Object System.Drawing.Point(10, 24); $v.AutoSize = $true
    $p.Controls.AddRange(@($t, $v)); return @{ Panel = $p; Value = $v }
}

$cardMesh = New-KpiCard "TAILSCALE MESH"; $cardHost = New-KpiCard "SOLE HOST ($SoleHostIp)"; $cardAdb = New-KpiCard "ADB DEVICES"
$cardLock = New-KpiCard "DEPLOY LOCKOUT"; $cardIde = New-KpiCard "IDE & IME HEALTH"; $cardHeals = New-KpiCard "AUTO-HEALS (SESSION)"
$kpiPanel.Controls.Add($cardMesh.Panel, 0, 0); $kpiPanel.Controls.Add($cardHost.Panel, 1, 0); $kpiPanel.Controls.Add($cardAdb.Panel, 2, 0)
$kpiPanel.Controls.Add($cardLock.Panel, 3, 0); $kpiPanel.Controls.Add($cardIde.Panel, 4, 0); $kpiPanel.Controls.Add($cardHeals.Panel, 5, 0)

$toolbar = New-Object System.Windows.Forms.FlowLayoutPanel; $toolbar.Dock = "Top"; $toolbar.Height = 46; $toolbar.BackColor = $bgMain; $toolbar.Padding = New-Object System.Windows.Forms.Padding(12, 6, 12, 6); $form.Controls.Add($toolbar)
function New-Btn($text, $color, $w = 130) {
    $b = New-Object System.Windows.Forms.Button; $b.UseMnemonic = $false; $b.Text = $text; $b.Width = $w; $b.Height = 32; $b.FlatStyle = "Flat"; $b.FlatAppearance.BorderSize = 0
    $b.BackColor = $color; $b.ForeColor = [System.Drawing.Color]::White; $b.Font = $fontBold; $b.Cursor = "Hand"; $b.Margin = New-Object System.Windows.Forms.Padding(0, 0, 7, 0); return $b
}
$btnScan = New-Btn "Scan Now" $cBlue 90; $btnSelfHeal = New-Btn ("Self-Heal: ON ({0}s)" -f $IntervalSeconds) $cGreen 142; $btnForceHeal = New-Btn "Force Heal All" $cAmber 108
$btnPromote5555 = New-Btn "Lock TCP:5555" $cBlue 112; $btnMirror = New-Btn "Mirror (scrcpy)" $cTeal 116
$btnToggleLck = New-Btn "Deploy Lock" $cAmber 98; $btnDeploy = New-Btn "Deploy APKs" $cTeal 102; $btnCrossPing = New-Btn "Cross-Ping" $cAmber 90
$btnCopyAgent = New-Btn "Copy AI Prompt" $cPurp 118; $btnOpenLogs = New-Btn "Admin Logs" $bgPanel 92; $btnTray = New-Btn "Tray" $bgPanel 64
$toolbar.Controls.AddRange(@($btnScan, $btnSelfHeal, $btnForceHeal, $btnPromote5555, $btnMirror, $btnToggleLck, $btnDeploy, $btnCrossPing, $btnCopyAgent, $btnOpenLogs, $btnTray))

$split = New-Object System.Windows.Forms.SplitContainer; $split.Dock = "Fill"; $split.Orientation = "Horizontal"; $split.SplitterDistance = 260; $split.BackColor = $bgMain; $form.Controls.Add($split); $split.BringToFront()

$grid = New-Object System.Windows.Forms.DataGridView; $grid.Dock = "Fill"; $grid.BackgroundColor = $bgInput; $grid.ForeColor = $fgText; $grid.GridColor = [System.Drawing.Color]::FromArgb(44, 50, 60); $grid.BorderStyle = "None"
$grid.EnableHeadersVisualStyles = $false; $grid.ColumnHeadersDefaultCellStyle.BackColor = $bgPanel; $grid.ColumnHeadersDefaultCellStyle.ForeColor = $fgText; $grid.ColumnHeadersDefaultCellStyle.Font = $fontBold
$grid.DefaultCellStyle.BackColor = $bgInput; $grid.DefaultCellStyle.ForeColor = $fgText; $grid.DefaultCellStyle.SelectionBackColor = [System.Drawing.Color]::FromArgb(40, 70, 115)
$grid.RowHeadersVisible = $false; $grid.AllowUserToAddRows = $false; $grid.ReadOnly = $true; $grid.SelectionMode = "FullRowSelect"; $grid.AutoSizeColumnsMode = "Fill"
try { $dblProp = $grid.GetType().GetProperty("DoubleBuffered", [System.Reflection.BindingFlags]::Instance -bor [System.Reflection.BindingFlags]::NonPublic); if ($dblProp) { $dblProp.SetValue($grid, $true, $null) } } catch {}
@("Device / Node", "Source", "Tailscale IP", "Online", "Port 8765 (Host)", "ADB Port", "Notes / Issues") | ForEach-Object { [void]$grid.Columns.Add($_, $_) }
$split.Panel1.Controls.Add($grid)

function Resolve-SelectedAdbSerial {
    $selectedIp = $null; $selectedSerial = $null; $selectedLabel = $null
    if ($grid.SelectedRows.Count -gt 0) {
        $row = $grid.SelectedRows[0]
        $nodeText = [string]$row.Cells[0].Value
        $srcText  = [string]$row.Cells[1].Value
        $ipText   = [string]$row.Cells[2].Value
        if ($srcText -eq "ADB" -and $nodeText -match '\(([^)]+)\)$') {
            $selectedSerial = $Matches[1]
            $selectedLabel  = ($nodeText -replace '\s*\([^)]+\)$', '').Trim()
        } elseif ($ipText -match '^100\.\d+\.\d+\.\d+$') {
            $selectedIp = $ipText
            $selectedLabel = $nodeText
        }
    }
    if (-not $selectedSerial) {
        $targetIp = if ($selectedIp) { $selectedIp } else { $SoleHostIp }
        $matchAdb = @($sync.DetectedAdb | Where-Object { $_.IP -eq $targetIp -or $_.Serial -like "${targetIp}:*" } | Select-Object -First 1)
        if ($matchAdb.Count -gt 0) {
            $selectedSerial = $matchAdb[0].Serial
            $selectedLabel  = $matchAdb[0].Model
        } elseif (@($sync.DetectedAdb).Count -gt 0) {
            $selectedSerial = $sync.DetectedAdb[0].Serial
            $selectedLabel  = $sync.DetectedAdb[0].Model
        }
    }
    return @{ Serial = $selectedSerial; Label = $selectedLabel }
}

$gridMenu = New-Object System.Windows.Forms.ContextMenuStrip
[void]$gridMenu.Items.Add("Mirror Selected Device (scrcpy 4.0+)", $null, {
    $sel = Resolve-SelectedAdbSerial
    Launch-ScrcpyForSerial -serial $sel.Serial -label $sel.Label
})
[void]$gridMenu.Items.Add("Promote Selected to TCP :5555", $null, {
    $sel = Resolve-SelectedAdbSerial
    Start-Worker "PromoteTcp5555" $sel.Serial
})
$grid.ContextMenuStrip = $gridMenu

$tabs = New-Object System.Windows.Forms.TabControl; $tabs.Dock = "Fill"; $split.Panel2.Controls.Add($tabs)
$tabLog = New-Object System.Windows.Forms.TabPage; $tabLog.Text = "Live Self-Heal & Admin Watchdog Log"; $tabLog.BackColor = $bgInput
$txtLog = New-Object System.Windows.Forms.TextBox; $txtLog.Multiline = $true; $txtLog.ScrollBars = "Vertical"; $txtLog.ReadOnly = $true; $txtLog.Dock = "Fill"; $txtLog.BackColor = $bgInput; $txtLog.ForeColor = [System.Drawing.Color]::FromArgb(165, 214, 255); $txtLog.Font = $fontMono; $txtLog.BorderStyle = "None"; $tabLog.Controls.Add($txtLog)
$tabAgent = New-Object System.Windows.Forms.TabPage; $tabAgent.Text = "AI Agent Diagnostics (AGENT_LIVE_DIAGNOSTICS.md)"; $tabAgent.BackColor = $bgInput
$txtAgent = New-Object System.Windows.Forms.TextBox; $txtAgent.Multiline = $true; $txtAgent.ScrollBars = "Both"; $txtAgent.ReadOnly = $true; $txtAgent.Dock = "Fill"; $txtAgent.BackColor = $bgInput; $txtAgent.ForeColor = [System.Drawing.Color]::FromArgb(195, 238, 195); $txtAgent.Font = $fontMono; $txtAgent.BorderStyle = "None"; $tabAgent.Controls.Add($txtAgent)
$tabs.TabPages.AddRange(@($tabLog, $tabAgent))

$trayMenu = New-Object System.Windows.Forms.ContextMenuStrip
[void]$trayMenu.Items.Add("Open Watchdog", $null, { $form.Show(); $form.WindowState = "Normal"; $form.Activate() })
[void]$trayMenu.Items.Add("Scan Now", $null, { Start-Worker "Scan" })
[void]$trayMenu.Items.Add("Lock All Dynamic Ports -> :5555", $null, { Start-Worker "PromoteTcp5555" "" })
[void]$trayMenu.Items.Add("Exit", $null, { $form.Close() })
$tray = New-Object System.Windows.Forms.NotifyIcon; $tray.Icon = [System.Drawing.SystemIcons]::Shield
$tray.Text = ("Konnected Watchdog v3.5 [ADMIN] - $SoleHostIp").Substring(0, [Math]::Min(63, ("Konnected Watchdog v3.5 [ADMIN] - $SoleHostIp").Length))
$tray.ContextMenuStrip = $trayMenu; $tray.Visible = $true
$tray.Add_DoubleClick({ $form.Show(); $form.WindowState = "Normal"; $form.Activate() })

function Map-KpiColor($name) {
    switch ($name) { "Green" { return [System.Drawing.Color]::FromArgb(63, 185, 80) }; "Red" { return [System.Drawing.Color]::FromArgb(248, 81, 73) }; default { return [System.Drawing.Color]::FromArgb(210, 153, 34) } }
}

$uiTimer = New-Object System.Windows.Forms.Timer; $uiTimer.Interval = 250
$uiTimer.Add_Tick({
    Complete-WorkerIfDone
    $line = $null; $batch = New-Object System.Text.StringBuilder
    while ($sync.LogQueue.TryDequeue([ref]$line)) { [void]$batch.AppendLine($line) }
    if ($batch.Length -gt 0) {
        if ($txtLog.TextLength -gt 120000) { $txtLog.Text = $txtLog.Text.Substring($txtLog.TextLength - 60000) }
        $txtLog.AppendText($batch.ToString())
    }
    $lblStatus.Text = $sync.StatusText
    if ($sync.UiDirty) {
        $sync.UiDirty = $false
        $grid.SuspendLayout(); $grid.Rows.Clear()
        foreach ($r in $sync.Rows) {
            $idx = $grid.Rows.Add($r)
            if ($r[4] -in @("OPEN", "LISTENING")) { $grid.Rows[$idx].Cells[4].Style.ForeColor = [System.Drawing.Color]::LightGreen }
            elseif ($r[4] -eq "CLOSED" -and $r[3] -eq "ONLINE") { $grid.Rows[$idx].Cells[4].Style.ForeColor = [System.Drawing.Color]::Salmon }
            if ($r[5] -eq "TCP:5555" -or $r[5] -eq "OPEN") { $grid.Rows[$idx].Cells[5].Style.ForeColor = [System.Drawing.Color]::LightGreen }
            elseif ($r[5] -like "TCP:*") { $grid.Rows[$idx].Cells[5].Style.ForeColor = [System.Drawing.Color]::Khaki }
            if ($r[3] -eq "OFFLINE") { $grid.Rows[$idx].Cells[3].Style.ForeColor = [System.Drawing.Color]::Salmon }
        }
        $grid.ResumeLayout()
        $txtAgent.Text = $sync.LastReport
        $cardMesh.Value.Text = $sync.KpiMesh; $cardMesh.Value.ForeColor = Map-KpiColor $sync.KpiMeshColor
        $cardHost.Value.Text = $sync.KpiHost; $cardHost.Value.ForeColor = Map-KpiColor $sync.KpiHostColor
        $cardAdb.Value.Text  = $sync.KpiAdb;  $cardAdb.Value.ForeColor  = Map-KpiColor $sync.KpiAdbColor
        $cardLock.Value.Text = $sync.KpiLock; $cardLock.Value.ForeColor = Map-KpiColor $sync.KpiLockColor
        $cardIde.Value.Text  = $sync.KpiIde;  $cardIde.Value.ForeColor  = Map-KpiColor $sync.KpiIdeColor
        $cardHeals.Value.Text = "$($sync.HealCount)"; $cardHeals.Value.ForeColor = [System.Drawing.Color]::FromArgb(88, 166, 255)
    }
})
$uiTimer.Start()

$watchTimer = New-Object System.Windows.Forms.Timer; $watchTimer.Interval = ($IntervalSeconds * 1000); $watchTimer.Add_Tick({ Start-Worker "Scan" }); $watchTimer.Start()
$btnScan.Add_Click({ Start-Worker "Scan" })
$btnForceHeal.Add_Click({ Start-Worker "ForceHeal" })
$btnPromote5555.Add_Click({ Start-Worker "PromoteTcp5555" "" })
$btnMirror.Add_Click({ $sel = Resolve-SelectedAdbSerial; Launch-ScrcpyForSerial -serial $sel.Serial -label $sel.Label })
$btnCrossPing.Add_Click({ Start-Worker "CrossPing" })
$btnToggleLck.Add_Click({
    if (Test-Path $sync.LockFile) { Remove-Item -Path $sync.LockFile -Force -ErrorAction SilentlyContinue; $sync.StatusText = "Cleared manual deploy lockfile." }
    else { [System.IO.File]::WriteAllText($sync.LockFile, "ManualLock $(Get-Date -Format 'o')", (New-Object System.Text.UTF8Encoding($false))); $sync.StatusText = "Created manual deploy lockfile (180s TTL)." }
    Start-Worker "Scan"
})
$btnSelfHeal.Add_Click({
    $sync.SelfHealEnabled = -not $sync.SelfHealEnabled
    if ($sync.SelfHealEnabled) { $watchTimer.Start(); $btnSelfHeal.Text = "Self-Heal: ON ({0}s)" -f $IntervalSeconds; $btnSelfHeal.BackColor = $cGreen; Start-Worker "Scan" }
    else { $watchTimer.Stop(); $btnSelfHeal.Text = "Self-Heal: PAUSED"; $btnSelfHeal.BackColor = $bgPanel }
})
$btnDeploy.Add_Click({ $proj = Resolve-ProjectRootUI $sync.ProjectRoot; if ($proj) { $sync.ProjectRoot = $proj; Start-Worker "Deploy" $proj } })
$btnCopyAgent.Add_Click({
    if ($sync.LastReport) {
        [System.Windows.Forms.Clipboard]::SetText("Use the live Tailscale/ADB mesh diagnostics below to fix any connection, port 8765 binding, PIN normalization, or Tailscale routing issues between :androidApp and :viewerApp (Sole Host: $SoleHostIp, Port 8765 only):`r`n`r`n" + $sync.LastReport)
        $sync.StatusText = "Copied Live AI Agent Prompt to Clipboard!"
    }
})
$btnOpenLogs.Add_Click({ Start-Process explorer.exe $LogBaseDir })
$btnTray.Add_Click({ $form.Hide(); $tray.ShowBalloonTip(2000, "Konnected Watchdog [ADMIN]", "Running & enforcing sole host $SoleHostIp (Port 8765).", "Info") })
$form.Add_Shown({ Start-Worker "Scan" })
$form.Add_FormClosing({
    $uiTimer.Stop(); $watchTimer.Stop(); $uiTimer.Dispose(); $watchTimer.Dispose()
    $tray.Visible = $false; $tray.Dispose(); $trayMenu.Dispose()
    if ($script:CurrentPS) { try { $script:CurrentPS.Stop() } catch {}; try { $script:CurrentPS.Dispose() } catch {} }
    foreach ($f in @($fontTitle, $fontUI, $fontBold, $fontKpi, $fontMono)) { try { $f.Dispose() } catch {} }
    if ($script:AppMutex) { if ($script:MutexOwned) { try { $script:AppMutex.ReleaseMutex() } catch {} }; try { $script:AppMutex.Dispose() } catch {} }
})
[void]$form.ShowDialog()
#endregion
# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCDGafzZHsrOwQ6T
# 0IHDOgjjl9Bm461vLpGaZOJebNeTF6CCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IAxYno5BpZIibEPhqUdAqFs3MJ3AWHL7sKDQIZ8FCXJdMA0GCSqGSIb3DQEBAQUA
# BIIBAD7Ccwqw5btn4z04lzUdf4bcsqUpmDYX5+BOe0cfTATKuEidaX8WH1oLO2H1
# 3mzfl8qTzvkfLPE6wPLTd01vPfqW522JYMUS0QKePJVu54JVDi/+lo2ARCEKlsQl
# PkMRBwWABO0GvEBrPWdDwBqDf2qVPujYzBKJ+QSc3Q4uBZ9z43+sDv5pfcF6Fbpq
# gvdeeGDAeC11qcItNZVV1aqMmthJTrt7AUbOUfe4fs62XkUqY16EWzRVuOYX8271
# iXUj/9+lPbXbLcKKuM3HnukyaUMuZuIkMkzbh0MKcJg8+qsccee6/tYfcIzwM/j8
# gXrY2BSbI9VIscLla0JYzYCHv34=
# SIG # End signature block

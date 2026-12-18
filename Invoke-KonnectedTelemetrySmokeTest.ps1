function Invoke-KonnectedTelemetrySmokeTest {
    [CmdletBinding()]
    param(
        [string]$ProjectRoot = "E:\Workspaces\ReMoni",
        [string[]]$HostSerial = @(),
        [string[]]$ViewerSerial = @(),
        [string]$HostModel = "SM-A566B",
        [string]$ViewerModel = "SM-S908U1",
        [string]$HostPkg = "com.shamim.remotemonitor",
        [string]$ViewerPkg = "com.shamim.remotemonitor.viewer",
        [string]$HostAccessibilityComponent = "",
        [int]$CaptureSeconds = 20,
        [int]$AdbTimeoutSec = 10,
        [switch]$NoForceStopHost = $true,
        [switch]$AutoRepairPersistence,
        [switch]$Build,
        [switch]$SkipInstall,
        [switch]$TailViewer
    )

    Set-StrictMode -Version Latest
    $ErrorActionPreference = "Stop"
    $script:LastAdbExitCode = 0

    . (Join-Path (Join-Path $PSScriptRoot 'tools') 'FleetConfig.ps1')
    $fleet = Get-FleetConfig
    if (-not $HostSerial) { $HostSerial = @($fleet.HostSerial | Where-Object { $_ }) }
    if (-not $ViewerSerial) { $ViewerSerial = @($fleet.ViewerSerial | Where-Object { $_ }) }
    if (-not $HostSerial) { Assert-FleetValue "" "Host device (-HostSerial)" }
    if (-not $ViewerSerial) { Assert-FleetValue "" "Viewer device (-ViewerSerial)" }

    function Invoke-AdbText {
        param(
            [string[]]$AdbArgs,
            [int]$TimeoutSec = $AdbTimeoutSec,
            [switch]$AllowTimeout
        )

        $psi = [System.Diagnostics.ProcessStartInfo]::new()
        $psi.FileName = "adb"
        $psi.UseShellExecute = $false
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $psi.CreateNoWindow = $true
        foreach ($arg in $AdbArgs)
        {
            [void]$psi.ArgumentList.Add($arg)
        }

        $proc = [System.Diagnostics.Process]::new()
        $proc.StartInfo = $psi
        try {
            [void]$proc.Start()
            $stdoutTask = $proc.StandardOutput.ReadToEndAsync()
            $stderrTask = $proc.StandardError.ReadToEndAsync()

            if (-not $proc.WaitForExit($TimeoutSec * 1000))
            {
                try
                {
                    $proc.Kill($true)
                }
                catch
                {
                }
                $script:LastAdbExitCode = -1
                $cmdText = "adb " + ($AdbArgs -join " ")
                if ($AllowTimeout)
                {
                    Write-Host "[WARN] Timed out after ${TimeoutSec}s: $cmdText" -ForegroundColor Yellow
                    return ""
                }
                throw "ADB command timed out after ${TimeoutSec}s: $cmdText"
            }

            $out = $stdoutTask.GetAwaiter().GetResult()
            $err = $stderrTask.GetAwaiter().GetResult()
            $script:LastAdbExitCode = $proc.ExitCode
            return (($out + "`n" + $err) -replace "`r", "").Trim()
        } finally {
            $proc.Dispose()
        }
    }

    function Test-TcpQuick {
        param([string]$HostName, [int]$Port, [int]$TimeoutMs = 5000)
        $tcp = [System.Net.Sockets.TcpClient]::new()
        try {
            return $tcp.ConnectAsync($HostName, $Port).Wait($TimeoutMs)
        } catch {
            return $false
        } finally {
            $tcp.Dispose()
        }
    }

    function Test-IsTailscaleSerial
    {
        param([string]$Serial)
        return ($Serial -match '^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3}(:\d+)?$')
    }

    function Start-AppClean
    {
        param([string]$Serial, [string]$PackageName, [string[]]$ExtraArgs = @())

        $pkgEsc = [regex]::Escape($PackageName)
        $resolved = Invoke-AdbText @("-s", $Serial, "shell", "cmd", "package", "resolve-activity", "--brief", $PackageName) -AllowTimeout
        $activity = ($resolved -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -match "^$pkgEsc/" } | Select-Object -Last 1)

        if ($activity)
        {
            [void](Invoke-AdbText (@("-s", $Serial, "shell", "am", "start", "-n", $activity) + $ExtraArgs) -AllowTimeout)
        }
        else
        {
            [void](Invoke-AdbText @("-s", $Serial, "shell", "monkey", "-p", $PackageName, "-c", "android.intent.category.LAUNCHER", "1") -AllowTimeout)
        }
    }

    function Resolve-AdbTarget {
        param([string[]]$Candidates, [string]$ExpectedModel, [string]$Role)

        $failures = [System.Collections.Generic.List[string]]::new()

        $discovered = @(
        (Invoke-AdbText @("devices") -AllowTimeout) -split "`n" |
                Where-Object { $_ -match '^(\S+)\s+device$' } |
                ForEach-Object { $Matches[1] }
        )

        $allCandidates = @($Candidates + $discovered) | Where-Object { $_ } | Select-Object -Unique

        foreach ($serial in $allCandidates) {
            Write-Host "[$Role] Trying $serial..." -ForegroundColor Cyan

            if ($serial -match '^([^:]+):(\d+)$')
            {
                if (-not (Test-TcpQuick -HostName $Matches[1] -Port ([int]$Matches[2]))) {
                    $failures.Add("  - $serial | TCP port $($Matches[2]) unreachable (2.5s timeout)")
                    Write-Host "[$Role] $serial unreachable. Trying next..." -ForegroundColor Yellow
                    continue
                }
                [void](Invoke-AdbText @("connect", $serial) -TimeoutSec 6 -AllowTimeout)
            }

            $state = Invoke-AdbText @("-s", $serial, "get-state") -TimeoutSec 6 -AllowTimeout
            if ($state -ne "device") {
                $failures.Add("  - $serial | get-state: '$state'")
                Write-Host "[$Role] $serial not ready ($state). Trying next..." -ForegroundColor Yellow
                continue
            }

            $actualModel = Invoke-AdbText @("-s", $serial, "shell", "getprop", "ro.product.model") -TimeoutSec 6 -AllowTimeout
            if ($actualModel -ne $ExpectedModel) {
                $failures.Add("  - $serial | skipped model '$actualModel' (need '$ExpectedModel')")
                continue
            }

            Write-Host "[$Role] Verified $actualModel on $serial" -ForegroundColor Green
            return $serial
        }

        throw "[$Role] No reachable device matched '$ExpectedModel':`n$($failures -join "`n")"
    }

    function Resolve-ApkPath {
        param([string]$ModuleDir, [string]$ApkName)
        $direct = Join-Path $ProjectRoot "$ModuleDir\build\outputs\apk\debug\$ApkName"
        if (Test-Path $direct) { return $direct }
        $found = Get-ChildItem -Path (Join-Path $ProjectRoot "$ModuleDir\build\outputs\apk") -Filter $ApkName -Recurse -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $found) { throw "Could not find $ApkName under $ModuleDir\build\outputs\apk. Run with -Build first." }
        return $found.FullName
    }

    function Install-ApkSmart
    {
        param([string]$Serial, [string]$ApkPath, [string]$Label)

        $installArgs = [System.Collections.Generic.List[string]]::new()
        $installArgs.AddRange([string[]]@("-s", $Serial, "install", "-r", "-d"))

        if (Test-IsTailscaleSerial $Serial)
        {
            $installArgs.Add("--no-streaming")
            Write-Host "[Deploy] Installing $Label -> $Serial (Tailscale: --no-streaming)..." -ForegroundColor Cyan
            $timeout = 240
        }
        else
        {
            Write-Host "[Deploy] Installing $Label -> $Serial (LAN/Local)..." -ForegroundColor Cyan
            $timeout = 90
        }

        $installArgs.Add($ApkPath)
        $out = Invoke-AdbText -AdbArgs $installArgs.ToArray() -TimeoutSec $timeout
        if ($script:LastAdbExitCode -ne 0 -or $out -notmatch 'Success')
        {
            throw "$Label install failed on $Serial`:`n$out"
        }
    }

    function Resolve-AccessibilityComponent
    {
        param([string]$Serial, [string]$PackageName, [string]$ExplicitComponent)

        if (-not [string]::IsNullOrWhiteSpace($ExplicitComponent))
        {
            return $ExplicitComponent.Trim()
        }

        $pkgEsc = [regex]::Escape($PackageName)

        $queried = Invoke-AdbText @("-s", $Serial, "shell", "cmd", "package", "query-services", "--brief", "-a", "android.accessibilityservice.AccessibilityService") -AllowTimeout
        foreach ($line in ($queried -split "`n"))
        {
            if ($line.Trim() -match "^($pkgEsc/[\w\.\$]+)$")
            {
                return $Matches[1]
            }
        }

        $existing = Invoke-AdbText @("-s", $Serial, "shell", "settings", "get", "secure", "enabled_accessibility_services") -AllowTimeout
        if ($existing -and $existing -ne "null")
        {
            foreach ($entry in ($existing -split ':'))
            {
                if ($entry.Trim() -match "^($pkgEsc/[\w\.\$]+)$")
                {
                    return $Matches[1]
                }
            }
        }

        $pkgDump = Invoke-AdbText @("-s", $Serial, "shell", "dumpsys", "package", $PackageName) -TimeoutSec 15 -AllowTimeout
        $inA11ySection = $false
        foreach ($line in ($pkgDump -split "`n"))
        {
            if ($line -match 'android\.accessibilityservice\.AccessibilityService')
            {
                $inA11ySection = $true
                continue
            }
            if ($inA11ySection)
            {
                if ($line -match "($pkgEsc/[\w\.\$]+)")
                {
                    return $Matches[1]
                }
                if ($line -match '^\s*$')
                {
                    $inA11ySection = $false
                }
            }
        }

        return $null
    }

    function Repair-HostPersistence
    {
        param([string]$Serial, [string]$PackageName, [string]$ExplicitComponent)

        Write-Host "[Repair] Granting ACCESS_RESTRICTED_SETTINGS, RUN_ANY_IN_BACKGROUND, and Doze whitelist on $Serial..." -ForegroundColor Yellow
        [void](Invoke-AdbText @("-s", $Serial, "shell", "appops", "set", $PackageName, "ACCESS_RESTRICTED_SETTINGS", "allow") -AllowTimeout)
        [void](Invoke-AdbText @("-s", $Serial, "shell", "appops", "set", $PackageName, "RUN_ANY_IN_BACKGROUND", "allow") -AllowTimeout)
        [void](Invoke-AdbText @("-s", $Serial, "shell", "dumpsys", "deviceidle", "whitelist", "+$PackageName") -AllowTimeout)

        $targetComp = Resolve-AccessibilityComponent -Serial $Serial -PackageName $PackageName -ExplicitComponent $ExplicitComponent
        if (-not $targetComp)
        {
            Write-Host "[Repair] Could not auto-detect an AccessibilityService component for $PackageName. Pass -HostAccessibilityComponent to specify it explicitly." -ForegroundColor Red
            return $null
        }

        $pkgEsc = [regex]::Escape($PackageName)
        $currentRaw = Invoke-AdbText @("-s", $Serial, "shell", "settings", "get", "secure", "enabled_accessibility_services") -AllowTimeout
        $currentServices = if ([string]::IsNullOrWhiteSpace($currentRaw) -or $currentRaw -eq "null")
        {
            @()
        }
        else
        {
            @($currentRaw -split ':' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
        }

        $otherServices = @($currentServices | Where-Object { $_ -notmatch "(?i)^$pkgEsc/" })
        $wasAlreadyListed = @($currentServices | Where-Object { $_ -match "(?i)^$pkgEsc/" }).Count -gt 0

        if ($wasAlreadyListed)
        {
            $withoutHost = $otherServices -join ":"
            Write-Host "[Repair] Cycling $targetComp in enabled_accessibility_services to trigger fresh bind..." -ForegroundColor Yellow
            [void](Invoke-AdbText @("-s", $Serial, "shell", "settings", "put", "secure", "enabled_accessibility_services", $withoutHost) -AllowTimeout)
            Start-Sleep -Seconds 1
        }

        $merged = (@($otherServices) + @($targetComp)) -join ":"
        Write-Host "[Repair] Enabling $targetComp and setting accessibility_enabled=1..." -ForegroundColor Yellow
        [void](Invoke-AdbText @("-s", $Serial, "shell", "settings", "put", "secure", "enabled_accessibility_services", $merged) -AllowTimeout)
        [void](Invoke-AdbText @("-s", $Serial, "shell", "settings", "put", "secure", "accessibility_enabled", "1") -AllowTimeout)

        Start-Sleep -Seconds 2
        return $targetComp
    }

    function Get-HostPersistenceHealth
    {
        param([string]$Serial, [string]$PackageName)

        $pkgEsc = [regex]::Escape($PackageName)

        $dpmOut = Invoke-AdbText @("-s", $Serial, "shell", "dumpsys", "device_policy") -TimeoutSec 15 -AllowTimeout
        $isDeviceOwner = $dpmOut -match "(?is)Device Owner:\s*(?:\r?\n\s*admin=)?(?:ComponentInfo\{)?$pkgEsc/"
        $adminMatch = [regex]::Match($dpmOut, "(?im)(?:ComponentInfo\{($pkgEsc/[^}]+)\}|^\s*($pkgEsc/[^\s:]+):)")
        $hasAdminComp = $adminMatch.Success
        $adminComp = if ($adminMatch.Success)
        {
            if ($adminMatch.Groups[1].Success)
            {
                $adminMatch.Groups[1].Value
            }
            else
            {
                $adminMatch.Groups[2].Value
            }
        }
        else
        {
            "none"
        }

        $adminStatus = if ($isDeviceOwner)
        {
            "PASS (Device Owner)"
        }
        elseif ($hasAdminComp)
        {
            "PASS (Active Admin)"
        }
        else
        {
            "FAIL (Inactive)"
        }

        $a11yEnabled = Invoke-AdbText @("-s", $Serial, "shell", "settings", "get", "secure", "accessibility_enabled") -TimeoutSec 15 -AllowTimeout
        $a11yServices = Invoke-AdbText @("-s", $Serial, "shell", "settings", "get", "secure", "enabled_accessibility_services") -TimeoutSec 15 -AllowTimeout
        $a11yDump = Invoke-AdbText @("-s", $Serial, "shell", "dumpsys", "accessibility") -TimeoutSec 15 -AllowTimeout
        $restrictedOp = Invoke-AdbText @("-s", $Serial, "shell", "appops", "get", $PackageName, "ACCESS_RESTRICTED_SETTINGS") -TimeoutSec 15 -AllowTimeout
        $bgOp = Invoke-AdbText @("-s", $Serial, "shell", "appops", "get", $PackageName, "RUN_ANY_IN_BACKGROUND") -TimeoutSec 15 -AllowTimeout
        $dozeDump = Invoke-AdbText @("-s", $Serial, "shell", "dumpsys", "deviceidle", "whitelist") -TimeoutSec 15 -AllowTimeout

        $isListed = $a11yServices -match "(?i)$pkgEsc"
        $isBound = ($a11yDump -match "(?is)Bound services:[^\r\n]*$pkgEsc") -or
                ($a11yDump -match "(?i)Service\[[^\]]*$pkgEsc")
        $inDozeWl = $dozeDump -match "(?i)$pkgEsc"

        $restrictedState = if ($restrictedOp -match '(?i)ACCESS_RESTRICTED_SETTINGS:\s*(\w+)')
        {
            $Matches[1]
        }
        else
        {
            "unknown"
        }
        $bgState = if ($bgOp -match '(?i)RUN_ANY_IN_BACKGROUND:\s*(\w+)')
        {
            $Matches[1]
        }
        else
        {
            "unknown"
        }

        $a11yStatus = if (($a11yEnabled -eq "1" -and $isListed -and $isBound) -or ($isBound -and [string]::IsNullOrWhiteSpace($a11yEnabled)))
        {
            "PASS (Bound)"
        }
        elseif ($a11yEnabled -eq "1" -and $isListed)
        {
            "WARN (Enabled/Unbound)"
        }
        else
        {
            "FAIL (Disabled)"
        }

        $a11yDetail = "Enabled=$a11yEnabled | Listed=$isListed | Bound=$isBound | Restricted=$restrictedState | Bg=$bgState | DozeWL=$inDozeWl"

        return @(
            [PSCustomObject]@{
                Check = "DeviceAdmin"
                HostA56 = $adminStatus
                ViewerS22 = "N/A (Host)"
                Detail = "Component: $adminComp"
            },
            [PSCustomObject]@{
                Check = "Accessibility"
                HostA56 = $a11yStatus
                ViewerS22 = "N/A (Host)"
                Detail = $a11yDetail
            }
        )
    }

    # 1. Optional Gradle build
    if ($Build) {
        Write-Host "`n[Build] Assembling KonnectedHost & KonnectedMilon debug APKs..." -ForegroundColor Cyan
        Push-Location $ProjectRoot
        try {
            & .\gradlew.bat :shared:compileAndroidMain :androidApp:assembleDebug :viewerApp:assembleDebug
            if ($LASTEXITCODE -ne 0) { throw "Gradle build failed (exit $LASTEXITCODE)." }
        } finally {
            Pop-Location
        }
    }

    # 2. Verify ADB targets & enforce ro.product.model cross-install guards
    $activeHostSerial   = Resolve-AdbTarget -Candidates $HostSerial   -ExpectedModel $HostModel   -Role "KonnectedHost"
    $activeViewerSerial = Resolve-AdbTarget -Candidates $ViewerSerial -ExpectedModel $ViewerModel -Role "KonnectedMilon"

    # 3. Deploy APKs (--no-streaming automatically applied on Tailscale IPs)
    if (-not $SkipInstall) {
        $hostApk   = Resolve-ApkPath -ModuleDir "androidApp" -ApkName "KonnectedHost.apk"
        $viewerApk = Resolve-ApkPath -ModuleDir "viewerApp"  -ApkName "KonnectedMilon.apk"

        Write-Host ""
        Install-ApkSmart -Serial $activeHostSerial   -ApkPath $hostApk   -Label "KonnectedHost ($HostModel)"
        Install-ApkSmart -Serial $activeViewerSerial -ApkPath $viewerApk -Label "KonnectedMilon ($ViewerModel)"
    }

    # 4. Launch apps safely (skips logcat -c; preserves running Host by default)
    Write-Host "`n[Launch] Checking host process and starting viewer..." -ForegroundColor Cyan

    if ($NoForceStopHost)
    {
        $existingHostPid = Invoke-AdbText @("-s", $activeHostSerial, "shell", "pidof", "-s", $HostPkg) -AllowTimeout
        if ($existingHostPid -match '^\d+$')
        {
            Write-Host "[Launch] Preserving running KonnectedHost (PID $existingHostPid) to keep Accessibility Stay-Alive bound." -ForegroundColor Green
        }
        else
        {
            Write-Host "[Launch] KonnectedHost not running; launching without force-stop..." -ForegroundColor Cyan
            Start-AppClean -Serial $activeHostSerial -PackageName $HostPkg
            Start-Sleep -Seconds 2
        }
    }
    else
    {
        Write-Host "[Launch] -NoForceStopHost:`$false set; force-stopping and restarting KonnectedHost..." -ForegroundColor Yellow
        [void](Invoke-AdbText @("-s", $activeHostSerial, "shell", "am", "force-stop", $HostPkg) -AllowTimeout)
        Start-AppClean -Serial $activeHostSerial -PackageName $HostPkg
        Start-Sleep -Seconds 2
    }

    $hostIp = ($activeHostSerial -split ':')[0]
    Write-Host "[Launch] Restarting KonnectedMilon on $activeViewerSerial (auto-connect -> ${hostIp}:8765)..." -ForegroundColor Cyan
    [void](Invoke-AdbText @("-s", $activeViewerSerial, "shell", "am", "force-stop", $ViewerPkg) -AllowTimeout)
    Start-AppClean -Serial $activeViewerSerial -PackageName $ViewerPkg -ExtraArgs @("--es", "host", $hostIp, "--ei", "port", "8765")
    Start-Sleep -Seconds 3

    $hostPid = Invoke-AdbText @("-s", $activeHostSerial, "shell", "pidof", "-s", $HostPkg)   -AllowTimeout
    $viewerPid = Invoke-AdbText @("-s", $activeViewerSerial, "shell", "pidof", "-s", $ViewerPkg) -AllowTimeout

    # 5. Capture live logcat from now (-T 1 avoids hanging on logcat -c)
    $hostLog   = Join-Path $env:TEMP "konnected_host_smoke.log"
    $viewerLog = Join-Path $env:TEMP "konnected_viewer_smoke.log"
    Remove-Item $hostLog, $viewerLog -Force -ErrorAction SilentlyContinue

    $hostArgs = @("-s", $activeHostSerial, "logcat", "-v", "time", "-T", "1")
    $viewerArgs = @("-s", $activeViewerSerial, "logcat", "-v", "time", "-T", "1")
    if ($hostPid   -match '^\d+$') { $hostArgs   += "--pid=$hostPid" }
    if ($viewerPid -match '^\d+$') { $viewerArgs += "--pid=$viewerPid" }

    Write-Host "[Capture] Listening for ${CaptureSeconds}s (Host: $activeHostSerial PID=$hostPid | Viewer: $activeViewerSerial PID=$viewerPid)..." -ForegroundColor Yellow
    $hostProc   = Start-Process -FilePath "adb" -ArgumentList $hostArgs   -RedirectStandardOutput $hostLog   -NoNewWindow -PassThru
    $viewerProc = Start-Process -FilePath "adb" -ArgumentList $viewerArgs -RedirectStandardOutput $viewerLog -NoNewWindow -PassThru

    try {
        Start-Sleep -Seconds $CaptureSeconds
    } finally {
        Stop-Process -Id $hostProc.Id, $viewerProc.Id -Force -ErrorAction SilentlyContinue
    }

    # 6. Check Persistence Health & auto-repair Accessibility if requested
    Write-Host "[Audit] Reading Device Admin and Accessibility state from $activeHostSerial..." -ForegroundColor Cyan
    $persistenceRows = @(Get-HostPersistenceHealth -Serial $activeHostSerial -PackageName $HostPkg)
    $a11yRow = $persistenceRows | Where-Object { $_.Check -eq "Accessibility" } | Select-Object -First 1

    if ($AutoRepairPersistence -and $a11yRow -and $a11yRow.HostA56 -match '^(WARN|FAIL)')
    {
        Write-Host "`n[Repair] Accessibility reported '$( $a11yRow.HostA56 )' on $activeHostSerial. Running persistence auto-repair..." -ForegroundColor Yellow
        $repairedComp = Repair-HostPersistence -Serial $activeHostSerial -PackageName $HostPkg -ExplicitComponent $HostAccessibilityComponent
        $persistenceRows = @(Get-HostPersistenceHealth -Serial $activeHostSerial -PackageName $HostPkg)

        foreach ($row in $persistenceRows)
        {
            if ($row.Check -eq "Accessibility")
            {
                $repairTag = if ($repairedComp)
                {
                    "Repaired=$repairedComp"
                }
                else
                {
                    "RepairSkipped=ComponentNotFound"
                }
                $row.Detail = "$( $row.Detail ) | $repairTag"
            }
        }
    }

    $checks = [ordered]@{
        Battery = '(?i)(batteryPercent|batteryTempC|isCharging|chargeSource|Battery\s+\d+%|bat=\d+%)'
        Thermal = '(?i)(thermalStatus|thermalHeadroom|Thermal:\s*\w+|thermal=\w+)'
        Uptime = '(?i)(hostServiceUptimeSec|deviceBootUptimeSec|Uptime:\s*\d{2}:\d{2}:\d{2}|uptime=\d+s)'
        Motion = '(?i)(motionState|accelPeakG|proximityNear|proximityCm|Motion:\s*\w+|motion=\w+|Accel\s+[\d\.]+g|Proximity:\s*\w+)'
        Sync    = '(?i)(HostHealthTelemetry|HostTelemetry|hudInfoText|ViewerClient|In-Sync|RTT:\s*\d+)'
    }

    $telemetryRows = foreach ($name in $checks.Keys)
    {
        $pattern    = $checks[$name]
        $hostHits   = @(Select-String -Path $hostLog   -Pattern $pattern -ErrorAction SilentlyContinue)
        $viewerHits = @(Select-String -Path $viewerLog -Pattern $pattern -ErrorAction SilentlyContinue)

        [PSCustomObject]@{
            Check = $name
            HostA56 = if ($hostHits.Count -gt 0)
            {
                "PASS ($( $hostHits.Count ))"
            }
            else
            {
                "MISS (0)"
            }
            ViewerS22 = if ($viewerHits.Count -gt 0)
            {
                "PASS ($( $viewerHits.Count ))"
            }
            else
            {
                "MISS (0)"
            }
            Detail = if ($viewerHits.Count -gt 0)
            {
                ($viewerHits[-1].Line -replace '^.*?\)\s*:\s*', '').Trim()
            }
            else
            {
                "-"
            }
        }
    }

    $results = @($persistenceRows) + @($telemetryRows)

    Write-Host "`n=== Konnected Persistence & Live Telemetry Smoke-Test Matrix ===" -ForegroundColor Cyan
    Write-Host "Host: $activeHostSerial ($HostModel) | Viewer: $activeViewerSerial ($ViewerModel)" -ForegroundColor DarkCyan
    $results | Format-Table -AutoSize -Wrap

    $errorRegex = '(?i)(FATAL EXCEPTION|Out-of-Sync|Sync:\s*Timeout|MediaCodec.*error|Decoder.*stall)'
    $hostErrs   = @(Select-String -Path $hostLog   -Pattern $errorRegex -ErrorAction SilentlyContinue)
    $viewerErrs = @(Select-String -Path $viewerLog -Pattern $errorRegex -ErrorAction SilentlyContinue)

    if ($hostErrs.Count -gt 0 -or $viewerErrs.Count -gt 0) {
        Write-Host "[WARN] Detected $($hostErrs.Count) host error(s) and $($viewerErrs.Count) viewer warning/error(s):" -ForegroundColor Red
        ($hostErrs + $viewerErrs) | Select-Object -Last 6 | ForEach-Object { Write-Host "  $($_.Line)" -ForegroundColor DarkYellow }
    } else {
        Write-Host "[OK] Zero fatal crashes or sync/decoder stalls detected during the ${CaptureSeconds}s window." -ForegroundColor Green
    }

    Write-Host "Full logs saved to:`n  Host:   $hostLog`n  Viewer: $viewerLog" -ForegroundColor DarkGray

    if ($TailViewer) {
        $liveFilter = '(?i)(HostHealthTelemetry|HostTelemetry|hudInfoText|batteryPercent|thermalStatus|hostServiceUptimeSec|motionState|accelPeakG|proximityNear|Out-of-Sync|Timeout)'
        Write-Host "`n[Live Tail] Streaming filtered telemetry from $activeViewerSerial (Ctrl+C to stop)..." -ForegroundColor Cyan
        & adb -s $activeViewerSerial logcat -v time -T 1 | Select-String -Pattern $liveFilter
    }
}

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCCqp55w+qxlegem
# FjnuefUEyBL0loNrD6kAiVSqU1iKAqCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IHT+6SqhyfqckU09KSPYHPjVkTD1E2b6PRhfQfA4k1EMMA0GCSqGSIb3DQEBAQUA
# BIIBAF1q+NQK9SM6rHkyJhAXT212O0kDqHMx5qUP7izkWNOi/RlBZCmpk2YqLrmn
# uuFl4210QyIAimg0kzclj4+C+NYkfv/FG6mQ0GCrHEFAiidKvBW9oggueRbTaGNA
# 8nVTIVh8CxWkvcPsYMYmHpOp90iXDaIqYcq6ikqzHPobO4r22uVzUy0V60DQIhAE
# puSS1OWfRTSr8tZu20LoVNyVURMzihFNhTygaWyNy3vfmiAGnqNkVlZ4tq8it6l8
# w7unHCArYOR1MM5yb3GrJFdhOpOY/uGvlodoPvPlqvpwtz4zL1VFtva4EKAiwze+
# A9NSpB+L6IIBFZazaY09D/KRP2Q=
# SIG # End signature block

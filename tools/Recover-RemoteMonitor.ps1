param(
    [string]$A56TailscaleIp = "",
    [string]$S22TailscaleIp = "",
    [string]$S22LanIp = "192.168.1.242",
    [int]$StreamPort = 8765,
    [int]$TcpipPort = 5555,
    [int]$PollSeconds = 15,
    [switch]$Loop,
    [switch]$NoPromptPair,
    [switch]$SkipTcpipPromote,
    [switch]$ResetPromoted,
    [switch]$FixAvdBoot
)
Set-StrictMode -Version Latest


$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
. (Join-Path $scriptDir 'FleetConfig.ps1')
$Fleet = Get-FleetConfig
if (-not $A56TailscaleIp) { $A56TailscaleIp = $Fleet.HostIp }
if (-not $S22TailscaleIp) { $S22TailscaleIp = $Fleet.ViewerIp }
Assert-FleetValue $A56TailscaleIp "Host device IP (-A56TailscaleIp)"
Assert-FleetValue $S22TailscaleIp "Viewer device IP (-S22TailscaleIp)"
$stateDir = Join-Path $scriptDir "state"
$stateFile = Join-Path $stateDir "remotemonitor_learned_state.json"
New-Item -ItemType Directory -Force -Path $stateDir | Out-Null

$defaultState = [ordered]@{
    updatedAtUtc = (Get-Date).ToUniversalTime().ToString("o")
    knownGoodEndpoints = @()
    promotedIps = @()
    pairedEndpoints = @()
    avdNoSnapshotLoad = $false
    avdGpuMode = "host"
    avdBootFailures = 0
}

function Load-LearnedState
{
    if (Test-Path $stateFile)
    {
        try
        {
            $raw = Get-Content $stateFile -Raw | ConvertFrom-Json
            return [ordered]@{
                updatedAtUtc = if ($raw.updatedAtUtc)
                {
                    [string]$raw.updatedAtUtc
                }
                else
                {
                    ""
                }
                knownGoodEndpoints = @($raw.knownGoodEndpoints | Where-Object { $_ })
                promotedIps = @($raw.promotedIps | Where-Object { $_ })
                pairedEndpoints = @($raw.pairedEndpoints | Where-Object { $_ })
                avdNoSnapshotLoad = [bool]$raw.avdNoSnapshotLoad
                avdGpuMode = if ($raw.avdGpuMode)
                {
                    [string]$raw.avdGpuMode
                }
                else
                {
                    "host"
                }
                avdBootFailures = [int]$raw.avdBootFailures
            }
        }
        catch
        {
            Write-Warning "[State] Could not parse $stateFile; starting with fresh learned state."
        }
    }
    return $defaultState
}

function Save-LearnedState
{
    param($State)
    $State.updatedAtUtc = (Get-Date).ToUniversalTime().ToString("o")
    $State | ConvertTo-Json -Depth 4 | Set-Content -Path $stateFile -Encoding UTF8
}

$script:State = Load-LearnedState
$script:PairedEndpoints = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
$script:PromotedIps = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
$script:KnownGood = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

foreach ($ep in $script:State.pairedEndpoints)
{
    [void]$script:PairedEndpoints.Add([string]$ep)
}
foreach ($ep in $script:State.knownGoodEndpoints)
{
    [void]$script:KnownGood.Add([string]$ep)
}

if ($ResetPromoted)
{
    $script:PromotedIps.Clear()
    $script:State.promotedIps = @()
    Write-Host "[ResetPromoted] Cleared cached promoted IPs; will re-run tcpip $TcpipPort." -ForegroundColor Yellow
}
else
{
    foreach ($ip in $script:State.promotedIps)
    {
        [void]$script:PromotedIps.Add([string]$ip)
    }
}

function Sync-StateCollections
{
    $script:State.pairedEndpoints = @($script:PairedEndpoints)
    $script:State.promotedIps = @($script:PromotedIps)
    $script:State.knownGoodEndpoints = @($script:KnownGood)
    Save-LearnedState -State $script:State
}

function Convert-Ipv4ToLittleEndianHex
{
    param([string]$Ip)
    $bytes = ([System.Net.IPAddress]::Parse($Ip)).GetAddressBytes()
    [Array]::Reverse($bytes)
    ([BitConverter]::ToString($bytes) -replace '-', '').ToUpperInvariant()
}

function Test-RemoteStreamSocket
{
    param([string]$Serial, [string]$RemoteIp, [int]$Port)
    $hexPort = ("{0:X4}" -f $Port)
    $hexIp = Convert-Ipv4ToLittleEndianHex -Ip $RemoteIp
    $cmd = "grep -iE ':$hexPort\s+.*01' /proc/net/tcp /proc/net/tcp6 2>/dev/null | grep -i '$hexIp' || ss -tn 2>/dev/null | grep -E ':$Port\b|$RemoteIp' || true"
    $out = (adb -s $Serial shell $cmd 2> $null) -join "`n"
    return (-not [string]::IsNullOrWhiteSpace($out.Trim()))
}

function Get-AttachedDevices
{
    adb devices -l | ForEach-Object {
        if ($_ -match '^(\S+)\s+device\b(.*)$')
        {
            [pscustomobject]@{
                Serial = $Matches[1]
                Info = $Matches[2]
            }
        }
    }
}

function Get-MdnsEndpoints
{
    $services = adb mdns services 2> $null
    $connectEndpoints = [System.Collections.Generic.List[object]]::new()
    $pairEndpoints = [System.Collections.Generic.List[object]]::new()

    foreach ($line in $services)
    {
        if ($line -match '^\s*(\S+)\s+(_adb-tls-(?:connect|pairing)\._tcp)\s+(\d+\.\d+\.\d+\.\d+):(\d+)\s*$')
        {
            $item = [pscustomobject]@{
                Instance = $Matches[1]
                Service = $Matches[2]
                Ip = $Matches[3]
                Port = [int]$Matches[4]
                Endpoint = "$( $Matches[3] ):$( $Matches[4] )"
            }
            if ($Matches[2] -eq "_adb-tls-connect._tcp")
            {
                $connectEndpoints.Add($item)
            }
            else
            {
                $pairEndpoints.Add($item)
            }
        }
    }

    [pscustomobject]@{
        Connect = $connectEndpoints
        Pair = $pairEndpoints
    }
}

function Repair-StuckAvdBoot
{
    param([string]$AvdName = "RemoteMonitor_Widget_AVD")

    $emu = (adb devices | Select-String "^emulator-" | ForEach-Object { ($_ -split "\s+")[0] } | Select-Object -First 1)
    if (-not $emu)
    {
        return
    }

    $boot = (adb -s $emu shell "getprop sys.boot_completed" 2> $null).Trim()
    if ($boot -eq "1")
    {
        return
    }

    $script:State.avdBootFailures = [int]$script:State.avdBootFailures + 1
    $script:State.avdNoSnapshotLoad = $true
    if ($script:State.avdBootFailures -ge 2)
    {
        $script:State.avdGpuMode = "swiftshader_indirect"
    }
    Save-LearnedState -State $script:State

    Write-Warning "[AVD Self-Learn] $emu at sys.boot_completed='$boot' (failure #$( $script:State.avdBootFailures )). Enabling avdNoSnapshotLoad=true, gpu=$( $script:State.avdGpuMode )."

    $iniPath = Join-Path "$env:USERPROFILE\.android\avd\$AvdName.avd" "config.ini"
    if (Test-Path $iniPath)
    {
        $ini = Get-Content $iniPath
        if ($ini -match "^hw\.gpu\.mode=")
        {
            $ini = $ini -replace "^hw\.gpu\.mode=.*", "hw.gpu.mode=$( $script:State.avdGpuMode )"
        }
        else
        {
            $ini += "hw.gpu.mode=$( $script:State.avdGpuMode )"
        }
        $ini | Set-Content -Path $iniPath -Encoding ASCII
    }

    Get-Process -Name "qemu-system-*","emulator*" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    adb disconnect $emu 2> $null | Out-Null

    $emExe = "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe"
    if (Test-Path $emExe)
    {
        Start-Process -FilePath $emExe -ArgumentList @("-avd", $AvdName, "-port", "5554", "-no-snapshot-load", "-gpu", $script:State.avdGpuMode)
    }
}

function Promote-TlsToPersistentTcpip
{
    param([string]$TlsEndpoint, [string]$DeviceIp)

    if ($SkipTcpipPromote)
    {
        return
    }

    $targetTcp = "$DeviceIp`:$TcpipPort"
    $attachedNow = Get-AttachedDevices
    if (-not $ResetPromoted -and $script:PromotedIps.Contains($DeviceIp) -and ($attachedNow.Serial -contains $targetTcp))
    {
        return
    }

    Write-Host "[TCP/IP $TcpipPort] Promoting $TlsEndpoint -> $targetTcp ..." -ForegroundColor Cyan
    $tcpOut = adb -s $TlsEndpoint tcpip $TcpipPort 2>&1
    Write-Host ($tcpOut -join " ")

    Start-Sleep -Seconds 2
    adb disconnect $TlsEndpoint 2> $null | Out-Null
    $connOut = adb connect $targetTcp 2>&1
    Write-Host ($connOut -join " ")

    $after = Get-AttachedDevices
    if ($after.Serial -contains $targetTcp)
    {
        [void]$script:PromotedIps.Add($DeviceIp)
        [void]$script:KnownGood.Add($targetTcp)
        Sync-StateCollections
        Write-Host "[TCP/IP $TcpipPort] Connected persistently on $targetTcp." -ForegroundColor Green
    }
    else
    {
        Write-Warning "[TCP/IP $TcpipPort] Could not attach $targetTcp yet."
    }
}

function Sync-WirelessAdbFromMdns
{
    $mdns = Get-MdnsEndpoints

    foreach ($p in $mdns.Pair)
    {
        if (-not $script:PairedEndpoints.Contains($p.Endpoint))
        {
            if ($NoPromptPair)
            {
                Write-Host "[mDNS Pair] Found $( $p.Endpoint ) — skipped (-NoPromptPair)." -ForegroundColor Yellow
                continue
            }
            Write-Host "`n[mDNS Pair] Detected pairing endpoint at $( $p.Endpoint )." -ForegroundColor Cyan
            $code = Read-Host "Enter 6-digit pairing code (or Enter to skip)"
            if (-not [string]::IsNullOrWhiteSpace($code))
            {
                $cleanCode = ($code -replace '\s+', '')
                $pairOut = adb pair $p.Endpoint $cleanCode 2>&1
                Write-Host ($pairOut -join " ")
                if ($LASTEXITCODE -eq 0 -and ($pairOut -join " ") -match "Successfully paired")
                {
                    [void]$script:PairedEndpoints.Add($p.Endpoint)
                    Sync-StateCollections
                    Start-Sleep -Seconds 2
                    $mdns = Get-MdnsEndpoints
                }
            }
            else
            {
                [void]$script:PairedEndpoints.Add($p.Endpoint)
                Sync-StateCollections
            }
        }
    }

    foreach ($c in $mdns.Connect)
    {
        $connOut = adb connect $c.Endpoint 2>&1
        $attached = Get-AttachedDevices
        if ($attached.Serial -contains $c.Endpoint -or (($connOut -join " ") -match "already connected"))
        {
            [void]$script:KnownGood.Add($c.Endpoint)
            Sync-StateCollections
            Promote-TlsToPersistentTcpip -TlsEndpoint $c.Endpoint -DeviceIp $c.Ip
        }
    }
}

function Repair-Device
{
    param([string]$Serial, [string]$Role)
    Write-Host "[$Role] Checking $Serial ..." -ForegroundColor Cyan

    $vpnBlock = adb -s $Serial shell "dumpsys connectivity 2>/dev/null" | Select-String -Pattern "VPN:com\.tailscale\.ipn" -Context 0,3
    if ($vpnBlock -and ($vpnBlock -match "Uids:\s*<\{([^}]+)\}>"))
    {
        $uidsText = $Matches[1]
        if ($uidsText -notmatch "0-99999|2000")
        {
            Write-Warning "[$Role] UID 2000 (Shell) is NOT in Tailscale Uids ($uidsText). Check 'Shell' in Tailscale App split tunneling and toggle Tailscale."
        }
    }

    if ($Role -eq "A56 Host")
    {
        adb -s $Serial shell "svc power stayon usb; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; am start -n com.shamim.remotemonitor/.MainActivity" 2> $null | Out-Null
        $hexPort = ("{0:X4}" -f $StreamPort)
        $listening = (adb -s $Serial shell "grep -i ':$hexPort ' /proc/net/tcp /proc/net/tcp6 2>/dev/null || ss -tl 2>/dev/null | grep ':$StreamPort\b' || true" 2> $null) -join "`n"
        if ( [string]::IsNullOrWhiteSpace($listening.Trim()))
        {
            Write-Warning "[$Role] Port $StreamPort is not listening yet; relaunched MainActivity."
        }
        else
        {
            Write-Host "[$Role] Port $StreamPort is listening." -ForegroundColor Green
        }
    }
    elseif ($Role -eq "S22 Viewer")
    {
        adb -s $Serial shell "am start -n com.shamim.remotemonitor.viewer/.ViewerMainActivity" 2> $null | Out-Null
        if (Test-RemoteStreamSocket -Serial $Serial -RemoteIp $A56TailscaleIp -Port $StreamPort)
        {
            Write-Host "[$Role] Active TCP socket detected to $A56TailscaleIp`:$StreamPort." -ForegroundColor Green
        }
        else
        {
            Write-Warning "[$Role] No socket entry visible in /proc/net/tcp for $A56TailscaleIp`:$StreamPort (check Viewer UI/logs)."
        }
    }
}

function Run-RecoveryCycle
{
    Sync-WirelessAdbFromMdns

    $candidates = @($script:KnownGood) + @("$A56TailscaleIp`:$TcpipPort", "$S22TailscaleIp`:$TcpipPort", "$S22LanIp`:$TcpipPort") | Select-Object -Unique
    foreach ($target in $candidates)
    {
        if ($target -like "emulator-*")
        {
            continue
        }
        adb connect $target 2> $null | Out-Null
    }

    if ($FixAvdBoot)
    {
        Repair-StuckAvdBoot
    }

    $attached = Get-AttachedDevices
    foreach ($dev in $attached)
    {
        if ($dev.Serial -notlike "emulator-*")
        {
            [void]$script:KnownGood.Add($dev.Serial)
        }
    }
    Sync-StateCollections

    $a56 = $attached | Where-Object { $_.Info -match "SM_A566B|a56x" -or $_.Serial -like "$A56TailscaleIp`:*" } | Select-Object -First 1
    $s22 = $attached | Where-Object { $_.Info -match "SM_S908U1|b0q" -or $_.Serial -like "$S22TailscaleIp`:*" -or $_.Serial -like "$S22LanIp`:*" } | Select-Object -First 1

    if ($a56)
    {
        Repair-Device -Serial $a56.Serial -Role "A56 Host"
    }
    else
    {
        Write-Warning "[A56 Host] Not attached over ADB."
    }

    if ($s22)
    {
        Repair-Device -Serial $s22.Serial -Role "S22 Viewer"
    }
    else
    {
        Write-Warning "[S22 Viewer] Not attached over ADB."
    }
}

do
{
    Run-RecoveryCycle
    if ($Loop)
    {
        Start-Sleep -Seconds $PollSeconds
    }
} while ($Loop)
# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCAWvqit9pRVe2vC
# PdEYN6RVQmMrk5CyWYayUoBHbNEnGKCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IN3zJDN/yikmS4r3J6XueiyDfIAhC0vs1KE09l21vynFMA0GCSqGSIb3DQEBAQUA
# BIIBAF/7NsShlYN+KrLxH37WmmR/y4W/Y1gShjLDbU8xr602SLXjSjFrBfHS9SMp
# UBjOzct8Hi/F7uBUgenRDz7lV7JW2IRCM2o7v+kes35dCZn7qefsfQBydZ8wfRe6
# AlGFk2Ie4cPXAUQmdZiG/D+31fWFNbGz3n1m78u14sPJO5LTNqCksaBqvaaaWhzT
# g4zwpZaIj18JIs7ah6Xoukffu886l0uHbHeHqpsLeeCLyWv30ZRlIvCzS+ebBqop
# L43js4kcfDmqnGnGLyLUdKbxqPEODXk6U731GxD4aVuO68DiG+XtraL5NACXEzSW
# qK3xtcVUc4+A4Pdo4aNvdyZHAig=
# SIG # End signature block

<#
.SYNOPSIS
    Reads the device fleet (host and viewer phones) from user config.
.DESCRIPTION
    Nothing about your devices is stored in git. Set either:
      - environment variables REMONI_HOST_IP and REMONI_VIEWER_IP, or
      - fleet.hostIp and fleet.viewerIp in local.properties (gitignored, also
        read by the Gradle install guards).
    The environment wins over local.properties. Values are Tailscale or LAN IPs
    without a port. Anything not configured comes back as an empty string.
    Dot-source this file, then call Get-FleetConfig.
#>

function Get-FleetConfig {
    [CmdletBinding()]
    param([int]$AdbPort = 5555)

    $repoRoot = Split-Path -Parent $PSScriptRoot
    $props = @{}
    $file = Join-Path $repoRoot 'local.properties'
    if (Test-Path -LiteralPath $file) {
        foreach ($line in Get-Content -LiteralPath $file) {
            if ($line -match '^\s*(fleet\.[A-Za-z]+)\s*=\s*(.*?)\s*$') {
                $props[$Matches[1]] = $Matches[2]
            }
        }
    }

    function Resolve-FleetValue([string]$EnvName, [string]$PropName) {
        $fromEnv = [Environment]::GetEnvironmentVariable($EnvName)
        if ($fromEnv -and $fromEnv.Trim()) { return $fromEnv.Trim() }
        if ($props.ContainsKey($PropName) -and $props[$PropName]) { return $props[$PropName] }
        return ''
    }

    $hostIp = Resolve-FleetValue 'REMONI_HOST_IP' 'fleet.hostIp'
    $viewerIp = Resolve-FleetValue 'REMONI_VIEWER_IP' 'fleet.viewerIp'

    [pscustomobject]@{
        HostIp       = $hostIp
        ViewerIp     = $viewerIp
        HostSerial   = $(if ($hostIp) { "${hostIp}:$AdbPort" } else { '' })
        ViewerSerial = $(if ($viewerIp) { "${viewerIp}:$AdbPort" } else { '' })
    }
}

function Assert-FleetValue {
    param([string]$Value, [string]$Name)
    if (-not $Value) {
        throw "$Name is not configured. Set REMONI_HOST_IP / REMONI_VIEWER_IP, or fleet.hostIp / fleet.viewerIp in local.properties, or pass it as a parameter."
    }
}

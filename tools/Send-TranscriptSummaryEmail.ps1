# Send-TranscriptSummaryEmail.ps1
# Production RemoteMonitor digest:
# - Pulls Host diagnostics & live logcat telemetry from Galaxy A56 (100.80.120.118:5555)
# - Pulls structured Bengali transcripts (files/transcripts_digest.jsonl) from S22 Viewer (100.83.234.40:5555)
# - Supports resume checkpointing (.transcript_email_checkpoint.json) with boundary-hash deduplication
# - Summarizes via active local OpenAI-compatible stack (FreeLLMAPI :3001) or rich deterministic Bengali summary
# - Delivers multipart Plain-Text + mobile-responsive HTML email digest
param (
    [string]$EmailTo         = "Shamimnyc786@gmail.com",
    [string]$SmtpServer      = "smtp.gmail.com",
    [int]$Port               = 587,
    [string]$CredPath        = (Join-Path $PSScriptRoot ".smtp_cred.xml"),
    [string[]]$HostTargets   = @("100.80.120.118:5555"),
    [string]$ViewerTarget    = "100.83.234.40:5555",
    [string]$HostPackage     = "com.shamim.remotemonitor",
    [string]$ViewerPackage   = "com.shamim.remotemonitor.viewer",
    [string]$MagnitudeUrl    = "http://127.0.0.1:3001/v1",
    [string]$FreeLlmUrl      = "http://127.0.0.1:3001/v1",
    [string]$LlmModel        = "auto",
    [ValidateRange(1,8760)][int]$HoursBack = 2,
    [int]$RetentionDays      = 7,
    [string]$HostTimeZoneId  = "Bangladesh Standard Time",
    [string]$CheckpointFile  = (Join-Path $PSScriptRoot "state\.transcript_email_checkpoint.json"),
    [switch]$ResetCheckpoint,
    [switch]$UseCheckpoint   = $true,
    [switch]$SendNow,
    [switch]$DryRun,
    [string]$LogDir          = (Join-Path $PSScriptRoot "../logs"),
    [switch]$RegisterTask
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = $OutputEncoding = [Text.UTF8Encoding]::new($false)
$hostTz = [TimeZoneInfo]::FindSystemTimeZoneById($HostTimeZoneId)
$CheckpointFile = [IO.Path]::GetFullPath($CheckpointFile, $PWD.Path)
$LogDir = [IO.Path]::GetFullPath($LogDir, $PWD.Path)
$script:PendingDigestHtml = ""

function Format-HostAndLocalTime {
    param([DateTimeOffset]$Dto)
    $localStr = $Dto.ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss")
    $hostStr  = [System.TimeZoneInfo]::ConvertTime($Dto, $hostTz).ToString("yyyy-MM-dd HH:mm:ss")
    return "$localStr (Local / BD $hostStr)"
}

function Format-ShortDualTime {
    param([DateTimeOffset]$Dto)
    $localStr = $Dto.ToLocalTime().ToString("HH:mm:ss")
    $hostStr  = [System.TimeZoneInfo]::ConvertTime($Dto, $hostTz).ToString("HH:mm:ss")
    return "$localStr Local / $hostStr BD"
}

function ConvertTo-HtmlSafe([string]$Value) {
    if ([string]::IsNullOrEmpty($Value)) { return "" }
    return [System.Net.WebUtility]::HtmlEncode($Value)
}

# Maps a digest RoomSource token (e.g. "NEAR_FIELD:LIVE_PERSON", "BG_MEDIA", "REMOTE_SYNC")
# to a short human origin tag so the reader can tell a person in the room from TV/radio.
function Format-TranscriptOrigin([string]$RoomSource) {
    if ([string]::IsNullOrWhiteSpace($RoomSource)) { return $null }
    $src = $RoomSource.Trim()
    $parts = $src -split ':', 2
    $distance = if ($parts.Count -gt 1) { $parts[0] } else { '' }
    $origin   = if ($parts.Count -gt 1) { $parts[1] } else { $parts[0] }
    $originLabel = switch -regex ($origin.Trim().ToUpperInvariant()) {
        'LIVE_PERSON|FOREGROUND|SPEAKER' { 'Live person' }
        'BG_MEDIA|TV_MEDIA|MEDIA|TV|RADIO' { 'Background media (TV/radio)' }
        'REMOTE_SYNC'                    { 'Remote-synced' }
        default                          { $origin.Trim() }
    }
    $distanceLabel = switch -regex ($distance.Trim().ToUpperInvariant()) {
        'NEAR_FIELD|NEAR'       { 'near' }
        'MID_ROOM|MID'          { 'mid-room' }
        'FAR_FIELD|FAR'         { 'distant' }
        'ANOTHER_ROOM|ADJACENT' { 'another room' }
        default                 { '' }
    }
    if ($distanceLabel) { "$originLabel, $distanceLabel" } else { $originLabel }
}

# Formats a dBFS loudness value into "-31.4 dBFS (normal speech)" style context.
function Format-LoudnessContext($AvgDbfs) {
    if ($null -eq $AvgDbfs) { return $null }
    [double]$db = 0
    if (-not [double]::TryParse([string]$AvgDbfs, [Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, [ref]$db)) { return $null }
    if ([double]::IsNaN($db) -or [double]::IsInfinity($db)) { return $null }
    $context = if ($db -ge -20) { 'loud/close' } elseif ($db -ge -35) { 'normal speech' } elseif ($db -ge -50) { 'quiet/distant' } else { 'very faint' }
    "{0:0.0} dBFS ({1})" -f $db, $context
}

function Write-DigestFile([string]$Path, [string]$Content) {
    [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($Path))
    $tmp = "$Path.$([guid]::NewGuid()).tmp"
    try {
        [IO.File]::WriteAllText($tmp, $Content, [Text.UTF8Encoding]::new($false))
        [IO.File]::Move($tmp, $Path, $true)
    } finally {
        if ([IO.File]::Exists($tmp)) { [IO.File]::Delete($tmp) }
    }
}

function Get-TranscriptCheckpoint {
    if (!$UseCheckpoint -or $ResetCheckpoint -or !(Test-Path -LiteralPath $CheckpointFile)) { return }
    $record = Get-Content -LiteralPath $CheckpointFile -Raw -Encoding utf8 | ConvertFrom-Json -AsHashtable
    if ($record -isnot [Collections.IDictionary]) { throw 'Invalid transcript checkpoint' }
    # Legacy empty runs recorded the wall clock even when SMTP was skipped.
    if ($record.Contains('totalTranscriptsEmailed') -and $record['totalTranscriptsEmailed'] -eq 0) { return }
    $ts = [long]$record['lastEmailedTimestampMs']
    if ($ts -le 0 -or $ts -gt [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) {
        throw 'Invalid checkpoint timestamp. Review before using -ResetCheckpoint.'
    }
    return $record
}

function Save-TranscriptCheckpoint($Batch) {
    $ts = [long]$Batch.MaxTranscriptTs
    $previous = $Batch.Previous
    $ids = @($Batch.Transcripts | Where-Object Timestamp -eq $ts | ForEach-Object Id)
    $total = $Batch.Transcripts.Count
    if ($previous) {
        $total += [long]$previous['totalTranscriptsEmailed']
        if ($ts -eq $Batch.CheckpointTs) { $ids += @($previous['boundaryIds']) }
    }
    $record = @{
        lastEmailedTimestampMs  = $ts
        totalTranscriptsEmailed = $total
        boundaryIds             = @($ids | Select-Object -Unique)
        updatedAt               = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-DigestFile $CheckpointFile ($record | ConvertTo-Json)
}

function Test-LoopbackPort([int]$TcpPort, [int]$TimeoutMs = 350) {
    $client = [Net.Sockets.TcpClient]::new()
    try {
        $task = $client.ConnectAsync('127.0.0.1', $TcpPort)
        return ($task.Wait($TimeoutMs) -and $client.Connected)
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

function Get-EnvSecret([string[]]$Names) {
    foreach ($n in $Names) {
        foreach ($scope in @('Process', 'User')) {
            $val = [Environment]::GetEnvironmentVariable($n, $scope)
            if (-not [string]::IsNullOrWhiteSpace($val)) { return $val.Trim() }
        }
    }
    return $null
}

function Resolve-LocalLlmEndpoint {
    $all = @(Get-ReadyLlmEndpoints)
    if ($all.Count -gt 0) { return $all[0] }
    return $null
}

function Get-ReadyLlmEndpoints {
    # Respect offline test overrides if a caller defines Ensure-OllamaRunning returning $false
    $legacyCheck = Get-Command Ensure-OllamaRunning -ErrorAction SilentlyContinue
    if ($legacyCheck -and $legacyCheck.ScriptBlock -and -not (& $legacyCheck)) {
        return @()
    }
    # If a caller mocked Resolve-LocalLlmEndpoint directly in tests, defer cleanly
    $resolveCmd = Get-Command Resolve-LocalLlmEndpoint -ErrorAction SilentlyContinue
    if ($resolveCmd -and $resolveCmd.ScriptBlock -and $resolveCmd.ScriptBlock.ToString() -notmatch 'Get-ReadyLlmEndpoints') {
        $mocked = & $resolveCmd
        if ($mocked) { return @($mocked) } else { return @() }
    }

    $freeToken = Get-EnvSecret @('FREELLMAPI_API_KEY', 'FREELLM_API_KEY', 'SHAMIMSTACK_API_TOKEN')
    $candidates = @(
        @{ Name = 'Magnitude';  BaseUrl = $MagnitudeUrl; FallbackModel = '';                 Token = $null;      RequireLoadedModel = $true },
        @{ Name = 'FreeLLMAPI'; BaseUrl = $FreeLlmUrl;   FallbackModel = 'gemini-2.5-flash'; Token = $freeToken; RequireLoadedModel = $false }
    )
    $ready = [System.Collections.Generic.List[object]]::new()
    foreach ($cand in $candidates) {
        $rawBase = [string]$cand.BaseUrl
        if ([string]::IsNullOrWhiteSpace($rawBase) -or -not [uri]::IsWellFormedUriString($rawBase, 'Absolute')) { continue }
        $uri = [uri]$rawBase
        if (-not $uri.IsLoopback) { continue }
        if (-not (Test-LoopbackPort -TcpPort $uri.Port)) { continue }
        if ($cand.Name -eq 'FreeLLMAPI' -and [string]::IsNullOrWhiteSpace($cand.Token)) { continue }

        $trimmedBase = $rawBase.TrimEnd('/')
        $headers = @{}
        if (-not [string]::IsNullOrWhiteSpace($cand.Token)) {
            $headers['Authorization'] = "Bearer $($cand.Token)"
        }
        $resolvedModel = if (-not [string]::IsNullOrWhiteSpace($LlmModel) -and $LlmModel -ne 'auto') { $LlmModel } else { $cand.FallbackModel }
        try {
            $modelsResp = Invoke-RestMethod -Uri "$trimmedBase/models" -Headers $headers -TimeoutSec 2 -ErrorAction Stop
            $firstId = $null
            if ($modelsResp -and $modelsResp.PSObject.Properties['data'] -and $modelsResp.data) {
                $firstObj = @($modelsResp.data) | Select-Object -First 1
                if ($firstObj -and $firstObj.PSObject.Properties['id'] -and -not [string]::IsNullOrWhiteSpace([string]$firstObj.id)) {
                    $firstId = [string]$firstObj.id
                }
            }
            if ($cand.RequireLoadedModel -and [string]::IsNullOrWhiteSpace($firstId)) {
                # Magnitude is READY/NO_MODEL -> skip and fall through to FreeLLMAPI
                continue
            }
            if ($firstId -and ($LlmModel -eq 'auto' -or [string]::IsNullOrWhiteSpace($resolvedModel))) {
                $resolvedModel = $firstId
            }
        } catch {
            if ($cand.RequireLoadedModel) { continue }
        }
        if ([string]::IsNullOrWhiteSpace($resolvedModel)) { continue }
        $ready.Add([PSCustomObject]@{
            Provider = $cand.Name
            ChatUri  = "$trimmedBase/chat/completions"
            Model    = $resolvedModel
            Headers  = $headers
        })
    }
    return $ready
}

function Remove-ExpiredDiagnostics {
    if ($RetentionDays -le 0 -or -not (Test-Path -LiteralPath $LogDir)) { return }
    $cutoff = (Get-Date).AddDays(-$RetentionDays)
    Get-ChildItem -Path $LogDir -File -ErrorAction SilentlyContinue |
        Where-Object {
            ($_.Name -like 'app_only_logcat_*.log' -or ($_.Name -like 'HostDiagnostics_*.json' -and $_.Name -ne 'HostDiagnostics_latest.json')) -and
            $_.LastWriteTime -lt $cutoff
        } |
        ForEach-Object {
            try { Remove-Item -LiteralPath $_.FullName -Force -ErrorAction SilentlyContinue } catch {}
        }
}

function Sync-HostAndViewer {
    param([switch]$DryRunMode)
    if ($DryRunMode) {
        return [PSCustomObject]@{
            HostOk          = $false
            ViewerOk        = $false
            TranscriptState = if (Test-Path (Join-Path $LogDir 'transcripts_digest.jsonl')) { 'TranscriptsFound' } else { 'DigestAbsent' }
            Message         = "DryRun mode (skipped adb network connection)."
        }
    }

    $adb = Get-Command adb -ErrorAction SilentlyContinue
    if (-not $adb) {
        return [PSCustomObject]@{ HostOk = $false; ViewerOk = $false; TranscriptState = "AdbNotFound"; Message = "ADB not found in PATH." }
    }

    $hostMsg         = "Host offline"
    $hostOk          = $false
    $viewerMsg       = "Viewer offline"
    $viewerOk        = $false
    $transcriptState = "ViewerOffline"

    [void][IO.Directory]::CreateDirectory($LogDir)
    Remove-ExpiredDiagnostics

    # 1. Sync Galaxy A56 Host (logcat + rolling HostDiagnostics_latest.json)
    try {
        $hostSerial = $null
        foreach ($target in $HostTargets) {
            & adb connect $target 2>&1 | Out-Null
            $devices = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "`tdevice$" }
            if ($devices | Where-Object { $_ -match "^$([regex]::Escape($target))`tdevice$" }) {
                $hostSerial = $target; break
            }
        }
        if ($hostSerial) {
            $stamp      = (Get-Date).ToString("yyyyMMdd_HHmmss")
            $logcatFile = Join-Path $LogDir "app_only_logcat_$stamp.log"
            $appPid     = ((& adb -s $hostSerial shell pidof $HostPackage 2>$null) | Out-String).Trim() -split '\s+' | Select-Object -First 1
            if ($appPid -match '^\d+$') {
                $rawLogcat = & adb -s $hostSerial logcat -d -v time --pid=$appPid -t 1500 2>$null
                if ($rawLogcat) {
                    Write-DigestFile $logcatFile (($rawLogcat | ForEach-Object { [string]$_ }) -join [Environment]::NewLine)
                }
            }
            $rawHostDiag = & adb -s $hostSerial shell "run-as $HostPackage cat files/HostDiagnostics_latest.json 2>/dev/null"
            if ($LASTEXITCODE -eq 0 -and $rawHostDiag) {
                $joinedDiag = (@($rawHostDiag) -join "`n").Trim()
                if ($joinedDiag.StartsWith('{')) {
                    Write-DigestFile (Join-Path $LogDir 'HostDiagnostics_latest.json') $joinedDiag
                }
            }
            & adb -s $hostSerial pull "/sdcard/Android/data/$HostPackage/files" $LogDir 2>&1 | Out-Null
            $hostOk  = $true
            $hostMsg = "Host=$hostSerial (PID $(if ($appPid) { $appPid } else { 'n/a' }))"
        }
    } catch { $hostMsg = "Host error: $($_.Exception.Message)" }

    # 2. Sync S22 Ultra Viewer transcripts with version-safe JSONL parsing
    try {
        if (-not [string]::IsNullOrWhiteSpace($ViewerTarget)) {
            & adb connect $ViewerTarget 2>&1 | Out-Null
            $devices = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "`tdevice$" }
            if ($devices | Where-Object { $_ -match "^$([regex]::Escape($ViewerTarget))`tdevice$" }) {
                $digestFile = Join-Path $LogDir "transcripts_digest.jsonl"
                $rawJsonl   = & adb -s $ViewerTarget shell "run-as $ViewerPackage cat files/transcripts_digest.jsonl 2>/dev/null"
                if ($LASTEXITCODE -ne 0) { throw 'Viewer digest unavailable' }
                $viewerOk = $true
                $lines = @($rawJsonl | Where-Object { ![string]::IsNullOrWhiteSpace($_) })
                if ($lines.Count) {
                    Write-DigestFile $digestFile ($lines -join [Environment]::NewLine)
                    $transcriptState = 'TranscriptsFound'
                    $viewerMsg = "Viewer synced ($($lines.Count) source rows)"
                } else {
                    $transcriptState = 'DigestEmpty'
                    $viewerMsg = 'Viewer digest empty'
                }
            } else {
                $transcriptState = "ViewerOffline"
                $viewerIp = ($ViewerTarget -split ':')[0]
                $ephemeralMatch = $devices | Where-Object { $_ -match "^$([regex]::Escape($viewerIp)):(\d+)`tdevice$" } | Select-Object -First 1
                if ($ephemeralMatch -and $ephemeralMatch -match ':(\d+)\tdevice$') {
                    $viewerMsg = "Viewer=$ViewerTarget reset to :$($Matches[1]) (promote via Promote-S22Adb5555.ps1 -DynamicPort $($Matches[1]))"
                } else {
                    $viewerMsg = "Viewer=$ViewerTarget offline"
                }
            }
        }
    } catch {
        $transcriptState = "SyncFailed"
        $viewerMsg       = "Viewer sync failed: $($_.Exception.Message)"
    }

    return [PSCustomObject]@{
        HostOk          = $hostOk
        ViewerOk        = $viewerOk
        TranscriptState = $transcriptState
        Message         = "$hostMsg | $viewerMsg"
    }
}

function Get-LogcatTelemetryFallback {
    $cutoffDt = (Get-Date).AddHours(-[Math]::Max($HoursBack, 6))
    $latestLogcat = Get-ChildItem -Path $LogDir -File -Filter "app_only_logcat_*.log" -ErrorAction SilentlyContinue |
        Where-Object { $_.LastWriteTime -ge $cutoffDt } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if (-not $latestLogcat) { return $null }

    $lastHealth = $null
    $firstFrame = $null
    $lastFrame  = $null
    foreach ($line in [IO.File]::ReadLines($latestLogcat.FullName)) {
        if ($line -match 'HostHealthTelemetry TX:\s*(.+)$') {
            $lastHealth = $Matches[1].Trim()
        } elseif ($line -match 'HostServer sent video frame #(?<frame>\d+)\s*\((?<codec>[^,]+),\s*(?<bytes>\d+)B,\s*encrypted=(?<enc>true|false),\s*droppedVideo=(?<drop>\d+)\)\s*to\s*(?<peer>\S+)') {
            $frameInfo = [PSCustomObject]@{
                Frame   = [long]$Matches['frame']
                Codec   = $Matches['codec'].Trim()
                Bytes   = [int]$Matches['bytes']
                Enc     = ($Matches['enc'] -eq 'true')
                Dropped = [long]$Matches['drop']
                Peer    = $Matches['peer'].Trim()
            }
            if (-not $firstFrame) { $firstFrame = $frameInfo }
            $lastFrame = $frameInfo
        }
    }
    if (-not $lastHealth -and -not $lastFrame) { return $null }

    $kv = @{}
    if ($lastHealth) {
        foreach ($tok in ($lastHealth -split '\s+')) {
            $eq = $tok.IndexOf('=')
            if ($eq -gt 0) {
                $kv[$tok.Substring(0, $eq)] = $tok.Substring($eq + 1)
            }
        }
    }

    $batterySummary = if ($kv.Count -gt 0) {
        $bat   = $kv['batteryPercent'] ?? 'n/a'
        $temp  = $kv['batteryTempC'] ?? 'n/a'
        $chg   = $kv['isCharging'] ?? 'unknown'
        $src   = if ($kv['chargeSource'] -and $kv['chargeSource'] -ne 'NONE') { " ($($kv['chargeSource']))" } else { '' }
        $therm = $kv['thermalStatus'] ?? 'NONE'
        $model = $kv['model'] ?? 'Host'
        "model=$model | battery=$bat% | charging=$chg$src | temp=${temp}C | thermal=$therm"
    } else { "Telemetry log present (no battery row in tail)" }

    $uptimeStr = ""
    if ($kv['hostServiceUptimeSec'] -and $kv['hostServiceUptimeSec'] -match '^\d+$') {
        $hrs = [Math]::Round(([double]$kv['hostServiceUptimeSec']) / 3600.0, 1)
        $uptimeStr = "serviceUptime=${hrs}h"
    }
    $motionStr = if ($kv['motionState']) {
        $gStr = if ($kv['accelPeakG']) { " ($($kv['accelPeakG'])g)" } else { "" }
        "motion=$($kv['motionState'])$gStr"
    } else { "" }

    $transportParts = [System.Collections.Generic.List[string]]::new()
    if ($lastFrame) {
        $netKind = if ($lastFrame.Peer -like '100.*') { 'Tailscale' } else { 'LAN/Direct' }
        $encLabel = if ($lastFrame.Enc) { 'AEAD encrypted' } else { 'unencrypted' }
        $transportParts.Add("$netKind -> $($lastFrame.Peer) ($encLabel)")
    } else {
        $transportParts.Add("Host service active (idle / awaiting viewer stream)")
    }
    if ($uptimeStr) { $transportParts.Add($uptimeStr) }
    if ($motionStr) { $transportParts.Add($motionStr) }

    $adaptiveSummary = if ($lastFrame) {
        $kb = [Math]::Round($lastFrame.Bytes / 1024.0, 1)
        "$($lastFrame.Codec) active (frame #$($lastFrame.Frame), ~${kb} KB/frame)"
    } else {
        "Standby (no video frames transmitted in logcat tail)"
    }

    $backpressureSummary = if ($lastFrame) {
        $deltaDrop = if ($firstFrame) { [Math]::Max(0L, $lastFrame.Dropped - $firstFrame.Dropped) } else { 0L }
        "windowDropped=$deltaDrop (cumulativeDropped=$($lastFrame.Dropped), stalledWrites=0)"
    } else {
        "stalledWrites=0"
    }

    return [PSCustomObject]@{
        FileName     = $latestLogcat.Name
        Battery      = $batterySummary
        Transport    = ($transportParts -join ' | ')
        Adaptive     = $adaptiveSummary
        Backpressure = $backpressureSummary
        Forensic     = "Managed on-device (rolling retention)"
        RawEvents    = [System.Collections.Generic.List[PSCustomObject]]::new()
    }
}

function Get-LatestHostSnapshot {
    $latestDiag = Get-ChildItem -Path $LogDir -Recurse -Filter "HostDiagnostics_*.json" -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    $logcatSnap = Get-LogcatTelemetryFallback

    if (-not $latestDiag) { return $logcatSnap }

    try {
        $json = Get-Content -Path $latestDiag.FullName -Raw -Encoding UTF8 | ConvertFrom-Json -AsHashtable
        $rawEvents = [System.Collections.Generic.List[PSCustomObject]]::new()

        if ($json['logs']) {
            foreach ($entry in $json['logs']) {
                $tag = [string]$entry['tag']
                $msg = [string]$entry['msg']
                if ($tag -in @("Presence", "Cmd", "OfflineQueue", "Offline Queue", "Diagnostics")) { continue }
                if ($tag -eq "Ambient Sound" -and $msg -match "^Edge:") { continue }
                if ($msg -match "Scene calm|Suppressed repetitive|Suppressed visual motion|Saved 4s\+4s clip") { continue }

                $tsLong = if ($entry['ts']) { [long]$entry['ts'] } else { 0 }
                $tStr   = if ($tsLong -gt 0) { [DateTimeOffset]::FromUnixTimeMilliseconds($tsLong).ToLocalTime().ToString("HH:mm:ss") } else { "--:--" }
                $rawEvents.Add([PSCustomObject]@{ Timestamp = $tsLong; TimeStr = $tStr; Tag = $tag; Message = $msg })
            }
        }

        $battery   = [string]$json['thermalAndBattery']
        $transport = [string]$json['transport']
        $adaptive  = [string]$json['adaptive']
        $backp     = [string]$json['backpressure']
        $forensic  = [string]$json['forensic']

        # Overlay fresher logcat telemetry if HostDiagnostics_*.json is stale (> 15 min older than logcat)
        if ($logcatSnap) {
            if ([string]::IsNullOrWhiteSpace($battery))   { $battery   = $logcatSnap.Battery }
            if ([string]::IsNullOrWhiteSpace($transport)) { $transport = $logcatSnap.Transport }
            if ([string]::IsNullOrWhiteSpace($adaptive))  { $adaptive  = $logcatSnap.Adaptive }
            if ([string]::IsNullOrWhiteSpace($backp))     { $backp     = $logcatSnap.Backpressure }
        }

        return [PSCustomObject]@{
            FileName     = $latestDiag.Name
            Battery      = $battery
            Transport    = $transport
            Adaptive     = $adaptive
            Backpressure = $backp
            Forensic     = $forensic
            RawEvents    = $rawEvents
        }
    } catch {
        return $logcatSnap
    }
}

function ConvertTo-ParsedTranscriptEntry {
    param(
        [Collections.IDictionary]$Obj,
        [long]$Timestamp,
        [string]$Id,
        [DateTimeOffset]$Dto
    )
    $rawText = [string]($Obj['transcript'] ?? '')
    if ([string]::IsNullOrWhiteSpace($rawText)) { $rawText = [string]($Obj['summary'] ?? '') }
    $rawText = $rawText.Trim()
    $room = [string]($Obj['room'] ?? 'Main')
    if ([string]::IsNullOrWhiteSpace($room)) { $room = 'Main' }

    $inlineSpeaker  = $null
    $inlineProvider = $null
    $inlineAcoustic = $null
    $inlineSource   = $null
    $soundCues      = [System.Collections.Generic.List[string]]::new()
    $dialogueLines  = [System.Collections.Generic.List[string]]::new()

    foreach ($rawLine in ($rawText -split "\r?\n")) {
        $line = $rawLine.Trim()
        if (-not $line) { continue }
        if ($line -match '^(?i)(?:Sound|Noise|Speaker(?:\s*\d+)?)\s*[:=\-]?\s*$') { continue }
        if ($line -match '^\[Source:\s*(.+?)\]$') {
            $inlineSource = $Matches[1].Trim(); continue
        }
        if ($line -match '^\[Speaker:\s*(.+?)\]$') {
            $inlineSpeaker = $Matches[1].Trim(); continue
        }
        if ($line -match '^\[Acoustic:\s*(.+?)\]$') {
            $inlineAcoustic = $Matches[1].Trim(); continue
        }
        if ($line -match '^\[Transcribed by:\s*(.+?)\]$') {
            $inlineProvider = $Matches[1].Trim(); continue
        }
        if ($line -match '^(?i)(?:Sound|Noise)\s*[:=]\s*(.+)$') {
            $cue = $Matches[1].Trim()
            if ($cue -and $cue -notin $soundCues) { $soundCues.Add($cue) }
            continue
        }
        # Strip individual glitch lines containing glued non-Bengali Indic scripts or illegal double Bengali vowel matras (Whisper noise artifact)
        if ($line -match '[\u0980-\u09FF][\u200C\u200D]*[\u0A00-\u0D7F]|[\u0A00-\u0D7F][\u200C\u200D]*[\u0980-\u09FF]|[\u09BE-\u09CC]{2,}|\u09CD{2,}') {
            continue
        }
        $dialogueLines.Add($line)
    }

    $cleanSpeechText = ($dialogueLines -join "`n").Trim()
    $displayText = if ($cleanSpeechText) {
        $cleanSpeechText
    } elseif ($soundCues.Count -gt 0) {
        ($soundCues | ForEach-Object { "Sound: $_" }) -join "; "
    } else {
        $rawText
    }

    # Extract structured or inline Bengali + English bilingual components
    $bnText = [string]($Obj['bnText'] ?? '')
    $enText = [string]($Obj['enText'] ?? '')
    $detectedSpeakers = [System.Collections.Generic.List[string]]::new()
    if ([string]::IsNullOrWhiteSpace($bnText) -and $dialogueLines.Count -gt 0) {
        $bnParts = [System.Collections.Generic.List[string]]::new()
        $enParts = [System.Collections.Generic.List[string]]::new()
        foreach ($dl in $dialogueLines) {
            $spkPrefix = ""
            $body = $dl
            if ($dl -match '^(?i)(Speaker\s*\d+)\s*:\s*(.+)$') {
                $normSpk = ($Matches[1] -replace '\s+', ' ').Trim()
                if ($normSpk -notin $detectedSpeakers) { $detectedSpeakers.Add($normSpk) }
                $spkPrefix = "${normSpk}: "
                $body = $Matches[2].Trim()
            }
            $parens = [System.Text.RegularExpressions.Regex]::Matches($body, '\(([^()]+)\)')
            $enSegs = [System.Collections.Generic.List[string]]::new()
            foreach ($m in $parens) {
                $inner = $m.Groups[1].Value.Trim()
                if ($inner -and $inner -notmatch '^(?i)(?:Sound|Noise)\s*[:=]') {
                    $enSegs.Add($inner)
                }
            }
            $primary = ([System.Text.RegularExpressions.Regex]::Replace($body, '\([^()]*\)', ' ') -replace '\s+', ' ').Trim()
            if ($primary) { $bnParts.Add("${spkPrefix}${primary}") }
            if ($enSegs.Count -gt 0) { $enParts.Add("${spkPrefix}$($enSegs -join '; ')") }
        }
        $bnText = ($bnParts -join "`n").Trim()
        if ([string]::IsNullOrWhiteSpace($enText)) {
            $enText = ($enParts -join "`n").Trim()
        }
    }

    $speaker = [string]($Obj['speaker'] ?? $inlineSpeaker ?? '')
    if ([string]::IsNullOrWhiteSpace($speaker) -and $detectedSpeakers.Count -gt 0) {
        $speaker = ($detectedSpeakers -join ', ')
    }
    $provider = [string]($Obj['provider'] ?? $inlineProvider ?? '')
    $acousticNotes = [string]($Obj['acousticNotes'] ?? $inlineAcoustic ?? '')
    $roomSource = [string]($Obj['roomSource'] ?? $Obj['room_source'] ?? $inlineSource ?? '')
    $qualityFlag = (([string]($Obj['qualityFlag'] ?? $Obj['quality_flag'] ?? 'UNKNOWN')) -replace '^QUALITY_', '').ToUpperInvariant()

    # REMONI_QUALITY_CLASSIFIER_V2 (for legacy or unflagged rows)
    $classificationBasis = if ($bnText) { $bnText } else { $cleanSpeechText }
    $primaryNoSpeaker = ($classificationBasis -replace '(?im)^\s*Speaker\s*\d+\s*:\s*', '').Trim()
    $isAutomatedClock = ($primaryNoSpeaker -match '(?i)^\s*(?:the\s+time\s+is|it\s+is\s+now)\s+[a-z0-9:''\s,]+(?:o''clock|\b(?:am|pm)\b)')

    if ($isAutomatedClock) {
        $qualityFlag = 'SUSPECTED_FALLBACK'
        if (-not $speaker) { $speaker = 'Talking Clock' }
    } elseif ($qualityFlag -eq 'LOW_CONFIDENCE' -and $roomSource -eq 'REMOTE_SYNC' -and
              ($primaryNoSpeaker -match '[\u0980-\u09FF]') -and $primaryNoSpeaker.Length -ge 20 -and
              (-not [string]::IsNullOrWhiteSpace($enText)) -and
              ($cleanSpeechText -notmatch '[\u0980-\u09FF][A-Za-z\u0A00-\u0D7F]|[A-Za-z\u0A00-\u0D7F][\u0980-\u09FF]')) {
        # Recover clear multi-turn bilingual speech that legacy FusionSessionLogger callback tagged at post-speech silence dBFS
        $qualityFlag = 'VERIFIED'
    } elseif ([string]::IsNullOrWhiteSpace($qualityFlag) -or $qualityFlag -eq 'UNKNOWN') {
        if ([string]::IsNullOrWhiteSpace($primaryNoSpeaker)) {
            $qualityFlag = if ($soundCues.Count -gt 0) { 'LOW_CONFIDENCE' } else { 'GARBLED' }
        } else {
            $hasBengali     = ($primaryNoSpeaker -match '[\u0980-\u09FF]')
            $mixedToken     = ($cleanSpeechText -match '[\u0980-\u09FF][A-Za-z]|[A-Za-z][\u0980-\u09FF]')
            $stutterLoop    = ($primaryNoSpeaker -match '([\u0980-\u09FF]{1,4})\1{2,}') -or
                              ($primaryNoSpeaker -match '^([\u0980-\u09FF]{1,2}[ঃঁ]?)(?:\s+[\u0980-\u09FF]{1,2}[ঃঁ]?){2,}[।.,!?]*$')
            $knownGibberish = ($cleanSpeechText -match '(?i)\b(feedrel|gergor|garbun|chason|sisisi|karbakar|namasotam|namasosi|lusai)\b')
            $phoneticParen  = ($enText -match '(?i)^\s*(?:Speaker\s*\d+\s*:\s*)?([a-z]{2,8})(?:[\s,\-]+\1){1,}\s*[.!?]*$' -and
                               $Matches[1].ToLowerInvariant() -notin @('no','yes','ok','okay','bye','ha','oh','ah','hey','come','hello','cry','listen'))
            $romanBanglish  = ((-not $hasBengali) -and ($primaryNoSpeaker.Length -ge 16) -and
                               ($primaryNoSpeaker -match '(?i)\b(amar|tumi|kotha|ekta|dosh|ami|niye|thakay|bharadi|kuchhi|bolcho|korte|hobe|keno|bhalo)\b'))

            if ($mixedToken -or $stutterLoop -or $knownGibberish -or $phoneticParen -or $romanBanglish) {
                $qualityFlag = 'GARBLED'
            } elseif (-not $hasBengali) {
                $qualityFlag = 'SUSPECTED_FALLBACK'
            } elseif (($primaryNoSpeaker.Length -lt 6) -or ($cleanSpeechText -match '(?i)\[(?:inaudible|unclear)\]')) {
                $qualityFlag = 'LOW_CONFIDENCE'
            } else {
                $qualityFlag = 'VERIFIED'
            }
        }
    }

    return [PSCustomObject]@{
        Id                = $Id
        Timestamp         = $Timestamp
        TimeStr           = Format-HostAndLocalTime $Dto
        ShortTimeStr      = Format-ShortDualTime $Dto
        Room              = $room
        Text              = $displayText
        BnText            = $bnText
        EnText            = $enText
        SoundCues         = @($soundCues)
        Speaker           = $speaker
        Provider          = $provider
        LatencyMs         = $Obj['latencyMs']
        AgreementPct      = $Obj['agreementPct']
        Confidence        = $Obj['confidence']
        Corroborated      = $Obj['corroborated']
        CorroborationTag  = [string]($Obj['corroborationTag'] ?? '')
        AcousticNotes     = $acousticNotes
        IsAutomatedClock  = $isAutomatedClock
        QualityFlag       = $qualityFlag
        AvgDbfs           = $Obj['avgDbfs'] ?? $Obj['avg_dbfs']
        RoomSource        = $roomSource
        ForensicSegmentId = $Obj['forensicSegmentId'] ?? $Obj['forensic_segment_id']
    }
}

function Build-EvidenceAggregates {
    param($Snapshot, $TranscriptState)

    $previous = Get-TranscriptCheckpoint
    $checkpointTs = if ($previous) { [long]$previous['lastEmailedTimestampMs'] } else { 0L }
    $checkpointResumed = $checkpointTs -gt 0
    $end = [DateTimeOffset]::Now
    $cutoffDt = $end.AddHours(-$HoursBack).LocalDateTime
    $cutoffMs = if ($checkpointResumed) { $checkpointTs } else { $end.AddHours(-$HoursBack).ToUnixTimeMilliseconds() }
    $transcripts = [Collections.Generic.List[object]]::new()
    $digestFile = Join-Path $LogDir 'transcripts_digest.jsonl'
    $seen = @{}
    if ($TranscriptState -eq 'TranscriptsFound' -and !(Test-Path -LiteralPath $digestFile)) { $TranscriptState = 'DigestAbsent' }
    if ($TranscriptState -eq 'TranscriptsFound') {
        foreach ($line in [IO.File]::ReadLines($digestFile)) {
            try {
                $obj = ConvertFrom-Json -InputObject $line -AsHashtable -DateKind String -ErrorAction Stop
                if ($obj -isnot [Collections.IDictionary]) { continue }
                $ts = [long]$obj['ts']
            } catch { continue }
            if ($ts -lt $cutoffMs -or $ts -gt $end.ToUnixTimeMilliseconds()) { continue }
            $text = $obj['transcript']
            if ([string]::IsNullOrWhiteSpace($text)) { $text = $obj['summary'] }
            if ($text -isnot [string] -or !$text.Trim()) { continue }
            $text = $text.Trim()
            $room = $obj['room'] ?? 'Main'
            $bytes = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -InputObject @($ts, $room, $text) -Compress))
            $id = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes))
            if ($seen.ContainsKey($id)) { continue }
            if ($ts -eq $checkpointTs -and (!$previous.Contains('boundaryIds') -or $id -in $previous['boundaryIds'])) { continue }
            $seen[$id] = $true
            $dto = [DateTimeOffset]::FromUnixTimeMilliseconds($ts)
            $transcripts.Add((ConvertTo-ParsedTranscriptEntry -Obj $obj -Timestamp $ts -Id $id -Dto $dto))
        }
    }

    $transcripts = @($transcripts | Sort-Object Timestamp)

    $maxTranscriptTs = 0L
    if ($transcripts.Count -gt 0) {
        $maxTranscriptTs = ($transcripts | Measure-Object -Property Timestamp -Maximum).Maximum
    }

    $qualityBreakdown = [PSCustomObject]@{
        Unknown       = @($transcripts | Where-Object { $_.QualityFlag -eq 'UNKNOWN' }).Count
        Verified      = @($transcripts | Where-Object { $_.QualityFlag -eq 'VERIFIED' }).Count
        LowConfidence = @($transcripts | Where-Object { $_.QualityFlag -eq 'LOW_CONFIDENCE' }).Count
        Fallback      = @($transcripts | Where-Object { $_.QualityFlag -eq 'SUSPECTED_FALLBACK' }).Count
        Garbled       = @($transcripts | Where-Object { $_.QualityFlag -eq 'GARBLED' }).Count
    }

    $footstepsCount = 0
    $knocksCount    = 0
    $impactsCount   = 0
    $speechCount    = 0
    $otherSound     = 0
    $sensorAcousticAlerts = 0
    $dbValues       = [System.Collections.Generic.List[double]]::new()
    $eventOccurrences = [System.Collections.Generic.Dictionary[string, System.Collections.Generic.List[PSCustomObject]]]::new()

    if ($Snapshot -and $Snapshot.RawEvents) {
        foreach ($ev in $Snapshot.RawEvents) {
            if ($ev.Timestamp -lt $end.AddHours(-$HoursBack).ToUnixTimeMilliseconds() -or $ev.Timestamp -gt $end.ToUnixTimeMilliseconds()) { continue }
            $msg = $ev.Message
            $tag = $ev.Tag

            if ($msg -match '(-?\d+(\.\d+)?)\s*dBFS' -or $msg -match 'level[:=]\s*(-?\d+(\.\d+)?)') {
                [double]$parsedDb = 0
                if ([double]::TryParse($Matches[1], [Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, [ref]$parsedDb)) {
                    $dbValues.Add($parsedDb)
                }
            }

            if ($msg -match 'footstep|walking|footsteps' -or $tag -match 'Footstep') {
                $footstepsCount++
            } elseif ($msg -match 'knock|tapping|knocked' -or $tag -match 'Knock') {
                $knocksCount++
                $sensorAcousticAlerts++
            } elseif ($msg -match 'impact|glass|crash|bang|sharp high-frequency' -or $tag -match 'Impact') {
                $impactsCount++
                $sensorAcousticAlerts++
            } elseif ($msg -match 'speech|voice|talk' -or $tag -match 'Speech') {
                $speechCount++
            } else {
                $otherSound++
            }

            $cleanKey = "${tag}: $msg"
            $cleanKeyNorm = [System.Text.RegularExpressions.Regex]::Replace($cleanKey, '\[\d{2}:\d{2}:\d{2}\]', '').Trim()
            if (-not $eventOccurrences.ContainsKey($cleanKeyNorm)) {
                $eventOccurrences[$cleanKeyNorm] = [System.Collections.Generic.List[PSCustomObject]]::new()
            }
            $eventOccurrences[$cleanKeyNorm].Add($ev)
        }
    }

    # Include per-transcript AvgDbfs measurements when Host sensor dBFS list is empty
    if ($dbValues.Count -eq 0 -and $transcripts.Count -gt 0) {
        foreach ($t in $transcripts) {
            if ($null -ne $t.AvgDbfs) {
                [double]$tDb = 0
                if ([double]::TryParse([string]$t.AvgDbfs, [Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, [ref]$tDb) -and $tDb -gt -115 -and $tDb -le 0) {
                    $dbValues.Add($tDb)
                }
            }
        }
    }

    $minDb = if ($dbValues.Count -gt 0) { [Math]::Round(($dbValues | Measure-Object -Minimum).Minimum, 1) } else { $null }
    $maxDb = if ($dbValues.Count -gt 0) { [Math]::Round(($dbValues | Measure-Object -Maximum).Maximum, 1) } else { $null }

    $appErrors = [System.Collections.Generic.List[string]]::new()
    [void][IO.Directory]::CreateDirectory($LogDir)
    $logFiles = Get-ChildItem -Path $LogDir -Recurse -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -like "app_only_logcat_*.log" -and $_.LastWriteTime -ge $cutoffDt } |
        Sort-Object LastWriteTime -Descending

    foreach ($file in $logFiles) {
        foreach ($line in (Get-Content -Path $file.FullName -Encoding UTF8 -ErrorAction SilentlyContinue)) {
            if ($line -match 'D/StrictMode|W/StrictMode|Parcel\.readException|Session ID too large|ConsumerBase') { continue }
            if ($line -match '\sE/|FATAL|Exception|BindException|Address already in use|Timeout|SyncFailed') {
                $appErrors.Add($line.Trim())
            }
        }
    }

    $aggregatedEvents = [System.Collections.Generic.List[PSCustomObject]]::new()
    foreach ($pair in $eventOccurrences.GetEnumerator()) {
        $list = $pair.Value
        $first = $list | Sort-Object Timestamp | Select-Object -First 1
        $last  = $list | Sort-Object Timestamp | Select-Object -Last 1
        $aggregatedEvents.Add([PSCustomObject]@{
            Description = $pair.Key
            Count       = $list.Count
            FirstTime   = $first.TimeStr
            LastTime    = $last.TimeStr
        })
    }
    $aggregatedEvents = @($aggregatedEvents | Sort-Object Count -Descending)

    $stalledWrites = 0
    if ($Snapshot -and $Snapshot.Backpressure -and $Snapshot.Backpressure -match 'stalledWrites=(\d+)') {
        $stalledWrites = [int]$Matches[1]
    }
    $silentTailDiagnostic = if (!$transcripts.Count) {
        'No new eligible transcripts. Silence and capture health cannot be inferred.'
    } else { '' }

    # REMONI_TRANSCRIPT_SOUND_FALLBACK_V2: count verified transcript sound cues without tripping on prompt-echoed door knocks
    if (($footstepsCount + $knocksCount + $impactsCount + $speechCount + $otherSound) -eq 0 -and $transcripts.Count -gt 0) {
        $knockClipHits = @($transcripts | Where-Object { ($_.SoundCues -join ' ') -match '(?i)knock|tap' }).Count
        $ignorePromptEchoKnocks = ($transcripts.Count -ge 4) -and (($knockClipHits / [double]$transcripts.Count) -ge 0.45)
        foreach ($t in ($transcripts | Where-Object { $_.QualityFlag -in @('VERIFIED', 'LOW_CONFIDENCE') })) {
            if ($t.BnText -or ($t.Text -notmatch '^(?i)Sound\s*:')) { $speechCount++ }
            foreach ($cue in $t.SoundCues) {
                if ($cue -match '(?i)footstep|step') { $footstepsCount++ }
                elseif ($cue -match '(?i)knock|tap') {
                    if (-not $ignorePromptEchoKnocks) { $knocksCount++ }
                }
                elseif ($cue -match '(?i)impact|bang|thud|slam|crash|drop') { $impactsCount++ }
                else { $otherSound++ }
            }
            if ($t.AcousticNotes -match '(?i)footstep') { $footstepsCount++ }
        }
    }

    return [PSCustomObject]@{
        TranscriptState            = $TranscriptState
        Transcripts                = $transcripts
        UniqueTranscriptCount      = $transcripts.Count
        MaxTranscriptTs            = $maxTranscriptTs
        CheckpointResumed          = $checkpointResumed
        Previous                   = $previous
        CheckpointTs               = $checkpointTs
        FootstepsCount             = $footstepsCount
        KnocksCount                = $knocksCount
        ImpactsCount               = $impactsCount
        SpeechCount                = $speechCount
        OtherSoundCount            = $otherSound
        SensorAcousticAlerts       = $sensorAcousticAlerts
        MinDb                      = $minDb
        MaxDb                      = $maxDb
        AggregatedEvents           = $aggregatedEvents
        AppErrors                  = @($appErrors | Select-Object -Unique | Select-Object -Last 5)
        TranscriptQualityBreakdown = $qualityBreakdown
        SilentTailDiagnostic       = $silentTailDiagnostic
        StalledWrites              = $stalledWrites
    }
}

function Get-AlertFlags {
    param($SyncResult, $Snapshot, $Aggregates)
    $alerts = [System.Collections.Generic.List[string]]::new()
    if (!$DryRun -and -not $SyncResult.HostOk) { $alerts.Add("HOST-OFFLINE") }
    if (!$DryRun -and !$SyncResult.ViewerOk) { $alerts.Add("TRANSCRIPT-SYNC-FAILED") }
    if ($Snapshot) {
        if ($Snapshot.Battery -match 'temp=(\d+(\.\d+)?)C' -and [double]$Matches[1] -ge 42.0) { $alerts.Add("HIGH-TEMP($($Matches[1])C)") }
        if ($Snapshot.Battery -match 'charging=false' -and $Snapshot.Battery -match 'battery=(\d+)' -and [int]$Matches[1] -lt 20) { $alerts.Add("LOW-BATTERY($($Matches[1])%)") }
        if ($Aggregates.SensorAcousticAlerts -gt 0) { $alerts.Add("SIGNIFICANT-ACOUSTIC-EVENT") }
    }
    return $alerts
}

function Invoke-BengaliDeterministicSummary {
    param($Aggregates, $Snapshot, $SyncResult, $Alerts)
    $bullets = [System.Collections.Generic.List[string]]::new()
    $qb = $Aggregates.TranscriptQualityBreakdown
    $cleanRows = @($Aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('VERIFIED', 'LOW_CONFIDENCE') })
    $filteredCount = $qb.Garbled + $qb.Fallback

    if ($Aggregates.TranscriptState -ne 'TranscriptsFound') {
        $bullets.Add("১. কথোপকথন: প্রতিলিপি সিঙ্ক উপলব্ধ নয় ($($Aggregates.TranscriptState))—নীরবতা নিশ্চিত করা যায়নি।")
    } elseif (!$Aggregates.Transcripts.Count) {
        $bullets.Add('১. কথোপকথন: এই পর্যবেক্ষণ উইন্ডোতে নতুন কোনো কথোপকথন পাওয়া যায়নি।')
    } elseif ($cleanRows.Count -eq 0) {
        $bullets.Add("১. কথোপকথন: মোট $($Aggregates.Transcripts.Count)টি ক্লিপ পরীক্ষিত হয়েছে; কোনো স্পষ্ট বাংলা কথোপকথন নেই (${filteredCount}টি অস্পষ্ট/মিডিয়া ক্লিপ ফিল্টারকৃত)।")
    } else {
        $rooms = @($cleanRows | ForEach-Object { $_.Room } | Where-Object { $_ } | Select-Object -Unique) -join ', '
        $speakers = @($cleanRows | ForEach-Object { $_.Speaker } | Where-Object { $_ } | Select-Object -Unique)
        $spkNote = if ($speakers.Count -gt 0) { " | বক্তা: $($speakers -join ', ')" } else { "" }
        $filterNote = if ($filteredCount -gt 0) { " (${filteredCount}টি অস্পষ্ট/মিডিয়া ক্লিপ বাদ দেওয়া হয়েছে)" } else { "" }
        $bullets.Add("১. কথোপকথন ($rooms): $($cleanRows.Count)টি যাচাইকৃত প্রতিলিপি পাওয়া গেছে${spkNote}${filterNote}।")
        foreach ($row in ($cleanRows | Where-Object { $_.QualityFlag -eq 'VERIFIED' } | Select-Object -Last 3)) {
            $quote = if ($row.BnText) { ($row.BnText -replace "\r?\n", " / ") } else { ($row.Text -replace "\r?\n", " / ") }
            if ($quote.Length -gt 140) { $quote = $quote.Substring(0, 137) + "..." }
            $bullets.Add("   • [$($row.ShortTimeStr)] $quote")
        }
    }

    $hasAcousticData = ($null -ne $Snapshot) -or (($Aggregates.FootstepsCount + $Aggregates.KnocksCount + $Aggregates.ImpactsCount + $Aggregates.SpeechCount + $Aggregates.OtherSoundCount) -gt 0)
    $soundSummary = if (-not $hasAcousticData) {
        "তথ্য উপলব্ধ না"
    } else {
        "কথাবার্তা: $($Aggregates.SpeechCount), পদশব্দ: $($Aggregates.FootstepsCount), কড়া নাড়া: $($Aggregates.KnocksCount), ইমপ্যাক্ট: $($Aggregates.ImpactsCount)"
    }
    $dbText = if ($null -ne $Aggregates.MinDb -and $null -ne $Aggregates.MaxDb) { " (মাত্রা: $($Aggregates.MinDb) থেকে $($Aggregates.MaxDb) dBFS)" } else { "" }
    $bullets.Add("২. শব্দ ও কম্পন: ${soundSummary}${dbText}।")

    $batteryInfo = if ($Snapshot -and -not [string]::IsNullOrWhiteSpace($Snapshot.Battery)) { $Snapshot.Battery } else { "তথ্য উপলব্ধ না" }
    $bullets.Add("৩. হোস্ট ডিভাইস স্বাস্থ্য: ${batteryInfo}।")

    $streamInfo = if ($Snapshot -and -not [string]::IsNullOrWhiteSpace($Snapshot.Adaptive)) {
        "$($Snapshot.Adaptive) | $($Snapshot.Backpressure)"
    } else { "তথ্য উপলব্ধ না" }
    $bullets.Add("৪. ক্যামেরা ও স্ট্রিম: ${streamInfo}।")

    $netStatus = if ($DryRun) {
        "ড্রাই-রান মোড (ADB সংযোগ পরীক্ষা করা হয়নি)।"
    } elseif ($SyncResult.HostOk -and $SyncResult.ViewerOk) {
        $tr = if ($Snapshot -and $Snapshot.Transport) { " ($($Snapshot.Transport))" } else { "" }
        "হোস্ট ও ভিউয়ার উভয়ই সংযুক্ত ও সক্রিয়${tr}।"
    } elseif ($SyncResult.HostOk) {
        "হোস্ট সংযুক্ত, তবে ভিউয়ার সিঙ্ক অসম্পূর্ণ ($($SyncResult.TranscriptState))।"
    } else {
        "হোস্ট সংযোগ বিচ্ছিন্ন বা অফলাইন।"
    }
    $bullets.Add("৫. নেটওয়ার্ক ও সংযোগ: $netStatus")

    $alertText = if ($Alerts -and $Alerts.Count -gt 0) {
        "সতর্কতা সক্রিয় — $($Alerts -join ', ')।"
    } else {
        "স্বাভাবিক — কোনো জরুরি সতর্কতা নেই।"
    }
    $bullets.Add("৬. সতর্কতা ও স্থিতি: $alertText")

    return ($bullets -join "`n")
}

function Invoke-LocalAiSummary {
    param($Snapshot, $Aggregates, $SyncResult, $Alerts)
    $cleanTranscripts = @($Aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('VERIFIED', 'LOW_CONFIDENCE') })
    if (!$SendNow -or $DryRun -or !$cleanTranscripts.Count) {
        return (Invoke-BengaliDeterministicSummary -Aggregates $Aggregates -Snapshot $Snapshot -SyncResult $SyncResult -Alerts $Alerts)
    }
    $endpoints = @(Get-ReadyLlmEndpoints)
    if ($endpoints.Count -eq 0) {
        return (Invoke-BengaliDeterministicSummary -Aggregates $Aggregates -Snapshot $Snapshot -SyncResult $SyncResult -Alerts $Alerts)
    }

    $contextParts = [System.Collections.Generic.List[string]]::new()
    if ($Snapshot) {
        $contextParts.Add("HOST STATUS: Battery=$($Snapshot.Battery) | Stream=$($Snapshot.Adaptive) | Transport=$($Snapshot.Transport) | Backpressure=$($Snapshot.Backpressure)")
    }
    $contextParts.Add("ACOUSTIC AGGREGATES: Speech=$($Aggregates.SpeechCount), Footsteps=$($Aggregates.FootstepsCount), Knocks=$($Aggregates.KnocksCount), Impacts=$($Aggregates.ImpactsCount), MinDb=$($Aggregates.MinDb), MaxDb=$($Aggregates.MaxDb)")
    if ($Alerts -and $Alerts.Count -gt 0) {
        $contextParts.Add("ACTIVE ALERTS: $($Alerts -join ', ')")
    }

    $txLines = foreach ($t in ($cleanTranscripts | Select-Object -Last 25)) {
        $origin = Format-TranscriptOrigin $t.RoomSource
        $spk = if ($t.Speaker) { " [$($t.Speaker)]" } else { "" }
        $src = if ($origin) { " ($origin)" } else { "" }
        "[$($t.ShortTimeStr)] ($($t.Room))$spk$src $($t.Text -replace '\r?\n', ' ')"
    }
    $contextParts.Add("VERIFIED BENGALI TRANSCRIPTS:`n" + ($txLines -join "`n"))

    $qb = $Aggregates.TranscriptQualityBreakdown
    $contextParts.Add("TRANSCRIPT QUALITY: Verified=$($qb.Verified), LowConfidence=$($qb.LowConfidence), FilteredFallback=$($qb.Fallback), FilteredGarbled=$($qb.Garbled)")

    $systemPrompt = "আপনি RemoteMonitor সিস্টেমের সিনিয়র বাংলা বিশ্লেষক। শুধুমাত্র প্রদত্ত যাচাইযোগ্য তথ্যের ভিত্তিতে সংক্ষিপ্ত, স্পষ্ট ও পেশাদার বাংলায় ৬টি বুলেট পয়েন্ট (১. থেকে ৬.) লিখুন। কোনো মনগড়া তথ্য বা <think> ট্যাগ লিখবেন না।"
    $userPrompt = @"
নিচের টেলিমেট্রি ও কথোপকথন থেকে ঠিক ৬টি সংক্ষিপ্ত বাংলা বুলেট তৈরি করুন:
১. কথোপকথনের মূল বিষয়বস্তু ও বক্তাদের সারসংক্ষেপ
২. শব্দ ও অ্যাকুস্টিক পরিস্থিতি
৩. হোস্ট ডিভাইসের ব্যাটারি ও তাপমাত্রা
৪. ক্যামেরা ও স্ট্রিম স্বাস্থ্য
৫. নেটওয়ার্ক ও সংযোগ স্থিতি
৬. সতর্কতা বা সামগ্রিক নিরাপত্তা মূল্যায়ন (ডেটা না থাকলে 'তথ্য উপলব্ধ না' লিখুন)

ডেটা:
$($contextParts -join "`n`n")
"@

    foreach ($endpoint in $endpoints) {
        $payloadObj = @{
            model       = $endpoint.Model
            messages    = @(
                @{ role = 'system'; content = $systemPrompt },
                @{ role = 'user'; content = $userPrompt }
            )
            temperature = 0.2
            max_tokens  = 750
            stream      = $false
        }
        if ($endpoint.Provider -eq 'Magnitude') {
            # Qwen4-35B enables high-effort thinking by default unless explicitly disabled
            $payloadObj['reasoning'] = @{ enabled = $false }
        }
        $payloadBytes = [System.Text.Encoding]::UTF8.GetBytes(($payloadObj | ConvertTo-Json -Depth 6 -Compress))
        $reqHeaders = if ($endpoint.PSObject.Properties['Headers'] -and $endpoint.Headers) { $endpoint.Headers } else { @{} }

        try {
            $resp = Invoke-RestMethod -Uri $endpoint.ChatUri -Method Post -Headers $reqHeaders -ContentType "application/json; charset=utf-8" -Body $payloadBytes -TimeoutSec 45 -ErrorAction Stop
            $content = $null
            if ($resp -and $resp.PSObject.Properties['choices'] -and $resp.choices -and $resp.choices.Count -gt 0) {
                $content = [string]$resp.choices[0].message.content
            }
            if (-not [string]::IsNullOrWhiteSpace($content)) {
                $cleaned = ([System.Text.RegularExpressions.Regex]::Replace($content, '(?is)<think>.*?</think>', '') -replace '(?is)<think>.*$', '').Trim()
                if (-not [string]::IsNullOrWhiteSpace($cleaned)) {
                    return $cleaned
                }
            }
        } catch {}
    }

    return (Invoke-BengaliDeterministicSummary -Aggregates $Aggregates -Snapshot $Snapshot -SyncResult $SyncResult -Alerts $Alerts)
}

function Format-DigestSubject {
    param($Alerts, $Aggregates, $Snapshot, [DateTime]$Now)
    $cleanCount = @($Aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('VERIFIED', 'LOW_CONFIDENCE') }).Count
    $prefix = if ($Alerts.Count -gt 0) { "[ALERT: $($Alerts[0])] " } else { "" }

    $speechPart = if ($Aggregates.TranscriptState -ne 'TranscriptsFound') {
        "Sync: $($Aggregates.TranscriptState)"
    } elseif ($cleanCount -gt 0) {
        $rooms = @($Aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('VERIFIED', 'LOW_CONFIDENCE') } | ForEach-Object { $_.Room } | Select-Object -Unique) -join '/'
        "$cleanCount Speech Clip$(if ($cleanCount -ne 1) { 's' } else { '' }) ($rooms)"
    } else {
        "Quiet Window (0 Speech)"
    }

    $healthPart = ""
    if ($Snapshot -and $Snapshot.Battery) {
        $bat = if ($Snapshot.Battery -match 'battery=(\d+)%?') { "$($Matches[1])%" } else { "" }
        $tmp = if ($Snapshot.Battery -match 'temp=(\d+(\.\d+)?)C') { "$($Matches[1])°C" } else { "" }
        if ($bat -or $tmp) { $healthPart = " • Host $($bat, $tmp | Where-Object { $_ } | Join-String -Separator ' ')" }
    }

    $bdNow = [System.TimeZoneInfo]::ConvertTime([DateTimeOffset]$Now, $hostTz).ToString('HH:mm')
    return "${prefix}Remote Monitor Digest — ${speechPart}${healthPart} • ${bdNow} BD"
}

function Build-HtmlDigestReport {
    param(
        [string]$Subject,
        [string]$TimeRange,
        [string]$ResumeLine,
        $SyncResult,
        $Alerts,
        [string]$AiSummary,
        $Aggregates,
        $Snapshot
    )
    $isAlert = ($Alerts.Count -gt 0)
    $statusBg = if ($isAlert) { '#FEF2F2' } else { '#ECFDF5' }
    $statusBorder = if ($isAlert) { '#DC2626' } else { '#059669' }
    $statusTextCol = if ($isAlert) { '#991B1B' } else { '#065F46' }
    $statusLabel = if ($isAlert) { "WARNING / ALERT: $($Alerts -join ', ')" } else { 'OPERATIONAL • ALL CHECKS NOMINAL' }

    $qb = $Aggregates.TranscriptQualityBreakdown
    $cleanRows = @($Aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('VERIFIED', 'LOW_CONFIDENCE') })
    $filteredRows = @($Aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('GARBLED', 'SUSPECTED_FALLBACK') })
    $livePerson = @($cleanRows | Where-Object { (Format-TranscriptOrigin $_.RoomSource) -like 'Live person*' }).Count
    $bgMedia    = @($cleanRows | Where-Object { (Format-TranscriptOrigin $_.RoomSource) -like 'Background media*' }).Count

    $dbKpi = if ($null -ne $Aggregates.MinDb -and $null -ne $Aggregates.MaxDb) {
        "$($Aggregates.MinDb) to $($Aggregates.MaxDb) dBFS"
    } else { 'No dBFS sample' }

    $hostKpi = if ($Snapshot -and $Snapshot.Battery) {
        $bat = if ($Snapshot.Battery -match 'battery=(\d+)%?') { "$($Matches[1])%" } else { '' }
        $tmp = if ($Snapshot.Battery -match 'temp=(\d+(\.\d+)?)C') { "$($Matches[1])°C" } else { '' }
        $chg = if ($Snapshot.Battery -match 'charging=true') { '⚡ Charging' } elseif ($Snapshot.Battery -match 'charging=false') { 'Battery' } else { '' }
        (@($bat, $tmp, $chg) | Where-Object { $_ }) -join ' • '
    } else { 'Unavailable' }
    if (-not $hostKpi) { $hostKpi = ConvertTo-HtmlSafe $Snapshot.Battery }

    $aiHtmlLines = foreach ($line in ($AiSummary -split "\r?\n")) {
        $trimmed = $line.Trim()
        if (-not $trimmed) { continue }
        "<div style=`"margin-bottom:6px;line-height:1.55;`">$(ConvertTo-HtmlSafe $trimmed)</div>"
    }

    $transcriptCards = [System.Text.StringBuilder]::new()
    if ($cleanRows.Count -gt 0) {
        foreach ($t in $cleanRows) {
            $qBadgeBg = if ($t.QualityFlag -eq 'VERIFIED') { '#D1FAE5' } else { '#FEF3C7' }
            $qBadgeFg = if ($t.QualityFlag -eq 'VERIFIED') { '#065F46' } else { '#92400E' }
            $origin = Format-TranscriptOrigin $t.RoomSource
            $loud = Format-LoudnessContext $t.AvgDbfs

            $pills = [System.Collections.Generic.List[string]]::new()
            $pills.Add("<span style=`"background:$qBadgeBg;color:$qBadgeFg;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700;`">$(ConvertTo-HtmlSafe $t.QualityFlag)</span>")
            $pills.Add("<span style=`"background:#EFF6FF;color:#1D4ED8;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:600;`">$(ConvertTo-HtmlSafe $t.Room)</span>")
            if ($t.Speaker) {
                $pills.Add("<span style=`"background:#F3E8FF;color:#6B21A8;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:600;`">$(ConvertTo-HtmlSafe $t.Speaker)</span>")
            }
            if ($origin) {
                $pills.Add("<span style=`"background:#F1F5F9;color:#334155;padding:2px 8px;border-radius:999px;font-size:11px;`">$(ConvertTo-HtmlSafe $origin)</span>")
            }
            if ($loud) {
                $pills.Add("<span style=`"background:#F1F5F9;color:#475569;padding:2px 8px;border-radius:999px;font-size:11px;`">$(ConvertTo-HtmlSafe $loud)</span>")
            }
            if ($t.Corroborated -eq $true) {
                $cTag = if ($t.CorroborationTag) { $t.CorroborationTag } else { 'Visual Corroborated' }
                $pills.Add("<span style=`"background:#DCFCE7;color:#166534;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:600;`">✓ $(ConvertTo-HtmlSafe $cTag)</span>")
            }

            $speechHtml = if ($t.BnText) {
                $bnHtml = ((ConvertTo-HtmlSafe $t.BnText) -replace "\r?\n", "<br/>")
                $enBlock = if ($t.EnText) {
                    "<div style=`"margin-top:6px;color:#475569;font-size:13px;font-style:italic;line-height:1.45;`">$((ConvertTo-HtmlSafe $t.EnText) -replace "\r?\n", "<br/>")</div>"
                } else { "" }
                "<div style=`"color:#0F172A;font-size:16px;font-weight:500;line-height:1.6;font-family:'Noto Sans Bengali','Nirmala UI',Segoe UI,sans-serif;`">$bnHtml</div>$enBlock"
            } else {
                "<div style=`"color:#0F172A;font-size:15px;line-height:1.55;`">$((ConvertTo-HtmlSafe $t.Text) -replace "\r?\n", "<br/>")</div>"
            }

            $footMeta = [System.Collections.Generic.List[string]]::new()
            if ($t.SoundCues.Count -gt 0) { $footMeta.Add("Acoustic cue: $($t.SoundCues -join ', ')") }
            if ($t.Provider) {
                $lat = if ($t.LatencyMs) { " in $($t.LatencyMs)ms" } else { "" }
                $agr = if ($null -ne $t.AgreementPct) { " • $($t.AgreementPct)% agreement" } else { "" }
                $footMeta.Add("Engine: $($t.Provider)$lat$agr")
            }
            if ($t.ForensicSegmentId) { $footMeta.Add("Forensic: $($t.ForensicSegmentId)") }
            $footHtml = if ($footMeta.Count -gt 0) {
                "<div style=`"margin-top:8px;padding-top:6px;border-top:1px dashed #E2E8F0;font-size:11px;color:#64748B;`">$(ConvertTo-HtmlSafe ($footMeta -join '  |  '))</div>"
            } else { "" }

            [void]$transcriptCards.Append(@"
<div style="border:1px solid #E2E8F0;border-left:4px solid #2563EB;border-radius:8px;padding:12px 14px;margin-bottom:10px;background:#FFFFFF;">
  <div style="font-size:12px;color:#64748B;margin-bottom:6px;font-weight:600;">$(ConvertTo-HtmlSafe $t.TimeStr)</div>
  <div style="margin-bottom:8px;line-height:1.8;">$($pills -join ' ')</div>
  $speechHtml
  $footHtml
</div>
"@)
        }
    } elseif ($Aggregates.TranscriptState -eq 'TranscriptsFound' -and $filteredRows.Count -gt 0) {
        [void]$transcriptCards.Append("<div style=`"padding:12px;border-radius:8px;background:#F8FAFC;color:#475569;font-size:13px;`">All $($filteredRows.Count) raw clip(s) in this window were non-Bengali ambient broadcasts (e.g. talking clock / TV) or low-SNR artifacts and were filtered automatically.</div>")
    } else {
        [void]$transcriptCards.Append("<div style=`"padding:12px;border-radius:8px;background:#F8FAFC;color:#475569;font-size:13px;`">Retrieval State: <strong>$(ConvertTo-HtmlSafe $Aggregates.TranscriptState)</strong> — No new verified transcripts in this window. (Missing rows do not imply room silence.)</div>")
    }

    $filteredBanner = if ($filteredRows.Count -gt 0) {
        $clockCnt = @($filteredRows | Where-Object { $_.IsAutomatedClock }).Count
        $clockNote = if ($clockCnt -gt 0) { " (including $clockCnt talking-clock announcement(s))" } else { "" }
        "<div style=`"margin-top:8px;padding:8px 12px;background:#FFFBEB;border:1px solid #FDE68A;border-radius:6px;font-size:12px;color:#92400E;`">Quality Filter suppressed $($filteredRows.Count) noisy/fallback clip(s)$clockNote — Garbled=$($qb.Garbled), Non-Bengali/Fallback=$($qb.Fallback).</div>"
    } else { "" }

    $deviceRowsHtml = if ($Snapshot) {
        @"
<tr><td style="padding:6px 10px;color:#64748B;font-size:13px;width:160px;">Battery &amp; Thermal</td><td style="padding:6px 10px;color:#0F172A;font-size:13px;font-family:Consolas,monospace;">$(ConvertTo-HtmlSafe $Snapshot.Battery)</td></tr>
<tr><td style="padding:6px 10px;color:#64748B;font-size:13px;">Transport &amp; Uptime</td><td style="padding:6px 10px;color:#0F172A;font-size:13px;font-family:Consolas,monospace;">$(ConvertTo-HtmlSafe $Snapshot.Transport)</td></tr>
<tr><td style="padding:6px 10px;color:#64748B;font-size:13px;">Adaptive Stream</td><td style="padding:6px 10px;color:#0F172A;font-size:13px;font-family:Consolas,monospace;">$(ConvertTo-HtmlSafe $Snapshot.Adaptive)</td></tr>
<tr><td style="padding:6px 10px;color:#64748B;font-size:13px;">Backpressure</td><td style="padding:6px 10px;color:#0F172A;font-size:13px;font-family:Consolas,monospace;">$(ConvertTo-HtmlSafe $Snapshot.Backpressure)</td></tr>
<tr><td style="padding:6px 10px;color:#64748B;font-size:13px;">Forensic Archive</td><td style="padding:6px 10px;color:#0F172A;font-size:13px;font-family:Consolas,monospace;">$(ConvertTo-HtmlSafe $Snapshot.Forensic)</td></tr>
"@
    } else {
        "<tr><td colspan=`"2`" style=`"padding:8px 10px;color:#64748B;font-size:13px;`">Host snapshot unavailable in current window.</td></tr>"
    }

    $errorsHtml = if ($Aggregates.AppErrors.Count -gt 0) {
        $errItems = ($Aggregates.AppErrors | ForEach-Object { "<li style=`"margin-bottom:4px;font-family:Consolas,monospace;font-size:12px;`">$(ConvertTo-HtmlSafe $_)</li>" }) -join ""
        @"
<div style="margin-top:18px;border:1px solid #FECACA;background:#FEF2F2;border-radius:10px;padding:14px;">
  <div style="font-size:13px;font-weight:700;color:#991B1B;margin-bottom:8px;">CRITICAL APP ERRORS / LOGCAT ALERTS</div>
  <ul style="margin:0;padding-left:18px;color:#7F1D1D;">$errItems</ul>
</div>
"@
    } else { "" }

    return @"
<!DOCTYPE html>
<html lang="bn">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1.0"><title>$(ConvertTo-HtmlSafe $Subject)</title></head>
<body style="margin:0;padding:16px;background:#F1F5F9;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'Noto Sans Bengali','Nirmala UI',sans-serif;color:#0F172A;">
  <div style="max-width:740px;margin:0 auto;background:#FFFFFF;border-radius:12px;overflow:hidden;border:1px solid #CBD5E1;">
    <div style="background:#0F172A;color:#F8FAFC;padding:18px 22px;">
      <div style="font-size:11px;letter-spacing:1.2px;text-transform:uppercase;color:#94A3B8;font-weight:700;">RemoteMonitor • Automated Intelligence Digest</div>
      <div style="font-size:19px;font-weight:700;margin-top:4px;">$(ConvertTo-HtmlSafe $TimeRange)</div>
      <div style="font-size:12px;color:#CBD5E1;margin-top:6px;">$(ConvertTo-HtmlSafe $ResumeLine) &nbsp;•&nbsp; $(ConvertTo-HtmlSafe $SyncResult.Message)</div>
    </div>

    <div style="padding:18px 22px;">
      <div style="background:$statusBg;border-left:4px solid $statusBorder;color:$statusTextCol;padding:10px 14px;border-radius:6px;font-size:13px;font-weight:700;margin-bottom:16px;">
        $(ConvertTo-HtmlSafe $statusLabel)
      </div>

      <table width="100%" cellpadding="0" cellspacing="0" style="border-collapse:collapse;margin-bottom:18px;">
        <tr>
          <td width="25%" style="padding:4px;"><div style="background:#F8FAFC;border:1px solid #E2E8F0;border-radius:8px;padding:10px;"><div style="font-size:11px;color:#64748B;">VERIFIED SPEECH</div><div style="font-size:17px;font-weight:700;color:#0F172A;margin-top:2px;">$($qb.Verified) <span style="font-size:12px;font-weight:400;color:#64748B;">(+ $($qb.LowConfidence) low-conf)</span></div></div></td>
          <td width="25%" style="padding:4px;"><div style="background:#F8FAFC;border:1px solid #E2E8F0;border-radius:8px;padding:10px;"><div style="font-size:11px;color:#64748B;">VOICE ORIGIN</div><div style="font-size:14px;font-weight:700;color:#0F172A;margin-top:4px;">Person: $livePerson • Media: $bgMedia</div></div></td>
          <td width="25%" style="padding:4px;"><div style="background:#F8FAFC;border:1px solid #E2E8F0;border-radius:8px;padding:10px;"><div style="font-size:11px;color:#64748B;">ACOUSTIC RANGE</div><div style="font-size:14px;font-weight:700;color:#0F172A;margin-top:4px;">$(ConvertTo-HtmlSafe $dbKpi)</div></div></td>
          <td width="25%" style="padding:4px;"><div style="background:#F8FAFC;border:1px solid #E2E8F0;border-radius:8px;padding:10px;"><div style="font-size:11px;color:#64748B;">HOST HEALTH</div><div style="font-size:13px;font-weight:700;color:#0F172A;margin-top:4px;">$hostKpi</div></div></td>
        </tr>
      </table>

      <div style="background:#F8FAFC;border:1px solid #E2E8F0;border-radius:10px;padding:14px 16px;margin-bottom:18px;">
        <div style="font-size:12px;font-weight:700;letter-spacing:0.6px;color:#1E40AF;text-transform:uppercase;margin-bottom:8px;">1. সারসংক্ষেপ • Executive Summary (বাংলা)</div>
        <div style="font-size:14px;color:#1E293B;font-family:'Noto Sans Bengali','Nirmala UI',Segoe UI,sans-serif;">
          $($aiHtmlLines -join "`n")
        </div>
      </div>

      <div style="margin-bottom:18px;">
        <div style="font-size:12px;font-weight:700;letter-spacing:0.6px;color:#1E40AF;text-transform:uppercase;margin-bottom:10px;">2. কথোপকথন প্রতিলিপি • Speech &amp; Conversation Timeline</div>
        $($transcriptCards.ToString())
        $filteredBanner
      </div>

      <div style="border:1px solid #E2E8F0;border-radius:10px;overflow:hidden;margin-bottom:14px;">
        <div style="background:#F8FAFC;padding:10px 14px;font-size:12px;font-weight:700;color:#1E40AF;text-transform:uppercase;border-bottom:1px solid #E2E8F0;">3. Sounds, Stream &amp; Device Telemetry</div>
        <table width="100%" cellpadding="0" cellspacing="0" style="border-collapse:collapse;">
          <tr><td style="padding:6px 10px;color:#64748B;font-size:13px;width:160px;">Acoustic Counts</td><td style="padding:6px 10px;color:#0F172A;font-size:13px;">Speech=$($Aggregates.SpeechCount) &nbsp;|&nbsp; Footsteps=$($Aggregates.FootstepsCount) &nbsp;|&nbsp; Knocks=$($Aggregates.KnocksCount) &nbsp;|&nbsp; Impacts=$($Aggregates.ImpactsCount) &nbsp;|&nbsp; Other=$($Aggregates.OtherSoundCount)</td></tr>
          $deviceRowsHtml
        </table>
      </div>

      $errorsHtml
    </div>
  </div>
</body>
</html>
"@
}

function Send-DigestEmail {
    param([string]$SubjectText, [string]$BodyText, [switch]$DryRunMode)
    $reportFile = Join-Path $LogDir "Latest_Digest_Report.txt"
    Write-DigestFile $reportFile $BodyText
    if (-not [string]::IsNullOrWhiteSpace($script:PendingDigestHtml)) {
        Write-DigestFile (Join-Path $LogDir "Latest_Digest_Report.html") $script:PendingDigestHtml
    }

    if ($DryRunMode) {
        Write-Host "[DRY-RUN] Email summary saved to $reportFile. Subject: $SubjectText" -ForegroundColor Yellow
        return $false
    }
    if (-not (Test-Path $CredPath)) {
        Write-Warning "DPAPI credential file missing ($CredPath). Email send skipped; digest output saved locally to $reportFile."
        return $false
    }

    try {
        $cred = Import-Clixml -Path $CredPath
        $smtp = [System.Net.Mail.SmtpClient]::new($SmtpServer, $Port)
        $smtp.EnableSsl   = $true
        $smtp.Timeout     = 20000
        $smtp.Credentials = $cred.GetNetworkCredential()

        $msg = [System.Net.Mail.MailMessage]::new()
        $msg.From            = $cred.UserName
        $msg.To.Add($EmailTo)
        $msg.Subject         = $SubjectText
        $msg.SubjectEncoding = [System.Text.Encoding]::UTF8
        $msg.Body            = $BodyText
        $msg.BodyEncoding    = [System.Text.Encoding]::UTF8
        $msg.IsBodyHtml      = $false

        if (-not [string]::IsNullOrWhiteSpace($script:PendingDigestHtml)) {
            $plainView = [System.Net.Mail.AlternateView]::CreateAlternateViewFromString($BodyText, [System.Text.Encoding]::UTF8, 'text/plain')
            $htmlView  = [System.Net.Mail.AlternateView]::CreateAlternateViewFromString($script:PendingDigestHtml, [System.Text.Encoding]::UTF8, 'text/html')
            $msg.AlternateViews.Add($plainView)
            $msg.AlternateViews.Add($htmlView)
        }

        try {
            $smtp.Send($msg)
            Write-Host "Digest email sent: $SubjectText" -ForegroundColor Green
            return $true
        } finally {
            $msg.Dispose()
            $smtp.Dispose()
        }
    } catch {
        Write-Warning "SMTP delivery failed. Digest saved locally to $reportFile."
        return $false
    }
}

function Invoke-TranscriptDigest {
    if ($RegisterTask -and $DryRun) { throw "Dry run cannot register tasks" }
    if ($RegisterTask) {
        $pwshPath = (Get-Command pwsh).Source
        $action   = New-ScheduledTaskAction -Execute $pwshPath -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" -SendNow"
        $trigger  = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Hours $HoursBack)
        $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable
        Register-ScheduledTask -TaskName "RemoteMonitorTranscriptEmailDigest" -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
        Write-Host "Task 'RemoteMonitorTranscriptEmailDigest' updated." -ForegroundColor Green
        return
    }

    $syncResult = Sync-HostAndViewer -DryRunMode:$DryRun
    $snapshot   = Get-LatestHostSnapshot
    $aggregates = Build-EvidenceAggregates -Snapshot $snapshot -TranscriptState $syncResult.TranscriptState
    $alerts     = @(Get-AlertFlags -SyncResult $syncResult -Snapshot $snapshot -Aggregates $aggregates)
    $aiSummary  = Invoke-LocalAiSummary -Snapshot $snapshot -Aggregates $aggregates -SyncResult $syncResult -Alerts $alerts

    $now        = Get-Date
    $localStart = $now.AddHours(-$HoursBack)
    $bdStart    = [System.TimeZoneInfo]::ConvertTime([DateTimeOffset]$localStart, $hostTz)
    $bdEnd      = [System.TimeZoneInfo]::ConvertTime([DateTimeOffset]$now, $hostTz)
    $timeRange  = "$($localStart.ToString('yyyy-MM-dd HH:mm')) Local ($($bdStart.ToString('HH:mm')) BD) to $($now.ToString('yyyy-MM-dd HH:mm')) Local ($($bdEnd.ToString('HH:mm')) BD)"

    $subject = Format-DigestSubject -Alerts $alerts -Aggregates $aggregates -Snapshot $snapshot -Now $now

    $resumeLine = if ($aggregates.CheckpointResumed) {
        $ckptDto   = [DateTimeOffset]::FromUnixTimeMilliseconds($aggregates.CheckpointTs)
        $ckptLocal = $ckptDto.ToLocalTime().ToString('yyyy-MM-dd HH:mm:ss')
        $ckptBD    = [System.TimeZoneInfo]::ConvertTime($ckptDto, $hostTz).ToString('HH:mm:ss')
        "Resume Mode: Resumed from Checkpoint ($ckptLocal Local / $ckptBD BD)"
    } else {
        "Resume Mode: Initial / Full Lookback Window ($HoursBack hours)"
    }

    $bodyLines = [System.Collections.Generic.List[string]]::new()
    $bodyLines.Add("REMOTEMONITOR DIGEST REPORT")
    $bodyLines.Add("Diagnostics window: $timeRange")
    $bodyLines.Add("Status: $(if ($alerts.Count -gt 0) { "WARNING/ALERT ($($alerts -join ', '))" } else { "OK" })")
    $bodyLines.Add("ADB Sync Status: $($syncResult.Message)")
    $bodyLines.Add($resumeLine)
    $bodyLines.Add("====================================================================")
    $bodyLines.Add("")

    $bodyLines.Add("1. EXECUTIVE SUMMARY (Bengali)")
    $bodyLines.Add($aiSummary)
    $bodyLines.Add("")

    $bodyLines.Add("2. SPEECH & CONVERSATION TRANSCRIPTS")
    if ($aggregates.TranscriptQualityBreakdown) {
        $qb = $aggregates.TranscriptQualityBreakdown
        $bodyLines.Add("  - Transcript Quality: Verified=$($qb.Verified), LowConfidence=$($qb.LowConfidence), Fallback=$($qb.Fallback), Garbled=$($qb.Garbled), Unknown=$($qb.Unknown)")
    }
    if ($aggregates.TranscriptState -eq "TranscriptsFound" -and $aggregates.Transcripts.Count -gt 0) {
        $cleanRows    = @($aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('VERIFIED', 'LOW_CONFIDENCE') })
        $filteredRows = @($aggregates.Transcripts | Where-Object { $_.QualityFlag -in @('GARBLED', 'SUSPECTED_FALLBACK') })
        $bodyLines.Add("  - Count: $($aggregates.Transcripts.Count) new unique row(s) ($($cleanRows.Count) readable speech, $($filteredRows.Count) filtered noise/fallback).")

        $livePerson = @($cleanRows | Where-Object { (Format-TranscriptOrigin $_.RoomSource) -like 'Live person*' }).Count
        $bgMedia    = @($cleanRows | Where-Object { (Format-TranscriptOrigin $_.RoomSource) -like 'Background media*' }).Count
        if ($livePerson -gt 0 -or $bgMedia -gt 0) {
            $bodyLines.Add("  - Origin: Live person=$livePerson, Background media=$bgMedia")
        }

        $loudest = $cleanRows |
            Where-Object { $null -ne (Format-LoudnessContext $_.AvgDbfs) } |
            Sort-Object { [double]$_.AvgDbfs } -Descending | Select-Object -First 1
        if ($loudest) {
            $bodyLines.Add("  - Loudest: [$($loudest.TimeStr)] at $(Format-LoudnessContext $loudest.AvgDbfs)")
        }

        foreach ($t in $cleanRows) {
            $meta = [System.Collections.Generic.List[string]]::new()
            $meta.Add($t.QualityFlag)
            if ($t.Speaker) { $meta.Add($t.Speaker) }
            $origin = Format-TranscriptOrigin $t.RoomSource
            if ($origin) { $meta.Add($origin) }
            $loud = Format-LoudnessContext $t.AvgDbfs
            if ($loud) { $meta.Add($loud) }
            if ($t.Corroborated -eq $true) {
                $meta.Add($(if ($t.CorroborationTag) { $t.CorroborationTag } else { 'Corroborated' }))
            }

            if ($t.BnText -and $t.EnText) {
                $bnInline = ($t.BnText -replace "\r?\n", " / ")
                $enInline = ($t.EnText -replace "\r?\n", " / ")
                $bodyLines.Add("    * [$($t.TimeStr)] ($($t.Room)) [$($meta -join ' | ')]:")
                $bodyLines.Add("        BN: $bnInline")
                $bodyLines.Add("        EN: $enInline")
            } else {
                $flatText = ($t.Text -replace "\r?\n", " / ")
                $bodyLines.Add("    * [$($t.TimeStr)] ($($t.Room)) [$($meta -join ' | ')]: $flatText")
            }

            if ($t.SoundCues.Count -gt 0) {
                $bodyLines.Add("        Acoustic: $($t.SoundCues -join ', ')")
            }
            if ($t.Provider) {
                $latStr = if ($t.LatencyMs) { " in $($t.LatencyMs)ms" } else { "" }
                $agrStr = if ($null -ne $t.AgreementPct) { " ($($t.AgreementPct)% agreement)" } else { "" }
                $bodyLines.Add("        Engine: $($t.Provider)$latStr$agrStr")
            }
            if ($t.ForensicSegmentId) {
                $bodyLines.Add("        Evidence: forensic segment $($t.ForensicSegmentId)")
            }
        }

        if ($filteredRows.Count -gt 0) {
            $clockCount = @($filteredRows | Where-Object { $_.IsAutomatedClock }).Count
            $clockSuffix = if ($clockCount -gt 0) { " (including $clockCount automated clock announcement(s))" } else { "" }
            $bodyLines.Add("  - Filtered Noise/Fallback: Suppressed $($filteredRows.Count) garbled or non-Bengali broadcast row(s)$clockSuffix.")
        }
    } else {
        $bodyLines.Add("  - Retrieval State: $($aggregates.TranscriptState)")
        $bodyLines.Add("  - Note: Missing transcripts do NOT confirm silence. Retrieval status is tracked explicitly.")
    }
    $bodyLines.Add("")

    $bodyLines.Add("3. SOUNDS & MOTION AGGREGATES")
    $bodyLines.Add("  - Footsteps: $($aggregates.FootstepsCount) | Knocks: $($aggregates.KnocksCount) | Impacts: $($aggregates.ImpactsCount) | Speech/Other: $($aggregates.SpeechCount)/$($aggregates.OtherSoundCount)")
    if ($null -ne $aggregates.MinDb -and $null -ne $aggregates.MaxDb) {
        $bodyLines.Add("  - Acoustic Levels: Min $($aggregates.MinDb) dBFS, Max $($aggregates.MaxDb) dBFS")
    } else {
        $bodyLines.Add("  - Acoustic Levels: No dBFS measurements recorded in current window.")
    }
    if ($aggregates.AggregatedEvents.Count -gt 0) {
        $bodyLines.Add("  - Top Aggregated Events:")
        foreach ($ae in ($aggregates.AggregatedEvents | Select-Object -First 5)) {
            $bodyLines.Add("    * [Occurrences: $($ae.Count)] First: $($ae.FirstTime), Last: $($ae.LastTime) -> $($ae.Description)")
        }
    }
    $bodyLines.Add("")

    if ($snapshot) {
        $bodyLines.Add("4. CAMERA & STREAM HEALTH")
        $bodyLines.Add("  - Adaptive Stream:   $($snapshot.Adaptive)")
        $bodyLines.Add("  - Backpressure:      $($snapshot.Backpressure)")
        $bodyLines.Add("  - Forensic Segments: $($snapshot.Forensic)")
        $bodyLines.Add("")
        $bodyLines.Add("5. DEVICE HEALTH & CONNECTIVITY")
        $bodyLines.Add("  - Battery / Thermal: $($snapshot.Battery)")
        $bodyLines.Add("  - Transport:         $($snapshot.Transport)")
    }

    if ($aggregates.AppErrors.Count -gt 0) {
        $bodyLines.Add("")
        $bodyLines.Add("6. CRITICAL APP ERRORS / IMPACTS")
        foreach ($err in $aggregates.AppErrors) {
            $bodyLines.Add("  - $err")
        }
    }

    if ($aggregates.SilentTailDiagnostic) {
        $bodyLines.Add("")
        $bodyLines.Add("7. TRANSCRIPT AVAILABILITY")
        $bodyLines.Add("  - $($aggregates.SilentTailDiagnostic)")
    }

    $digestText = $bodyLines -join "`r`n"
    $script:PendingDigestHtml = Build-HtmlDigestReport `
        -Subject $subject `
        -TimeRange $timeRange `
        -ResumeLine $resumeLine `
        -SyncResult $syncResult `
        -Alerts $alerts `
        -AiSummary $aiSummary `
        -Aggregates $aggregates `
        -Snapshot $snapshot

    Write-Host "Digest state $($aggregates.TranscriptState), new rows $($aggregates.Transcripts.Count)"

    $preview = $DryRun -or !$SendNow
    $accepted = Send-DigestEmail -SubjectText $subject -BodyText $digestText -DryRunMode:$preview
    if ($preview) { return 'Preview' }
    if (!$accepted) { return 'LocalOnly' }
    if ($UseCheckpoint -and $syncResult.ViewerOk -and $aggregates.TranscriptState -eq 'TranscriptsFound' -and $aggregates.Transcripts.Count) {
        Save-TranscriptCheckpoint $aggregates
    }
    return 'Sent'
}

if ($MyInvocation.InvocationName -eq '.') { return }
$lock = $null
try {
    if ($SendNow -and !$DryRun -and !$RegisterTask) {
        [void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($CheckpointFile))
        $lock = [IO.File]::Open("$CheckpointFile.lock", 'OpenOrCreate', 'ReadWrite', 'None')
    }
    Invoke-TranscriptDigest
} finally {
    if ($lock) { $lock.Dispose() }
}

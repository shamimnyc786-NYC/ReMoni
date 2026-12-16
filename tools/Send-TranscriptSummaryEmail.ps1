# Send-TranscriptSummaryEmail.ps1
# Production RemoteMonitor digest:
# - Pulls Host diagnostics from Galaxy A56 (100.80.120.118:5555)
# - Pulls real Bengali transcripts (files/transcripts_digest.jsonl) from S22 Viewer (100.83.234.40:5555)
# - Supports resume checkpointing (.transcript_email_checkpoint.json) to resume from last emailed transcript
# - Summarizes with local Ollama (hermes3:8b) or deterministic aggregate fallback
param (
    [string]$EmailTo         = "Shamimnyc786@gmail.com",
    [string]$SmtpServer      = "smtp.gmail.com",
    [int]$Port               = 587,
    [string]$CredPath        = (Join-Path $PSScriptRoot ".smtp_cred.xml"),
    [string[]]$HostTargets   = @("100.80.120.118:5555"),
    [string]$ViewerTarget    = "100.83.234.40:5555",
    [string]$HostPackage     = "com.shamim.remotemonitor",
    [string]$ViewerPackage   = "com.shamim.remotemonitor.viewer",
    [string]$OllamaUrl       = "http://127.0.0.1:11434/api/generate",
    [string]$OllamaModel     = "qwen35-9b-32k:latest",
    [ValidateRange(1,8760)][int]$HoursBack          = 2,
    [int]$RetentionDays      = 7,
    [string]$HostTimeZoneId   = "Bangladesh Standard Time",
    [string]$CheckpointFile  = (Join-Path $PSScriptRoot "state\.transcript_email_checkpoint.json"),
    [switch]$ResetCheckpoint,
    [switch]$UseCheckpoint   = $true,
    [switch]$SendNow,
    [switch]$DryRun,
    [string]$LogDir = (Join-Path $PSScriptRoot "../logs"),
    [switch]$RegisterTask
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = $OutputEncoding = [Text.UTF8Encoding]::new($false)
$hostTz = [TimeZoneInfo]::FindSystemTimeZoneById($HostTimeZoneId)
$CheckpointFile = [IO.Path]::GetFullPath($CheckpointFile, $PWD.Path)
$LogDir = [IO.Path]::GetFullPath($LogDir, $PWD.Path)

function Format-HostAndLocalTime {
    param([DateTimeOffset]$Dto)
    $localStr = $Dto.ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss")
    $hostStr  = [System.TimeZoneInfo]::ConvertTime($Dto, $hostTz).ToString("yyyy-MM-dd HH:mm:ss")
    return "$localStr (Local / BD $hostStr)"
}

# Maps a digest RoomSource token (e.g. "NEAR_FIELD:LIVE_PERSON", "BG_MEDIA", "REMOTE_SYNC")
# to a short human origin tag so the reader can tell a person in the room from TV/radio.
function Format-TranscriptOrigin([string]$RoomSource) {
    if ([string]::IsNullOrWhiteSpace($RoomSource)) { return $null }
    $src = $RoomSource.Trim()
    $distance, $origin = ($src -split ':', 2)
    if (-not $origin) { $origin = $distance; $distance = '' }
    $originLabel = switch -regex ($origin.Trim().ToUpperInvariant()) {
        'LIVE_PERSON|FOREGROUND|SPEAKER' { 'Live person' }
        'BG_MEDIA|MEDIA|TV|RADIO'        { 'Background media (TV/radio)' }
        'REMOTE_SYNC'                    { 'Remote-synced' }
        default                          { $origin.Trim() }
    }
    $distanceLabel = switch -regex ($distance.Trim().ToUpperInvariant()) {
        'NEAR_FIELD|NEAR' { 'near' }
        'MID_ROOM|MID'    { 'mid-room' }
        'FAR_FIELD|FAR'   { 'distant' }
        default           { '' }
    }
    if ($distanceLabel) { "$originLabel, $distanceLabel" } else { $originLabel }
}

# Formats a dBFS loudness value into "-31.4 dBFS (normal speech)" style context.
function Format-LoudnessContext($AvgDbfs) {
    if ($null -eq $AvgDbfs) { return $null }
    [double]$db = 0
    if (-not [double]::TryParse([string]$AvgDbfs, [Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, [ref]$db)) { return $null }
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
        lastEmailedTimestampMs = $ts
        totalTranscriptsEmailed = $total
        boundaryIds = $ids
        updatedAt = [DateTimeOffset]::UtcNow.ToString('o')
    }
    Write-DigestFile $CheckpointFile ($record | ConvertTo-Json)
}

function Ensure-OllamaRunning {
    try {
        if (![uri]::IsWellFormedUriString($OllamaUrl, 'Absolute') -or !([uri]$OllamaUrl).IsLoopback) { return $false }
        if (Test-NetConnection -ComputerName 127.0.0.1 -Port 1339 -InformationLevel Quiet -WarningAction SilentlyContinue) { return $false }
        $resp = Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/tags" -TimeoutSec 1 -ErrorAction Stop
        return ($OllamaModel -in @($resp.models | ForEach-Object name))
    }
    catch {
        return $false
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

    $hostMsg        = "Host offline"
    $hostOk         = $false
    $viewerMsg      = "Viewer offline"
    $viewerOk       = $false
    $transcriptState = "ViewerOffline"

    # 1. Sync Galaxy A56 Host
    try {
        $hostSerial = $null
        foreach ($target in $HostTargets) {
            & adb connect $target 2>&1 | Out-Null
            $devices = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "	device$" }
            if ($devices | Where-Object { $_ -match "^$([regex]::Escape($target))	device$" }) {
                $hostSerial = $target; break
            }
        }
        if ($hostSerial) {
            $stamp      = (Get-Date).ToString("yyyyMMdd_HHmmss")

# REMONI_LOGS_DIR_GUARD
New-Item -ItemType Directory -Path 'E:\Workspaces\ReMoni\logs' -Force | Out-Null
            $logcatFile = Join-Path $logDir "app_only_logcat_$stamp.log"
            $appPid     = (& adb -s $hostSerial shell pidof $HostPackage 2>$null).Trim() -split '\s+' | Select-Object -First 1
            if ($appPid -match '^\d+$') {
                $rawLogcat = & adb -s $hostSerial logcat -d -v time --pid=$appPid -t 1500 2>$null
                if ($rawLogcat) { $rawLogcat | Set-Content -Path $logcatFile -Encoding UTF8 }
            }
            & adb -s $hostSerial pull "/sdcard/Android/data/$HostPackage/files" $logDir 2>&1 | Out-Null
            $hostOk  = $true
            $hostMsg = "Host=$hostSerial (PID $appPid)"
        }
    } catch { $hostMsg = "Host error: $($_.Exception.Message)" }

    # 2. Sync S22 Ultra Viewer transcripts with version-safe JSONL parsing & deduplication
    try {
        if (-not [string]::IsNullOrWhiteSpace($ViewerTarget)) {
            & adb connect $ViewerTarget 2>&1 | Out-Null
            $devices = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "	device$" }
            if ($devices | Where-Object { $_ -match "^$([regex]::Escape($ViewerTarget))	device$" }) {
                $digestFile = Join-Path $logDir "transcripts_digest.jsonl"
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
                $viewerMsg       = "Viewer=$ViewerTarget offline"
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

function Get-LatestHostSnapshot {
    $latestDiag = Get-ChildItem -Path $logDir -Recurse -Filter "HostDiagnostics_*.json" -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if (-not $latestDiag) { return $null }

    try {
        $json   = Get-Content -Path $latestDiag.FullName -Raw -Encoding UTF8 | ConvertFrom-Json -AsHashtable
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

        return [PSCustomObject]@{
            FileName     = $latestDiag.Name
            Battery      = [string]$json['thermalAndBattery']
            Transport    = [string]$json['transport']
            Adaptive     = [string]$json['adaptive']
            Backpressure = [string]$json['backpressure']
            Forensic     = [string]$json['forensic']
            RawEvents    = $rawEvents
        }
    } catch { return $null }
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
    $digestFile = Join-Path $logDir 'transcripts_digest.jsonl'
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
            $bytes = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -InputObject @($ts,$room,$text) -Compress))
            $id = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes))
            if ($seen.ContainsKey($id)) { continue }
            if ($ts -eq $checkpointTs -and (!$previous.Contains('boundaryIds') -or $id -in $previous['boundaryIds'])) { continue }
            $seen[$id] = $true
            $dto = [DateTimeOffset]::FromUnixTimeMilliseconds($ts)
            $transcripts.Add([pscustomobject]@{
                Id = $id
                Timestamp = $ts
                TimeStr = Format-HostAndLocalTime $dto
                Room = $room
                Text = $text
                QualityFlag = (($obj['qualityFlag'] ?? $obj['quality_flag'] ?? 'UNKNOWN') -replace '^QUALITY_', '')
                AvgDbfs = $obj['avgDbfs'] ?? $obj['avg_dbfs']
                RoomSource = $obj['roomSource'] ?? $obj['room_source']
                ForensicSegmentId = $obj['forensicSegmentId'] ?? $obj['forensic_segment_id']
            })
        }
    }

    $transcripts = @($transcripts | Sort-Object Timestamp)

    $maxTranscriptTs = 0L
    if ($transcripts.Count -gt 0) {
        $maxTranscriptTs = ($transcripts | Measure-Object -Property Timestamp -Maximum).Maximum
    }

    # REMONI_QUALITY_CLASSIFIER_V1
    foreach ($t in $transcripts) {
        # Strip dangling truncated "Sound" / "Sound:" tail lines
        $cleanedLines = @($t.Text -split "\r?\n" | Where-Object { $_ -notmatch '^\s*Sound\s*:?\s*$' })
        if ($cleanedLines.Count -gt 0) { $t.Text = ($cleanedLines -join "`n").Trim() }
        if ([string]::IsNullOrWhiteSpace($t.QualityFlag) -or ($t.QualityFlag -ieq 'UNKNOWN')) {
            $speechLines = @($t.Text -split "\r?\n" | Where-Object { $_.Trim() -and ($_ -notmatch '^\s*Sound\s*:') })
            $speechText  = ($speechLines -join " ").Trim()
            if ([string]::IsNullOrWhiteSpace($speechText)) {
                $t.QualityFlag = 'VERIFIED'
            } else {
                $hasBengali      = ($speechText -match '[\u0980-\u09FF]')
                $mixedToken      = ($speechText -match '[\u0980-\u09FF][A-Za-z]|[A-Za-z][\u0980-\u09FF]')
                $stutterLoop     = ($speechText -match '([\u0980-\u09FF]{1,2})\1{2,}')
                $knownGibberish  = ($speechText -match '(?i)\b(feedrel|gergor|garbun|chason|sisisi)\b')
                $romanBanglish   = ((-not $hasBengali) -and ($speechText.Length -ge 30) -and ($speechText -match '(?i)\b(amar|tumi|kotha|ekta|dosh|ami|niye|thakay|bharadi|kuchhi)\b'))
                if ($mixedToken -or $stutterLoop -or $knownGibberish -or $romanBanglish) {
                    $t.QualityFlag = 'GARBLED'
                } elseif (($speechText.Length -lt 18) -or ($speechText -match '(?i)\[inaudible\]')) {
                    $t.QualityFlag = 'LOW_CONFIDENCE'
                } else {
                    $t.QualityFlag = 'VERIFIED'
                }
            }
        }
    }

    $qualityBreakdown = [PSCustomObject]@{
        Unknown = @($transcripts | Where-Object QualityFlag -eq UNKNOWN).Count
        Verified      = @($transcripts | Where-Object { $_.QualityFlag -in @("VERIFIED","verified") }).Count
        LowConfidence = @($transcripts | Where-Object { $_.QualityFlag -in @("LOW_CONFIDENCE","low_confidence") }).Count
        Fallback      = @($transcripts | Where-Object { $_.QualityFlag -in @("SUSPECTED_FALLBACK","QUALITY_SUSPECTED_FALLBACK","suspected_fallback") }).Count
        Garbled       = @($transcripts | Where-Object { $_.QualityFlag -in @("GARBLED","QUALITY_GARBLED","garbled") }).Count
    }

    $footstepsCount = 0
    $knocksCount    = 0
    $impactsCount   = 0
    $speechCount    = 0
    $otherSound     = 0
    $dbValues       = [System.Collections.Generic.List[double]]::new()
    $eventOccurrences = [System.Collections.Generic.Dictionary[string, System.Collections.Generic.List[PSCustomObject]]]::new()

    if ($Snapshot -and $Snapshot.RawEvents) {
        foreach ($ev in $Snapshot.RawEvents) {
            if ($ev.Timestamp -lt $end.AddHours(-$HoursBack).ToUnixTimeMilliseconds() -or $ev.Timestamp -gt $end.ToUnixTimeMilliseconds()) { continue }
            $msg = $ev.Message
            $tag = $ev.Tag

            if ($msg -match '(-?\d+(\.\d+)?)\s*dBFS' -or $msg -match 'level[:=]\s*(-?\d+(\.\d+)?)') {
                [double]$parsedDb = 0
                if ([double]::TryParse($matches[1], [Globalization.NumberStyles]::Float, [cultureinfo]::InvariantCulture, [ref]$parsedDb)) {
                    $dbValues.Add($parsedDb)
                }
            }

            if ($msg -match 'footstep|walking|footsteps' -or $tag -match 'Footstep') {
                $footstepsCount++
            } elseif ($msg -match 'knock|tapping|knocked' -or $tag -match 'Knock') {
                $knocksCount++
            } elseif ($msg -match 'impact|glass|crash|bang|sharp high-frequency' -or $tag -match 'Impact') {
                $impactsCount++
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

    $minDb = if ($dbValues.Count -gt 0) { ($dbValues | Measure-Object -Minimum).Minimum } else { $null }
    $maxDb = if ($dbValues.Count -gt 0) { ($dbValues | Measure-Object -Maximum).Maximum } else { $null }

    $appErrors = [System.Collections.Generic.List[string]]::new()
    # REMONI_LOGS_DIR_GUARD
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
    $logFiles = Get-ChildItem -Path $logDir -Recurse -File -ErrorAction SilentlyContinue |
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
        $stalledWrites = [int]$matches[1]
    }
    $silentTailDiagnostic = if (!$transcripts.Count) {
        'No new eligible transcripts. Silence and capture health cannot be inferred.'
    } else { '' }

    # REMONI_TRANSCRIPT_SOUND_FALLBACK_V1
    if (($footstepsCount + $knocksCount + $impactsCount + $speechCount + $otherSound) -eq 0 -and $transcripts.Count -gt 0) {
        foreach ($t in $transcripts) {
            foreach ($tl in @($t.Text -split "\r?\n")) {
                $s = $tl.Trim()
                if (-not $s) { continue }
                if ($s -match '(?i)^Sound\s*:\s*(.+)$') {
                    $cue = $Matches[1]
                    if ($cue -match '(?i)footstep|step') { $footstepsCount++ }
                    elseif ($cue -match '(?i)knock|tap') { $knocksCount++ }
                    elseif ($cue -match '(?i)impact|bang|thud|slam|crash|drop') { $impactsCount++ }
                    else { $otherSound++ }
                } elseif ($s -match '(?i)^Speaker\s*\d*\s*:') {
                    $speechCount++
                }
            }
        }
    }

    return [PSCustomObject]@{
        TranscriptState            = $TranscriptState
        Transcripts               = $transcripts
        UniqueTranscriptCount     = $transcripts.Count
        MaxTranscriptTs           = $maxTranscriptTs
        CheckpointResumed         = $checkpointResumed
        Previous = $previous
        CheckpointTs              = $checkpointTs
        FootstepsCount            = $footstepsCount
        KnocksCount               = $knocksCount
        ImpactsCount              = $impactsCount
        SpeechCount               = $speechCount
        OtherSoundCount           = $otherSound
        MinDb                     = $minDb
        MaxDb                     = $maxDb
        AggregatedEvents          = $aggregatedEvents
        AppErrors                 = @($appErrors | Select-Object -Unique | Select-Object -Last 5)
        TranscriptQualityBreakdown = $qualityBreakdown
        SilentTailDiagnostic      = $silentTailDiagnostic
        StalledWrites             = $stalledWrites
    }
}

function Get-AlertFlags {
    param($SyncResult, $Snapshot, $Aggregates)
    $alerts = [System.Collections.Generic.List[string]]::new()
    if (!$DryRun -and -not $SyncResult.HostOk) { $alerts.Add("HOST-OFFLINE") }
    if (!$DryRun -and !$SyncResult.ViewerOk) { $alerts.Add("TRANSCRIPT-SYNC-FAILED") }
    if ($Snapshot) {
        if ($Snapshot.Battery -match 'temp=(\d+(\.\d+)?)C' -and [double]$matches[1] -ge 42.0) { $alerts.Add("HIGH-TEMP($($matches[1])C)") }
        if ($Snapshot.Battery -match 'charging=false' -and $Snapshot.Battery -match 'battery=(\d+)' -and [int]$matches[1] -lt 20) { $alerts.Add("LOW-BATTERY($($matches[1])%)") }
        if ($Aggregates.ImpactsCount -gt 0 -or $Aggregates.KnocksCount -gt 0) { $alerts.Add("SIGNIFICANT-ACOUSTIC-EVENT") }
    }
    return $alerts
}

function Invoke-BengaliDeterministicSummary {
    param($Aggregates, $Snapshot, $SyncResult)
    $bullets = [System.Collections.Generic.List[string]]::new()

    if ($Aggregates.TranscriptState -ne 'TranscriptsFound') {
        $bullets.Add('১. কথোপকথনের তথ্য পাওয়া যায়নি। নীরবতা নিশ্চিত করা যায়নি।')
    } elseif (!$Aggregates.Transcripts.Count) {
        $bullets.Add('১. এই সময়ে নতুন কোনো প্রতিলিপি পাওয়া যায়নি।')
    } else {
        $bullets.Add("১. নতুন প্রতিলিপির সংখ্যা $($Aggregates.Transcripts.Count)।")
        foreach ($row in ($Aggregates.Transcripts | Where-Object QualityFlag -eq 'VERIFIED' | Select-Object -Last 2)) {
            $bullets.Add("   $($row.Text)")
        }
    }

    # Sound & motion analysis with severity assessment
    $hasAcousticData = ($null -ne $Snapshot) -or (($Aggregates.FootstepsCount + $Aggregates.KnocksCount + $Aggregates.ImpactsCount + $Aggregates.SpeechCount + $Aggregates.OtherSoundCount) -gt 0); $soundSummary = if (-not $hasAcousticData) { "তথ্য পাওয়া যায়নি" } else { "পদশব্দ: $($Aggregates.FootstepsCount), কড়া নাড়া: $($Aggregates.KnocksCount), ইমপ্যাক্ট: $($Aggregates.ImpactsCount)" }
    $dbText = if ($null -ne $Aggregates.MinDb -and $null -ne $Aggregates.MaxDb) { "অ্যাম্বিয়েন্ট লেভেল $($Aggregates.MinDb) থেকে $($Aggregates.MaxDb) dBFS।" } else { "" }
    $bullets.Add("২. শব্দ ও কম্পন: $soundSummary। $dbText")

    # Host health with battery & thermal state assessment
    $batteryInfo = if ($Snapshot) { $Snapshot.Battery } else { "তথ্য উপলব্ধ নয়" }
    $bullets.Add("৩. হোস্ট ডিভাইস স্বাস্থ্য: ব্যাটারি ও তাপমাত্রা অবস্থা - $batteryInfo।")

    # Camera & stream health with quality assessment
    $streamInfo = if ($Snapshot) { $Snapshot.Adaptive } else { "স্ট্রিম তথ্য নেই" }
    $bullets.Add("৪. ক্যামেরা ও স্ট্রিম: $streamInfo।")

    # Network status with connectivity assessment
    $netStatus = if ($DryRun) { "সংযোগ পরীক্ষা করা হয়নি।" } elseif ($SyncResult.HostOk) { "হোস্ট সংযুক্ত ও সক্রিয়।" } else { "হোস্ট সংযোগ বিচ্ছিন্ন বা অফলাইন।" }
    $bullets.Add("৫. নেটওয়ার্ক ও সংযোগ: $netStatus")

    return ($bullets -join "`n")
}

function Invoke-OllamaSummary {
    param($Snapshot, $Aggregates, $SyncResult)
    if (!$SendNow -or $DryRun -or !$Aggregates.Transcripts.Count -or !(Ensure-OllamaRunning)) {
        return (Invoke-BengaliDeterministicSummary -Aggregates $Aggregates -Snapshot $Snapshot -SyncResult $SyncResult)
    }

    $contextParts = [System.Collections.Generic.List[string]]::new()
    if ($Snapshot) {
        $contextParts.Add("HOST STATUS: Battery=$($Snapshot.Battery) | Transport=$($Snapshot.Transport) | Backpressure=$($Snapshot.Backpressure)")
    }
    $contextParts.Add("ACOUSTIC AGGREGATES: Footsteps=$($Aggregates.FootstepsCount), Knocks=$($Aggregates.KnocksCount), Impacts=$($Aggregates.ImpactsCount), MinDb=$($Aggregates.MinDb), MaxDb=$($Aggregates.MaxDb)")
    $includedTranscripts = @($Aggregates.Transcripts | Where-Object { $_.QualityFlag -notin @("GARBLED","QUALITY_GARBLED","SUSPECTED_FALLBACK","QUALITY_SUSPECTED_FALLBACK") })
    if ($includedTranscripts.Count -gt 0) {
        $contextParts.Add("BENGALI TRANSCRIPTS:`n" + (($includedTranscripts | ForEach-Object { "[$($_.TimeStr)] $($_.Text)" }) -join "`n"))
    } else {
        $contextParts.Add("BENGALI TRANSCRIPTS: TranscriptState=$($Aggregates.TranscriptState) (Note: Missing data is not evidence of silence).")
    }
    if ($Aggregates.TranscriptQualityBreakdown) {
        $qb = $Aggregates.TranscriptQualityBreakdown
        $contextParts.Add("TRANSCRIPT QUALITY: Verified=$($qb.Verified), LowConfidence=$($qb.LowConfidence), Fallback=$($qb.Fallback), Garbled=$($qb.Garbled), Unknown=$($qb.Unknown) (garbled/fallback clips excluded from transcript text above).")
    }

    $prompt = @"
আপনি রিমোটমনিটর (RemoteMonitor) সিস্টেমের সিনিয়র Bengali AI বিশ্লেষক এবং রিপোর্ট লেখক।
নিচে প্রদত্ত তথ্যের উপর ভিত্তি করে ঠিক ৬ থেকে ৮টি সংক্ষিপ্ত, নির্দিষ্ট, এবং পেশাদার বাংলা বুলেট পয়েন্ট তৈরি করুন:
১. প্রতিটি বুলেট একটি নির্দিষ্ট দিক ধরে থাকবে (বক্তব্য, শব্দ, ডিভাইস স্বাস্থ্য, ক্যামেরা/স্ট্রিম, নেটওয়ার্ক সংযোগ, বা সতর্কতা)।
২. কখনোই ইংরেজি শব্দ বা ভুল অনুবাদ ব্যবহার করবেন না—শুদ্ধ বাংলা ব্যবহার করুন।
৩. ডেটা অনুপস্থিত হলে "ডেটা উপলব্ধ না" বলুন—কখনোই "শূন্য" বা "নিঃশব্দ" নয়।
৪. কোনো মনগড়া বা অতিরঞ্জিত তথ্য লিখবেন না—শুধু যাচাইযোগ্য তথ্য ব্যবহার করুন।
৫. প্রতিটি বুলেট ১৫ শব্দের মধ্যে রাখুন।
৬. বুলেটের ক্রম: (১) বক্তব্য সারসংক্ষেপ, (২) শব্দ পরিস্থিতি, (৩) ডিভাইস স্বাস্থ্য, (৪) ক্যামেরা ও স্ট্রিম, (৫) নেটওয়ার্ক সংযোগ, (৬) সতর্কতা।

ডেটা:
$($contextParts -join "`n`n")
"@

    $payload = @{ model = $OllamaModel; prompt = $prompt; stream = $false } | ConvertTo-Json -Depth 4
    try {
        $resp = Invoke-RestMethod -Uri $OllamaUrl -Method Post -ContentType "application/json; charset=utf-8" -Body ([System.Text.Encoding]::UTF8.GetBytes($payload)) -TimeoutSec 60
        if ($resp -and -not [string]::IsNullOrWhiteSpace($resp.response)) {
            return $resp.response.Trim()
        }
    } catch {}

    return (Invoke-BengaliDeterministicSummary -Aggregates $Aggregates -Snapshot $Snapshot -SyncResult $SyncResult)
}

function Send-DigestEmail {
    param([string]$SubjectText, [string]$BodyText, [switch]$DryRunMode)
    $reportFile = Join-Path $logDir "Latest_Digest_Report.txt"
    Write-DigestFile $reportFile $BodyText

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
$alerts = @(Get-AlertFlags -SyncResult $syncResult -Snapshot $snapshot -Aggregates $aggregates)
$aiSummary  = Invoke-OllamaSummary -Snapshot $snapshot -Aggregates $aggregates -SyncResult $syncResult

$now        = Get-Date
$localStart = $now.AddHours(-$HoursBack)
$bdStart    = [System.TimeZoneInfo]::ConvertTime([DateTimeOffset]$localStart, $hostTz)
$bdEnd      = [System.TimeZoneInfo]::ConvertTime([DateTimeOffset]$now, $hostTz)
$timeRange  = "$($localStart.ToString('yyyy-MM-dd HH:mm')) Local ($($bdStart.ToString('HH:mm')) BD) to $($now.ToString('yyyy-MM-dd HH:mm')) Local ($($bdEnd.ToString('HH:mm')) BD)"

$subject = "Remote Monitor Digest"

$bodyLines = [System.Collections.Generic.List[string]]::new()
$bodyLines.Add("REMOTEMONITOR DIGEST REPORT")
$bodyLines.Add("Diagnostics window: $timeRange")
$bodyLines.Add("Status: $(if ($alerts.Count -gt 0) { "WARNING/ALERT ($($alerts -join ', '))" } else { "OK" })")
$bodyLines.Add("ADB Sync Status: $($syncResult.Message)")

if ($aggregates.CheckpointResumed) {
    $ckptDto = [DateTimeOffset]::FromUnixTimeMilliseconds($aggregates.CheckpointTs)
    $ckptLocal = $ckptDto.ToLocalTime().ToString('yyyy-MM-dd HH:mm:ss')
    $ckptBD    = [System.TimeZoneInfo]::ConvertTime($ckptDto, $hostTz).ToString('HH:mm:ss')
    $bodyLines.Add("Resume Mode: Resumed from Checkpoint ($ckptLocal Local / $ckptBD BD)")
} else {
    $bodyLines.Add("Resume Mode: Initial / Full Lookback Window ($HoursBack hours)")
}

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
    $bodyLines.Add("  - Count: $($aggregates.Transcripts.Count) new unique transcript(s).")
    # Origin roll-up: how many utterances came from a live person vs. background media.
    $livePerson = @($aggregates.Transcripts | Where-Object { (Format-TranscriptOrigin $_.RoomSource) -like 'Live person*' }).Count
    $bgMedia    = @($aggregates.Transcripts | Where-Object { (Format-TranscriptOrigin $_.RoomSource) -like 'Background media*' }).Count
    if ($livePerson -gt 0 -or $bgMedia -gt 0) {
        $bodyLines.Add("  - Origin: Live person=$livePerson, Background media=$bgMedia")
    }
    # Loudest utterance pointer, so the reader knows the most prominent moment at a glance.
    $loudest = $aggregates.Transcripts |
        Where-Object { $null -ne (Format-LoudnessContext $_.AvgDbfs) } |
        Sort-Object { [double]$_.AvgDbfs } -Descending | Select-Object -First 1
    if ($loudest) {
        $bodyLines.Add("  - Loudest: [$($loudest.TimeStr)] at $(Format-LoudnessContext $loudest.AvgDbfs)")
    }
    foreach ($t in $aggregates.Transcripts) {
        $meta = [System.Collections.Generic.List[string]]::new()
        $meta.Add($t.QualityFlag)
        $origin = Format-TranscriptOrigin $t.RoomSource
        if ($origin) { $meta.Add($origin) }
        $loud = Format-LoudnessContext $t.AvgDbfs
        if ($loud) { $meta.Add($loud) }
        $bodyLines.Add("    * [$($t.TimeStr)] ($($t.Room)) [$($meta -join ' | ')]: $($t.Text)")
        if ($t.ForensicSegmentId) {
            $bodyLines.Add("        Evidence: forensic segment $($t.ForensicSegmentId)")
        }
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
    $bodyLines.Add("  - Adaptive Stream: $($snapshot.Adaptive)")
    $bodyLines.Add("  - Backpressure:    $($snapshot.Backpressure)")
    $bodyLines.Add("  - Forensic Segments: $($snapshot.Forensic)")
    $bodyLines.Add("")
    $bodyLines.Add("5. DEVICE HEALTH & CONNECTIVITY")
    $bodyLines.Add("  - Battery / Thermal: $($snapshot.Battery)")
    $bodyLines.Add("  - Transport:       $($snapshot.Transport)")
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

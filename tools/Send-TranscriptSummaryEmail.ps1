# Send-TranscriptSummaryEmail.ps1
# Production RemoteMonitor digest:
# - Pulls Host diagnostics from Galaxy A56 (100.80.120.118:5555)
# - Pulls real Bengali transcripts (files/transcripts_digest.jsonl) from S22 Viewer (100.85.157.74:5555)
# - Summarizes with local Ollama (hermes3:8b) or deterministic aggregate fallback
param (
    [string]$EmailTo       = "Shamimnyc786@gmail.com",
    [string]$SmtpServer    = "smtp.gmail.com",
    [int]$Port             = 587,
    [string]$CredPath      = (Join-Path $PSScriptRoot ".smtp_cred.xml"),
    [string[]]$HostTargets = @("100.80.120.118:5555", "100.66.253.120:5555"),
    [string]$ViewerTarget  = "100.85.157.74:5555",
    [string]$HostPackage   = "com.shamim.remotemonitor",
    [string]$ViewerPackage = "com.shamim.remotemonitor.viewer",
    [string]$OllamaUrl     = "http://127.0.0.1:11434/api/generate",
    [string]$OllamaModel   = "hermes3:8b",
    [int]$HoursBack        = 2,
    [int]$RetentionDays    = 7,
    [string]$HostTimeZoneId = "Bangladesh Standard Time",
    [switch]$SendNow,
    [switch]$DryRun,
    [switch]$RegisterTask
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

$logDir = Join-Path $PSScriptRoot "..\\logs"
$hostTz = [System.TimeZoneInfo]::FindSystemTimeZoneById($HostTimeZoneId)

function Format-HostAndLocalTime {
    param([DateTimeOffset]$Dto)
    $localStr = $Dto.ToLocalTime().ToString("yyyy-MM-dd HH:mm:ss")
    $hostStr  = [System.TimeZoneInfo]::ConvertTime($Dto, $hostTz).ToString("HH:mm:ss")
    return "$localStr (Local / BD $hostStr)"
}

New-Item -ItemType Directory -Path $logDir -Force | Out-Null

function Ensure-OllamaRunning {
    try {
        $resp = Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/tags" -TimeoutSec 1 -ErrorAction Stop
        return ($null -ne $resp)
    }
    catch {
        return $false
    }
}

function Sync-HostAndViewer {
    param([switch]$DryRunMode)
    if ($DryRunMode) {
        return [PSCustomObject]@{
            HostOk          = $true
            ViewerOk        = $true
            TranscriptState = "TranscriptsFound"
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
            $devices = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "\tdevice$" }
            if ($devices | Where-Object { $_ -match "^$([regex]::Escape($target))\tdevice$" }) {
                $hostSerial = $target; break
            }
        }
        if ($hostSerial) {
            $stamp      = (Get-Date).ToString("yyyyMMdd_HHmmss")
            $logcatFile = Join-Path $logDir "app_only_logcat_$stamp.log"
            $appPid     = (& adb -s $hostSerial shell pidof $HostPackage 2>$null).Trim() -split '\\s+' | Select-Object -First 1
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
            $devices = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "\tdevice$" }
            if ($devices | Where-Object { $_ -match "^$([regex]::Escape($ViewerTarget))\tdevice$" }) {
                $digestFile = Join-Path $logDir "transcripts_digest.jsonl"
                $rawJsonl   = & adb -s $ViewerTarget shell "run-as $ViewerPackage cat files/transcripts_digest.jsonl 2>/dev/null"
                if ($null -ne $rawJsonl -and $rawJsonl.Trim().Length -gt 0) {
                    $seenKeys = @{}
                    $linesArr = $rawJsonl -split "`r?`n"
                    foreach ($line in $linesArr) {
                        if ([string]::IsNullOrWhiteSpace($line)) { continue }
                        try {
                            $obj = $line | ConvertFrom-Json
                            if ($obj) {
                                $tsKey = if ($obj.ts) { "$($obj.ts)" } else { "" }
                                $txKey = if ($obj.transcript) { "$($obj.transcript)" } elseif ($obj.summary) { "$($obj.summary)" } else { "" }
                                $dedupKey = "$tsKey|$txKey"
                                if (-not $seenKeys.ContainsKey($dedupKey)) {
                                    $seenKeys[$dedupKey] = $obj
                                }
                            }
                        } catch {}
                    }

                    if ($seenKeys.Count -gt 0) {
                        $uniqueJsonl = [System.Collections.Generic.List[string]]::new()
                        foreach ($val in $seenKeys.Values) {
                            $uniqueJsonl.Add(($val | ConvertTo-Json -Compress -Depth 4))
                        }
                        if ($uniqueJsonl.Count -gt 0) {
                            $uniqueJsonl | Set-Content -Path $digestFile -Encoding UTF8
                        }
                        $viewerOk        = $true
                        $transcriptState = "TranscriptsFound"
                        $viewerMsg       = "Viewer=$ViewerTarget (transcripts synced, deduplicated, count=$($uniqueJsonl.Count))"
                    } else {
                        $viewerOk        = $true
                        $transcriptState = "DigestEmpty"
                        $viewerMsg       = "Viewer=$ViewerTarget (transcripts_digest.jsonl is empty)"
                    }
                } else {
                    $viewerOk        = $true
                    $transcriptState = "DigestAbsent"
                    $viewerMsg       = "Viewer=$ViewerTarget (transcripts_digest.jsonl absent or empty)"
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
        $json   = Get-Content -Path $latestDiag.FullName -Raw -Encoding UTF8 | ConvertFrom-Json
        $rawEvents = [System.Collections.Generic.List[PSCustomObject]]::new()

        if ($json.logs) {
            foreach ($entry in $json.logs) {
                $tag = [string]$entry.tag
                $msg = [string]$entry.msg
                if ($tag -in @("Presence", "Cmd", "OfflineQueue", "Offline Queue", "Diagnostics")) { continue }
                if ($tag -eq "Ambient Sound" -and $msg -match "^Edge:") { continue }
                if ($msg -match "Scene calm|Suppressed repetitive|Suppressed visual motion|Saved 4s+4s clip") { continue }

                $tsLong = if ($entry.ts) { [long]$entry.ts } else { 0 }
                $tStr   = if ($tsLong -gt 0) { [DateTimeOffset]::FromUnixTimeMilliseconds($tsLong).ToLocalTime().ToString("HH:mm:ss") } else { "--:--" }
                $rawEvents.Add([PSCustomObject]@{ Timestamp = $tsLong; TimeStr = $tStr; Tag = $tag; Message = $msg })
            }
        }

        return [PSCustomObject]@{
            FileName     = $latestDiag.Name
            Battery      = [string]$json.thermalAndBattery
            Transport    = [string]$json.transport
            Adaptive     = [string]$json.adaptive
            Backpressure = [string]$json.backpressure
            Forensic     = [string]$json.forensic
            RawEvents    = $rawEvents
        }
    } catch { return $null }
}

function Build-EvidenceAggregates {
    param($Snapshot, $TranscriptState)
    $cutoffMs  = [DateTimeOffset]::Now.AddHours(-$HoursBack).ToUnixTimeMilliseconds()
    $cutoffDt  = (Get-Date).AddHours(-$HoursBack)

    $transcripts = [System.Collections.Generic.List[PSCustomObject]]::new()
    $digestFile  = Join-Path $logDir "transcripts_digest.jsonl"

    if (Test-Path $digestFile) {
        $seen = @{}
        foreach ($line in (Get-Content -Path $digestFile -Encoding UTF8 -ErrorAction SilentlyContinue)) {
            if ([string]::IsNullOrWhiteSpace($line)) { continue }
            try {
                $obj = $line | ConvertFrom-Json
                if ($obj) {
                    $ts = if ($obj.ts) { [long]$obj.ts } else { 0 }
                    if ($ts -gt 0 -and $ts -lt $cutoffMs) { continue }
                    $localDto = if ($ts -gt 0) { [DateTimeOffset]::FromUnixTimeMilliseconds($ts) } else { [DateTimeOffset]::Now }
                    $tStr = if ($ts -gt 0) { "$($localDto.ToLocalTime().ToString('yyyy-MM-dd HH:mm:ss')) (Local) / $([System.TimeZoneInfo]::ConvertTime($localDto, $hostTz).ToString('yyyy-MM-dd HH:mm:ss')) (BD)" } else { "--:--" }
                    $room = if ($obj.room) { [string]$obj.room } else { "Main" }
                    $text = if (-not [string]::IsNullOrWhiteSpace($obj.transcript)) { $obj.transcript.Trim() } elseif (-not [string]::IsNullOrWhiteSpace($obj.summary)) { $obj.summary.Trim() } else { "" }
                    $quality = if ($obj.qualityFlag) { [string]$obj.qualityFlag } elseif ($obj.quality_flag) { [string]$obj.quality_flag } else { "VERIFIED" }
                    $avgDbfs = if ($null -ne $obj.avgDbfs) { $obj.avgDbfs } elseif ($null -ne $obj.avg_dbfs) { $obj.avg_dbfs } else { $null }
                    $roomSource = if ($obj.roomSource) { [string]$obj.roomSource } elseif ($obj.room_source) { [string]$obj.room_source } else { "manual" }
                    $forensicSegmentId = if ($obj.forensicSegmentId) { [string]$obj.forensicSegmentId } elseif ($obj.forensic_segment_id) { [string]$obj.forensic_segment_id } else { $null }
                    if (-not [string]::IsNullOrWhiteSpace($text)) {
                        $key = "$ts|$text"
                        if (-not $seen.ContainsKey($key)) {
                            $seen[$key] = $true
                            $transcripts.Add([PSCustomObject]@{
                                Timestamp          = $ts
                                TimeStr            = $tStr
                                Room               = $room
                                Text               = $text
                                QualityFlag        = $quality
                                AvgDbfs            = $avgDbfs
                                RoomSource         = $roomSource
                                ForensicSegmentId  = $forensicSegmentId
                            })
                        }
                    }
                }
            } catch {}
        }
    }

    $transcripts = @($transcripts | Sort-Object Timestamp)

    $qualityBreakdown = [PSCustomObject]@{
        Verified   = @($transcripts | Where-Object { $_.QualityFlag -in @("VERIFIED","verified") }).Count
        LowConfidence = @($transcripts | Where-Object { $_.QualityFlag -in @("LOW_CONFIDENCE","low_confidence") }).Count
        Fallback   = @($transcripts | Where-Object { $_.QualityFlag -in @("SUSPECTED_FALLBACK","QUALITY_SUSPECTED_FALLBACK","suspected_fallback") }).Count
        Garbled    = @($transcripts | Where-Object { $_.QualityFlag -in @("GARBLED","QUALITY_GARBLED","garbled") }).Count
    }

    $footstepsCount = 0
    $knocksCount    = 0
    $impactsCount   = 0
    $speechCount    = $transcripts.Count
    $otherSound     = 0
    $dbValues       = [System.Collections.Generic.List[double]]::new()
    $eventOccurrences = [System.Collections.Generic.Dictionary[string, System.Collections.Generic.List[PSCustomObject]]]::new()

    if ($Snapshot -and $Snapshot.RawEvents) {
        foreach ($ev in $Snapshot.RawEvents) {
            $msg = $ev.Message
            $tag = $ev.Tag

            if ($msg -match '(-?\d+(\.\d+)?)\s*dBFS' -or $msg -match 'level[:=]\s*(-?\d+(\.\d+)?)') {
                if ([double]::TryParse($matches[1], [ref]$parsedDb)) {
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
    $aggregatedEvents = $aggregatedEvents | Sort-Object Count -Descending

    $stalledWrites = 0
    if ($Snapshot -and $Snapshot.Backpressure -and $Snapshot.Backpressure -match 'stalledWrites=(\d+)') {
        $stalledWrites = [int]$matches[1]
    }
    $captureAlive = $false
    if ($Snapshot -and $Snapshot.RawEvents) {
        foreach ($ev in $Snapshot.RawEvents) {
            if ([string]$ev.Message -match 'dBFS|audio level|AudioRecord|VAD') { $captureAlive = $true; break }
        }
    }
    $silentTailDiagnostic = ""
    if ($transcripts.Count -eq 0 -and ($HoursBack * 60) -ge 15) {
        $captureState = if ($captureAlive) { "audio capture/VAD stayed alive" } else { "audio capture/VAD appears stalled" }
        $handoffState = if ($stalledWrites -gt 0) { "stalledWrites spike detected after network handoff" } else { "no stalledWrites spike detected" }
        $silentTailDiagnostic = "Silent tail: no transcripts in the last $HoursBack hour(s); $captureState; $handoffState (stalledWrites=$stalledWrites)."
    }

    return [PSCustomObject]@{
        TranscriptState           = $TranscriptState
        Transcripts              = $transcripts
        UniqueTranscriptCount    = $transcripts.Count
        FootstepsCount           = $footstepsCount
        KnocksCount              = $knocksCount
        ImpactsCount             = $impactsCount
        SpeechCount              = $speechCount
        OtherSoundCount          = $otherSound
        MinDb                    = $minDb
        MaxDb                    = $maxDb
        AggregatedEvents         = $aggregatedEvents
        AppErrors                = ($appErrors | Select-Object -Unique | Select-Object -Last 5)
        TranscriptQualityBreakdown = $qualityBreakdown
        SilentTailDiagnostic     = $silentTailDiagnostic
        StalledWrites            = $stalledWrites
    }
}

function Get-AlertFlags {
    param($SyncResult, $Snapshot, $Aggregates)
    $alerts = [System.Collections.Generic.List[string]]::new()
    if (-not $SyncResult.HostOk) { $alerts.Add("HOST-OFFLINE") }
    if ($SyncResult.TranscriptState -eq "SyncFailed") { $alerts.Add("TRANSCRIPT-SYNC-FAILED") }
    if ($Snapshot) {
        if ($Snapshot.Battery -match 'temp=(\d+(\.\d+)?)C' -and [double]$matches[1] -ge 42.0) { $alerts.Add("HIGH-TEMP($($matches[1])C)") }
        if ($Snapshot.Battery -match 'battery=(\d+)' -and [int]$matches[1] -lt 20 -and $Snapshot.Battery -match 'charging=false') { $alerts.Add("LOW-BATTERY($($matches[1])%)") }
        if ($Aggregates.ImpactsCount -gt 0 -or $Aggregates.KnocksCount -gt 0) { $alerts.Add("SIGNIFICANT-ACOUSTIC-EVENT") }
    }
    return $alerts
}

function Invoke-BengaliDeterministicSummary {
    param($Aggregates, $Snapshot, $SyncResult)
    $bullets = [System.Collections.Generic.List[string]]::new()

    # Bengali conversation summary with context-aware messaging
    if ($Aggregates.TranscriptState -eq "TranscriptsFound" -and $Aggregates.Transcripts.Count -gt 0) {
        $lastTranscript = $Aggregates.Transcripts[-1]
        $excerpts = ($Aggregates.Transcripts | Select-Object -Last 2 | ForEach-Object { "$($_.TimeStr): '$($_.Text)'" }) -join "; "
        $bulletCount = $Aggregates.Transcripts.Count
        $bullets.Add("১. বক্তৃতা ও কথোপকথন: এই উইন্ডোতে মোট $bulletCount টি বাংলা কথোপকথন রেকর্ড হয়েছে (যেমন: $excerpts)।")
    } elseif ($Aggregates.TranscriptState -eq "TranscriptsFound") {
        $bullets.Add("১. বক্তৃতা ও কথোপকথন: কোনো বাংলা বক্তৃতা বা বাক্য রেকর্ড হয়নি।")
    } else {
        $bullets.Add("১. বক্তৃতা ও কথোপকথন: ট্রান্সক্রিপ্ট স্ট্যাটাস অজানা (অবস্থা: $($Aggregates.TranscriptState))। অনুপস্থিত ডেটাকে নীরবতা হিসেবে গণ্য করা হয়নি।")
    }

    # Sound & motion analysis with severity assessment
    $soundSummary = "পদশব্দ: $($Aggregates.FootstepsCount), কড়া নাড়া: $($Aggregates.KnocksCount), ইমপ্যাক্ট: $($Aggregates.ImpactsCount)"
    $dbText = if ($null -ne $Aggregates.MinDb -and $null -ne $Aggregates.MaxDb) { "অ্যাম্বিয়েন্ট লেভেল $($Aggregates.MinDb) থেকে $($Aggregates.MaxDb) dBFS।" } else { "" }
    $bullets.Add("২. শব্দ ও কম্পন: $soundSummary। $dbText")

    # Host health with battery & thermal state assessment
    $batteryInfo = if ($Snapshot) { $Snapshot.Battery } else { "তথ্য উপলব্ধ নয়" }
    $bullets.Add("৩. হোস্ট ডিভাইস স্বাস্থ্য: ব্যাটারি ও তাপমাত্রা অবস্থা - $batteryInfo।")

    # Camera & stream health with quality assessment
    $streamInfo = if ($Snapshot) { $Snapshot.Adaptive } else { "স্ট্রীম তথ্য নেই" }
    $bullets.Add("৪. ক্যামেরা ও স্ট্রীম: $streamInfo।")

    # Network status with connectivity assessment
    $netStatus = if ($SyncResult.HostOk) { "হোস্ট সংযুক্ত ও সক্রিয়।" } else { "হোস্ট সংযোগ বিচ্ছিন্ন বা_offline।" }
    $bullets.Add("৫. নেটওয়ার্ক ও সংযোগ: $netStatus")

    return ($bullets -join "`n")
}

function Invoke-OllamaSummary {
    param($Snapshot, $Aggregates, $SyncResult)
    if (-not (Ensure-OllamaRunning)) {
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
        $contextParts.Add("TRANSCRIPT QUALITY: Verified=$($qb.Verified), LowConfidence=$($qb.LowConfidence), Fallback=$($qb.Fallback), Garbled=$($qb.Garbled) (garbled/fallback clips excluded from transcript text above).")
    }

    $prompt = @"
আপনি রিমোটমনিটর (RemoteMonitor) সিস্টেমের seniordesult BengaliaI AI বিশ্লেষক এবং 報告撰寫_champ।
নিচে প্রদত্ত তথ্যের ওপর ভিত্তিে করে ঠিক ৬ থেকে ৮টি সংক্ষিপ্ত, সুনির্দিষ্ট, এবং পেশাদার বাংলা বুলেট পয়েন্ট তৈরি করুন:
১. প্রতিটি বুলেট একটি নির্দিষ্ট দিক ধরে should (বক্তৃতা, শব্দ, কামচা, নেটওয়ার্ক, বা alarm) এবং তথ্য সমports
২. কখনই ইংরেজি শব্দ বা অনুবাদ ব্যবহার করবেন না—শুধু পবিত্র বাংলা ব্যবহার করুন।
৩. ডেটা অনুপস্থিত হলে "ডেটা উপলব্ধ না" বলুন—never "শূন্য" বা "নিঃশব্দ".
৪. কোনো স+enSory বা overstated তথ্য লিখবেন না—শুধু যাচাইযোগ্য তথ্য ব্যবহার করুন।
৫. প্রতিটি বুলেট ১৫ শব্দের'intérieur stay within 15 words in Bengali.
৬. বুলেটগুলোর ক্রম: (১) বক্তrita সারসংহার, (২) শব্দ পরিস্থিতি, (৩) ডিভাইস স্বাস্থ্য, (৪) কামচা况况, (৫) নেটওয়ার্কállapota, (৬) স fara warnings।
৭. সত্য যদি অতিরিক্ত তথ্য থাকে, তবে only the most critical ৬টি বুলেট তৈরি করুন।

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
    if ($DryRunMode) {
        Write-Host "[DRY-RUN] Email would be sent to $EmailTo with subject: $SubjectText" -ForegroundColor Yellow
        return
    }
    if (-not (Test-Path $CredPath)) { throw "DPAPI credential file missing: $CredPath" }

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
        Write-Host "Digest sent: $SubjectText" -ForegroundColor Green
    } finally {
        $msg.Dispose()
        $smtp.Dispose()
    }
}

if ($RegisterTask) {
    $pwshPath = (Get-Command pwsh).Source
    $action   = New-ScheduledTaskAction -Execute $pwshPath -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`" -SendNow"
    $trigger  = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Hours $HoursBack)
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable
    Register-ScheduledTask -TaskName "RemoteMonitorTranscriptEmailDigest" -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
    Write-Host "Task 'RemoteMonitorTranscriptEmailDigest' updated." -ForegroundColor Green
}

$syncResult = Sync-HostAndViewer -DryRunMode:$DryRun
$snapshot   = Get-LatestHostSnapshot
$aggregates = Build-EvidenceAggregates -Snapshot $snapshot -TranscriptState $syncResult.TranscriptState
$alerts     = Get-AlertFlags -SyncResult $syncResult -Snapshot $snapshot -Aggregates $aggregates
$aiSummary  = Invoke-OllamaSummary -Snapshot $snapshot -Aggregates $aggregates -SyncResult $syncResult

$now        = Get-Date
$localStart = $now.AddHours(-$HoursBack)
$bdStart    = [System.TimeZoneInfo]::ConvertTime([DateTimeOffset]$localStart, $hostTz)
$bdEnd      = [System.TimeZoneInfo]::ConvertTime([DateTimeOffset]$now, $hostTz)
$timeRange  = "$($localStart.ToString('yyyy-MM-dd HH:mm')) Local ($($bdStart.ToString('HH:mm')) BD) to $($now.ToString('yyyy-MM-dd HH:mm')) Local ($($bdEnd.ToString('HH:mm')) BD)"

$subject    = if ($alerts.Count -gt 0) {
    "[ALERT: $($alerts -join ', ')] RemoteMonitor Digest ($($now.ToString('yyyy-MM-dd HH:mm')))"
} else {
    "RemoteMonitor Digest ($($now.ToString('yyyy-MM-dd HH:mm')))"
}

$bodyLines = [System.Collections.Generic.List[string]]::new()
$bodyLines.Add("REMOTEMONITOR DIGEST REPORT")
$bodyLines.Add("Window: $timeRange")
$bodyLines.Add("Status: $(if ($alerts.Count -gt 0) { "WARNING/ALERT ($($alerts -join ', '))" } else { "OK" })")
$bodyLines.Add("ADB Sync Status: $($syncResult.Message)")
$bodyLines.Add("====================================================================")
$bodyLines.Add("")

$bodyLines.Add("1. EXECUTIVE SUMMARY (Bengali)")
$bodyLines.Add($aiSummary)
$bodyLines.Add("")

$bodyLines.Add("2. SPEECH & CONVERSATION TRANSCRIPTS")
if ($aggregates.TranscriptQualityBreakdown) {
    $qb = $aggregates.TranscriptQualityBreakdown
    $bodyLines.Add("  - Transcript Quality: Verified=$($qb.Verified), LowConfidence=$($qb.LowConfidence), Fallback=$($qb.Fallback), Garbled=$($qb.Garbled)")
}
if ($aggregates.TranscriptState -eq "TranscriptsFound" -and $aggregates.Transcripts.Count -gt 0) {
    $bodyLines.Add("  - Count: $($aggregates.Transcripts.Count) unique Bengali transcript(s) in window.")
    foreach ($t in $aggregates.Transcripts) {
        $bodyLines.Add("    * [$($t.TimeStr)] ($($t.Room)) [$($t.QualityFlag)]: $($t.Text)")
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
    $bodyLines.Add("7. SILENT-TAIL / CAPTURE-STALL DIAGNOSTIC")
    $bodyLines.Add("  - $($aggregates.SilentTailDiagnostic)")
}

$digestText = $bodyLines -join "`r`n"
Write-Host $digestText -ForegroundColor Cyan

Send-DigestEmail -SubjectText $subject -BodyText $digestText -DryRunMode:$DryRun
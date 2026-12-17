# Offline production-function tests. No access to device data or SMTP.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$dir = [IO.Directory]::CreateTempSubdirectory('remoni-digest-').FullName
$cp = Join-Path $dir 'checkpoint.json'
$file = Join-Path $dir 'transcripts_digest.jsonl'
$report = Join-Path $dir 'Latest_Digest_Report.txt'
$htmlReport = Join-Path $dir 'Latest_Digest_Report.html'
$logcatFixture = Join-Path $dir 'app_only_logcat_20261215_185227.log'
function Assert-Digest($Condition, $Name) {
    if (!$Condition) { throw $Name }
    Write-Host "PASS $Name"
}
try {
    . "$PSScriptRoot/Send-TranscriptSummaryEmail.ps1" -LogDir $dir -CheckpointFile $cp -CredPath "$dir/missing.xml" -DryRun
    $result = Invoke-TranscriptDigest
    Assert-Digest ($result -eq 'Preview' -and (Get-Content $report -Raw).Contains('DigestAbsent') -and (Test-Path -LiteralPath $htmlReport)) 'missing source & HTML preview generated'

    # Verify logcat telemetry fallback populates Host Battery, Thermal, Adaptive Stream, and Transport when HostDiagnostics_*.json is absent
    Write-DigestFile $logcatFixture (@(
        '12-16 05:52:20.850 I/HostTelemetry(24562): HostHealthTelemetry TX: model=SM-A566B batteryPercent=96 batteryTempC=22.4 isCharging=true chargeSource=AC thermalStatus=NONE thermalHeadroom=0.44 hostServiceUptimeSec=47900 deviceBootUptimeSec=1107168 motionState=IDLE accelPeakG=0.01',
        '12-16 05:52:25.570 I/RemoteMonitorHost(24562): HostServer sent video frame #123900 (CAMERA_JPEG, 19925B, encrypted=true, droppedVideo=6235) to 100.106.93.7'
    ) -join [Environment]::NewLine)
    $snap = Get-LatestHostSnapshot
    Assert-Digest ($null -ne $snap -and $snap.Battery.Contains('battery=96%') -and $snap.Battery.Contains('temp=22.4C') -and $snap.Transport.Contains('Tailscale -> 100.106.93.7') -and $snap.Adaptive.Contains('CAMERA_JPEG')) 'logcat telemetry fallback'

    $ts = [DateTimeOffset]::Now.ToUnixTimeMilliseconds() - 60000
    $line = @{
        ts = $ts
        room = 'A'
        transcript = 'Speaker 1: কেমন আছেন (How are you)'
        quality_flag = 'VERIFIED'
        speaker = 'Morium'
        provider = 'Gold Fusion (Google)'
        latencyMs = 980
        agreementPct = 95
        avgDbfs = -29.4
        roomSource = 'NEAR_FIELD:LIVE_PERSON'
        corroborated = $true
        corroborationTag = 'Face+Motion'
    } | ConvertTo-Json -Compress
    $other = $line.Replace('"A"', '"B"')
    $clockRow = @{ ts = $ts + 5; room = 'bedroom'; transcript = "The time is eleven o'clock PM." } | ConvertTo-Json -Compress
    $stutterRow = @{ ts = $ts + 6; room = 'bedroom'; transcript = "Speaker 2: দুঃ দুঃ দুঃ দু" } | ConvertTo-Json -Compress
    Write-DigestFile $file (@('malformed', $line, $line, $other, $clockRow, $stutterRow, '{}') -join [Environment]::NewLine)

    $a = Build-EvidenceAggregates $snap TranscriptsFound
    Assert-Digest ($a.Transcripts.Count -eq 4 -and $a.TranscriptQualityBreakdown.Verified -eq 2 -and $a.TranscriptQualityBreakdown.Fallback -eq 1 -and $a.TranscriptQualityBreakdown.Garbled -eq 1) 'JSONL dedup, room separation, and clock/stutter quality filtering'

    $result = Invoke-TranscriptDigest
    $rawTxt = Get-Content $report -Raw
    $rawHtml = Get-Content $htmlReport -Raw
    Assert-Digest (!(Test-Path $cp) -and $rawTxt.Contains('কেমন আছেন') -and $rawTxt.Contains('EN: Speaker 1: How are you') -and $rawTxt.Contains('Morium') -and $rawTxt.Contains('battery=96%') -and !$rawTxt.Contains("eleven o'clock") -and $rawHtml.Contains('Morium')) 'Bilingual + HTML preview preserves state and suppresses clock/stutter rows'

    $events = foreach ($db in -35.8,-28.9) { [pscustomobject]@{Timestamp=$ts;Message="$db dBFS";Tag='Knock';TimeStr='10:00'} }
    $a = Build-EvidenceAggregates ([pscustomobject]@{RawEvents=$events;Backpressure=''}) SyncFailed
    Assert-Digest ($a.MinDb -eq -35.8 -and $a.MaxDb -eq -28.9 -and $a.KnocksCount -eq 2) 'sound aggregation'
    Assert-Digest (!$a.Transcripts.Count) 'failed sync ignores stale data'

    Write-DigestFile $cp (@{lastEmailedTimestampMs=$ts+10;totalTranscriptsEmailed=0} | ConvertTo-Json)
    Assert-Digest ((Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count -eq 4) 'legacy empty run ignored'
    Remove-Item -LiteralPath $cp

    function Sync-HostAndViewer([switch]$DryRunMode) {
        [pscustomobject]@{ViewerOk=$true;HostOk=$true;TranscriptState='TranscriptsFound';Message='fixture'}
    }
    function Resolve-LocalLlmEndpoint { return $null }
    $DryRun = $false
    $SendNow = $true
    $result = Invoke-TranscriptDigest 3>$null
    Assert-Digest ($result -eq 'LocalOnly' -and !(Test-Path $cp)) 'missing credentials preserve state'

    $capturedSubject = ''
    function Send-DigestEmail($SubjectText,$BodyText,[switch]$DryRunMode) {
        $script:capturedSubject = $SubjectText
        return !$DryRunMode
    }
    $result = Invoke-TranscriptDigest
    Assert-Digest ($result -eq 'Sent' -and (Get-TranscriptCheckpoint).lastEmailedTimestampMs -eq ($ts + 6) -and $capturedSubject.Contains('2 Speech Clips') -and $capturedSubject.Contains('96%')) 'mock SMTP acceptance and dynamic subject'

    $hash = (Get-FileHash $cp).Hash
    $null = Invoke-TranscriptDigest
    Assert-Digest ((Get-FileHash $cp).Hash -eq $hash -and !(Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count) 'empty rerun keeps watermark'

    $sameBoundaryNew = @{ ts = ($ts + 6); room = 'C'; transcript = 'Speaker 1: আসছি (Coming)'; quality_flag = 'VERIFIED' } | ConvertTo-Json -Compress
    Add-Content $file ([Environment]::NewLine + $sameBoundaryNew)
    Assert-Digest ((Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count -eq 1) 'new row at same timestamp'
    $null = Invoke-TranscriptDigest
    Assert-Digest ((Get-TranscriptCheckpoint).totalTranscriptsEmailed -eq 5 -and !(Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count) 'same timestamp boundary persists'

    $hash = (Get-FileHash $cp).Hash
    $DryRun = $true
    $ResetCheckpoint = $true
    $null = Invoke-TranscriptDigest
    Assert-Digest ((Get-FileHash $cp).Hash -eq $hash) 'reset preview preserves checkpoint'

    # Ensure zero retired :11434 or :1339 ports remain in Send-TranscriptSummaryEmail.ps1
    $scriptSource = Get-Content -LiteralPath "$PSScriptRoot/Send-TranscriptSummaryEmail.ps1" -Raw
    Assert-Digest ($scriptSource -notmatch '11434|1339') 'zero retired LLM ports in active digest script'
} finally {
    foreach ($path in $file,$cp,$report,$htmlReport,$logcatFixture,"$cp.lock") {
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue }
    }
    [IO.Directory]::Delete($dir, $true)
}

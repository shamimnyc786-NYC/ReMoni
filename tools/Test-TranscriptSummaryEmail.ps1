# Offline production-function tests. No access to device data or SMTP.
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$dir = [IO.Directory]::CreateTempSubdirectory('remoni-digest-').FullName
$cp = Join-Path $dir 'checkpoint.json'
$file = Join-Path $dir 'transcripts_digest.jsonl'
$report = Join-Path $dir 'Latest_Digest_Report.txt'
function Assert-Digest($Condition, $Name) {
    if (!$Condition) { throw $Name }
    Write-Host "PASS $Name"
}
try {
    . "$PSScriptRoot/Send-TranscriptSummaryEmail.ps1" -LogDir $dir -CheckpointFile $cp -CredPath "$dir/missing.xml" -DryRun
    $result = Invoke-TranscriptDigest
    Assert-Digest ($result -eq 'Preview' -and (Get-Content $report -Raw).Contains('DigestAbsent')) 'missing source'
    $ts = [DateTimeOffset]::Now.ToUnixTimeMilliseconds() - 60000
    $line = @{ts=$ts;room='A';transcript='কেমন আছেন';quality_flag='VERIFIED'} | ConvertTo-Json -Compress
    $other = $line.Replace('"A"', '"B"')
    Write-DigestFile $file (@('malformed',$line,$line,$other,'{}') -join [Environment]::NewLine)
    $a = Build-EvidenceAggregates $null TranscriptsFound
    Assert-Digest ($a.Transcripts.Count -eq 2 -and $a.TranscriptQualityBreakdown.Verified -eq 2) 'JSONL dedup and room separation'
    $result = Invoke-TranscriptDigest
    Assert-Digest (!(Test-Path $cp) -and (Get-Content $report -Raw).Contains('কেমন আছেন')) 'Bengali preview preserves state'
    $events = foreach ($db in -35.8,-28.9) { [pscustomobject]@{Timestamp=$ts;Message="$db dBFS";Tag='Knock';TimeStr='10:00'} }
    $a = Build-EvidenceAggregates ([pscustomobject]@{RawEvents=$events;Backpressure=''}) SyncFailed
    Assert-Digest ($a.MinDb -eq -35.8 -and $a.MaxDb -eq -28.9 -and $a.KnocksCount -eq 2) 'sound aggregation'
    Assert-Digest (!$a.Transcripts.Count) 'failed sync ignores stale data'
    Write-DigestFile $cp (@{lastEmailedTimestampMs=$ts+1;totalTranscriptsEmailed=0} | ConvertTo-Json)
    Assert-Digest ((Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count -eq 2) 'legacy empty run ignored'
    Remove-Item -LiteralPath $cp
    function Sync-HostAndViewer([switch]$DryRunMode) {
        [pscustomobject]@{ViewerOk=$true;HostOk=$true;TranscriptState='TranscriptsFound';Message='fixture'}
    }
    function Ensure-OllamaRunning { return $false }
    $DryRun = $false
    $SendNow = $true
    $result = Invoke-TranscriptDigest 3>$null
    Assert-Digest ($result -eq 'LocalOnly' -and !(Test-Path $cp)) 'missing credentials preserve state'
    function Send-DigestEmail($SubjectText,$BodyText,[switch]$DryRunMode) { return !$DryRunMode }
    $result = Invoke-TranscriptDigest
    Assert-Digest ($result -eq 'Sent' -and (Get-TranscriptCheckpoint).lastEmailedTimestampMs -eq $ts) 'mock SMTP acceptance'
    $hash = (Get-FileHash $cp).Hash
    $null = Invoke-TranscriptDigest
    Assert-Digest ((Get-FileHash $cp).Hash -eq $hash -and !(Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count) 'empty rerun keeps watermark'
    Add-Content $file ([Environment]::NewLine + $line.Replace('"A"', '"C"'))
    Assert-Digest ((Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count -eq 1) 'new row at same timestamp'
    $null = Invoke-TranscriptDigest
    Assert-Digest ((Get-TranscriptCheckpoint).totalTranscriptsEmailed -eq 3 -and !(Build-EvidenceAggregates $null TranscriptsFound).Transcripts.Count) 'same timestamp boundary persists'
    $hash = (Get-FileHash $cp).Hash
    $DryRun = $true
    $ResetCheckpoint = $true
    $null = Invoke-TranscriptDigest
    Assert-Digest ((Get-FileHash $cp).Hash -eq $hash) 'reset preview preserves checkpoint'
} finally {
    foreach ($path in $file,$cp,$report) { if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path } }
    [IO.Directory]::Delete($dir)
}

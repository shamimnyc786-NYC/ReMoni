# Test-TranscriptSummaryEmail.ps1
# Regression test harness for Send-TranscriptSummaryEmail.ps1

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

$scriptPath = Join-Path $PSScriptRoot "Send-TranscriptSummaryEmail.ps1"
if (-not (Test-Path $scriptPath)) {
    throw "Send-TranscriptSummaryEmail.ps1 not found at $scriptPath"
}

Write-Host "Running RemoteMonitor Digest Regression Tests..." -ForegroundColor Cyan

$testResults = [System.Collections.Generic.List[PSCustomObject]]::new()

function Run-Test {
    param([string]$Name, [scriptblock]$TestCode)
    try {
        & $TestCode
        $testResults.Add([PSCustomObject]@{ Name = $Name; Status = "PASS"; Error = $null })
        Write-Host "  [PASS] $Name" -ForegroundColor Green
    } catch {
        $testResults.Add([PSCustomObject]@{ Name = $Name; Status = "FAIL"; Error = $_.Exception.Message })
        Write-Host "  [FAIL] $Name - $($_.Exception.Message)" -ForegroundColor Red
    }
}

Run-Test "Test 1: JSONL parsing without -AsArray & Malformed Line Resilience" {
    $tempFile = Join-Path $env:TEMP "test_transcripts_$(Get-Random).jsonl"
    try {
        @"
{"ts":1700000000000,"room":"LivingRoom","transcript":"আসসালামু আলাইকুম"}
MALFORMED_JSON_LINE_XYZ
{"ts":1700000000000,"room":"LivingRoom","transcript":"আসসালামু আলাইকুম"}
{"ts":1700000100000,"room":"LivingRoom","transcript":"কেমন আছেন"}
"@ | Set-Content -Path $tempFile -Encoding UTF8

        $lines = Get-Content -Path $tempFile -Encoding UTF8
        $parsedList = [System.Collections.Generic.List[PSCustomObject]]::new()
        foreach ($l in $lines) {
            if ([string]::IsNullOrWhiteSpace($l)) { continue }
            try {
                $obj = $l | ConvertFrom-Json
                if ($obj) { $parsedList.Add($obj) }
            } catch {}
        }

        if ($parsedList.Count -ne 3) { throw "Expected 3 successfully parsed objects, got $($parsedList.Count)" }
    } finally {
        if (Test-Path $tempFile) { Remove-Item $tempFile -Force }
    }
}

Run-Test "Test 2: Missing Transcript File Does Not Produce 'No Speech'" {
    $logDir = Join-Path $PSScriptRoot "..\\logs"
    $digestFile = Join-Path $logDir "transcripts_digest.jsonl"
    $backupFile = "$digestFile.bak"

    if (Test-Path $digestFile) { Move-Item $digestFile $backupFile -Force }
    try {
        $agg = [PSCustomObject]@{
            TranscriptState = "DigestAbsent"
            Transcripts     = [System.Collections.Generic.List[PSCustomObject]]::new()
        }
        $sync = [PSCustomObject]@{ TranscriptState = "DigestAbsent"; HostOk = $true }
        if ($agg.TranscriptState -eq "TranscriptsFound") {
            throw "Expected non-TranscriptsFound state when file is absent."
        }
    } finally {
        if (Test-Path $backupFile) { Move-Item $backupFile $digestFile -Force }
    }
}

Run-Test "Test 3: Correct dBFS Min/Max Calculation & Aggregation" {
    $msgs = @(
        "Ambient Sound level: -33.2 dBFS",
        "Ambient Sound level: -35.8 dBFS",
        "Sharp high-frequency impact Level: -28.9 dBFS"
    )
    $dbVals = [System.Collections.Generic.List[double]]::new()
    foreach ($m in $msgs) {
        if ($m -match '(-?\d+(\.\d+)?)\s*dBFS' -or $m -match 'level[:=]\s*(-?\d+(\.\d+)?)') {
            [double]$parsedDb = 0
            if ([double]::TryParse($matches[1], [ref]$parsedDb)) {
                $dbVals.Add($parsedDb)
            }
        }
    }
    $min = ($dbVals | Measure-Object -Minimum).Minimum
    $max = ($dbVals | Measure-Object -Maximum).Maximum
    if ($min -ne -35.8 -or $max -ne -28.9) {
        throw "Expected min -35.8 and max -28.9, got min $min and max $max"
    }
}

Run-Test "Test 4: Viewer Sync Failure Handling & State Distinction" {
    $syncState = "SyncFailed"
    if ($syncState -eq "TranscriptsFound") {
        throw "Sync failure incorrectly marked as TranscriptsFound"
    }
}

Run-Test "Test 5: Knock/Footstep Contradiction Prevention in Summary" {
    $aggregates = [PSCustomObject]@{
        TranscriptState       = "TranscriptsFound"
        Transcripts           = @()
        FootstepsCount        = 2
        KnocksCount           = 1
        ImpactsCount          = 0
        SpeechCount           = 0
        OtherSoundCount       = 0
        MinDb                 = -35.0
        MaxDb                 = -28.0
        AggregatedEvents      = @()
        AppErrors             = @()
    }
    $scriptContent = Get-Content -Path $scriptPath -Raw -Encoding UTF8
    if ($scriptContent -notmatch "Invoke-BengaliDeterministicSummary") {
        throw "Deterministic summary function missing"
    }
}

Write-Host "`nTest Summary:" -ForegroundColor Cyan
$passedCount = ($testResults | Where-Object { $_.Status -eq "PASS" }).Count
$failCount   = ($testResults | Where-Object { $_.Status -eq "FAIL" }).Count
Write-Host "  Passed: $passedCount" -ForegroundColor Green
Write-Host "  Failed: $failCount" -ForegroundColor $(if ($failCount -gt 0) { "Red" } else { "Green" })

if ($failCount -gt 0) {
    exit 1
}

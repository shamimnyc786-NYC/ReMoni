# Run-5TempTests-20Min.ps1
# Runs digest regression tests + device transcript sync every 20 minutes.

param(
    [int]$IntervalMinutes = 20,
    [switch]$RegisterTask,
    [switch]$UnregisterTask
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

$taskName = "RemoteMonitor_TempTest_20Min"
$logFile  = Join-Path $PSScriptRoot "state\5_temp_tests.log"

if ($UnregisterTask) {
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host "Task '$taskName' removed successfully." -ForegroundColor Yellow
    return
}

if ($RegisterTask) {
    $pwshPath = (Get-Command pwsh).Source
    $scriptPath = $MyInvocation.MyCommand.Path
    $action   = New-ScheduledTaskAction -Execute $pwshPath -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$scriptPath`""
    $trigger  = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes $IntervalMinutes)
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
    Write-Host "Scheduled task '$taskName' registered to run every $IntervalMinutes minutes." -ForegroundColor Green
}

function Invoke-RunCycle {
    [void][IO.Directory]::CreateDirectory((Split-Path $logFile))
    $stamp = (Get-Date).ToString("yyyy-MM-dd HH:mm:ss")
    $logHeader = "=====================================================`n[$stamp] STARTING DIGEST TESTS CYCLE`n====================================================="
    Write-Host $logHeader -ForegroundColor Cyan
    Add-Content -Path $logFile -Value $logHeader -Encoding UTF8

    # 1. Run Regression Tests
    $testScript = Join-Path $PSScriptRoot "Test-TranscriptSummaryEmail.ps1"
    $testOut = pwsh -NoProfile -ExecutionPolicy Bypass -File $testScript 2>&1 | Out-String
    if ($LASTEXITCODE) { throw "Transcript regression tests failed" }
    Write-Host $testOut -ForegroundColor Gray
    Add-Content -Path $logFile -Value $testOut -Encoding UTF8

    # 2. Run Device Transcript Sync & Digest
    $digestScript = Join-Path $PSScriptRoot "Send-TranscriptSummaryEmail.ps1"
    $digestOut = pwsh -NoProfile -ExecutionPolicy Bypass -File $digestScript -ViewerTarget "100.83.234.40:5555" -HoursBack 2 2>&1 | Out-String
    if ($LASTEXITCODE) { throw "Digest generation failed" }
    Write-Host $digestOut -ForegroundColor Gray
    Add-Content -Path $logFile -Value $digestOut -Encoding UTF8

    $footer = "[$stamp] TESTS PASSED / LOCAL PREVIEW ONLY`n"
    Write-Host $footer -ForegroundColor Green
    Add-Content -Path $logFile -Value $footer -Encoding UTF8
}

# Run immediate cycle
Invoke-RunCycle

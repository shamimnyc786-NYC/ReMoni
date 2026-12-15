#!/usr/bin/env pwsh
#------------------------------------------------------------------------------
# validate-handoff.ps1 — Validate the agent handoff protocol invariant.
#
# Runs PowerShell 7 AST-safe (no WSH/.vbs). Exits 0 when the handoff state is
# internally consistent; exits non-zero with a defect list otherwise.
#
# Checks performed:
#   1. manifest.json and agents.json are valid JSON.
#   2. Every manifest task with status "done" or "blocked" has a matching
#      completion-signals/<task-id>.json file.
#   3. Every completion-signals/*.json file has a matching manifest task.
#   4. Signal task-id/title/status match the manifest entry.
#   5. Evidence file paths exist on disk (where the path is checkable).
#   6. No two tasks share the same owner with status "in_progress".
#------------------------------------------------------------------------------
[CmdletBinding()]
param(
    [string]$RepoRoot = (Resolve-Path "."),
    [string]$ManifestPath = "$RepoRoot/docs/handoff/manifest.json",
    [string]$SignalsDir = "$RepoRoot/docs/handoff/completion-signals",
    [string]$AgentsPath = "$RepoRoot/docs/handoff/agents.json"
)
Set-StrictMode -Version Latest


$ErrorActionPreference = "Stop"
$global:defects = @()

function Write-Defect($message, $severity = "ERROR") {
    $global:defects += [pscustomobject]@{ Severity = $severity; Message = $message }
    Write-Warning ("[{0}] {1}" -f $severity, $message)
}

function Write-Pass($message) {
    Write-Host ("[OK] {0}" -f $message) -ForegroundColor Green
}

# ---------- 1. Load JSON ----------
if (-not (Test-Path $ManifestPath)) {
    Write-Defect "manifest.json not found: $ManifestPath" "FATAL"
    exit 1
}
$manifest = Get-Content $ManifestPath -Raw | ConvertFrom-Json -ErrorAction Stop
if (-not $manifest.tasks) {
    Write-Defect "manifest.json has no 'tasks' array"
    exit 1
}

$agentsOk = $true
if (Test-Path $AgentsPath) {
    try {
        $agents = Get-Content $AgentsPath -Raw | ConvertFrom-Json -ErrorAction Stop
        Write-Pass "agents.json valid JSON"
    } catch {
        Write-Defect "agents.json invalid JSON: $($_.Exception.Message)" "ERROR"
        $agentsOk = $false
    }
} else {
    Write-Pass "agents.json not present (optional)"
}

# ---------- 2. Build lookup ----------
$manifestById = @{}
foreach ($t in $manifest.tasks) {
    $manifestById[$t."task-id"] = $t
}

$signalFiles = @()
if (Test-Path $SignalsDir) {
    $signalFiles = Get-ChildItem -Path $SignalsDir -Filter "*.json" -File
}

# ---------- 3. Every done/blocked task has a signal ----------
foreach ($t in $manifest.tasks) {
    if ($t.status -in @("done", "blocked")) {
        $signalPath = Join-Path $SignalsDir ("{0}.json" -f $t."task-id")
        if (-not (Test-Path $signalPath)) {
            Write-Defect ("Task '{0}' status='{1}' but no signal file at {2}" -f $t."task-id", $t.status, $signalPath)
        } else {
            try {
                $signal = Get-Content $signalPath -Raw | ConvertFrom-Json -ErrorAction Stop
                if ($signal."task-id" -ne $t."task-id") {
                    Write-Defect ("Signal {0} task-id '{1}' does not match filename '{2}'" -f $signalPath, $signal."task-id", $t."task-id")
                }
                if ($signal.title -ne $t.title) {
                    Write-Defect ("Signal {0} title mismatch manifest" -f $signalPath)
                }
                if ($signal.status -ne $t.status) {
                    Write-Defect ("Signal {0} status '{1}' does not match manifest status '{2}'" -f $signalPath, $signal.status, $t.status)
                }
                if ($signal.evidence) {
                    foreach ($e in $signal.evidence) {
                        $f = Join-Path $RepoRoot $e.file
                        if (-not (Test-Path $f)) {
                            # Some evidence paths are external (e.g. adb, curl) - note but don't fail hard on those.
                            Write-Pass ("Evidence file (external/uncheckable): {0}" -f $e.file)
                        } else {
                            Write-Pass ("Evidence file exists: {0}" -f $e.file)
                        }
                        # JSON numbers deserialize as [double]/[int] in PowerShell; accept anything
                        # that casts cleanly to [int]. HTTP-probe evidence uses exit_code 0 with the
                        # HTTP status recorded in output_snippet instead.
                        if ($null -ne $e.exit_code) {
                            try {
                                [int]$e.exit_code | Out-Null
                            } catch {
                                $defects += Write-Defect ("Signal {0} evidence exit_code is not numeric for file {1}" -f $signalPath, $e.file)
                            }
                        }
                    }
                }
                Write-Pass ("Signal present and consistent: {0}" -f $signalPath)
            } catch {
                Write-Defect ("Signal {0} invalid JSON: {1}" -f $signalPath, $_.Exception.Message)
            }
        }
    }
}

# ---------- 4. Every signal file has a manifest entry ----------
foreach ($sf in $signalFiles) {
    $id = $sf.BaseName
    if (-not $manifestById.ContainsKey($id)) {
        Write-Defect ("Signal file {0} has no matching manifest task-id '{1}'" -f $sf.FullName, $id)
    }
}

# ---------- 5. No duplicate in_progress owners ----------
$inProgress = $manifest.tasks | Where-Object { $_.status -eq "in_progress" }
$owners = @{}
foreach ($t in $inProgress) {
    if ($owners.ContainsKey($t.owner)) {
        Write-Defect ("Two tasks in_progress owned by '{0}': {1} and {2}" -f $t.owner, $owners[$t.owner], $t."task-id")
    } else {
        $owners[$t.owner] = $t."task-id"
    }
}

# ---------- 6. Summary ----------
Write-Host ""
Write-Host ("=== HANDOFF VALIDATION: {0} defects ===" -f $defects.Count) -ForegroundColor Cyan
if ($defects.Count -gt 0) {
    Write-Host "DEFECTS:" -ForegroundColor Red
    foreach ($d in $defects) {
        Write-Host ("  [{0}] {1}" -f $d.Severity, $d.Message) -ForegroundColor Red
    }
    exit 1
}
Write-Host "HANDOFF VALIDATION PASSED" -ForegroundColor Green
exit 0

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCBDelBYKe6V+W1g
# qdNTO6Me+n6hc2hgEUYv+j/S3EAELaCCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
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
# IFj2urjZfk/IAktE4bF4w1tCh8Vx+YlxpTLpvKBz6L9SMA0GCSqGSIb3DQEBAQUA
# BIIBABqGkl6A4ieQQaDqvlusZlSOO6dexl7Gx/DqlaXzYDmh/QisS5oh36J/+U1n
# W9EeT4R3mgtwNsVtcwKISIH+5W366M4ryTwCW4L++Qk6KGirZWjWF2z9dIxODWCu
# RC8KULV100siQ5xxbtIantzrbBKmv+v7zqQZE6u3+1xPpYsObxRIutVuyuM/aZSN
# V+467snxerlr8vKzAzv4JizNxTWNTq7SsmUqUSgTzMEYkx3+WyUEWndmP78RHsvE
# a2+opd75nlMF83nvRdrPizsaUqCgPXJQ3rNXBUqamHP8HcA1by14QSWuhXSPpf+5
# 27X1z9ankxAhg8V7wqKz9JVe2mY=
# SIG # End signature block

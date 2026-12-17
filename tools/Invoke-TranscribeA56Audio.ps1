# Invoke-TranscribeA56Audio.ps1
# Pulls and transcribes Galaxy A56 Host audio clips (edge_clips/*.wav) and unhealed S22 Viewer
# quarantined A56 stream clips (failed_healed/failed_transcript_*.wav) in Bengali + English.
# Routes through GEMINI_API_KEY when present, or fast local FreeLLMAPI Whisper (:3001/v1/audio/transcriptions)
# for bilingual translation & noise rejection. FreeLLMAPI (:3001) Whisper + deterministic fallback.
param(
    [string]$HostTarget    = "100.80.120.118:5555",
    [string]$ViewerTarget  = "100.83.234.40:5555",
    [string]$HostPackage   = "com.shamim.remotemonitor",
    [string]$ViewerPackage = "com.shamim.remotemonitor.viewer",
    [string]$FreeLlmUrl    = "http://127.0.0.1:3001/v1",
    [string]$MagnitudeUrl  = "http://127.0.0.1:3001/v1/audio/transcriptions",
    [int]$MaxClips         = 4,
    [string]$OutDir        = (Join-Path $PSScriptRoot "../logs/a56_audio"),
    [switch]$IncludeViewerQuarantine = $true,
    [switch]$SkipPull,
    [switch]$JsonOutput
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = $OutputEncoding = [Text.UTF8Encoding]::new($false)
$OutDir = [IO.Path]::GetFullPath($OutDir, $PWD.Path)
[void][IO.Directory]::CreateDirectory($OutDir)

function Get-SecretEnv([string[]]$Names) {
    foreach ($n in $Names) {
        foreach ($scope in @('Process', 'User')) {
            $v = [Environment]::GetEnvironmentVariable($n, $scope)
            if (-not [string]::IsNullOrWhiteSpace($v)) { return $v.Trim() }
        }
    }
    return $null
}

function Measure-Wav16Mono([byte[]]$Bytes) {
    if (-not $Bytes -or $Bytes.Length -le 44) {
        return [PSCustomObject]@{ DurationSec = 0.0; RmsDb = -90.0; PeakDb = -90.0 }
    }
    $sampleRate = [BitConverter]::ToInt32($Bytes, 24)
    if ($sampleRate -lt 8000 -or $sampleRate -gt 96000) { $sampleRate = 16000 }
    $dataOffset = 44
    $sampleCount = [Math]::Floor(($Bytes.Length - $dataOffset) / 2)
    if ($sampleCount -le 0) {
        return [PSCustomObject]@{ DurationSec = 0.0; RmsDb = -90.0; PeakDb = -90.0 }
    }
    [double]$sumSq = 0.0
    [double]$peak = 0.0
    $stride = [Math]::Max(1, [int][Math]::Floor($sampleCount / 8000))
    $measured = 0
    for ($i = 0; $i -lt $sampleCount; $i += $stride) {
        $s = [Math]::Abs([double][BitConverter]::ToInt16($Bytes, $dataOffset + ($i * 2)) / 32768.0)
        $sumSq += ($s * $s)
        if ($s -gt $peak) { $peak = $s }
        $measured++
    }
    $rms = [Math]::Sqrt($sumSq / [Math]::Max(1, $measured))
    $rmsDb = [Math]::Round([Math]::Max(-90.0, 20.0 * [Math]::Log10([Math]::Max($rms, 0.000015849))), 1)
    $peakDb = [Math]::Round([Math]::Max(-90.0, 20.0 * [Math]::Log10([Math]::Max($peak, 0.000015849))), 1)
    $dur = [Math]::Round($sampleCount / [double]$sampleRate, 1)
    return [PSCustomObject]@{ DurationSec = $dur; RmsDb = $rmsDb; PeakDb = $peakDb }
}

function Get-MagnitudeModelId {
    try {
        $m = Invoke-RestMethod -Uri "$($MagnitudeUrl.TrimEnd('/'))/models" -TimeoutSec 2 -ErrorAction Stop
        if ($m -and $m.data -and @($m.data).Count -gt 0) {
            return [string](@($m.data)[0].id)
        }
    } catch {}
    return $null
}

function Format-BilingualWithMagnitude([string]$RawBengali, [string]$MagModelId) {
    if ([string]::IsNullOrWhiteSpace($RawBengali) -or [string]::IsNullOrWhiteSpace($MagModelId)) { return $RawBengali }
    if ($RawBengali -match '\([A-Za-z][^)]+\)') { return $RawBengali }
    $payload = @{
        model       = $MagModelId
        temperature = 0.1
        max_tokens  = 240
        reasoning   = @{ enabled = $false }
        stream      = $false
        messages    = @(
            @{ role = 'system'; content = 'Output the exact Bengali transcript followed by a concise natural English translation in parentheses: বাংলা বাক্য (English translation). If the input is meaningless ASR gibberish, output [NO_SPEECH]. No commentary.' },
            @{ role = 'user'; content = $RawBengali }
        )
    }
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes(($payload | ConvertTo-Json -Depth 6 -Compress))
        $resp = Invoke-RestMethod -Uri "$($MagnitudeUrl.TrimEnd('/'))/chat/completions" -Method Post -ContentType 'application/json; charset=utf-8' -Body $bytes -TimeoutSec 15 -ErrorAction Stop
        if ($resp.choices -and $resp.choices.Count -gt 0) {
            $out = ([string]$resp.choices[0].message.content).Trim()
            if (-not [string]::IsNullOrWhiteSpace($out)) { return $out }
        }
    } catch {}
    return $RawBengali
}

function Test-WhisperNoiseHallucination([string]$Text) {
    if ([string]::IsNullOrWhiteSpace($Text)) { return $true }
    $t = $Text.Trim()
    if ($t -match '^\[NO_SPEECH\]$') { return $true }
    # Illegal back-to-back Bengali vowel matras (াা) or halants (্্) -> Whisper noise hallucination
    if ($t -match '[\u09BE-\u09CC]{2,}|\u09CD{2,}') { return $true }
    # Glued mixed scripts or stutter loops
    if ($t -match '[\u0980-\u09FF][A-Za-z\u0A00-\u0D7F]|[A-Za-z\u0A00-\u0D7F][\u0980-\u09FF]') { return $true }
    if ($t -match '([\u0980-\u09FF]{1,4})\1{2,}') { return $true }
    if ($t -match '(?i)subtitles by|amara\.org|thank you for watching|mbc নিউজ') { return $true }
    return $false
}

function Invoke-WavTranscribe {
    param(
        [string]$WavPath,
        [byte[]]$WavBytes,
        [double]$DurationSec,
        [double]$RmsDb,
        [string]$GeminiKey,
        [string]$FreeLlmKey,
        [string]$MagModelId
    )
    $sysText = "You are a precise Bengali + English ambient audio transcriber for a Galaxy A56 room monitor. Transcribe spoken Bengali in native Bengali Unicode script (বাংলা, NEVER Romanized Banglish) followed by (natural idiomatic English translation in parentheses). Use Speaker 1:, Speaker 2: when multiple voices appear. Only emit 'Sound: <brief literal sound>' if an unmistakable sharp non-speech sound actually occurred. If no intelligible human speech or distinct transient sound is audible, reply EXACTLY: [NO_SPEECH]."
    $userText = "Transcribe this ${DurationSec}s Galaxy A56 microphone clip (RMS ${RmsDb} dBFS). Output ONLY the transcript or [NO_SPEECH]."

    # Path 1: Direct Google Gemini multimodal audio when GEMINI_API_KEY is configured
    if (-not [string]::IsNullOrWhiteSpace($GeminiKey)) {
        $b64 = [Convert]::ToBase64String($WavBytes)
        foreach ($model in @('gemini-2.5-flash', 'gemini-2.5-pro')) {
            $genCfg = @{ temperature = 0.0; maxOutputTokens = 1024 }
            if ($model -like '*2.5-flash*') { $genCfg['thinkingConfig'] = @{ thinkingBudget = 0 } }
            $bodyObj = @{
                systemInstruction = @{ parts = @(@{ text = $sysText }) }
                contents          = @(@{
                    parts = @(
                        @{ text = $userText },
                        @{ inlineData = @{ mimeType = 'audio/wav'; data = $b64 } }
                    )
                })
                generationConfig  = $genCfg
            }
            $payload = [Text.Encoding]::UTF8.GetBytes(($bodyObj | ConvertTo-Json -Depth 8 -Compress))
            $uri = "https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent"
            try {
                $resp = Invoke-RestMethod -Uri $uri -Method Post -Headers @{ 'x-goog-api-key' = $GeminiKey } -ContentType 'application/json; charset=utf-8' -Body $payload -TimeoutSec 25 -ErrorAction Stop
                if ($resp.candidates -and $resp.candidates.Count -gt 0 -and $resp.candidates[0].content.parts) {
                    $text = (@($resp.candidates[0].content.parts | ForEach-Object { $_.text }) -join "`n").Trim()
                    if (-not [string]::IsNullOrWhiteSpace($text)) {
                        return [PSCustomObject]@{ Ok = $true; Model = "Gemini/$model"; Text = $text; Error = '' }
                    }
                }
            } catch {}
        }
    }

    # Path 2: Fast local FreeLLMAPI `/v1/audio/transcriptions` (whisper-1) + Magnitude Qwen4-35B bilingual refinement
    if (-not [string]::IsNullOrWhiteSpace($FreeLlmKey)) {
        $base = $FreeLlmUrl.TrimEnd('/')
        $rawOut = & curl.exe -sS -m 20 -X POST "$base/audio/transcriptions" `
            -H "Authorization: Bearer $FreeLlmKey" `
            -F "file=@$WavPath;type=audio/wav" `
            -F "model=whisper-1" `
            -F "language=bn" 2>&1
        if ($LASTEXITCODE -eq 0 -and $rawOut) {
            $joined = (@($rawOut) -join "`n").Trim()
            try {
                $wObj = $joined | ConvertFrom-Json -AsHashtable
                if ($wObj.ContainsKey('error')) {
                    return [PSCustomObject]@{ Ok = $false; Model = 'FreeLLMAPI/whisper-1'; Text = ''; Error = ($wObj['error'] | ConvertTo-Json -Compress) }
                }
                $wTxt = ([string]($wObj['text'] ?? '')).Trim()
                if (Test-WhisperNoiseHallucination $wTxt) {
                    $acousticHint = if ($WavPath -match 'edge_([a-z_]+)_\d+\.wav') { " (acoustic trigger: $($Matches[1] -replace '_',' '))" } else { '' }
                    return [PSCustomObject]@{ Ok = $true; Model = 'FreeLLMAPI/whisper-1+Gate'; Text = "[NO_SPEECH]$acousticHint"; Error = '' }
                }
                $bilingual = Format-BilingualWithMagnitude -RawBengali $wTxt -MagModelId $MagModelId
                $engineLabel = if ($MagModelId) { 'FreeLLMAPI/whisper-1 + Magnitude/Qwen4-35B' } else { 'FreeLLMAPI/whisper-1' }
                return [PSCustomObject]@{ Ok = $true; Model = $engineLabel; Text = $bilingual; Error = '' }
            } catch {
                return [PSCustomObject]@{ Ok = $false; Model = 'FreeLLMAPI/whisper-1'; Text = ''; Error = $joined }
            }
        }
    }

    return [PSCustomObject]@{ Ok = $false; Model = 'none'; Text = ''; Error = 'No ASR endpoint available' }
}

function Pull-AppInternalWav([string]$Serial, [string]$Package, [string]$RemoteRelPath, [string]$LocalDest) {
    $b64Lines = & adb -s $Serial shell "run-as $Package base64 $RemoteRelPath 2>/dev/null"
    if ($LASTEXITCODE -ne 0 -or -not $b64Lines) { return $false }
    $joined = ((@($b64Lines) -join '') -replace '\s+', '')
    if ($joined.Length -lt 64) { return $false }
    $bytes = [Convert]::FromBase64String($joined)
    [IO.File]::WriteAllBytes($LocalDest, $bytes)
    return $true
}

$geminiKey  = Get-SecretEnv @('GEMINI_API_KEY', 'GOOGLE_API_KEY')
$freeLlmKey = Get-SecretEnv @('FREELLMAPI_API_KEY', 'FREELLM_API_KEY', 'SHAMIMSTACK_API_TOKEN')
$magModelId = Get-MagnitudeModelId

$collectedClips = [System.Collections.Generic.List[object]]::new()
$a56Online = $false
$s22Online = $false

if ($SkipPull) {
    foreach ($f in (Get-ChildItem -Path $OutDir -Filter '*.wav' | Sort-Object LastWriteTime -Descending | Select-Object -First ($MaxClips * 2))) {
        $src = if ($f.Name -like 'a56_*') { 'Galaxy A56 (edge_clips)' } else { 'A56->S22 Stream (healed 503 clip)' }
        $collectedClips.Add([PSCustomObject]@{ Source = $src; FileName = $f.Name; LocalPath = $f.FullName })
    }
} else {
    & adb connect $HostTarget 2>&1 | Out-Null
    $devices = (& adb devices) -split "`r?`n"
    $a56Online = [bool]($devices | Where-Object { $_ -match "^$([regex]::Escape($HostTarget))\tdevice$" })
    if ($a56Online) {
        $edgeList = & adb -s $HostTarget shell "run-as $HostPackage sh -c 'ls -1t files/edge_clips/*.wav 2>/dev/null | head -n $MaxClips'"
        foreach ($rel in @($edgeList)) {
            $cleanRel = ([string]$rel).Trim()
            if ($cleanRel -notmatch '^files/edge_clips/.+\.wav$') { continue }
            $baseName = [IO.Path]::GetFileName($cleanRel)
            $localWav = Join-Path $OutDir "a56_$baseName"
            if ((Test-Path -LiteralPath $localWav) -or (Pull-AppInternalWav -Serial $HostTarget -Package $HostPackage -RemoteRelPath $cleanRel -LocalDest $localWav)) {
                $collectedClips.Add([PSCustomObject]@{ Source = 'Galaxy A56 (edge_clips)'; FileName = $baseName; LocalPath = $localWav })
            }
        }
    }

    if ($IncludeViewerQuarantine -and -not [string]::IsNullOrWhiteSpace($ViewerTarget)) {
        & adb connect $ViewerTarget 2>&1 | Out-Null
        $devices = (& adb devices) -split "`r?`n"
        $s22Online = [bool]($devices | Where-Object { $_ -match "^$([regex]::Escape($ViewerTarget))\tdevice$" })
        if ($s22Online) {
            $qTake = [Math]::Max(1, [Math]::Min(4, $MaxClips))
            $qList = & adb -s $ViewerTarget shell "run-as $ViewerPackage sh -c 'ls -1t files/failed_healed/failed_transcript_*.wav 2>/dev/null | head -n $qTake'"
            foreach ($rel in @($qList)) {
                $cleanRel = ([string]$rel).Trim()
                if ($cleanRel -notmatch '^files/failed_healed/.+\.wav$') { continue }
                $baseName = [IO.Path]::GetFileName($cleanRel)
                $localWav = Join-Path $OutDir "s22q_$baseName"
                if ((Test-Path -LiteralPath $localWav) -or (Pull-AppInternalWav -Serial $ViewerTarget -Package $ViewerPackage -RemoteRelPath $cleanRel -LocalDest $localWav)) {
                    $collectedClips.Add([PSCustomObject]@{ Source = 'A56->S22 Stream (healed 503 clip)'; FileName = $baseName; LocalPath = $localWav })
                }
            }
        }
    }
}

$results = [System.Collections.Generic.List[object]]::new()
foreach ($clip in ($collectedClips | Select-Object -First ($MaxClips + 4))) {
    $bytes = [IO.File]::ReadAllBytes($clip.LocalPath)
    $stats = Measure-Wav16Mono -Bytes $bytes
    if ($stats.DurationSec -lt 0.3 -or $stats.RmsDb -le -68.0) {
        $results.Add([PSCustomObject]@{
            Source      = $clip.Source
            Clip        = $clip.FileName
            DurationSec = $stats.DurationSec
            RmsDb       = $stats.RmsDb
            PeakDb      = $stats.PeakDb
            Model       = 'AudioSpeechGate'
            Transcript  = '[NO_SPEECH] (below -68 dBFS gate)'
        })
        continue
    }
    $asr = Invoke-WavTranscribe -WavPath $clip.LocalPath -WavBytes $bytes -DurationSec $stats.DurationSec -RmsDb $stats.RmsDb -GeminiKey $geminiKey -FreeLlmKey $freeLlmKey -MagModelId $magModelId
    $results.Add([PSCustomObject]@{
        Source      = $clip.Source
        Clip        = $clip.FileName
        DurationSec = $stats.DurationSec
        RmsDb       = $stats.RmsDb
        PeakDb      = $stats.PeakDb
        Model       = $asr.Model
        Transcript  = if ($asr.Ok) { $asr.Text } else { "[ERROR: $($asr.Error)]" }
    })
}

# Also pull latest 6 live Viewer transcripts for unified context
$liveRecent = [System.Collections.Generic.List[object]]::new()
if (-not $SkipPull -and $s22Online) {
    $rawTail = & adb -s $ViewerTarget shell "run-as $ViewerPackage tail -n 8 files/transcripts_digest.jsonl 2>/dev/null"
    foreach ($ln in @($rawTail)) {
        if ([string]::IsNullOrWhiteSpace($ln)) { continue }
        try {
            $o = $ln | ConvertFrom-Json -AsHashtable
            $dto = [DateTimeOffset]::FromUnixTimeMilliseconds([long]$o['ts'])
            $liveRecent.Add([PSCustomObject]@{
                TimeLocal  = $dto.ToLocalTime().ToString('HH:mm:ss')
                Room       = [string]($o['room'] ?? 'Main')
                AvgDbfs    = $o['avgDbfs']
                Transcript = ([string]$o['transcript'] -replace '\r?\n', ' / ')
            })
        } catch {}
    }
}

$summaryObj = [PSCustomObject]@{
    A56Online          = $a56Online
    S22Online          = $s22Online
    ClipsAnalyzed      = $results.Count
    TranscribedClips   = $results
    RecentLiveCaptions = $liveRecent
}

if ($JsonOutput) {
    $summaryObj | ConvertTo-Json -Depth 6
    return
}

Write-Host "=== GALAXY A56 AUDIO TRANSCRIPTION REPORT ===" -ForegroundColor Cyan
Write-Host "Fleet: A56($HostTarget)=$a56Online | S22($ViewerTarget)=$s22Online | Clips Analyzed=$($results.Count)"
foreach ($r in $results) {
    Write-Host "`n[$($r.Source)] $($r.Clip) ($($r.DurationSec)s, RMS $($r.RmsDb) dBFS, Peak $($r.PeakDb) dBFS, via $($r.Model)):" -ForegroundColor Yellow
    Write-Host "  $($r.Transcript -replace '\r?\n', "`n  ")"
}
if ($liveRecent.Count -gt 0) {
    Write-Host "`n=== RECENT LIVE A56 -> S22 STREAM TRANSCRIPTS ===" -ForegroundColor Cyan
    foreach ($lr in $liveRecent) {
        Write-Host "  [$($lr.TimeLocal)] ($($lr.Room), $($lr.AvgDbfs) dBFS): $($lr.Transcript)"
    }
}

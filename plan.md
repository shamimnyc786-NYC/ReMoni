# Transcription accuracy — plan, findings and status

## Issue (user)
1. Bengali speech is transcribed as English ("the transcriber isn't accurate").
2. "They are speaking but no transcription is printing out."
3. "It needs to precisely describe the acoustic noise, very descriptively."

## Root causes found (data-driven)

Default transcription path for Bengali audio: hosted NVCF Riva parakeet
(`MultiProviderTranscriber.callNvidiaAudio`, English-only model).

Live probe of the NVCF parakeet endpoint against a real Bengali clip at -34 dBFS
(report: `C:\Users\Shamim\.gemini\antigravity-acp\brain\6c3374af-de56-475c-be03-464ea216ed87\scratch\nvcf_lang_probe.txt`):

- `language=bn-IN` -> HTTP 404 "Model not found for language bn-IN"
- `language=bn`    -> HTTP 404 "Model not found for language bn"
- `language=en-US` -> HTTP 200 -> `{"text":"A a ranch I posh dota bond."}` — Bengali speech transcribed as English gibberish
- no `language`    -> HTTP 400 "need model or language"

So the hosted parakeet engine cannot transcribe Bengali. Bengali requires the
Bengali-capable Omni/Gemini engines. The live Bengali diagnostic report
(`...\scratch\bengali_diag.txt`) confirms: Omni produced good Bengali
("We need to transcribe Bengali speech in Bengali script..."), and the
language-forced Whisper paths show Bengali working with `lang=bn`.

## Fixes applied

1. **Bengali-mode audio now routes to the Omni multimodal engine on the hosted NIM**
   - `callNvidiaAudio` in [MultiProviderTranscriber.kt](viewerApp/src/main/kotlin/com/example/remotemonitor/viewer/MultiProviderTranscriber.kt): when hosted parakeet would be used and `clip.languageMode != ENGLISH_ONLY`, route via `callOpenAiCompatibleAudio` with `NVIDA_OMNI_BENGALI_MODEL` ("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning").
2. **NVCF route restored**: `callNvidiaNvcfRivaRest` sends `language=en-US` again (parakeet is English-only; Bengali audio is routed to Omni instead of omitting the field, which 400s).
3. **Acoustic noise description (issue 3)** — transcript now carries a descriptive acoustic note:
   - `AudioSpeechGate.describeAcousticEnvironment` in [TranscriptEnsemble.kt](shared/src/analysis/TranscriptEnsemble.kt): level in dBFS + level word, speech-activity ratio, active-audio span (e.g. "ambient level: -34.0 dBFS (low-level room); speech present: about 78% of the clip frames are active; active audio spans 4.1s").
   - `EnsembleTranscriptionResult.acousticNotes` + `MultiProviderTranscriber.buildAcousticNotes`/`extractSoundCues`: combines the gate description with engine-emitted "Sound: [...]" cues.
   - `ViewerClient.transcribeRecentAudio`: appends "[Acoustic environment: ...]" to the transcript; no-speech notes include the acoustic description.
   - `TranscriptConsensus.buildAudioPrompt`: engine prompt now asks for "Sound: [name, level and character, e.g., steady 60 Hz hum at -36 dBFS, distant traffic, faint keyboard clicks]".
4. **"Nothing prints" robustness**:
   - Transcription failures now set `latestTranscript` to "(No transcription: <error>)" so the user sees why nothing printed.
   - Gate-rejection path carries the acoustic notes (previously silent).

## Verification (all passing)

- `:shared:testAndroidHostTest` — BUILD SUCCESSFUL. `TranscriptEnsembleTest` 20/20
  (new `speechGateDescribesAcousticEnvironment`), `LiveTranscriberApiTest` 4 (live-gated).
- `:viewerApp:compileDebugKotlin` — BUILD SUCCESSFUL.
- `:viewerApp:testDebugUnitTest` — BUILD SUCCESSFUL (no failures/errors).

## Open questions / next steps

- After deployment: rerun the live Bengali diagnostic with `-PrunLiveApiTests=true`
  (report `...\scratch\bengali_diag.txt`) to confirm Bengali now prints via Omni end-to-end.
- On-device check: speak Bengali with the default (NVIDIA) path — expect Bengali
  transcripts now; if the user has no Omni access, fall back is English from parakeet.

## Round 2 — still inaccurate (2026-11-21)

Root causes (code-verified):
- Transcription VAD closed on 700ms silence / hard-cut at 15s, splitting natural
  Bengali mid-sentence pauses (0.7–1.1s) into context-less fragments.
- Path B normalized to -14 dBFS RMS with up to 16x gain through a tanh limiter,
  amplifying room noise and squashing speech peaks before ASR.
- Whisper segment filter dropped any segment with `avgLogProb <= -1.25`
  unconditionally — far-field Bengali routinely scores that low, deleting words.
- Chat-audio engines (incl. Bengali Omni) got no adaptive vocabulary hints;
  Whisper got no recent-context prompt; `PreparedAudioClip.languageMode` read
  `config.languageMode` instead of the forced Bengali mode.

Fixes:
- `ViewerClient.hysteresisVad`: explicit `minSilenceDurationMs=1200`,
  `maxUtteranceMs=30_000` for transcription only (shared defaults unchanged —
  `VoiceObservationTracker` depends on them; changing defaults broke
  `VoiceTrackerTest.unmatchedSpeaker_clusterLabelPresent`).
- `AudioDsp.conditionForSpeechPathB`: target -20 dBFS RMS (0.10), max gain 6x.
- `MultiProviderTranscriber`: low-logprob drop now requires
  `noSpeechProb >= 0.50`; Whisper prompt carries recent context; chat-audio
  system prompt carries adaptive hints; clip uses `effectiveLanguageMode`.
- Regression tests: `SmartAudioPipelineTest.transcriptionVadKeepsNineHundredMs…`,
  `pathBDoesNotOverBoostNormalSpeechIntoLimiter`, ViewerUnitTest case 7.

Verification: `./gradlew :shared:testAndroidHostTest :viewerApp:testDebugUnitTest
:androidApp:testDebugUnitTest :viewerApp:assembleDebug --rerun-tasks` —
BUILD SUCCESSFUL, 215 tests / 0 failures / 0 errors (aggregated TEST-*.xml).
Still open: on-device Bengali check and live diagnostic rerun (needs device/keys).

# Phase 2 Neural Design: ORT-Mobile Single Runtime + Named Fusion

## Runtime choice
One native ML dependency: **ONNX Runtime Mobile**
(`com.microsoft.onnxruntime:onnxruntime-android:1.32.0`) in `:shared`
`androidMain`, shared by host and viewer. No sherpa-onnx AAR: sherpa-onnx
**models** run on ORT per the single-runtime invariant. EP order is
NNAPI → CPU with automatic fallback (GPU EP is a separate artifact and stays
out until a benchmark justifies it).

## Model packs (app `filesDir/ml/`, user-provisioned, never bundled)
| File | Source | Input | Output |
|---|---|---|---|
| `speaker_emb.onnx` | k2-fsa `speaker-recongition-models` release, e.g. `wespeaker_en_voxceleb_resnet34_LM.onnx` | 80-D log-mel Fbank, 25 ms / 10 ms, utterance CMN | L2 embedding, dim read from model metadata |
| `face_arcface.onnx` | InsightFace model zoo, any 112×112 ArcFace/MobileFaceNet | 112×112 RGB, `(x-127.5)/128`, NCHW | L2 embedding, dim from metadata |

Backends probe these paths at startup. Missing model → backend reports
unavailable and the pipeline uses the heuristic extractor. Nothing throws,
nothing blocks the app, and every behavior below is unit-tested through the
heuristic path so the suite stays green with zero model files.

## Segmentation note (documented deviation)
Shipped segmenter is the product-tuned `HysteresisSpeechVad` behind a
`SpeechSegmenter` interface. A pyannote-style neural segmenter can plug into
the same interface later (silero weights:
`github.com/snakers4/silero-vad`). Rationale: shipping blind neural
segmentation post-processing without on-device validation would be worse
than the tuned, tested heuristic. Diarization itself (embedding +
agglomerative clustering over VAD utterances) is fully implemented.

## Who runs what
- **Viewer (S22)**: `VoiceObservationTracker` in the background audio worker
  (ungated section): VAD utterance → source classify → embed (ORT/heuristic)
  → repo `matchTopK` → `VoiceObservation`. Owns fusion: named voice +
  host face reports → `AUDIO_VISUAL` sessions, `CONVERSATION` interactions,
  `SPOKE_TO` edges. Enrolls VOICE templates on AV-corroborated utterances.
- **Host (A56)**: `SceneVisionAnalyzer` emits `FaceAnalysisFrame`
  (ML Kit faces + pixel copy) via callback → `FaceRecognitionPipeline`:
  quality gate (size/pose/blur) → embed (ORT/DCT) → repo `matchTopK` →
  FACE presence session + `FaceObservationReport` broadcast (memberId and
  scores only — embeddings never cross the wire).

## Fusion rules (`IdentityFusionEngine`, 5 s window)
- `FACE(member M)` + `LIVE_PERSON VOICE(member M)` within 5 s →
  `AudioVisualCorroborated(M)` (TV_MEDIA voice never corroborates).
- ≥2 enrolled members with turns in 30 s + last two turns from different
  members → `ConversationDetected` (60 s cooldown per member set).
- `FusionSessionLogger` turns events into repo writes (sessions,
  interactions, participants, edges) and answers
  `isAudioVisualCorroborated(memberId)`.

## Enrollment gate v2 (modality-aware, Phase-1-compatible)
`enrollTemplate` gains optional `faceQuality`. Voice path is byte-identical
to Phase 1 when it is absent. Face path: TV_MEDIA still always rejected;
requires `corroboratedAudioVisual` OR (`sourceConfidence ≥ 0.80` AND
`faceQuality ≥ 0.50`), plus the unchanged similarity/dim rules.

## Vector index decision
Keep `CosineBruteForceVectorIndex`. At ≤15 templates × handful of members
× 2 modalities, exact cosine costs microseconds; `VectorIndexBenchmarkTest`
guards a generous latency budget on every run. `sqlite-vec` stays a
future option behind the unchanged interface; ObjectBox is rejected
because it would store biometrics outside the SQLCipher-encrypted DB,
violating the encryption invariant.

## Deferred to Phase 3 (deliberate)
Viewer→host face-track assignment UX and member enrollment screens. The
repo APIs, gates, and fusion eligibility they need are all in place.

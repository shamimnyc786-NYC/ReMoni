# Phase 3 Design: ByteTrack, Family UI, Delta Sync

## 1. ByteTrack (shared `tracking/`, host `SceneVisionAnalyzer`)
Pure-Kotlin ByteTrack over semantic person/face detections (the domain that
has confidences and needs occlusion-stable ids): 8-state constant-velocity
Kalman filter `[cx, cy, w, h, vx, vy, vw, vh]` with minimal matrix ops,
Hungarian assignment on IoU, two-stage matching (high-conf ≥ 0.6 first, then
low-conf ≥ 0.1 against unmatched incl. coasting lost tracks), 30-frame lost
budget, then removal. `MotionAnalyzer`'s luma-blob alpha-beta tracker is
untouched (different input domain, no confidences).

Integration: the analyzer runs the tracker over each frame's person/face
detections and rewrites their `SemanticDetection.id` plus the
`FaceAnalysisFrame` tracking ids with stable ByteTrack ids. Everything
downstream (telemetry regions, presence `track_id`, wire face reports) gains
stability with zero further changes.

## 2. Delta sync (members + templates + tombstones)
PowerSync is rejected: it needs a sync service (its cloud would violate the
no-external-cloud invariant; self-hosting is out of scope). Instead,
versioned delta frames ride the existing Tailscale TCP socket, which already
connects host ↔ viewer.

- Scope v1: `family_members` + `biometric_templates` (the shared identity
  core) + `deleted_members` / `deleted_templates` tombstones. The frame
  format is table-generic; interactions/presence stay device-local for now
  (viewer already reconstructs face presence from wire reports).
- Frames: `SyncRequest(nodeId, watermarks: {table: maxUpdatedMs})` tag 12,
  `SyncBatch(nodeId, rows: [SyncRow])` tag 13. Rows carry
  `(table, rowId, updatedMs, deleted, payloadJson)`; embeddings travel as
  JSON number arrays (no platform Base64, human-debuggable, ~2 KB each).
- Conflict rule: last-writer-wins by `(updatedMs, rowId)`; deletes are
  tombstones with `deleted_at_ms` participating in the same ordering.
- Flow: both sides broadcast `SyncRequest` after auth on connect and answer
  with newer-than-watermark `SyncBatch`; local member/template writes and
  wipes broadcast incremental batches (debounced 2 s). Each node keeps a
  per-table applied watermark in `memory_meta`; a random `node_id` (meta,
  created once) prevents echo.
- Schema v2: tombstone tables in `1.sqm` (`CREATE TABLE IF NOT EXISTS`,
  idempotent) plus the same DDL in `.sq` for fresh installs.
  `AndroidSqliteDriver` migrates existing installs automatically.
- Workstation: no client exists in-repo; frames are transport-agnostic JSON
  so a future JVM client can join over the same Tailscale TCP. Documented,
  not built.

## 3. Viewer Family tab
New `FAMILY` tab after APPS: member directory (create/rename/role/aliases,
per-modality template counts, one-tap wipe), voice enrollment from the last
N seconds of the rolling audio buffer, face enrollment via host command,
FTS5 bilingual search + recent-interaction timeline, open-presence list,
daily/weekly interaction matrix, retention TTL slider (default 30 d).
New `ViewerUiState` fields are all defaulted; new `ViewerClient` methods are
suspend funs reusing the Phase 1 repository.

## 4. New commands (additive; old builds drop unknown actions safely)
- `ENROLL_FACE_FROM_HOST(memberId)`: host enrolls its freshest
  quality-passing face embedding (≤10 s cache) through the unchanged face
  gates; ack carries enrolled/rejected + reason.
- `SET_RETENTION_TTL_DAYS(N)`: host persists the TTL, prunes forensic
  archive files + DB forensic links older than N days, acks counts. Viewer
  applies the same TTL locally to its DB links and synced-file cache.

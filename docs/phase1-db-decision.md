# Phase 1 DB Decision: SQLDelight (documented Room fallback)

## Choice
`:shared` persistence uses **SQLDelight 2.4.1** (KMP, `.sq` files under
`shared/src/commonMain/sqldelight/`, generated package
`com.shamim.remotemonitor.family.db`), with:

- Android runtime: `AndroidSqliteDriver` + **SQLCipher** (`net.zetetic:sqlcipher-android:4.20.0`)
  via `SupportOpenHelperFactory(passphrase)`.
- DB passphrase: 32 random bytes, Tink `AES256_GCM` envelope
  (`com.google.crypto.tink:tink-android:1.24.0`) through `AndroidKeysetManager`
  with an `android-keystore://` master key. Stored Base64 in private prefs.
- JVM host tests (`:shared:testAndroidHostTest`): `JdbcSqliteDriver(IN_MEMORY)`.

## Why not Room 3.0 KMP (verified before choosing)
1. Room KMP needs the Room Gradle plugin + **KSP2**. This repo has no KSP wiring,
   and KSP2 against Kotlin 2.4.21 + AGP 9.5.2 is an unverifiable risk from here.
2. Room's KMP common API has **no SQLCipher driver story**; it would need a
   hand-written `androidx.sqlite` driver over SQLCipher's API.
3. Room entities target FTS4; the mission requires **FTS5 + `unicode61`**.
   SQLDelight documents `CREATE VIRTUAL TABLE ... USING fts5` plus `MATCH`
   queries with bound parameters, and SQLCipher's SQLite build ships FTS5
   (confirmed via SQLCipher's own `ext/fts5` tests) with `unicode61` built in.
4. SQLDelight needs no annotation processing, works with the existing
   `com.android.kotlin.multiplatform.library` setup, and its `.sq` source dir
   (`src/commonMain/sqldelight`) is a fixed convention unaffected by this
   repo's custom `kotlin.srcDir("src")`.

## Encryption design
- Whole-file AES-256 via SQLCipher. All tables (embeddings, transcripts,
  sessions, edges) are encrypted at rest; raw media never leaves the device
  except over explicit SHA-256-verified `SEC_V1` forensic pull, and Phase 3
  syncs structured identity deltas + L2-normalized biometric templates over
  the authenticated `SEC_V1` AES-256-GCM session channel.
- Passphrase is zeroed (`fill(0)`) right after the driver forces initial
  SQLCipher open (`PRAGMA user_version`), with transparent `PRAGMA rekey`
  recovery for legacy zero-key databases.
- `SQLiteDatabase.loadLibs()` runs once per process (AtomicBoolean guard).

## ABI note
`androidApp` and `viewerApp` `abiFilters` include `arm64-v8a`, `armeabi-v7a`, and
`x86_64`: SQLCipher and ONNX Runtime ship native `.so` files and the widget
emulator is `sdk_gphone64_x86_64`. Without `x86_64` the app would crash with
`UnsatisfiedLinkError` on the emulator. No behavior change on ARM devices.

## Foreign keys
FK clauses (`REFERENCES ... ON DELETE CASCADE`) are declared for documentation
and for drivers that enforce them, but the repository **never depends** on
enforcement: `deleteMember`, `applyRemoteMemberDelete`, and `deleteInteraction`
explicitly delete child rows inside one transaction. This is deterministic on
SQLCipher, framework SQLite, and JDBC alike (no `PRAGMA foreign_keys` dependency).

## FTS5 sync
Standalone `interactions_fts` (`interaction_id UNINDEXED` + indexed
`summary_text`, `transcript_text`, `tokenize='unicode61'`) kept in sync by
three triggers (insert/delete/update) on `interactions`. Fallback if a future
codegen ever rejects trigger syntax: sync FTS rows with explicit DML in the
repository transaction instead.

## Migration & export parity
- `AdaptiveMemoryEngine` is **untouched**; all existing tests keep passing.
- `FamilyInteractionRepository.migrateLegacyJsonIfNeeded(json)` parses the v1
  JSON with the engine's own `SimpleJsonParser` (same module, no API change),
  mirrors every `restoreFromParsed` invariant (human-label filter, caps,
  de-dup, range checks), and is idempotent via the `legacy_json_migrated` meta
  flag. Retry-safe: every write is an upsert or a guarded insert.
- `exportLegacyJson()` rebuilds byte-shape-compatible v1 JSON from DB rows so
  `AdaptiveMemoryEngine.fromJson()` round-trips for export/tests.
- Viewer auto-migrates on launch (fire-and-forget on `Dispatchers.IO`,
  fully `runCatching`-guarded, zero behavior change to the JSON path).
  The host app keeps no legacy JSON file, so it starts with a fresh DB.

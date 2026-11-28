package com.shamim.remotemonitor.family

import android.content.Context
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.shamim.remotemonitor.family.db.FamilyDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Creates the SQLCipher-encrypted [SqlDriver] for [FamilyDatabase].
 *
 * Security & durability guarantees:
 * 1. Opens the driver eagerly BEFORE zeroing the raw passphrase buffer so
 *    SQLCipher genuinely keys the database with the Tink-sealed 32-byte key.
 * 2. Transparently rekeys legacy installs that were previously encrypted with
 *    the all-zero key (caused by zeroing the passphrase before lazy open).
 * 3. Enables SQLite WAL mode (`PRAGMA journal_mode=WAL`), `PRAGMA busy_timeout=5000`,
 *    and `PRAGMA foreign_keys=ON`.
 */
class FamilyDatabaseDriverFactory(private val context: Context) {

    fun createDriver(dbName: String = DATABASE_NAME): SqlDriver {
        val appContext = context.applicationContext
        ensureSqlCipherLoaded()
        val passphrase = DbPassphraseProvider.getOrCreatePassphrase(appContext)
        return try {
            val dbFile = appContext.getDatabasePath(dbName)
            if (dbFile.exists() && dbFile.length() > 0L) {
                migrateLegacyZeroKeyIfNeeded(dbFile, passphrase)
            }
            val callback = object : AndroidSqliteDriver.Callback(FamilyDatabase.Schema) {
                override fun onConfigure(db: SupportSQLiteDatabase) {
                    super.onConfigure(db)
                    runCatching { db.enableWriteAheadLogging() }
                    db.execSQL("PRAGMA synchronous = NORMAL;")
                    // SQLCipher rejects execSQL() on row-returning PRAGMAs such as busy_timeout.
                    db.query("PRAGMA busy_timeout = $BUSY_TIMEOUT_MS;").use { it.moveToFirst() }
                    db.setForeignKeyConstraintsEnabled(true)
                }

            }
            val factory = SupportOpenHelperFactory(
                passphrase,
                null,
                /* enableWriteAheadLogging = */ true,
            )
            val driver = AndroidSqliteDriver(
                schema = FamilyDatabase.Schema,
                context = appContext,
                name = dbName,
                factory = factory,
                callback = callback,
            )
            // Force immediate open while passphrase is still live in memory;
            // AndroidSqliteDriver caches the open SupportSQLiteDatabase for its lifetime.
            // Use executeQuery because PRAGMA user_version returns a row.
            driver.executeQuery(
                identifier = null,
                sql = "PRAGMA user_version;",
                mapper = { cursor ->
                    cursor.next()
                    QueryResult.Value(Unit)
                },
                parameters = 0,
            )
            driver
        } finally {
            passphrase.fill(0)
        }
    }

    /**
     * If an existing database file fails to open with [realPassphrase] but opens
     * with 32 zero bytes (from earlier builds that zeroed `passphrase` before
     * SQLDelight's lazy open), rekeys it in-place to [realPassphrase].
     */
    private fun migrateLegacyZeroKeyIfNeeded(dbFile: File, realPassphrase: ByteArray) {
        if (canOpenWithKey(dbFile, realPassphrase)) return
        val zeroKey = ByteArray(DbPassphraseProvider.PASSPHRASE_BYTES)
        var legacyDb: SQLiteDatabase? = null
        try {
            legacyDb = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                zeroKey,
                null,
                SQLiteDatabase.OPEN_READWRITE,
                null,
                null,
            )
            legacyDb.rawQuery("SELECT count(*) FROM sqlite_master;", null).use { it.moveToFirst() }
            legacyDb.changePassword(realPassphrase)
            Log.i(TAG, "Rekeyed legacy zero-key FamilyDatabase to Tink-sealed passphrase")
        } catch (err: Throwable) {
            Log.w(TAG, "Legacy zero-key probe/rekey skipped for ${dbFile.name}: ${err.message}")
        } finally {
            runCatching { legacyDb?.close() }
            zeroKey.fill(0)
        }
    }

    private fun canOpenWithKey(dbFile: File, key: ByteArray): Boolean {
        var db: SQLiteDatabase? = null
        return try {
            db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                key,
                null,
                SQLiteDatabase.OPEN_READONLY,
                null,
                null,
            )
            db.rawQuery("SELECT count(*) FROM sqlite_master;", null).use { it.moveToFirst() }
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { db?.close() }
        }
    }

    companion object {
        private const val TAG = "FamilyDbDriverFactory"
        const val DATABASE_NAME = "family_interactions.db"
        private const val BUSY_TIMEOUT_MS = 5_000

        private val sqlCipherLoaded = AtomicBoolean(false)

        // sqlcipher-android (net.zetetic) has no loadLibs; the bundled
        // libsqlcipher.so is loaded directly (idempotent, guarded anyway).
        private fun ensureSqlCipherLoaded() {
            if (sqlCipherLoaded.compareAndSet(false, true)) {
                System.loadLibrary("sqlcipher")
            }
        }
    }
}

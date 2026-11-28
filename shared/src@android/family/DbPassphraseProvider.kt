package com.shamim.remotemonitor.family

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.security.SecureRandom

/**
 * SQLCipher passphrase lifecycle: one 32-byte random passphrase per install,
 * sealed with a Tink `AES256_GCM` keyset whose master key lives in the
 * Android Keystore and never leaves it. The sealed blob sits in private
 * prefs; raw passphrases only exist in memory and callers zero them.
 */
object DbPassphraseProvider {
    const val PASSPHRASE_BYTES = 32

    private const val PREFS_FILE = "family_db_keys"
    private const val KEYSET_NAME = "family_db_keyset"
    private const val MASTER_KEY_URI = "android-keystore://remotemonitor_db_master"
    private const val ENC_PASSPHRASE_KEY = "db_passphrase_enc_b64"

    @Volatile
    private var tinkRegistered = false

    // getPrimitive is deprecated in Tink 1.24 but still the working API for
    // AndroidKeysetManager handles; revisit when Tink ships its replacement.
    @Suppress("DEPRECATION")
    @Synchronized
    fun getOrCreatePassphrase(context: Context): ByteArray {
        val appContext = context.applicationContext
        if (!tinkRegistered) {
            AeadConfig.register()
            tinkRegistered = true
        }
        val aead = AndroidKeysetManager.Builder()
            .withSharedPref(appContext, KEYSET_NAME, PREFS_FILE)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(Aead::class.java)
        val prefs = appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        prefs.getString(ENC_PASSPHRASE_KEY, null)?.let { stored ->
            return aead.decrypt(Base64.decode(stored, Base64.DEFAULT), null)
        }
        val fresh = ByteArray(PASSPHRASE_BYTES).also { SecureRandom().nextBytes(it) }
        val encrypted = aead.encrypt(fresh, null)
        val committed = prefs.edit()
            .putString(ENC_PASSPHRASE_KEY, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .commit()
        if (!committed) {
            fresh.fill(0)
            throw IllegalStateException("Failed to commit encrypted SQLCipher passphrase to SharedPreferences")
        }
        return fresh
    }
}

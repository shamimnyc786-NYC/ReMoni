package com.shamim.remotemonitor.security

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.nio.charset.StandardCharsets

/**
 * Tink AES256-GCM + Android Keystore helper for sealing sensitive SharedPreferences
 * values (API keys, pairing PINs, saved host credentials).
 *
 * Values sealed by this helper carry the `enc_v1:` prefix so legacy plaintext entries
 * can be detected and transparently migrated on first read.
 */
object SecurePrefsCipher {
    private const val TAG = "SecurePrefsCipher"
    private const val PREFIX = "enc_v1:"
    private const val PREFS_FILE = "remotemonitor_secure_keystore"
    private const val KEYSET_NAME = "remotemonitor_prefs_keyset"
    private const val MASTER_KEY_URI = "android-keystore://remotemonitor_prefs_master"

    @Volatile
    private var cachedAead: Aead? = null

    @Suppress("DEPRECATION")
    @Synchronized
    private fun getOrInitAead(context: Context): Aead? {
        cachedAead?.let { return it }
        return runCatching {
            AeadConfig.register()
            AndroidKeysetManager.Builder()
                .withSharedPref(context.applicationContext, KEYSET_NAME, PREFS_FILE)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
                .getPrimitive(Aead::class.java)
        }.onSuccess { aead ->
            cachedAead = aead
        }.onFailure { err ->
            Log.e(TAG, "Android Keystore / Tink AEAD init failed: ${err.message}", err)
        }.getOrNull()
    }

    fun isEncrypted(value: String?): Boolean = value != null && value.startsWith(PREFIX)

    /**
     * Encrypts [plaintext] using Android Keystore-backed AES256-GCM bound to [associatedData].
     * Throws on real Android devices if the keystore is unavailable so secrets are never
     * silently downgraded to plaintext; in headless JVM tests (`Build.FINGERPRINT == null`),
     * returns [plaintext] to preserve unit-testability.
     */
    fun seal(context: Context, plaintext: String, associatedData: String): String {
        val aead = getOrInitAead(context)
        if (aead == null) {
            if (Build.FINGERPRINT == null) return plaintext
            throw IllegalStateException("SecurePrefsCipher unavailable on Android device")
        }
        val ciphertext = aead.encrypt(
            plaintext.toByteArray(StandardCharsets.UTF_8),
            associatedData.toByteArray(StandardCharsets.UTF_8),
        )
        return PREFIX + Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    /**
     * Opens a stored preference string. Returns `(plaintext, needsMigration)` where
     * `needsMigration == true` indicates a legacy unencrypted value that should be
     * re-saved through [seal].
     */
    fun open(context: Context, stored: String?, associatedData: String): Pair<String?, Boolean> {
        if (stored.isNullOrEmpty()) return null to false
        if (!stored.startsWith(PREFIX)) {
            return stored to true
        }
        val aead = getOrInitAead(context) ?: return null to false
        val encoded = stored.removePrefix(PREFIX)
        return runCatching {
            val raw = Base64.decode(encoded, Base64.NO_WRAP)
            val plain = aead.decrypt(raw, associatedData.toByteArray(StandardCharsets.UTF_8))
            String(plain, StandardCharsets.UTF_8) to false
        }.onFailure { err ->
            Log.w(TAG, "Failed to decrypt preference ($associatedData): ${err.message}")
        }.getOrDefault(null to false)
    }
}

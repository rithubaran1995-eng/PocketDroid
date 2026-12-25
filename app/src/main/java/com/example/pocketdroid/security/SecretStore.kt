package com.example.pocketdroid.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.example.pocketdroid.LogStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive strings at rest using Android Keystore (AES/GCM/NoPadding).
 * Ciphertext is stored in dedicated SharedPreferences excluded from Android backups.
 * Never logs plaintext secrets.
 */
class SecretStore(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        SECRETS_PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    fun putSecret(key: String, plaintext: String) {
        val trimmed = plaintext.trim()
        if (trimmed.isEmpty()) {
            removeSecret(key)
            return
        }
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val payload = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, payload, 0, iv.size)
        System.arraycopy(ciphertext, 0, payload, iv.size, ciphertext.size)
        val encoded = Base64.encodeToString(payload, Base64.NO_WRAP)
        prefs.edit { putString(key, encoded) }
    }

    fun getSecret(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size <= GCM_IV_BYTES) return null
            val iv = payload.copyOfRange(0, GCM_IV_BYTES)
            val ciphertext = payload.copyOfRange(GCM_IV_BYTES, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: Exception) {
            LogStore.append(
                TAG,
                "Unable to decrypt stored secret '$key' (${e::class.java.simpleName})",
                LogStore.Level.WARN,
            )
            null
        }
    }

    fun hasSecret(key: String): Boolean = prefs.contains(key) && !prefs.getString(key, null).isNullOrBlank()

    fun removeSecret(key: String) {
        prefs.edit { remove(key) }
    }

    /**
     * One-time migration from legacy plaintext SharedPreferences into Keystore-encrypted storage.
     */
    fun migrateLegacySecret(
        key: String,
        legacyRead: () -> String,
        legacyClear: () -> Unit,
    ) {
        val legacyValue = legacyRead().trim()
        if (legacyValue.isEmpty()) return
        if (!hasSecret(key)) {
            try {
                putSecret(key, legacyValue)
                legacyClear()
            } catch (e: Exception) {
                LogStore.append(
                    TAG,
                    "Legacy secret migration deferred for '$key' (${e::class.java.simpleName})",
                    LogStore.Level.WARN,
                )
            }
        } else {
            legacyClear()
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        const val SECRETS_PREFS_NAME = "pocketdroid_secrets"
        const val KEY_CLOUDFLARED_TOKEN = "cloudflared_token"
        const val KEY_TAILSCALE_AUTH_KEY = "tailscale_auth_key"
        const val KEY_DDNS_DUCKDNS_TOKEN = "ddns_duckdns_token"
        const val KEY_DDNS_CLOUDFLARE_TOKEN = "ddns_cloudflare_token"

        private const val TAG = "SecretStore"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "pocketdroid_secrets_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AES_KEY_BITS = 256
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}

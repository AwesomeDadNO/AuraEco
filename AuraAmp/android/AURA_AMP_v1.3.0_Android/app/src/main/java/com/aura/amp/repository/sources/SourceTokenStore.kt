package com.aura.amp.repository.sources

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted on-device storage for streaming-service tokens (Android Keystore AES-GCM, same scheme as
 * AuraCredentialVault). Values are never logged; a value that fails to decrypt reads as absent.
 */
object SourceTokenStore {
    private const val ALIAS = "aura_amp_source_tokens_v1"
    private const val STORE = "aura_source_tokens"

    @Synchronized
    fun get(context: Context, name: String): String? {
        val prefs = context.applicationContext.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val data = prefs.getString("$name.v", null) ?: return null
        val iv = prefs.getString("$name.iv", null) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8).ifBlank { null }
        } catch (_: Exception) { null }
    }

    @Synchronized
    fun put(context: Context, name: String, value: String?) {
        val prefs = context.applicationContext.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        if (value.isNullOrBlank()) {
            prefs.edit().remove("$name.v").remove("$name.iv").apply()
            return
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val bytes = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString("$name.v", Base64.encodeToString(bytes, Base64.NO_WRAP))
                .putString("$name.iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .apply()
        } catch (_: Exception) {}
    }

    fun clear(context: Context, vararg names: String) = names.forEach { put(context, it, null) }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

package no.aura.cortex

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AndroidKeystoreStorage(context: Context, namespace: String = "aura_cortex") : AuraGuard.SecureStorage {
    private val prefs = context.getSharedPreferences("${namespace}_secure", Context.MODE_PRIVATE)
    private val alias = "${namespace}_storage_key"
    // Every Keystore operation is a slow call into the system, and some values
    // are read every minute, so the key and the decrypted values are kept in
    // memory for the life of the process (they never touch disk unencrypted).
    private var cachedKey: SecretKey? = null
    private val values = HashMap<String, String?>()

    private fun key(): SecretKey {
        cachedKey?.let { return it }
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { cachedKey = it; return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        }.generateKey().also { cachedKey = it }
    }

    @Synchronized override fun get(key: String): String? {
        if (values.containsKey(key)) return values[key]
        val stored = prefs.getString(key, null) ?: return null
        return try {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
            cipher.updateAAD(key.toByteArray())
            String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8).also { values[key] = it }
        } catch (e: Exception) { null }
    }

    @Synchronized override fun put(key: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(key.toByteArray())
        val out = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString(key, Base64.encodeToString(out, Base64.NO_WRAP)).commit())
        values[key] = value
    }

    @Synchronized override fun remove(key: String) {
        prefs.edit().remove(key).commit()
        values.remove(key)
    }
}

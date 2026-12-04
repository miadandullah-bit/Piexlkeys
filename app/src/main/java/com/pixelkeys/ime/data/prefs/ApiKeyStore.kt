package com.pixelkeys.ime.data.prefs

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.KeyStore

/**
 * Step 7 — encrypted storage for BYOK API keys.
 *
 * Keys used to live as plaintext in the preferences DataStore. They now
 * live in a single app-private file (`filesDir/api_keys.enc`) encrypted
 * with AES-256/GCM, using a key generated in the Android Keystore that
 * never leaves the device's secure hardware/software keystore. The file
 * content is `Base64(iv) + ":" + Base64(ciphertext)` over a small JSON
 * object mapping provider name -> API key.
 *
 * All operations are defensive: a corrupted file, an invalidated Keystore
 * entry (e.g. after a lock-screen reset) or any crypto failure degrades to
 * "no keys stored" instead of crashing, and the next [put] rewrites the
 * file with a fresh key. Nothing here ever logs a key.
 */
class ApiKeyStore(private val context: Context) {

    private val lock = Any()
    private var cache: MutableMap<AiProvider, String>? = null

    /** Current keys (decrypted, in-memory). Empty when nothing is stored. */
    suspend fun snapshot(): Map<AiProvider, String> = withContext(Dispatchers.IO) {
        synchronized(lock) { loadLocked().toMap() }
    }

    /**
     * Stores [key] for [provider] (blank removes it).
     * Returns false when encryption/persistence failed; callers should keep
     * any previous storage untouched in that case.
     */
    suspend fun put(provider: AiProvider, key: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val updated = loadLocked()
            if (key.isBlank()) updated.remove(provider) else updated[provider] = key
            val persisted = persistLocked(updated)
            if (persisted) cache = updated
            persisted
        }
    }

    // ── Internals (call only while holding [lock]) ───────────────────────────

    private fun loadLocked(): MutableMap<AiProvider, String> {
        cache?.let { return it }
        val loaded = runCatching {
            val file = storeFile()
            if (!file.exists()) return@runCatching mutableMapOf<AiProvider, String>()
            val raw = file.readText().trim()
            val parts = raw.split(":", limit = 2)
            if (parts.size != 2) return@runCatching mutableMapOf<AiProvider, String>()
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = JSONObject(String(cipher.doFinal(cipherBytes), Charsets.UTF_8))
            val map = mutableMapOf<AiProvider, String>()
            for (provider in AiProvider.entries) {
                val value = plain.optString(provider.name, "")
                if (value.isNotBlank()) map[provider] = value
            }
            map
        }.getOrElse { mutableMapOf() }
        cache = loaded
        return loaded
    }

    private fun persistLocked(values: Map<AiProvider, String>): Boolean = runCatching {
        val plain = JSONObject()
        values.forEach { (provider, key) -> if (key.isNotBlank()) plain.put(provider.name, key) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val cipherBytes = cipher.doFinal(plain.toString().toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        val file = storeFile()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(encoded)
        if (!tmp.renameTo(file)) {
            file.writeText(encoded)
            tmp.delete()
        }
        true
    }.getOrElse { false }

    private fun storeFile(): File = File(context.filesDir, FILE_NAME)

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "pixelkeys_api_keys_v1"
        const val FILE_NAME = "api_keys.enc"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}

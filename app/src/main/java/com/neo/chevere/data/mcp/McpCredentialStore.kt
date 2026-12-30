package com.neo.chevere.data.mcp

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypted secret storage boundary for saved MCP server credentials.
 */
interface McpCredentialStore {
    /** Encrypts and persists [secret] associated with [serverId]. */
    suspend fun putSecret(serverId: String, secret: String)

    /** Decrypts and returns the stored secret for [serverId], or `null` if unavailable. */
    suspend fun getSecret(serverId: String): String?

    /** Removes any stored secret associated with [serverId]. */
    suspend fun deleteSecret(serverId: String)
}

/**
 * [McpCredentialStore] backed by Android Keystore AES-256-GCM encryption and private [SharedPreferences].
 *
 * Only IV-prefixed ciphertexts are written to disk; plaintext secrets are never persisted or logged.
 */
@Singleton
class AndroidKeystoreMcpCredentialStore @Inject constructor(
    @ApplicationContext private val context: Context
) : McpCredentialStore {

    private val keyLock = Any()

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override suspend fun putSecret(serverId: String, secret: String): Unit = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        require(iv.size == GCM_IV_LENGTH_BYTES) { "Unexpected GCM IV length." }
        val ciphertext = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        val payload = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, payload, 0, iv.size)
        System.arraycopy(ciphertext, 0, payload, iv.size, ciphertext.size)
        val encoded = Base64.encodeToString(payload, Base64.NO_WRAP)
        check(prefs.edit().putString(secretKey(serverId), encoded).commit()) {
            "Failed to persist encrypted MCP credential."
        }
    }

    override suspend fun getSecret(serverId: String): String? = withContext(Dispatchers.IO) {
        val encoded = prefs.getString(secretKey(serverId), null) ?: return@withContext null
        try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size <= GCM_IV_LENGTH_BYTES) return@withContext null
            val iv = payload.copyOfRange(0, GCM_IV_LENGTH_BYTES)
            val ciphertext = payload.copyOfRange(GCM_IV_LENGTH_BYTES, payload.size)
            val key = getExistingSecretKey() ?: return@withContext null
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: CancellationException) {
            throw e
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    override suspend fun deleteSecret(serverId: String): Unit = withContext(Dispatchers.IO) {
        check(prefs.edit().remove(secretKey(serverId)).commit()) {
            "Failed to delete encrypted MCP credential."
        }
    }

    private fun getExistingSecretKey(): SecretKey? = synchronized(keyLock) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun getOrCreateSecretKey(): SecretKey = synchronized(keyLock) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return@synchronized existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_SIZE_BITS)
            .build()
        generator.init(spec)
        generator.generateKey()
    }

    private fun secretKey(serverId: String): String = "$SECRET_KEY_PREFIX$serverId"

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "chevere_mcp_credentials_v1"
        const val PREFS_NAME = "chevere_mcp_secrets"
        const val SECRET_KEY_PREFIX = "secret_"
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val AES_KEY_SIZE_BITS = 256
        const val GCM_IV_LENGTH_BYTES = 12
        const val GCM_TAG_LENGTH_BITS = 128
    }
}

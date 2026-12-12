package com.aura.amp.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Platform-secure credential vault backed by AndroidKeyStore (AES-256-GCM).
 * In non-Android JVM unit-test environments without AndroidKeyStore, falls back to
 * an owner-only (0600) local AES-256 key inside `filesDir`.
 */
object AndroidSecureVault {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "aura_amp_vault_master_v1"
    private const val VAULT_FILE = "aura_secure_vault.properties"
    private const val TEST_KEY_FILE = ".aura_vault_test.key"
    private const val PREFIX = "enc_v1:"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12

    private val lock = Any()

    private fun vaultFile(context: Context): File = File(context.applicationContext.filesDir, VAULT_FILE)

    private fun getOrCreateMasterKey(context: Context): SecretKey {
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            gen.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            return gen.generateKey()
        }

        // Unit-test / non-AndroidKeyStore JVM fallback
        val keyFile = File(context.applicationContext.filesDir, TEST_KEY_FILE)
        if (keyFile.isFile) {
            val raw = runCatching { Base64.getDecoder().decode(keyFile.readText().trim()) }.getOrNull()
            if (raw != null && raw.size == 32) return SecretKeySpec(raw, "AES")
        }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        keyFile.parentFile?.mkdirs()
        keyFile.writeText(Base64.getEncoder().encodeToString(bytes))
        setOwnerOnlyPermissions(keyFile)
        return SecretKeySpec(bytes, "AES")
    }

    private fun encryptValue(context: Context, plaintext: String): String {
        val key = getOrCreateMasterKey(context)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        return "$PREFIX${b64.encodeToString(iv)}:${b64.encodeToString(ct)}"
    }

    private fun decryptValue(context: Context, stored: String): String? {
        if (!stored.startsWith(PREFIX)) return stored
        val parts = stored.removePrefix(PREFIX).split(':', limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.getDecoder().decode(parts[0])
            val ct = Base64.getDecoder().decode(parts[1])
            require(iv.size == GCM_IV_BYTES)
            val key = getOrCreateMasterKey(context)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun loadProps(context: Context): Properties {
        val f = vaultFile(context)
        return Properties().apply {
            if (f.isFile) runCatching { f.inputStream().use { load(it) } }
        }
    }

    private fun saveProps(context: Context, props: Properties) {
        val f = vaultFile(context)
        f.parentFile?.mkdirs()
        f.outputStream().use { props.store(it, "AuraAmp Android Secure Vault") }
        setOwnerOnlyPermissions(f)
    }

    private fun setOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
    }

    fun get(context: Context, key: String): String? = synchronized(lock) {
        val props = loadProps(context)
        val raw = props.getProperty(key) ?: return null
        decryptValue(context, raw)
    }

    fun put(context: Context, key: String, value: String) = synchronized(lock) {
        val props = loadProps(context)
        props.setProperty(key, encryptValue(context, value))
        saveProps(context, props)
    }

    fun remove(context: Context, key: String) = synchronized(lock) {
        val props = loadProps(context)
        if (props.remove(key) != null) {
            saveProps(context, props)
        }
    }

    fun containsEncryptedEntry(context: Context, key: String): Boolean = synchronized(lock) {
        loadProps(context).getProperty(key)?.startsWith(PREFIX) == true
    }

    @Suppress("UNUSED_PARAMETER")
    private fun unused(u: TimeUnit) = u
}

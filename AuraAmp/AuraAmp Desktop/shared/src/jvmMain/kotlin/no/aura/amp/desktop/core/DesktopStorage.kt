package no.aura.amp.desktop.core

import no.aura.connect.storage.SecureStorage
import java.io.File
import java.net.InetAddress
import java.util.Properties

/**
 * Cross-JVM storage & platform bridge shared between Desktop (macOS/Win/Linux) and Android TV.
 * Android TV calls [configure] at startup in `MainActivity.onCreate` before instantiating stores.
 */
object DesktopStorage {
    @Volatile private var configuredDataDir: File? = null
    @Volatile private var configuredDeviceName: String? = null
    @Volatile var openBrowserHandler: ((String) -> Unit)? = null

    fun configure(
        dataDir: File,
        deviceName: String? = null,
        openBrowser: ((String) -> Unit)? = null,
    ) {
        dataDir.mkdirs()
        configuredDataDir = dataDir
        if (!deviceName.isNullOrBlank()) configuredDeviceName = deviceName.take(28)
        if (openBrowser != null) openBrowserHandler = openBrowser
    }

    val dataDir: File
        get() = configuredDataDir ?: run {
            val home = System.getProperty("user.home").orEmpty()
            val os = System.getProperty("os.name").orEmpty().lowercase()
            when {
                "mac" in os -> File(home, "Library/Application Support/AuraAmp Desktop")
                "win" in os -> File(System.getenv("APPDATA") ?: home, "AuraAmp Desktop")
                else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "auraamp-desktop")
            }.apply { mkdirs() }
        }

    val deviceName: String
        get() = configuredDeviceName ?: ("AuraAmp " + (runCatching {
            InetAddress.getLocalHost().hostName.substringBefore('.')
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Desktop")).take(28)

    private val vaults = HashMap<String, SecureStorage>()

    @Synchronized
    fun vault(namespace: String): SecureStorage {
        val target = File(dataDir, "vault/$namespace.properties")
        return vaults.getOrPut(target.absolutePath) { ScopedFileSecureStorage(target) }
    }

    fun openExternalUrl(url: String): Result<Unit> = runCatching {
        val custom = openBrowserHandler
        if (custom != null) {
            custom(url)
            return@runCatching
        }
        val opened = runCatching {
            val desktopCls = Class.forName("java.awt.Desktop")
            val isSupported = desktopCls.getMethod("isDesktopSupported").invoke(null) as Boolean
            if (isSupported) {
                val desktop = desktopCls.getMethod("getDesktop").invoke(null)
                desktopCls.getMethod("browse", java.net.URI::class.java).invoke(desktop, java.net.URI(url))
                true
            } else false
        }.getOrDefault(false)
        if (!opened) {
            ProcessBuilder("open", url).start()
        }
    }
}

private class ScopedFileSecureStorage(private val file: File) : SecureStorage {
    private val lock = Any()
    private val props = Properties().also { p ->
        if (file.exists()) {
            runCatching { file.inputStream().use { p.load(it) } }
        }
    }

    @Volatile
    private var cachedMasterKey: javax.crypto.SecretKey? = null

    private fun masterKey(): javax.crypto.SecretKey {
        cachedMasterKey?.let { return it }
        synchronized(lock) {
            cachedMasterKey?.let { return it }
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val keyBytes = if ("mac" in os) {
                loadOrCreateMacKeychainKey() ?: loadOrCreateLocalKeyFile()
            } else {
                loadOrCreateLocalKeyFile()
            }
            val key = javax.crypto.spec.SecretKeySpec(keyBytes, "AES")
            cachedMasterKey = key
            return key
        }
    }

    private fun loadOrCreateMacKeychainKey(): ByteArray? = runCatching {
        val account = "vault-master-key"
        val service = "no.aura.amp.vault"
        val readProc = ProcessBuilder(
            "security", "find-generic-password", "-a", account, "-s", service, "-w"
        ).redirectErrorStream(true).start()
        if (readProc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) && readProc.exitValue() == 0) {
            val decoded = runCatching {
                java.util.Base64.getDecoder().decode(readProc.inputStream.bufferedReader().readText().trim())
            }.getOrNull()
            if (decoded != null && decoded.size == 32) return@runCatching decoded
        }
        val fresh = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val b64 = java.util.Base64.getEncoder().encodeToString(fresh)
        val addProc = ProcessBuilder(
            "security", "add-generic-password", "-U", "-a", account, "-s", service, "-w", b64
        ).redirectErrorStream(true).start()
        if (addProc.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) && addProc.exitValue() == 0) {
            fresh
        } else {
            null
        }
    }.getOrNull()

    private fun loadOrCreateLocalKeyFile(): ByteArray {
        val keyFile = File(file.parentFile, ".vault.key")
        if (keyFile.isFile) {
            val raw = runCatching { java.util.Base64.getDecoder().decode(keyFile.readText().trim()) }.getOrNull()
            if (raw != null && raw.size == 32) return raw
        }
        val fresh = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        keyFile.parentFile?.mkdirs()
        keyFile.writeText(java.util.Base64.getEncoder().encodeToString(fresh))
        setOwnerOnlyPermissions(keyFile)
        return fresh
    }

    private fun encrypt(plaintext: String): String {
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, masterKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val b64 = java.util.Base64.getEncoder()
        return "$ENC_PREFIX${b64.encodeToString(iv)}:${b64.encodeToString(ct)}"
    }

    private fun decrypt(stored: String): String? {
        if (!stored.startsWith(ENC_PREFIX)) return stored
        val parts = stored.removePrefix(ENC_PREFIX).split(':', limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val iv = java.util.Base64.getDecoder().decode(parts[0])
            val ct = java.util.Base64.getDecoder().decode(parts[1])
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, masterKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun get(key: String): String? = synchronized(lock) {
        val raw = props.getProperty(key) ?: return null
        val decoded = decrypt(raw) ?: return null
        if (!raw.startsWith(ENC_PREFIX)) {
            props.setProperty(key, encrypt(decoded))
            flushLocked()
        }
        decoded
    }

    override fun put(key: String, value: String) = synchronized(lock) {
        props.setProperty(key, encrypt(value))
        flushLocked()
    }

    override fun remove(key: String) = synchronized(lock) {
        props.remove(key)
        flushLocked()
    }

    override fun keys(): Set<String> = synchronized(lock) {
        props.stringPropertyNames().toSet()
    }

    private fun flushLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, "AuraAmp Secure Storage") }
            setOwnerOnlyPermissions(file)
        }
    }

    private fun setOwnerOnlyPermissions(target: File) {
        target.setReadable(false, false)
        target.setReadable(true, true)
        target.setWritable(false, false)
        target.setWritable(true, true)
    }

    companion object {
        private const val ENC_PREFIX = "enc_v1:"
    }
}

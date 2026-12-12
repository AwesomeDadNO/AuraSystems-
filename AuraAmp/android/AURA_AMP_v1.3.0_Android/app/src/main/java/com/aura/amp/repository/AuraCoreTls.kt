package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * HTTPS to AuraCore on the home network. AuraCore has its own certificate (not from a certificate authority), so
 * AuraAmp remembers AuraCore's key (its "pin", base64 SHA-256 of the public key) when pairing and from then on trusts
 * that exact key for authenticated requests to the paired origin. Other HTTPS traffic uses normal platform trust.
 * Calls carrying the device token go over HTTPS; music and cover links (signed, no token) stay on the
 * plain address, because Chromecast and other receivers cannot check AuraCore's key.
 */
object AuraCoreTls {
    @Volatile private var remembered: PinnedOrigin? = null

    private class PinnedOrigin(val host: String, val port: Int, val pin: String) {
        val socketFactory by lazy {
            val manager = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    val leaf = chain.firstOrNull() ?: throw CertificateException("Missing AuraCore certificate.")
                    leaf.checkValidity()
                    if (pinOf(leaf) != pin) throw CertificateException("AuraCore certificate fingerprint mismatch.")
                }

                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                    throw CertificateException("Client certificate validation is unavailable.")
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }.socketFactory
        }

        fun matches(url: URL) = url.protocol == "https" && host.equals(url.host, ignoreCase = true) && port == url.effectivePort()
    }

    fun pinOf(cert: Certificate): String =
        no.aura.sdk.AuraSdkBridge.computeSpkiPin(cert.publicKey.encoded)

    private fun URL.effectivePort(): Int = if (port == -1) defaultPort else port

    fun load(context: Context) {
        UserPreferences.getAuraCoreServerUrl(context)
    }

    fun load(context: Context, address: String) {
        val pin = UserPreferences.getAuraCorePin(context)
        val url = runCatching { URL(address) }.getOrNull()
        if (url == null || url.protocol != "https" || !validPin(pin)) {
            remembered = null
            return
        }
        val current = remembered
        if (current == null || !current.matches(url) || current.pin != pin) {
            remembered = PinnedOrigin(url.host, url.effectivePort(), pin)
        }
    }

    fun openPinned(url: URL, pin: String): HttpsURLConnection {
        require(validPin(pin)) { "AuraCore requires a valid 44-character SPKI pin." }
        return openPairing(url, pin)
    }

    fun validateClientCertificate(
        certDer: ByteArray,
        expectedSpkiBase64: String,
        lastEpoch: Long,
        presentedEpoch: Long,
        nowUnix: Long = System.currentTimeMillis() / 1000L,
        revoked: Boolean = false,
    ): no.aura.sdk.SdkEpochValidation {
        if (certDer.isEmpty()) {
            return no.aura.sdk.SdkEpochValidation(false, "empty_certificate", lastEpoch)
        }
        val cert = runCatching {
            java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(certDer.inputStream()) as X509Certificate
        }.getOrNull() ?: return no.aura.sdk.SdkEpochValidation(false, "malformed_certificate", lastEpoch)

        val validAtNow = runCatching { cert.checkValidity(java.util.Date(nowUnix * 1000L)) }.isSuccess
        if (!validAtNow) {
            return no.aura.sdk.SdkEpochValidation(false, "certificate_expired", lastEpoch)
        }
        val expectedPin = no.aura.sdk.AuraSdkBridge.computeSpkiPin(expectedSpkiBase64)
        val certPin = pinOf(cert)
        if (expectedPin.isBlank() || certPin != expectedPin) {
            return no.aura.sdk.SdkEpochValidation(false, "certificate_spki_mismatch", lastEpoch)
        }
        val notAfterUnix = cert.notAfter.time / 1000L
        return no.aura.sdk.AuraSdkBridge.validateEpoch(lastEpoch, presentedEpoch, notAfterUnix, nowUnix, revoked)
    }

    /** Opens a credential-bearing request before headers or request bodies are attached. */
    fun openProtected(url: URL): HttpURLConnection {
        val pin = remembered?.also { require(it.matches(url)) { "AuraCore origin changed." } }
        if (url.path != "/api/v1/link/auraguard/enroll") {
            MobileAuraGuard.tailnetRoute(url)?.let { route ->
                return (route.openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false }
            }
        }
        return openHttps(url, pin)
    }

    fun openPairing(url: URL, advertisedPin: String?): HttpsURLConnection {
        require(advertisedPin == null || validPin(advertisedPin)) { "Invalid AuraCore certificate fingerprint." }
        val pinned = advertisedPin?.let { PinnedOrigin(url.host, url.effectivePort(), it) }
        return openHttps(url, pinned)
    }

    private fun openHttps(url: URL, pinned: PinnedOrigin?): HttpsURLConnection {
        require(url.protocol == "https" && url.host.isNotBlank() && url.userInfo == null) {
            "AuraCore credentials require HTTPS. Pair again with a secure AuraCore address."
        }
        return (url.openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            if (pinned != null) {
                sslSocketFactory = pinned.socketFactory
                hostnameVerifier = HostnameVerifier { host, session ->
                    host.equals(pinned.host, ignoreCase = true) &&
                        runCatching { pinOf(session.peerCertificates.first()) == pinned.pin }.getOrDefault(false)
                }
            }
        }
    }

    fun openArtwork(url: URL): HttpURLConnection {
        if (remembered?.matches(url) == true) return openProtected(url)
        return (url.openConnection() as HttpURLConnection).apply { instanceFollowRedirects = true }
    }

    fun validPin(pin: String) = pin.length == 44 && pin.endsWith("=") &&
        pin.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }

    class Encrypted(val url: String, val pin: String, val serverId: String)

    /**
     * Inspects an HTTPS AuraServer directly at `https://<host>:<port>/api/v1/link/info` without sending
     * any credentials. Verifies leaf certificate validity dates AND that its computed SPKI SHA-256
     * matches both the `/api/v1/link/info` `tls.pin` field and optional [expectedPin].
     */
    suspend fun inspectHttpsServer(httpsUrl: String, expectedPin: String? = null): Encrypted? = withContext(Dispatchers.IO) {
        val clean = httpsUrl.trim().trimEnd('/')
        if (!clean.startsWith("https://", ignoreCase = true)) return@withContext null
        runCatching {
            val url = URL("$clean/api/v1/link/info")
            var observedLeafPin: String? = null
            val captureManager = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    val leaf = chain.firstOrNull() ?: throw CertificateException("Missing AuraCore certificate.")
                    leaf.checkValidity()
                    val pin = pinOf(leaf)
                    if (!validPin(pin)) throw CertificateException("Invalid AuraCore certificate key.")
                    if (expectedPin != null && validPin(expectedPin) && pin != expectedPin) {
                        throw CertificateException("AuraCore certificate fingerprint mismatch.")
                    }
                    observedLeafPin = pin
                }

                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                    throw CertificateException("Client certificate validation is unavailable.")
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(captureManager), null) }.socketFactory
            val conn = (url.openConnection() as HttpsURLConnection).apply {
                connectTimeout = 5000; readTimeout = 5000; instanceFollowRedirects = false
                sslSocketFactory = sslFactory
                hostnameVerifier = HostnameVerifier { host, session ->
                    host.equals(url.host, ignoreCase = true) &&
                        runCatching {
                            val cert = session.peerCertificates.firstOrNull() as? X509Certificate ?: return@runCatching false
                            cert.checkValidity()
                            pinOf(cert) == observedLeafPin
                        }.getOrDefault(false)
                }
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val leafPin = observedLeafPin ?: return@runCatching null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tls = json.optJSONObject("tls") ?: return@runCatching null
                val advertisedPin = tls.optString("pin").takeIf(::validPin) ?: return@runCatching null
                if (advertisedPin != leafPin) return@runCatching null
                val port = tls.optInt("port").takeIf { it in 1..65535 }
                    ?: url.port.takeIf { it in 1..65535 }
                    ?: 8443
                val host = url.host ?: return@runCatching null
                val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
                Encrypted("https://$literal:$port", leafPin, json.optString("server_id"))
            } finally { conn.disconnect() }
        }.getOrNull()
    }

    /**
     * Resolves an AuraServer's verified HTTPS endpoint and SPKI pin from either HTTPS (`https://...`)
     * or legacy HTTP (`http://...`, upgrading to HTTPS `/api/v1/link/info`).
     */
    suspend fun encryptedTwin(plainUrl: String, expectedPin: String? = null): Encrypted? = withContext(Dispatchers.IO) {
        val clean = plainUrl.trim().trimEnd('/')
        if (clean.startsWith("https://", ignoreCase = true)) {
            return@withContext inspectHttpsServer(clean, expectedPin)
        }
        if (!clean.startsWith("http://", ignoreCase = true)) return@withContext null
        val fromHttp = runCatching {
            val conn = (URL("$clean/api/v1/link/info").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000; readTimeout = 4000; instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tls = json.optJSONObject("tls") ?: return@runCatching null
                val pin = tls.optString("pin").takeIf(::validPin) ?: return@runCatching null
                if (expectedPin != null && validPin(expectedPin) && pin != expectedPin) return@runCatching null
                val port = tls.optInt("port").takeIf { it in 1..65535 } ?: return@runCatching null
                val host = URL(clean).host ?: return@runCatching null
                val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
                Encrypted("https://$literal:$port", pin, json.optString("server_id"))
            } finally { conn.disconnect() }
        }.getOrNull()
        if (fromHttp != null) return@withContext fromHttp
        val host = runCatching { URL(clean).host }.getOrNull() ?: return@withContext null
        val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
        inspectHttpsServer("https://$literal:8443", expectedPin)
    }

    /** The plain address for music and cover links, given the address calls go to. */
    /** The player's TLS store cannot validate AuraCore's private certificate. Use the paired pin for its media. */
    fun playerUrl(context: Context, relative: String): String {
        val path = runCatching { java.net.URI(relative) }.getOrNull() ?: return ""
        if (path.isAbsolute || path.rawAuthority != null || path.rawFragment != null ||
            path.rawPath?.matches(Regex("/api/(?:v1/)?library/(?:stream|cover)/[A-Za-z0-9_-]{1,128}")) != true) return ""
        val app = context.applicationContext
        val base = UserPreferences.getAuraCoreServerUrl(app).trimEnd('/')
        val token = UserPreferences.getAuraCoreAccessToken(app)
        val pin = UserPreferences.getAuraCorePin(app)
        if (!base.startsWith("https://") || token.isBlank()) return ""
        return DeezerHiFiProxy.proxyGuardedStream { method, range, output ->
            if (base != UserPreferences.getAuraCoreServerUrl(app).trimEnd('/') ||
                token != UserPreferences.getAuraCoreAccessToken(app) || pin != UserPreferences.getAuraCorePin(app) ||
                MobileAuraGuard.active(app)) return@proxyGuardedStream false
            val url = URL(base + relative)
            val connection = (MobileAuraGuard.tailnet(app).api(url)?.openConnection() as? HttpURLConnection)
                ?: openPairing(url, pin.ifBlank { null })
            try {
                connection.instanceFollowRedirects = false
                connection.requestMethod = method
                connection.connectTimeout = 8_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("Authorization", "Bearer $token")
                range?.takeIf { it.length <= 80 && it.matches(Regex("bytes=[0-9]*-[0-9]*")) }
                    ?.let { connection.setRequestProperty("Range", it) }
                val code = connection.responseCode
                val headers = listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")
                    .mapNotNull { name -> connection.getHeaderField(name)?.let { name to it } }.toMap()
                val input = if (method == "GET" && code in 200..299) connection.inputStream else ByteArray(0).inputStream()
                input.use { no.aura.connect.guard.writeAuraGuardMediaResponse(mapOf("status" to code, "headers" to headers), method, it, output) }
                true
            } finally {
                connection.disconnect()
            }
        }.orEmpty()
    }

    fun mediaBase(context: Context, base: String): String =
        UserPreferences.getAuraCorePlainUrl(context).takeIf { it.isNotBlank() && base.startsWith("https://") } ?: base
}

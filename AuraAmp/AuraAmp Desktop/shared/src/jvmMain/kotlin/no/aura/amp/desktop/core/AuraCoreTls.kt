package no.aura.amp.desktop.core

import no.aura.sdk.AuraSdkBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * Desktop port of AuraAmp Android's AuraCoreTls:
 * HTTPS public-key SHA-256 pinning for AuraCore on the home network / Tailscale.
 * Calls carrying the device token go over pinned HTTPS; signed media/cover links use [mediaBase]
 * so receivers (and libVLC/Coil) can fetch them seamlessly.
 */
object AuraCoreTls {
    fun pinOf(cert: Certificate): String = AuraSdkBridge.computeSpkiPin(cert.publicKey.encoded)

    internal fun sameOrigin(first: URI, second: URI): Boolean =
        first.userInfo == null && second.userInfo == null && first.host != null && second.host != null &&
            first.scheme.equals(second.scheme, ignoreCase = true) && first.host.equals(second.host, ignoreCase = true) &&
            effectivePort(first) == effectivePort(second)

    private fun effectivePort(uri: URI): Int =
        if (uri.port != -1) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80

    fun openPinned(uri: URI, pin: String): HttpsURLConnection {
        require(validPin(pin)) { "AuraCore requires a valid 44-character SPKI pin." }
        return openProtected(uri, pin)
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
        val expectedPin = AuraSdkBridge.computeSpkiPin(expectedSpkiBase64)
        val certPin = pinOf(cert)
        if (expectedPin.isBlank() || certPin != expectedPin) {
            return no.aura.sdk.SdkEpochValidation(false, "certificate_spki_mismatch", lastEpoch)
        }
        val notAfterUnix = cert.notAfter.time / 1000L
        return AuraSdkBridge.validateEpoch(lastEpoch, presentedEpoch, notAfterUnix, nowUnix, revoked)
    }

    fun openProtected(uri: URI, pin: String?): HttpsURLConnection {
        require(uri.scheme.equals("https", ignoreCase = true) && uri.host != null && uri.userInfo == null) {
            "AuraCore credentials require HTTPS. Pair again with a secure AuraCore address."
        }
        return (uri.toURL().openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            if (!pin.isNullOrBlank()) {
                require(validPin(pin)) { "Invalid AuraCore certificate fingerprint." }
                sslSocketFactory = pinnedFactory(pin)
                hostnameVerifier = HostnameVerifier { host, session ->
                    host.equals(uri.host, ignoreCase = true) &&
                        runCatching { pinOf(session.peerCertificates.first()) == pin }.getOrDefault(false)
                }
            }
        }
    }

    @Volatile private var cachedFactory: Pair<String, SSLSocketFactory>? = null

    @Synchronized
    private fun pinnedFactory(pin: String): SSLSocketFactory {
        cachedFactory?.takeIf { it.first == pin }?.let { return it.second }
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
        val factory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }.socketFactory
        cachedFactory = pin to factory
        return factory
    }

    fun validPin(pin: String): Boolean =
        pin.length == 44 && pin.endsWith("=") && pin.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }

    data class Encrypted(val url: String, val pin: String, val serverId: String)

    /**
     * Inspects an HTTPS AuraServer directly at `https://<host>:<port>/api/v1/link/info` without sending
     * any credentials. Verifies leaf certificate validity dates AND that its computed SPKI SHA-256
     * matches both the `/api/v1/link/info` `tls.pin` field and optional [expectedPin].
     */
    suspend fun inspectHttpsServer(httpsUrl: String, expectedPin: String? = null): Encrypted? = withContext(Dispatchers.IO) {
        val clean = httpsUrl.trim().trimEnd('/')
        if (!clean.startsWith("https://", ignoreCase = true)) return@withContext null
        runCatching {
            val uri = URI("$clean/api/v1/link/info")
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
            val conn = (uri.toURL().openConnection() as HttpsURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = false
                sslSocketFactory = sslFactory
                hostnameVerifier = HostnameVerifier { host, session ->
                    host.equals(uri.host, ignoreCase = true) &&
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
                val serverId = json.optString("server_id")
                val port = tls.optInt("port").takeIf { it in 1..65535 }
                    ?: uri.port.takeIf { it in 1..65535 }
                    ?: 8443
                val host = uri.host ?: return@runCatching null
                val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
                Encrypted("https://$literal:$port", leafPin, serverId)
            } finally {
                conn.disconnect()
            }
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
            val conn = (URI("$clean/api/v1/link/info").toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 4_000
                readTimeout = 4_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tls = json.optJSONObject("tls") ?: return@runCatching null
                val pin = tls.optString("pin").takeIf(::validPin) ?: return@runCatching null
                if (expectedPin != null && validPin(expectedPin) && pin != expectedPin) return@runCatching null
                val port = tls.optInt("port").takeIf { it in 1..65535 } ?: return@runCatching null
                val host = URI(clean).host ?: return@runCatching null
                val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
                Encrypted("https://$literal:$port", pin, json.optString("server_id"))
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
        if (fromHttp != null) return@withContext fromHttp
        val host = runCatching { URI(clean).host }.getOrNull() ?: return@withContext null
        val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
        inspectHttpsServer("https://$literal:8443", expectedPin)
    }

    fun mediaBase(plainUrl: String?, base: String): String =
        plainUrl?.takeIf { it.isNotBlank() && base.startsWith("https://") } ?: base

    const val KEY_SERVER_URL = "auracore.url"
    const val KEY_PLAIN_URL = "auracore.plainUrl"
    const val KEY_ACCESS_TOKEN = "auracore.token"
    const val KEY_SERVER_ID = "auracore.serverId"
    const val KEY_SERVER_NAME = "auracore.serverName"
    const val KEY_TLS_PIN = "auracore.tlsPin"
    const val KEY_DEVICE_ID = "auracore.deviceId"
    const val KEY_DEVICE_PKCS8 = "auracore.devicePkcs8"
    const val KEY_DEVICE_SPKI = "auracore.deviceSpki"
    const val KEY_DEVICE_PIN = "auracore.devicePin"
    const val KEY_CERT_DER_B64 = "auracore.certDerB64"
    const val KEY_CERT_EPOCH = "auracore.certEpoch"
    const val KEY_CERT_NOT_AFTER = "auracore.certNotAfter"
    const val KEY_CONN_STATE = "auracore.connState"
    const val KEY_REPAIR_REQUIRED = "auracore.rePairRequired"
}

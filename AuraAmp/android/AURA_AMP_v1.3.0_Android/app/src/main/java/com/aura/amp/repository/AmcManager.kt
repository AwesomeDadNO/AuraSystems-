package com.aura.amp.repository

import com.aura.amp.i18n.tr

import android.content.Context
import android.os.Build
import com.aura.amp.data.UserPreferences
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

data class AmcServerInfo(
    val serverId: String,
    val serverName: String,
    val baseUrl: String,
    val apiVersion: Int = 1,
    val tlsPin: String = "",
)

data class AmcPairResult(
    val token: String,
    val serverId: String,
    val serverName: String,
    val baseUrl: String,
    /** Set when paired over AuraCore's encrypted port: the plain address and AuraCore's key. */
    val plainUrl: String? = null,
    val pin: String? = null,
)

data class AmcLibrarySummary(
    val version: String,
    val artists: Int,
    val albums: Int,
    val tracks: Int,
    val scannedAt: String = "",
    val scanning: Boolean = false
)

data class AmcMusicStatus(
    val discover: Boolean = false,
    val sources: Boolean = false,
    val download: Boolean = false,
    val service: String = "",
    val canDownload: Boolean = false
)

data class AmcDownloadJob(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val state: String, // queued, searching, adding, remote, downloading, done, failed, cancelled
    val status: String, // Norwegian text e.g. "Torbox henter (42 %)"
    val progress: Float, // 0.0 to 1.0
    val format: String = "",
    val albumIds: List<String> = emptyList(),
    val mine: Boolean = true,
    val error: String = ""
)

data class AmcMusicSearchItem(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val year: String = "",
    val type: String = "Album",
    val coverUrl: String = "",
    val releaseId: String = "",
    val inLibraryAlbumId: String? = null,
    val inLibraryTrackId: String? = null,
    val isSong: Boolean = false,
    val durationMs: Long = 0L,
    val libraryTrack: Track? = null
)

data class AmcAlbumItem(
    val id: String,
    val title: String,
    val artist: String,
    val artistId: String = "",
    val year: Int = 0,
    val genre: String = "",
    val trackCount: Int = 0,
    val coverUrl: String = "",
    val hasCover: Boolean = false
)

data class AmcSearchResult(
    val libraryTracks: List<Track> = emptyList(),
    val discoverItems: List<AmcMusicSearchItem> = emptyList(),
    val errorMessage: String? = null,
    val superseded: Boolean = false
)

object AmcManager {
    private const val DISCOVERY_PORT = 47132

    private val _libraryTracks = MutableStateFlow<List<Track>>(emptyList())
    val libraryTracks: StateFlow<List<Track>> = _libraryTracks.asStateFlow()

    private val _librarySummary = MutableStateFlow<AmcLibrarySummary?>(null)
    val librarySummary: StateFlow<AmcLibrarySummary?> = _librarySummary.asStateFlow()

    /** Broadcasts AURA-DISCOVER|1 on UDP port 47132 across all LAN subnet broadcasts to discover AuraServer. */
    suspend fun discoverServers(timeoutMs: Long = 3000, context: Context? = null): List<AmcServerInfo> = withContext(Dispatchers.IO) {
        val servers = mutableListOf<AmcServerInfo>()
        var socket: DatagramSocket? = null
        val multicastLock = runCatching {
            val wm = context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            wm?.createMulticastLock("AuraAmpServerDiscovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        try {
            socket = DatagramSocket()
            socket.broadcast = true
            socket.soTimeout = 700

            val probe = "AURA-DISCOVER|1".toByteArray(Charsets.UTF_8)
            val targets = buildList {
                runCatching {
                    java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { ni ->
                        if (ni.isUp && !ni.isLoopback) {
                            ni.interfaceAddresses.forEach { ia ->
                                val bcast = ia.broadcast
                                if (bcast is java.net.Inet4Address) add(bcast)
                            }
                        }
                    }
                }
                add(InetAddress.getByName("255.255.255.255"))
            }.distinctBy { it.hostAddress }

            targets.forEach { addr ->
                runCatching { socket.send(DatagramPacket(probe, probe.size, addr, DISCOVERY_PORT)) }
            }
            kotlinx.coroutines.delay(350)
            targets.forEach { addr ->
                runCatching { socket.send(DatagramPacket(probe, probe.size, addr, DISCOVERY_PORT)) }
            }

            val buffer = ByteArray(4096)
            val startMs = System.currentTimeMillis()
            while (System.currentTimeMillis() - startMs < timeoutMs) {
                try {
                    val recvPacket = DatagramPacket(buffer, buffer.size)
                    socket.receive(recvPacket)
                    val msg = String(recvPacket.data, 0, recvPacket.length, Charsets.UTF_8).trim()
                    val ip = recvPacket.address.hostAddress ?: continue
                    if (msg.startsWith("{")) {
                        runCatching {
                            val obj = JSONObject(msg)
                            val type = obj.optString("type").uppercase()
                            if (type == "CORE" || type == "SERVER") {
                                val serverId = obj.optString("server_id").takeIf { it.isNotBlank() } ?: return@runCatching
                                val serverName = obj.optString("server_name").takeIf { it.isNotBlank() } ?: "AuraServer"
                                val apiVer = obj.optInt("api", 1)
                                val httpsPort = obj.optInt("https_port", obj.optInt("port", 8443)).takeIf { it in 1..65535 } ?: 8443
                                val pin = obj.optString("pin", "").trim()
                                val literal = if (':' in ip && !ip.startsWith("[")) "[$ip]" else ip
                                val baseUrl = "https://$literal:$httpsPort"
                                if (servers.none { it.serverId == serverId || it.baseUrl == baseUrl }) {
                                    servers.add(AmcServerInfo(serverId, serverName, baseUrl, apiVer, pin))
                                }
                            }
                        }
                    } else {
                        val parts = msg.split("|")
                        if (parts.size >= 6 && parts[0] == "AURA-HERE" && (parts[4] == "SERVER" || parts[4] == "CORE")) {
                            val apiVer = parts[1].toIntOrNull() ?: 1
                            val serverId = parts[2]
                            val serverName = parts[3]
                            val port = parts[5].toIntOrNull() ?: 8989
                            val baseUrl = "http://$ip:$port"
                            if (servers.none { it.serverId == serverId || it.baseUrl == baseUrl }) {
                                servers.add(AmcServerInfo(serverId, serverName, baseUrl, apiVer))
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
        } catch (_: Exception) {
        } finally {
            try { socket?.close() } catch (_: Exception) {}
            runCatching { multicastLock?.release() }
        }
        val rankedUrls = no.aura.sdk.AuraSdkBridge.prioritizeEndpoints(servers.map { it.baseUrl })
        val orderMap = rankedUrls.withIndex().associate { (i, u) -> u.trimEnd('/') to i }
        servers.distinctBy { it.serverId }
            .sortedBy { orderMap[it.baseUrl.trimEnd('/')] ?: Int.MAX_VALUE }
    }

    private fun normalizeServerUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull()
        val host = uri?.host.orEmpty()
        return if (uri != null && uri.port == -1 && host.isNotBlank() && !trimmed.startsWith("http://", ignoreCase = true)) {
            val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
            "https://$literal:8443"
        } else {
            withScheme
        }
    }

    /** Claims a 6-digit pairing code from AuraCore / AMC via POST /api/v1/link/claim over pinned HTTPS. */
    suspend fun claimCode(
        baseUrl: String,
        code: String,
        deviceName: String = "AuraAmp (${Build.MODEL ?: "Phone"})",
        deviceId: String? = null,
        qrOffer: CorePairingQr? = null,
        deviceType: no.aura.connect.tailnet.TailnetDeviceType = no.aura.connect.tailnet.TailnetDeviceType.Mobile,
        publicKeySpkiBase64: String? = null,
    ): Result<AmcPairResult> = withContext(Dispatchers.IO) {
        try {
            val plainUrl = normalizeServerUrl(baseUrl)
            if (plainUrl.isBlank()) return@withContext Result.failure(Exception("Enter the AuraServer address (e.g. https://192.168.10.248:8443)."))
            val cleanCode = code.trim().replace(Regex("[^0-9]"), "")
            if (cleanCode.length != 6) return@withContext Result.failure(Exception("The pairing code must be 6 digits."))
            // Enforce verified TLS-pinned HTTPS for all pairing & credential exchange (no insecure HTTP fallback).
            val twin = if (qrOffer == null) AuraCoreTls.encryptedTwin(plainUrl) else null
            val cleanUrl = qrOffer?.address ?: twin?.url ?: plainUrl
            val pin = qrOffer?.pin ?: twin?.pin
            if (!cleanUrl.startsWith("https://", ignoreCase = true) || pin.isNullOrBlank() || !AuraCoreTls.validPin(pin)) {
                return@withContext Result.failure(Exception("Could not verify AuraServer HTTPS/TLS pin at $plainUrl. Check the IP/port (8443) or Tailscale connection."))
            }
            if (qrOffer != null) {
                val info = AuraCoreTls.openPinned(URL("$cleanUrl/api/v1/link/info"), pin).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                try {
                    val serverId = if (info.responseCode == 200) {
                        JSONObject(info.inputStream.bufferedReader().use { it.readText() }).optString("server_id")
                    } else null
                    if (serverId != qrOffer.serverId) {
                        return@withContext Result.failure(Exception("AuraCore server does not match the QR code."))
                    }
                } finally {
                    info.disconnect()
                }
            }

            val resolvedDeviceId = deviceId?.takeIf { it.isNotBlank() }
                ?: ("auraamp_mobile_" + (System.currentTimeMillis() % 100000))
            val resolvedSpki = publicKeySpkiBase64?.takeIf { it.isNotBlank() }
                ?: no.aura.sdk.AuraSdkBridge.generateDeviceIdentity().getOrNull()?.publicKeySpkiBase64
            val sdkReq = no.aura.sdk.AuraSdkBridge.buildClaimRequest(
                baseUrl = cleanUrl,
                code = cleanCode,
                deviceId = resolvedDeviceId,
                name = deviceName,
                deviceType = deviceType.coreType,
                publicKeySpkiBase64 = resolvedSpki,
            ).getOrThrow()

            val body = JSONObject(sdkReq.bodyJson ?: "{}").apply {
                put("application", "auraamp")
                put("code", cleanCode)
                put("device_id", resolvedDeviceId)
                put("name", deviceName)
                put("type", deviceType.coreType)
                if (!resolvedSpki.isNullOrBlank()) put("public_key_base64", resolvedSpki)
            }

            fun postClaim(path: String): Pair<Int, String> {
                val conn = AuraCoreTls.openPinned(URL("$cleanUrl$path"), pin).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    doOutput = true
                    outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val rc = conn.responseCode
                val text = try {
                    (if (rc in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Exception) { "" }
                conn.disconnect()
                return rc to text
            }

            val (responseCode, responseText) = postClaim("/api/v1/link/claim")

            if (responseCode !in 200..299) {
                val errObj = try { JSONObject(responseText) } catch (_: Exception) { null }
                val errMsg = errObj?.optString("error") ?: "HTTP $responseCode"
                val userMsg = when (errMsg) {
                    "wrong_code" -> tr("Wrong or expired pairing code.")
                    "too_many_attempts" -> tr("Too many wrong tries. Try again in a while.")
                    "bad_device" -> tr("Invalid device ID.")
                    else -> tr("Pairing failed: %s (HTTP %s)", errMsg, responseCode)
                }
                return@withContext Result.failure(Exception(userMsg))
            }

            val json = JSONObject(responseText)
            val token = json.optString("token")
            val serverObj = json.optJSONObject("server")
            val serverId = serverObj?.optString("server_id") ?: json.optString("server_id", "auracore")
            val serverName = serverObj?.optString("server_name") ?: json.optString("server_name", "AuraCore")

            if (token.isBlank()) return@withContext Result.failure(Exception("AuraCore sent no device token."))

            if (qrOffer != null && serverId != qrOffer.serverId) {
                return@withContext Result.failure(Exception("AuraCore server does not match the QR code."))
            }
            Result.success(
                AmcPairResult(
                    token = token,
                    serverId = serverId,
                    serverName = serverName,
                    baseUrl = cleanUrl,
                    plainUrl = if (plainUrl.startsWith("http://", ignoreCase = true)) twin?.let { plainUrl } else null,
                    pin = pin,
                )
            )
        } catch (e: Exception) {
            Result.failure(Exception("Could not connect to AuraCore: ${e.message}"))
        }
    }

    /** Renews the mobile device X.509 certificate with P-256 PoP over pinned HTTPS. */
    suspend fun renewDeviceCertificate(
        context: Context,
        challengeBytes: ByteArray = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) },
        nowUnix: Long = System.currentTimeMillis() / 1000L,
    ): Result<Long> = withContext(Dispatchers.IO) {
        if (!UserPreferences.isAuraCoreConnected(context)) {
            return@withContext Result.failure(IllegalStateException("AuraCore is not securely paired"))
        }
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        val pin = UserPreferences.getAuraCorePin(context)
        val identity = UserPreferences.ensureAuraCoreDeviceIdentity(context)
        val reqDesc = no.aura.sdk.AuraSdkBridge.buildCertRenewRequest(
            baseUrl = baseUrl,
            token = token,
            pkcs8Base64 = identity.pkcs8Base64,
            spkiBase64 = identity.publicKeySpkiBase64,
            challengeBytes = challengeBytes,
        ).getOrElse { return@withContext Result.failure(it) }

        val conn = AuraCoreTls.openPinned(URL(reqDesc.url), pin).apply {
            requestMethod = reqDesc.method
            connectTimeout = 8_000
            readTimeout = 8_000
            reqDesc.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            doOutput = true
            outputStream.use { it.write((reqDesc.bodyJson ?: "{}").toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val bytes = runCatching {
            (if (code in 200..299) conn.inputStream else conn.errorStream)?.readBytes() ?: ByteArray(0)
        }.getOrDefault(ByteArray(0))
        val epochHdr = conn.getHeaderField("X-AuraGuard-Epoch")?.toLongOrNull()
        val notAfterHdr = conn.getHeaderField("X-AuraGuard-Cert-NotAfter")?.toLongOrNull()
        conn.disconnect()

        if (code == 401 || code == 403) {
            UserPreferences.markAuraCoreRevoked(context)
            return@withContext Result.failure(SecurityException("Device revoked by AuraCore (HTTP $code)"))
        }
        if (code !in 200..299 || bytes.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Certificate renewal failed: HTTP $code"))
        }

        val lastEpoch = UserPreferences.getAuraCoreCertEpoch(context)
        val presentedEpoch = epochHdr ?: (lastEpoch + 1L)
        val validation = AuraCoreTls.validateClientCertificate(
            certDer = bytes,
            expectedSpkiBase64 = identity.publicKeySpkiBase64,
            lastEpoch = lastEpoch,
            presentedEpoch = presentedEpoch,
            nowUnix = nowUnix,
            revoked = false,
        )
        if (!validation.valid) {
            return@withContext Result.failure(
                SecurityException("Invalid client certificate: ${validation.reason ?: "rejected"}")
            )
        }
        val certB64 = java.util.Base64.getEncoder().encodeToString(bytes)
        val parsedNotAfter = notAfterHdr ?: runCatching {
            (java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(bytes.inputStream()) as java.security.cert.X509Certificate).notAfter.time / 1000L
        }.getOrDefault(0L)
        UserPreferences.saveAuraCoreCertificate(context, certB64, validation.nextEpoch, parsedNotAfter)
        Result.success(validation.nextEpoch)
    }

    /** Verifies active session (`/api/v1/link/me`) + cert epoch/expiry; handles revocation. */
    suspend fun verifySessionAndEpoch(
        context: Context,
        nowUnix: Long = System.currentTimeMillis() / 1000L,
    ): Result<no.aura.sdk.SdkConnectionState> = withContext(Dispatchers.IO) {
        UserPreferences.migrateAuraCoreTrustState(context)
        if (!UserPreferences.isAuraCoreConnected(context)) {
            return@withContext Result.success(
                if (UserPreferences.isAuraCoreRePairRequired(context)) no.aura.sdk.SdkConnectionState.REVOKED
                else no.aura.sdk.SdkConnectionState.DISCONNECTED
            )
        }
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        val pin = UserPreferences.getAuraCorePin(context)
        val req = no.aura.sdk.AuraSdkBridge.buildLinkMeRequest(baseUrl, token)
            .getOrElse { return@withContext Result.failure(it) }
        val conn = AuraCoreTls.openPinned(URL(req.url), pin).apply {
            requestMethod = req.method
            connectTimeout = 6_000
            readTimeout = 6_000
            req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val code = conn.responseCode
        conn.disconnect()
        if (code == 401 || code == 403) {
            UserPreferences.markAuraCoreRevoked(context)
            return@withContext Result.success(no.aura.sdk.SdkConnectionState.REVOKED)
        }
        if (code !in 200..299) {
            return@withContext Result.failure(IllegalStateException("Session check failed: HTTP $code"))
        }
        val certB64 = UserPreferences.getAuraCoreCertDerB64(context)
        val epoch = UserPreferences.getAuraCoreCertEpoch(context)
        val identity = UserPreferences.ensureAuraCoreDeviceIdentity(context)
        val der = if (certB64.isNotBlank()) runCatching { java.util.Base64.getDecoder().decode(certB64) }.getOrDefault(ByteArray(0)) else ByteArray(0)
        val check = AuraCoreTls.validateClientCertificate(der, identity.publicKeySpkiBase64, epoch, epoch, nowUnix, false)
        if (!check.valid) {
            renewDeviceCertificate(context, nowUnix = nowUnix).getOrElse { return@withContext Result.failure(it) }
        }
        UserPreferences.setAuraCoreConnectionState(context, no.aura.sdk.SdkConnectionState.AUTHENTICATED.name)
        Result.success(no.aura.sdk.SdkConnectionState.AUTHENTICATED)
    }

    /** Fetches server status (download availability, debrid service, etc.). */
    suspend fun fetchMusicStatus(context: Context): Result<AmcMusicStatus> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext Result.failure(Exception("Not connected to AMC."))

        try {
            val jsonStr = httpGet(context, baseUrl, "/api/music/status", token) ?: return@withContext Result.failure(Exception("AMC did not answer."))
            val json = JSONObject(jsonStr)
            val status = AmcMusicStatus(
                discover = json.optBoolean("discover", false),
                sources = json.optBoolean("sources", false),
                download = json.optBoolean("download", false),
                service = json.optString("service", ""),
                canDownload = json.optBoolean("can_download", false)
            )
            Result.success(status)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Fetches summary information from AMC / AuraServer library (falls back to /api/media/overview). */
    suspend fun fetchLibrarySummary(context: Context): Result<AmcLibrarySummary> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext Result.failure(Exception("Not connected to AMC."))

        try {
            val libStr = httpGet(context, baseUrl, "/api/library", token)
            if (libStr != null) {
                val json = JSONObject(libStr)
                val summary = AmcLibrarySummary(
                    version = json.optString("version", ""),
                    artists = json.optInt("artists", 0),
                    albums = json.optInt("albums", 0),
                    tracks = json.optInt("tracks", 0),
                    scannedAt = json.optString("scanned_at", ""),
                    scanning = json.optBoolean("scanning", false)
                )
                _librarySummary.value = summary
                return@withContext Result.success(summary)
            }
            val ovStr = httpGet(context, baseUrl, "/api/media/overview?kind=audio&limit=1", token)
                ?: return@withContext Result.failure(Exception("AuraServer did not answer."))
            val ov = JSONObject(ovStr)
            val audioTracks = ov.optJSONObject("counts")?.optInt("audio", 0) ?: 0
            val summary = AmcLibrarySummary(
                version = UserPreferences.getAuraCoreVersion(context),
                artists = 0,
                albums = 0,
                tracks = audioTracks,
                scannedAt = "",
                scanning = ov.optJSONObject("scan_progress")?.optBoolean("scanning", false) ?: false,
            )
            _librarySummary.value = summary
            Result.success(summary)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    data class PagedAmcTracks(
        val tracks: List<Track>,
        val total: Int,
        val offset: Int,
        val limit: Int,
    )

    data class AmcArtistSummary(
        val name: String,
        val trackCount: Int,
        val coverUrl: String = "",
    )

    /** Fetches paginated music tracks from AuraServer/AMC (`tracks` V1 or `items` legacy). */
    suspend fun fetchTracksPage(
        context: Context,
        query: String = "",
        sort: String = "added_desc",
        genre: String = "",
        limit: Int = 100,
        offset: Int = 0,
    ): Result<PagedAmcTracks> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext Result.failure(Exception("Not connected to AuraServer."))
        runCatching {
            val q = StringBuilder("/api/library/tracks?limit=$limit&offset=$offset")
            if (query.isNotBlank()) q.append("&q=").append(URLEncoder.encode(query.trim(), "UTF-8"))
            if (sort.isNotBlank()) q.append("&sort=$sort")
            if (genre.isNotBlank()) q.append("&genre=").append(URLEncoder.encode(genre.trim(), "UTF-8"))
            val jsonStr = httpGet(context, baseUrl, q.toString(), token)
                ?: throw IllegalStateException("AuraServer unavailable")
            val json = JSONObject(jsonStr)
            val items = json.optJSONArray("tracks") ?: json.optJSONArray("items") ?: JSONArray()
            val mediaBase = AuraCoreTls.mediaBase(context, baseUrl)
            val list = mutableListOf<Track>()
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                parseAmcTrack(context, mediaBase, obj)?.let(list::add)
            }
            val total = json.optInt("total", list.size)
            PagedAmcTracks(list, total, offset, limit)
        }
    }

    suspend fun fetchArtists(context: Context): List<AmcArtistSummary> {
        val list = _libraryTracks.value.ifEmpty { fetchMusic(context, limit = 500) }
        return list.groupBy { it.artist.substringBefore(",").trim().ifBlank { "Unknown Artist" } }
            .entries.sortedByDescending { it.value.size }
            .map { (name, tracks) ->
                AmcArtistSummary(name = name, trackCount = tracks.size, coverUrl = tracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty())
            }
    }

    suspend fun fetchGenres(context: Context): List<String> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext emptyList()
        val raw = httpGet(context, baseUrl, "/api/media/overview?kind=audio&limit=1", token) ?: return@withContext emptyList()
        runCatching {
            val arr = JSONObject(raw).optJSONArray("genres") ?: return@runCatching emptyList()
            (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf { g -> g.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    /** Fetches music tracks from AMC / AuraServer library with pagination, sorting and filters. */
    suspend fun fetchMusic(
        context: Context,
        sort: String = "added_desc",
        genre: String = "",
        source: String = "",
        limit: Int = 500,
        offset: Int = 0
    ): List<Track> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext emptyList()

        try {
            val q = StringBuilder("/api/library/tracks?limit=$limit&offset=$offset")
            if (sort.isNotBlank()) q.append("&sort=$sort")
            if (genre.isNotBlank()) q.append("&genre=" + URLEncoder.encode(genre, "UTF-8"))
            if (source.isNotBlank()) q.append("&source=" + URLEncoder.encode(source, "UTF-8"))

            val jsonStr = httpGet(context, baseUrl, q.toString(), token) ?: return@withContext emptyList()
            val json = JSONObject(jsonStr)
            val items = json.optJSONArray("tracks") ?: json.optJSONArray("items") ?: JSONArray()
            val mediaBase = AuraCoreTls.mediaBase(context, baseUrl)
            val list = mutableListOf<Track>()
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                parseAmcTrack(context, mediaBase, obj)?.let(list::add)
            }
            if (genre.isBlank() && source.isBlank() && offset == 0) {
                _libraryTracks.value = list
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Fetches albums from AMC / AuraServer library (`albums` V1 or `items` legacy). */
    suspend fun fetchAlbums(context: Context, sort: String = "recent"): List<AmcAlbumItem> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext emptyList()

        try {
            val jsonStr = httpGet(context, baseUrl, "/api/library/albums?sort=$sort&limit=500", token) ?: return@withContext emptyList()
            val json = JSONObject(jsonStr)
            val items = json.optJSONArray("albums") ?: json.optJSONArray("items") ?: JSONArray()
            val mediaBase = AuraCoreTls.mediaBase(context, baseUrl)
            val list = mutableListOf<AmcAlbumItem>()
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val title = obj.optString("title").ifBlank { "Untitled Album" }
                val artist = obj.optString("artist").ifBlank { "Unknown Artist" }
                val id = obj.optString("id").takeIf { it.isNotBlank() }
                    ?: "${artist.trim().lowercase()}|${title.trim().lowercase()}".hashCode().toUInt().toString(16)
                val coverRel = obj.optString("cover_url", "")
                val coverUrl = when {
                    MobileAuraGuard.active(context) -> MobileAuraGuard.media(context, coverRel)
                    coverRel.startsWith("/api/") && mediaBase.startsWith("https://", ignoreCase = true) ->
                        AuraCoreTls.playerUrl(context, coverRel).ifBlank { buildCoverUrl(mediaBase, coverRel) }
                    else -> buildCoverUrl(mediaBase, coverRel)
                }

                list.add(
                    AmcAlbumItem(
                        id = id,
                        title = title,
                        artist = artist,
                        artistId = obj.optString("artist_id", ""),
                        year = obj.optInt("year", 0),
                        genre = obj.optString("genre", ""),
                        trackCount = obj.optInt("track_count", 0),
                        coverUrl = coverUrl,
                        hasCover = obj.optBoolean("has_cover", coverRel.isNotBlank())
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Unified music search (GET /api/music/search?q=...).
     * Uses 25 second timeout for MusicBrainz lookups and handles "superseded" responses.
     */
    suspend fun searchMusic(
        context: Context,
        query: String
    ): AmcSearchResult = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank() || query.isBlank()) {
            return@withContext AmcSearchResult()
        }

        try {
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val jsonStr = httpGet(context, baseUrl, "/api/music/search?q=$q", token, readTimeoutMs = 25000)
                ?: return@withContext AmcSearchResult(errorMessage = "Could not get an answer from AMC.")
            val json = JSONObject(jsonStr)

            // Check if superseded by a newer query from this device
            if (json.optBoolean("superseded", false)) {
                return@withContext AmcSearchResult(superseded = true)
            }

            val apiError = json.optString("error").takeIf { it.isNotBlank() }

            // 1. Library tracks (AuraServer V1 top-level `tracks` or legacy `library.tracks` / `items`)
            val libTracks = mutableListOf<Track>()
            val libObj = json.optJSONObject("library")
            val tracksArr = json.optJSONArray("tracks")
                ?: libObj?.optJSONArray("tracks")
                ?: json.optJSONArray("items")
                ?: JSONArray()
            for (i in 0 until tracksArr.length()) {
                val obj = tracksArr.optJSONObject(i) ?: continue
                parseAmcTrack(context, AuraCoreTls.mediaBase(context, baseUrl), obj)?.let(libTracks::add)
            }

            // 2. Discoverable albums and songs from MusicBrainz
            val discoverItems = mutableListOf<AmcMusicSearchItem>()

            val albumsArr = json.optJSONArray("albums") ?: JSONArray()
            for (i in 0 until albumsArr.length()) {
                val obj = albumsArr.optJSONObject(i) ?: continue
                val inLibAlbumId = obj.optString("in_library").takeIf { it.isNotBlank() }
                discoverItems.add(
                    AmcMusicSearchItem(
                        id = obj.optString("id"),
                        title = obj.optString("title", "Untitled Album"),
                        artist = obj.optString("artist", "Unknown Artist"),
                        year = obj.optString("year", ""),
                        type = obj.optString("type", "Album"),
                        coverUrl = obj.optString("cover_url", ""),
                        releaseId = obj.optString("id"),
                        inLibraryAlbumId = inLibAlbumId,
                        isSong = false
                    )
                )
            }

            val songsArr = json.optJSONArray("songs") ?: JSONArray()
            for (i in 0 until songsArr.length()) {
                val obj = songsArr.optJSONObject(i) ?: continue
                val inLibTrackId = obj.optString("in_library").takeIf { it.isNotBlank() }
                discoverItems.add(
                    AmcMusicSearchItem(
                        id = obj.optString("id"),
                        title = obj.optString("title", "Untitled Song"),
                        artist = obj.optString("artist", "Unknown Artist"),
                        album = obj.optString("album", ""),
                        year = obj.optString("year", ""),
                        coverUrl = obj.optString("cover_url", ""),
                        releaseId = obj.optString("release_id", obj.optString("id")),
                        inLibraryTrackId = inLibTrackId,
                        isSong = true,
                        durationMs = obj.optLong("duration_ms", 0L)
                    )
                )
            }

            AmcSearchResult(
                libraryTracks = libTracks.distinctBy { it.id },
                discoverItems = discoverItems,
                errorMessage = apiError
            )
        } catch (e: Exception) {
            AmcSearchResult(errorMessage = "Nettverksfeil mot AMC: ${e.message}")
        }
    }

    /**
     * Starts downloading an album or song's parent album to the AMC server.
     * POST /api/music/downloads {"release_id": releaseId}
     */
    suspend fun startDownload(context: Context, releaseId: String): Result<AmcDownloadJob> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext Result.failure(Exception("Not connected to AMC."))

        try {
            val body = JSONObject().apply {
                put("release_id", releaseId.trim())
            }

            val conn = AuraCoreTls.openProtected(URL("$baseUrl/api/music/downloads")).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
                outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }

            val responseCode = conn.responseCode
            val responseText = try {
                (if (responseCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            } catch (_: Exception) { "" }

            if (responseCode !in 200..299) {
                val errObj = try { JSONObject(responseText) } catch (_: Exception) { null }
                val errMsg = errObj?.optString("error") ?: "HTTP $responseCode"
                val userMsg = when (errMsg) {
                    "not_allowed" -> tr("This device may not download.")
                    "too_many" -> tr("Too many downloads running on this device.")
                    else -> tr("Download failed: %s", errMsg)
                }
                return@withContext Result.failure(Exception(userMsg))
            }

            val json = JSONObject(responseText)
            val downloadObj = json.optJSONObject("download") ?: return@withContext Result.failure(Exception("AMC sent an answer AuraAmp cannot read."))
            val job = parseDownloadJob(downloadObj) ?: return@withContext Result.failure(Exception("Could not read the download job."))

            Result.success(job)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Fetches current downloads on the AMC server. */
    suspend fun fetchDownloads(context: Context): List<AmcDownloadJob> = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext emptyList()

        try {
            val jsonStr = httpGet(context, baseUrl, "/api/music/downloads", token) ?: return@withContext emptyList()
            val json = JSONObject(jsonStr)
            val items = json.optJSONArray("items") ?: JSONArray()
            val list = mutableListOf<AmcDownloadJob>()
            for (i in 0 until items.length()) {
                parseDownloadJob(items.optJSONObject(i))?.let(list::add)
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Cancels or removes a download job on the AMC server. */
    suspend fun cancelDownload(context: Context, downloadId: String): Boolean = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank() || downloadId.isBlank()) return@withContext false

        try {
            httpDelete(baseUrl, "/api/music/downloads/$downloadId", token)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Listens to live Server-Sent Events (GET /api/events) from AMC server. */
    suspend fun listenToEvents(
        context: Context,
        onHello: (List<AmcDownloadJob>) -> Unit = {},
        onLibraryUpdated: () -> Unit = {},
        onDownloadUpdated: (AmcDownloadJob) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext

        var conn: HttpURLConnection? = null
        try {
            val url = URL("$baseUrl/api/events")
            conn = AuraCoreTls.openProtected(url).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 0 // Infinite read timeout for long-lived SSE stream
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "text/event-stream")
            }

            if (conn.responseCode !in 200..299) return@withContext

            val reader = conn.inputStream.bufferedReader()
            var currentEvent = ""
            var dataBuffer = StringBuilder()

            while (true) {
                val line = reader.readLine() ?: break
                val trimmed = line.trim()
                if (trimmed.startsWith("event:")) {
                    currentEvent = trimmed.removePrefix("event:").trim()
                } else if (trimmed.startsWith("data:")) {
                    val dataContent = trimmed.removePrefix("data:").trim()
                    if (dataBuffer.isNotEmpty()) dataBuffer.append("\n")
                    dataBuffer.append(dataContent)
                } else if (trimmed.isEmpty() && dataBuffer.isNotEmpty()) {
                    val payload = dataBuffer.toString()
                    dataBuffer = StringBuilder()

                    when (currentEvent) {
                        "hello" -> {
                            try {
                                val json = JSONObject(payload)
                                val downloadsArr = json.optJSONArray("downloads") ?: JSONArray()
                                val jobs = mutableListOf<AmcDownloadJob>()
                                for (i in 0 until downloadsArr.length()) {
                                    parseDownloadJob(downloadsArr.optJSONObject(i))?.let(jobs::add)
                                }
                                onHello(jobs)
                            } catch (_: Exception) {}
                        }
                        "library" -> {
                            onLibraryUpdated()
                        }
                        "download" -> {
                            try {
                                val json = JSONObject(payload)
                                parseDownloadJob(json)?.let { job ->
                                    onDownloadUpdated(job)
                                    if (job.state == "done") {
                                        com.aura.amp.data.AuraNotificationManager.postNotification(
                                            context = context,
                                            title = tr("Music ready on AMC! 🎵"),
                                            message = if (job.artist.isNotBlank()) com.aura.amp.i18n.tr("“%1\$s” by %2\$s is downloaded and ready in your library.", job.title, job.artist)
                                                else com.aura.amp.i18n.tr("“%s” is downloaded and ready in your library.", job.title),
                                            iconEmoji = "☁️"
                                        )
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                    }
                    currentEvent = ""
                }
            }
        } catch (_: Exception) {
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    data class RemoteHubCommandAck(
        val commandId: String,
        val duplicateIgnored: Boolean,
        val targetDeviceId: String,
        val action: String,
        val queueRevision: Long,
        val status: String,
    )

    suspend fun fetchRemoteSessions(context: Context): Result<JSONArray> = withContext(Dispatchers.IO) {
        if (!UserPreferences.isAuraCoreConnected(context)) {
            return@withContext Result.failure(IllegalStateException("AuraCore is not paired"))
        }
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        val pin = UserPreferences.getAuraCorePin(context)
        val req = no.aura.sdk.AuraSdkBridge.buildRemoteDevicesRequest(baseUrl, token)
            .getOrElse { return@withContext Result.failure(it) }
        val (code, body) = executePinnedOrGuard(context, req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            UserPreferences.markAuraCoreRevoked(context)
            return@withContext Result.failure(SecurityException("Unauthorized (HTTP $code)"))
        }
        if (code !in 200..299) {
            return@withContext Result.failure(IllegalStateException("Remote sessions HTTP $code"))
        }
        val arr = runCatching { JSONObject(body).optJSONArray("sessions") }.getOrNull() ?: JSONArray()
        Result.success(arr)
    }

    suspend fun publishRemotePlaybackState(context: Context, stateJson: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        if (!UserPreferences.isAuraCoreConnected(context)) {
            return@withContext Result.failure(IllegalStateException("AuraCore is not paired"))
        }
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        val pin = UserPreferences.getAuraCorePin(context)
        val req = no.aura.sdk.AuraSdkBridge.buildRemoteStateRequest(baseUrl, token, stateJson)
            .getOrElse { return@withContext Result.failure(it) }
        val (code, body) = executePinnedOrGuard(context, req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            UserPreferences.markAuraCoreRevoked(context)
            return@withContext Result.failure(SecurityException("Unauthorized (HTTP $code)"))
        }
        if (code !in 200..299) {
            return@withContext Result.failure(IllegalStateException("Remote state HTTP $code"))
        }
        Result.success(runCatching { JSONObject(body) }.getOrDefault(JSONObject()))
    }

    suspend fun dispatchRemoteCommand(
        context: Context,
        targetDeviceId: String,
        action: String,
        payloadJson: String? = null,
        commandId: String = java.util.UUID.randomUUID().toString(),
        expectedQueueRevision: Long? = null,
    ): Result<RemoteHubCommandAck> = withContext(Dispatchers.IO) {
        if (!UserPreferences.isAuraCoreConnected(context)) {
            return@withContext Result.failure(IllegalStateException("AuraCore is not paired"))
        }
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        val pin = UserPreferences.getAuraCorePin(context)
        val req = no.aura.sdk.AuraSdkBridge.buildRemoteCommandRequest(
            baseUrl = baseUrl,
            token = token,
            targetDeviceId = targetDeviceId,
            action = action,
            payloadJson = payloadJson,
            commandId = commandId,
            expectedQueueRevision = expectedQueueRevision,
        ).getOrElse { return@withContext Result.failure(it) }
        val (code, body) = executePinnedOrGuard(context, req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            if (code == 401) UserPreferences.markAuraCoreRevoked(context)
            return@withContext Result.failure(SecurityException("Remote command rejected (HTTP $code)"))
        }
        if (code == 409) {
            return@withContext Result.failure(IllegalStateException("Queue revision conflict (HTTP 409): $body"))
        }
        if (code !in 200..299) {
            return@withContext Result.failure(IllegalStateException("Remote command HTTP $code: $body"))
        }
        val obj = JSONObject(body)
        Result.success(
            RemoteHubCommandAck(
                commandId = obj.optString("commandId", commandId),
                duplicateIgnored = obj.optBoolean("duplicateIgnored", false),
                targetDeviceId = obj.optString("targetDeviceId", targetDeviceId),
                action = obj.optString("action", action),
                queueRevision = obj.optLong("queueRevision", 0L),
                status = obj.optString("status", "dispatched"),
            )
        )
    }

    private suspend fun executePinnedOrGuard(
        context: Context,
        req: no.aura.sdk.SdkHttpRequestDescriptor,
        baseUrl: String,
        token: String,
        pin: String,
    ): Pair<Int, String> {
        val profile = UserPreferences.getAuraCoreProfileId(context)
        if (MobileAuraGuard.active(context)) {
            val path = java.net.URI(req.url).rawPath
            MobileAuraGuard.request(context, baseUrl, token, req.method, path, profile, req.bodyJson)?.let {
                return it
            }
        }
        val conn = AuraCoreTls.openPinned(URL(req.url), pin).apply {
            requestMethod = req.method
            connectTimeout = 8000
            readTimeout = 8000
            req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            setRequestProperty("X-Profile-ID", profile)
            if (req.bodyJson != null) {
                doOutput = true
                outputStream.use { it.write(req.bodyJson.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val rc = conn.responseCode
            val text = runCatching {
                (if (rc in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            }.getOrDefault("")
            rc to text
        } finally {
            conn.disconnect()
        }
    }

    /** Unpairs the device from AMC server. */
    suspend fun unpair(context: Context): Boolean = withContext(Dispatchers.IO) {
        AuraSyncManager.stopRealtimeSync()
        val baseUrl = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        if (baseUrl.isNotBlank() && token.isNotBlank()) {
            try {
                if (MobileAuraGuard.active(context)) MobileAuraGuard.request(context, baseUrl, token, "DELETE", "/api/v1/link/me")
                else httpDelete(baseUrl, "/api/v1/link/me", token)
            } catch (_: Exception) {}
        }
        MobileAuraGuard.forget(context)
        UserPreferences.clearAmcConnection(context)
        _libraryTracks.value = emptyList()
        _librarySummary.value = null
        AuraSyncManager.onDisconnected()
        true
    }

    private fun buildCoverUrl(baseUrl: String, rel: String): String {
        val trimmed = rel.trim()
        if (trimmed.isBlank()) return ""
        val resolved = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed
        else "${baseUrl.trimEnd('/')}/${trimmed.trimStart('/')}"
        return if ('?' in resolved) "$resolved&size=512" else "$resolved?size=512"
    }

    private fun parseAmcTrack(context: Context, baseUrl: String, item: JSONObject): Track? {
        val rawId = item.optString("id").takeIf { it.isNotBlank() } ?: return null
        val fileStem = item.optString("file_name").substringBeforeLast('.').trim()
        val title = item.optString("title").ifBlank { fileStem }.ifBlank { "Untitled" }
        val artist = item.optString("artist").ifBlank { item.optString("album_artist") }.ifBlank { "Unknown Artist" }
        val album = item.optString("album", "")
        val artId = item.optString("artwork_id", "").trim()
        val coverRel = item.optString("cover_url", "").ifBlank {
            if (artId.isNotBlank()) "/api/library/cover/$artId" else "/api/library/cover/$rawId"
        }
        val coverUrl = when {
            MobileAuraGuard.active(context) -> MobileAuraGuard.media(context, coverRel)
            coverRel.startsWith("/api/") && baseUrl.startsWith("https://", ignoreCase = true) ->
                AuraCoreTls.playerUrl(context, coverRel).ifBlank { buildCoverUrl(baseUrl, coverRel) }
            else -> buildCoverUrl(baseUrl, coverRel)
        }
        val streamRel = item.optString("stream_url", "").ifBlank { "/api/library/stream/$rawId" }
        val streamUrl = if (MobileAuraGuard.active(context)) MobileAuraGuard.media(context, streamRel)
        else AuraCoreTls.playerUrl(context, streamRel)
        val durationMs = item.optLong("duration_ms", 0L).takeIf { it > 0L }
            ?: (item.optLong("duration_seconds", 0L) * 1000L)

        return Track(
            id = "amc:$rawId",
            title = title,
            artist = artist,
            album = album,
            coverUrl = coverUrl,
            streamUrl = streamUrl,
            origin = "amc",
            durationSeconds = (durationMs / 1000L).toInt()
        )
    }

    private fun parseDownloadJob(obj: JSONObject?): AmcDownloadJob? {
        obj ?: return null
        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return null
        val albumIdsArr = obj.optJSONArray("album_ids") ?: JSONArray()
        val albumIds = (0 until albumIdsArr.length()).mapNotNull { albumIdsArr.optString(it) }

        return AmcDownloadJob(
            id = id,
            title = obj.optString("title", "Untitled"),
            artist = obj.optString("artist", ""),
            album = obj.optString("album", ""),
            state = obj.optString("state", "queued"),
            status = obj.optString("status", ""),
            progress = obj.optDouble("progress", 0.0).toFloat(),
            format = obj.optString("format", ""),
            albumIds = albumIds,
            mine = obj.optBoolean("mine", true),
            error = obj.optString("error", "")
        )
    }

    private suspend fun httpGet(context: Context, baseUrl: String, path: String, token: String, readTimeoutMs: Int = 8000): String? {
        if (MobileAuraGuard.active(context)) return MobileAuraGuard.read(context, baseUrl, path, token)
        return try {
            val url = URL("$baseUrl$path")
            val conn = AuraCoreTls.openProtected(url).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode !in 200..299) null
                else conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun httpDelete(baseUrl: String, path: String, token: String) {
        try {
            val url = URL("$baseUrl$path")
            val conn = AuraCoreTls.openProtected(url)
            conn.requestMethod = "DELETE"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Authorization", "Bearer $token")
            try { conn.responseCode } finally { conn.disconnect() }
        } catch (_: Exception) {}
    }
}

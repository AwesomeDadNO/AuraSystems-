package no.aura.amp.desktop.core

import no.aura.connect.pairing.AuraApp
import no.aura.connect.pairing.SiblingRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import no.aura.connect.guard.AuraGuardEndpoint
import no.aura.connect.guard.AuraGuardRenewal
import no.aura.connect.guard.relayAuraGuardMedia
import java.util.concurrent.Semaphore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import no.aura.connect.modules.bundles.AuraAmpBundle
import no.aura.connect.storage.SecureStorage
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder

/**
 * Desktop port of AuraAmp Android's AmcManager + AuraSyncManager + AuraMusicEngine client:
 *  - UDP LAN server discovery (`AURA-DISCOVER|1` on port 47132)
 *  - 6-digit pairing via `POST /api/v1/link/claim` with automatic TLS-pinned HTTPS upgrade (`AuraCoreTls`)
 *  - AuraMusicEngine status (`/api/music/status`), live SSE events (`/api/events`), FLAC streams, albums & search
 *  - Unified AuraConnect Snapshot sync (`/api/auraconnect/snapshot`, `/api/auraconnect/stream`)
 *  - Shared AuraBox / AuraCore profiles (`/api/v1/profiles`)
 */
class DesktopAuraCoreRepository(
    private val vault: SecureStorage = DesktopStorage.vault("auracore"),
    private val guardEndpoint: AuraGuardEndpoint? = null,
    private val guardedHello: (suspend (token: String, fingerprint: String) -> String?)? = null,
    private val tailnet: no.aura.connect.tailnet.AppTailnet? = null,
    private val sharedCoreProfiles: SharedCoreProfileProvider? = null,
    private val siblingBroker: CoreSiblingBrokerProvider? = null,
    val syncEngine: DesktopAuraSyncEngine = DesktopAuraSyncEngine(),
) : AuraCoreRepository {

    private val _connectionInfo = MutableStateFlow(migrateAndLoadSavedInfo())

    init { publishCoreProfile() }

    private fun migrateAndLoadSavedInfo(): AuraCoreConnectionInfo {
        migrateSavedTrustState()
        return loadSavedInfo()
    }

    /**
     * Migrates previously paired trusted server state safely:
     * - Preserves valid `https://` + 44-char SPKI pin + token pairings.
     * - Rejects legacy cleartext `http://` or unpinned entries and requires explicit re-pairing.
     */
    fun migrateSavedTrustState(): Boolean {
        val url = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        if (url.isBlank() && token.isBlank()) return true
        val compatible = url.startsWith("https://", ignoreCase = true) &&
            AuraCoreTls.validPin(pin) && token.isNotBlank()
        if (compatible) {
            vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "false")
            if (vault.get(AuraCoreTls.KEY_CONN_STATE).isNullOrBlank()) {
                vault.put(AuraCoreTls.KEY_CONN_STATE, no.aura.sdk.SdkConnectionState.CONNECTED.name)
            }
            return true
        }
        vault.remove(AuraCoreTls.KEY_ACCESS_TOKEN)
        vault.remove(AuraCoreTls.KEY_CERT_DER_B64)
        vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "true")
        vault.put(AuraCoreTls.KEY_CONN_STATE, no.aura.sdk.SdkConnectionState.REVOKED.name)
        return false
    }

    fun ensureDeviceIdentity(): no.aura.sdk.SdkDeviceIdentity {
        val existingPkcs8 = vault.get(AuraCoreTls.KEY_DEVICE_PKCS8).orEmpty()
        val existingSpki = vault.get(AuraCoreTls.KEY_DEVICE_SPKI).orEmpty()
        val existingPin = vault.get(AuraCoreTls.KEY_DEVICE_PIN).orEmpty()
        if (existingPkcs8.isNotBlank() && existingSpki.isNotBlank() && AuraCoreTls.validPin(existingPin)) {
            return no.aura.sdk.SdkDeviceIdentity(existingPkcs8, existingSpki, existingPin)
        }
        val generated = no.aura.sdk.AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        vault.put(AuraCoreTls.KEY_DEVICE_PKCS8, generated.pkcs8Base64)
        vault.put(AuraCoreTls.KEY_DEVICE_SPKI, generated.publicKeySpkiBase64)
        vault.put(AuraCoreTls.KEY_DEVICE_PIN, generated.spkiPin)
        if (vault.get(AuraCoreTls.KEY_DEVICE_ID).isNullOrBlank()) {
            vault.put(AuraCoreTls.KEY_DEVICE_ID, "auraamp_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12))
        }
        return generated
    }

    private fun getOrCreateDeviceId(): String {
        ensureDeviceIdentity()
        return vault.get(AuraCoreTls.KEY_DEVICE_ID)?.takeIf { it.isNotBlank() }
            ?: ("auraamp_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)).also {
                vault.put(AuraCoreTls.KEY_DEVICE_ID, it)
            }
    }

    private fun publishCoreProfile() {
        val store = sharedCoreProfiles ?: return
        val app = no.aura.connect.pairing.AuraApp.Amp
        val profile = no.aura.connect.pairing.SharedCoreProfile(
            vault.get(AuraCoreTls.KEY_SERVER_ID).orEmpty(),
            vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty(),
            vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty(),
            tailnetTag = no.aura.connect.tailnet.TailnetDeviceType.Desktop.tag,
        )
        if (vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).isNullOrBlank() || !profile.isValid()) store.clear(app)
        else store.publish(app, profile)
    }
    override val connectionInfo: StateFlow<AuraCoreConnectionInfo> = _connectionInfo.asStateFlow()

    private val _syncSnapshot = MutableStateFlow(
        AuraSyncSnapshot(
            enabled = vault.get("aurasync.enabled") != "false",
            lastSyncedMs = vault.get("aurasync.lastSyncedMs")?.toLongOrNull() ?: 0L,
        )
    )
    override val syncSnapshot: StateFlow<AuraSyncSnapshot> = _syncSnapshot.asStateFlow()

    override fun setSyncEnabled(enabled: Boolean) {
        vault.put("aurasync.enabled", enabled.toString())
        _syncSnapshot.value = _syncSnapshot.value.copy(
            enabled = enabled,
            statusMessage = if (enabled) "AuraSync er aktivert" else "AuraSync er slått av",
            errorMessage = null,
        )
    }

    override fun recordSyncOutcome(
        likesCount: Int,
        playlistsCount: Int,
        followedCount: Int,
        statusMessage: String,
        errorMessage: String?,
    ) {
        val now = System.currentTimeMillis()
        if (errorMessage == null) {
            vault.put("aurasync.lastSyncedMs", now.toString())
        }
        _syncSnapshot.value = _syncSnapshot.value.copy(
            active = errorMessage == null,
            lastSyncedMs = if (errorMessage == null) now else _syncSnapshot.value.lastSyncedMs,
            likesCount = likesCount,
            playlistsCount = playlistsCount,
            followedCount = followedCount,
            statusMessage = statusMessage,
            errorMessage = errorMessage,
        )
    }

    @Volatile private var activeSyncProfileId: String = "p_admin"

    override fun setActiveProfileId(profileId: String) {
        activeSyncProfileId = canonicalProfileId(profileId)
    }

    private fun canonicalProfileId(raw: String): String {
        val t = raw.trim()
        return if (t.isBlank() || t == "main" || t == "default") "p_admin" else t
    }

    private fun loadSavedInfo(): AuraCoreConnectionInfo {
        val url = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val name = vault.get(AuraCoreTls.KEY_SERVER_NAME).orEmpty()
        val id = vault.get(AuraCoreTls.KEY_SERVER_ID).orEmpty()
        val plain = vault.get(AuraCoreTls.KEY_PLAIN_URL).orEmpty()
        val repair = vault.get(AuraCoreTls.KEY_REPAIR_REQUIRED) == "true"
        val epoch = vault.get(AuraCoreTls.KEY_CERT_EPOCH)?.toLongOrNull() ?: 0L
        val notAfter = vault.get(AuraCoreTls.KEY_CERT_NOT_AFTER)?.toLongOrNull() ?: 0L
        val devicePin = vault.get(AuraCoreTls.KEY_DEVICE_PIN).orEmpty()
        val connected = !repair && url.startsWith("https://", ignoreCase = true) &&
            AuraCoreTls.validPin(pin) && token.isNotBlank()
        val connState = vault.get(AuraCoreTls.KEY_CONN_STATE)
            ?.takeIf { it.isNotBlank() }
            ?: if (connected) no.aura.sdk.SdkConnectionState.CONNECTED.name else no.aura.sdk.SdkConnectionState.DISCONNECTED.name
        return AuraCoreConnectionInfo(
            connected = connected,
            serverId = id,
            serverName = name.ifBlank { if (connected) "AuraCore" else "" },
            baseUrl = url,
            plainUrl = plain,
            tlsPinned = AuraCoreTls.validPin(pin),
            guardAvailable = guardEndpoint != null && connected && AuraCoreTls.validPin(pin),
            guardActive = guardWanted() && vault.get(guardVaultKey(id, pin)) != null,
            guardWanted = guardWanted(),
            tailnetStatus = tailnet?.status?.value.orEmpty(),
            tailnetAddress = tailnet?.connectedAddress,
            tailnetConfigured = tailnet?.configured == true,
            tailnetEnabled = tailnet?.enabled != false,
            connectionState = connState,
            certEpoch = epoch,
            certNotAfterUnix = notAfter,
            rePairRequired = repair,
            deviceIdentityPin = devicePin,
            statusMessage = when {
                repair -> "Krever ny sikker paring"
                connected -> "Tilkoblet (TLS-pinned HTTPS)"
                else -> "Ikke tilkoblet AuraCore / AuraMusicEngine"
            },
        )
    }

    override suspend fun discoverServers(timeoutMs: Long): List<DiscoveredCoreServer> = withContext(Dispatchers.IO) {
        val servers = mutableListOf<DiscoveredCoreServer>()
        sharedCoreProfiles?.read(no.aura.connect.pairing.AuraApp.Box)?.let { profile ->
            servers.add(DiscoveredCoreServer(profile.serverId, "AuraCore", profile.address, 1))
        }
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            socket.broadcast = true
            socket.soTimeout = 700

            val probe = "AURA-DISCOVER|1".toByteArray(Charsets.UTF_8)
            val targets = buildList {
                runCatching {
                    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { ni ->
                        if (ni.isUp && !ni.isLoopback) {
                            ni.interfaceAddresses.forEach { ia ->
                                val bcast = ia.broadcast
                                if (bcast is Inet4Address) add(bcast)
                            }
                        }
                    }
                }
                add(InetAddress.getByName("255.255.255.255"))
            }.distinctBy { it.hostAddress }
            targets.forEach { addr ->
                runCatching { socket.send(DatagramPacket(probe, probe.size, addr, DISCOVERY_PORT)) }
            }
            runCatching {
                kotlinx.coroutines.delay(350)
                targets.forEach { addr ->
                    runCatching { socket.send(DatagramPacket(probe, probe.size, addr, DISCOVERY_PORT)) }
                }
            }

            val buffer = ByteArray(4096)
            val startMs = System.currentTimeMillis()
            while (System.currentTimeMillis() - startMs < timeoutMs) {
                try {
                    val recv = DatagramPacket(buffer, buffer.size)
                    socket.receive(recv)
                    val msg = String(recv.data, 0, recv.length, Charsets.UTF_8).trim()
                    val ip = recv.address.hostAddress ?: continue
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
                                    servers.add(DiscoveredCoreServer(serverId, serverName, baseUrl, apiVer, pin))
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
                                servers.add(DiscoveredCoreServer(serverId, serverName, baseUrl, apiVer))
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { socket?.close() }
        }
        val rankedUrls = no.aura.sdk.AuraSdkBridge.prioritizeEndpoints(servers.map { it.baseUrl })
        val orderMap = rankedUrls.withIndex().associate { (i, u) -> u.trimEnd('/') to i }
        servers.distinctBy { it.serverId }
            .sortedBy { orderMap[it.baseUrl.trimEnd('/')] ?: Int.MAX_VALUE }
    }

    override suspend fun claimCode(
        baseUrl: String,
        code: String,
        deviceName: String,
    ): Result<AuraCoreConnectionInfo> = withContext(Dispatchers.IO) {
        try {
            val normalizedInput = normalizeBaseUrl(baseUrl)
            if (normalizedInput.isBlank()) return@withContext Result.failure(Exception("Oppgi serveradresse (f.eks. https://192.168.10.248:8443 eller Tailscale-navn)."))
            val cleanCode = code.trim().replace(Regex("[^0-9]"), "")
            if (cleanCode.length != 6) return@withContext Result.failure(Exception("Paringskoden må bestå av 6 sifre."))

            val twin = AuraCoreTls.encryptedTwin(normalizedInput)
            val cleanUrl = twin?.url ?: normalizedInput
            val requiredPin = twin?.pin ?: vault.get(AuraCoreTls.KEY_TLS_PIN)?.takeIf {
                AuraCoreTls.sameOrigin(runCatching { URI(vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()) }.getOrNull() ?: URI("http://invalid.invalid"), URI(cleanUrl))
            }.orEmpty()
            if (!cleanUrl.startsWith("https://", ignoreCase = true) || !AuraCoreTls.validPin(requiredPin)) {
                return@withContext Result.failure(Exception("Kunne ikke verifisere AuraServer HTTPS/TLS-pin på $normalizedInput. Sjekk IP/port (standard 8443) eller Tailscale-tilkobling."))
            }

            val identity = ensureDeviceIdentity()
            val devId = getOrCreateDeviceId()
            val devName = deviceName.ifBlank { DesktopStorage.deviceName }
            val sdkReq = no.aura.sdk.AuraSdkBridge.buildClaimRequest(
                baseUrl = cleanUrl,
                code = cleanCode,
                deviceId = devId,
                name = devName,
                deviceType = "DESKTOP",
                publicKeySpkiBase64 = identity.publicKeySpkiBase64,
            ).getOrThrow()

            val body = JSONObject(sdkReq.bodyJson ?: "{}").apply {
                put("application", "auraamp")
                put("code", cleanCode)
                put("device_id", devId)
                put("name", devName)
                put("type", "DESKTOP")
                put("public_key_base64", identity.publicKeySpkiBase64)
            }

            fun postClaim(base: String, path: String): Pair<Int, String> {
                val conn = AuraCoreTls.openPinned(URI("$base$path"), requiredPin).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    doOutput = true
                    outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val rc = conn.responseCode
                val text = runCatching {
                    (if (rc in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                conn.disconnect()
                return rc to text
            }

            val (responseCode, responseText) = postClaim(cleanUrl, "/api/v1/link/claim")

            if (responseCode !in 200..299) {
                val errMsg = runCatching { JSONObject(responseText).optString("error") }.getOrNull().orEmpty()
                val userMsg = when (errMsg) {
                    "wrong_code" -> "Feil eller utløpt paringskode."
                    "too_many_attempts" -> "For mange feil forsøk. Prøv igjen om litt."
                    "bad_device" -> "Ugyldig enhets-ID."
                    else -> "Paring feilet: ${errMsg.ifBlank { "HTTP $responseCode" }}"
                }
                return@withContext Result.failure(Exception(userMsg))
            }

            val json = JSONObject(responseText)
            val token = json.optString("token")
            val serverObj = json.optJSONObject("server")
            val serverId = serverObj?.optString("server_id")?.takeIf { it.isNotBlank() }
                ?: json.optString("server_id", "auracore")
            val serverName = serverObj?.optString("server_name")?.takeIf { it.isNotBlank() }
                ?: json.optString("server_name", "AuraCore")

            if (token.isBlank()) return@withContext Result.failure(Exception("AuraCore sendte ingen enhetstoken."))

            vault.put(AuraCoreTls.KEY_SERVER_URL, cleanUrl)
            vault.put(AuraCoreTls.KEY_ACCESS_TOKEN, token)
            vault.put(AuraCoreTls.KEY_SERVER_ID, serverId)
            vault.put(AuraCoreTls.KEY_SERVER_NAME, serverName)
            vault.put(AuraCoreTls.KEY_TLS_PIN, requiredPin)
            vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "false")
            vault.put(AuraCoreTls.KEY_CONN_STATE, no.aura.sdk.SdkConnectionState.CONNECTED.name)
            vault.put(AuraCoreTls.KEY_CERT_EPOCH, "0")
            if (normalizedInput.startsWith("http://", ignoreCase = true) && twin != null) {
                vault.put(AuraCoreTls.KEY_PLAIN_URL, normalizedInput)
            } else {
                vault.remove(AuraCoreTls.KEY_PLAIN_URL)
            }

            publishCoreProfile()
            renewDeviceCertificate()
            val info = loadSavedInfo()
            _connectionInfo.value = info
            refreshTailnet()
            ensureAuraGuard()
            Result.success(_connectionInfo.value)
        } catch (e: Exception) {
            Result.failure(Exception("Kunne ikke koble til AuraCore: ${e.message}"))
        }
    }

    private val guardRenewal = AuraGuardRenewal()
    private suspend fun currentGuardIdentity(endpoint: AuraGuardEndpoint, base: String, token: String, key: String): Map<String, Any?>? {
        fun load(): Map<String, Any?>? {
            if (vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) != token || activeGuardVaultKey() != key) return null
            val value = vault.get(key) ?: return null
            return runCatching { jsonMap(JSONObject(value)) }.getOrNull()
        }
        return guardRenewal.current(endpoint, base, token, key, ::load) { old, revised ->
            if (load() != old) false
            else runCatching {
                val value = JSONObject(revised).toString()
                vault.put(key, value)
                vault.get(key) == value
            }.getOrDefault(false)
        }
    }

    private fun guardVaultKey(serverId: String, pin: String) = "auraguard/v1/$serverId/$pin"
    private fun activeGuardVaultKey() = guardVaultKey(
        vault.get(AuraCoreTls.KEY_SERVER_ID).orEmpty(), vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty(),
    )

    private val siblingDeviceIdKey = "aura-sibling-device-id"
    private val sharedNodeKey = "aura-shared-tailnet-node"

    fun offerSiblingBroker() {
        val node = tailnet ?: return
        siblingBroker?.start({ app, id ->
            if (node.connectedAddress == null) return@start null
            val profile = sharedCoreProfiles?.read(AuraApp.Amp) ?: return@start null
            val (base, token) = activeCredentials() ?: return@start null
            val record = activeGuardRecord() ?: return@start null
            val body = JSONObject().put("application", app.application).put("device_id", id)
                .put("name", if (app == AuraApp.Box) "AuraBox" else "AuraAmp").toString()
            val (code, response) = guardedExchange(record, base, token, "POST", "/api/v1/link/apps", null, body)
            if (code !in 200..299) return@start null
            val grant = SiblingRegistration.fromCore(profile, app, id, response) ?: return@start null
            val ports = listOf("port", "device_port").mapNotNull { field ->
                grant.guardOffer[field]?.toString()?.trim('"')?.toIntOrNull()?.takeIf { it in 1..65535 }
            }.toSet()
            node.prepareGuard(base, ports)
            grant
        }, node::dial)
    }

    suspend fun connectFromSibling(): Boolean = withContext(Dispatchers.IO) {
        val broker = siblingBroker ?: return@withContext false
        if (activeCredentials() != null) return@withContext false
        val profile = sharedCoreProfiles?.read(AuraApp.Box) ?: return@withContext false
        if (profile.tailnetTag != "tag:desktop") return@withContext false
        val id = vault.get(siblingDeviceIdKey) ?: java.util.UUID.randomUUID().toString().also {
            vault.put(siblingDeviceIdKey, it)
        }
        val grant = broker.registerFromPeer(id) ?: return@withContext false
        if (activeCredentials() != null || grant.profile != profile) return@withContext false
        vault.put(AuraCoreTls.KEY_SERVER_URL, profile.address)
        vault.put(AuraCoreTls.KEY_SERVER_ID, profile.serverId)
        vault.put(AuraCoreTls.KEY_TLS_PIN, profile.fingerprint)
        vault.put(AuraCoreTls.KEY_ACCESS_TOKEN, grant.token)
        vault.put(sharedNodeKey, activeGuardVaultKey())
        activateAuraGuard(grant.guardOffer.toString())
        _connectionInfo.value = loadSavedInfo()
        publishCoreProfile()
        true
    }

    override suspend fun refreshTailnet(manual: Boolean) = withContext(Dispatchers.IO) {
        val node = tailnet ?: return@withContext
        node.pause()
        updateTailnetInfo(node)
    }

    override suspend fun turnOffTailnet() {
        val node = tailnet ?: return
        node.turnOff()
        updateTailnetInfo(node)
    }

    private fun updateTailnetInfo(node: no.aura.connect.tailnet.AppTailnet) {
        _connectionInfo.value = _connectionInfo.value.copy(
            tailnetStatus = node.status.value,
            tailnetAddress = node.connectedAddress,
            tailnetConfigured = node.configured,
            tailnetEnabled = node.enabled,
        )
    }

    private val guardEnrollment = kotlinx.coroutines.sync.Mutex()
    private fun guardWanted() = vault.get("auraguard-enabled") != "off"
    private fun activeGuardRecord() = if (guardWanted()) vault.get(activeGuardVaultKey()) else null

    override suspend fun setAuraGuardWanted(enabled: Boolean): Boolean {
        val saved = guardEnrollment.withLock {
            val credentials = activeCredentials()
            val raw = vault.get(activeGuardVaultKey())
            if (credentials != null && raw != null && guardWanted() != enabled) {
                val (base, token) = credentials
                val (code, _) = guardedExchange(raw, base, token, "PUT", "/api/v1/link/auraguard",
                    profile = null, body = JSONObject().put("enabled", enabled).toString())
                if (code !in 200..299) return@withLock false
            }
            vault.put("auraguard-enabled", if (enabled) "on" else "off")
            _connectionInfo.value = loadSavedInfo()
            guardWanted() == enabled
        }
        if (saved && enabled) ensureAuraGuard()
        return saved
    }

    override suspend fun ensureAuraGuard(): Boolean = guardEnrollment.withLock {
        if (!guardWanted()) return@withLock false
        if (activeGuardRecord() != null) return@withLock true
        if (guardEndpoint == null || vault.get(AuraCoreTls.KEY_TLS_PIN).isNullOrBlank()) return@withLock false
        withContext(Dispatchers.IO) {
            val (base, token) = activeCredentials() ?: return@withContext false
            val status = httpGet(base, "/api/v1/link/auraguard", token)
                ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@withContext false
            if (!status.optBoolean("guard_available") || !status.optBoolean("guard_enabled")) return@withContext false
            val offer = runCatching {
                val conn = openAuthenticated(URI(base.trimEnd('/') + "/api/v1/link/auraguard/enroll"), token)
                try {
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 5_000
                    conn.readTimeout = 8_000
                    conn.setRequestProperty("Authorization", "Bearer $token")
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.doOutput = true
                    conn.outputStream.use { it.write("{}".toByteArray()) }
                    if (conn.responseCode !in 200..299) return@runCatching null
                    conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull() ?: return@withContext false
            if (activeCredentials() != (base to token)) return@withContext false
            activateAuraGuard(offer)
        }
    }

    private suspend fun activateAuraGuard(offer: String): Boolean = withContext(Dispatchers.IO) {
        val endpoint = guardEndpoint ?: return@withContext false
        val (base, token) = activeCredentials() ?: return@withContext false
        val key = activeGuardVaultKey()
        if (vault.get(AuraCoreTls.KEY_TLS_PIN).isNullOrBlank() || offer.length > 12_000) return@withContext false
        val decoded = runCatching { jsonMap(JSONObject(offer)) }.getOrNull() ?: return@withContext false
        tailnet?.prepareGuard(base, setOfNotNull(AuraGuardEndpoint.port(decoded["port"]), AuraGuardEndpoint.port(decoded["device_port"])))
        val identity = endpoint.enroll(base, token, decoded) ?: return@withContext false
        if (vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) != token || activeGuardVaultKey() != key) return@withContext false
        val raw = JSONObject(identity).toString()
        vault.put(key, raw)
        val saved = vault.get(key) == raw
        if (saved) _connectionInfo.value = loadSavedInfo().copy(statusMessage = "AuraGuard er aktivert.")
        saved
    }

    private fun jsonMap(source: JSONObject): Map<String, Any?> =
        source.keys().asSequence().associateWith { jsonValue(source.get(it)) }

    private fun jsonValue(value: Any?): Any? = when (value) {
        JSONObject.NULL -> null
        is JSONObject -> jsonMap(value)
        is JSONArray -> List(value.length()) { index -> jsonValue(value.get(index)) }
        else -> value
    }

    private suspend fun guardedExchange(
        raw: String, base: String, token: String, method: String, path: String,
        profile: String?, body: String? = null, onEvent: (suspend (Map<String, Any?>) -> Unit)? = null,
    ): Pair<Int, String> {
        val endpoint = guardEndpoint ?: return 503 to ""
        if (vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) != token ||
            !AuraCoreTls.sameOrigin(URI(vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()), URI(base))) return 403 to ""
        val key = activeGuardVaultKey()
        if (vault.get(key) != raw) return 409 to ""
        val identity = currentGuardIdentity(endpoint, base, token, key) ?: return 403 to ""
        val port = AuraGuardEndpoint.port(identity["Port"]) ?: return 403 to ""
        val headers = buildMap {
            put("Accept", listOf("application/json"))
            if (body != null) put("Content-Type", listOf("application/json"))
            if (!profile.isNullOrBlank()) put("X-Profile-ID", listOf(profile))
        }
        val response = endpoint.exchange(base, port, identity + mapOf(
            "Operation" to (if (onEvent == null) "request" else "events"),
            "Token" to token, "Method" to method, "Path" to path, "Headers" to headers, "Body" to body,
        ), onEvent)
        if (vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) != token) return 409 to ""
        return ((response?.get("status") as? Number)?.toInt() ?: 0) to (response?.get("body") as? String).orEmpty()
    }

    override suspend fun loadLibrary(): Result<AuraCoreLibraryData> = withContext(Dispatchers.IO) {
        if (guardedHello != null && activeGuardRecord() == null) {
            val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
            val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
            val reply = if (token.isNotBlank() && pin.isNotBlank()) guardedHello(token, pin) else null
            val valid = reply != null && runCatching {
                val hello = JSONObject(reply)
                hello.optString("protocol") == "AuraConnect/1.0" && hello.optString("role") == "core"
            }.getOrDefault(false)
            if (!valid) {
                val message = "AuraGuard kunne ikke bekrefte tilkoblingen til AuraCore."
                _connectionInfo.value = _connectionInfo.value.copy(statusMessage = message)
                return@withContext Result.failure(Exception(message))
            }
            if (vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) != token || vault.get(AuraCoreTls.KEY_TLS_PIN) != pin) {
                return@withContext Result.failure(Exception("AuraCore-tilkoblingen ble endret."))
            }
        }
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val plainUrl = vault.get(AuraCoreTls.KEY_PLAIN_URL)
        if (baseUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(Exception("Ikke tilkoblet AuraCore."))
        }

        try {
            val mediaBase = AuraCoreTls.mediaBase(plainUrl, baseUrl)

            // 1. AuraMusicEngine capabilities (/api/music/status)
            val musicEngineStatus = httpGet(baseUrl, "/api/music/status", token)?.let { raw ->
                runCatching {
                    val obj = JSONObject(raw)
                    AuraMusicEngineStatus(
                        available = true,
                        discover = obj.optBoolean("discover", false),
                        sources = obj.optBoolean("sources", false),
                        download = obj.optBoolean("download", false),
                        service = obj.optString("service", "AuraMusicEngine"),
                    )
                }.getOrNull()
            } ?: AuraMusicEngineStatus(available = true, service = "AuraMusicEngine")

            // 2. Library summary (AuraServer V1 uses /api/media/overview if /api/library is absent)
            var artistsCount = 0
            var albumsCount = 0
            var tracksCount = 0
            val discoveredGenres = linkedSetOf<String>()
            val libSummary = httpGet(baseUrl, "/api/library", token)
            if (libSummary != null) {
                runCatching {
                    val obj = JSONObject(libSummary)
                    artistsCount = obj.optInt("artists", 0)
                    albumsCount = obj.optInt("albums", 0)
                    tracksCount = obj.optInt("tracks", 0)
                }
            } else {
                httpGet(baseUrl, "/api/media/overview?kind=audio&limit=50", token)?.let { ovRaw ->
                    runCatching {
                        val ov = JSONObject(ovRaw)
                        tracksCount = ov.optJSONObject("counts")?.optInt("audio", 0) ?: 0
                        val genresArr = ov.optJSONArray("genres") ?: JSONArray()
                        for (i in 0 until genresArr.length()) {
                            val g = genresArr.optString(i).trim()
                            if (g.isNotBlank()) discoveredGenres.add(g)
                        }
                    }
                }
            }

            // 3. Resolve granted profile via /api/v1/link/me + AuraSync unified state (with X-Profile-ID + 409 redirect!)
            httpGet(baseUrl, "/api/v1/link/me", token)?.let { meRaw ->
                runCatching {
                    val root = JSONObject(meRaw)
                    val dev = root.optJSONObject("device") ?: root
                    val granted = dev.optJSONArray("sync_profiles")
                    if (granted != null && granted.length() > 0) {
                        val ids = (0 until granted.length()).mapNotNull { i ->
                            granted.optString(i).takeIf { it.isNotBlank() }?.let(::canonicalProfileId)
                        }
                        if (ids.isNotEmpty() && activeSyncProfileId !in ids) {
                            activeSyncProfileId = ids.first()
                        }
                    }
                }
            }

            // 0. AuraSync V1: idempotent migration + flush offline mutations + incremental delta pull (/api/v1/sync)
            val deltaSummary = reconcileSyncLocked()

            val likedIds = mutableSetOf<String>()
            val likedTracks = mutableListOf<TrackItem>()
            val followedArtists = mutableListOf<FollowedArtist>()
            val playlists = mutableListOf<AuraCorePlaylist>()
            val deletedPlaylistIds = linkedSetOf<String>()
            val remoteProfiles = mutableListOf<UserProfile>()
            var syncActive = deltaSummary != null
            var rawSnapshotObj: AuraSnapshot? = null

            // 3. Unified AuraConnect Snapshot (/api/auraconnect/snapshot) — profiles, tokens, & amp module
            val snapReq = no.aura.sdk.AuraSdkBridge.buildSyncSnapshotGetRequest(baseUrl, token, activeSyncProfileId).getOrNull()
            val snapResult = if (snapReq != null) {
                executePinnedOrGuarded(snapReq, baseUrl, token, vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty())
            } else {
                httpGetStatus(baseUrl, "/api/auraconnect/snapshot", token, profileId = activeSyncProfileId)
            }
            snapResult.second.takeIf { snapResult.first in 200..299 && it.isNotBlank() }?.let { raw ->
                runCatching {
                    val snap = AuraJson.decodeFromString<AuraSnapshot>(raw)
                    rawSnapshotObj = snap
                    if (canonicalProfileId(snap.core.activeProfileId) == canonicalProfileId(activeSyncProfileId)) {
                        syncActive = true
                        snap.core.profiles.forEachIndexed { idx, prof ->
                            val localId = if (prof.id in setOf("p_admin", "main", "default", "profile_main")) "main" else prof.id
                            val parsedAvatarIdx = prof.avatarKey.orEmpty().filter { it.isDigit() }.toIntOrNull() ?: idx
                            remoteProfiles.add(
                                UserProfile(
                                    id = localId,
                                    name = prof.name.ifBlank { "Profil ${idx + 1}" },
                                    avatarIndex = parsedAvatarIdx.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1),
                                    customPhotoBase64 = prof.customAvatarBase64?.takeIf { it.isNotBlank() },
                                    isKids = prof.role == no.aura.connect.model.ProfileRole.GUEST,
                                )
                            )
                        }
                        // Parse authoritative `sync_state` (playlists + tombstones + favorites) if present
                        val rawRootJson = JSONObject(raw)
                        val syncStateObj = rawRootJson.optJSONObject("modules")?.optJSONObject("sync_state")
                        if (syncStateObj != null) {
                            parseSyncStateModule(syncStateObj, likedIds, likedTracks, playlists, deletedPlaylistIds)
                        }
                        snap.decodeModule<AuraAmpBundle>(AuraAmpBundle.MODULE_KEY)?.let { amp ->
                            likedIds.addAll(amp.likedTrackIds)
                            amp.followedArtistIds.forEach { aid ->
                                val cleanName = aid.removePrefix("name:")
                                if (cleanName.isNotBlank()) {
                                    followedArtists.add(
                                        FollowedArtist(
                                            name = cleanName,
                                            imageUrl = "",
                                            artistId = if (aid.startsWith("name:")) "" else aid,
                                        )
                                    )
                                }
                            }
                        }
                        val ampLib = rawRootJson.optJSONObject("modules")?.optJSONObject("amp_library")
                        val profilePocket = ampLib?.optJSONObject("byProfile")?.optJSONObject(canonicalProfileId(activeSyncProfileId))
                            ?: ampLib
                        if (profilePocket != null) {
                            parseAmpLibraryPocket(profilePocket, mediaBase, likedIds, likedTracks, playlists, deletedPlaylistIds)
                        }
                    }
                }
            }
            deltaSummary?.let { delta ->
                deletedPlaylistIds.addAll(delta.playlistDeletes)
                delta.updatedPlaylists.forEach { upd ->
                    if (playlists.none { it.id == upd.id }) {
                        playlists.add(
                            AuraCorePlaylist(
                                id = upd.id,
                                title = upd.name,
                                description = upd.description,
                                coverUrl = upd.coverUrl,
                                tracks = upd.tracks,
                            )
                        )
                    }
                }
                delta.likedTracks.forEach { tr ->
                    if (likedTracks.none { it.id == tr.id }) likedTracks.add(tr)
                    likedIds.add(tr.id)
                }
            }
            val finalSnapshotForMerge = rawSnapshotObj ?: AuraSnapshot(
                snapshotId = "delta-${System.currentTimeMillis()}",
                createdAt = System.currentTimeMillis(),
                sourceApp = "auraserver",
                sourceDeviceId = "auraserver",
                core = no.aura.connect.model.CoreBundle(activeProfileId = canonicalProfileId(activeSyncProfileId), profiles = emptyList()),
            )
            val syncMerged = syncEngine.mergeSnapshotState(
                activeProfileId = activeSyncProfileId,
                snapshot = finalSnapshotForMerge,
                incomingPlaylists = playlists.distinctBy { it.id },
                incomingDeletedPlaylistIds = deletedPlaylistIds,
                incomingLikedTracks = likedTracks.distinctBy { it.id },
                incomingLikedIds = likedIds,
                incomingFollows = followedArtists.distinctBy { it.name.lowercase() },
            ).getOrNull()
            val resolvedPlaylists = syncMerged?.playlists ?: playlists
            val resolvedDeletedIds = syncMerged?.deletedPlaylistIds ?: deletedPlaylistIds
            val resolvedLikedIds = syncMerged?.likedTrackIds ?: likedIds
            val resolvedLikedTracks = syncMerged?.likedTracks ?: likedTracks
            val resolvedFollows = syncMerged?.followedArtists ?: followedArtists

            // Also include any AuraCore SQLite profiles (/api/v1/profiles) if snapshot profiles were empty
            if (remoteProfiles.isEmpty()) {
                httpGet(baseUrl, "/api/v1/profiles", token)?.let { raw ->
                    runCatching {
                        val arr = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONObject(raw).optJSONArray("profiles") ?: JSONArray()
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val pid = obj.optString("profile_id").ifBlank { obj.optString("id") }
                            val pname = obj.optString("name").ifBlank { continue }
                            val localId = if (pid in setOf("p_admin", "main", "default")) "main" else pid.ifBlank { "prof_$i" }
                            val avatarRaw = obj.optString("avatar", "")
                            val parsedAvatarIdx = avatarRaw.filter { it.isDigit() }.toIntOrNull()
                                ?: obj.optInt("avatar", obj.optInt("avatar_index", 0))
                            remoteProfiles.add(
                                UserProfile(
                                    id = localId,
                                    name = pname,
                                    avatarIndex = parsedAvatarIdx.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1),
                                    customPhotoBase64 = obj.optString("photo", "").takeIf { it.isNotBlank() },
                                    isKids = obj.optBoolean("child", obj.optBoolean("is_kids", false)),
                                )
                            )
                        }
                    }
                }
            }

            // 5. AuraMusicEngine / AuraServer library tracks (supports both V1 `tracks` and legacy `items`)
            val tracks = mutableListOf<TrackItem>()
            var offset = 0
            val pageSize = 500
            val maxTracks = 2500
            while (offset < maxTracks) {
                val pageRes = fetchTracksPageLocked(baseUrl, token, mediaBase, "", "", pageSize, offset, likedIds)
                    ?: break
                if (pageRes.first.isEmpty()) break
                tracks.addAll(pageRes.first)
                if (pageRes.first.size < pageSize || tracks.size >= pageRes.second) break
                offset += pageSize
            }

            val tracksById = tracks.associateBy { it.id }
            val tracksByRawId = tracks.associateBy { it.id.removePrefix("amc:") }
            fun normKey(title: String, artist: String): String =
                "${title.trim().lowercase()}|${artist.substringBefore(",").trim().lowercase()}"
            val tracksByTitleArtist = tracks.associateBy { normKey(it.title, it.artist) }
            fun findLibraryMatch(t: TrackItem): TrackItem? =
                tracksById[t.id]
                    ?: tracksByRawId[t.id.removePrefix("amc:")]
                    ?: tracksByRawId[t.sourceRef]
                    ?: tracksByTitleArtist[normKey(t.title, t.artist)]

            val enrichedPlaylists = resolvedPlaylists.map { pl ->
                pl.copy(
                    tracks = pl.tracks.mapIndexed { idx, t ->
                        val matched = findLibraryMatch(t)
                        matched?.copy(number = idx + 1) ?: t
                    }
                )
            }
            val enrichedLikes = resolvedLikedTracks.mapIndexed { idx, t ->
                val matched = findLibraryMatch(t)
                matched?.copy(number = idx + 1, isLiked = true) ?: t
            }

            // 6. Albums (supports both AuraServer V1 `albums` without `id` and legacy `items`)
            val albums = mutableListOf<AlbumItem>()
            httpGet(baseUrl, "/api/library/albums?sort=recent&limit=500", token)?.let { raw ->
                runCatching {
                    val root = JSONObject(raw)
                    val items = root.optJSONArray("albums") ?: root.optJSONArray("items") ?: JSONArray()
                    for (i in 0 until items.length()) {
                        val obj = items.optJSONObject(i) ?: continue
                        val title = obj.optString("title").ifBlank { "Uten tittel" }
                        val artist = obj.optString("artist").ifBlank { "Ukjent artist" }
                        val id = obj.optString("id").takeIf { it.isNotBlank() }
                            ?: "${artist.trim().lowercase()}|${title.trim().lowercase()}".hashCode().toUInt().toString(16)
                        val year = obj.optInt("year", 0).let { if (it > 0) it.toString() else "" }
                        val coverRel = obj.optString("cover_url", "")
                        val coverUrl = if (coverRel.isNotBlank()) buildCoverUrl(mediaBase, coverRel) else ""
                        albums.add(
                            AlbumItem(
                                id = "amc_alb:$id",
                                title = title,
                                artist = artist,
                                year = year.ifBlank { "FLAC" },
                                format = "FLAC • AuraServer",
                                artwork = paletteForKey("$artist|$title"),
                                coverUrl = coverUrl,
                                artistId = obj.optString("artist_id", ""),
                                trackCount = obj.optInt("track_count", 0),
                            )
                        )
                    }
                }
            }
            val derivedArtists = tracks
                .groupBy { it.artist.substringBefore(",").trim().ifBlank { "Unknown Artist" } }
                .entries
                .sortedByDescending { it.value.size }
                .map { (artistName, list) ->
                    no.aura.amp.desktop.model.ArtistSummary(
                        name = artistName,
                        imageUrl = list.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty(),
                        artwork = paletteForKey(artistName),
                        trackCount = list.size,
                    )
                }

            val updatedInfo = loadSavedInfo().copy(
                artistsCount = artistsCount.takeIf { it > 0 } ?: tracks.map { it.artist }.distinct().size,
                albumsCount = albumsCount.takeIf { it > 0 } ?: albums.size,
                tracksCount = tracksCount.takeIf { it > 0 } ?: tracks.size,
                musicEngine = musicEngineStatus,
                statusMessage = if (vault.get(AuraCoreTls.KEY_TLS_PIN).isNullOrBlank()) {
                    "AuraMusicEngine aktiv • ${tracks.size} spor"
                } else {
                    "AuraMusicEngine (TLS-pinned) • ${tracks.size} spor"
                },
            )
            _connectionInfo.value = updatedInfo
            _syncSnapshot.value = AuraSyncSnapshot(
                active = syncActive,
                lastSyncedMs = System.currentTimeMillis(),
                likesCount = resolvedLikedIds.size,
                playlistsCount = enrichedPlaylists.size,
                followedCount = resolvedFollows.size,
                statusMessage = if (syncActive) {
                    "AuraSync V1 aktiv (rev ${syncEngine.lastRevision(activeSyncProfileId)}) • ${resolvedLikedIds.size} likte, ${enrichedPlaylists.size} spillelister, ${resolvedFollows.size} fulgte artister"
                } else {
                    "AuraCore tilkoblet (AuraSync ikke rapportert)"
                },
            )

            // 7. AuraMediaEngine Music Videos (/api/v1/media/music-videos) — optional, tab appears only when non-empty
            val musicVideos = mutableListOf<MusicVideoItem>()
            httpGet(baseUrl, "/api/v1/media/music-videos?limit=200&offset=0", token)?.let { raw ->
                runCatching {
                    val items = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    for (i in 0 until items.length()) {
                        val obj = items.optJSONObject(i) ?: continue
                        val vid = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                        val vTitle = obj.optString("title").ifBlank { "Musikkvideo" }
                        val vArtist = obj.optString("artist").ifBlank { "AuraMediaEngine" }
                        val vQuality = obj.optString("quality", "").ifBlank {
                            val h = obj.optInt("height", 0)
                            when {
                                h >= 2000 -> "4K"
                                h >= 1000 -> "1080p"
                                h >= 700 -> "720p"
                                else -> obj.optString("container", "VIDEO").uppercase()
                            }
                        }
                        val streamRel = obj.optString("stream_url", "").ifBlank { "/api/v1/media/stream/$vid" }
                        val rawStream = resolveUrl(mediaBase, streamRel)
                        val proxiedStream = if (rawStream.isNotBlank()) proxyCoreStream(rawStream, token) else ""
                        val posterRel = obj.optString("poster_url", "")
                        val posterUrl = if (posterRel.isNotBlank()) {
                            val rawPoster = resolveUrl(mediaBase, posterRel)
                            if (rawPoster.isNotBlank()) proxyCoreStream(rawPoster, token) else ""
                        } else ""
                        musicVideos.add(
                            MusicVideoItem(
                                id = vid,
                                title = vTitle,
                                artist = vArtist,
                                quality = vQuality,
                                durationSec = (obj.optLong("duration_ms", 0L) / 1000L).toInt().coerceAtLeast(0),
                                width = obj.optInt("width", 0),
                                height = obj.optInt("height", 0),
                                container = obj.optString("container", "mp4"),
                                posterUrl = posterUrl,
                                streamUrl = proxiedStream,
                                artwork = paletteForKey("$vArtist|$vTitle"),
                            )
                        )
                    }
                }
            }

            Result.success(
                AuraCoreLibraryData(
                    tracks = tracks,
                    albums = albums,
                    playlists = enrichedPlaylists,
                    likedTracks = enrichedLikes,
                    likedTrackIds = resolvedLikedIds,
                    followedArtists = resolvedFollows,
                    remoteProfiles = remoteProfiles,
                    musicVideos = musicVideos,
                    artists = derivedArtists,
                    genres = discoveredGenres.toList(),
                    serverUnavailable = false,
                    deletedPlaylistIds = resolvedDeletedIds,
                    connectionInfo = updatedInfo,
                )
            )
        } catch (e: Exception) {
            _connectionInfo.value = _connectionInfo.value.copy(
                statusMessage = "AuraCore utilgjengelig — lokal musikk og Eclipse fungerer fortsatt",
            )
            Result.failure(e)
        }
    }

    private val mediaSlots = Semaphore(12)
    override fun isLiveProxyUrl(url: String): Boolean =
        AuraStreamProxy.isActiveProxyUrl(url, activeGuardRecord() != null)

    override suspend fun resolveTrackStreamUrl(track: TrackItem): String = withContext(Dispatchers.IO) {
        if (isLiveProxyUrl(track.streamUrl)) return@withContext track.streamUrl
        val (baseUrl, token) = activeCredentials() ?: return@withContext ""
        val plainUrl = vault.get(AuraCoreTls.KEY_PLAIN_URL)
        val mediaBase = AuraCoreTls.mediaBase(plainUrl, baseUrl)

        val isExplicitAmc = track.origin.equals("amc", ignoreCase = true) || track.id.startsWith("amc:")
        val rawId = track.sourceRef.ifBlank { track.id.removePrefix("amc:") }
        val nonStaleStream = track.streamUrl.takeUnless { it.startsWith("http://127.0.0.1:") }.orEmpty()
        val upstream = when {
            nonStaleStream.isNotBlank() -> resolveUrl(mediaBase, nonStaleStream)
            isExplicitAmc && rawId.matches(Regex("[A-Za-z0-9_-]{1,128}")) -> {
                if (activeGuardRecord() != null) {
                    val details = httpGet(baseUrl, "/api/library/tracks/$rawId", token)
                        ?.let { runCatching { JSONObject(it) }.getOrNull() }
                    val stream = details?.optString("stream_url").orEmpty()
                    if (stream.isBlank()) return@withContext ""
                    resolveUrl(mediaBase, stream)
                } else "${mediaBase.trimEnd('/')}/api/library/stream/$rawId"
            }
            else -> {
                val q = "${track.artist.substringBefore(",").trim()} ${track.title.trim()}".trim()
                val found = if (q.isNotBlank()) search(q).getOrDefault(emptyList()) else emptyList()
                val exact = found.firstOrNull {
                    it.title.equals(track.title, ignoreCase = true) &&
                        it.artist.substringBefore(",").trim().equals(track.artist.substringBefore(",").trim(), ignoreCase = true)
                } ?: found.firstOrNull { it.title.equals(track.title, ignoreCase = true) }
                return@withContext exact?.streamUrl.orEmpty()
            }
        }
        proxyCoreStream(upstream, token)
    }

    override suspend fun fetchTracksPage(
        query: String,
        genre: String,
        limit: Int,
        offset: Int,
    ): Result<PagedAuraCoreTracks> = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials()
            ?: return@withContext Result.failure(IllegalStateException("AuraCore ikke tilkoblet"))
        val plainUrl = vault.get(AuraCoreTls.KEY_PLAIN_URL)
        val mediaBase = AuraCoreTls.mediaBase(plainUrl, baseUrl)
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val req = no.aura.sdk.AuraSdkBridge.buildLibraryTracksRequest(
            baseUrl = baseUrl,
            token = token,
            query = query.takeIf { it.isNotBlank() },
            genre = genre.takeIf { it.isNotBlank() },
            limit = limit,
            offset = offset,
        ).getOrElse { return@withContext Result.failure(it) }
        val (code, body) = executePinnedOrGuarded(req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
            return@withContext Result.failure(SecurityException("Unauthorized (HTTP $code)"))
        }
        if (code !in 200..299 || body.isBlank()) {
            return@withContext Result.failure(IllegalStateException("AuraCore tracks unavailable (HTTP $code)"))
        }
        val json = JSONObject(body)
        val arr = json.optJSONArray("tracks") ?: json.optJSONArray("items") ?: JSONArray()
        val list = mutableListOf<TrackItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            parseAmcTrack(mediaBase, obj, offset + list.size + 1, emptySet())?.let(list::add)
        }
        val total = json.optInt("total", list.size)
        Result.success(PagedAuraCoreTracks(list, total, offset, limit))
    }

    private fun fetchTracksPageLocked(
        baseUrl: String,
        token: String,
        mediaBase: String,
        query: String,
        genre: String,
        limit: Int,
        offset: Int,
        likedIds: Set<String>,
    ): Pair<List<TrackItem>, Int>? {
        val path = buildString {
            append("/api/library/tracks?limit=$limit&offset=$offset&sort=added_desc")
            if (query.isNotBlank()) append("&q=").append(URLEncoder.encode(query, "UTF-8"))
            if (genre.isNotBlank()) append("&genre=").append(URLEncoder.encode(genre, "UTF-8"))
        }
        val raw = httpGet(baseUrl, path, token) ?: return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val arr = json.optJSONArray("tracks") ?: json.optJSONArray("items") ?: JSONArray()
        val list = mutableListOf<TrackItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            parseAmcTrack(mediaBase, obj, offset + list.size + 1, likedIds)?.let(list::add)
        }
        val total = json.optInt("total", list.size)
        return list to total
    }

    override suspend fun search(query: String): Result<List<TrackItem>> = withContext(Dispatchers.IO) {
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val plainUrl = vault.get(AuraCoreTls.KEY_PLAIN_URL)
        if (baseUrl.isBlank() || token.isBlank() || query.isBlank()) return@withContext Result.success(emptyList())

        try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val raw = httpGet(baseUrl, "/api/music/search?q=$encoded", token, readTimeoutMs = 15_000)
                ?: return@withContext Result.success(emptyList())
            val json = JSONObject(raw)
            if (json.optBoolean("superseded", false)) return@withContext Result.success(emptyList())
            val mediaBase = AuraCoreTls.mediaBase(plainUrl, baseUrl)
            val libTracks = mutableListOf<TrackItem>()
            val tracksArr = json.optJSONArray("tracks")
                ?: json.optJSONObject("library")?.optJSONArray("tracks")
                ?: json.optJSONArray("items")
                ?: JSONArray()
            for (i in 0 until tracksArr.length()) {
                val obj = tracksArr.optJSONObject(i) ?: continue
                parseAmcTrack(mediaBase, obj, i + 1, emptySet())?.let(libTracks::add)
            }
            Result.success(libTracks.distinctBy { it.id })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun syncLike(track: TrackItem, isLiked: Boolean) = withContext(Dispatchers.IO) {
        val pid = canonicalProfileId(activeSyncProfileId)
        syncEngine.recordLike(pid, track, isLiked)
        val flushed = flushPendingMutations(pid)
        val cur = _syncSnapshot.value
        _syncSnapshot.value = cur.copy(
            active = true,
            lastSyncedMs = System.currentTimeMillis(),
            likesCount = (cur.likesCount + if (isLiked) 1 else -1).coerceAtLeast(0),
            statusMessage = if (flushed) cur.statusMessage else "Offline-kø: ${syncEngine.pendingMutationCount(pid)} endringer venter",
        )
    }

    override suspend fun syncFollow(artist: FollowedArtist, following: Boolean) = withContext(Dispatchers.IO) {
        val pid = canonicalProfileId(activeSyncProfileId)
        syncEngine.recordFollow(pid, artist, following)
        val flushed = flushPendingMutations(pid)
        val cur = _syncSnapshot.value
        _syncSnapshot.value = cur.copy(
            active = true,
            lastSyncedMs = System.currentTimeMillis(),
            followedCount = (cur.followedCount + if (following) 1 else -1).coerceAtLeast(0),
            statusMessage = if (flushed) cur.statusMessage else "Offline-kø: ${syncEngine.pendingMutationCount(pid)} endringer venter",
        )
    }

    override suspend fun syncPlaylist(playlist: UserPlaylist, isDelete: Boolean) = withContext(Dispatchers.IO) {
        val pid = canonicalProfileId(activeSyncProfileId)
        syncEngine.recordPlaylist(pid, playlist, isDelete)
        val flushed = flushPendingMutations(pid)
        val cur = _syncSnapshot.value
        _syncSnapshot.value = cur.copy(
            active = true,
            lastSyncedMs = System.currentTimeMillis(),
            statusMessage = if (flushed) cur.statusMessage else "Offline-kø: ${syncEngine.pendingMutationCount(pid)} endringer venter",
        )
    }

    override suspend fun syncPlaylistItem(playlistId: String, track: TrackItem, isDelete: Boolean) {
        withContext(Dispatchers.IO) {
            val pid = canonicalProfileId(activeSyncProfileId)
            syncEngine.recordPlaylistItem(pid, playlistId, track, isDelete)
            flushPendingMutations(pid)
        }
    }

    override suspend fun syncProgress(track: TrackItem, positionMs: Long, durationMs: Long, playing: Boolean) {
        withContext(Dispatchers.IO) {
            val pid = canonicalProfileId(activeSyncProfileId)
            syncEngine.recordProgress(pid, track, positionMs, durationMs, playing)
            flushPendingMutations(pid)
        }
    }

    override suspend fun reconcileSync(): Result<Unit> = withContext(Dispatchers.IO) {
        syncEngine.migrateIfNeeded()
        val res = reconcileSyncLocked()
        if (res != null || activeCredentials() != null) Result.success(Unit)
        else Result.failure(IllegalStateException("AuraCore unavailable — queued ${syncEngine.pendingMutationCount(activeSyncProfileId)} offline changes"))
    }

    private suspend fun reconcileSyncLocked(): DesktopAuraSyncEngine.DeltaApplyResult? {
        syncEngine.migrateIfNeeded()
        val (baseUrl, token) = activeCredentials() ?: return null
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val pid = canonicalProfileId(activeSyncProfileId)
        flushPendingMutations(pid)

        val cursor = syncEngine.lastRevision(pid)
        val req = no.aura.sdk.AuraSdkBridge.buildSyncDeltaRequest(
            baseUrl = baseUrl,
            token = token,
            profileId = pid,
            sinceRevision = if (cursor > 0L) cursor else null,
            limit = 250,
        ).getOrNull() ?: return null

        val (code, body) = executePinnedOrGuarded(req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
            return null
        }
        if (code !in 200..299 || body.isBlank()) return null
        return syncEngine.applyDeltaResponse(pid, body).getOrNull()
    }

    private suspend fun flushPendingMutations(profileId: String): Boolean {
        val (baseUrl, token) = activeCredentials() ?: return false
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val deviceId = getOrCreateDeviceId()
        val pending = syncEngine.pendingMutations(profileId)
        if (pending.isEmpty()) return true
        var allOk = true
        for (mut in pending) {
            val req = if (mut.entityType == "progress") {
                val trimmed = baseUrl.trimEnd('/')
                no.aura.sdk.SdkHttpRequestDescriptor(
                    method = "POST",
                    url = "$trimmed/api/v1/sync/progress",
                    headers = mapOf(
                        "Accept" to "application/json",
                        "Content-Type" to "application/json",
                        "Authorization" to "Bearer $token",
                        "X-Profile-ID" to mut.profileId,
                    ),
                    bodyJson = mut.payloadJson,
                )
            } else {
                no.aura.sdk.AuraSdkBridge.buildSyncDispatchRequest(
                    baseUrl = baseUrl,
                    token = token,
                    profileId = mut.profileId,
                    deviceId = deviceId,
                    module = mut.module,
                    action = mut.action,
                    payloadJson = mut.payloadJson,
                    timestampMs = mut.timestampMs,
                ).getOrNull()
            } ?: continue
            val (code, _) = executePinnedOrGuarded(req, baseUrl, token, pin)
            if (code == 401 || code == 403) {
                markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
                return false
            }
            if (code in 200..299) {
                syncEngine.acknowledgeMutation(mut.profileId, mut.id)
            } else {
                allOk = false
                break
            }
        }
        return allOk
    }

    private fun parseSyncStateModule(
        syncStateObj: JSONObject,
        likedIds: MutableSet<String>,
        likedTracks: MutableList<TrackItem>,
        playlists: MutableList<AuraCorePlaylist>,
        deletedPlaylistIds: MutableSet<String>,
    ) {
        val favs = syncStateObj.optJSONArray("favorites") ?: JSONArray()
        for (i in 0 until favs.length()) {
            val f = favs.optJSONObject(i) ?: continue
            val eid = f.optString("entity_id").ifBlank { f.optString("entityId") }
            if (eid.isBlank()) continue
            val liked = f.optBoolean("liked", true)
            if (!liked) continue
            val fullId = if (eid.startsWith("amc:") || eid.startsWith("deezer:") || eid.startsWith("local:")) eid else "amc:$eid"
            likedIds.add(fullId)
            val title = f.optString("title").ifBlank { fullId }
            val artist = f.optString("artist").ifBlank { "AuraCore" }
            if (likedTracks.none { it.id == fullId }) {
                likedTracks.add(
                    TrackItem(
                        id = fullId,
                        number = likedTracks.size + 1,
                        title = title,
                        artist = artist,
                        album = "",
                        durationSec = 180,
                        qualityLabel = "FLAC",
                        isLiked = true,
                        artwork = paletteForKey("$artist|$title"),
                        origin = if (fullId.startsWith("amc:")) "amc" else "deezer",
                        sourceRef = fullId.removePrefix("amc:"),
                    )
                )
            }
        }
        val pls = syncStateObj.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until pls.length()) {
            val pl = pls.optJSONObject(i) ?: continue
            val plId = pl.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (pl.optBoolean("deleted", false)) {
                deletedPlaylistIds.add(plId)
                continue
            }
            val itemsArr = pl.optJSONArray("items") ?: JSONArray()
            val ordered = (0 until itemsArr.length()).mapNotNull { idx ->
                val it = itemsArr.optJSONObject(idx) ?: return@mapNotNull null
                val mid = it.optString("media_id").ifBlank { it.optString("id") }
                if (mid.isBlank()) return@mapNotNull null
                val pos = it.optInt("position", idx)
                val artist = it.optString("artist").ifBlank { "AuraCore" }
                val album = it.optString("album", "")
                val fullId = if (mid.startsWith("amc:") || mid.startsWith("deezer:") || mid.startsWith("local:")) mid else "amc:$mid"
                pos to TrackItem(
                    id = fullId,
                    number = pos + 1,
                    title = it.optString("title").ifBlank { fullId },
                    artist = artist,
                    album = album,
                    durationSec = (it.optLong("duration_ms", 180_000L) / 1000L).toInt().coerceAtLeast(1),
                    qualityLabel = "FLAC",
                    artwork = paletteForKey("$artist|$album"),
                    origin = it.optString("source", "amc"),
                    sourceRef = fullId.removePrefix("amc:"),
                )
            }.sortedBy { it.first }.mapIndexed { idx, pair -> pair.second.copy(number = idx + 1) }

            playlists.add(
                AuraCorePlaylist(
                    id = plId,
                    title = pl.optString("title").ifBlank { "Spilleliste" },
                    description = pl.optString("description", ""),
                    coverUrl = ordered.firstOrNull()?.coverUrl.orEmpty(),
                    tracks = ordered,
                )
            )
        }
    }

    private fun parseAmpLibraryPocket(
        profilePocket: JSONObject,
        mediaBase: String,
        likedIds: MutableSet<String>,
        likedTracks: MutableList<TrackItem>,
        playlists: MutableList<AuraCorePlaylist>,
        deletedPlaylistIds: MutableSet<String>,
    ) {
        val likes = profilePocket.optJSONArray("likedTracks") ?: JSONArray()
        for (i in 0 until likes.length()) {
            val item = likes.optJSONObject(i) ?: continue
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
            likedIds.add(id)
            if (likedTracks.none { it.id == id }) {
                val artist = item.optString("artist").ifBlank { "Unknown Artist" }
                val album = item.optString("album", "")
                likedTracks.add(
                    TrackItem(
                        id = id,
                        number = likedTracks.size + 1,
                        title = item.optString("title").ifBlank { "Unknown Title" },
                        artist = artist,
                        album = album,
                        durationSec = (item.optLong("durationMs", 180_000L) / 1000L).toInt().coerceAtLeast(1),
                        qualityLabel = "FLAC",
                        isLiked = true,
                        artwork = paletteForKey("$artist|$album"),
                        coverUrl = buildCoverUrl(mediaBase, item.optString("coverUrl", "")),
                        origin = item.optString("origin", if (id.startsWith("amc:")) "amc" else "deezer"),
                        sourceRef = id.removePrefix("amc:"),
                    )
                )
            }
        }
        val pls = profilePocket.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until pls.length()) {
            val pl = pls.optJSONObject(i) ?: continue
            val plId = pl.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (pl.optBoolean("deleted", false)) {
                deletedPlaylistIds.add(plId)
                continue
            }
            if (playlists.any { it.id == plId }) continue
            val tracksArr = pl.optJSONArray("tracks") ?: JSONArray()
            val parsed = (0 until tracksArr.length()).mapNotNull { idx ->
                val tr = tracksArr.optJSONObject(idx) ?: return@mapNotNull null
                val tid = tr.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val artist = tr.optString("artist").ifBlank { "Unknown Artist" }
                val album = tr.optString("album", "")
                TrackItem(
                    id = tid,
                    number = idx + 1,
                    title = tr.optString("title").ifBlank { tid },
                    artist = artist,
                    album = album,
                    durationSec = (tr.optLong("durationMs", 180_000L) / 1000L).toInt().coerceAtLeast(1),
                    qualityLabel = "FLAC",
                    artwork = paletteForKey("$artist|$album"),
                    coverUrl = buildCoverUrl(mediaBase, tr.optString("coverUrl", "")),
                    origin = tr.optString("origin", if (tid.startsWith("amc:")) "amc" else "deezer"),
                    sourceRef = tid.removePrefix("amc:"),
                )
            }
            playlists.add(
                AuraCorePlaylist(
                    id = plId,
                    title = pl.optString("name").ifBlank { pl.optString("title", "Spilleliste") },
                    description = pl.optString("subtitle").ifBlank { pl.optString("description", "") },
                    coverUrl = buildCoverUrl(mediaBase, pl.optString("coverUrl", "")).ifBlank { parsed.firstOrNull()?.coverUrl.orEmpty() },
                    tracks = parsed,
                )
            )
        }
    }

    override suspend fun syncProfile(profile: UserProfile) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        val remoteId = if (profile.id == "main") "p_admin" else profile.id
        val body = JSONObject().apply {
            put("profile_id", remoteId)
            put("name", profile.name)
            put("avatar", profile.avatarIndex)
            put("child", profile.isKids)
            profile.customPhotoBase64?.let { put("photo", it) }
        }
        httpSend(baseUrl, "/api/v1/profiles", "POST", token, body)
    }

    override suspend fun pushSnapshot(snapshot: AuraSnapshot): Boolean = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext false
        activeSyncProfileId = snapshot.core.activeProfileId.ifBlank { "p_admin" }
        val raw = AuraJson.encodeToString(snapshot)
        val ok = httpSendRaw(baseUrl, "/api/auraconnect/snapshot", "POST", token, raw)
        if (ok) {
            _syncSnapshot.value = _syncSnapshot.value.copy(
                active = true,
                lastSyncedMs = System.currentTimeMillis(),
            )
        }
        ok
    }

    override suspend fun pullSnapshot(): AuraSnapshot? = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext null
        val (code, raw) = httpGetStatus(baseUrl, "/api/auraconnect/snapshot", token, profileId = activeSyncProfileId)
        if (code !in 200..299 || raw.isBlank()) return@withContext null
        runCatching { AuraJson.decodeFromString<AuraSnapshot>(raw) }.getOrNull()
    }

    override suspend fun createSystemBackup(snapshot: AuraSnapshot): Result<String> = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials()
            ?: return@withContext Result.failure(IllegalStateException("Connect AuraCore first."))
        val pushed = pushSnapshot(snapshot)
        val triggeredCore = httpSendRaw(baseUrl, "/api/v1/backup/create", "POST", token, "{}")
        if (pushed || triggeredCore) {
            Result.success("System backup saved.")
        } else {
            Result.failure(IllegalStateException("Could not create system backup on AuraCore."))
        }
    }

    private fun httpSendRaw(baseUrl: String, path: String, method: String, token: String, rawJson: String): Boolean = runCatching {
        activeGuardRecord()?.let { raw ->
            val (status, _) = runBlocking {
                guardedExchange(raw, baseUrl, token, method, path, activeSyncProfileId, rawJson)
            }
            return@runCatching status in 200..299
        }
        val conn = openAuthenticated(URI("${baseUrl.trimEnd('/')}$path"), token).apply {
            requestMethod = method
            connectTimeout = 6_000
            readTimeout = 6_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Profile-ID", activeSyncProfileId)
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
        }
        try {
            conn.outputStream.use { it.write(rawJson.toByteArray(Charsets.UTF_8)) }
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    /** Connects to AuraCore's single unified AuraConnect SSE stream (`/api/auraconnect/stream`). */
    override suspend fun observeEvents(onLibraryUpdated: () -> Unit) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        val deviceId = URLEncoder.encode(DesktopStorage.deviceName, "UTF-8")
        while (currentCoroutineContext().isActive) {
            val guarded = activeGuardRecord()
            if (guarded != null) {
                val (_, rawIdentity) = guardedExchange(guarded, baseUrl, token, "GET", "/api/v1/link/me", null)
                val actualId = runCatching { JSONObject(rawIdentity).optJSONObject("device")?.optString("id") }.getOrNull()
                if (!actualId.isNullOrBlank()) {
                    val path = "/api/auraconnect/stream?deviceId=" + URLEncoder.encode(actualId, "UTF-8")
                    guardedExchange(guarded, baseUrl, token, "GET", path, activeSyncProfileId) { onLibraryUpdated() }
                }
                delay(5_000L)
                continue
            }
            var conn: HttpURLConnection? = null
            try {
                conn = openAuthenticated(URI("${baseUrl.trimEnd('/')}/api/auraconnect/stream?deviceId=$deviceId"), token).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 30_000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "text/event-stream")
                }
                if (conn.responseCode in 200..299) {
                    val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                    val blockBuf = StringBuilder()
                    while (currentCoroutineContext().isActive) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) {
                            val block = blockBuf.toString()
                            blockBuf.setLength(0)
                            if (no.aura.sdk.AuraSdkBridge.parseSseFrame(block) != null) {
                                onLibraryUpdated()
                            }
                        } else {
                            blockBuf.appendLine(line)
                            if (line.startsWith("data:")) {
                                onLibraryUpdated()
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { conn?.disconnect() }
            }
            delay(5_000L)
        }
    }

    override suspend fun unpair() = withContext(Dispatchers.IO) {
        val guardKey = activeGuardVaultKey()
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val guarded = vault.get(guardKey)
        if (guarded != null) {
            runCatching { guardedExchange(guarded, baseUrl, token, "DELETE", "/api/v1/link/me", null) }
        } else if (baseUrl.isNotBlank() && token.isNotBlank()) {
            runCatching {
                val conn = openAuthenticated(URI("${baseUrl.trimEnd('/')}/api/v1/link/me"), token).apply {
                    requestMethod = "DELETE"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    setRequestProperty("Authorization", "Bearer $token")
                }
                conn.responseCode
                conn.disconnect()
            }
        }
        vault.remove(guardKey)
        vault.remove(sharedNodeKey)
        vault.remove(AuraCoreTls.KEY_SERVER_URL)
        vault.remove(AuraCoreTls.KEY_PLAIN_URL)
        vault.remove(AuraCoreTls.KEY_ACCESS_TOKEN)
        vault.remove(AuraCoreTls.KEY_SERVER_ID)
        vault.remove(AuraCoreTls.KEY_SERVER_NAME)
        vault.remove(AuraCoreTls.KEY_TLS_PIN)
        _connectionInfo.value = loadSavedInfo()
        _syncSnapshot.value = AuraSyncSnapshot()
        publishCoreProfile()
    }

    /**
     * Renews this device's X.509 client certificate with P-256 Proof-of-Possession over pinned HTTPS,
     * validates SPKI match, expiry, and monotonic epoch, and marks revocation on 401/403.
     */
    suspend fun renewDeviceCertificate(
        challengeBytes: ByteArray = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) },
        nowUnix: Long = System.currentTimeMillis() / 1000L,
    ): Result<Long> = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials()
            ?: return@withContext Result.failure(IllegalStateException("Not paired"))
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        if (!baseUrl.startsWith("https://", ignoreCase = true) || !AuraCoreTls.validPin(pin)) {
            return@withContext Result.failure(IllegalStateException("Pinned HTTPS pairing required"))
        }
        val identity = ensureDeviceIdentity()
        val reqDesc = no.aura.sdk.AuraSdkBridge.buildCertRenewRequest(
            baseUrl = baseUrl,
            token = token,
            pkcs8Base64 = identity.pkcs8Base64,
            spkiBase64 = identity.publicKeySpkiBase64,
            challengeBytes = challengeBytes,
        ).getOrElse { return@withContext Result.failure(it) }

        val conn = AuraCoreTls.openPinned(URI(reqDesc.url), pin).apply {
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
            markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
            return@withContext Result.failure(IllegalStateException("Device revoked (HTTP $code)"))
        }
        if (code !in 200..299 || bytes.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Certificate renewal failed: HTTP $code"))
        }

        val lastEpoch = vault.get(AuraCoreTls.KEY_CERT_EPOCH)?.toLongOrNull() ?: 0L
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
        vault.put(AuraCoreTls.KEY_CERT_DER_B64, certB64)
        vault.put(AuraCoreTls.KEY_CERT_EPOCH, validation.nextEpoch.toString())
        vault.put(AuraCoreTls.KEY_CERT_NOT_AFTER, parsedNotAfter.toString())
        vault.put(AuraCoreTls.KEY_CONN_STATE, no.aura.sdk.SdkConnectionState.AUTHENTICATED.name)
        vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "false")
        _connectionInfo.value = loadSavedInfo()
        Result.success(validation.nextEpoch)
    }

    override suspend fun reconnect(): Result<AuraCoreConnectionInfo> = withContext(Dispatchers.IO) {
        val verifyRes = verifySessionAndEpoch()
        if (verifyRes.isFailure) {
            val info = loadSavedInfo().copy(
                statusMessage = verifyRes.exceptionOrNull()?.message ?: "Kunne ikke koble til AuraServer på nytt",
            )
            _connectionInfo.value = info
            return@withContext Result.failure(verifyRes.exceptionOrNull() ?: IllegalStateException("Reconnect failed"))
        }
        refreshTailnet()
        ensureAuraGuard()
        val info = loadSavedInfo()
        _connectionInfo.value = info
        Result.success(info)
    }

    /** Verifies active session via `/api/v1/link/me` + local certificate epoch/expiry; handles revocation. */
    suspend fun verifySessionAndEpoch(nowUnix: Long = System.currentTimeMillis() / 1000L): Result<no.aura.sdk.SdkConnectionState> =
        withContext(Dispatchers.IO) {
            val (baseUrl, token) = activeCredentials()
                ?: return@withContext Result.success(no.aura.sdk.SdkConnectionState.DISCONNECTED)
            val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
            if (!baseUrl.startsWith("https://", ignoreCase = true) || !AuraCoreTls.validPin(pin)) {
                markDeviceRevoked("Ugyldig eller manglende TLS-pin — ny paring kreves")
                return@withContext Result.failure(SecurityException("Insecure or unpinned session"))
            }
            val req = no.aura.sdk.AuraSdkBridge.buildLinkMeRequest(baseUrl, token)
                .getOrElse { return@withContext Result.failure(it) }
            val conn = AuraCoreTls.openPinned(URI(req.url), pin).apply {
                requestMethod = req.method
                connectTimeout = 6_000
                readTimeout = 6_000
                req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code == 401 || code == 403) {
                markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
                return@withContext Result.success(no.aura.sdk.SdkConnectionState.REVOKED)
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Session check HTTP $code"))
            }

            val certB64 = vault.get(AuraCoreTls.KEY_CERT_DER_B64).orEmpty()
            val epoch = vault.get(AuraCoreTls.KEY_CERT_EPOCH)?.toLongOrNull() ?: 0L
            val identity = ensureDeviceIdentity()
            if (certB64.isBlank()) {
                renewDeviceCertificate(nowUnix = nowUnix).getOrElse { return@withContext Result.failure(it) }
            } else {
                val der = runCatching { java.util.Base64.getDecoder().decode(certB64) }.getOrDefault(ByteArray(0))
                val check = AuraCoreTls.validateClientCertificate(der, identity.publicKeySpkiBase64, epoch, epoch, nowUnix, false)
                if (!check.valid) {
                    renewDeviceCertificate(nowUnix = nowUnix).getOrElse { return@withContext Result.failure(it) }
                }
            }
            vault.put(AuraCoreTls.KEY_CONN_STATE, no.aura.sdk.SdkConnectionState.AUTHENTICATED.name)
            _connectionInfo.value = loadSavedInfo()
            Result.success(no.aura.sdk.SdkConnectionState.AUTHENTICATED)
        }

    data class RemoteHubCommandAck(
        val commandId: String,
        val duplicateIgnored: Boolean,
        val targetDeviceId: String,
        val action: String,
        val queueRevision: Long,
        val status: String,
    )

    suspend fun fetchRemoteSessions(): Result<JSONArray> = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials()
            ?: return@withContext Result.failure(IllegalStateException("Not paired"))
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val req = no.aura.sdk.AuraSdkBridge.buildRemoteDevicesRequest(baseUrl, token)
            .getOrElse { return@withContext Result.failure(it) }
        val (code, body) = executePinnedOrGuarded(req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
            return@withContext Result.failure(SecurityException("Unauthorized (HTTP $code)"))
        }
        if (code !in 200..299) {
            return@withContext Result.failure(IllegalStateException("Remote sessions HTTP $code"))
        }
        val arr = runCatching { JSONObject(body).optJSONArray("sessions") }.getOrNull() ?: JSONArray()
        Result.success(arr)
    }

    suspend fun publishRemotePlaybackState(stateJson: String): Result<JSONObject> = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials()
            ?: return@withContext Result.failure(IllegalStateException("Not paired"))
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val req = no.aura.sdk.AuraSdkBridge.buildRemoteStateRequest(baseUrl, token, stateJson)
            .getOrElse { return@withContext Result.failure(it) }
        val (code, body) = executePinnedOrGuarded(req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
            return@withContext Result.failure(SecurityException("Unauthorized (HTTP $code)"))
        }
        if (code !in 200..299) {
            return@withContext Result.failure(IllegalStateException("Remote state HTTP $code"))
        }
        Result.success(runCatching { JSONObject(body) }.getOrDefault(JSONObject()))
    }

    suspend fun dispatchRemoteCommand(
        targetDeviceId: String,
        action: String,
        payloadJson: String? = null,
        commandId: String = java.util.UUID.randomUUID().toString(),
        expectedQueueRevision: Long? = null,
    ): Result<RemoteHubCommandAck> = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials()
            ?: return@withContext Result.failure(IllegalStateException("Not paired"))
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val req = no.aura.sdk.AuraSdkBridge.buildRemoteCommandRequest(
            baseUrl = baseUrl,
            token = token,
            targetDeviceId = targetDeviceId,
            action = action,
            payloadJson = payloadJson,
            commandId = commandId,
            expectedQueueRevision = expectedQueueRevision,
        ).getOrElse { return@withContext Result.failure(it) }
        val (code, body) = executePinnedOrGuarded(req, baseUrl, token, pin)
        if (code == 401 || code == 403) {
            if (code == 401) markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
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

    suspend fun observeRemoteStream(
        lastEventId: String? = null,
        maxEvents: Int = Int.MAX_VALUE,
        onEvent: (no.aura.sdk.SdkSseEvent) -> Unit,
    ): Result<String?> = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials()
            ?: return@withContext Result.failure(IllegalStateException("Not paired"))
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val req = no.aura.sdk.AuraSdkBridge.buildRemoteStreamRequest(baseUrl, token, lastEventId)
            .getOrElse { return@withContext Result.failure(it) }
        val conn = AuraCoreTls.openPinned(URI(req.url), pin).apply {
            requestMethod = req.method
            connectTimeout = 8_000
            readTimeout = 30_000
            req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        var latestId = lastEventId
        var count = 0
        try {
            val code = conn.responseCode
            if (code == 401 || code == 403) {
                markDeviceRevoked("Enhetstilgangen ble tilbakekalt av AuraCore")
                return@withContext Result.failure(SecurityException("Unauthorized stream (HTTP $code)"))
            }
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("Remote stream HTTP $code"))
            }
            val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
            val blockBuf = StringBuilder()
            while (currentCoroutineContext().isActive && count < maxEvents) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) {
                    val block = blockBuf.toString()
                    blockBuf.setLength(0)
                    no.aura.sdk.AuraSdkBridge.parseSseFrame(block)?.let { ev ->
                        if (!ev.id.isNullOrBlank()) latestId = ev.id
                        onEvent(ev)
                        count++
                    }
                } else {
                    blockBuf.appendLine(line)
                }
            }
            Result.success(latestId)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private suspend fun executePinnedOrGuarded(
        req: no.aura.sdk.SdkHttpRequestDescriptor,
        baseUrl: String,
        token: String,
        pin: String,
    ): Pair<Int, String> {
        activeGuardRecord()?.let { raw ->
            val uri = URI(req.url)
            val path = uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
            return guardedExchange(raw, baseUrl, token, req.method, path, activeSyncProfileId, req.bodyJson)
        }
        val conn = AuraCoreTls.openPinned(URI(req.url), pin).apply {
            requestMethod = req.method
            connectTimeout = 8_000
            readTimeout = 8_000
            req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            setRequestProperty("X-Profile-ID", activeSyncProfileId)
            if (req.bodyJson != null) {
                doOutput = true
                outputStream.use { it.write(req.bodyJson.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val rc = conn.responseCode
            val text = runCatching {
                (if (rc in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
            }.getOrDefault("")
            rc to text
        } finally {
            conn.disconnect()
        }
    }

    fun markDeviceRevoked(reason: String = "Enheten er tilbakekalt. Par på nytt.") {
        vault.remove(AuraCoreTls.KEY_ACCESS_TOKEN)
        vault.remove(AuraCoreTls.KEY_CERT_DER_B64)
        vault.remove(activeGuardVaultKey())
        vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "true")
        vault.put(AuraCoreTls.KEY_CONN_STATE, no.aura.sdk.SdkConnectionState.REVOKED.name)
        publishCoreProfile()
        _connectionInfo.value = loadSavedInfo().copy(statusMessage = reason)
    }

    private fun activeCredentials(): Pair<String, String>? {
        if (vault.get(AuraCoreTls.KEY_REPAIR_REQUIRED) == "true") return null
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        return if (baseUrl.startsWith("https://", ignoreCase = true) && AuraCoreTls.validPin(pin) && token.isNotBlank()) {
            baseUrl to token
        } else null
    }

    private fun httpSend(baseUrl: String, path: String, method: String, token: String, body: JSONObject?): Boolean = runCatching {
        activeGuardRecord()?.let { raw ->
            val (status, _) = runBlocking {
                guardedExchange(raw, baseUrl, token, method, path, activeSyncProfileId, body?.toString())
            }
            return@runCatching status in 200..299
        }
        val conn = openAuthenticated(URI("${baseUrl.trimEnd('/')}$path"), token).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Profile-ID", activeSyncProfileId)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            if (body != null) doOutput = true
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    private fun parseAmcTrack(
        mediaBase: String,
        item: JSONObject,
        number: Int,
        likedIds: Set<String>,
    ): TrackItem? {
        val rawId = item.optString("id").takeIf { it.isNotBlank() } ?: return null
        val fullId = "amc:$rawId"
        val fileStem = item.optString("file_name").substringBeforeLast('.').trim()
        val title = item.optString("title").ifBlank { fileStem }.ifBlank { "Uten tittel" }
        val artist = item.optString("artist").ifBlank { item.optString("album_artist") }.ifBlank { "Ukjent artist" }
        val album = item.optString("album", "")
        val artId = item.optString("artwork_id", "").trim()
        val coverRel = item.optString("cover_url", "").ifBlank {
            if (artId.isNotBlank()) "/api/library/cover/$artId" else "/api/library/cover/$rawId"
        }
        val coverUrl = if (coverRel.isNotBlank()) buildCoverUrl(mediaBase, coverRel) else ""
        val streamRel = item.optString("stream_url", "").ifBlank { "/api/library/stream/$rawId" }
        val rawStreamUrl = resolveUrl(mediaBase, streamRel)
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        // Route AuraMusicEngine / AuraServer audio through AuraStreamProxy so libVLC gets Range-206 HTTP with Bearer auth & pinned TLS!
        val streamUrl = if (rawStreamUrl.isNotBlank()) {
            proxyCoreStream(rawStreamUrl, token)
        } else {
            ""
        }
        val durationMs = item.optLong("duration_ms", 0L).takeIf { it > 0L }
            ?: (item.optLong("duration_seconds", 0L) * 1000L)
        val format = item.optString("codec").ifBlank {
            item.optString("format").ifBlank { item.optString("extension") }
        }.uppercase().ifBlank { "FLAC" }
        val bitrateKbps = item.optInt("bitrate_kbps", 0).takeIf { it > 0 } ?: (item.optInt("bitrate", 0) / 1000)
        val sampleRate = item.optInt("sample_rate_hz", 0).takeIf { it > 0 } ?: item.optInt("sample_rate", 0)
        val quality = buildList {
            add(format)
            if (sampleRate > 0) add("${sampleRate / 1000} kHz")
            if (bitrateKbps > 0) add("$bitrateKbps kbps")
        }.joinToString(" • ").ifBlank { "FLAC • AuraServer" }

        return TrackItem(
            id = fullId,
            number = item.optInt("track_number", number).takeIf { it > 0 } ?: number,
            title = title,
            artist = artist,
            album = album,
            durationSec = (durationMs / 1000L).toInt().coerceAtLeast(1),
            qualityLabel = quality,
            isLiked = fullId in likedIds || rawId in likedIds,
            artwork = paletteForKey("$artist|$album"),
            coverUrl = coverUrl,
            streamUrl = streamUrl,
            origin = "amc",
            sourceRef = rawId,
        )
    }

    private fun buildCoverUrl(base: String, rel: String): String {
        val resolved = resolveUrl(base, rel)
        if (resolved.isBlank()) return ""
        val sized = if ('?' in resolved) "$resolved&size=512" else "$resolved?size=512"
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val isOwnServer = sized.startsWith(base.trimEnd('/'), ignoreCase = true) ||
            sized.contains("/api/library/", ignoreCase = true)
        return if (isOwnServer && token.isNotBlank()) {
            proxyCoreStream(sized, token)
        } else {
            sized
        }
    }

    private fun resolveUrl(base: String, rel: String): String {
        val trimmed = rel.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        return "${base.trimEnd('/')}/${trimmed.trimStart('/')}"
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val uri = runCatching { URI(withScheme) }.getOrNull()
        val host = uri?.host.orEmpty()
        return if (uri != null && uri.port == -1 && host.isNotBlank() && !trimmed.startsWith("http://", ignoreCase = true)) {
            val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
            "https://$literal:8443"
        } else {
            withScheme
        }
    }

    private fun openAuthenticated(uri: URI, token: String): HttpURLConnection {
        val pairedUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        require(pairedUrl.startsWith("https://", ignoreCase = true) && AuraCoreTls.validPin(pin)) {
            "AuraCore requires verified TLS pinning."
        }
        val paired = URI(pairedUrl)
        require(activeGuardRecord() == null) { "This device requires AuraGuard." }
        require(AuraCoreTls.sameOrigin(paired, uri) && vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) == token) {
            "AuraCore pairing changed."
        }
        if (uri.path != "/api/v1/link/auraguard/enroll") {
            val route = tailnet?.api(uri.toURL())
            if (route != null) return (route.openConnection() as HttpURLConnection).apply { instanceFollowRedirects = false }
        }
        return AuraCoreTls.openPinned(uri, pin)
    }

    private fun proxyGuardedMedia(base: String, token: String, path: String, key: String): String? {
        val endpoint = guardEndpoint ?: return null
        return AuraStreamProxy.proxyGuardedStream { method, range, output ->
            if (!mediaSlots.tryAcquire()) return@proxyGuardedStream false
            try {
                if (!guardWanted() || vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) != token || activeGuardVaultKey() != key) return@proxyGuardedStream false
                val identity = runBlocking { currentGuardIdentity(endpoint, base, token, key) }
                    ?: return@proxyGuardedStream false
                val port = AuraGuardEndpoint.port(identity["Port"]) ?: return@proxyGuardedStream false
                relayAuraGuardMedia(method, range, output) { requestHeaders, receive ->
                    runBlocking {
                        endpoint.exchange(base, port, identity + mapOf(
                            "Operation" to "media", "Token" to token, "Method" to method, "Path" to path,
                            "Headers" to requestHeaders.mapValues { listOf(it.value) },
                        ), onMedia = { response, input -> receive(response, input) }) != null
                    }
                }
            } finally {
                mediaSlots.release()
            }
        }
    }

    private fun proxyCoreStream(url: String, token: String): String = runCatching {
        val upstream = URI(url)
        if (upstream.userInfo != null || upstream.host == null || upstream.scheme !in setOf("http", "https")) return@runCatching ""
        val paired = URI(vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty())
        val plain = URI(vault.get(AuraCoreTls.KEY_PLAIN_URL).orEmpty())
        val trusted = when {
            AuraCoreTls.sameOrigin(paired, upstream) -> upstream
            AuraCoreTls.sameOrigin(plain, upstream) && upstream.rawPath?.startsWith("/api/") == true ->
                URI("${paired.scheme}://${paired.rawAuthority}${upstream.rawPath}" +
                    (upstream.rawQuery?.let { "?$it" } ?: ""))
            else -> return@runCatching url
        }
        if (trusted.scheme != "https" || vault.get(AuraCoreTls.KEY_ACCESS_TOKEN) != token) return@runCatching ""
        val key = activeGuardVaultKey()
        if (activeGuardRecord() != null) {
            val path = trusted.rawPath ?: return@runCatching ""
            val query = trusted.rawQuery ?: return@runCatching ""
            if (!path.matches(Regex("/api/(?:v1/)?library/(?:stream|cover)/[A-Za-z0-9_-]{1,128}")) ||
                query.split('&').none { it.startsWith("ag=") }) return@runCatching ""
            return@runCatching proxyGuardedMedia(paired.toString(), token, "$path?$query", key).orEmpty()
        }
        AuraStreamProxy.proxyAuraCoreStream(trusted.toString(), token, vault.get(AuraCoreTls.KEY_TLS_PIN), tailnet?.let { it::api })
    }.getOrDefault("")

    private fun httpGetStatus(
        baseUrl: String,
        path: String,
        token: String,
        readTimeoutMs: Int = 8_000,
        profileId: String? = null,
    ): Pair<Int, String> = runCatching {
        activeGuardRecord()?.let { raw ->
            return@runCatching runBlocking { guardedExchange(raw, baseUrl, token, "GET", path, profileId) }
        }
        val conn = openAuthenticated(URI("${baseUrl.trimEnd('/')}$path"), token).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            if (!profileId.isNullOrBlank()) setRequestProperty("X-Profile-ID", profileId)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(0 to "")

    private fun httpGet(baseUrl: String, path: String, token: String, readTimeoutMs: Int = 8_000): String? {
        val (code, body) = httpGetStatus(baseUrl, path, token, readTimeoutMs, profileId = activeSyncProfileId)
        return if (code in 200..299) body else null
    }

    companion object {
        private const val DISCOVERY_PORT = 47132
    }
}

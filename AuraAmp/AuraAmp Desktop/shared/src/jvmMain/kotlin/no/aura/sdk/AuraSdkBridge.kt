package no.aura.sdk

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * JNA bridge to native `libaura_sdk` (built by `cargo build -p aura-sdk --release`).
 * Intended for AuraAmp (Android / Desktop / TV) shared protocol & crypto.
 *
 * All native pointers returned by `aura_sdk_*` C-ABI functions are owned by the caller
 * and freed immediately in `finally` blocks via `aura_sdk_free_string(ptr)`.
 */
interface AuraSdkNative : Library {
    fun aura_sdk_version(): Int
    fun aura_sdk_generate_device_identity_json(): Pointer?
    fun aura_sdk_compute_spki_pin(spkiBase64: String): Pointer?
    fun aura_sdk_build_claim_request_json(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String?,
        publicKeySpkiBase64: String?,
    ): Pointer?
    fun aura_sdk_parse_sse_frame_json(rawBlock: String): Pointer?
    fun aura_sdk_free_string(ptr: Pointer?)
    fun aura_sdk_verify_spki_pin(expectedPin: String, spkiBase64: String): Int
    fun aura_sdk_sign_p256_base64(pkcs8Base64: String, messageBase64: String): Pointer?
    fun aura_sdk_verify_p256_signature(spkiBase64: String, messageBase64: String, sigBase64: String): Int
    fun aura_sdk_build_cert_renew_request_json(
        baseUrl: String,
        token: String,
        pkcs8Base64: String,
        spkiBase64: String,
        challengeBase64: String,
    ): Pointer?
    fun aura_sdk_validate_epoch_json(
        lastEpoch: Long,
        presentedEpoch: Long,
        notAfterUnix: Long,
        nowUnix: Long,
        revoked: Int,
    ): Pointer?
    fun aura_sdk_build_hello_request_json(baseUrl: String, token: String): Pointer?
    fun aura_sdk_build_link_me_request_json(baseUrl: String, token: String): Pointer?
    fun aura_sdk_build_remote_devices_request_json(baseUrl: String, token: String): Pointer?
    fun aura_sdk_build_remote_state_request_json(baseUrl: String, token: String, stateJson: String): Pointer?
    fun aura_sdk_build_remote_command_request_json(
        baseUrl: String,
        token: String,
        targetDeviceId: String,
        action: String,
        payloadJson: String?,
        commandId: String?,
        expectedQueueRevision: Long,
    ): Pointer?
    fun aura_sdk_build_remote_stream_request_json(baseUrl: String, token: String, lastEventId: String?): Pointer?
    fun aura_sdk_next_reconnect_delay_ms(attempt: Int, baseMs: Long, maxMs: Long): Long
    fun aura_sdk_prioritize_endpoints_json(endpointsJson: String): Pointer?
    fun aura_sdk_resolve_sync_conflict_json(
        localRev: Long,
        localTsMs: Long,
        localDeleted: Int,
        localDeviceId: String?,
        remoteRev: Long,
        remoteTsMs: Long,
        remoteDeleted: Int,
        remoteDeviceId: String?,
    ): Pointer?
    fun aura_sdk_build_sync_snapshot_get_request_json(
        baseUrl: String,
        token: String,
        profileId: String?,
    ): Pointer?
    fun aura_sdk_build_sync_delta_request_json(
        baseUrl: String,
        token: String,
        profileId: String?,
        sinceRevision: Long,
        limit: Int,
    ): Pointer?
    fun aura_sdk_build_sync_dispatch_request_json(
        baseUrl: String,
        token: String,
        profileId: String?,
        deviceId: String,
        module: String,
        action: String,
        payloadJson: String?,
        timestampMs: Long,
    ): Pointer?
    fun aura_sdk_build_profile_state_request_json(
        baseUrl: String,
        token: String,
        profileId: String,
    ): Pointer?
    fun aura_sdk_build_library_tracks_request_json(
        baseUrl: String,
        token: String,
        query: String?,
        genre: String?,
        limit: Int,
        offset: Int,
    ): Pointer?
    fun aura_sdk_build_library_albums_request_json(
        baseUrl: String,
        token: String,
        sort: String?,
        limit: Int,
        offset: Int,
    ): Pointer?
    fun aura_sdk_build_library_stream_request_json(
        baseUrl: String,
        token: String,
        trackId: String,
        rangeHeader: String?,
    ): Pointer?
}

data class SdkSyncConflictResult(
    val remoteWins: Boolean,
    val reason: String,
)

enum class SdkConnectionState {
    DISCONNECTED,
    DISCOVERING,
    HANDSHAKING,
    CONNECTED,
    AUTHENTICATED,
    RECONNECTING,
    REVOKED,
}

data class SdkEpochValidation(
    val valid: Boolean,
    val reason: String?,
    val nextEpoch: Long,
)

data class SdkDeviceIdentity(
    val pkcs8Base64: String,
    val publicKeySpkiBase64: String,
    val spkiPin: String,
)

data class SdkHttpRequestDescriptor(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val bodyJson: String?,
)

data class SdkSseEvent(
    val id: String?,
    val event: String,
    val data: String,
)

object AuraSdkBridge {
    const val SDK_PROTOCOL_VERSION: Int = 1

    @Volatile
    private var resolvedNative: AuraSdkNative? = null

    @Volatile
    private var nativeAttempted: Boolean = false

    private val loadLock = Any()

    private fun nativeLibFileName(): String {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            os.startsWith("mac") -> "libaura_sdk.dylib"
            os.startsWith("win") -> "aura_sdk.dll"
            else -> "libaura_sdk.so"
        }
    }

    private fun candidateLibraryPaths(): List<File> {
        val fileName = nativeLibFileName()
        val dirs = listOfNotNull(
            System.getProperty("aura.sdk.lib.dir")?.takeIf { it.isNotBlank() }?.let(::File),
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let(::File),
            File("../AuraServer/target/release"),
            File("../../AuraServer/target/release"),
            File("../../../AuraServer/target/release"),
        )
        return dirs.map { File(it, fileName) }.filter { it.isFile }
    }

    fun nativeInstance(): AuraSdkNative? {
        if (nativeAttempted) return resolvedNative
        synchronized(loadLock) {
            if (nativeAttempted) return resolvedNative
            val loaded = candidateLibraryPaths().firstNotNullOfOrNull { file ->
                runCatching { Native.load(file.absolutePath, AuraSdkNative::class.java) }.getOrNull()
            } ?: runCatching { Native.load("aura_sdk", AuraSdkNative::class.java) }.getOrNull()
            resolvedNative = loaded
            nativeAttempted = true
            return loaded
        }
    }

    /** True when the compiled Rust `libaura_sdk` C-ABI library is loaded in the current process. */
    val isNativeLoaded: Boolean
        get() = nativeInstance() != null

    private fun takeAndFree(native: AuraSdkNative, ptr: Pointer?): String {
        if (ptr == null) return ""
        return try {
            ptr.getString(0, "UTF-8")
        } finally {
            native.aura_sdk_free_string(ptr)
        }
    }

    fun protocolVersion(): Int {
        val native = nativeInstance()
        return native?.aura_sdk_version() ?: SDK_PROTOCOL_VERSION
    }

    fun computeSpkiPin(spkiDer: ByteArray): String {
        if (spkiDer.isEmpty()) return ""
        val spkiBase64 = Base64.getEncoder().encodeToString(spkiDer)
        return computeSpkiPin(spkiBase64)
    }

    fun computeSpkiPin(spkiBase64: String): String {
        val trimmed = spkiBase64.trim()
        if (trimmed.isEmpty()) return ""
        val native = nativeInstance()
        if (native != null) {
            val res = takeAndFree(native, native.aura_sdk_compute_spki_pin(trimmed))
            if (res.isNotEmpty()) return res
        }
        // Development fallback (identical SHA-256 over decoded SPKI DER; fails closed on invalid Base64)
        val der = runCatching { Base64.getDecoder().decode(trimmed) }.getOrNull() ?: return ""
        if (der.isEmpty()) return ""
        val hash = MessageDigest.getInstance("SHA-256").digest(der)
        return Base64.getEncoder().encodeToString(hash)
    }

    fun generateDeviceIdentityJson(): String {
        val native = nativeInstance()
        if (native != null) {
            return takeAndFree(native, native.aura_sdk_generate_device_identity_json())
        }
        return runCatching {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val kp = kpg.generateKeyPair()
            val pkcs8B64 = Base64.getEncoder().encodeToString(kp.private.encoded)
            val spkiDer = kp.public.encoded
            val spkiB64 = Base64.getEncoder().encodeToString(spkiDer)
            val pin = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(spkiDer))
            JSONObject()
                .put("pkcs8_base64", pkcs8B64)
                .put("public_key_spki_base64", spkiB64)
                .put("spki_pin", pin)
                .toString()
        }.getOrElse { e ->
            JSONObject().put("error", e.message ?: "keygen_failed").toString()
        }
    }

    fun generateDeviceIdentity(): Result<SdkDeviceIdentity> = runCatching {
        val raw = generateDeviceIdentityJson()
        val obj = JSONObject(raw)
        if (obj.has("error")) throw IllegalStateException(obj.optString("error"))
        val pkcs8 = obj.optString("pkcs8_base64")
        val spki = obj.optString("public_key_spki_base64")
        val pin = obj.optString("spki_pin")
        require(pkcs8.isNotBlank() && spki.isNotBlank() && pin.length == 44) { "Invalid device identity bundle" }
        SdkDeviceIdentity(pkcs8, spki, pin)
    }

    fun buildClaimRequestJson(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String = "DESKTOP",
        publicKeySpkiBase64: String? = null,
    ): String {
        val native = nativeInstance()
        if (native != null) {
            return takeAndFree(
                native,
                native.aura_sdk_build_claim_request_json(
                    baseUrl,
                    code,
                    deviceId,
                    name,
                    deviceType,
                    publicKeySpkiBase64 ?: "",
                ),
            )
        }
        val trimmedBase = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(trimmedBase) }.getOrNull()
        if (uri == null || (uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrBlank()) {
            return """{"error":"invalid_base_url"}"""
        }
        val reqBody = JSONObject().apply {
            put("code", code)
            put("application", "aura-sdk")
            put("device_id", deviceId)
            put("name", name)
            put("type", deviceType)
            put("public_key_base64", if (publicKeySpkiBase64.isNullOrBlank()) JSONObject.NULL else publicKeySpkiBase64)
            put("capabilities", JSONArray(listOf("stream", "remote", "sync", "smarthub")))
        }
        val headers = JSONObject()
            .put("Accept", "application/json")
            .put("Content-Type", "application/json")
        return JSONObject()
            .put("method", "POST")
            .put("url", "$trimmedBase/api/v1/link/claim")
            .put("headers", headers)
            .put("body_json", reqBody.toString())
            .toString()
    }

    fun buildClaimRequest(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String = "DESKTOP",
        publicKeySpkiBase64: String? = null,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val raw = buildClaimRequestJson(baseUrl, code, deviceId, name, deviceType, publicKeySpkiBase64)
        val obj = JSONObject(raw)
        if (obj.has("error")) throw IllegalArgumentException(obj.optString("error"))
        val headersObj = obj.optJSONObject("headers") ?: JSONObject()
        val headers = headersObj.keys().asSequence().associateWith { k -> headersObj.optString(k) }
        SdkHttpRequestDescriptor(
            method = obj.optString("method", "POST"),
            url = obj.optString("url"),
            headers = headers,
            bodyJson = if (obj.isNull("body_json")) null else obj.optString("body_json"),
        )
    }

    fun parseSseFrameJson(rawBlock: String): String {
        val native = nativeInstance()
        if (native != null) {
            return takeAndFree(native, native.aura_sdk_parse_sse_frame_json(rawBlock))
        }
        val parsed = parseSseFrameFallback(rawBlock) ?: return "{}"
        return JSONObject().apply {
            put("id", parsed.id ?: JSONObject.NULL)
            put("event", parsed.event)
            put("data", parsed.data)
        }.toString()
    }

    fun parseSseFrame(rawBlock: String): SdkSseEvent? {
        val raw = parseSseFrameJson(rawBlock)
        if (raw.isBlank() || raw == "{}") return null
        return runCatching {
            val obj = JSONObject(raw)
            val data = obj.optString("data", "")
            if (!obj.has("data") || data.isEmpty()) return null
            val id = if (obj.isNull("id")) null else obj.optString("id").takeIf { it.isNotEmpty() }
            val event = obj.optString("event", "message").ifBlank { "message" }
            SdkSseEvent(id = id, event = event, data = data)
        }.getOrNull()
    }

    private fun parseSseFrameFallback(rawBlock: String): SdkSseEvent? {
        var id: String? = null
        var event = "message"
        val dataLines = mutableListOf<String>()
        for (line in rawBlock.lines()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isEmpty() || trimmed.startsWith(':')) continue
            when {
                trimmed.startsWith("id:") -> id = trimmed.removePrefix("id:").trim()
                trimmed.startsWith("event:") -> event = trimmed.removePrefix("event:").trim()
                trimmed.startsWith("data:") -> dataLines.add(trimmed.removePrefix("data:").trimStart())
            }
        }
        if (dataLines.isEmpty()) return null
        return SdkSseEvent(id = id, event = event, data = dataLines.joinToString("\n"))
    }

    fun verifySpkiPin(expectedPin: String, spkiBase64: String): Boolean {
        val exp = expectedPin.trim()
        val spki = spkiBase64.trim()
        if (exp.isEmpty() || spki.isEmpty()) return false
        val native = nativeInstance()
        if (native != null) {
            return native.aura_sdk_verify_spki_pin(exp, spki) == 1
        }
        return computeSpkiPin(spki) == exp
    }

    fun signP256(pkcs8Base64: String, messageBytes: ByteArray): Result<String> = runCatching {
        val msgB64 = Base64.getEncoder().encodeToString(messageBytes)
        val native = nativeInstance()
        if (native != null) {
            val raw = takeAndFree(native, native.aura_sdk_sign_p256_base64(pkcs8Base64, msgB64))
            val obj = JSONObject(raw)
            if (obj.has("error")) throw IllegalArgumentException(obj.optString("error"))
            return@runCatching obj.getString("signature_base64")
        }
        val keyBytes = Base64.getDecoder().decode(pkcs8Base64.trim())
        val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(priv, SecureRandom())
            update(messageBytes)
        }.sign()
        Base64.getEncoder().encodeToString(sig)
    }

    fun verifyP256Signature(spkiBase64: String, messageBytes: ByteArray, sigBase64: String): Boolean {
        val msgB64 = Base64.getEncoder().encodeToString(messageBytes)
        val native = nativeInstance()
        if (native != null) {
            return native.aura_sdk_verify_p256_signature(spkiBase64.trim(), msgB64, sigBase64.trim()) == 1
        }
        return runCatching {
            val spkiDer = Base64.getDecoder().decode(spkiBase64.trim())
            val sigBytes = Base64.getDecoder().decode(sigBase64.trim())
            val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spkiDer))
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(pub)
                update(messageBytes)
                verify(sigBytes)
            }
        }.getOrDefault(false)
    }

    fun buildCertRenewRequest(
        baseUrl: String,
        token: String,
        pkcs8Base64: String,
        spkiBase64: String,
        challengeBytes: ByteArray,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val chB64 = Base64.getEncoder().encodeToString(challengeBytes)
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_build_cert_renew_request_json(
                    baseUrl,
                    token,
                    pkcs8Base64,
                    spkiBase64,
                    chB64,
                ),
            )
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val sigB64 = signP256(pkcs8Base64, challengeBytes).getOrThrow()
            val body = JSONObject()
                .put("spki_base64", spkiBase64.trim())
                .put("challenge_base64", chB64)
                .put("signature_base64", sigB64)
            JSONObject()
                .put("method", "POST")
                .put("url", "$trimmedBase/api/auraguard/certificate/renew")
                .put(
                    "headers",
                    JSONObject()
                        .put("Accept", "application/pkix-cert, application/json")
                        .put("Content-Type", "application/json")
                        .put("Authorization", "Bearer ${token.trim()}"),
                )
                .put("body_json", body.toString())
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun validateEpoch(
        lastEpoch: Long,
        presentedEpoch: Long,
        notAfterUnix: Long,
        nowUnix: Long,
        revoked: Boolean,
    ): SdkEpochValidation {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_validate_epoch_json(
                    lastEpoch,
                    presentedEpoch,
                    notAfterUnix,
                    nowUnix,
                    if (revoked) 1 else 0,
                ),
            )
        } else {
            val (valid, reason, next) = when {
                revoked -> Triple(false, "device_revoked", lastEpoch)
                presentedEpoch < lastEpoch -> Triple(false, "epoch_downgrade", lastEpoch)
                notAfterUnix <= nowUnix -> Triple(false, "certificate_expired", lastEpoch)
                else -> Triple(true, null, presentedEpoch)
            }
            JSONObject()
                .put("valid", valid)
                .put("reason", reason ?: JSONObject.NULL)
                .put("next_epoch", next)
                .toString()
        }
        val obj = JSONObject(raw)
        val reason = if (obj.isNull("reason")) null else obj.optString("reason").takeIf { it.isNotBlank() }
        return SdkEpochValidation(
            valid = obj.optBoolean("valid", false),
            reason = reason,
            nextEpoch = obj.optLong("next_epoch", lastEpoch),
        )
    }

    fun buildHelloRequest(baseUrl: String, token: String): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_hello_request_json(baseUrl, token))
        } else {
            buildSecureGetJsonFallback(baseUrl, token, "/api/auraconnect/hello")
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildLinkMeRequest(baseUrl: String, token: String): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_link_me_request_json(baseUrl, token))
        } else {
            buildSecureGetJsonFallback(baseUrl, token, "/api/v1/link/me")
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildRemoteDevicesRequest(baseUrl: String, token: String): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_remote_devices_request_json(baseUrl, token))
        } else {
            buildSecureGetJsonFallback(baseUrl, token, "/api/v1/remote/devices")
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildRemoteStateRequest(
        baseUrl: String,
        token: String,
        stateJson: String,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_remote_state_request_json(baseUrl, token, stateJson))
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val normalized = JSONObject(stateJson).toString()
            JSONObject()
                .put("method", "POST")
                .put("url", "$trimmedBase/api/v1/remote/state")
                .put(
                    "headers",
                    JSONObject()
                        .put("Accept", "application/json")
                        .put("Content-Type", "application/json")
                        .put("Authorization", "Bearer ${token.trim()}"),
                )
                .put("body_json", normalized)
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildRemoteCommandRequest(
        baseUrl: String,
        token: String,
        targetDeviceId: String,
        action: String,
        payloadJson: String? = null,
        commandId: String? = null,
        expectedQueueRevision: Long? = null,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_build_remote_command_request_json(
                    baseUrl,
                    token,
                    targetDeviceId,
                    action,
                    payloadJson,
                    commandId,
                    expectedQueueRevision ?: -1L,
                ),
            )
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val body = JSONObject()
                .put("target_device_id", targetDeviceId)
                .put("action", action)
                .put("payload", if (payloadJson.isNullOrBlank()) JSONObject() else JSONObject(payloadJson))
                .put("command_id", commandId?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                .put("expected_queue_revision", expectedQueueRevision ?: JSONObject.NULL)
            JSONObject()
                .put("method", "POST")
                .put("url", "$trimmedBase/api/v1/remote/command")
                .put(
                    "headers",
                    JSONObject()
                        .put("Accept", "application/json")
                        .put("Content-Type", "application/json")
                        .put("Authorization", "Bearer ${token.trim()}"),
                )
                .put("body_json", body.toString())
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildRemoteStreamRequest(
        baseUrl: String,
        token: String,
        lastEventId: String? = null,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_remote_stream_request_json(baseUrl, token, lastEventId))
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val headers = JSONObject()
                .put("Accept", "text/event-stream")
                .put("Authorization", "Bearer ${token.trim()}")
            if (!lastEventId.isNullOrBlank()) headers.put("Last-Event-ID", lastEventId.trim())
            JSONObject()
                .put("method", "GET")
                .put("url", "$trimmedBase/api/v1/remote/stream")
                .put("headers", headers)
                .put("body_json", JSONObject.NULL)
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun nextReconnectDelayMs(attempt: Int, baseMs: Long = 500L, maxMs: Long = 15_000L): Long {
        val native = nativeInstance()
        if (native != null) {
            return native.aura_sdk_next_reconnect_delay_ms(attempt.coerceAtLeast(0), baseMs, maxMs)
        }
        val b = baseMs.coerceAtLeast(100L)
        val m = maxMs.coerceAtLeast(b)
        val shift = attempt.coerceIn(0, 10)
        return (b * (1L shl shift)).coerceAtMost(m)
    }

    fun prioritizeEndpoints(endpoints: List<String>): List<String> {
        if (endpoints.isEmpty()) return emptyList()
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_prioritize_endpoints_json(JSONArray(endpoints).toString()))
        } else {
            val ranked = endpoints.mapIndexedNotNull { idx, item ->
                val clean = item.trim().trimEnd('/')
                val uri = runCatching { URI(clean) }.getOrNull() ?: return@mapIndexedNotNull null
                val scheme = uri.scheme?.lowercase() ?: return@mapIndexedNotNull null
                if (scheme != "https" && scheme != "http") return@mapIndexedNotNull null
                val host = uri.host?.trim('[', ']')?.lowercase() ?: return@mapIndexedNotNull null
                val isTailscale = host.endsWith(".ts.net") || host.startsWith("100.")
                val isLan = host == "localhost" || host == "127.0.0.1" || host.endsWith(".local") ||
                    host.startsWith("192.168.") || host.startsWith("10.")
                val tier = when {
                    isLan && !isTailscale && scheme == "https" -> 0
                    isLan && !isTailscale -> 1
                    !isTailscale && scheme == "https" -> 2
                    !isTailscale -> 3
                    scheme == "https" -> 4
                    else -> 5
                }
                Triple(tier, idx, clean)
            }.distinctBy { it.third }.sortedWith(compareBy({ it.first }, { it.second }))
            JSONArray(ranked.map { it.third }).toString()
        }
        val arr = JSONArray(raw)
        return List(arr.length()) { i -> arr.optString(i) }.filter { it.isNotBlank() }
    }

    fun resolveSyncConflict(
        localRev: Long,
        localTsMs: Long,
        localDeleted: Boolean,
        localDeviceId: String,
        remoteRev: Long,
        remoteTsMs: Long,
        remoteDeleted: Boolean,
        remoteDeviceId: String,
    ): SdkSyncConflictResult {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_resolve_sync_conflict_json(
                    localRev,
                    localTsMs,
                    if (localDeleted) 1 else 0,
                    localDeviceId,
                    remoteRev,
                    remoteTsMs,
                    if (remoteDeleted) 1 else 0,
                    remoteDeviceId,
                ),
            )
        } else {
            val (winner, reason) = when {
                remoteRev != localRev -> (if (remoteRev > localRev) "remote" else "local") to "higher_revision"
                remoteTsMs != localTsMs -> (if (remoteTsMs > localTsMs) "remote" else "local") to "newer_timestamp"
                remoteDeleted != localDeleted -> (if (remoteDeleted) "remote" else "local") to "tombstone_precedence"
                remoteDeviceId.trim() > localDeviceId.trim() -> "remote" to "device_id_tiebreak"
                else -> "local" to "device_id_tiebreak"
            }
            JSONObject().put("winner", winner).put("reason", reason).toString()
        }
        val obj = JSONObject(raw)
        return SdkSyncConflictResult(
            remoteWins = obj.optString("winner").equals("remote", ignoreCase = true),
            reason = obj.optString("reason", "fallback"),
        )
    }

    fun buildSyncSnapshotGetRequest(
        baseUrl: String,
        token: String,
        profileId: String?,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_sync_snapshot_get_request_json(baseUrl, token, profileId))
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val headers = JSONObject()
                .put("Accept", "application/json")
                .put("Authorization", "Bearer ${token.trim()}")
            if (!profileId.isNullOrBlank()) headers.put("X-Profile-ID", profileId.trim())
            JSONObject()
                .put("method", "GET")
                .put("url", "$trimmedBase/api/auraconnect/snapshot")
                .put("headers", headers)
                .put("body_json", JSONObject.NULL)
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildSyncDeltaRequest(
        baseUrl: String,
        token: String,
        profileId: String?,
        sinceRevision: Long? = null,
        limit: Int = 250,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_build_sync_delta_request_json(
                    baseUrl,
                    token,
                    profileId,
                    sinceRevision ?: -1L,
                    limit.coerceIn(1, 500),
                ),
            )
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val pid = profileId.orEmpty().trim()
            val encPid = java.net.URLEncoder.encode(pid, "UTF-8")
            val bounded = limit.coerceIn(1, 500)
            val revPart = sinceRevision?.takeIf { it >= 0L }?.let { "&since_revision=$it" }.orEmpty()
            val headers = JSONObject()
                .put("Accept", "application/json")
                .put("Authorization", "Bearer ${token.trim()}")
            if (pid.isNotBlank()) headers.put("X-Profile-ID", pid)
            JSONObject()
                .put("method", "GET")
                .put("url", "$trimmedBase/api/v1/sync?profile_id=$encPid&limit=$bounded$revPart")
                .put("headers", headers)
                .put("body_json", JSONObject.NULL)
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildSyncDispatchRequest(
        baseUrl: String,
        token: String,
        profileId: String?,
        deviceId: String,
        module: String,
        action: String,
        payloadJson: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_build_sync_dispatch_request_json(
                    baseUrl,
                    token,
                    profileId,
                    deviceId,
                    module,
                    action,
                    payloadJson,
                    timestampMs,
                ),
            )
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val pid = profileId.orEmpty().trim()
            val headers = JSONObject()
                .put("Accept", "application/json")
                .put("Content-Type", "application/json")
                .put("Authorization", "Bearer ${token.trim()}")
            if (pid.isNotBlank()) headers.put("X-Profile-ID", pid)
            val env = JSONObject()
                .put("id", "env_${timestampMs}_${action.trim()}")
                .put("timestamp", timestampMs)
                .put("senderId", deviceId.trim())
                .put("targetId", "core")
                .put("module", module.trim())
                .put("action", action.trim())
                .put("payload", JSONObject(payloadJson))
            JSONObject()
                .put("method", "POST")
                .put("url", "$trimmedBase/api/auraconnect/dispatch")
                .put("headers", headers)
                .put("body_json", env.toString())
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildProfileStateRequest(
        baseUrl: String,
        token: String,
        profileId: String,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_profile_state_request_json(baseUrl, token, profileId))
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val pid = profileId.trim()
            require(pid.isNotEmpty()) { "profile_id is required" }
            val enc = java.net.URLEncoder.encode(pid, "UTF-8")
            JSONObject()
                .put("method", "GET")
                .put("url", "$trimmedBase/api/v1/profiles/$enc/state")
                .put(
                    "headers",
                    JSONObject()
                        .put("Accept", "application/json")
                        .put("Authorization", "Bearer ${token.trim()}")
                        .put("X-Profile-ID", pid),
                )
                .put("body_json", JSONObject.NULL)
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildLibraryTracksRequest(
        baseUrl: String,
        token: String,
        query: String? = null,
        genre: String? = null,
        limit: Int = 500,
        offset: Int = 0,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_build_library_tracks_request_json(
                    baseUrl,
                    token,
                    query,
                    genre,
                    limit.coerceIn(1, 500),
                    offset.coerceAtLeast(0),
                ),
            )
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val sb = StringBuilder("$trimmedBase/api/library/tracks?limit=${limit.coerceIn(1, 500)}&offset=${offset.coerceAtLeast(0)}")
            if (!query.isNullOrBlank()) sb.append("&q=").append(java.net.URLEncoder.encode(query.trim(), "UTF-8"))
            if (!genre.isNullOrBlank()) sb.append("&genre=").append(java.net.URLEncoder.encode(genre.trim(), "UTF-8"))
            buildSecureGetJsonFallback(baseUrl, token, sb.toString().removePrefix(trimmedBase))
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildLibraryAlbumsRequest(
        baseUrl: String,
        token: String,
        sort: String? = "recent",
        limit: Int = 500,
        offset: Int = 0,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(
                native,
                native.aura_sdk_build_library_albums_request_json(
                    baseUrl,
                    token,
                    sort,
                    limit.coerceIn(1, 500),
                    offset.coerceAtLeast(0),
                ),
            )
        } else {
            val s = sort?.trim()?.takeIf { it.isNotBlank() } ?: "recent"
            val encSort = java.net.URLEncoder.encode(s, "UTF-8")
            buildSecureGetJsonFallback(
                baseUrl,
                token,
                "/api/library/albums?sort=$encSort&limit=${limit.coerceIn(1, 500)}&offset=${offset.coerceAtLeast(0)}",
            )
        }
        parseDescriptorOrThrow(raw)
    }

    fun buildLibraryStreamRequest(
        baseUrl: String,
        token: String,
        trackId: String,
        rangeHeader: String? = null,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val native = nativeInstance()
        val raw = if (native != null) {
            takeAndFree(native, native.aura_sdk_build_library_stream_request_json(baseUrl, token, trackId, rangeHeader))
        } else {
            val trimmedBase = requireSecureHttps(baseUrl, token)
            val tid = trackId.trim()
            require(tid.isNotEmpty()) { "track_id is required" }
            val enc = java.net.URLEncoder.encode(tid, "UTF-8")
            val headers = JSONObject()
                .put("Accept", "application/json")
                .put("Authorization", "Bearer ${token.trim()}")
            if (!rangeHeader.isNullOrBlank()) headers.put("Range", rangeHeader.trim())
            JSONObject()
                .put("method", "GET")
                .put("url", "$trimmedBase/api/library/stream/$enc")
                .put("headers", headers)
                .put("body_json", JSONObject.NULL)
                .toString()
        }
        parseDescriptorOrThrow(raw)
    }

    private fun requireSecureHttps(baseUrl: String, token: String): String {
        val trimmedBase = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(trimmedBase) }.getOrNull()
        require(uri != null && uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
            "Secure endpoints require https:// with a valid host"
        }
        require(token.isNotBlank()) { "Credential-bearing request requires bearer token" }
        return trimmedBase
    }

    private fun buildSecureGetJsonFallback(baseUrl: String, token: String, path: String): String {
        val trimmedBase = requireSecureHttps(baseUrl, token)
        return JSONObject()
            .put("method", "GET")
            .put("url", "$trimmedBase$path")
            .put(
                "headers",
                JSONObject()
                    .put("Accept", "application/json")
                    .put("Authorization", "Bearer ${token.trim()}"),
            )
            .put("body_json", JSONObject.NULL)
            .toString()
    }

    private fun parseDescriptorOrThrow(raw: String): SdkHttpRequestDescriptor {
        val obj = JSONObject(raw)
        if (obj.has("error")) throw IllegalArgumentException(obj.optString("error"))
        val headersObj = obj.optJSONObject("headers") ?: JSONObject()
        val headers = headersObj.keys().asSequence().associateWith { k -> headersObj.optString(k) }
        return SdkHttpRequestDescriptor(
            method = obj.optString("method", "GET"),
            url = obj.optString("url"),
            headers = headers,
            bodyJson = if (obj.isNull("body_json")) null else obj.optString("body_json"),
        )
    }
}

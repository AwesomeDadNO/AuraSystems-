package com.aura.amp.repository

import org.json.JSONObject
import java.util.Base64

class QrCameraPermissionRequired : Exception()

data class CorePairingQr(
    val address: String,
    val serverId: String,
    val pin: String,
    val code: String
)

fun parsePairingQr(raw: String, nowMs: Long = System.currentTimeMillis()): CorePairingQr? {
    if (raw.length !in 1..4096) return null
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    
    // Accept official AuraServer format ("protocol": "auraconnect") and legacy ("type": "auracore-pairing")
    val proto = json.optString("protocol").ifEmpty { json.optString("type") }
    if (proto != "auraconnect" && proto != "auracore-pairing") return null
    if (json.optInt("version") != 1) return null

    val address = json.optString("address").takeIf { it.isNotBlank() } ?: return null
    if (!Regex("""https://(?:[A-Za-z0-9.-]+|\[[0-9a-fA-F:]+\]):[0-9]{1,5}""").matches(address)) return null
    if (address.substringAfterLast(':').toIntOrNull() !in 1..65535) return null

    val serverId = json.optString("server_id").takeIf { it.length in 1..128 } ?: return null
    val pin = json.optString("pin").takeIf { it.isNotBlank() } ?: return null

    // Validate 32-byte Base64-encoded SPKI PIN
    val decodedPin = runCatching { Base64.getDecoder().decode(pin) }.getOrNull()
    if (decodedPin == null || decodedPin.size != 32) return null

    val code = json.optString("code").takeIf { Regex("[0-9]{6}").matches(it) } ?: return null

    // Optional expiry validation when provided by server
    val expiry = json.optLong("expires_at_ms", -1L)
    if (expiry != -1L && (expiry <= nowMs || expiry - nowMs > 5 * 60 * 1000)) return null

    return CorePairingQr(address, serverId, pin, code)
}

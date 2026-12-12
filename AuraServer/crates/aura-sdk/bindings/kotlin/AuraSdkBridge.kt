package no.aura.sdk

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

/**
 * JNA bridge to native `libaura_sdk` (built by `cargo build -p aura-sdk --release`).
 * Intended for AuraAmp (Android / Desktop) and AuraBox (Google TV) shared protocol & crypto.
 */
interface AuraSdkNative : Library {
    fun aura_sdk_version(): Int
    fun aura_sdk_generate_device_identity_json(): Pointer
    fun aura_sdk_compute_spki_pin(spkiBase64: String): Pointer?
    fun aura_sdk_build_claim_request_json(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String,
        publicKeySpkiBase64: String
    ): Pointer
    fun aura_sdk_parse_sse_frame_json(rawBlock: String): Pointer?
    fun aura_sdk_free_string(ptr: Pointer?)

    companion object {
        val INSTANCE: AuraSdkNative by lazy {
            Native.load("aura_sdk", AuraSdkNative::class.java)
        }
    }
}

object AuraSdkBridge {
    private fun takeAndFree(ptr: Pointer?): String {
        if (ptr == null) return ""
        return try {
            ptr.getString(0)
        } finally {
            AuraSdkNative.INSTANCE.aura_sdk_free_string(ptr)
        }
    }

    fun protocolVersion(): Int = AuraSdkNative.INSTANCE.aura_sdk_version()

    fun generateDeviceIdentityJson(): String =
        takeAndFree(AuraSdkNative.INSTANCE.aura_sdk_generate_device_identity_json())

    fun computeSpkiPin(spkiBase64: String): String =
        takeAndFree(AuraSdkNative.INSTANCE.aura_sdk_compute_spki_pin(spkiBase64))
}

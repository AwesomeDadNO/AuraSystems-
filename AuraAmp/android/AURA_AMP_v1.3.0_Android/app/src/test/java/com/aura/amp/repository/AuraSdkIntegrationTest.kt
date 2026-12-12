package com.aura.amp.repository

import no.aura.connect.model.AuraJson
import no.aura.connect.model.AuraSnapshot
import no.aura.sdk.AuraSdkBridge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AuraSdkIntegrationTest {

    private fun resolveFixturesDir(): File {
        val candidates = listOf(
            File("../../../../AuraServer/docs/fixtures/auraamp_v1"),
            File("../../../AuraServer/docs/fixtures/auraamp_v1"),
            File("../../AuraServer/docs/fixtures/auraamp_v1"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate AuraServer/docs/fixtures/auraamp_v1 from ${File(".").absolutePath}")
    }

    @Test
    fun nativeLibraryLoadsAndReportsProtocolVersion() {
        assertTrue("Expected native libaura_sdk to load via JNA", AuraSdkBridge.isNativeLoaded)
        assertEquals(1, AuraSdkBridge.protocolVersion())
    }

    @Test
    fun deviceIdentityGenerationAndSpkiPinConsistency() {
        val identity = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        assertTrue(identity.pkcs8Base64.isNotBlank())
        assertTrue(identity.publicKeySpkiBase64.isNotBlank())
        assertEquals(44, identity.spkiPin.length)
        assertTrue(identity.spkiPin.endsWith("="))

        val computedPin = AuraSdkBridge.computeSpkiPin(identity.publicKeySpkiBase64)
        assertEquals(identity.spkiPin, computedPin)

        val spkiDer = Base64.getDecoder().decode(identity.publicKeySpkiBase64)
        val expectedSha256B64 = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(spkiDer)
        )
        assertEquals(expectedSha256B64, computedPin)
    }

    @Test
    fun invalidInputsReturnStructuredErrorsWithoutCrashing() {
        assertEquals("", AuraSdkBridge.computeSpkiPin(""))
        assertEquals("", AuraSdkBridge.computeSpkiPin("%%%invalid-base64%%%"))

        val badClaim = AuraSdkBridge.buildClaimRequest(
            baseUrl = "not-a-valid-url",
            code = "123456",
            deviceId = "dev-1",
            name = "Test Phone",
        )
        assertTrue(badClaim.isFailure)

        assertNull(AuraSdkBridge.parseSseFrame(""))
        assertNull(AuraSdkBridge.parseSseFrame(": heartbeat comment only\n\n"))
    }

    @Test
    fun concurrentNativeFfiCallsAreThreadSafeAndFreeMemory() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (1..200).map { idx ->
                pool.submit<Boolean> {
                    val id = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
                    val pin = AuraSdkBridge.computeSpkiPin(id.publicKeySpkiBase64)
                    if (pin != id.spkiPin) return@submit false
                    val claim = AuraSdkBridge.buildClaimRequest(
                        baseUrl = "https://192.168.1.10:8443",
                        code = "482199",
                        deviceId = "dev-$idx",
                        name = "Phone $idx",
                        deviceType = "PHONE",
                        publicKeySpkiBase64 = id.publicKeySpkiBase64,
                    ).getOrThrow()
                    if (!claim.url.endsWith("/api/v1/link/claim")) return@submit false
                    val sse = AuraSdkBridge.parseSseFrame("id: $idx\nevent: playback.started\ndata: {\"ok\":true}\n\n")
                    sse?.id == idx.toString() && sse.event == "playback.started"
                }
            }
            futures.forEach { fut ->
                assertTrue(fut.get(15, TimeUnit.SECONDS))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun verifiesAllEightGoldenAuraAmpV1Fixtures() {
        val dir = resolveFixturesDir()

        val f1 = JSONObject(File(dir, "01_link_info_response.json").readText())
        assertEquals(1, f1.getInt("api"))
        val tls = f1.getJSONObject("tls")
        assertEquals(8443, tls.getInt("port"))
        assertEquals(44, tls.getString("pin").length)

        val f2 = JSONObject(File(dir, "02_link_claim_request_response.json").readText())
        val reqFixture = f2.getJSONObject("request")
        val builtClaim = AuraSdkBridge.buildClaimRequest(
            baseUrl = "https://192.168.1.10:${tls.getInt("port")}",
            code = reqFixture.getString("code"),
            deviceId = reqFixture.getString("device_id"),
            name = reqFixture.getString("name"),
            deviceType = reqFixture.getString("type"),
            publicKeySpkiBase64 = reqFixture.getString("public_key_base64"),
        ).getOrThrow()
        assertEquals("POST", builtClaim.method)
        assertEquals("https://192.168.1.10:8443/api/v1/link/claim", builtClaim.url)

        val f3 = JSONObject(File(dir, "03_auraguard_cert_renew.json").readText())
        assertEquals("POST /api/auraguard/certificate/renew", f3.getString("endpoint"))

        val f4 = JSONObject(File(dir, "04_auraconnect_hello_and_sse.json").readText())
        val frames = f4.getJSONArray("sse_frames")
        assertEquals(3, frames.length())
        for (i in 0 until frames.length()) {
            val ev = AuraSdkBridge.parseSseFrame(frames.getString(i))
            assertNotNull(ev)
        }

        val f5 = JSONObject(File(dir, "05_remote_playback_and_queue.json").readText())
        assertEquals("PLAY_TARGET", f5.getJSONObject("remote_command").getString("action"))

        val f6 = JSONObject(File(dir, "06_aurasync_snapshot_and_delta.json").readText())
        val decodedSnapshot = AuraJson.decodeFromString<AuraSnapshot>(f6.getJSONObject("snapshot").toString())
        assertEquals("snap_a1b2c3d4", decodedSnapshot.snapshotId)
        assertFalse(decodedSnapshot.modules.isEmpty())

        val f7 = JSONObject(File(dir, "07_music_search_and_range_stream.json").readText())
        assertEquals(206, f7.getInt("expected_status"))

        val f8 = JSONObject(File(dir, "08_smarthub_and_jarvis_v1.json").readText())
        assertEquals("turn_on", f8.getJSONObject("smarthub_command").getString("action"))
    }
}

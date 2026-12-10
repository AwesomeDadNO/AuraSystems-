package com.aura.amp.repository

import com.aura.amp.AuraPlayMediaServer
import no.aura.sdk.AuraSdkBridge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection
import java.net.URL

class P2RemotePlaybackAndMediaServerTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun authorizedLocalMediaServerStreamsWithRangeAndRejectsUnauthorized() {
        val sample = tempDir.newFile("mobile-track.mp3")
        val payload = ByteArray(2048) { (it * 7 % 256).toByte() }
        sample.writeBytes(payload)

        val server = AuraPlayMediaServer()
        try {
            val url = server.offer(sample, "127.0.0.1")
            assertTrue(!url.isNullOrBlank())

            val full = URL(url).openConnection() as HttpURLConnection
            assertEquals(200, full.responseCode)
            assertEquals(payload.toList(), full.inputStream.readBytes().toList())
            full.disconnect()

            val range = (URL(url).openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=64-127")
            }
            assertEquals(206, range.responseCode)
            assertEquals("bytes 64-127/2048", range.getHeaderField("Content-Range"))
            assertEquals(payload.slice(64..127), range.inputStream.readBytes().toList())
            range.disconnect()

            val badRange = (URL(url).openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=9999-10050")
            }
            assertEquals(416, badRange.responseCode)
            badRange.disconnect()

            val badTok = URL(url!!.substringBeforeLast("/") + "/" + "f".repeat(64)).openConnection() as HttpURLConnection
            assertEquals(404, badTok.responseCode)
            badTok.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun remotePlaybackAndStreamDescriptorsEnforceHttpsAndQueueRevisionContracts() {
        assertTrue(AuraSdkBridge.buildRemoteDevicesRequest("http://192.168.1.10:8989", "ac_tok").isFailure)
        assertTrue(AuraSdkBridge.buildRemoteStateRequest("http://192.168.1.10:8989", "ac_tok", "{}").isFailure)
        assertTrue(AuraSdkBridge.buildRemoteCommandRequest("http://192.168.1.10:8989", "ac_tok", "tv-1", "PLAY").isFailure)
        assertTrue(AuraSdkBridge.buildRemoteStreamRequest("http://192.168.1.10:8989", "ac_tok", null).isFailure)

        val devReq = AuraSdkBridge.buildRemoteDevicesRequest("https://192.168.1.10:8443", "ac_tok").getOrThrow()
        assertEquals("GET", devReq.method)
        assertEquals("https://192.168.1.10:8443/api/v1/remote/devices", devReq.url)

        val cmdReq = AuraSdkBridge.buildRemoteCommandRequest(
            baseUrl = "https://192.168.1.10:8443",
            token = "ac_tok",
            targetDeviceId = "tv-livingroom",
            action = "TRANSFER_PLAYBACK",
            payloadJson = """{"sourceDeviceId":"amp-phone-1"}""",
            commandId = "cmd-xfer-1",
            expectedQueueRevision = 4L,
        ).getOrThrow()
        assertEquals("POST", cmdReq.method)
        assertEquals("https://192.168.1.10:8443/api/v1/remote/command", cmdReq.url)
        val body = JSONObject(cmdReq.bodyJson!!)
        assertEquals("TRANSFER_PLAYBACK", body.getString("action"))
        assertEquals("cmd-xfer-1", body.getString("command_id"))
        assertEquals(4L, body.getLong("expected_queue_revision"))

        val streamReq = AuraSdkBridge.buildRemoteStreamRequest(
            baseUrl = "https://192.168.1.10:8443",
            token = "ac_tok",
            lastEventId = "42",
        ).getOrThrow()
        assertEquals("text/event-stream", streamReq.headers["Accept"])
        assertEquals("42", streamReq.headers["Last-Event-ID"])
    }
}

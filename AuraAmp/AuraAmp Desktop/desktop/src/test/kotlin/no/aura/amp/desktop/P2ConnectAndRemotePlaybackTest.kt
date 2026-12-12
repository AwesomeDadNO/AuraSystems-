package no.aura.amp.desktop

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import no.aura.amp.desktop.core.AuraCoreTls
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.amp.desktop.core.DesktopLocalMediaStreamer
import no.aura.connect.AuraConnectNode
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.NodeEndpoint
import no.aura.connect.model.NodeRole
import no.aura.connect.model.Platform
import no.aura.connect.modules.play.AuraPlayModule
import no.aura.connect.modules.play.CastRequest
import no.aura.connect.modules.play.PlayAction
import no.aura.connect.modules.play.PlayCommand
import no.aura.connect.modules.play.PlayMediaItem
import no.aura.connect.modules.play.PlaybackState
import no.aura.connect.modules.play.RepeatModeWire
import no.aura.connect.storage.SecureStorage
import no.aura.sdk.AuraSdkBridge
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class P2ConnectAndRemotePlaybackTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private class MemoryVault : SecureStorage {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun directP2pPairingRemotePlaybackQueueTransferAndSessionRecoveryWithoutAuraServer() = runBlocking {
        val portCtrl = freePort()
        val portRecv = freePort()
        val receivedCommands = CopyOnWriteArrayList<PlayCommand>()
        val receivedCasts = CopyOnWriteArrayList<CastRequest>()
        var shuffleState = false
        var repeatState = RepeatModeWire.OFF
        var positionState = 1000L
        val queue = mutableListOf(
            PlayMediaItem("t1", "Track One", "Artist A", durationMs = 180_000L),
            PlayMediaItem("t2", "Track Two", "Artist B", durationMs = 200_000L),
        )

        val recvNode = AuraConnectNode(
            device = DeviceInfo(
                id = "recv-tv-1",
                name = "Living Room TV",
                platform = Platform.ANDROID_TV,
                role = NodeRole.CLIENT,
                capabilities = setOf("aura.amp", "amp.player"),
            ),
            storage = MemoryVault(),
            listenPort = portRecv,
        )
        val recvPlay = recvNode.register(
            AuraPlayModule(
                isReceiver = true,
                isController = true,
                localStateProvider = {
                    PlaybackState(
                        deviceId = "recv-tv-1",
                        playing = true,
                        currentItem = queue.firstOrNull(),
                        queue = queue.toList(),
                        currentIndex = 0,
                        positionMs = positionState,
                        durationMs = 180_000L,
                        shuffle = shuffleState,
                        repeatMode = repeatState,
                    )
                },
                onCast = { _, req ->
                    receivedCasts.add(req)
                    queue.clear()
                    queue.addAll(req.items)
                    positionState = req.positionMs
                },
                onCommand = { _, cmd ->
                    receivedCommands.add(cmd)
                    when (cmd.action) {
                        PlayAction.SEEK -> cmd.positionMs?.let { positionState = it }
                        PlayAction.SET_SHUFFLE -> shuffleState = cmd.shuffle ?: !shuffleState
                        PlayAction.SET_REPEAT -> cmd.repeatMode?.let { repeatState = it }
                        PlayAction.QUEUE_ADD -> cmd.item?.let { item ->
                            if (cmd.playNext) queue.add(1.coerceAtMost(queue.size), item) else queue.add(item)
                        }
                        PlayAction.QUEUE_REMOVE -> cmd.fromIndex?.let { idx ->
                            if (idx in queue.indices) queue.removeAt(idx)
                        }
                        PlayAction.QUEUE_MOVE -> {
                            val f = cmd.fromIndex
                            val t = cmd.toIndex
                            if (f != null && t != null && f in queue.indices && t in queue.indices) {
                                val moved = queue.removeAt(f)
                                queue.add(t, moved)
                            }
                        }
                        else -> Unit
                    }
                },
            )
        )

        val ctrlNode = AuraConnectNode(
            device = DeviceInfo(
                id = "ctrl-desk-1",
                name = "Studio Mac",
                platform = Platform.DESKTOP_MACOS,
                role = NodeRole.CLIENT,
                capabilities = setOf("aura.amp"),
            ),
            storage = MemoryVault(),
            listenPort = portCtrl,
        )
        val ctrlPlay = ctrlNode.register(AuraPlayModule(isReceiver = false, isController = true))

        recvNode.startAndAwaitReady()
        ctrlNode.startAndAwaitReady()
        try {
            val session = recvNode.startPairingSession()
            val targetEp = NodeEndpoint("127.0.0.1", portRecv)

            // Invalid PIN must fail
            val wrongPair = ctrlNode.pairWithPin(targetEp, "000000")
            assertTrue(wrongPair.isFailure)

            // Valid 6-digit PIN pairing establishes trusted P2P session
            val paired = ctrlNode.pairWithPin(targetEp, session.pin).getOrThrow()
            assertEquals("recv-tv-1", paired.device.id)

            // Transport + shuffle + repeat + seek + queue add/play-next/remove/reorder + cast transfer
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.PLAY)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.PAUSE)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.NEXT)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.PREVIOUS)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.SEEK, positionMs = 45_000L)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.SET_SHUFFLE, shuffle = true)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.SET_REPEAT, repeatMode = RepeatModeWire.ONE)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.QUEUE_ADD, item = PlayMediaItem("t3", "Track Three", "Artist C"), playNext = false)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.QUEUE_ADD, item = PlayMediaItem("t4", "Track Next", "Artist D"), playNext = true)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.QUEUE_MOVE, fromIndex = 1, toIndex = 3)))
            assertTrue(ctrlPlay.sendCommand("recv-tv-1", PlayCommand(PlayAction.QUEUE_REMOVE, fromIndex = 2)))
            delay(80)
            assertTrue(
                ctrlPlay.cast(
                    "recv-tv-1",
                    CastRequest(
                        items = listOf(PlayMediaItem("handoff-1", "Handoff Track", "Artist H")),
                        startIndex = 0,
                        positionMs = 12_500L,
                        autoPlay = true,
                    )
                )
            )
            delay(250)

            assertTrue(receivedCommands.any { it.action == PlayAction.QUEUE_MOVE })
            assertTrue(receivedCommands.any { it.action == PlayAction.QUEUE_REMOVE })
            assertEquals(1, receivedCasts.size)
            assertTrue(shuffleState)
            assertEquals(RepeatModeWire.ONE, repeatState)
            assertEquals(12_500L, positionState)

            // Reconnect & restore remote session state
            assertTrue(ctrlNode.connectToPairedPeer("recv-tv-1", targetEp).isSuccess)
            val restored = ctrlPlay.requestState("recv-tv-1")
            assertNotNull(restored)
            assertEquals("Handoff Track", restored?.currentItem?.title)
            assertEquals(12_500L, restored?.positionMs)
            assertEquals(RepeatModeWire.ONE, restored?.repeatMode)
            assertTrue(restored?.shuffle == true)
            // Keep recvPlay referenced so module stays active
            assertNotNull(recvPlay)
        } finally {
            ctrlNode.stop()
            recvNode.stop()
        }
    }

    @Test
    fun authorizedDesktopLocalMediaStreamerSupportsRangeAndRejectsUnauthorized() {
        val sampleFile = tempDir.newFile("sample-audio.flac")
        val content = ByteArray(4096) { (it % 251).toByte() }
        sampleFile.writeBytes(content)

        val streamer = DesktopLocalMediaStreamer()
        try {
            val url = streamer.offer(sampleFile, "127.0.0.1")
            assertNotNull(url)

            // Full 200 OK
            val fullConn = (URI(url!!).toURL().openConnection() as HttpURLConnection)
            assertEquals(200, fullConn.responseCode)
            val fullBytes = fullConn.inputStream.readBytes()
            fullConn.disconnect()
            assertEquals(content.toList(), fullBytes.toList())

            // Partial 206 Range request
            val rangeConn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=100-131")
            }
            assertEquals(206, rangeConn.responseCode)
            assertEquals("bytes 100-131/4096", rangeConn.getHeaderField("Content-Range"))
            val slice = rangeConn.inputStream.readBytes()
            rangeConn.disconnect()
            assertEquals(content.slice(100..131), slice.toList())

            // Unauthorized bogus token rejected with 404
            val badUrl = url.substringBeforeLast("/") + "/" + "0".repeat(64)
            val badConn = (URI(badUrl).toURL().openConnection() as HttpURLConnection)
            assertEquals(404, badConn.responseCode)
            badConn.disconnect()
        } finally {
            streamer.stop()
        }
    }

    @Test
    fun remotePlaybackEndpointsAndSseReconnectCatchupAgainstPinnedHttpsServer() {
        val ksFile = File(tempDir.root, "remote-srv.p12")
        val pass = "remote-pass"
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val gen = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", "srv", "-keyalg", "EC", "-groupname", "secp256r1",
            "-dname", "CN=auraserver-remote", "-validity", "2", "-storetype", "PKCS12",
            "-keystore", ksFile.path, "-storepass", pass, "-noprompt",
        ).redirectErrorStream(true).start()
        check(gen.waitFor(10, TimeUnit.SECONDS) && gen.exitValue() == 0)

        val ks = KeyStore.getInstance("PKCS12").apply { ksFile.inputStream().use { load(it, pass.toCharArray()) } }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, pass.toCharArray()) }
        val serverPin = AuraCoreTls.pinOf(ks.getCertificate("srv"))

        val seenCmds = mutableSetOf<String>()
        var queueRev = 1L
        var lastState = JSONObject()

        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        })
        server.createContext("/api/v1/remote/state") { ex ->
            if (ex.requestHeaders.getFirst("Authorization") != "Bearer ac_remote_tok") {
                ex.sendResponseHeaders(401, -1); ex.close(); return@createContext
            }
            lastState = JSONObject(ex.requestBody.bufferedReader().readText())
            val out = lastState.put("sessionId", "sess_1").toString().toByteArray()
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.createContext("/api/v1/remote/devices") { ex ->
            if (ex.requestHeaders.getFirst("Authorization") != "Bearer ac_remote_tok") {
                ex.sendResponseHeaders(401, -1); ex.close(); return@createContext
            }
            val resp = JSONObject().put("sessions", JSONArray().put(lastState)).toString().toByteArray()
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/api/v1/remote/command") { ex ->
            if (ex.requestHeaders.getFirst("Authorization") != "Bearer ac_remote_tok") {
                ex.sendResponseHeaders(403, -1); ex.close(); return@createContext
            }
            val req = JSONObject(ex.requestBody.bufferedReader().readText())
            val cmdId = req.optString("command_id", "cmd-auto")
            val expRev = if (req.isNull("expected_queue_revision")) null else req.optLong("expected_queue_revision")
            if (expRev != null && expRev != queueRev) {
                val err = """{"error":"queue_revision_conflict"}""".toByteArray()
                ex.sendResponseHeaders(409, err.size.toLong())
                ex.responseBody.use { it.write(err) }
                return@createContext
            }
            val dup = !seenCmds.add(cmdId)
            if (!dup) queueRev++
            val ack = JSONObject()
                .put("commandId", cmdId)
                .put("duplicateIgnored", dup)
                .put("targetDeviceId", req.getString("target_device_id"))
                .put("action", req.getString("action"))
                .put("queueRevision", queueRev)
                .put("status", "dispatched")
                .toString().toByteArray()
            ex.sendResponseHeaders(200, ack.size.toLong())
            ex.responseBody.use { it.write(ack) }
        }
        server.createContext("/api/v1/remote/stream") { ex ->
            val lastId = ex.requestHeaders.getFirst("Last-Event-ID")?.toIntOrNull() ?: 0
            val sse = buildString {
                if (lastId < 1) append("id: 1\nevent: playback.started\ndata: {\"title\":\"Granite\"}\n\n")
                if (lastId < 2) append("id: 2\nevent: queue.updated\ndata: {\"queueRevision\":2}\n\n")
            }.toByteArray()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, sse.size.toLong())
            ex.responseBody.use { it.write(sse) }
        }
        server.start()

        try {
            val baseHttps = "https://127.0.0.1:${server.address.port}"
            val vault = MemoryVault().apply {
                put(AuraCoreTls.KEY_SERVER_URL, baseHttps)
                put(AuraCoreTls.KEY_TLS_PIN, serverPin)
                put(AuraCoreTls.KEY_ACCESS_TOKEN, "ac_remote_tok")
                put(AuraCoreTls.KEY_REPAIR_REQUIRED, "false")
            }
            val repo = DesktopAuraCoreRepository(vault = vault)

            val stRes = runBlocking {
                repo.publishRemotePlaybackState("""{"playbackDeviceId":"tv-1","mediaId":"track-42","title":"Granite","positionMs":42000}""")
            }.getOrThrow()
            assertEquals("sess_1", stRes.getString("sessionId"))

            val sessions = runBlocking { repo.fetchRemoteSessions() }.getOrThrow()
            assertEquals(1, sessions.length())
            assertEquals("Granite", sessions.getJSONObject(0).getString("title"))

            // Idempotent command dispatch + duplicate replay ignored + queue revision conflict rejected
            val ack1 = runBlocking {
                repo.dispatchRemoteCommand("tv-1", "REORDER_QUEUE", """{"fromIndex":0,"toIndex":1}""", commandId = "cmd-99", expectedQueueRevision = 1L)
            }.getOrThrow()
            assertFalse(ack1.duplicateIgnored)
            assertEquals(2L, ack1.queueRevision)

            val ackDup = runBlocking {
                repo.dispatchRemoteCommand("tv-1", "REORDER_QUEUE", """{"fromIndex":0,"toIndex":1}""", commandId = "cmd-99", expectedQueueRevision = 2L)
            }.getOrThrow()
            assertTrue(ackDup.duplicateIgnored)

            val conflict = runBlocking {
                repo.dispatchRemoteCommand("tv-1", "REMOVE_FROM_QUEUE", """{"queueItemId":"qi-1"}""", commandId = "cmd-100", expectedQueueRevision = 1L)
            }
            assertTrue(conflict.isFailure)

            // SSE stream catch-up via Last-Event-ID
            val evs1 = mutableListOf<String>()
            val lastSeen = runBlocking {
                repo.observeRemoteStream(lastEventId = null, maxEvents = 2) { ev -> evs1.add("${ev.id}:${ev.event}") }
            }.getOrThrow()
            assertEquals("2", lastSeen)
            assertEquals(listOf("1:playback.started", "2:queue.updated"), evs1)

            val evs2 = mutableListOf<String>()
            runBlocking {
                repo.observeRemoteStream(lastEventId = "1", maxEvents = 1) { ev -> evs2.add("${ev.id}:${ev.event}") }
            }.getOrThrow()
            assertEquals(listOf("2:queue.updated"), evs2)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun endpointPrioritizationPrefersLanOverTailscaleAndDeduplicates() {
        val sorted = AuraSdkBridge.prioritizeEndpoints(
            listOf(
                "https://auraserver-1.tail6f1818.ts.net:8443",
                "https://100.77.182.107:8443",
                "https://192.168.1.50:8443",
                "https://192.168.1.50:8443/",
            )
        )
        assertEquals(
            listOf(
                "https://192.168.1.50:8443",
                "https://auraserver-1.tail6f1818.ts.net:8443",
                "https://100.77.182.107:8443",
            ),
            sorted,
        )
    }
}

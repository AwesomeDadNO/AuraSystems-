package no.aura.amp.desktop

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import no.aura.amp.desktop.core.AuraCoreTls
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.amp.desktop.core.DesktopAuraSyncEngine
import no.aura.connect.storage.SecureStorage
import no.aura.sdk.AuraSdkBridge
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class P4AuraServerMusicSourceTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private class MemoryVault : SecureStorage {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    @Test
    fun browsePaginationSearchArtworkAndPinnedRange206StreamingWorkAgainstAuraServerV1() = runBlocking {
        val dir = tempDir.newFolder("p4-music")
        val engine = DesktopAuraSyncEngine(File(dir, "sync.json"), File(dir, "backup.json")) { "desk-p4" }
        val vault = MemoryVault()
        val (sslCtx, pin) = selfSignedContext()
        val audioBytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        val svgArtwork = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()

        val allTracks = listOf(
            JSONObject().put("id", "tr_1").put("title", "Chokehold").put("artist", "Sleep Token").put("album", "Take Me Back To Eden").put("genre", "Progressive Metal").put("duration_ms", 304000).put("codec", "flac").put("sample_rate_hz", 44100).put("bitrate_kbps", 1024),
            JSONObject().put("id", "tr_2").put("title", "Granite").put("artist", "Sleep Token").put("album", "Take Me Back To Eden").put("genre", "Progressive Metal").put("duration_ms", 225000).put("codec", "flac"),
            JSONObject().put("id", "tr_3").put("file_name", "aurora_ambient.flac").put("album_artist", "Nordic Ensemble").put("album", "Fjord").put("genre", "Ambient").put("duration_ms", 190000),
        )

        val expectedToken = "ac_p4_music_token"
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = HttpsConfigurator(sslCtx)

        fun authorized(ex: com.sun.net.httpserver.HttpExchange): Boolean {
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer $expectedToken") {
                val b = """{"error":"unauthorized"}""".toByteArray()
                ex.sendResponseHeaders(401, b.size.toLong())
                ex.responseBody.use { it.write(b) }
                return false
            }
            return true
        }

        server.createContext("/api/music/status") { ex ->
            if (!authorized(ex)) return@createContext
            val b = """{"discover":true,"sources":true,"download":false,"service":"AuraServer"}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/library") { ex ->
            ex.sendResponseHeaders(404, 0)
            ex.responseBody.close()
        }
        server.createContext("/api/media/overview") { ex ->
            if (!authorized(ex)) return@createContext
            val b = """{"counts":{"audio":3,"video":0},"genres":["Progressive Metal","Ambient"]}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/library/tracks") { ex ->
            if (!authorized(ex)) return@createContext
            val queryStr = ex.requestURI.rawQuery.orEmpty()
            val params = queryStr.split('&').mapNotNull {
                val p = it.split('=', limit = 2)
                if (p.size == 2) p[0] to java.net.URLDecoder.decode(p[1], "UTF-8") else null
            }.toMap()
            val limit = params["limit"]?.toIntOrNull() ?: 100
            val offset = params["offset"]?.toIntOrNull() ?: 0
            val genre = params["genre"].orEmpty()
            val q = params["q"].orEmpty()
            val filtered = allTracks.filter { item ->
                (genre.isBlank() || item.optString("genre").equals(genre, ignoreCase = true)) &&
                    (q.isBlank() || item.toString().contains(q, ignoreCase = true))
            }
            val slice = filtered.drop(offset).take(limit)
            val b = JSONObject().put("tracks", JSONArray(slice)).put("total", filtered.size).toString().toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/library/albums") { ex ->
            if (!authorized(ex)) return@createContext
            val b = JSONObject().put(
                "albums",
                JSONArray()
                    .put(JSONObject().put("title", "Take Me Back To Eden").put("artist", "Sleep Token").put("year", 2023).put("cover_url", "/api/library/cover/tr_1"))
                    .put(JSONObject().put("title", "Fjord").put("artist", "Nordic Ensemble").put("year", 2024).put("cover_url", "/api/library/cover/tr_3")),
            ).toString().toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/music/search") { ex ->
            if (!authorized(ex)) return@createContext
            val b = JSONObject().put("tracks", JSONArray(allTracks.take(2))).put("total", 2).toString().toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/library/cover/") { ex ->
            if (!authorized(ex)) return@createContext
            ex.responseHeaders.add("Content-Type", "image/svg+xml")
            ex.sendResponseHeaders(200, svgArtwork.size.toLong())
            ex.responseBody.use { it.write(svgArtwork) }
        }
        server.createContext("/api/library/stream/") { ex ->
            if (!authorized(ex)) return@createContext
            val method = ex.requestMethod.uppercase()
            val rng = ex.requestHeaders.getFirst("Range")
            ex.responseHeaders.add("Content-Type", "audio/flac")
            ex.responseHeaders.add("Accept-Ranges", "bytes")
            if (rng != null && rng.startsWith("bytes=")) {
                val parts = rng.removePrefix("bytes=").split('-', limit = 2)
                val start = parts[0].toLongOrNull() ?: 0L
                val end = parts.getOrNull(1)?.toLongOrNull() ?: (audioBytes.size - 1L)
                if (start >= audioBytes.size || end < start || end >= audioBytes.size) {
                    ex.responseHeaders.add("Content-Range", "bytes */${audioBytes.size}")
                    ex.sendResponseHeaders(416, -1)
                    ex.responseBody.close()
                    return@createContext
                }
                val chunkLen = (end - start + 1).toInt()
                ex.responseHeaders.add("Content-Range", "bytes $start-$end/${audioBytes.size}")
                ex.sendResponseHeaders(206, if (method == "HEAD") -1 else chunkLen.toLong())
                if (method != "HEAD") {
                    ex.responseBody.use { it.write(audioBytes, start.toInt(), chunkLen) }
                } else {
                    ex.responseBody.close()
                }
            } else {
                ex.sendResponseHeaders(200, if (method == "HEAD") -1 else audioBytes.size.toLong())
                if (method != "HEAD") {
                    ex.responseBody.use { it.write(audioBytes) }
                } else {
                    ex.responseBody.close()
                }
            }
        }
        server.createContext("/api/v1/sync") { ex ->
            if (!authorized(ex)) return@createContext
            val b = """{"profileId":"p_admin","latestRevision":0,"events":[]}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/auraconnect/snapshot") { ex ->
            if (!authorized(ex)) return@createContext
            val b = """{"schemaVersion":1,"snapshotId":"s1","createdAt":1000,"sourceApp":"auraserver","sourceDeviceId":"core1","core":{"activeProfileId":"p_admin","profiles":[]},"modules":{}}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/v1/link/me") { ex ->
            if (!authorized(ex)) return@createContext
            val b = """{"device":{"id":"desk-p4","sync_profiles":["p_admin"]}}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/v1/media/music-videos") { ex ->
            if (!authorized(ex)) return@createContext
            val b = """{"items":[]}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }

        server.start()
        try {
            val base = "https://127.0.0.1:${server.address.port}"
            vault.put(AuraCoreTls.KEY_SERVER_URL, base)
            vault.put(AuraCoreTls.KEY_ACCESS_TOKEN, expectedToken)
            vault.put(AuraCoreTls.KEY_TLS_PIN, pin)
            vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "false")

            val repo = DesktopAuraCoreRepository(vault = vault, syncEngine = engine)
            val lib = repo.loadLibrary().getOrThrow()

            assertEquals(3, lib.tracks.size)
            assertEquals(3, lib.connectionInfo.tracksCount)
            assertEquals(2, lib.albums.size)
            assertTrue("Progressive Metal" in lib.genres)
            assertTrue("Ambient" in lib.genres)
            assertEquals(2, lib.artists.size)
            assertEquals("aurora_ambient", lib.tracks.first { it.id == "amc:tr_3" }.title)
            assertEquals("Nordic Ensemble", lib.tracks.first { it.id == "amc:tr_3" }.artist)

            // Pagination check
            val page1 = repo.fetchTracksPage(limit = 2, offset = 0).getOrThrow()
            assertEquals(2, page1.tracks.size)
            assertEquals(3, page1.total)
            val page2 = repo.fetchTracksPage(limit = 2, offset = 2).getOrThrow()
            assertEquals(1, page2.tracks.size)
            assertEquals("amc:tr_3", page2.tracks.single().id)

            // Search check
            val searched = repo.search("Sleep Token").getOrThrow()
            assertEquals(2, searched.size)

            // Artwork via pinned HTTPS proxy
            val coverUrl = lib.tracks.first().coverUrl
            assertTrue(coverUrl.startsWith("http://127.0.0.1:"))
            val artConn = URI(coverUrl).toURL().openConnection() as HttpURLConnection
            assertEquals(200, artConn.responseCode)
            assertEquals(svgArtwork.toList(), artConn.inputStream.readBytes().toList())
            artConn.disconnect()

            // Range 206 streaming + seek via pinned HTTPS proxy
            val streamUrl = lib.tracks.first().streamUrl
            val rangeConn = (URI(streamUrl).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=0-65535")
            }
            assertEquals(206, rangeConn.responseCode)
            assertEquals("bytes 0-65535/${audioBytes.size}", rangeConn.getHeaderField("Content-Range"))
            assertEquals(audioBytes.slice(0..65535), rangeConn.inputStream.readBytes().toList())
            rangeConn.disconnect()

            val seekConn = (URI(streamUrl).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=65536-66559")
            }
            assertEquals(206, seekConn.responseCode)
            assertEquals(audioBytes.slice(65536..66559), seekConn.inputStream.readBytes().toList())
            seekConn.disconnect()

            val badRange = (URI(streamUrl).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=9999999-10000000")
            }
            assertEquals(416, badRange.responseCode)
            badRange.disconnect()

            // Revoked token triggers 401 -> REVOKED + rePairRequired
            vault.put(AuraCoreTls.KEY_ACCESS_TOKEN, "ac_revoked_token")
            val unauthorized = repo.fetchTracksPage()
            assertTrue(unauthorized.isFailure)
            assertTrue(repo.connectionInfo.value.rePairRequired)
        } finally {
            server.stop(0)
        }

        // Unavailable server returns graceful failure (unreachable port)
        vault.put(AuraCoreTls.KEY_ACCESS_TOKEN, expectedToken)
        vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "false")
        val offlineRepo = DesktopAuraCoreRepository(vault = vault, syncEngine = engine)
        val offlineLib = offlineRepo.loadLibrary()
        assertTrue(offlineLib.isFailure)
        assertFalse(offlineRepo.connectionInfo.value.statusMessage.isBlank())
    }

    private fun selfSignedContext(): Pair<SSLContext, String> {
        val id = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        val priv = KeyFactory.getInstance("EC")
            .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(id.pkcs8Base64)))
        val cert = buildSelfSignedX509("127.0.0.1", priv, Base64.getDecoder().decode(id.publicKeySpkiBase64))
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("server", priv, charArrayOf('p'), arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, charArrayOf('p'))
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
        return ctx to AuraCoreTls.pinOf(cert)
    }

    private fun buildSelfSignedX509(
        cn: String,
        priv: PrivateKey,
        spki: ByteArray,
    ): java.security.cert.X509Certificate {
        val issuer = encodeName("CN=$cn")
        val now = System.currentTimeMillis()
        val validity = derSeq(derUtc(Date(now - 60_000)), derUtc(Date(now + 86_400_000)))
        val san = derTag(
            0xA3,
            derSeq(
                derSeq(
                    derOid(intArrayOf(2, 5, 29, 17)),
                    derOctet(derSeq(derTag(0x87, byteArrayOf(127, 0, 0, 1)))),
                )
            ),
        )
        val sigAlg = derSeq(derOid(intArrayOf(1, 2, 840, 10045, 4, 3, 2)))
        val tbs = derSeq(
            derTag(0xA0, derInt(BigInteger.valueOf(2))),
            derInt(BigInteger(64, SecureRandom())),
            sigAlg,
            issuer,
            validity,
            issuer,
            spki,
            san,
        )
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(priv)
            update(tbs)
            sign()
        }
        val full = derSeq(tbs, sigAlg, derBitString(sig))
        return java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(full.inputStream()) as java.security.cert.X509Certificate
    }

    private fun encodeName(dn: String): ByteArray {
        val cn = dn.removePrefix("CN=")
        val rdn = derSet(derSeq(derOid(intArrayOf(2, 5, 4, 3)), derUtf8(cn)))
        return derSeq(rdn)
    }

    private fun derSeq(vararg items: ByteArray) = derTag(0x30, concat(*items))
    private fun derSet(vararg items: ByteArray) = derTag(0x31, concat(*items))
    private fun derInt(v: BigInteger) = derTag(0x02, v.toByteArray())
    private fun derOctet(b: ByteArray) = derTag(0x04, b)
    private fun derUtf8(s: String) = derTag(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun derBitString(b: ByteArray) = derTag(0x03, byteArrayOf(0) + b)
    private fun derUtc(d: Date): ByteArray {
        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'").apply { timeZone = TimeZone.getTimeZone("UTC") }
        return derTag(0x17, fmt.format(d).toByteArray(Charsets.US_ASCII))
    }

    private fun derOid(parts: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(parts[0] * 40 + parts[1])
        for (i in 2 until parts.size) {
            var v = parts[i]
            val stack = mutableListOf<Int>()
            stack.add(v and 0x7F)
            v = v ushr 7
            while (v > 0) {
                stack.add((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            for (j in stack.size - 1 downTo 0) out.write(stack[j])
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derTag(tag: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = body.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> { out.write(0x81); out.write(len) }
            else -> { out.write(0x82); out.write(len shr 8); out.write(len and 0xFF) }
        }
        out.write(body)
        return out.toByteArray()
    }

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach { out.write(it) }
        return out.toByteArray()
    }
}

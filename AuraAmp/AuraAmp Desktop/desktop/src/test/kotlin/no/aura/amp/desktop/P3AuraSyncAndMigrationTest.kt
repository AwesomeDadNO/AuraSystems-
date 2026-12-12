package no.aura.amp.desktop

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import no.aura.amp.desktop.core.AuraCoreTls
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.amp.desktop.core.DesktopAuraSyncEngine
import no.aura.amp.desktop.core.DesktopPlaylistStore
import no.aura.amp.desktop.core.DesktopStorage
import no.aura.amp.desktop.core.FollowedArtist
import no.aura.amp.desktop.core.UserPlaylist
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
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
import java.net.InetSocketAddress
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class P3AuraSyncAndMigrationTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private class MemoryVault : SecureStorage {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private fun sampleTrack(id: String, title: String = "Track $id"): TrackItem = TrackItem(
        id = id,
        number = 1,
        title = title,
        artist = "Sleep Token",
        album = "Sundowning",
        durationSec = 240,
        qualityLabel = "FLAC",
        artwork = paletteForKey(id),
        origin = if (id.startsWith("amc:")) "amc" else "deezer",
        sourceRef = id.removePrefix("amc:"),
    )

    @Test
    fun migrationCreatesVerifiableBackupSalvagesValidQuarantinesCorruptAndRollsBack() {
        val dir = tempDir.newFolder("migration")
        val playlistsFile = File(dir, "playlists.json")
        val profilesFile = File(dir, "profiles.json")
        val syncFile = File(dir, "aurasync_v1.json")
        val backupFile = File(dir, "aurasync_pre_migration_backup.json")
        val vault = MemoryVault()

        val originalPlaylistsJson = JSONArray().apply {
            put(JSONObject().put("id", "pl_keep_1").put("name", "Evening Mix").put("description", "Lossless").put("tracks", JSONArray()))
            put(JSONObject().put("name", "Corrupt Missing Id"))
        }.toString(2)
        playlistsFile.writeText(originalPlaylistsJson, Charsets.UTF_8)

        val secretArl = "abcdef0123456789abcdef0123456789abcdef0123456789"
        val originalProfilesJson = JSONObject().apply {
            put("activeId", "main")
            put("deezerArl", secretArl)
            put("profiles", JSONArray().put(JSONObject().put("id", "main").put("name", "Owner")))
        }.toString(2)
        profilesFile.writeText(originalProfilesJson, Charsets.UTF_8)

        val engine = DesktopAuraSyncEngine(syncFile = syncFile, backupFile = backupFile) { "dev-mac-1" }
        val first = engine.migrateIfNeeded(playlistsFile, profilesFile, eclipseVault = vault)
        assertTrue(first.migratedNow)
        assertTrue(first.backupCreated)
        assertEquals(1, first.schemaVersion)
        assertEquals(1, first.quarantinedCount)

        // Idempotent second run
        val second = engine.migrateIfNeeded(playlistsFile, profilesFile, eclipseVault = vault)
        assertFalse(second.migratedNow)
        assertEquals(1, second.quarantinedCount)

        // Secret migrated into SecureStorage and stripped from profiles.json; never written in plaintext sync ledger
        assertEquals(secretArl, vault.get("deezer.arl"))
        assertFalse(profilesFile.readText(Charsets.UTF_8).contains(secretArl))
        assertFalse(syncFile.readText(Charsets.UTF_8).contains(secretArl))

        // Valid playlist salvaged cleanly
        val salvaged = JSONArray(playlistsFile.readText(Charsets.UTF_8))
        assertEquals(1, salvaged.length())
        assertEquals("pl_keep_1", salvaged.getJSONObject(0).getString("id"))

        // Rollback restores exact pre-migration byte state
        val rollback = engine.rollbackFromBackup(playlistsFile, profilesFile)
        assertTrue(rollback.isSuccess)
        assertEquals(0, engine.schemaVersion())
        assertEquals(originalPlaylistsJson, playlistsFile.readText(Charsets.UTF_8))
        assertEquals(originalProfilesJson, profilesFile.readText(Charsets.UTF_8))
    }

    @Test
    fun deltaSyncAdvancesCursorHandlesTombstonesDuplicatesAndProfileIsolation() {
        val dir = tempDir.newFolder("delta-sync")
        val engine = DesktopAuraSyncEngine(
            syncFile = File(dir, "aurasync_v1.json"),
            backupFile = File(dir, "backup.json"),
        ) { "dev-mac-1" }

        // Cross-profile delta rejected
        val crossProfileDelta = JSONObject().apply {
            put("profileId", "p_other")
            put("latestRevision", 10L)
            put("events", JSONArray())
        }.toString()
        val crossRes = engine.applyDeltaResponse("p_admin", crossProfileDelta)
        assertTrue(crossRes.isFailure)
        assertTrue(crossRes.exceptionOrNull() is SecurityException)

        // Malformed delta rejected without advancing cursor
        assertTrue(engine.applyDeltaResponse("p_admin", "{broken-json").isFailure)
        assertEquals(0L, engine.lastRevision("p_admin"))

        // Valid delta batch: playlist with ordered tracks + playlist delete + favorite like
        val events = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("revision", 5L)
                    put("profile_id", "p_admin")
                    put("entity_type", "playlist")
                    put("entity_id", "pl_sync_1")
                    put("operation", "upsert")
                    put("source_device_id", "dev-phone-1")
                    put("timestamp_ms", 1765276200000L)
                    put(
                        "payload_json",
                        JSONObject().apply {
                            put("title", "Roadtrip")
                            put(
                                "items",
                                JSONArray().apply {
                                    put(JSONObject().put("id", "amc:t2").put("title", "Second").put("artist", "A").put("position", 1))
                                    put(JSONObject().put("id", "amc:t1").put("title", "First").put("artist", "A").put("position", 0))
                                },
                            )
                        }.toString(),
                    )
                }
            )
            put(
                JSONObject().apply {
                    put("revision", 6L)
                    put("profile_id", "p_admin")
                    put("entity_type", "playlist")
                    put("entity_id", "pl_deleted_remote")
                    put("operation", "delete")
                    put("source_device_id", "dev-phone-1")
                    put("timestamp_ms", 1765276205000L)
                    put("payload_json", JSONObject().put("deleted", true).toString())
                }
            )
            put(
                JSONObject().apply {
                    put("revision", 7L)
                    put("profile_id", "p_admin")
                    put("entity_type", "favorite")
                    put("entity_id", "amc:fav_1")
                    put("operation", "upsert")
                    put("source_device_id", "dev-phone-1")
                    put("timestamp_ms", 1765276206000L)
                    put("payload_json", JSONObject().put("liked", true).put("title", "Alkaline").put("artist", "Sleep Token").toString())
                }
            )
        }
        val firstBatch = engine.applyDeltaResponse(
            "p_admin",
            JSONObject().put("profileId", "p_admin").put("latestRevision", 7L).put("events", events).toString(),
        ).getOrThrow()

        assertEquals(0L, firstBatch.previousCursor)
        assertEquals(7L, firstBatch.newCursor)
        assertEquals(3, firstBatch.appliedEvents)
        assertEquals(0, firstBatch.duplicateEventsSkipped)
        assertTrue("pl_deleted_remote" in firstBatch.playlistDeletes)
        assertEquals(listOf("amc:t1", "amc:t2"), firstBatch.updatedPlaylists.single().tracks.map { it.id })
        assertTrue("pl_deleted_remote" in engine.deletedPlaylistIds("p_admin"))
        assertEquals(0L, engine.lastRevision("p_guest"))

        // Replaying same events is strictly idempotent
        val replay = engine.applyDeltaResponse(
            "p_admin",
            JSONObject().put("profileId", "p_admin").put("latestRevision", 7L).put("events", events).toString(),
        ).getOrThrow()
        assertEquals(0, replay.appliedEvents)
        assertEquals(3, replay.duplicateEventsSkipped)
    }

    @Test
    fun offlineMutationsPersistAcrossReloadAndReconcileOnPinnedHttpsServer() = runBlocking {
        val dir = tempDir.newFolder("offline-reconcile")
        val syncFile = File(dir, "aurasync_v1.json")
        val backupFile = File(dir, "backup.json")
        val vault = MemoryVault()

        // 1. Offline mode (no credentials): record mutations and verify persistent journal survives reload
        val offlineEngine = DesktopAuraSyncEngine(syncFile, backupFile) { "dev-desktop-1" }
        val offlineRepo = DesktopAuraCoreRepository(vault = vault, syncEngine = offlineEngine)
        offlineRepo.setActiveProfileId("p_admin")
        offlineRepo.syncLike(sampleTrack("amc:offline_1", "Granite"), isLiked = true)
        offlineRepo.syncFollow(FollowedArtist("Sleep Token", artistId = "art_1"), following = false)
        offlineRepo.syncPlaylist(UserPlaylist(id = "pl_del_local", name = "Old Mix"), isDelete = true)
        offlineRepo.syncProgress(sampleTrack("amc:offline_1", "Granite"), positionMs = 45_000L, durationMs = 220_000L, playing = true)

        assertEquals(4, offlineEngine.pendingMutationCount("p_admin"))
        assertTrue("pl_del_local" in offlineEngine.deletedPlaylistIds("p_admin"))

        // Reload fresh instance from disk and attach pinned mock HTTPS server
        val reloadedEngine = DesktopAuraSyncEngine(syncFile, backupFile) { "dev-desktop-1" }
        assertEquals(4, reloadedEngine.pendingMutationCount("p_admin"))

        val (sslCtx, pin) = selfSignedContext()
        val dispatches = CopyOnWriteArrayList<JSONObject>()
        val progresses = CopyOnWriteArrayList<JSONObject>()
        val deltaSinceSeen = AtomicReference<String?>(null)
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = HttpsConfigurator(sslCtx)
        server.createContext("/api/auraconnect/dispatch") { ex ->
            val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            dispatches.add(JSONObject(raw))
            val out = """{"status":"dispatched"}""".toByteArray()
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.createContext("/api/v1/sync/progress") { ex ->
            val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            progresses.add(JSONObject(raw))
            val out = """{"status":"synced","revision":11}""".toByteArray()
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.createContext("/api/v1/sync") { ex ->
            deltaSinceSeen.set(ex.requestURI.rawQuery)
            val resp = JSONObject().apply {
                put("profileId", "p_admin")
                put("latestRevision", 12L)
                put(
                    "events",
                    JSONArray().put(
                        JSONObject().apply {
                            put("revision", 12L)
                            put("profile_id", "p_admin")
                            put("entity_type", "playlist")
                            put("entity_id", "pl_remote_99")
                            put("operation", "upsert")
                            put("timestamp_ms", System.currentTimeMillis() + 5_000L)
                            put("payload_json", JSONObject().put("title", "From Core").put("items", JSONArray()).toString())
                        }
                    ),
                )
            }.toString().toByteArray()
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/api/music/status") { ex ->
            val b = """{"service":"AuraMusicEngine"}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/library") { ex ->
            val b = """{"artists":1,"albums":1,"tracks":0}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/library/tracks") { ex ->
            val b = """{"tracks":[],"total":0}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/library/albums") { ex ->
            val b = """{"albums":[]}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/v1/media/music-videos") { ex ->
            val b = """{"items":[]}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/v1/link/me") { ex ->
            val b = """{"device":{"id":"dev-desktop-1","sync_profiles":["p_admin"]}}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/api/auraconnect/snapshot") { ex ->
            // Include the locally deleted playlist in remote snapshot — local tombstone (newer ts) must prevent resurrection!
            val snap = JSONObject().apply {
                put("schemaVersion", 1)
                put("snapshotId", "snap_1")
                put("createdAt", System.currentTimeMillis() - 60_000L)
                put("sourceApp", "auraserver")
                put("sourceDeviceId", "core-1")
                put("core", JSONObject().put("activeProfileId", "p_admin").put("profiles", JSONArray()))
                put(
                    "modules",
                    JSONObject().put(
                        "sync_state",
                        JSONObject().put(
                            "playlists",
                            JSONArray().put(
                                JSONObject().put("id", "pl_del_local").put("title", "Zombie Playlist").put("deleted", false).put("items", JSONArray())
                            ),
                        ),
                    ),
                )
            }.toString().toByteArray()
            ex.sendResponseHeaders(200, snap.size.toLong())
            ex.responseBody.use { it.write(snap) }
        }
        server.start()
        try {
            val base = "https://127.0.0.1:${server.address.port}"
            vault.put(AuraCoreTls.KEY_SERVER_URL, base)
            vault.put(AuraCoreTls.KEY_ACCESS_TOKEN, "ac_p3_test_token")
            vault.put(AuraCoreTls.KEY_TLS_PIN, pin)
            vault.put(AuraCoreTls.KEY_REPAIR_REQUIRED, "false")

            val onlineRepo = DesktopAuraCoreRepository(vault = vault, syncEngine = reloadedEngine)
            onlineRepo.setActiveProfileId("p_admin")
            val lib = onlineRepo.loadLibrary().getOrThrow()

            // Offline queue flushed and acknowledged
            assertEquals(0, reloadedEngine.pendingMutationCount("p_admin"))
            assertEquals(3, dispatches.size)
            assertEquals(1, progresses.size)
            assertEquals(12L, reloadedEngine.lastRevision("p_admin"))
            assertTrue(deltaSinceSeen.get().orEmpty().contains("profile_id=p_admin"))

            // Locally tombstoned playlist stayed suppressed; delta-added playlist appeared
            assertFalse(lib.playlists.any { it.id == "pl_del_local" })
            assertTrue("pl_del_local" in lib.deletedPlaylistIds)
            assertTrue(lib.playlists.any { it.id == "pl_remote_99" })

            // PlaylistStore removes tombstoned playlists when applied
            val storeFile = File(dir, "store_pl.json")
            val plStore = DesktopPlaylistStore(storeFile)
            plStore.mergeRemote(listOf(UserPlaylist(id = "pl_del_local", name = "Old"), UserPlaylist(id = "pl_remote_99", name = "From Core")))
            plStore.removePlaylistsById(lib.deletedPlaylistIds)
            assertFalse(plStore.playlists.value.any { it.id == "pl_del_local" })
            assertTrue(plStore.playlists.value.any { it.id == "pl_remote_99" })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun deterministicConflictResolutionHonorsRevisionTimestampTombstoneAndDeviceId() {
        assertTrue(AuraSdkBridge.resolveSyncConflict(4, 1000, false, "a", 5, 500, false, "b").remoteWins)
        assertFalse(AuraSdkBridge.resolveSyncConflict(5, 1000, false, "a", 5, 900, true, "b").remoteWins)
        assertTrue(AuraSdkBridge.resolveSyncConflict(5, 1000, false, "a", 5, 1000, true, "a").remoteWins)
        assertTrue(AuraSdkBridge.resolveSyncConflict(5, 1000, false, "a", 5, 1000, false, "z").remoteWins)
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

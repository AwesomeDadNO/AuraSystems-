package com.aura.amp.repository

import android.content.SharedPreferences
import com.aura.amp.data.AuraSyncStore
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import no.aura.sdk.AuraSdkBridge
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class P3MobileAuraSyncAndMigrationTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    @Before
    fun resetStore() {
        AuraSyncStore.resetForTest()
    }

    private fun inMemoryPrefs(initial: Map<String, Any?> = emptyMap()): SharedPreferences {
        val store = LinkedHashMap<String, Any?>(initial)
        lateinit var prefsProxy: SharedPreferences
        fun makeEditor(): SharedPreferences.Editor {
            val pending = LinkedHashMap<String, Any?>(store)
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "putString" -> { pending[args[0] as String] = args[1] as? String; return@newProxyInstance makeEditor() }
                    "remove" -> { pending.remove(args[0] as String); return@newProxyInstance makeEditor() }
                    "clear" -> { pending.clear(); return@newProxyInstance makeEditor() }
                    "apply" -> { store.clear(); store.putAll(pending); Unit }
                    "commit" -> { store.clear(); store.putAll(pending); true }
                    else -> null
                }
            } as SharedPreferences.Editor
        }
        // Single-transaction editor for chained calls
        fun chainedEditor(): SharedPreferences.Editor {
            val staged = LinkedHashMap<String, Any?>(store)
            lateinit var editor: SharedPreferences.Editor
            editor = Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "putString" -> { staged[args[0] as String] = args[1] as? String; editor }
                    "putBoolean" -> { staged[args[0] as String] = args[1] as Boolean; editor }
                    "putLong" -> { staged[args[0] as String] = args[1] as Long; editor }
                    "putInt" -> { staged[args[0] as String] = args[1] as Int; editor }
                    "putStringSet" -> { staged[args[0] as String] = args[1]; editor }
                    "remove" -> { staged.remove(args[0] as String); editor }
                    "clear" -> { staged.clear(); editor }
                    "apply" -> { store.clear(); store.putAll(staged); Unit }
                    "commit" -> { store.clear(); store.putAll(staged); true }
                    else -> editor
                }
            } as SharedPreferences.Editor
            return editor
        }
        prefsProxy = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> store[args[0] as String] as? String ?: (args[1] as? String)
                "getBoolean" -> store[args[0] as String] as? Boolean ?: (args[1] as Boolean)
                "getLong" -> store[args[0] as String] as? Long ?: (args[1] as Long)
                "getInt" -> store[args[0] as String] as? Int ?: (args[1] as Int)
                "contains" -> store.containsKey(args[0] as String)
                "edit" -> chainedEditor()
                "getAll" -> store.toMap()
                else -> null
            }
        } as SharedPreferences
        return prefsProxy
    }

    @Test
    fun mobileMigrationBackupsSalvagesQuarantinesAndRollsBack() {
        val dir = tempDir.newFolder("mobile-migration")
        val initialPls = JSONArray().apply {
            put(JSONObject().put("id", "pl_mob_1").put("name", "Running"))
            put(JSONObject().put("name", "Corrupt Missing ID"))
        }.toString()
        val initialFavs = JSONArray().apply {
            put(JSONObject().put("id", "amc:track_1").put("title", "Chokehold"))
        }.toString()
        val prefs = inMemoryPrefs(
            mapOf(
                "aura_playlists_json" to initialPls,
                "aura_favorites_json" to initialFavs,
                "aura_playlist_tracks_json" to "{}",
                "aura_followed_artists" to "[]",
            )
        )

        val res = AuraSyncStore.migrateWithPrefs(dir, prefs, "p_admin")
        assertTrue(res.migratedNow)
        assertTrue(res.backupCreated)
        assertEquals(1, res.schemaVersion)
        assertEquals(1, res.quarantinedCount)

        // Idempotent second call
        val second = AuraSyncStore.migrateWithPrefs(dir, prefs, "p_admin")
        assertFalse(second.migratedNow)

        // Valid playlist kept, corrupt element salvaged out
        val kept = JSONArray(prefs.getString("aura_playlists_json", "[]"))
        assertEquals(1, kept.length())
        assertEquals("pl_mob_1", kept.getJSONObject(0).getString("id"))

        // Rollback restores exact pre-migration state
        assertTrue(AuraSyncStore.rollbackWithPrefs(dir, prefs).isSuccess)
        assertEquals(0, AuraSyncStore.schemaVersion(dir))
        assertEquals(initialPls, prefs.getString("aura_playlists_json", ""))
        assertEquals(initialFavs, prefs.getString("aura_favorites_json", ""))
    }

    @Test
    fun mobileDeltaSyncTombstonesOfflineQueueAndCrossProfileSecurity() {
        val dir = tempDir.newFolder("mobile-delta")
        // Cross-profile & malformed rejected cleanly
        val cross = AuraSyncStore.applyDeltaResponse(
            filesDir = dir,
            activeProfileId = "p_admin",
            deviceId = "mob-1",
            rawJson = JSONObject().put("profileId", "p_other").put("events", JSONArray()).toString(),
        )
        assertTrue(cross.isFailure)
        assertTrue(cross.exceptionOrNull() is SecurityException)
        assertTrue(AuraSyncStore.applyDeltaResponse(dir, "p_admin", "mob-1", "{bad-json").isFailure)

        // Offline mutations persist across reload
        AuraSyncStore.recordLike(dir, "p_admin", "mob-1", Track(id = "amc:1", title = "T1", artist = "A1", album = ""), isLiked = false, timestampMs = 1000L)
        AuraSyncStore.recordPlaylist(dir, "p_admin", "mob-1", Playlist(id = "pl_old", name = "Old", subtitle = "", trackCount = 0), isDelete = true, timestampMs = 1001L)
        assertEquals(2, AuraSyncStore.pendingMutationCount(dir, "p_admin"))
        AuraSyncStore.resetForTest()
        assertEquals(2, AuraSyncStore.pendingMutationCount(dir, "p_admin"))
        assertTrue("amc:1" in AuraSyncStore.unlikedTrackIds(dir, "p_admin"))
        assertTrue("pl_old" in AuraSyncStore.deletedPlaylistIds(dir, "p_admin"))

        // Apply delta rev 10 & check duplicate replay skipped
        val delta = JSONObject().apply {
            put("profileId", "p_admin")
            put("latestRevision", 10L)
            put(
                "events",
                JSONArray().put(
                    JSONObject().apply {
                        put("revision", 10L)
                        put("profile_id", "p_admin")
                        put("entity_type", "playlist")
                        put("entity_id", "pl_sync_mobile")
                        put("operation", "upsert")
                        put("source_device_id", "desk-1")
                        put("timestamp_ms", 2000L)
                        put(
                            "payload_json",
                            JSONObject().apply {
                                put("title", "Mobile Synced")
                                put(
                                    "items",
                                    JSONArray().apply {
                                        put(JSONObject().put("id", "amc:b").put("title", "B").put("artist", "X").put("position", 1))
                                        put(JSONObject().put("id", "amc:a").put("title", "A").put("artist", "X").put("position", 0))
                                    },
                                )
                            }.toString(),
                        )
                    }
                ),
            )
        }.toString()
        val applied = AuraSyncStore.applyDeltaResponse(dir, "p_admin", "mob-1", delta).getOrThrow()
        assertEquals(10L, applied.newCursor)
        assertEquals(listOf("amc:a", "amc:b"), applied.updatedPlaylists.single().second.map { it.id })
        val replay = AuraSyncStore.applyDeltaResponse(dir, "p_admin", "mob-1", delta).getOrThrow()
        assertEquals(0, replay.appliedEvents)
        assertEquals(1, replay.duplicateEventsSkipped)
    }

    @Test
    fun sdkSyncBuildersEnforceHttpsAndDeterministicConflictResolution() {
        assertTrue(AuraSdkBridge.buildSyncSnapshotGetRequest("http://192.168.1.10:8989", "ac_tok", "p_admin").isFailure)
        assertTrue(AuraSdkBridge.buildSyncDeltaRequest("http://192.168.1.10:8989", "ac_tok", "p_admin").isFailure)
        assertTrue(AuraSdkBridge.buildSyncDispatchRequest("http://192.168.1.10:8989", "ac_tok", "p_admin", "d1", "sync", "like", "{}").isFailure)
        assertTrue(AuraSdkBridge.buildProfileStateRequest("http://192.168.1.10:8989", "ac_tok", "p_admin").isFailure)

        val deltaReq = AuraSdkBridge.buildSyncDeltaRequest("https://192.168.1.10:8443", "ac_tok", "p_admin", 42L, 100).getOrThrow()
        assertTrue(deltaReq.url.contains("/api/v1/sync?profile_id=p_admin&limit=100&since_revision=42"))
        assertEquals("p_admin", deltaReq.headers["X-Profile-ID"])
        assertTrue(AuraSdkBridge.resolveSyncConflict(4, 100, false, "a", 5, 50, false, "b").remoteWins)
        assertTrue(AuraSdkBridge.resolveSyncConflict(5, 100, false, "a", 5, 100, true, "a").remoteWins)
    }
}

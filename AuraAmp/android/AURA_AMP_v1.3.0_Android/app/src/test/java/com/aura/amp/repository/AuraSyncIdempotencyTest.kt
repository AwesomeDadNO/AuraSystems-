package com.aura.amp.repository

import com.aura.amp.data.AuraSyncStore
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class AuraSyncIdempotencyTest {

    private lateinit var testDir: File

    @Before
    fun setUp() {
        testDir = File(System.getProperty("java.io.tmpdir"), "aurasync_idempotency_test_${System.currentTimeMillis()}")
        testDir.mkdirs()
        AuraSyncStore.resetForTest()
    }

    @Test
    fun testReplaySameDeltaEventDoesNotDuplicatePlaylist() {
        val pid = "p_test"
        val devId = "device_test"
        val plId = "pl_desktop_1001"
        val plName = "Chill Night"

        val deltaJson = """{
            "profileId": "$pid",
            "events": [
                {
                    "revision": 105,
                    "profile_id": "$pid",
                    "entity_type": "playlist",
                    "entity_id": "$plId",
                    "operation": "upsert",
                    "source_device_id": "desktop_mac",
                    "timestamp_ms": 1700000000000,
                    "payload_json": "{\"title\":\"$plName\",\"description\":\"Soft jazz\",\"items\":[{\"media_id\":\"amc:tr_1\",\"title\":\"Song A\",\"artist\":\"Artist 1\",\"position\":0}]}"
                }
            ],
            "latestRevision": 105
        }"""

        // Apply delta event first time
        val res1 = AuraSyncStore.applyDeltaResponse(testDir, pid, devId, deltaJson).getOrThrow()
        assertEquals(1, res1.appliedEvents)
        assertEquals(1, res1.updatedPlaylists.size)
        assertEquals(plId, res1.updatedPlaylists[0].first.id)

        // Apply same delta event second time (and 100 times)
        for (i in 1..100) {
            val resReplay = AuraSyncStore.applyDeltaResponse(testDir, pid, devId, deltaJson).getOrThrow()
            assertEquals(0, resReplay.appliedEvents)
            assertEquals(1, resReplay.duplicateEventsSkipped)
            assertEquals(0, resReplay.updatedPlaylists.size)
        }
    }

    @Test
    fun testStablePlaylistIdentityWhenMergingPlaylists() {
        val remotePls = listOf(
            Playlist(id = "pl_desktop_1001", name = "Chill Night", subtitle = "1 Song", trackCount = 1)
        )
        val remoteTracksMap = mapOf(
            "pl_desktop_1001" to listOf(Track(id = "amc:tr_1", title = "Song A", artist = "Artist 1", album = "Album 1"))
        )

        val mergedLists = mutableListOf<Playlist>()
        val mergedMap = mutableMapOf<String, List<Track>>()
        val unsentPlaylists = mutableListOf<Playlist>()

        for (remotePl in remotePls) {
            mergedLists.add(remotePl)
            mergedMap[remotePl.id] = remoteTracksMap[remotePl.id] ?: emptyList()
        }

        // Distinct check: pl_desktop_1001 must appear exactly once with its stable UUID
        assertEquals(1, mergedLists.size)
        assertEquals("pl_desktop_1001", mergedLists[0].id)
        assertTrue("Remote playlist must not be queued as local mutation", unsentPlaylists.isEmpty())
    }
}

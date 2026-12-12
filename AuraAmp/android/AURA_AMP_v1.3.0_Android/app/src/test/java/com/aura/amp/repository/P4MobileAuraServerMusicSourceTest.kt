package com.aura.amp.repository

import no.aura.sdk.AuraSdkBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class P4MobileAuraServerMusicSourceTest {
    @Test
    fun libraryAndStreamingRequestBuildersEnforceHttpsAndRangeContract() {
        assertTrue(AuraSdkBridge.buildLibraryTracksRequest("http://192.168.1.10:8989", "ac_tok").isFailure)
        assertTrue(AuraSdkBridge.buildLibraryAlbumsRequest("http://192.168.1.10:8989", "ac_tok").isFailure)
        assertTrue(AuraSdkBridge.buildLibraryStreamRequest("http://192.168.1.10:8989", "ac_tok", "tr_1").isFailure)

        val tracksReq = AuraSdkBridge.buildLibraryTracksRequest(
            baseUrl = "https://192.168.1.10:8443",
            token = "ac_mob_p4",
            query = "Sleep Token",
            genre = "Metal",
            limit = 25,
            offset = 50,
        ).getOrThrow()
        assertTrue(tracksReq.url.contains("/api/library/tracks?limit=25&offset=50"))
        assertTrue(tracksReq.url.contains("q=Sleep"))
        assertTrue(tracksReq.url.contains("genre=Metal"))
        assertEquals("Bearer ac_mob_p4", tracksReq.headers["Authorization"])

        val albumsReq = AuraSdkBridge.buildLibraryAlbumsRequest(
            baseUrl = "https://192.168.1.10:8443",
            token = "ac_mob_p4",
            sort = "recent",
            limit = 50,
            offset = 0,
        ).getOrThrow()
        assertTrue(albumsReq.url.endsWith("/api/library/albums?sort=recent&limit=50&offset=0"))

        val streamReq = AuraSdkBridge.buildLibraryStreamRequest(
            baseUrl = "https://192.168.1.10:8443",
            token = "ac_mob_p4",
            trackId = "tr_99",
            rangeHeader = "bytes=0-65535",
        ).getOrThrow()
        assertTrue(streamReq.url.endsWith("/api/library/stream/tr_99"))
        assertEquals("bytes=0-65535", streamReq.headers["Range"])
    }
}

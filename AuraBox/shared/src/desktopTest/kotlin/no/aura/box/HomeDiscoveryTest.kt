package no.aura.box

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbTitle

class HomeDiscoveryTest {
    @Test fun resolvesNamesUsedInTheNorwegianWatchProviderIndex() {
        val disney = DiscoveryProvider(337, "Disney Plus", "/disney.png")
        val max = DiscoveryProvider(1899, "HBO Max", "/max.png")
        assertEquals(disney.copy(name = "Disney+"), discoveryProviderFor("Disney+", listOf(disney, max)))
        assertEquals(max.copy(name = "Max"), discoveryProviderFor("Max", listOf(disney, max)))
        assertNull(discoveryProviderFor("Netflix", listOf(disney, max)))
    }

    @Test fun interleavesMoviesAndShowsWithoutLosingUnpairedTitles() {
        fun title(type: MediaType, id: Int) =
            TmdbTitle(TitleRef(type, id), "T$id", "", null, null, null, null, 0, emptyList())
        val movie = title(MediaType.MOVIE, 1)
        val show = title(MediaType.TV, 2)
        val other = title(MediaType.MOVIE, 3)
        assertEquals(listOf(movie, show, other), weaveDiscovery(listOf(movie, other), listOf(show)))
    }
}

package no.aura.launcher

import kotlin.test.Test
import kotlin.test.assertEquals

class NavigationFocusTest {
    @Test
    fun `menu entry follows active visible page instead of jumping home`() {
        val visible = listOf(Destination.Home, Destination.Movies, Destination.Settings)

        assertEquals(Destination.Movies, menuEntryFor(Destination.Movies, visible))
        assertEquals(Destination.Home, menuEntryFor(Destination.Music, visible))
    }

    @Test
    fun `navigation restores a destination beyond the visible viewport by stable ID`() {
        val ids = listOf("Home") + (1..15).map { "plugin:$it" }

        assertEquals("plugin:15", restoreTvNavId(ids.reversed(), "plugin:15", "Home"))
    }

    @Test
    fun `removed focused destination falls back to active destination then first available`() {
        val ids = listOf("Home", "plugin:1")

        assertEquals("plugin:1", restoreTvNavId(ids, "plugin:2", "plugin:1"))
        assertEquals("Home", restoreTvNavId(ids, "plugin:2", "plugin:3"))
        assertEquals(null, restoreTvNavId(emptyList(), "plugin:2", "Home"))
    }
}

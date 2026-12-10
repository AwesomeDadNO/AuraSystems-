package no.aura.box.ui

import kotlin.test.*

class EpisodeCuesTest {
    private val defaults = SmartPlaybackSettings()

    @Test fun countdownFollowsMediaTimeAndStopsWhenPaused() {
        val cue = EpisodeCountdown()
        assertFalse(cue.update(34_999, false, true, 40_000, defaults).showNext)
        assertEquals(5_000L, cue.update(35_000, false, true, 40_000, defaults).remainingMs)
        assertEquals(2_000L, cue.update(38_000, false, false, 40_000, defaults).remainingMs)
        assertFalse(cue.update(40_000, false, false, 40_000, defaults).advance)
        assertTrue(cue.update(40_000, false, true, 40_000, defaults).advance)
        assertTrue(cue.takeNext())
        assertFalse(cue.takeNext())
    }

    @Test fun seekingPastCreditsDoesNotTriggerTheCountdown() {
        val cue = EpisodeCountdown()
        cue.update(37_000, false, true, 40_000, defaults)
        cue.seek()
        assertFalse(cue.update(41_000, false, true, 40_000, defaults).advance)
    }

    @Test fun watchCreditsCancelsAutoplayAndKeepsTheEndAction() {
        val cue = EpisodeCountdown()
        cue.update(37_000, false, true, 40_000, defaults)
        cue.watchCredits()
        assertFalse(cue.update(38_000, false, true, 40_000, defaults).showNext)
        assertEquals(EpisodeTiming(true, null, false), cue.update(90_000, true, false, 40_000, defaults))
    }

    @Test fun actualEndIsRequiredWithoutVerifiedCredits() {
        val cue = EpisodeCountdown()
        assertFalse(cue.update(99_999, false, true, null, defaults).showNext)
        assertEquals(EpisodeTiming(true, 5_000L, false), cue.update(100_000, true, false, null, defaults))
        assertEquals(EpisodeTiming(true, 1L, false), cue.update(100_000, true, false, null, defaults, 4_999))
        assertTrue(cue.update(100_000, true, false, null, defaults, 5_000).advance)
        assertEquals(EpisodeTiming(true, null, false), cue.update(100_000, true, false, null, defaults.copy(autoNext = false)))
    }

    @Test fun chaptersUseExplicitLabels() {
        assertTrue(EpisodeChapter(0L, 400L, "Previously on Example").isSkipChapter())
        assertTrue(EpisodeChapter(400L, 900L, "Opening Credits").isSkipChapter())
        assertFalse(EpisodeChapter(900L, 1_200L, "Opening the door").isSkipChapter())
    }
    @Test fun adjacentVerifiedSegmentsRemainSeparateAndInvalidOverlapsAreIgnored() {
        val recap = EpisodeChapter(0, 450, "Previously")
        val intro = EpisodeChapter(450, 800, "Opening")
        val invalid = EpisodeChapter(850, 1_001, "Intro")
        val overlap = EpisodeChapter(700, 900, "Intro")

        assertEquals(listOf(recap, intro), validatedChapters(listOf(recap, intro, intro, invalid), 1_000))
        assertEquals(listOf(recap), validatedChapters(listOf(recap, intro, overlap, invalid), 1_000))
    }

    @Test fun laterContentPreventsEarlyEpisodeTransition() {
        val credits = EpisodeChapter(80_000, 100_000, "End credits")
        val postCredits = EpisodeChapter(94_000, 100_000, "Post-credits scene")
        val standalone = listOf(credits)
        val withPostCredits = listOf(credits, postCredits)

        assertEquals(80_000L, terminalCredits(standalone, validatedChapters(standalone, 100_000), 100_000))
        assertNull(terminalCredits(withPostCredits, validatedChapters(withPostCredits, 100_000), 100_000))
    }

    @Test fun settingsAreIsolatedAndUnknownValuesUseDefaults() {
        val values = mutableMapOf("legacy.quality" to "720", "owner.seconds" to "11")
        val store = object : no.aura.box.KeyValueStore {
            override fun get(key: String) = values[key]
            override fun put(key: String, value: String?) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }

        store.put("guest.autoNext", "false")
        store.put("guest.seconds", "15")
        assertEquals(defaults, SmartPlaybackSettings.load(store, "owner."))
        assertEquals(defaults.copy(autoNext = false, seconds = 15), SmartPlaybackSettings.load(store, "guest."))
        assertEquals("720", store.get("legacy.quality"))
    }

    @Test fun jellyfinUsesVerifiedIntroAndRecapInTicks() {
        val markers = mapOf("Items" to listOf(
            mapOf("Type" to "Recap", "StartTicks" to 0L, "EndTicks" to 20_000_000L),
            mapOf("Type" to "Intro", "StartTicks" to 20_000_000L, "EndTicks" to 90_000_000L),
            mapOf("Type" to "Outro", "StartTicks" to 90_000_000L, "EndTicks" to 100_000_000L),
            mapOf("Type" to "Intro", "StartTicks" to -1L, "EndTicks" to 100_000_000L),
        ))
        assertEquals(listOf(EpisodeChapter(0, 2_000, "Recap"), EpisodeChapter(2_000, 9_000, "Intro")),
            EpisodeMarkers.jellyfin(markers))
    }

    @Test fun plexOnlyUsesCreditsMarkedFinalAndRejectsInvalidOffsets() {
        val markers = listOf(
            mapOf("type" to "intro", "startTimeOffset" to 400, "endTimeOffset" to "700"),
            mapOf("type" to "recap", "startTimeOffset" to 900, "endTimeOffset" to 700),
            mapOf("type" to "credits", "startTimeOffset" to 8_000, "endTimeOffset" to 9_000, "final" to 0),
            mapOf("type" to "credits", "startTimeOffset" to 9_000, "endTimeOffset" to 10_000, "final" to true),
        )
        val payload = mapOf("MediaContainer" to mapOf("Metadata" to listOf(mapOf("Marker" to markers))))
        assertEquals(listOf(EpisodeChapter(400, 700, "Intro"), EpisodeChapter(9_000, 10_000, "Credits")),
            EpisodeMarkers.plex(payload))
    }
}

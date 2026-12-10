package no.aura.box.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import no.aura.box.KeyValueStore
import no.aura.box.t

data class EpisodeChapter(val startMs: Long, val endMs: Long, val title: String)

private enum class CuePhase { Waiting, Visible, Finished }

internal fun EpisodeChapter.isSkipChapter(): Boolean =
    introNames.matches(title.trim().lowercase()) || recapNames.matches(title.trim().lowercase())

private val introNames = Regex("(?:intro|opening|opening credits|title sequence|åpning)(?: [0-9]+)?")
private val recapNames = Regex("recap|previously|previously on .+|oppsummering|tidligere")

internal fun nextEpisodeWindow(positionMs: Long, durationMs: Long, creditsStartMs: Long?): Boolean {
    if (durationMs <= 0) return false
    val end = creditsStartMs?.takeIf { it in 1 until durationMs } ?: durationMs
    val start = (end - 15_000L).coerceAtLeast(0L)
    return positionMs in start..minOf(durationMs, start + 30_000L)
}

@Composable
fun rememberNextEpisodeCue(
    episodeKey: Any,
    positionMs: Long,
    durationMs: Long,
    available: Boolean,
    chapters: List<EpisodeChapter> = emptyList(),
): Boolean {
    val credits = chapters.firstOrNull {
        it.title.trim().lowercase() in setOf("credits", "end credits", "closing credits", "rulletekst")
    }?.startMs
    val inWindow = available && nextEpisodeWindow(positionMs, durationMs, credits)
    var phase by remember(episodeKey) { mutableStateOf(CuePhase.Waiting) }
    LaunchedEffect(episodeKey, inWindow) {
        if (inWindow && phase == CuePhase.Waiting) phase = CuePhase.Visible
    }
    LaunchedEffect(episodeKey, phase) {
        if (phase == CuePhase.Visible) {
            delay(30_000L)
            phase = CuePhase.Finished
        }
    }
    return available && inWindow && phase == CuePhase.Visible
}

@Composable
fun EpisodeActionButtons(
    positionMs: Long,
    durationMs: Long,
    chapters: List<EpisodeChapter>,
    seek: (Long) -> Unit,
    playNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    nextModifier: Modifier = Modifier,
) {
    val skip = chapters.firstOrNull {
        it.isSkipChapter() && it.startMs >= 0 && it.endMs <= durationMs && positionMs in it.startMs until it.endMs
    }
    if (skip == null && playNext == null) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (skip != null) {
            val label = if (introNames.matches(skip.title.trim().lowercase())) "Skip intro" else "Skip recap"
            Pill(t(label)) { seek(skip.endMs) }
        }
        if (playNext != null) Pill(t("Play next episode"), Icons.Outlined.PlayArrow,
            modifier = nextModifier, playback = true, onClick = playNext)
    }
}

data class SmartPlaybackSettings(
    val autoNext: Boolean = true,
    val seconds: Int = 5,
    val showIntro: Boolean = true,
    val showRecap: Boolean = true,
    val autoIntro: Boolean = false,
    val autoRecap: Boolean = false,
) {
    companion object {
        fun load(store: KeyValueStore, prefix: String = "smartPlayback."): SmartPlaybackSettings {
            fun flag(key: String, default: Boolean) = store.get(prefix + key)?.toBooleanStrictOrNull() ?: default
            return SmartPlaybackSettings(
                flag("autoNext", true),
                store.get(prefix + "seconds")?.toIntOrNull()?.takeIf { it in listOf(5, 10, 15) } ?: 5,
                flag("showIntro", true), flag("showRecap", true),
                flag("autoIntro", false), flag("autoRecap", false),
            )
        }
    }
}

private enum class SegmentKind { Intro, Recap, Credits, PostCredits }

private val postCreditsNames = Regex("(?:post[- ]credits|mid[- ]credits|after[- ]credits)(?: scene)?")

private fun EpisodeChapter.kind(): SegmentKind? {
    val name = title.trim().lowercase()
    return when {
        introNames.matches(name) -> SegmentKind.Intro
        recapNames.matches(name) -> SegmentKind.Recap
        name in setOf("credits", "end credits", "closing credits", "rulletekst") -> SegmentKind.Credits
        postCreditsNames.matches(name) -> SegmentKind.PostCredits
        else -> null
    }
}

internal data class EpisodeTiming(val showNext: Boolean, val remainingMs: Long?, val advance: Boolean)

internal class EpisodeCountdown {
    private var armed = false
    private var cancelled = false
    private var advanced = false

    fun seek() { armed = false }
    fun watchCredits() { cancelled = true; armed = false }

    fun takeNext(): Boolean {
        if (advanced) return false
        advanced = true
        return true
    }

    fun update(position: Long, ended: Boolean, playing: Boolean, deadline: Long?, settings: SmartPlaybackSettings): EpisodeTiming {
        if (advanced) return EpisodeTiming(false, null, false)
        if (ended) return EpisodeTiming(true, null, settings.autoNext && !cancelled)
        if (deadline == null || cancelled) return EpisodeTiming(false, null, false)
        val countdown = settings.seconds * 1_000L
        val remaining = deadline - position
        if (remaining > countdown) armed = false
        if (remaining in 1..countdown && playing) armed = true
        val show = remaining in 1..countdown
        return EpisodeTiming(show, remaining.takeIf { show && settings.autoNext },
            settings.autoNext && armed && playing && remaining <= 0)
    }
}

internal fun validatedChapters(chapters: List<EpisodeChapter>, durationMs: Long): List<EpisodeChapter> {
    val bounded = chapters.distinct().filter { it.startMs >= 0 && it.endMs > it.startMs && it.endMs <= durationMs }
    return bounded.filter { chapter -> bounded.none { other ->
        other !== chapter && chapter.startMs < other.endMs && other.startMs < chapter.endMs
    } }
}

internal fun terminalCredits(chapters: List<EpisodeChapter>, valid: List<EpisodeChapter>, durationMs: Long): Long? {
    // Later labeled or unlabeled chapters can contain additional content. Only a terminal
    // credits chapter establishes a safe early transition.
    return valid.maxByOrNull { it.endMs }?.takeIf {
        it.kind() == SegmentKind.Credits && it.startMs > 0 && it.endMs == durationMs &&
            chapters.none { other -> other != it && other.startMs >= it.startMs }
    }?.startMs
}

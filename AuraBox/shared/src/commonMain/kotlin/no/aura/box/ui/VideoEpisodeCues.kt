package no.aura.box.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import no.aura.box.KeyValueStore
import no.aura.box.t

data class EpisodeChapter(val startMs: Long, val endMs: Long, val title: String)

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

@Composable
fun SmartPlaybackOptions(store: KeyValueStore, prefix: String = "smartPlayback.") {
    var value by remember(store, prefix) { mutableStateOf(SmartPlaybackSettings.load(store, prefix)) }
    fun save(key: String, setting: Any) {
        store.put(prefix + key, setting.toString())
        value = SmartPlaybackSettings.load(store, prefix)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            Triple("Auto-play next episode", "autoNext", value.autoNext),
            Triple("Show Skip Intro", "showIntro", value.showIntro),
            Triple("Show Skip Recap", "showRecap", value.showRecap),
            Triple("Automatically skip intros", "autoIntro", value.autoIntro),
            Triple("Automatically skip recaps", "autoRecap", value.autoRecap),
        ).forEach { (label, key, enabled) ->
            FilterButton(t(label), enabled) { save(key, !enabled) }
        }
        Text(t("Next episode countdown"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 15).forEach { seconds ->
                FilterButton("${seconds}s", value.seconds == seconds) { save("seconds", seconds) }
            }
        }
    }
}

internal fun EpisodeChapter.isSkipChapter(): Boolean = kind() in setOf(SegmentKind.Intro, SegmentKind.Recap)

private enum class SegmentKind { Intro, Recap, Credits, PostCredits }

private val introNames = Regex("(?:intro|opening|opening credits|title sequence|åpning)(?: [0-9]+)?")
private val recapNames = Regex("recap|previously|previously on .+|oppsummering|tidligere")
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

    fun update(position: Long, ended: Boolean, playing: Boolean, deadline: Long?, settings: SmartPlaybackSettings,
        endElapsedMs: Long = 0): EpisodeTiming {
        if (advanced) return EpisodeTiming(false, null, false)
        val countdown = settings.seconds * 1_000L
        if (ended) {
            if (!settings.autoNext || cancelled) return EpisodeTiming(true, null, false)
            val remaining = (countdown - endElapsedMs).coerceAtLeast(0)
            return EpisodeTiming(true, remaining, remaining == 0L)
        }
        if (deadline == null || cancelled) return EpisodeTiming(false, null, false)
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

@Composable
fun SmartEpisodeActions(
    session: Any,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    ended: Boolean,
    chapters: List<EpisodeChapter>,
    settings: SmartPlaybackSettings,
    seek: (Long) -> Unit,
    playNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    nextModifier: Modifier = Modifier,
    seekRevision: Int = 0,
    preferredFocus: androidx.compose.ui.focus.FocusRequester? = null,
    onDismissFocus: () -> Unit = {},
) {
    val valid = remember(chapters, durationMs) { validatedChapters(chapters, durationMs) }
    val deadline = remember(chapters, valid, durationMs) { terminalCredits(chapters, valid, durationMs) }
    val countdown = remember(session) { EpisodeCountdown() }
    val latestPlayNext by rememberUpdatedState(playNext)
    var dismissed by remember(session) { mutableStateOf(false) }
    var claimed by remember(session) { mutableStateOf(false) }
    var timing by remember(session) { mutableStateOf(EpisodeTiming(false, null, false)) }
    fun advance() {
        val next = latestPlayNext ?: return
        if (countdown.takeNext()) {
            claimed = true
            next()
        }
    }
    var endElapsedMs by remember(session, ended) { mutableLongStateOf(0L) }
    LaunchedEffect(session, ended, settings.autoNext, settings.seconds, dismissed, playNext != null) {
        if (ended && settings.autoNext && !dismissed && playNext != null) {
            val start = TimeSource.Monotonic.markNow()
            val limit = settings.seconds * 1_000L
            do {
                endElapsedMs = start.elapsedNow().inWholeMilliseconds
                if (endElapsedMs < limit) delay(100)
            } while (endElapsedMs < limit)
        }
    }
    LaunchedEffect(session, seekRevision) { countdown.seek() }
    LaunchedEffect(session, positionMs, ended, playing, deadline, settings, seekRevision, playNext != null, endElapsedMs) {
        if (playNext != null) {
            timing = countdown.update(positionMs, ended, playing, deadline, settings, endElapsedMs)
            if (timing.advance) advance()
        }
    }

    val skip = valid.firstOrNull { it.isSkipChapter() && positionMs in it.startMs until it.endMs }
    val intro = skip?.kind() == SegmentKind.Intro
    val automatic = if (intro) settings.autoIntro else settings.autoRecap
    var lastSkip by remember(session, skip) { mutableStateOf<EpisodeChapter?>(null) }
    fun skipChapter(chapter: EpisodeChapter) {
        if (lastSkip != chapter) { lastSkip = chapter; seek(chapter.endMs) }
    }
    LaunchedEffect(session, skip, playing, automatic) {
        if (skip != null && playing && automatic) skipChapter(skip)
    }
    val showNext = playNext != null && !claimed && timing.showNext && (!dismissed || ended)
    val restoreFocus by rememberUpdatedState(onDismissFocus)
    if (showNext && preferredFocus != null) {
        LaunchedEffect(preferredFocus) {
            withFrameNanos { }
            preferredFocus.requestFocus()
        }
        DisposableEffect(preferredFocus) { onDispose { restoreFocus() } }
    }
    if (skip == null && !showNext) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (skip != null && (if (intro) settings.showIntro else settings.showRecap)) {
            Pill(t(if (intro) "Skip intro" else "Skip recap"), Icons.Outlined.SkipNext) { skipChapter(skip) }
        }
        if (showNext) {
            if (!ended) Pill(t("Watch Credits")) { countdown.watchCredits(); dismissed = true }
            val remaining = timing.remainingMs
            val label = t("Next Episode") + if (remaining == null) "" else " · ${(remaining + 999) / 1_000}"
            val progress = if (remaining == null) 1f else (1f - remaining.toFloat() / (settings.seconds * 1_000)).coerceIn(0f, 1f)
            val fill by androidx.compose.animation.core.animateFloatAsState(
                progress, androidx.compose.animation.core.tween(240), label = "Episode countdown"
            )
            Pill(label, Icons.Outlined.PlayArrow, modifier = nextModifier,
                playback = true, countdownFill = fill, onClick = ::advance)
        }
    }
}

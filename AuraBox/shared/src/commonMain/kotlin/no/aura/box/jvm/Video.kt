package no.aura.box.jvm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import no.aura.box.t
import no.aura.os.v2.ultramax.UltraStream

/** The user's video quality ceiling (as AuraOS v2's PlaybackQuality). */
enum class PlaybackQuality(val en: String, val height: Int) {
    HIGHEST("Highest available", 2160), FULL_HD("Up to 1080p", 1080), HD("Up to 720p", 720), SD("Up to 480p", 480);
    val label get() = t(en)
}

/**
 * The best source for [height] (AuraOS v2's preferredSource): the highest known quality at or below the ceiling, else the
 * lowest known quality, else the first. Unknown qualities never block playback.
 */
internal fun preferredSource(heights: List<Int>, height: Int): Int {
    val known = heights.indices.filter { heights[it] > 0 }
    return known.filter { heights[it] <= height }.maxByOrNull { heights[it] } ?: known.minByOrNull { heights[it] } ?: 0
}

/** All sources in the order they are tried: the preferred one, then the others nearest to the ceiling. */
internal fun preferenceOrder(streams: List<UltraStream>, height: Int): List<UltraStream> {
    if (streams.isEmpty()) return streams
    val heights = streams.map { it.quality.height }
    val first = preferredSource(heights, height)
    val rest = streams.indices.filter { it != first }.sortedWith(
        compareBy<Int> { if (heights[it] in 1..height) 0 else if (heights[it] > height) 1 else 2 }
            .thenByDescending { if (heights[it] <= height) heights[it] else -heights[it] })
    return (listOf(first) + rest).map { streams[it] }
}

/** One playable source. The URL is resolved only when the source is played; it is never shown or logged. */
class ResolvedVideoSource(val url: String, val chapters: List<no.aura.box.ui.EpisodeChapter> = emptyList())

class VideoSource private constructor(
    val label: String, val detail: String, val quality: String,
    private val resolved: suspend () -> ResolvedVideoSource?,
    @Suppress("UNUSED_PARAMETER") wrapped: Unit,
) {
    constructor(label: String, detail: String, quality: String, resolve: suspend () -> String?) :
        this(label, detail, quality, { resolve()?.let { ResolvedVideoSource(it) } }, Unit)

    suspend fun resolve(): String? = resolved()?.url
    suspend fun playback(): ResolvedVideoSource? = resolved()

    companion object {
        internal fun withChapters(label: String, detail: String, quality: String, resolve: suspend () -> ResolvedVideoSource?) =
            VideoSource(label, detail, quality, resolve, Unit)
    }
}

/** What the player plays: the sources in order (the first is the automatic choice). The player moves on when one fails. */
class VideoSession(
    val title: String,
    sources: List<VideoSource>,
    val subtitle: String? = null,
    val artwork: String? = null,
    val audioLanguage: String? = null,
    val subtitleLanguage: String? = null,
    val nextEpisode: (suspend () -> Unit)? = null,
    val certification: String? = null,
    val certificationDescriptors: List<String> = emptyList(),
    val playbackMedium: no.aura.box.PlaybackMedium? = null,
    val startPositionMs: Long = 0,
    val startFraction: Float = 0f,
    val savePosition: ((Long, Long) -> Unit)? = null,
    val playbackEnded: ((Long, Long) -> Unit)? = null,
    fallback: (suspend () -> List<VideoSource>)? = null,
    additionalFallback: (suspend () -> List<VideoSource>)? = null,
    val smartPlayback: no.aura.box.ui.SmartPlaybackSettings = no.aura.box.ui.SmartPlaybackSettings(),
) {
    var sources by mutableStateOf(sources)
        private set
    private var fallbackLoaders by mutableStateOf(listOfNotNull(fallback, additionalFallback))
    private val fallbackLock = Mutex()

    fun canTry(index: Int): Boolean = index in sources.indices || (index == sources.size && fallbackLoaders.isNotEmpty())

    suspend fun sourceAt(index: Int): VideoSource? {
        if (index == sources.size && fallbackLoaders.isNotEmpty()) fallbackLock.withLock {
            while (index == sources.size && fallbackLoaders.isNotEmpty()) {
                val loaded = fallbackLoaders.first().invoke()
                sources = sources + loaded
                fallbackLoaders = fallbackLoaders.drop(1)
            }
        }
        return sources.getOrNull(index)
    }
}

/** Match a language code or a native/English label reported by a media engine. */
fun preferredVideoTrack(tracks: List<Pair<Int, String>>, language: String?): Int? {
    val aliases = when (language) {
        "nb" -> setOf("nb", "no", "nor", "nob", "nno", "norwegian", "norsk", "bokmål", "nynorsk")
        "en" -> setOf("en", "eng", "english", "engelsk")
        "sv" -> setOf("sv", "swe", "swedish", "svenska", "svensk")
        "da" -> setOf("da", "dan", "danish", "dansk")
        else -> return null
    }
    return tracks.firstOrNull { (id, label) -> id >= 0 &&
        label.lowercase().split(Regex("""[^\p{L}]+""")).any { it in aliases } }?.first
}

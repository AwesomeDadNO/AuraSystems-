package no.aura.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.tv.TvContract.WatchNextPrograms as WatchNext
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import no.aura.box.t
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle
import no.aura.os.v2.tmdb.TitleRef
import org.json.JSONObject

internal data class ResumeItem(
    val id: String, val title: String, val artwork: String?, val source: String, val updatedAt: Long,
    val ref: TitleRef? = null, val season: Int? = null, val episode: Int? = null,
    val position: Long = 0, val progress: Float = 0f, val external: Intent? = null,
) {
    val episodeKey get() = ref?.let { resumeKey(it, season, episode) }
    val subtitle get() = listOfNotNull(source, episode?.let { "S$season E$it" }).joinToString(" · ")
}

internal fun resumeKey(ref: TitleRef, season: Int?, episode: Int?) =
    if (episode == null) ref.key else "${ref.key}:$season:$episode"

internal const val ContinueHistoryLimit = 50
internal const val ContinueSidebarLimit = 15

internal fun selectHomeContinue(
    items: List<ResumeItem>,
    watched: Set<String>,
    limit: Int = ContinueHistoryLimit,
): List<ResumeItem> = items
    .filterNot { it.episodeKey in watched }
    .sortedByDescending { it.updatedAt }
    .distinctBy(::resumeIdentity)
    .take(limit.coerceAtLeast(0))

internal fun selectMediaContinue(
    items: List<ResumeItem>,
    type: no.aura.os.v2.tmdb.MediaType,
    limit: Int = 15,
): List<ResumeItem> = items
    .filter { it.ref?.type == type }
    .sortedByDescending { it.updatedAt }
    .distinctBy(::resumeIdentity)
    .take(limit.coerceAtLeast(0))

private fun resumeIdentity(item: ResumeItem): String {
    val normalizedTitle = item.title.trim().lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    return listOf(normalizedTitle, item.season ?: 0, item.episode ?: 0).joinToString(":")
        .takeIf { normalizedTitle.isNotBlank() } ?: (item.episodeKey ?: item.id)
}

internal class ViewingHistory(context: Context, profiles: Profiles) {
    private val prefs = context.getSharedPreferences(profiles.preferencesName("aura_viewing"), 0)
    private val watchedPrefs = context.getSharedPreferences(profiles.preferencesName("aura_watched"), 0)
    var watched by mutableStateOf(watchedPrefs.getStringSet("seen", emptySet()).orEmpty().toSet())
        private set
    var items by mutableStateOf(load())
        private set

    private fun load(): List<ResumeItem> = prefs.all.mapNotNull { (id, value) ->
        val data = runCatching { JSONObject(value as String) }.getOrNull() ?: return@mapNotNull null
        val ref = TitleRef.parse(data.optString("ref")) ?: return@mapNotNull null
        ResumeItem(id, data.optString("title"), data.optString("art").takeIf { it.isNotBlank() }, "AuraOS",
            data.optLong("updated"), ref, data.optInt("season").takeIf { it > 0 }, data.optInt("episode").takeIf { it > 0 },
            data.optLong("position"), data.optDouble("progress", 0.0).toFloat())
    }.sortedByDescending { it.updatedAt }.take(ContinueHistoryLimit)

    fun mark(key: String, seen: Boolean) = mark(listOf(key), seen)

    fun mark(keys: Collection<String>, seen: Boolean) {
        val changed = keys.toSet()
        watched = if (seen) watched + changed else watched - changed
        watchedPrefs.edit().putStringSet("seen", watched).apply()
        if (seen) {
            val edit = prefs.edit()
            changed.forEach { edit.remove(it) }
            edit.apply()
            items = items.filterNot { it.id in changed }
        }
    }

    private fun remove(key: String) {
        prefs.edit().remove(key).apply()
        items = items.filterNot { it.id == key }
    }

    fun save(selection: PlaySelection, position: Long, duration: Long, complete: Boolean = false) {
        val key = resumeKey(selection.ref, selection.season, selection.episode)
        if (complete || (duration > 0 && position.toDouble() / duration >= .95)) {
            mark(key, true)
            return
        }
        if (position < 5_000 || duration <= 0 || key in watched) return
        val updated = System.currentTimeMillis()
        val progress = (position.toDouble() / duration).toFloat().coerceIn(0f, 1f)
        prefs.edit().putString(key, JSONObject().put("ref", selection.ref.key).put("title", selection.title)
            .put("art", selection.artwork.orEmpty()).put("updated", updated).put("season", selection.season ?: 0)
            .put("episode", selection.episode ?: 0).put("position", position).put("progress", progress.toDouble()).toString())
            .apply()
        val row = ResumeItem(key, selection.title, selection.artwork, "AuraOS", updated, selection.ref,
            selection.season, selection.episode, position, progress)
        val next = listOf(row) + items.filterNot { it.id == key }
        next.drop(ContinueHistoryLimit).forEach { prefs.edit().remove(it.id).apply() }
        items = next.take(ContinueHistoryLimit)
    }
}

internal val LocalViewingHistory = staticCompositionLocalOf<ViewingHistory?> { null }

internal data class TvHistory(val items: List<ResumeItem> = emptyList(), val blocked: Boolean = false)
internal const val TvListingsPermission = "android.permission.READ_TV_LISTINGS"

internal fun hasTvListingsPermission(context: Context): Boolean =
    context.checkSelfPermission(TvListingsPermission) == PackageManager.PERMISSION_GRANTED

internal suspend fun readSystemHistory(context: Context): TvHistory = withContext(Dispatchers.IO) {
    try {
        val fields = arrayOf("_id", "package_name", "title", "intent_uri", "last_playback_position_millis",
            "duration_millis", "watch_next_type", "browsable", "poster_art_uri", "thumbnail_art_uri",
            "last_engagement_time_utc_millis")
        val items = context.contentResolver.query(WatchNext.CONTENT_URI, fields, null, null,
            "last_engagement_time_utc_millis DESC")?.use { cursor ->
            buildList {
                var examined = 0
                while (size < ContinueHistoryLimit && examined++ < 300 && cursor.moveToNext()) {
                    if (cursor.getInt(6) != WatchNext.WATCH_NEXT_TYPE_CONTINUE || cursor.getInt(7) != 1) continue
                    val pkg = cursor.getString(1) ?: continue
                    if (pkg == context.packageName) continue
                    val title = cursor.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                    val intent = systemResumeIntent(context, pkg, cursor.getString(3)) ?: continue
                    val position = cursor.getLong(4)
                    val duration = cursor.getLong(5)
                    if (position < 0 || (duration > 0 && position >= duration)) continue
                    val artwork = listOf(cursor.getString(9), cursor.getString(8)).firstOrNull { value ->
                        value != null && Uri.parse(value).scheme in setOf("https", "content", "android.resource")
                    }
                    add(ResumeItem("android:$pkg:${cursor.getLong(0)}", title, artwork, "Google TV", cursor.getLong(10),
                        position = position, progress = if (duration > 0) position.toFloat() / duration else 0f, external = intent))
                }
            }
        }.orEmpty()
        TvHistory(items)
    } catch (_: SecurityException) {
        TvHistory(blocked = true)
    } catch (_: IllegalArgumentException) {
        TvHistory(blocked = true)
    }
}

private fun systemResumeIntent(context: Context, pkg: String, raw: String?): Intent? {
    if (raw.isNullOrBlank() || raw.length > 2048) return null
    val input = runCatching { Intent.parseUri(raw, Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return null
    if (input.component?.packageName?.let { it != pkg } == true || input.`package`?.let { it != pkg } == true) return null
    val uri = input.data ?: return null
    if (uri.scheme in setOf(null, "file", "content", "javascript", "intent", "data")) return null
    val safe = Intent(Intent.ACTION_VIEW, uri).setPackage(pkg)
    return safe.takeIf { context.packageManager.queryIntentActivities(it, PackageManager.MATCH_DEFAULT_ONLY)
        .any { activity -> activity.activityInfo?.packageName == pkg } }
}

internal suspend fun resumeTitle(item: ResumeItem): TmdbTitle? {
    val ref = item.ref ?: return null
    val data = (Catalog.details(ref) as? TmdbResult.Ok)?.value
    return TmdbTitle(ref, data?.title ?: item.title, data?.overview.orEmpty(), data?.posterPath,
        data?.backdropPath, data?.date, data?.voteAverage, data?.voteCount ?: 0, emptyList())
}

@Composable
internal fun ContinueRow(
    items: List<ResumeItem>, menu: FocusRequester, onFocused: (FocusRequester) -> Unit, onOpen: (ResumeItem) -> Unit,
    landscape: Boolean = false,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cardWidth = (maxWidth - 40.dp) / 4.5f
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(t("Continue watching"), fontSize = 21.sp, fontWeight = FontWeight.Bold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(items.take(ContinueHistoryLimit), key = { _, item -> item.id }) { index, item ->
                    val edge = if (landscape) Modifier.focusProperties { left = if (index == 0) FocusRequester.Cancel else FocusRequester.Default }
                        else if (index == 0) Modifier.focusProperties { left = menu } else Modifier
                    val card = if (landscape) edge.width(cardWidth).aspectRatio(16f / 9f) else edge.size(TvPosterWidth, TvPosterHeight)
                    ResumeCard(item, card, portrait = !landscape, onFocused, onOpen)
                }
            }
        }
    }
}

@Composable
private fun ResumeCard(
    item: ResumeItem, modifier: Modifier, portrait: Boolean,
    onFocused: (FocusRequester) -> Unit, onOpen: (ResumeItem) -> Unit,
) {
    val target = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var artwork by remember(item.id, item.artwork) { mutableStateOf(item.artwork) }
    var runtime by remember(item.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(item.id, item.ref, item.season, item.episode, portrait) {
        val ref = item.ref ?: return@LaunchedEffect
        val detail = (Catalog.details(ref) as? TmdbResult.Ok)?.value ?: return@LaunchedEffect
        runtime = detail.runtimeMinutes
        if (portrait) {
            artwork = TmdbImages.url("w342", detail.posterPath) ?: item.artwork
            return@LaunchedEffect
        }
        val season = item.season
        val still = if (season != null && item.episode != null)
            (Catalog.episodes(ref, season) as? TmdbResult.Ok)?.value?.firstOrNull { it.number == item.episode }?.stillPath
        else null
        artwork = TmdbImages.url(TmdbImages.STILL, still) ?: TmdbImages.url(TmdbImages.CARD_BACKDROP, detail.backdropPath) ?: item.artwork
    }
    val meta = if (item.season != null && item.episode != null) "S${item.season}.E${item.episode}"
        else runtime?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}min" else "${it}min" }
    val shape = RoundedCornerShape(if (portrait) 17.dp else 21.dp)
    Box(modifier.clip(shape).background(SurfaceColor)
        .border(2.dp, if (focused) Orange else Color.Transparent, shape)
        .focusRequester(target)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused(target) }
        .clickable { onOpen(item) }) {
        AsyncImage(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .5f), .42f to Color.Transparent, 1f to Color.Black.copy(alpha = .42f))))
        Text(item.title, Modifier.align(Alignment.TopStart).padding(horizontal = 11.dp, vertical = 9.dp),
            color = Color(0xFFF9F8FF), fontSize = 13.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.align(Alignment.BottomStart).padding(8.dp).size(28.dp)
            .clip(CircleShape).background(Color.Black.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.PlayArrow, null, Modifier.size(15.dp), tint = Color(0xFFF9F8FF))
        }
        val percentage = item.progress.takeIf { it.isFinite() && it > 0f }
            ?.let { "${kotlin.math.round(it.coerceIn(0f, 1f) * 100).toInt()}%" }
        if (meta != null || percentage != null) {
            Row(Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = .40f)),
                verticalAlignment = Alignment.CenterVertically) {
                meta?.let { Text(it, Modifier.background(Color.White.copy(alpha = .24f)).padding(horizontal = 8.dp, vertical = 4.dp),
                    color = Color(0xFFF9F8FF), fontSize = 10.sp, maxLines = 1) }
                percentage?.let { Text(it, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    color = Color(0xFFF9F8FF), fontSize = 10.sp, maxLines = 1) }
            }
        }
    }
}

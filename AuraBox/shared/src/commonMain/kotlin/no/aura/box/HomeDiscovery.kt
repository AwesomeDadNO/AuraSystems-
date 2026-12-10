package no.aura.box

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import no.aura.os.v2.tmdb.*

data class DiscoveryProvider(val id: Int, val name: String, val logo: String?)
data class DiscoveryCollection(val name: String, val items: List<TmdbTitle>)
data class DiscoveryShelf(
    val key: String,
    val label: String,
    val items: List<TmdbTitle>,
    val provider: DiscoveryProvider? = null,
    val ranked: Boolean = false,
    val landscape: Boolean = false,
)

data class HomeDiscovery(val shelves: List<DiscoveryShelf> = emptyList(), val collections: List<DiscoveryCollection> = emptyList())

private suspend fun discoveryTitles(requests: Semaphore, filters: (MediaType) -> Map<String, String>): List<TmdbTitle> = coroutineScope {
    MediaType.entries.map { type -> async { requests.withPermit { Catalog.discovery(type, filters(type)) } } }
        .flatMap { it.await() }.distinctBy { it.ref }
}

private suspend fun loadDiscovery(): HomeDiscovery = coroutineScope {
    val recent = LocalDate.parse(today())
    val start = (recent - DatePeriod(days = 120)).toString()
    val through = recent.toString()
    val requests = Semaphore(4)
    val providers = async {
        val available = Catalog.discoveryProviders("NO")
        listOf("Netflix", "Disney+", "Max").map { name ->
            async {
                val provider = discoveryProviderFor(name, available) ?: return@async null
                val items = discoveryTitles(requests) { type ->
                    val date = if (type == MediaType.MOVIE) "primary_release_date" else "first_air_date"
                    mapOf("watch_region" to "NO", "with_watch_providers" to provider.id.toString(),
                        "with_watch_monetization_types" to "flatrate", "sort_by" to "$date.desc",
                        "$date.gte" to start, "$date.lte" to through)
                }.filter { it.date?.let { date -> date in start..through } == true }
                    .sortedByDescending { it.date }.take(14)
                DiscoveryShelf("provider-${provider.id}", t("New on %s", provider.name), items, provider)
            }
        }.mapNotNull { it.await() }
    }
    val ranked = async { requests.withPermit { Catalog.weeklyDiscovery() } }
    val acclaimed = async {
        discoveryTitles(requests) { mapOf("vote_average.gte" to "8", "vote_count.gte" to "300", "sort_by" to "vote_average.desc") }
            .filter { (it.voteAverage ?: 0.0) >= 8.0 && it.voteCount >= 300 }
            .sortedWith(compareByDescending<TmdbTitle> { it.voteAverage }.thenByDescending { it.voteCount }).take(14)
    }
    val music = async {
        requests.withPermit { Catalog.discovery(MediaType.MOVIE, mapOf("with_genres" to "99,10402", "sort_by" to "popularity.desc")) }.take(14)
    }
    val collections = async {
        val companies = listOf("Marvel" to "420", "DC" to "9993|128064", "Pixar" to "3")
        val studioRows = companies.map { (name, ids) ->
            async { DiscoveryCollection(name, requests.withPermit {
                Catalog.discovery(MediaType.MOVIE, mapOf("with_companies" to ids, "sort_by" to "popularity.desc"))
            }.take(14)) }
        }
        val starWars = async { DiscoveryCollection("Star Wars", requests.withPermit { Catalog.movieCollection(10) }.take(14)) }
        (studioRows.map { it.await() } + starWars.await()).filter { it.items.isNotEmpty() }
    }

    HomeDiscovery((providers.await() + listOf(
        DiscoveryShelf("weekly-top", t("Top 10 this week"), ranked.await().take(10), ranked = true),
        DiscoveryShelf("acclaimed", t("Highly rated (8.0+)"), acclaimed.await()),
        DiscoveryShelf("music", t("Music documentaries and concerts"), music.await(), landscape = true),
    )).filter { it.items.isNotEmpty() }, collections.await())
}

internal fun discoveryProviderFor(name: String, providers: List<DiscoveryProvider>): DiscoveryProvider? {
    val alias = when (name) {
        "Disney+" -> "Disney Plus"
        "Max" -> "HBO Max"
        else -> null
    }
    val provider = providers.firstOrNull { it.name.equals(name, ignoreCase = true) }
        ?: providers.firstOrNull { it.name.equals(alias, ignoreCase = true) }
    return provider?.copy(name = name)
}

internal fun discoveryHistory(store: KeyValueStore): List<String> =
    (runCatching { Json.parse(store.get("video-resume").orEmpty()) }.getOrNull() as? List<*>)
        .orEmpty().mapNotNull { (it as? Map<*, *>)?.get("ref") as? String }

private suspend fun personalDiscovery(liked: List<TitleRef>, history: List<TitleRef>): List<DiscoveryShelf> = coroutineScope {
    val seeds = (liked.take(3) + history.take(2)).distinct().take(5)
    val details = seeds.map { ref -> async { (Catalog.details(ref) as? TmdbResult.Ok)?.value } }.mapNotNull { it.await() }
    val likedSet = liked.toSet()
    val seen = (liked + history).toSet()
    val fromLikes = details.filter { it.ref in likedSet }
    fun related(detail: TmdbDetails) = (detail.recommendations + detail.similar).filter { it.ref !in seen }.distinctBy { it.ref }
    val mixed = fromLikes.flatMap(::related).distinctBy { it.ref }.let { all ->
        weaveDiscovery(all.filter { it.ref.type == MediaType.MOVIE }, all.filter { it.ref.type == MediaType.TV }).take(14)
    }
    val becauseLiked = fromLikes.firstOrNull { related(it).isNotEmpty() }
    val becauseWatched = details.firstOrNull { it.ref !in likedSet && related(it).isNotEmpty() }
    listOfNotNull(
        becauseLiked?.let { DiscoveryShelf("because-liked", t("Because you liked %s", it.title), related(it).take(14)) },
        DiscoveryShelf("from-likes", t("Based on what you liked"), mixed).takeIf { mixed.isNotEmpty() },
        becauseWatched?.let { DiscoveryShelf("because-watched", t("Because you watched %s", it.title), related(it).take(14)) },
    )
}

internal fun weaveDiscovery(movies: List<TmdbTitle>, shows: List<TmdbTitle>): List<TmdbTitle> = buildList {
    for (index in 0 until maxOf(movies.size, shows.size)) {
        movies.getOrNull(index)?.let(::add)
        shows.getOrNull(index)?.let(::add)
    }
}

@Composable
fun rememberHomeDiscovery(enabled: Boolean, liked: Set<String>, history: List<String>): HomeDiscovery {
    val language = I18n.language
    val general = produceState(HomeDiscovery(), enabled, language) {
        value = if (enabled) loadDiscovery() else HomeDiscovery()
    }
    val likedRefs = liked.mapNotNull(TitleRef::parse).reversed()
    val historyRefs = history.mapNotNull(TitleRef::parse).distinct()
    val personal = produceState(emptyList<DiscoveryShelf>(), enabled, likedRefs, historyRefs, language) {
        value = emptyList()
        if (enabled) value = personalDiscovery(likedRefs, historyRefs)
    }
    return if (enabled) general.value.copy(shelves = general.value.shelves + personal.value) else HomeDiscovery()
}

fun pluginCollectionPage(name: String, pages: List<AuraPluginPage>): AuraPluginPage? =
    pages.firstOrNull { it.title.equals(name, ignoreCase = true) ||
        name == "Pixar" && it.title.equals("Pixar Magic", ignoreCase = true) }

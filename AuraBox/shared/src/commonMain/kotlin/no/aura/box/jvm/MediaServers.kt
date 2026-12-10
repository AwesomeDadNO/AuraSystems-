package no.aura.box.jvm

import no.aura.compat.synchronized

import no.aura.compat.System

import androidx.compose.runtime.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.box.Catalog
import no.aura.os.v2.mediaserver.*
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle
import no.aura.compat.UUID

internal data class ServerMatch(val account: ServerAccount, val entry: MediaEntry)

/** Desktop: server sign-ins in the encrypted-at-rest vault, same codec as the TV's KeystoreMediaAccountStore. */
class VaultMediaAccountStore(private val vault: no.aura.connect.storage.SecureStorage) : MediaAccountStore {
    override fun has(profileId: String) = vault.get("profile:$profileId") != null
    override fun load(profileId: String) = AccountCodec.decode(vault.get("profile:$profileId"))
    override fun save(profileId: String, accounts: List<ServerAccount>): Boolean = runCatching {
        if (accounts.isEmpty()) vault.remove("profile:$profileId") else vault.put("profile:$profileId", AccountCodec.encode(accounts)); true
    }.getOrDefault(false)
    override fun clear(profileId: String) = vault.remove("profile:$profileId")
}

/**
 * Plex, Jellyfin and Emby: the TV app's MediaServers with the same service, search, matching and playback rules.
 * Playback goes through [StreamProxy], so the server token stays in request headers and never reaches the player.
 */
internal class MediaServers(env: JvmEnv) {
    private val prefs = env.prefs("aura_server_device")
    private val identity = ClientIdentity(prefs.getString("device") ?: UUID.randomUUID().toString().also { prefs.putString("device", it) }, "1.0", env.deviceName, "AuraBox")
    val service = MediaServerService(env.mediaAccounts, UrlConnectionMediaHttp(), identity)
    val proxy = StreamProxy()
    var accounts by mutableStateOf<List<ServerAccount>>(emptyList())
        private set
    var libraries by mutableStateOf<Map<ServerAccount, List<MediaLibrary>>>(emptyMap())
        private set
    var ready by mutableStateOf(false)
        private set
    private val searchSlots = Semaphore(3)
    private val cache = HashMap<String, Pair<Long, List<ServerMatch>>>()

    suspend fun refresh() {
        accounts = service.accounts(ServerProfile)
        synchronized(cache) { cache.clear() }
        val found = linkedMapOf<ServerAccount, List<MediaLibrary>>()
        for (account in accounts) {
            (service.libraryPlayback.libraries(ServerProfile, account) as? MediaResult.Ok)?.value?.let { found[account] = it }
        }
        libraries = found
        ready = true
    }

    val hasVideo get() = libraries.values.flatten().any { it.type == LibraryType.MOVIES || it.type == LibraryType.SHOWS }

    suspend fun add(account: ServerAccount): Boolean = service.add(ServerProfile, account).also { if (it) refresh() }
    suspend fun remove(account: ServerAccount): Boolean = service.remove(ServerProfile, account).also { if (it) refresh() }

    suspend fun signIn(kind: ServerKind, address: ServerAddress, lan: Boolean, user: String, password: String): MediaResult<ServerAccount> {
        val client = if (kind == ServerKind.EMBY) service.emby else service.jellyfin
        val info = when (val result = client.publicInfo(address)) {
            is MediaResult.Failure -> return result
            is MediaResult.Ok -> result.value
        }
        return client.signIn(address, lan, info, user, password)
    }

    suspend fun items(account: ServerAccount, library: MediaLibrary, start: Int = 0, limit: Int = 60): MediaPage? =
        (service.libraryPlayback.items(ServerProfile, account, library, start, limit) as? MediaResult.Ok)?.value

    suspend fun episodes(account: ServerAccount, series: MediaEntry, season: Int? = null): List<MediaEntry> =
        (service.libraryPlayback.episodes(ServerProfile, account, series, 0, season) as? MediaResult.Ok)?.value?.items.orEmpty()

    /** The same title on a connected server (TMDB id first, else a unique title+year match). */
    suspend fun matches(ref: TitleRef, title: String, year: String?): List<ServerMatch> {
        if (accounts.isEmpty() || !hasVideo) return emptyList()
        val key = ref.key
        synchronized(cache) { cache[key] }?.takeIf { System.currentTimeMillis() - it.first < 300_000 }?.let { return it.second }
        return searchSlots.withPermit {
            val expected = if (ref.type == MediaType.MOVIE) EntryType.MOVIE else EntryType.SERIES
            val hits = service.search(ServerProfile, title).filter { (_, entry) -> entry.type == expected }
                .groupBy { it.first.key }.values.mapNotNull { group ->
                    val exact = group.firstOrNull { (_, entry) -> entry.tmdbId == ref.id }
                    val unique = group.filter { (_, entry) ->
                        entry.tmdbId == null && entry.title.equals(title, ignoreCase = true) && entry.year != null && entry.year.toString() == year
                    }.distinctBy { it.second.id }.singleOrNull()
                    (exact ?: unique)?.let { ServerMatch(it.first, it.second) }
                }.sortedBy { when (it.account.kind) { ServerKind.PLEX -> 0; ServerKind.JELLYFIN -> 1; ServerKind.EMBY -> 2 } }
            synchronized(cache) { cache[key] = System.currentTimeMillis() to hits }
            hits
        }
    }

    /** A player-ready local URL for a server item (movie, episode or track). */
    suspend fun open(account: ServerAccount, entry: MediaEntry): String? = openSource(account, entry)?.url

    private suspend fun openSource(account: ServerAccount, entry: MediaEntry): ResolvedVideoSource? {
        val handle = (service.libraryPlayback.playback(ServerProfile, account, entry) as? MediaResult.Ok)?.value ?: return null
        val headers = (service.libraryPlayback.streamHeaders(ServerProfile, account, handle) as? MediaResult.Ok)?.value ?: return null
        return ResolvedVideoSource(proxy.serve(handle.url, headers), handle.chapters)
    }

    suspend fun playableMatch(match: ServerMatch, season: Int?, episode: Int?): Boolean {
        if (match.entry.type != EntryType.SERIES) return true
        if (season == null || episode == null) return false
        return episodes(match.account, match.entry, season).any { it.seasonNumber == season && it.episodeNumber == episode }
    }

    suspend fun openMatch(matches: List<ServerMatch>, season: Int?, episode: Int?): ResolvedVideoSource? {
        for (match in matches) {
            val entry = if (match.entry.type == EntryType.SERIES) {
                val sn = season ?: continue; val en = episode ?: continue
                episodes(match.account, match.entry, sn).firstOrNull { it.seasonNumber == sn && it.episodeNumber == en } ?: continue
            } else match.entry
            openSource(match.account, entry)?.let { return it }
        }
        return null
    }

    suspend fun musicArtists(account: ServerAccount, library: MediaLibrary, start: Int = 0): MediaPage? =
        (service.libraryPlayback.musicArtists(ServerProfile, account, library, start) as? MediaResult.Ok)?.value

    suspend fun musicChildren(account: ServerAccount, parent: MediaEntry): List<MediaEntry> =
        (service.libraryPlayback.musicChildren(ServerProfile, account, parent) as? MediaResult.Ok)?.value?.items.orEmpty()

    private val artworkCache = HashMap<String, String>()
    /** A loopback URL for an item's artwork (the token goes in the relay's headers), cached per item. */
    suspend fun artwork(account: ServerAccount, entry: MediaEntry): String? {
        if (entry.imagePath == null) return null
        val key = account.key + "|" + entry.id
        synchronized(artworkCache) { artworkCache[key] }?.let { return it }
        val (url, headers) = (service.libraryPlayback.artwork(ServerProfile, account, entry) as? MediaResult.Ok)?.value ?: return null
        return proxy.serve(url, headers).also { synchronized(artworkCache) { artworkCache[key] = it } }
    }

    /** A server item as a TMDB title, when the server knows its TMDB id. */
    suspend fun asTitle(entry: MediaEntry): TmdbTitle? {
        val id = entry.tmdbId ?: return null
        val type = when (entry.type) { EntryType.MOVIE -> MediaType.MOVIE; EntryType.SERIES -> MediaType.TV; else -> return null }
        val d = (Catalog.details(TitleRef(type, id)) as? TmdbResult.Ok)?.value ?: return null
        return TmdbTitle(d.ref, d.title, d.overview, d.posterPath, d.backdropPath, d.date, d.voteAverage, d.voteCount, emptyList())
    }
}

package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

const val AURA_PROFILE_AVATAR_COUNT = 48

enum class PreferredAudioQuality(val label: String, val detail: String, val wireValue: String) {
    LOSSLESS("Lossless (FLAC)", "Up to 24-bit / 192 kHz lossless", "flac"),
    HIGH("High (320 kbps)", "High bitrate MP3 / AAC", "320"),
    NORMAL("Normal (128 kbps)", "Lower bandwidth", "128"),
    AUTO("Auto", "Best available source", "auto"),
}

data class FollowedArtist(
    val name: String,
    val imageUrl: String = "",
    val artistId: String = "",
)

data class UserProfile(
    val id: String,
    val name: String,
    val avatarIndex: Int = 0,
    val customPhotoBase64: String? = null,
    val isKids: Boolean = false,
    val preferredQuality: PreferredAudioQuality = PreferredAudioQuality.LOSSLESS,
    val screensaverIdleMinutes: Int = 0,
    val screensaverMode: String = "random",
    val selectedScreensaverId: String = "sunset_train",
    val totalPlaybackMs: Long = 0L,
    val weekPlaybackMs: Long = 0L,
    val weekStartEpochDay: Long = 0L,
    val tracksPlayed: Int = 0,
)

data class AuraSyncSnapshot(
    val enabled: Boolean = true,
    val active: Boolean = false,
    val lastSyncedMs: Long = 0L,
    val likesCount: Int = 0,
    val playlistsCount: Int = 0,
    val followedCount: Int = 0,
    val statusMessage: String = "Pair AuraServer or a local device for AuraSync",
    val errorMessage: String? = null,
)

interface UserProfileStore {
    val profiles: StateFlow<List<UserProfile>>
    val activeProfile: StateFlow<UserProfile>
    val followedArtists: StateFlow<List<FollowedArtist>>
    val appLanguage: StateFlow<String> get() = MutableStateFlow("en")
    val onboardingCompleted: StateFlow<Boolean> get() = MutableStateFlow(true)

    fun setAppLanguage(code: String) = Unit
    fun setOnboardingCompleted(completed: Boolean) = Unit
    fun switchProfile(profileId: String)
    fun createProfile(name: String, avatarIndex: Int = 0): UserProfile?
    fun updateActiveProfile(
        name: String? = null,
        avatarIndex: Int? = null,
        customPhotoBase64: String? = null,
        clearPhoto: Boolean = false,
        preferredQuality: PreferredAudioQuality? = null,
        screensaverIdleMinutes: Int? = null,
        screensaverMode: String? = null,
        selectedScreensaverId: String? = null,
    ): UserProfile
    fun deleteProfile(profileId: String)
    fun toggleFollowArtist(artist: FollowedArtist): Boolean
    fun isFollowing(artistName: String): Boolean
    fun mergeFollowedArtists(remote: List<FollowedArtist>)
    fun mergeRemoteProfiles(remote: List<UserProfile>)
    fun recordPlayback(deltaMs: Long, trackStarted: Boolean = false, currentEpochDay: Long = 0L) = Unit
    fun mergeListeningStats(totalMs: Long, weekMs: Long, weekStartDay: Long, tracksPlayed: Int) = Unit
}

class InMemoryUserProfileStore(
    initialProfiles: List<UserProfile> = defaultProfiles(),
    initialFollowed: List<FollowedArtist> = defaultFollowedArtists(),
) : UserProfileStore {
    private val _profiles = MutableStateFlow(initialProfiles)
    override val profiles: StateFlow<List<UserProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow(initialProfiles.first())
    override val activeProfile: StateFlow<UserProfile> = _activeProfile.asStateFlow()

    private val _followedArtists = MutableStateFlow(initialFollowed)
    override val followedArtists: StateFlow<List<FollowedArtist>> = _followedArtists.asStateFlow()

    override fun switchProfile(profileId: String) {
        val target = _profiles.value.firstOrNull { it.id == profileId } ?: return
        _activeProfile.value = target
    }

    override fun createProfile(name: String, avatarIndex: Int): UserProfile? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val created = UserProfile(
            id = "prof_${_profiles.value.size + 1}_${clean.lowercase().filter(Char::isLetterOrDigit).take(10)}",
            name = clean,
            avatarIndex = avatarIndex.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1),
        )
        _profiles.value = _profiles.value + created
        _activeProfile.value = created
        return created
    }

    override fun updateActiveProfile(
        name: String?,
        avatarIndex: Int?,
        customPhotoBase64: String?,
        clearPhoto: Boolean,
        preferredQuality: PreferredAudioQuality?,
        screensaverIdleMinutes: Int?,
        screensaverMode: String?,
        selectedScreensaverId: String?,
    ): UserProfile {
        val current = _activeProfile.value
        val updated = current.copy(
            name = name?.trim()?.takeIf { it.isNotBlank() } ?: current.name,
            avatarIndex = avatarIndex?.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1) ?: current.avatarIndex,
            customPhotoBase64 = when {
                clearPhoto -> null
                customPhotoBase64 != null -> customPhotoBase64
                else -> current.customPhotoBase64
            },
            preferredQuality = preferredQuality ?: current.preferredQuality,
            screensaverIdleMinutes = screensaverIdleMinutes ?: current.screensaverIdleMinutes,
            screensaverMode = screensaverMode ?: current.screensaverMode,
            selectedScreensaverId = selectedScreensaverId ?: current.selectedScreensaverId,
        )
        _profiles.value = _profiles.value.map { if (it.id == updated.id) updated else it }
        _activeProfile.value = updated
        return updated
    }

    override fun deleteProfile(profileId: String) {
        if (profileId == "main" || _profiles.value.size <= 1) return
        val remaining = _profiles.value.filterNot { it.id == profileId }
        _profiles.value = remaining
        if (_activeProfile.value.id == profileId) {
            _activeProfile.value = remaining.first()
        }
    }

    override fun toggleFollowArtist(artist: FollowedArtist): Boolean {
        val exists = _followedArtists.value.any { it.name.equals(artist.name, ignoreCase = true) }
        return if (exists) {
            _followedArtists.value = _followedArtists.value.filterNot { it.name.equals(artist.name, ignoreCase = true) }
            false
        } else {
            _followedArtists.value = listOf(artist) + _followedArtists.value
            true
        }
    }

    override fun isFollowing(artistName: String): Boolean =
        _followedArtists.value.any { it.name.equals(artistName.trim(), ignoreCase = true) }

    override fun mergeFollowedArtists(remote: List<FollowedArtist>) {
        if (remote.isEmpty()) return
        val map = LinkedHashMap<String, FollowedArtist>()
        _followedArtists.value.forEach { map[it.name.lowercase()] = it }
        remote.forEach { r ->
            val key = r.name.lowercase()
            val prev = map[key]
            map[key] = if (prev != null && prev.imageUrl.isNotBlank() && r.imageUrl.isBlank()) prev else r
        }
        _followedArtists.value = map.values.toList()
    }

    override fun mergeRemoteProfiles(remote: List<UserProfile>) {
        if (remote.isEmpty()) return
        val map = LinkedHashMap<String, UserProfile>()
        _profiles.value.forEach { map[it.id] = it }
        remote.forEach { r ->
            val prev = map[r.id]
            map[r.id] = if (prev != null) {
                prev.copy(
                    name = r.name.ifBlank { prev.name },
                    avatarIndex = r.avatarIndex,
                    customPhotoBase64 = r.customPhotoBase64 ?: prev.customPhotoBase64,
                )
            } else {
                r
            }
        }
        _profiles.value = map.values.toList()
        map[_activeProfile.value.id]?.let { _activeProfile.value = it }
    }
}

fun defaultProfiles(): List<UserProfile> = listOf(
    UserProfile(id = "main", name = "Main Profile", avatarIndex = 4, preferredQuality = PreferredAudioQuality.LOSSLESS),
    UserProfile(id = "guest", name = "Living Room / Guest", avatarIndex = 12, preferredQuality = PreferredAudioQuality.HIGH),
)

fun defaultFollowedArtists(): List<FollowedArtist> = listOf(
    FollowedArtist("The Weeknd"),
    FollowedArtist("Daft Punk"),
    FollowedArtist("Arctic Monkeys"),
)

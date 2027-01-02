package com.metrolist.shared.plugins

import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.shared.api.SongVote
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.AlbumPage
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistPageResult
import com.metrolist.shared.model.LyricsWithProvider
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.RadioQueuePage
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.playback.NoPlayableSourceException
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.shared.ui.playback.PlaybackController
import com.metrolist.shared.youtube.playback.LocalAudioSource
import com.metrolist.shared.youtube.playback.PlaybackResource
import com.metrolist.shared.youtube.playback.StreamResolver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/** Sequential fast-start plan: play [fastProviderId] immediately, then upgrade via [upgradeProviderIds]. */
data class FastStartUpgradePlan(
    val fastProviderId: String,
    val upgradeProviderIds: List<String>,
    val fallbackFastProviderIds: List<String> = emptyList(),
)

/** Optional platform bridge. Platforms without a plugin runtime retain upstream behavior. */
interface PluginServices {
    suspend fun awaitReady() {}

    fun fastStartPlan(
        id: String,
        song: SongItem?,
        quality: AudioQuality,
    ): FastStartUpgradePlan? = null

    suspend fun resolveProviders(
        id: String,
        song: SongItem?,
        quality: AudioQuality,
        providerIds: Set<String>,
        refresh: Boolean = false,
    ): PlaybackResource? = null

    val canMatchAudio: Boolean get() = false
    val audioMatchingController: PlaybackController? get() = null

    fun audioMatch(id: String): AudioMatchCandidate? = null

    suspend fun audioMatches(
        song: SongItem,
        query: String? = null,
    ): List<AudioMatchCandidate> = emptyList()

    suspend fun setAudioMatch(
        id: String,
        candidate: AudioMatchCandidate?,
    ): Boolean = false

    suspend fun canvas(
        title: String,
        artist: String,
        durationMs: Long?,
        album: String?,
    ): String? = null

    /** A music-video Canvas service is independent of the player's video-button service. */
    val supportsMusicVideoCanvas: Boolean get() = false

    val musicVideoCanvasChanges: Flow<Unit> get() = emptyFlow()

    suspend fun musicVideoCanvas(
        song: SongItem,
        maxHeight: Int? = null,
    ): PlaybackResource? = null

    /** True when the active music-source plugin has registered the `playback.video/v1` hook. */
    val supportsVideo: Boolean get() = false

    /** Adds the selected music source's video to [audio] for the player's video button, or null when it has none. */
    suspend fun video(
        id: String,
        song: SongItem?,
        audio: PlaybackResource,
        maxHeight: Int? = null,
        allowSabr: Boolean = true,
        allowHls: Boolean = true,
    ): PlaybackResource? = null

    fun refreshHome(
        owner: String,
        force: Boolean = false,
    ) {}

    fun loadMoreHome(owner: String) {}

    suspend fun resolve(
        id: String,
        song: SongItem?,
        quality: AudioQuality,
        refresh: Boolean,
        excludedProviders: Set<String>,
    ): PlaybackResource?

    suspend fun lyrics(
        id: String,
        title: String,
        artist: String,
        durationMs: Long?,
    ): LyricsWithProvider?

    suspend fun search(query: String): List<YTItem>

    suspend fun metadata(id: String): SongItem?

    fun isLyricsProviderEnabled(id: String): Boolean = false

    val hasLyricsProviders: Boolean get() = false

    suspend fun album(id: String): AlbumPage? = null

    suspend fun artist(id: String): ArtistPageResult? = null

    suspend fun playlist(id: String): Map<String, List<YTItem>>? = null

    suspend fun startRadioQueue(id: String): RadioQueuePage? = null

    suspend fun continueRadioQueue(continuation: String): RadioQueuePage? = null

    suspend fun library(continuation: String? = null): PluginLibraryPage? = null

    suspend fun likedSongs(continuation: String? = null): PluginLibraryPage? = null

    val canSyncSongVotes: Boolean get() = false

    val canManagePlaylists: Boolean get() = false

    val canSaveAlbums: Boolean get() = false

    val canFollowArtists: Boolean get() = false

    suspend fun setSongVote(
        id: String,
        vote: SongVote,
    ): Boolean = false

    suspend fun createPlaylist(
        title: String,
        description: String = "",
        isPublic: Boolean = false,
    ): PlaylistItem? = null

    suspend fun addToPlaylist(
        playlistId: String,
        trackIds: List<String>,
    ): Boolean = false

    suspend fun removeFromPlaylist(
        playlistId: String,
        trackIds: List<String>,
        itemIds: List<String> = emptyList(),
    ): Boolean = false

    suspend fun editPlaylist(
        playlistId: String,
        title: String? = null,
        description: String? = null,
    ): Boolean = false

    suspend fun deletePlaylist(playlistId: String): Boolean = false

    suspend fun setPlaylistSaved(
        playlistId: String,
        saved: Boolean,
    ): Boolean = false

    suspend fun setAlbumSaved(
        albumId: String,
        saved: Boolean,
    ): Boolean = false

    suspend fun setArtistFollowed(
        artistId: String,
        followed: Boolean,
    ): Boolean = false
}

object PluginServicesStore {
    private val services = MutableStateFlow<PluginServices?>(null)
    val frontends = MutableStateFlow<List<MusicFrontend>>(emptyList())
    val homePages = MutableStateFlow<Map<String, PluginHomePage>>(emptyMap())
    val libraryAccounts = MutableStateFlow<Map<String, PluginLibraryAccount>>(emptyMap())
    var current: PluginServices?
        get() = services.value
        set(value) {
            services.value = value
            if (value == null) {
                frontends.value = emptyList()
                homePages.value = emptyMap()
                libraryAccounts.value = emptyMap()
            }
        }
}

/** Resolves local audio directly and delegates remote audio to registered providers. */
class PluginStreamResolver(
    private val localAudioSource: LocalAudioSource? = null,
    private val offlineOnly: () -> Boolean = { effectiveMusicFrontendOwner().isEmpty() },
) : StreamResolver {
    override suspend fun resolve(
        videoId: String,
        hints: ContentHints,
        audioQuality: AudioQuality,
        sourceSong: SongItem?,
    ): PlaybackResource = resolveAudio(videoId, hints, audioQuality, sourceSong)

    override suspend fun refresh(
        videoId: String,
        hints: ContentHints,
        audioQuality: AudioQuality,
        sourceSong: SongItem?,
    ): PlaybackResource = resolveAudio(videoId, hints, audioQuality, sourceSong, refresh = true)

    override suspend fun resolveRemote(
        videoId: String,
        hints: ContentHints,
        audioQuality: AudioQuality,
        sourceSong: SongItem?,
        refresh: Boolean,
        excludedProfiles: Set<String>,
    ): PlaybackResource =
        resolveAudio(
            videoId,
            hints,
            audioQuality,
            sourceSong,
            refresh,
            excludedProfiles,
            allowLocal = false,
        )

    private suspend fun resolveAudio(
        id: String,
        hints: ContentHints,
        quality: AudioQuality,
        song: SongItem?,
        refresh: Boolean = false,
        excludedProviders: Set<String> = emptySet(),
        allowLocal: Boolean = true,
    ): PlaybackResource {
        if (hints.playbackClientOverrideId != null) {
            throw NoPlayableSourceException(NoPlayableSourceException.Reason.VIDEO_UNSUPPORTED)
        }
        val settings = Settings.shared
        val configuredFrontend = settings.musicFrontendOwner.toHomeSelection()
        if (hints.wantVideo) {
            if (hints.isLocal == true || song?.isLocal == true || settings.offlineMode || configuredFrontend == HomeSelection.Offline) {
                throw NoPlayableSourceException(NoPlayableSourceException.Reason.VIDEO_UNSUPPORTED)
            }
            val currentServices =
                PluginServicesStore.current
                    ?: throw NoPlayableSourceException(NoPlayableSourceException.Reason.VIDEO_UNSUPPORTED)
            currentServices.awaitReady()
            if (offlineOnly() || !currentServices.supportsVideo) {
                throw NoPlayableSourceException(NoPlayableSourceException.Reason.VIDEO_UNSUPPORTED)
            }
            // The video button: resolve audio as usual, then let the selected plugin supply the picture.
            val audio = resolveAudio(id, hints.copy(wantVideo = false), quality, song, refresh, excludedProviders, allowLocal)
            val video = currentServices.video(
                id = id,
                song = song,
                audio = audio,
                maxHeight = hints.maxVideoHeight,
                allowSabr = hints.allowSabr,
                allowHls = true,
            )
            if (video == null || offlineOnly()) {
                throw NoPlayableSourceException(NoPlayableSourceException.Reason.VIDEO_UNSUPPORTED)
            }
            return video
        }
        if (allowLocal && (offlineOnly() || !PlaybackNetworkStateStore.current.connected || PluginServicesStore.current?.audioMatch(id) == null)) {
            localAudioSource?.resolve(id, song)?.let {
                if (offlineOnly() && it.networkUrl != null) {
                    throw NoPlayableSourceException(NoPlayableSourceException.Reason.OFFLINE_MODE)
                }
                return it
            }
        }
        if (settings.offlineMode || configuredFrontend == HomeSelection.Offline) {
            throw NoPlayableSourceException(NoPlayableSourceException.Reason.OFFLINE_MODE)
        }
        PluginServicesStore.current?.awaitReady()
        if (offlineOnly()) throw NoPlayableSourceException(NoPlayableSourceException.Reason.OFFLINE_MODE)
        if (hints.isLocal == true || song?.isLocal == true) {
            throw NoPlayableSourceException(NoPlayableSourceException.Reason.LOCAL_FILE_MISSING)
        }

        val currentServices =
            PluginServicesStore.current
                ?: throw NoPlayableSourceException(NoPlayableSourceException.Reason.NO_AUDIO_PROVIDER)
        // Downloads use resolveRemote and keep the separate download preference.
        val streamQuality = if (allowLocal) PlaybackNetworkStateStore.streamingQuality(quality) else quality
        val resolved =
            currentServices.resolve(id, song, streamQuality, refresh, excludedProviders)
                ?: throw NoPlayableSourceException(NoPlayableSourceException.Reason.NO_PROVIDER_SUCCEEDED)
        if (offlineOnly()) throw NoPlayableSourceException(NoPlayableSourceException.Reason.OFFLINE_MODE)
        return resolved
    }
}

internal fun pluginSearchMatches(
    item: YTItem,
    filter: SearchFilter,
): Boolean =
    when (filter) {
        SearchFilter.SONG -> item is SongItem && !item.isPodcast && !item.isVideoSong
        SearchFilter.VIDEO -> item is SongItem && item.isVideoSong
        SearchFilter.EPISODE -> item is SongItem && item.isPodcast
        SearchFilter.ALBUM -> item is AlbumItem
        SearchFilter.ARTIST -> item is ArtistItem
        SearchFilter.FEATURED_PLAYLIST, SearchFilter.COMMUNITY_PLAYLIST -> item is PlaylistItem
        SearchFilter.PODCAST, SearchFilter.PROFILE -> false
    }

package com.metrolist.shared.storage

import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.api.playlistSongs
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.db.loadAndCachePlaylistPage
import com.metrolist.shared.db.storeAlbumPage
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.BuiltinPlaylist
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.PodcastItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.toSongItem as episodeToSongItem
import com.metrolist.shared.playlist.PlaylistChanges
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

private const val PLAYLIST_KEY = "playlist:"
private const val ALBUM_KEY = "album:"
private const val PODCAST_KEY = "podcast:"
private const val SHOW_KEY = "show:"
private const val AUTO_TOP = "auto:top"
private const val AUTO_UPLOADED = "auto:uploaded"
private const val AUTO_SAVED_EPISODES = "auto:saved-episodes"
private const val AUTO_NEW_EPISODES = "auto:podcasts"
private const val AUTO_WEEKLY_HISTORY = "auto:${PlaylistEntity.WEEKLY_MOST_PLAYLIST_ID}"
private const val AUTO_MONTHLY_HISTORY = "auto:${PlaylistEntity.MONTHLY_MOST_PLAYLIST_ID}"

fun trackedDownloadPlaylistId(id: String): String? {
    val explicitPlaylist = id.startsWith(PLAYLIST_KEY)
    val key = id.removePrefix(PLAYLIST_KEY).removePrefix("VL")
    if (explicitPlaylist && (key.startsWith(ALBUM_KEY) || key.startsWith(PODCAST_KEY) ||
            key.startsWith(SHOW_KEY) || key.startsWith("auto:"))
    ) return null
    return when {
        key in setOf("auto:liked", PlaylistEntity.LIKED_PLAYLIST_ID, "LM") -> "LM"
        key == "auto:top100" -> AUTO_TOP
        key == "auto:SE" -> AUTO_SAVED_EPISODES
        key in setOf(AUTO_TOP, AUTO_UPLOADED, AUTO_SAVED_EPISODES, AUTO_NEW_EPISODES, AUTO_WEEKLY_HISTORY, AUTO_MONTHLY_HISTORY) -> key
        key.startsWith(ALBUM_KEY) -> key.takeIf { validCollectionId(it.removePrefix(ALBUM_KEY)) }
        key.startsWith(PODCAST_KEY) -> key.takeIf { validCollectionId(it.removePrefix(PODCAST_KEY)) }
        key.startsWith(SHOW_KEY) -> key.removePrefix(SHOW_KEY).takeIf(::validCollectionId)?.let { PODCAST_KEY + it }
        key.startsWith("metrofuse:") -> {
            val parts = key.split(':', limit = 3)
            key.takeIf { parts.size == 3 && validCollectionId(parts[1]) && validCollectionId(parts[2]) }?.let { PLAYLIST_KEY + it }
        }
        key in setOf(PlaylistEntity.DOWNLOADED_PLAYLIST_ID, PlaylistEntity.WEEKLY_MOST_PLAYLIST_ID, PlaylistEntity.MONTHLY_MOST_PLAYLIST_ID) -> null
        else -> key.takeIf { (it.startsWith("PL") || it.startsWith("LP")) && validCollectionId(it) }
    }
}

fun trackedDownloadCollectionId(item: YTItem): String? =
    when (item) {
        is AlbumItem -> trackedDownloadPlaylistId(ALBUM_KEY + item.id)
        is PodcastItem -> trackedDownloadPlaylistId(PODCAST_KEY + item.id)
        is PlaylistItem ->
            trackedDownloadPlaylistId(
                when (BuiltinPlaylist.fromId(item.id)) {
                    BuiltinPlaylist.WEEKLY -> AUTO_WEEKLY_HISTORY
                    BuiltinPlaylist.MONTHLY -> AUTO_MONTHLY_HISTORY
                    else -> item.id
                },
            )
        else -> null
    }

private fun validCollectionId(id: String): Boolean = id.isNotBlank() && id.none { it.isISOControl() }

private fun trackedEpisodeLimit(): Int = Settings.shared.downloadLatestEpisodes.coerceIn(0, 100)

private fun List<SongItem>.downloadEligible(): List<SongItem> =
    filter { !it.isLocal && !it.isUnavailable && it.id.isNotBlank() }.distinctBy(SongItem::id)


object DownloadedPlaylists {
    private val lock = SynchronizedObject()

    fun ids(): Set<String> =
        synchronized(lock) {
            runCatching { Json.decodeFromString<Set<String>>(Settings.shared.keepDownloadedPlaylistsJson) }
                .getOrDefault(emptySet())
                .mapNotNullTo(mutableSetOf(), ::trackedDownloadPlaylistId)
        }

    fun contains(id: String): Boolean = trackedDownloadPlaylistId(id) in ids()

    fun track(id: String) {
        val normalized = trackedDownloadPlaylistId(id) ?: return
        synchronized(lock) { Settings.shared.keepDownloadedPlaylistsJson = Json.encodeToString(ids() + normalized) }
    }

    fun stop(id: String) {
        val normalized = trackedDownloadPlaylistId(id) ?: return
        synchronized(lock) { Settings.shared.keepDownloadedPlaylistsJson = Json.encodeToString(ids() - normalized) }
    }

    suspend fun songs(
        id: String,
        database: MusicDatabase,
        repository: YouTubeRepository = GlobalYouTubeRepository.instance,
    ): List<SongItem> {
        val key = trackedDownloadPlaylistId(id) ?: return emptyList()
        val members =
            when {
                key.startsWith(ALBUM_KEY) -> albumSongs(key.removePrefix(ALBUM_KEY), database, repository)
                key.startsWith(PODCAST_KEY) -> latestEpisodes(key.removePrefix(PODCAST_KEY), repository)
                key == "LM" -> SongLikeState.likedSongs
                key == AUTO_NEW_EPISODES -> {
                    check(PlaybackNetworkStateStore.current.connected) { "New episodes are unavailable offline" }
                    repository.getNewPodcastEpisodes()
                }
                key.startsWith("auto:") -> membership(database, key).first()
                else -> playlistSongs(key.removePrefix(PLAYLIST_KEY), database, repository)
            }
        return BlockedContent.filterSongs(members.downloadEligible())
    }

    private suspend fun playlistSongs(
        id: String,
        database: MusicDatabase,
        repository: YouTubeRepository,
    ): List<SongItem> {
        val stored = database.dao().findPlaylistEntity(id)
        if (stored == null && id.startsWith("LP")) return emptyList()
        if (stored != null && (stored.isLocal || stored.browseId == null)) {
            return database.dao().playlistSongs(stored.id).first().map { it.toSongItem() }
        }
        val page = database.loadAndCachePlaylistPage(repository, stored?.id ?: id)
        check(!page.isOffline) { "Playlist is only available offline" }
        return page.sections.playlistSongs()
    }

    private suspend fun albumSongs(
        id: String,
        database: MusicDatabase,
        repository: YouTubeRepository,
    ): List<SongItem> {
        val dao = database.dao()
        val stored = dao.storedAlbumSongs(id).first().map { it.toSongItem() }
        val expected = dao.album(id).first()?.album?.songCount
        if (stored.isNotEmpty() && (expected == null || stored.size >= expected)) return stored
        check(PlaybackNetworkStateStore.current.connected) { "Album is only available offline" }
        val page = checkNotNull(repository.getAlbum(id, applyContentFilters = false)) { "Album is unavailable" }
        database.storeAlbumPage(page)
        return page.songs
    }

    private suspend fun latestEpisodes(
        id: String,
        repository: YouTubeRepository,
    ): List<SongItem> {
        val limit = trackedEpisodeLimit()
        if (limit == 0) return emptyList()
        check(PlaybackNetworkStateStore.current.connected) { "Podcast is only available offline" }
        val available = linkedMapOf<String, SongItem>()
        repository.getPodcastPages(id).firstOrNull { page ->
            check(PlaybackNetworkStateStore.current.connected) { "Podcast is only available offline" }
            for (episode in page.episodes) {
                val song = episode.episodeToSongItem(page.podcast.title)
                if (song.id !in available && !song.isUnavailable && song.id.isNotBlank() && !BlockedContent.isBlocked(song)) {
                    available[song.id] = song
                }
                if (available.size >= limit) break
            }
            available.size >= limit
        }
        return available.values.toList()
    }

    fun observe(
        scope: CoroutineScope,
        database: MusicDatabase,
        enqueue: suspend (String, List<SongItem>) -> Unit,
    ) {
        scope.launch {
            observeDownloadedPlaylists(
                snapshotFlow { ids() },
                { id -> combine(membership(database, id), BlockedContent.version) { songs, _ -> BlockedContent.filterSongs(songs) } },
                enqueue,
            )
        }
        scope.launch {
            PlaylistChanges.flow.collect { id ->
                if (contains(id)) reconcile(id, database, enqueue)
            }
        }
        scope.launch {
            snapshotFlow { trackedEpisodeLimit() }.drop(1).collectLatest {
                if (PlaybackNetworkStateStore.current.connected) {
                    ids().filter { it.startsWith(PODCAST_KEY) }.forEach { reconcile(it, database, enqueue) }
                }
            }
        }
    }

    suspend fun sync(
        database: MusicDatabase,
        enqueue: suspend (String, List<SongItem>) -> Unit,
    ): Boolean {
        if (Settings.shared.offlineMode) return false
        var success = true
        ids().forEach { if (!reconcile(it, database, enqueue)) success = false }
        return success
    }

    private suspend fun reconcile(
        id: String,
        database: MusicDatabase,
        enqueue: suspend (String, List<SongItem>) -> Unit,
    ): Boolean =
        try {
            val refreshed = trackedDownloadPlaylistId(id) != "LM" || SongLikeState.refreshLikesFromRemote(force = true)
            val songs = songs(id, database)
            if (contains(id)) enqueue(id, songs)
            refreshed
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("DownloadedPlaylists", "Could not reconcile downloaded playlist", error)
            false
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun membership(
        database: MusicDatabase,
        id: String,
    ): Flow<List<SongItem>> {
        val key = trackedDownloadPlaylistId(id) ?: return flowOf(emptyList())
        val dao = database.dao()
        when {
            key == "LM" -> return SongLikeState.likedSongsFlow
            key == AUTO_TOP -> return dao.mostPlayedSongs(0L, toTimeStamp = Long.MAX_VALUE).map { rows -> rows.map { it.toSongItem() } }
            key == AUTO_UPLOADED -> return dao.uploadedSongsByNameAsc().map { rows -> rows.map { it.toSongItem() } }
            key == AUTO_SAVED_EPISODES -> return dao.savedPodcastEpisodesByCreateDateAsc().map { rows -> rows.map { it.toSongItem() } }
            key.startsWith(ALBUM_KEY) -> return dao.storedAlbumSongs(key.removePrefix(ALBUM_KEY)).map { rows -> rows.map { it.toSongItem() } }
            key.startsWith(PODCAST_KEY) || key == AUTO_NEW_EPISODES -> return flowOf(emptyList())
        }
        val playlistId = key.removePrefix(PLAYLIST_KEY).removePrefix("auto:")
        return combine(dao.playlist(playlistId), dao.playlistByBrowseId(playlistId)) { local, remote -> (local ?: remote)?.id }
            .distinctUntilChanged()
            .flatMapLatest { storedId ->
                if (storedId == null) {
                    flowOf(emptyList())
                } else {
                    dao
                        .playlistDownloadMembers(storedId)
                        .map { rows -> rows.filterNot { it.isLocal || it.isUnavailable }.map { it.songId }.distinct() }
                        .distinctUntilChanged()
                        .map { ids ->
                            val songs = dao.getSongsByIds(ids).associateBy { it.id }
                            ids.mapNotNull { songs[it]?.toSongItem() }
                        }
                }
            }
    }
}

internal suspend fun observeDownloadedPlaylists(
    ids: Flow<Set<String>>,
    membership: (String) -> Flow<List<SongItem>>,
    enqueue: suspend (String, List<SongItem>) -> Unit,
) {
    ids.collectLatest { tracked ->
        coroutineScope {
            tracked.forEach { id ->
                launch {
                    membership(id)
                        .map { it.downloadEligible() }
                        .distinctUntilChanged { old, new -> old.mapTo(mutableSetOf(), SongItem::id) == new.mapTo(mutableSetOf(), SongItem::id) }
                        .collect { songs ->
                            try {
                                enqueue(id, songs)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Logger.w("DownloadedPlaylists", "Could not enqueue playlist additions", error)
                            }
                        }
                }
            }
        }
    }
}

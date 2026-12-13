package com.metrolist.shared.db

import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.Song
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.albums
import com.metrolist.shared.generated.resources.songs
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistPageResult
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.YTItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString

internal fun Song.isAvailableOffline(availableSongIds: Set<String>?): Boolean =
    !song.isUnavailable && (song.isLocal || if (availableSongIds != null) id in availableSongIds else song.isDownloaded || song.isCached)

suspend fun MusicDatabase.loadOfflineArtist(
    artistId: String,
    availableSongIds: Set<String>? = null,
): ArtistPageResult? {
    val dao = dao()
    val artist = dao.getArtistById(artistId) ?: return null
    val songs = dao.storedArtistSongs(artistId).first().filter { it.isAvailableOffline(availableSongIds) }
    if (songs.isEmpty()) return null
    val albums =
        songs
            .mapNotNull { it.song.albumId }
            .distinct()
            .mapNotNull { loadOfflineAlbumHeader(it, availableSongIds) }
    return ArtistPageResult(
        buildMap {
            put(
                "header",
                listOf(
                    ArtistItem(
                        artistId,
                        artist.name,
                        artist.thumbnailUrl,
                        channelId = artist.channelId,
                        isSubscribed =
                            artist.bookmarkedAt != null,
                    ),
                ),
            )
            put(getString(Res.string.songs), songs.map { it.toSongItem() })
            if (albums.isNotEmpty()) put(getString(Res.string.albums), albums)
        },
    )
}

suspend fun MusicDatabase.loadOfflinePlaylist(
    playlistId: String,
    availableSongIds: Set<String>? = null,
): Map<String, List<YTItem>>? {
    refreshHistoryPlaylist(playlistId)
    val dao = dao()
    val playlist = dao.findPlaylistEntity(playlistId) ?: dao.findPlaylistEntity(playlistId.removePrefix("VL")) ?: return null
    val songs =
        dao
            .playlistSongs(playlist.id)
            .first()
            .map { it.song }
            .filter { it.isAvailableOffline(availableSongIds) }
    if (songs.isEmpty()) return null
    return mapOf(
        "header" to listOf(playlist.toOfflinePlaylistHeader(playlistId)),
        getString(Res.string.songs) to songs.map { it.toSongItem() },
    )
}

private fun PlaylistEntity.toOfflinePlaylistHeader(playlistId: String): PlaylistItem =
    PlaylistItem(
        playlistId,
        name,
        thumbnailUrl,
        isEditable = isEditable,
        isLocal = isLocal,
    )

suspend fun MusicDatabase.searchOfflineMedia(
    query: String,
    availableSongIds: Set<String>? = null,
): List<YTItem> {
    if (query.isBlank()) return emptyList()
    return withContext(Dispatchers.Default) {
        val dao = dao()
        // Strip FTS operators before adding prefix matching. Bind the whole expression.
        val phrase = query.split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
            .filter(String::isNotEmpty).take(32).joinToString(" ") { "${it.lowercase()}*" }
        if (phrase.isEmpty()) return@withContext emptyList()
        val matches = dao.offlineMatches(phrase).groupBy({ it.kind }, { it.sourceId })
        val artistIds = matches["artist"].orEmpty().toSet()
        val albumIds = matches["album"].orEmpty().toSet()
        val songIds = buildSet {
            addAll(matches["song"].orEmpty())
            addAll(matches["lyrics"].orEmpty())
            artistIds.chunked(900).forEach { addAll(dao.artistTrackIds(it)) }
            albumIds.chunked(450).forEach { addAll(dao.albumTrackIds(it)) }
        }
        val songs = dao.getSongsByIds(songIds.toList()).filter { it.isAvailableOffline(availableSongIds) }
        val groups = songs.filter { it.song.albumId != null }.groupBy { it.song.albumId!! }
        val stored = groups.keys.chunked(900).flatMap { dao.offlineAlbums(it) }.associateBy { it.id }
        val albums = groups.mapNotNull { (id, tracks) ->
            offlineAlbumHeader(id, stored[id], tracks)?.takeIf { album ->
                id in albumIds || album.title.contains(query, ignoreCase = true) || album.artists.any { it.id in artistIds }
            }
        }
        val artists =
            songs.flatMap { it.orderedArtists }.distinctBy { it.id }.filter { it.id in artistIds }
                .map { ArtistItem(it.id, it.name, it.thumbnailUrl, channelId = it.channelId, isSubscribed = it.bookmarkedAt != null) }
        val playlists = matches["playlist"].orEmpty().chunked(900).flatMap { ids ->
            val playable = dao.offlinePlaylistCandidates(ids).filter {
                it.isLocal || (availableSongIds?.contains(it.songId) ?: it.hasAudio)
            }.map { it.playlistId }.distinct()
            dao.offlinePlaylists(playable).map { it.toOfflinePlaylistHeader(it.id) }
        }
        songs.map { it.toSongItem() } + albums + artists + playlists
    }
}

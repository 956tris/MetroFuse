package dev.metrofuse.api

import kotlinx.serialization.Serializable

@Serializable
data class LibraryRequest(
    val language: String,
    val country: String,
    val continuation: String? = null,
    val likedSongsOnly: Boolean = false,
)

@Serializable
data class LibraryPage(
    val items: List<HomeItem> = emptyList(),
    val continuation: String? = null,
    val complete: Boolean = true,
)

/** Optional account library companion to a registered CatalogProvider. */
interface LibraryProvider {
    suspend fun library(request: LibraryRequest): LibraryPage

    val supportsSongVotes: Boolean get() = false

    val supportsLikedSongs: Boolean get() = false

    val supportsPlaylistEdits: Boolean get() = false

    val supportsAlbumSave: Boolean get() = false

    val supportsArtistFollow: Boolean get() = false

    suspend fun setSongVote(request: SongVoteRequest): Boolean = false

    suspend fun createPlaylist(request: CreatePlaylistRequest): CatalogPlaylist? = null

    suspend fun addToPlaylist(request: PlaylistTracksRequest): Boolean = false

    suspend fun removeFromPlaylist(request: PlaylistTracksRequest): Boolean = false

    suspend fun editPlaylist(request: EditPlaylistRequest): Boolean = false

    suspend fun deletePlaylist(playlistId: String): Boolean = false

    suspend fun setPlaylistSaved(request: LibrarySaveRequest): Boolean = false

    suspend fun setAlbumSaved(request: LibrarySaveRequest): Boolean = false

    suspend fun setArtistFollowed(request: LibrarySaveRequest): Boolean = false
}

@Serializable
enum class TrackVote { LIKE, DISLIKE, INDIFFERENT }

@Serializable
data class SongVoteRequest(
    val trackId: String,
    val vote: TrackVote,
)

@Serializable
data class CreatePlaylistRequest(
    val title: String,
    val description: String = "",
    val isPublic: Boolean = false,
)

@Serializable
data class PlaylistTracksRequest(
    val playlistId: String,
    val trackIds: List<String> = emptyList(),
    val itemIds: List<String> = emptyList(),
)

@Serializable
data class EditPlaylistRequest(
    val playlistId: String,
    val title: String? = null,
    val description: String? = null,
)

@Serializable
data class LibrarySaveRequest(
    val id: String,
    val saved: Boolean,
)

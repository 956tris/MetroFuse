package com.metrolist.shared.deviceconnect

import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isPodcast
import kotlinx.serialization.Serializable

internal const val DEVICE_CONNECT_DOWNLOAD_MANIFEST_VERSION = 1
internal const val DEVICE_CONNECT_MAX_DOWNLOAD_MANIFEST_BYTES = 512 * 1024
internal const val DEVICE_CONNECT_MAX_MANIFEST_TRACKS = 500

private val PORTABLE_TRACK_ID = Regex("^(?:[A-Za-z0-9_-]{11}|metrofuse:[A-Za-z0-9._-]{1,80}:[A-Za-z0-9._-]{1,160})$")
private val FILE_PATH = Regex("^(?:[a-z]:[/\\\\]|[/\\\\]|[a-z][a-z0-9+.-]*://|file:|content:)", RegexOption.IGNORE_CASE)
private const val MAX_TEXT = 120
private const val MAX_ARTISTS = 4
private const val MAX_DURATION_SECONDS = 24 * 60 * 60L

enum class DeviceDownloadManifestSendResult {
    SENT,
    EMPTY,
    TOO_LARGE,
    UNAVAILABLE,
}

data class DeviceDownloadOffer(
    val id: String,
    val senderName: String,
    val trackCount: Int,
)

@Serializable
internal data class DeviceDownloadManifest(
    val tracks: List<DeviceDownloadTrack>,
)

@Serializable
internal data class DeviceDownloadTrack(
    val id: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationSeconds: Long? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
) {
    fun isValid(): Boolean =
        id.matches(PORTABLE_TRACK_ID) && title == title.portableText() &&
            artists.size <= MAX_ARTISTS && artists.all { it == it.portableText() } &&
            (album == null || album == album.portableText()) &&
            (durationSeconds == null || durationSeconds in 1..MAX_DURATION_SECONDS) &&
            (year == null || year in 1..9999) && (trackNumber == null || trackNumber in 1..9999)

    fun toSongItem(): SongItem =
        SongItem(
            id = id,
            title = title,
            thumbnail = null,
            artists = artists.map { ArtistTiny(null, it) },
            album = album?.let { AlbumTiny(null, it) },
            duration = durationSeconds,
            year = year,
            trackNumber = trackNumber,
        )
}

internal fun portableDownloadTrack(song: SongItem): DeviceDownloadTrack? {
    if (song.isLocal || song.isUploaded || song.isUnavailable || song.isPodcast || !song.id.matches(PORTABLE_TRACK_ID)) return null
    val title = (song.canonicalTitle ?: song.title.takeUnless { song.customTitle != null })?.portableText() ?: song.id
    val artists = song.canonicalArtists ?: song.artists.takeUnless { song.customArtist != null }.orEmpty()
    return DeviceDownloadTrack(
        id = song.id,
        title = title,
        artists = artists.asSequence().mapNotNull { it.name.portableText() }.take(MAX_ARTISTS).toList(),
        album = song.album?.name?.portableText(),
        durationSeconds = song.duration?.takeIf { it in 1..MAX_DURATION_SECONDS },
        year = song.year?.takeIf { it in 1..9999 },
        trackNumber = song.trackNumber?.takeIf { it in 1..9999 },
    )
}

private fun String.portableText(): String? =
    trim()
        .take(MAX_TEXT)
        .trimEnd()
        .takeIf { it.isNotEmpty() && !FILE_PATH.containsMatchIn(it) && it.none { char -> char.code < 32 || char.code == 127 } }

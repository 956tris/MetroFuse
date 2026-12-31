package com.metrolist.shared.local

import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.daos.DatabaseDao
import com.metrolist.shared.db.daos.LocalAlbumTrack
import com.metrolist.shared.db.entities.AlbumArtistMap
import com.metrolist.shared.db.entities.AlbumEntity
import com.metrolist.shared.db.entities.ArtistEntity
import com.metrolist.shared.db.entities.LyricsEntity
import com.metrolist.shared.db.entities.SongAlbumMap
import com.metrolist.shared.db.entities.SongArtistMap
import com.metrolist.shared.db.entities.SongEntity
import com.metrolist.shared.db.withDatabaseTransaction
import com.metrolist.shared.repository.LOCAL_LYRICS_PROVIDER
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Instant

@Serializable
data class LocalTrack(
    val uri: String,
    val title: String,
    val durationSeconds: Int = 0,
    val artist: String? = null,
    val album: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val artworkUri: String? = null,
    val dateModifiedMillis: Long? = null,
    val albumArtist: String? = null,
    val discNumber: Int? = null,
    val genre: String? = null,
    val replayGainTrackDb: Double? = null,
    val replayGainAlbumDb: Double? = null,
    val iTunNorm: String? = null,
    val lyrics: String? = null,
)

/** Imports platform scans while retaining user metadata and references to files that are temporarily unavailable. */
class LocalLibraryImporter(
    private val database: MusicDatabase,
) {
    private val mutex = Mutex()

    suspend fun scanEntries() = database.dao().localSongScanEntries()

    suspend fun importTracks(
        tracks: List<LocalTrack>,
        confirmedMissingUris: Set<String> = emptySet(),
    ): Int =
        mutex.withLock {
            val unique = tracks.distinctBy(LocalTrack::uri)
            require(unique.all { it.uri.isLocalTrackUri() && it.title.isNotBlank() })
            val trackIds = unique.mapTo(mutableSetOf(), LocalTrack::uri)
            val missingIds = confirmedMissingUris.filter { it.isLocalTrackUri() && it !in trackIds }
            if (unique.isEmpty() && missingIds.isEmpty()) return@withLock 0

            database.withDatabaseTransaction {
                val dao = database.dao()
                val existing =
                    (trackIds + missingIds).chunked(BATCH_SIZE).flatMap { dao.songEntitiesByIds(it) }.associateBy(SongEntity::id)
                val now = Clock.System.now().toLocalDateTime(TimeZone.UTC)
                val missing = missingIds.mapNotNull(existing::get).filter { it.isLocal && !it.isUnavailable }
                missing.map(SongEntity::id).chunked(BATCH_SIZE).forEach { dao.markMissingLocalSongs(it) }

                val artists = unique.flatMap { listOfNotNull(it.artist.cleanTag(), it.albumArtist.cleanTag()) }.distinct()
                val artistIds = artists.associateWith { localMetadataId("LA", it) }
                val storedArtists = artistIds.values.chunked(BATCH_SIZE).flatMap { dao.artistEntitiesByIds(it) }.associateBy(ArtistEntity::id)
                dao.upsertArtistEntities(
                    artists.map { name ->
                        val id = artistIds.getValue(name)
                        (storedArtists[id] ?: ArtistEntity(id, name, isLocal = true)).copy(name = name, isLocal = true)
                    },
                )

                val imported =
                    unique.map { track ->
                        val saved = existing[track.uri]
                        val albumName = track.album.cleanTag()
                        val albumArtist = track.albumArtist.cleanTag()
                        val albumId =
                            albumName?.let {
                                localMetadataId("LAL", "${it.length}:$it${albumArtist ?: track.artist.cleanTag().orEmpty()}")
                            }
                        (saved ?: SongEntity(track.uri, track.title)).copy(
                            title = track.title,
                            duration = track.durationSeconds.takeIf { it > 0 } ?: saved?.duration ?: -1,
                            thumbnailUrl = track.artworkUri ?: saved?.thumbnailUrl,
                            albumId = albumId,
                            albumName = albumName,
                            albumArtist = albumArtist,
                            discNumber = track.discNumber?.takeIf { it > 0 },
                            genre = track.genre.cleanTag(),
                            trackNumber = track.trackNumber?.takeIf { it > 0 },
                            replayGainTrackDb = track.replayGainTrackDb?.takeIf(Double::isFinite),
                            replayGainAlbumDb = track.replayGainAlbumDb?.takeIf(Double::isFinite),
                            iTunNorm = track.iTunNorm.cleanTag(),
                            year = track.year ?: saved?.year,
                            dateModified =
                                track.dateModifiedMillis?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC) }
                                    ?: saved?.dateModified,
                            inLibrary = saved?.inLibrary ?: now,
                            isLocal = true,
                            isUnavailable = false,
                        )
                    }

                dao.upsertSongEntities(imported)
                trackIds.chunked(BATCH_SIZE).forEach {
                    dao.clearScannedSongArtists(it)
                    dao.clearScannedSongAlbums(it)
                }
                dao.upsertSongArtists(
                    unique.mapNotNull { track ->
                        (track.artist.cleanTag() ?: track.albumArtist.cleanTag())?.let { name ->
                            SongArtistMap(track.uri, artistIds.getValue(name), 0)
                        }
                    },
                )

                val affectedAlbums =
                    (imported + missing + trackIds.mapNotNull(existing::get))
                        .mapNotNull(SongEntity::albumId)
                        .filter { it.startsWith("LAL:scanned:") }
                        .distinct()
                updateAlbums(dao, affectedAlbums, now)
                updateLyrics(dao, unique)
                imported.count { existing[it.id]?.inLibrary == null }
            }
        }

    private suspend fun updateAlbums(
        dao: DatabaseDao,
        ids: List<String>,
        now: LocalDateTime,
    ) {
        val albums = ids.chunked(BATCH_SIZE).flatMap { dao.albumEntitiesByIds(it) }.associateBy(AlbumEntity::id)
        val tracks = ids.chunked(BATCH_SIZE).flatMap { dao.localAlbumTracks(it) }.groupBy(LocalAlbumTrack::albumId)
        val albumSongs = mutableListOf<SongAlbumMap>()
        val albumArtists = mutableListOf<AlbumArtistMap>()
        val updatedAlbums =
            ids.mapNotNull { id ->
                val songs =
                    tracks[id].orEmpty().sortedWith(
                        compareBy(
                            { it.discNumber ?: 1 },
                            { it.trackNumber ?: it.previousPosition ?: Int.MAX_VALUE },
                            LocalAlbumTrack::title,
                            LocalAlbumTrack::id,
                        ),
                    )
                val available = songs.filterNot(LocalAlbumTrack::isUnavailable)
                val previous = albums[id]
                val sample = available.firstOrNull() ?: songs.firstOrNull()
                val albumTitle = sample?.albumName ?: previous?.title ?: return@mapNotNull null
                val album = previous ?: AlbumEntity(id, title = albumTitle, songCount = 0, duration = 0)
                songs.forEachIndexed { position, song -> albumSongs += SongAlbumMap(song.id, id, position) }
                available
                    .mapNotNull { song -> song.albumArtist?.let { localMetadataId("LA", it) } ?: song.artistId }
                    .distinct()
                    .forEachIndexed { position, artistId -> albumArtists += AlbumArtistMap(id, artistId, position) }
                album.copy(
                    title = albumTitle,
                    year = available.firstNotNullOfOrNull(LocalAlbumTrack::year) ?: album.year,
                    thumbnailUrl = available.firstNotNullOfOrNull(LocalAlbumTrack::thumbnailUrl),
                    songCount = available.size,
                    duration = available.sumOf { it.duration.coerceAtLeast(0).toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    inLibrary = if (available.isEmpty()) null else album.inLibrary ?: now,
                    isLocal = true,
                )
            }
        dao.upsertAlbumEntities(updatedAlbums)
        dao.upsertLocalAlbumTracks(albumSongs)
        ids.chunked(BATCH_SIZE).forEach { dao.clearScannedAlbumArtists(it) }
        dao.upsertAlbumArtists(albumArtists)
    }

    private suspend fun updateLyrics(
        dao: DatabaseDao,
        tracks: List<LocalTrack>,
    ) {
        val lyricsById =
            tracks.mapNotNull { track ->
                normalizedLocalLyrics(track.lyrics)
                    ?.let { track.uri to it }
            }.toMap()
        val existing = lyricsById.keys.chunked(BATCH_SIZE).flatMap { dao.localScanLyrics(it) }.associateBy(LyricsEntity::id)
        dao.upsertLocalScanLyrics(
            lyricsById.mapNotNull { (id, lyrics) ->
                val current = existing[id]
                if (current?.isUserSelected == true || (current?.provider == LOCAL_LYRICS_PROVIDER && current.lyrics == lyrics)) {
                    return@mapNotNull null
                }
                LyricsEntity(
                    id = id,
                    lyrics = lyrics,
                    provider = LOCAL_LYRICS_PROVIDER,
                    offsetMs = current?.offsetMs ?: 0,
                    userLyrics = current?.userLyrics,
                    userLyricsDraft = current?.userLyricsDraft,
                    stashedUserLyrics = current?.stashedUserLyrics,
                    stashedUserLyricsDraft = current?.stashedUserLyricsDraft,
                )
            },
        )
    }
}

class LocalMusicScanFilters(
    includedFolders: String,
    excludedFolders: String,
    val minimumDurationSeconds: Int,
    private val ignoreCase: Boolean = false,
) {
    private val includes = includedFolders.lineSequence().map(::normalizePath).filter(String::isNotEmpty).toList()
    private val excludes = excludedFolders.lineSequence().map(::normalizePath).filter(String::isNotEmpty).toList()

    fun includesFolder(path: String): Boolean {
        val folder = normalizePath(path)
        return excludes.none { folder.isIn(it) } && (includes.isEmpty() || includes.any { folder.isIn(it) })
    }

    private fun String.isIn(folder: String): Boolean =
        equals(folder, ignoreCase) || startsWith("$folder/", ignoreCase)

    private fun normalizePath(path: String): String = path.trim().replace('\\', '/').trimEnd('/')
}

const val MAX_LOCAL_LYRICS_LENGTH = 256 * 1024

fun normalizedLocalLyrics(lyrics: String?): String? {
    if (lyrics == null) return null
    var start = if (lyrics.startsWith('\uFEFF')) 1 else 0
    var end = lyrics.length
    while (start < end && lyrics[start].isWhitespace()) start++
    while (start < end && lyrics[end - 1].isWhitespace()) end--
    return if (end - start in 1..MAX_LOCAL_LYRICS_LENGTH) lyrics.substring(start, end) else null
}
private const val BATCH_SIZE = 900

fun parseLocalTrackNumber(value: String?): Int? =
    value?.substringBefore('/')?.trim()?.toIntOrNull()?.takeIf { it > 0 }

fun parseLocalReplayGain(value: String?): Double? =
    value?.trim()?.removeSuffix("dB")?.removeSuffix("DB")?.removeSuffix("db")?.trim()?.toDoubleOrNull()?.takeIf(Double::isFinite)

private fun String?.cleanTag(): String? = this?.trim()?.takeIf(String::isNotEmpty)

private fun String.isLocalTrackUri(): Boolean = startsWith("file:") || startsWith("content:")

private fun localMetadataId(
    prefix: String,
    value: String,
): String = "$prefix:scanned:${Base64.UrlSafe.encode(value.encodeToByteArray())}"

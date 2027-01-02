package com.metrolist.shared.db.daos

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RawQuery
import androidx.room3.RoomRawQuery
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.metrolist.shared.db.entities.Album
import com.metrolist.shared.db.entities.DownloadQueueEntity
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.SongEntity
import com.metrolist.shared.db.entities.AlbumEntity
import com.metrolist.shared.db.entities.SongAlbumMap
import com.metrolist.shared.db.entities.PlaylistSongMap
import com.metrolist.shared.db.entities.Song
import com.metrolist.shared.utils.isDesktop
import kotlinx.serialization.json.Json
import com.metrolist.shared.db.entities.CachedAudioEntity
import com.metrolist.shared.db.entities.FormatEntity
import com.metrolist.shared.db.entities.LyricsEntity
import com.metrolist.shared.db.entities.SetVideoIdEntity
import com.metrolist.shared.db.entities.MixingTransitionEntity
import com.metrolist.shared.db.entities.SONG_ANALYSIS_KEY_SUFFIX
import com.metrolist.shared.db.entities.SongAnalysisEntity
import com.metrolist.shared.db.entities.SongTempo
import com.metrolist.shared.db.entities.TRANSITION_ANALYSIS_SUFFIX
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

data class CachedAudioPath(
    val songId: String,
    val filePath: String,
)

data class OfflineMatch(val kind: String, val sourceId: String)

data class PlaylistCandidate(val playlistId: String, val songId: String, val isLocal: Boolean, val hasAudio: Boolean)

data class CollectionMember(
    val collectionId: String,
    val collectionKey: String,
    val songId: String,
    val required: Int,
    val isUnavailable: Boolean,
)

private const val ALBUM_TRACKS = """
    SELECT albumId, songId FROM song_album_map
    UNION ALL
    SELECT s.albumId, s.id FROM (
        SELECT a.id FROM album a LEFT JOIN song_album_map m ON m.albumId = a.id
        GROUP BY a.id HAVING COUNT(m.songId) < a.songCount
    ) incomplete JOIN song s ON s.albumId = incomplete.id
    LEFT JOIN song_album_map mapped ON mapped.albumId = s.albumId AND mapped.songId = s.id
    WHERE mapped.songId IS NULL
"""

@Dao
interface CacheDao {
    @Transaction
    @Query(
        """SELECT * FROM song WHERE NOT isLocal AND NOT isUnavailable AND NOT isEpisode AND NOT isDownloaded AND id IN (
            SELECT id FROM (SELECT id FROM song WHERE totalPlayTime > 0 ORDER BY totalPlayTime DESC LIMIT 120)
            UNION SELECT id FROM (SELECT id FROM song WHERE liked ORDER BY likedDate DESC LIMIT 120)
            UNION SELECT id FROM (SELECT id FROM song WHERE inLibrary IS NOT NULL ORDER BY inLibrary DESC LIMIT 120)
        )""",
    )
    suspend fun smartMixCandidates(): List<Song>

    @Query("SELECT * FROM download_queue ORDER BY position")
    suspend fun downloadQueue(): List<DownloadQueueEntity>

    @Upsert
    suspend fun upsertDownloads(rows: List<DownloadQueueEntity>)

    @Query("DELETE FROM download_queue WHERE songId IN (:ids)")
    suspend fun deleteDownloadRows(ids: List<String>)

    @Transaction
    suspend fun persistDownloads(changed: List<DownloadQueueEntity>, removed: List<String>) {
        removed.chunked(900).forEach { deleteDownloadRows(it) }
        if (changed.isNotEmpty()) upsertDownloads(changed)
    }

    @Query("SELECT k.kind, k.sourceId FROM offline_fts JOIN offline_key k ON offline_fts.rowid = k.docId WHERE offline_fts MATCH :phrase")
    suspend fun offlineMatches(phrase: String): List<OfflineMatch>

    @Query("SELECT songId FROM song_artist_map WHERE artistId IN (:ids)")
    suspend fun artistTrackIds(ids: List<String>): List<String>

    @Query("SELECT songId FROM song_album_map WHERE albumId IN (:ids) UNION SELECT id FROM song WHERE albumId IN (:ids)")
    suspend fun albumTrackIds(ids: List<String>): List<String>

    @Transaction
    @Query("SELECT * FROM album WHERE id IN (:ids)")
    suspend fun offlineAlbums(ids: List<String>): List<Album>

    @Query("SELECT * FROM playlist WHERE id IN (:ids)")
    suspend fun offlinePlaylists(ids: List<String>): List<PlaylistEntity>

    @Query(
        """SELECT m.playlistId, s.id AS songId, s.isLocal, (s.isDownloaded OR s.isCached) AS hasAudio
           FROM playlist_song_map m JOIN song s ON m.songId = s.id
           WHERE m.playlistId IN (:ids) AND NOT s.isUnavailable""",
    )
    suspend fun offlinePlaylistCandidates(ids: List<String>): List<PlaylistCandidate>

    @Query("SELECT * FROM cached_audio WHERE kind = 'CACHE' AND autoMix = 1 ORDER BY lastAccessedAt")
    suspend fun mixEntries(): List<CachedAudioEntity>

    @Query("SELECT * FROM cached_audio WHERE kind = :kind ORDER BY lastAccessedAt LIMIT 64 OFFSET :offset")
    suspend fun evictionCandidates(kind: String, offset: Int): List<CachedAudioEntity>

    @Transaction
    @Query("SELECT * FROM format WHERE id = :id")
    fun format(id: String?): Flow<FormatEntity?>

    @Transaction
    @Query("SELECT * FROM lyrics WHERE id = :id")
    fun lyrics(id: String?): Flow<LyricsEntity?>

    @Query("SELECT * FROM lyrics WHERE id = :id")
    suspend fun cachedLyrics(id: String): LyricsEntity?

    @Query("SELECT id FROM lyrics WHERE id IN (:ids)")
    suspend fun cachedLyricsChunk(ids: List<String>): List<String>

    suspend fun cachedLyricsIds(ids: List<String>): List<String> =
        ids.distinct().chunked(900).flatMap { cachedLyricsChunk(it) }

    @Transaction
    suspend fun cacheLyricsIfUnchanged(
        lyrics: LyricsEntity,
        expected: LyricsEntity?,
    ): LyricsEntity? {
        val current = cachedLyrics(lyrics.id)
        // An offset-only row may appear while the first lyrics fetch is in flight.
        val previous = expected ?: LyricsEntity(id = lyrics.id, lyrics = "")
        if (current != expected &&
            (
                current?.lyrics != previous.lyrics || current.provider != previous.provider ||
                    current.isUserSelected != previous.isUserSelected ||
                    current.missLookupKey != previous.missLookupKey || current.missExpiresAt != previous.missExpiresAt
            )
        ) {
            return current
        }
        val updated =
            lyrics.copy(
                offsetMs = current?.offsetMs ?: lyrics.offsetMs,
                userLyrics = current?.userLyrics,
                userLyricsDraft = current?.userLyricsDraft,
                stashedUserLyrics = current?.stashedUserLyrics,
                stashedUserLyricsDraft = current?.stashedUserLyricsDraft,
            )
        upsert(updated)
        return updated
    }

    @Query("SELECT offsetMs FROM lyrics WHERE id = :id")
    suspend fun lyricsOffset(id: String): Int?

    @Query("SELECT lyricsOffset FROM song WHERE id = :id")
    suspend fun legacyLyricsOffset(id: String): Int?

    @Query("UPDATE lyrics SET offsetMs = :offsetMs WHERE id = :id")
    suspend fun updateLyricsOffset(
        id: String,
        offsetMs: Int,
    ): Int

    @Transaction
    suspend fun saveLyrics(lyrics: LyricsEntity) {
        val offsetMs = lyricsOffset(lyrics.id) ?: legacyLyricsOffset(lyrics.id) ?: lyrics.offsetMs
        val current = cachedLyrics(lyrics.id)
        upsert(
            lyrics.copy(
                offsetMs = offsetMs,
                userLyrics = current?.userLyrics,
                userLyricsDraft = current?.userLyricsDraft,
                stashedUserLyrics = current?.stashedUserLyrics,
                stashedUserLyricsDraft = current?.stashedUserLyricsDraft,
            ),
        )
    }

    /** Sets the active User fork aside so an explicit provider choice can show, keeping it restorable. */
    @Transaction
    suspend fun stashUserLyrics(id: String) {
        val current = cachedLyrics(id) ?: return
        val lyrics = current.userLyrics ?: return
        upsert(
            current.copy(
                userLyrics = null,
                userLyricsDraft = null,
                stashedUserLyrics = lyrics,
                stashedUserLyricsDraft = current.userLyricsDraft,
            ),
        )
    }

    @Transaction
    suspend fun restoreStashedUserLyrics(id: String) {
        val current = cachedLyrics(id) ?: return
        val lyrics = current.stashedUserLyrics ?: return
        upsert(
            current.copy(
                userLyrics = lyrics,
                userLyricsDraft = current.stashedUserLyricsDraft,
                stashedUserLyrics = null,
                stashedUserLyricsDraft = null,
            ),
        )
    }

    @Transaction
    suspend fun setLyricsOffset(
        id: String,
        offsetMs: Int,
    ) {
        if (updateLyricsOffset(id, offsetMs) == 0) {
            upsert(LyricsEntity(id = id, lyrics = "", offsetMs = offsetMs))
        }
    }

    @Transaction
    suspend fun saveUserLyrics(
        id: String,
        lyrics: String?,
        draft: String?,
    ) {
        val current = cachedLyrics(id) ?: LyricsEntity(id = id, lyrics = "", offsetMs = legacyLyricsOffset(id) ?: 0)
        upsert(current.copy(userLyrics = lyrics, userLyricsDraft = draft))
    }

    @Query(
        """
        SELECT 'playlist:' || COALESCE(p.browseId, p.id) FROM playlist p
        JOIN playlist_song_map m ON m.playlistId = p.id
        JOIN song s ON s.id = m.songId
        LEFT JOIN cached_audio c ON c.songId = m.songId AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        GROUP BY p.id
        HAVING COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
          AND (p.isLocal = 1 OR p.browseId IS NULL OR (p.remoteSongCount > 0 AND COUNT(*) >= p.remoteSongCount))
        UNION
        SELECT 'album:' || a.id FROM album a
        JOIN ($ALBUM_TRACKS) tracks ON tracks.albumId = a.id
        JOIN song s ON s.id = tracks.songId
        LEFT JOIN cached_audio c ON c.songId = s.id AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        GROUP BY a.id
        HAVING a.songCount > 0 AND COUNT(*) >= a.songCount
            AND COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
        """,
    )
    fun downloadedCollectionKeys(): Flow<List<String>>

    // Desktop has an independent verified file manifest and ships SQLite JSON.
    // One bound value avoids both variable limits and untrusted SQL literals.
    @RawQuery(observedEntities = [PlaylistEntity::class, PlaylistSongMap::class, AlbumEntity::class, SongAlbumMap::class, SongEntity::class])
    fun manifestKeys(query: RoomRawQuery): Flow<List<String>>

    // Older platform SQLite drivers may lack json_each. Only observe metadata,
    // since playback access timestamps do not affect collection membership.
    @Query(
        """
        SELECT 'p:' || p.id AS collectionId, 'playlist:' || COALESCE(p.browseId, p.id) AS collectionKey,
            s.id AS songId, CASE WHEN p.isLocal OR p.browseId IS NULL THEN 1 ELSE p.remoteSongCount END AS required, s.isUnavailable
        FROM playlist p JOIN playlist_song_map m ON m.playlistId=p.id JOIN song s ON s.id=m.songId
        WHERE p.isLocal OR p.browseId IS NULL OR p.remoteSongCount > 0
        UNION ALL
        SELECT 'a:' || a.id, 'album:' || a.id, s.id, a.songCount, s.isUnavailable
        FROM album a JOIN ($ALBUM_TRACKS) t ON t.albumId=a.id JOIN song s ON s.id=t.songId
        WHERE a.songCount > 0
        """,
    )
    fun collectionMembers(): Flow<List<CollectionMember>>

    fun downloadedCollectionKeys(songIds: List<String>): Flow<List<String>> {
        if (songIds.isEmpty()) return flowOf(emptyList())
        if (isDesktop) {
            val ids = Json.encodeToString(songIds)
            val query = RoomRawQuery(
                """
                SELECT 'playlist:' || COALESCE(p.browseId, p.id) FROM playlist p
                JOIN playlist_song_map m ON m.playlistId = p.id
                JOIN song s ON s.id = m.songId
                GROUP BY p.id
                HAVING COUNT(*) = SUM(s.isUnavailable OR s.id IN (SELECT value FROM json_each(?1))) AND SUM(NOT s.isUnavailable) > 0
                  AND (p.isLocal = 1 OR p.browseId IS NULL OR (p.remoteSongCount > 0 AND COUNT(*) >= p.remoteSongCount))
                UNION
                SELECT 'album:' || a.id FROM album a
                JOIN ($ALBUM_TRACKS) tracks ON tracks.albumId = a.id
                JOIN song s ON s.id = tracks.songId
                GROUP BY a.id
                HAVING a.songCount > 0 AND COUNT(*) >= a.songCount
                    AND COUNT(*) = SUM(s.isUnavailable OR s.id IN (SELECT value FROM json_each(?1))) AND SUM(NOT s.isUnavailable) > 0
                """.trimIndent(),
            ) { it.bindText(1, ids) }
            return manifestKeys(query).distinctUntilChanged()
        }
        val available = songIds.toHashSet()
        return collectionMembers().map { rows ->
            rows.groupBy { it.collectionId }.values.mapNotNull { tracks ->
                val first = tracks.first()
                first.collectionKey.takeIf {
                    tracks.size >= first.required && tracks.any { !it.isUnavailable } &&
                        tracks.all { it.isUnavailable || it.songId in available }
                }
            }.distinct().sorted()
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    @Query(
        """
        SELECT EXISTS(
            SELECT p.id FROM playlist p JOIN playlist_song_map m ON m.playlistId = p.id
            JOIN song s ON s.id = m.songId
            LEFT JOIN cached_audio c ON c.songId = m.songId AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
            WHERE p.id = :id OR p.browseId = :id OR p.browseId = 'VL' || :id
            GROUP BY p.id
            HAVING COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
            AND (p.isLocal = 1 OR p.browseId IS NULL OR (p.remoteSongCount > 0 AND COUNT(*) >= p.remoteSongCount))
        )
        """,
    )
    fun isPlaylistDownloaded(id: String): Flow<Boolean>

    @Query(
        """
        SELECT EXISTS(
            SELECT a.id FROM album a
            JOIN ($ALBUM_TRACKS) tracks ON tracks.albumId = a.id
            JOIN song s ON s.id = tracks.songId
            LEFT JOIN cached_audio c ON c.songId = s.id AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
            WHERE a.id = :id GROUP BY a.id
            HAVING a.songCount > 0 AND COUNT(*) >= a.songCount
            AND COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
        )
        """,
    )
    fun isAlbumDownloaded(id: String): Flow<Boolean>

    @Query(
        """
        SELECT DISTINCT c.songId FROM playlist p JOIN playlist_song_map m ON m.playlistId = p.id
        JOIN cached_audio c ON c.songId = m.songId AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        WHERE p.id = :id OR p.browseId = :id OR p.browseId = 'VL' || :id
        """,
    )
    suspend fun playlistDownloadIds(id: String): List<String>

    @Query(
        """
        SELECT c.songId FROM song s
        JOIN cached_audio c ON c.songId = s.id AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        WHERE s.id IN (
            SELECT songId FROM song_album_map WHERE albumId = :id
            UNION
            SELECT id FROM song WHERE albumId = :id
        )
        """,
    )
    suspend fun albumDownloadIds(id: String): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM cached_audio WHERE songId = :songId AND kind = 'DOWNLOAD' AND fileSize > 0)")
    fun isSongDownloaded(songId: String): Flow<Boolean>

    @Transaction
    @Query("SELECT * FROM cached_audio WHERE songId = :songId")
    suspend fun cachedAudio(songId: String): CachedAudioEntity?

    @Transaction
    @Query("SELECT * FROM cached_audio WHERE kind = :kind ORDER BY cachedAt DESC")
    fun cachedAudioByKind(kind: String): Flow<List<CachedAudioEntity>>

    @Query("SELECT songId, filePath FROM cached_audio WHERE kind = :kind AND songId IN (:songIds)")
    suspend fun cachedAudioCandidates(
        songIds: List<String>,
        kind: String,
    ): List<CachedAudioPath>

    @Query("UPDATE cached_audio SET lastAccessedAt = :timestamp WHERE songId = :songId AND lastAccessedAt < :before")
    suspend fun touchCachedAudio(
        songId: String,
        timestamp: Long,
        before: Long,
    )

    @Query("SELECT songId FROM cached_audio WHERE kind = :kind ORDER BY songId")
    fun cachedAudioIdsByKind(kind: String): Flow<List<String>>

    @Query("SELECT songId FROM cached_audio")
    fun cachedAudioIds(): Flow<List<String>>

    @Transaction
    @Query("SELECT * FROM cached_audio ORDER BY cachedAt DESC")
    fun cachedAudio(): Flow<List<CachedAudioEntity>>

    @Transaction
    @Query("SELECT * FROM cached_audio WHERE kind = :kind ORDER BY lastAccessedAt ASC")
    suspend fun cachedAudioByLastAccessed(kind: String): List<CachedAudioEntity>

    @Query("SELECT COALESCE(SUM(fileSize), 0) FROM cached_audio WHERE kind = :kind")
    suspend fun cachedAudioSize(kind: String): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(setVideoIdEntity: SetVideoIdEntity)

    @Delete
    suspend fun delete(lyrics: LyricsEntity)

    @Upsert
    suspend fun upsert(lyrics: LyricsEntity)

    @Upsert
    suspend fun upsert(format: FormatEntity)

    @Upsert
    suspend fun upsert(cachedAudio: CachedAudioEntity)

    @Upsert
    suspend fun upsert(analysis: SongAnalysisEntity)

    @Query("SELECT songId, bpm, keyName FROM song_analysis WHERE songId IN (:songIds) AND detectorId LIKE '%$SONG_ANALYSIS_KEY_SUFFIX'")
    fun songTempos(songIds: List<String>): Flow<List<SongTempo>>

    @Query("SELECT * FROM song_analysis WHERE songId = :songId AND detectorId LIKE '%$SONG_ANALYSIS_KEY_SUFFIX'")
    suspend fun songAnalysis(songId: String): SongAnalysisEntity?

    @Query("SELECT * FROM song_analysis WHERE songId = :songId AND detectorId LIKE '%$SONG_ANALYSIS_KEY_SUFFIX'")
    fun songAnalysisFlow(songId: String): Flow<SongAnalysisEntity?>

    // Analyses from before the editor's waveform or the current key detector are redone once.
    @Query(
        "SELECT EXISTS(SELECT 1 FROM song_analysis WHERE songId = :songId AND waveform IS NOT NULL " +
            "AND detectorId LIKE '%$SONG_ANALYSIS_KEY_SUFFIX' AND detectorId NOT LIKE '%$TRANSITION_ANALYSIS_SUFFIX')",
    )
    suspend fun hasSongAnalysis(songId: String): Boolean

    @Query("SELECT * FROM mixing_transition WHERE playlistId = :playlistId AND fromSongId = :fromSongId AND toSongId = :toSongId")
    suspend fun mixingTransition(
        playlistId: String,
        fromSongId: String,
        toSongId: String,
    ): MixingTransitionEntity?

    @Query("SELECT * FROM mixing_transition WHERE playlistId = :playlistId")
    fun mixingTransitions(playlistId: String): Flow<List<MixingTransitionEntity>>

    @Upsert
    suspend fun upsert(transition: MixingTransitionEntity)

    @Delete
    suspend fun delete(transition: MixingTransitionEntity)

    @Query("DELETE FROM mixing_transition WHERE playlistId = :playlistId")
    suspend fun deleteMixingTransitions(playlistId: String)

    @Query("UPDATE cached_audio SET lastAccessedAt = :timestamp WHERE songId = :songId")
    suspend fun updateCachedAudioLastAccessed(
        songId: String,
        timestamp: Long,
    )

    @Query("DELETE FROM cached_audio WHERE songId = :songId")
    suspend fun deleteCachedAudio(songId: String)

    @Query("DELETE FROM format WHERE id = :id")
    suspend fun deleteFormat(id: String)

    @Query("DELETE FROM cached_audio WHERE kind = :kind")
    suspend fun clearCachedAudio(kind: String)
}

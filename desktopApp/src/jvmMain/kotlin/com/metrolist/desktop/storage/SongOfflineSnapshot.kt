package com.metrolist.desktop.storage

import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.OfflineSongAvailability
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.db.upsertHistorySong
import com.metrolist.shared.db.withDatabaseTransaction

internal data class SongOfflineSnapshot(
    val downloadedIds: Set<String> = emptySet(),
    val cachedIds: Set<String> = emptySet(),
)

internal fun desktopSongOfflineSnapshot(
    downloads: List<DownloadedFile>,
    cachedIds: Set<String>,
    downloadPath: ((String) -> String?)? = null,
    cachePath: (String) -> String? = SongCacheManager::getCachedFilePath,
): SongOfflineSnapshot =
    SongOfflineSnapshot(
        downloadedIds = downloads.mapNotNullTo(mutableSetOf()) { entry -> entry.songId.takeIf { id -> if (downloadPath == null) DownloadManager.verifiedPath(entry) != null else downloadPath(id) != null } },
        cachedIds = cachedIds.filterTo(mutableSetOf()) { cachePath(it) != null },
    )

internal fun desktopSongOfflineAvailability(
    database: MusicDatabase,
    downloads: () -> List<DownloadedFile> = { DownloadManager.downloadedFiles.value },
    cachedIds: () -> Set<String> = { SongCacheManager.cachedSongIds.value },
    downloadPath: ((String) -> String?)? = null,
    cachePath: (String) -> String? = SongCacheManager::getCachedFilePath,
): OfflineSongAvailability =
    OfflineSongAvailability {
        val indexedDownloads = downloads()
        val snapshot = desktopSongOfflineSnapshot(indexedDownloads, cachedIds(), downloadPath, cachePath)
        restoreDownloadedSongs(database, indexedDownloads.filter { it.songId in snapshot.downloadedIds })
        val localIds =
            database.dao().offlineQueueSongs().filter { it.song.isLocal }.mapNotNullTo(mutableSetOf()) { song ->
                song.id.takeIf {
                    desktopLocalPlaybackResource(it, song.toSongItem())?.contentLengthBytes?.let { bytes ->
                        bytes > 0
                    } == true
                }
            }
        localIds + snapshot.downloadedIds + snapshot.cachedIds
    }

internal suspend fun restoreDownloadedSongs(
    database: MusicDatabase,
    downloads: List<DownloadedFile>,
) {
    database.withDatabaseTransaction {
        val dao = database.dao()
        val existing = downloads.map { it.songId }.chunked(900).flatMap { dao.songEntitiesByIds(it) }.mapTo(hashSetOf()) { it.id }
        downloads.forEach { download ->
            if (download.songId !in existing) {
                dao.upsertHistorySong(download.toSongItem())
                dao.updateDownloadedInfo(download.songId, true, null)
            }
        }
    }
}

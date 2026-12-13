package com.metrolist.shared.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.metrolist.shared.db.entities.DownloadQueueEntity
import com.metrolist.shared.db.entities.LyricsEntity
import com.metrolist.shared.db.entities.SongEntity
import com.metrolist.shared.model.SongItem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OfflineUpgradeTest {
    @Test
    fun upgradeBackfillsLyricsAndPreservesLibraryAndQueue() = runBlocking<Unit> {
        val file = Files.createTempFile("offline-upgrade", ".db").toFile()
        try {
            createHistoricalLibrary(file.path, 65, JdbcSQLiteDriver())
            val queue = DownloadQueueEntity("song", 0, "{}", "PAUSED", 3L, 5L, 10L, 20L, 1, null)
            val db = getDesktopDatabaseBuilder(file).build()
            try {
                val dao = db.dao()
                assertEquals("Keep my music", dao.getSongById("song")?.song?.title)
                assertTrue(dao.offlineMatches("sav*").any { it.kind == "lyrics" && it.sourceId == "song" })
                dao.persistDownloads(listOf(queue), emptyList())
                assertEquals(listOf(queue), dao.downloadQueue())
                dao.upsert(SongEntity("file:///resume", "Résumé", isLocal = true))
                dao.upsert(LyricsEntity("file:///resume", "café rivière"))
                assertEquals("Résumé", db.searchOfflineMedia("resu").filterIsInstance<SongItem>().single().title)
                assertEquals("Résumé", db.searchOfflineMedia("cafe riv").filterIsInstance<SongItem>().single().title)
                dao.upsert(LyricsEntity("file:///resume", "new words"))
                assertTrue(db.searchOfflineMedia("cafe riv").isEmpty())
                assertTrue(db.searchOfflineMedia("* \"()").isEmpty())
            } finally {
                db.close()
            }
            JdbcSQLiteDriver().open(file.path).use { conn ->
                conn.prepare("SELECT COUNT(*) FROM sqlite_master WHERE name IN ('index_cached_audio_kind_lastAccessedAt', 'index_cached_audio_kind_cachedAt', 'offline_fts', 'download_queue')").use {
                    assertTrue(it.step())
                    assertEquals(4L, it.getLong(0))
                }
            }
            val reopened = getDesktopDatabaseBuilder(file).build()
            try {
                assertEquals(listOf(queue), reopened.dao().downloadQueue())
                assertEquals(1, reopened.searchOfflineMedia("new wo").size)
            } finally {
                reopened.close()
            }
        } finally {
            file.delete()
        }
    }
}

// Some legacy fixtures seed the current schema and then reverse individual migrations.
// Drop the FTS triggers before removing columns referenced by their expressions.
internal fun SQLiteConnection.removeSchema66ForLegacyFixture() {
    for (table in listOf("song", "artist", "album", "playlist", "lyrics")) {
        for (op in listOf("ai", "au", "ad")) execSQL("DROP TRIGGER offline_${table}_$op")
    }
    for (table in listOf("offline_fts", "offline_key", "download_queue")) execSQL("DROP TABLE $table")
    execSQL("DROP INDEX index_cached_audio_kind_lastAccessedAt")
    execSQL("DROP INDEX index_cached_audio_kind_cachedAt")
    execSQL("ALTER TABLE cached_audio DROP COLUMN autoMix")
    for (column in listOf("albumArtist", "discNumber", "trackNumber", "genre", "replayGainTrackDb", "replayGainAlbumDb", "iTunNorm")) {
        execSQL("ALTER TABLE song DROP COLUMN $column")
    }
}

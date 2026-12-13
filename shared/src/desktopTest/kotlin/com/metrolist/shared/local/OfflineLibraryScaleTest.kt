package com.metrolist.shared.local

import com.metrolist.shared.db.getDesktopDatabaseBuilder
import com.metrolist.shared.db.loadOfflineRadio
import com.metrolist.shared.db.searchOfflineMedia
import com.metrolist.shared.model.SongItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.measureTime

class OfflineLibraryScaleTest {
    @Test
    fun importAndQueryLargeLibrary() = runBlocking {
        val path = Files.createTempFile("offline-scale", ".db")
        val database = getDesktopDatabaseBuilder(path.toFile()).build()
        try {
            val tracks = List(1500) { i ->
                LocalTrack("file:///music/$i.flac", "Track $i", 180, "Performer ${i / 100}", "Album ${i / 10}")
            }
            val ids = tracks.map { it.uri }
            val importer = LocalLibraryImporter(database)
            val dao = database.dao()
            dao.getSongById("warmup")
            val initial = measureTime { assertEquals(1500, importer.importTracks(tracks)) }
            val repeatImport = measureTime { assertEquals(0, importer.importTracks(tracks)) }
            assertEquals(1500, dao.getSongsByIds(ids + ids).size)
            val radio = database.loadOfflineRadio(ids.first(), ids.toSet() + List(1500) { "missing-$it" }, Random(1))
            assertEquals(1499, radio.songs.size)
            val badges = List(7) {
                measureTime { assertEquals(150, dao.downloadedCollectionKeys(ids).first().size) }
            }.sorted()[3]
            val search = List(7) {
                measureTime { assertEquals(100, database.searchOfflineMedia("Performer 14").filterIsInstance<SongItem>().size) }
            }.sorted()[3]
            println("OfflineScale import=$initial rescan=$repeatImport badges=$badges search=$search")
        } finally {
            database.close()
            Files.deleteIfExists(path)
        }
        Unit
    }
}

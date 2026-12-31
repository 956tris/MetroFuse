package com.metrolist.desktop.storage

import com.metrolist.desktop.state.playback.localPlaybackResource
import com.metrolist.shared.local.LocalTrack
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.ffmpeg.FFmpegFrameGrabber
import com.metrolist.shared.youtube.extraction.models.toContentHints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLocalMusicScannerTest {
    @Test
    fun recursiveScanDeduplicatesOverlappingFoldersAndPreservesFileUris() =
        runBlocking {
            val directory = Files.createTempDirectory("metrofuse-local-scan-").toFile()
            try {
                val album = directory.resolve("Album").apply { mkdirs() }
                val track = album.resolve("Café 100% #1.WAV").apply { writeBytes(byteArrayOf(1)) }
                album.resolve("cover.jpg").writeBytes(byteArrayOf(1))
                val other = directory.resolve("Track.flac").apply { writeBytes(byteArrayOf(2)) }
                val reads = AtomicInteger()
                val scanner =
                    DesktopLocalMusicScanner { file, _ ->
                        reads.incrementAndGet()
                        LocalTrack(file.toURI().toASCIIString(), file.nameWithoutExtension)
                    }
                val scan = scanner.scan(listOf(directory, album, directory))
                assertEquals(2, reads.get())
                assertEquals(
                    setOf(track.canonicalFile.toURI().toASCIIString(), other.canonicalFile.toURI().toASCIIString()),
                    scan.tracks
                        .map {
                            it.uri
                        }.toSet(),
                )
                assertTrue(scan.unreadablePaths.isEmpty())
                assertTrue(scan.tracks.any { "%23" in it.uri && "%25" in it.uri && "%C3%A9" in it.uri })
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun corruptFileDoesNotPreventRemainingTracksFromBeingImported() =
        runBlocking {
            val directory = Files.createTempDirectory("metrofuse-local-invalid-").toFile()
            try {
                val bad = directory.resolve("bad.mp3").apply { writeBytes(byteArrayOf(1)) }
                val good = directory.resolve("good.wav").apply { writeBytes(byteArrayOf(2)) }
                val scanner =
                    DesktopLocalMusicScanner { file, _ ->
                        if (file.name == "bad.mp3") error("Damaged container")
                        LocalTrack(file.toURI().toASCIIString(), file.nameWithoutExtension)
                    }
                val scan = scanner.scan(listOf(directory))
                assertEquals(listOf(good.canonicalFile.toURI().toASCIIString()), scan.tracks.map { it.uri })
                assertEquals(listOf(bad.canonicalPath), scan.unreadablePaths)
                val missingUri = directory.resolve("missing.wav").toURI().toASCIIString()
                assertEquals(setOf(missingUri), scan.confirmedMissingFiles(listOf(missingUri)) { true })
                assertTrue(scan.copy(metadataReadAborted = true).confirmedMissingFiles(listOf(missingUri)) { true }.isEmpty())
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun taggedLocalWaveFeedsNativeMetadataAndExistingPlaybackResource() =
        runBlocking {
            val directory = Files.createTempDirectory("metrofuse-local-wave-").toFile()
            try {
                val file = directory.resolve("Song space %.wav").apply { writeBytes(taggedWave()) }
                val cover = directory.resolve("cover.jpg").apply { writeBytes(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())) }
                directory.resolve("Song space %.lrc").writeText("\uFEFF[00:01.00]Sidecar lyrics")
                val track = DesktopLocalMusicMetadata(directory.resolve("artwork")).read(file)
                requireNotNull(track)
                assertEquals("Offline song", track.title)
                assertEquals("Local artist", track.artist)
                assertEquals(2, track.durationSeconds)
                assertEquals(cover.toURI().toASCIIString(), track.artworkUri)
                assertEquals("[00:01.00]Sidecar lyrics", track.lyrics)
                val song =
                    SongItem(
                        track.uri,
                        track.title,
                        null,
                        emptyList(),
                        null,
                        duration = track.durationSeconds.toLong(),
                        isLocal = true,
                    )
                val resource = desktopLocalPlaybackResource(track.uri, song)
                requireNotNull(resource)
                assertEquals(file.canonicalPath, resource.url)
                assertEquals("local", resource.clientName)
                assertFalse(resource.requireBoundedRange)
                assertEquals(file.length(), resource.contentLengthBytes)
                val playerResource = assertNotNull(localPlaybackResource(track.uri, song.toContentHints()))
                assertEquals(file.canonicalPath, playerResource.url)
                val grabber = FFmpegFrameGrabber(playerResource.url)
                try {
                    grabber.start()
                    assertNotNull(grabber.grabSamples())
                } finally {
                    grabber.release()
                }
                assertNull(desktopLocalPlaybackResource(track.uri, song.copy(isLocal = false)))
                file.delete()
                assertNull(desktopLocalPlaybackResource(track.uri, song))
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun cancelledScanStopsBeforeReadingAnotherFile() =
        runBlocking {
            val directory = Files.createTempDirectory("metrofuse-local-cancel-").toFile()
            try {
                repeat(3) { directory.resolve("track$it.wav").writeBytes(byteArrayOf(1)) }
                val job = Job()
                var reads = 0
                val scanner =
                    DesktopLocalMusicScanner(metadataParallelism = 1) { file, _ ->
                        reads++
                        job.cancel()
                        LocalTrack(file.toURI().toASCIIString(), file.nameWithoutExtension)
                    }
                assertFailsWith<CancellationException> { withContext(job) { scanner.scan(listOf(directory)) } }
                assertEquals(1, reads)
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun onlyMissingFilesInReadableCoveredFoldersAreMarkedMissing() =
        runBlocking {
            val directory = Files.createTempDirectory("metrofuse-local-missing-").toFile()
            try {
                val library = directory.resolve("library").apply { mkdir() }
                val unmounted = directory.resolve("unmounted")
                val excluded = library.resolve("excluded").apply { mkdir() }
                val existent = library.resolve("existing.mp3").apply { writeBytes(byteArrayOf(1)) }
                val missingFile = library.resolve("missing.mp3")
                val absent = missingFile.toURI().toASCIIString()
                val canonicalAbsent = missingFile.canonicalFile.toURI().toASCIIString()
                val outOfScope = excluded.resolve("missing.mp3").toURI().toASCIIString()
                val unplugged = unmounted.resolve("missing.mp3").toURI().toASCIIString()
                val includesFolder: (String) -> Boolean = { it != excluded.canonicalPath }
                val scanner = DesktopLocalMusicScanner { _, _ -> error("Unreadable track") }
                val result = scanner.scan(listOf(library, unmounted), includesFolder = includesFolder)
                assertEquals(
                    setOf(absent, canonicalAbsent),
                    result.confirmedMissingFiles(
                        listOf(absent, canonicalAbsent, outOfScope, unplugged, existent.toURI().toASCIIString()),
                        includesFolder,
                    ),
                )
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun incrementalScanSkipsUnchangedFilesAndIgnoredDirectories() =
        runBlocking {
            val directory = Files.createTempDirectory("metrofuse-local-incremental-").toFile()
            try {
                val unchanged = directory.resolve("unchanged.wav").apply { writeBytes(byteArrayOf(1)) }
                val modified = directory.resolve("modified.wav").apply { writeBytes(byteArrayOf(2)) }
                val gitDir = directory.resolve(".git").apply { mkdirs() }
                gitDir.resolve("ignored.wav").writeBytes(byteArrayOf(3))
                val nodeModules = directory.resolve("node_modules").apply { mkdirs() }
                nodeModules.resolve("ignored2.wav").writeBytes(byteArrayOf(4))

                val unchangedUri = unchanged.canonicalFile.toURI().toASCIIString()
                val readFiles = mutableListOf<String>()
                val scanner =
                    DesktopLocalMusicScanner { file, _ ->
                        readFiles += file.name
                        LocalTrack(file.toURI().toASCIIString(), file.nameWithoutExtension)
                    }
                val scan =
                    scanner.scan(listOf(directory)) { uri, _ ->
                        uri == unchangedUri
                    }
                assertEquals(1, scan.skippedUnchangedCount)
                assertEquals(listOf("modified.wav"), readFiles)
                assertEquals(listOf(modified.canonicalFile.toURI().toASCIIString()), scan.tracks.map { it.uri })
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun boundedMetadataScanMatchesSerialForTaggedFiles() = runBlocking {
        val root = Files.createTempDirectory("metrofuse-scan-scale-").toFile()
        try {
            val wave = taggedWave()
            repeat(160) { root.resolve("$it.wav").writeBytes(wave) }
            suspend fun scan(workers: Int) = DesktopLocalMusicScanner(workers, DesktopLocalMusicMetadata()::read).scan(listOf(root)).tracks
            val expected = scan(1)
            assertEquals(160, expected.size)
            assertEquals(expected, scan(4))
            val samples = mutableMapOf(1 to mutableListOf<Long>(), 4 to mutableListOf<Long>())
            for (workers in listOf(1, 4, 4, 1, 1, 4)) {
                val start = System.nanoTime()
                val tracks = scan(workers)
                samples.getValue(workers).add(System.nanoTime() - start)
                assertEquals(expected, tracks)
            }
            println("DesktopScan 160 tagged WAV files, workers to milliseconds: " +
                samples.mapValues { (_, times) -> times.map { it / 1_000_000.0 } })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun packagedMetadataWorkerReadsGeneratedAudio() =
        runBlocking {
            val executable = System.getenv("METROFUSE_PACKAGED_METADATA_TEST_EXE") ?: return@runBlocking
            assertTrue(File(executable).isFile)
            val root = Files.createTempDirectory("metrofuse-isolated-scan-test-").toFile()
            try {
                val corrupt = root.resolve("broken # + %.wav").apply { writeText("Not audio") }
                val audio = root.resolve("generated # + % é.wav").apply { writeBytes(taggedWave()) }
                val options = mapOf(
                    "XDG_CACHE_HOME" to root.resolve("cache").path,
                    "XDG_CONFIG_HOME" to root.resolve("config").path,
                    "XDG_DATA_HOME" to root.resolve("data").path,
                    "XDG_STATE_HOME" to root.resolve("state").path,
                )
                val children = mutableListOf<ProcessHandle>()
                val isolated = WindowsLocalMusicMetadataWorker(start = {
                    startLocalMetadataProcess(it, executable, options) { process -> children += process }
                })
                isolated.use { worker ->
                    assertFailsWith<IOException> { worker.read(corrupt) }
                    val track = assertNotNull(worker.read(audio))
                    assertEquals("Offline song", track.title)
                    assertEquals("Local artist", track.artist)
                    assertEquals(2, track.durationSeconds)
                    val first = children.single()
                    first.destroyForcibly()
                    first.onExit().get(5, TimeUnit.SECONDS)
                    assertFailsWith<IOException> { worker.read(audio) }
                    assertEquals(track, worker.read(audio))
                    assertEquals(2, children.size)
                }
                assertTrue(children.none(ProcessHandle::isAlive))
                assertFalse(root.resolve("state/metrolist/logs/session-running.txt").exists())
            } finally {
                root.deleteRecursively()
            }
        }

    private fun taggedWave(): ByteArray {
        val sampleBytes = 8_000 * 2 * 2

        fun info(
            id: String,
            value: String,
        ): ByteArray {
            val text = (value + '\u0000').toByteArray()
            return ByteBuffer
                .allocate(8 + text.size + text.size % 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(id.toByteArray())
                .putInt(text.size)
                .put(text)
                .array()
        }
        val metadata = "INFO".toByteArray() + info("INAM", "Offline song") + info("IART", "Local artist")
        val bytes = ByteBuffer.allocate(44 + sampleBytes + 8 + metadata.size).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(bytes.capacity() - 8).put("WAVEfmt ".toByteArray())
        bytes
            .putInt(16)
            .putShort(1)
            .putShort(1)
            .putInt(8_000)
            .putInt(16_000)
            .putShort(2)
            .putShort(16)
        bytes.put("data".toByteArray()).putInt(sampleBytes).put(ByteArray(sampleBytes))
        bytes.put("LIST".toByteArray()).putInt(metadata.size).put(metadata)
        return bytes.array()
    }
}

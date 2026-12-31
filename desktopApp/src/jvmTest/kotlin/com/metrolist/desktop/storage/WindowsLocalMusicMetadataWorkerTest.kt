package com.metrolist.desktop.storage

import com.metrolist.shared.local.LocalTrack
import com.metrolist.shared.local.MAX_LOCAL_LYRICS_LENGTH
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsLocalMusicMetadataWorkerTest {
    @Test
    fun oversizedReplyKeepsConnectionUsableAndLyricsAreBounded() {
        val track = LocalTrack("file:/healthy.wav", "Healthy", durationSeconds = 2)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use {
            it.writeLocalMetadataReply(LocalMetadataReply.Track(track.copy(lyrics = "a".repeat(MAX_LOCAL_LYRICS_LENGTH + 1))))
            // JSON escaping makes this tag exceed the byte limit even though its character count does not.
            it.writeLocalMetadataReply(LocalMetadataReply.Track(track.copy(album = "\u0000".repeat(400_000))))
            it.writeLocalMetadataReply(LocalMetadataReply.Track(track.copy(lyrics = "\uFEFF [00:01.00]Words\n")))
        }
        DataInputStream(ByteArrayInputStream(output.toByteArray())).use {
            assertEquals(LocalMetadataReply.Track(track), it.readLocalMetadataReply())
            assertEquals(LocalMetadataReply.FileError, it.readLocalMetadataReply())
            assertEquals(LocalMetadataReply.Track(track.copy(lyrics = "[00:01.00]Words")), it.readLocalMetadataReply())
        }
    }

    @Test
    fun timedOutProbeClosesConnectionAndNextFileUsesNewWorker() =
        runBlocking {
            val bad = File("stalled.wav")
            val good = File("healthy.wav")
            val track = LocalTrack("file:/healthy.wav", "Healthy", durationSeconds = 2)
            val closed = mutableListOf<Int>()
            var starts = 0
            val worker =
                WindowsLocalMusicMetadataWorker(probeTimeoutMs = 500, start = {
                    val number = ++starts
                    object : LocalMetadataConnection {
                        override fun probe(file: File): LocalMetadataReply {
                            if (file == bad) Thread.sleep(10_000)
                            return LocalMetadataReply.Track(track)
                        }

                        override fun close() {
                            closed += number
                        }
                    }
                })
            worker.use {
                assertFailsWith<IOException> { it.read(bad) }
                assertEquals(listOf(1), closed)
                assertEquals(track, it.read(good))
                assertEquals(2, starts)
            }
            assertEquals(listOf(1, 2), closed)
        }

    @Test
    fun repeatedConnectionLossStopsLaunchingChildrenInTheSameScan() =
        runBlocking {
            var starts = 0
            var closes = 0
            WindowsLocalMusicMetadataWorker(start = {
                starts++
                object : LocalMetadataConnection {
                    override fun probe(file: File): LocalMetadataReply = throw IOException("Connection closed")

                    override fun close() {
                        closes++
                    }
                }
            }).use { worker ->
                repeat(4) { assertFailsWith<IOException> { worker.read(File("broken-$it.wav")) } }
                assertTrue(worker.unavailable)
                assertEquals(3, starts)
                assertEquals(3, closes)
            }
        }

    @Test
    fun workerArgumentsBypassNormalAppStartupEvenWhenMalformed() {
        val expected = Triple(4000, 123L, "test-token")
        var request: Triple<Int, Long, String>? = null
        val dispatch: (Int, Long, String) -> Unit = { port, parent, token -> request = Triple(port, parent, token) }

        assertFalse(runLocalMetadataWorkerMode(arrayOf("--original-ui"), "test-token", dispatch))
        assertTrue(runLocalMetadataWorkerMode(arrayOf(LOCAL_METADATA_WORKER_ARGUMENT, "invalid"), null, dispatch))
        assertEquals(null, request)
        assertTrue(runLocalMetadataWorkerMode(arrayOf(LOCAL_METADATA_WORKER_ARGUMENT, "4000", "123"), "test-token", dispatch))
        assertEquals(expected, request)
    }
}

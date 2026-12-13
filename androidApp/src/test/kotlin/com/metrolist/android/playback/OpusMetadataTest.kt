package com.metrolist.android.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.encoding.Base64

class OpusMetadataTest {
    @Test
    fun opusTagsEmbedRicherFieldsAndWriteCoverPacketsAcrossPages() {
        val cover = ByteArray(70_000) { it.toByte() }.apply {
            this[0] = 0xff.toByte()
            this[1] = 0xd8.toByte()
            this[2] = 0xff.toByte()
        }
        val tags =
            opusTagsPacket(
                AudioExportMetadata("Track", "Artist", "Album", "Various Artists", 7, 2, 2024, AudioExportArtwork("image/jpeg", cover, 100, 90)),
            )
        val buffer = ByteBuffer.wrap(tags).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(8)
        val vendorLength = buffer.int
        buffer.position(buffer.position() + vendorLength)
        val comments = List(buffer.int) { ByteArray(buffer.int).also(buffer::get).decodeToString() }
        assertTrue(comments.containsAll(listOf("ALBUMARTIST=Various Artists", "TRACKNUMBER=7", "DISCNUMBER=2", "DATE=2024")))
        val picture = ByteBuffer.wrap(Base64.decode(comments.single { it.startsWith("METADATA_BLOCK_PICTURE=") }.substringAfter('=')))
        assertEquals(3, picture.int)
        assertEquals("image/jpeg", ByteArray(picture.int).also(picture::get).decodeToString())
        assertEquals(0, picture.int)
        assertEquals(100, picture.int)
        assertEquals(90, picture.int)
        assertEquals(0, picture.int)
        assertEquals(0, picture.int)
        assertArrayEquals(cover, ByteArray(picture.int).also(picture::get))

        val output = ByteArrayOutputStream()
        OggPageWriter(output, serialNumber = 42).writePacket(tags, granulePosition = 0)
        val stream = ByteBuffer.wrap(output.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        val recovered = ByteArrayOutputStream()
        repeat(2) { index ->
            val start = stream.position()
            assertEquals("OggS", ByteArray(4).also(stream::get).decodeToString())
            assertEquals(0, stream.get().toInt())
            assertEquals(index, stream.get().toInt())
            assertEquals(if (index == 0) -1L else 0L, stream.long)
            assertEquals(42, stream.int)
            assertEquals(index, stream.int)
            val checksum = stream.int
            val segments = stream.get().toInt() and 0xff
            val size = (0 until segments).sumOf { stream.get().toInt() and 0xff }
            recovered.write(ByteArray(size).also(stream::get))
            val page = stream.array().copyOfRange(start, stream.position()).apply { fill(0, 22, 26) }
            assertEquals(checksum, oggCrc(page))
        }
        assertFalse(stream.hasRemaining())
        assertArrayEquals(tags, recovered.toByteArray())
    }

    @Test
    fun oggPacketAtPageBoundaryGetsAnExplicitTerminatingSegment() {
        val output = ByteArrayOutputStream()
        OggPageWriter(output, serialNumber = 42).writePacket(ByteArray(255 * 255), granulePosition = 100, endOfStream = true)
        val secondPage = output.toByteArray().copyOfRange(27 + 255 + 255 * 255, output.size())
        assertEquals(28, secondPage.size)
        assertEquals(5, secondPage[5].toInt())
        assertEquals(1, secondPage[26].toInt())
        assertEquals(0, secondPage[27].toInt())
    }
}

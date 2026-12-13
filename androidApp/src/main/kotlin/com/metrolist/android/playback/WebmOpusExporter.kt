package com.metrolist.android.playback

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ThreadLocalRandom
import kotlin.io.encoding.Base64

internal data class AudioExportMetadata(
    val title: String,
    val artist: String,
    val album: String?,
    val albumArtist: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val artwork: AudioExportArtwork? = null,
)

internal data class AudioExportArtwork(
    val mimeType: String,
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
) {
    val supportedMimeType: String?
        get() {
            if (bytes.size !in 1..MAX_EXPORT_ARTWORK_BYTES || width <= 0 || height <= 0) return null
            return when (mimeType.substringBefore(';').trim().lowercase()) {
                "image/jpeg", "image/jpg" -> "image/jpeg".takeIf { bytes.startsWith(JPEG_SIGNATURE) }
                "image/png" -> "image/png".takeIf { bytes.startsWith(PNG_SIGNATURE) }
                else -> null
            }
        }
}

internal const val MAX_EXPORT_ARTWORK_BYTES = 2 * 1024 * 1024

internal fun prepareStoredAudio(
    source: File,
    mimeType: String?,
    publicStorage: Boolean,
    metadata: AudioExportMetadata,
    exportAac: (File, File, AudioExportMetadata) -> Boolean = ::exportAacM4a,
    export: (File, File, AudioExportMetadata) -> Boolean = ::exportWebmOpus,
): Pair<File, String?> {
    if (!publicStorage) return source to mimeType
    val (extension, storedMimeType, exporter) =
        when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
            "audio/webm" -> Triple("opus", "audio/ogg", export)
            "audio/mp4", "audio/x-m4a", "audio/aac", "audio/mp4a-latm" -> Triple("m4a", "audio/mp4", exportAac)
            else -> return source to mimeType
        }
    val target = File(source.parentFile, "${source.nameWithoutExtension}.$extension.tmp")
    try {
        check(exporter(source, target, metadata) && target.length() > 0L) { "Audio export failed" }
    } catch (error: Exception) {
        target.delete()
        throw error
    }
    source.delete()
    return target to storedMimeType
}

internal fun exportWebmOpus(
    source: File,
    target: File,
    metadata: AudioExportMetadata,
): Boolean =
    runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.absolutePath)
            val trackIndex =
                (0 until extractor.trackCount).firstOrNull { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS
                } ?: return false
            val format = extractor.getTrackFormat(trackIndex)
            val opusHead =
                format.getByteBuffer("csd-0")?.remainingBytes()?.takeIf { it.size >= 19 && it.startsWith(OPUS_HEAD) } ?: return false
            val preSkip = (opusHead[10].toInt() and 0xff) or ((opusHead[11].toInt() and 0xff) shl 8)
            val durationUs = format.getLongOrDefault(MediaFormat.KEY_DURATION, 0L)
            val maxPacketBytes = format.getIntegerOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024).coerceIn(4 * 1024, 1024 * 1024)
            val packetBuffer = ByteBuffer.allocate(maxPacketBytes)

            extractor.selectTrack(trackIndex)
            BufferedOutputStream(target.outputStream()).use { output ->
                val writer = OggPageWriter(output)
                writer.writePacket(opusHead, granulePosition = 0L, beginningOfStream = true)
                writer.writePacket(opusTagsPacket(metadata), granulePosition = 0L)

                var firstTimeUs = -1L
                var previousTimeUs = -1L
                while (true) {
                    packetBuffer.clear()
                    val packetSize = extractor.readSampleData(packetBuffer, 0)
                    if (packetSize < 0) break
                    val sampleTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                    if (firstTimeUs < 0L) firstTimeUs = sampleTimeUs
                    val packet = ByteArray(packetSize)
                    packetBuffer.position(0)
                    packetBuffer.get(packet)
                    extractor.advance()
                    val nextTimeUs = extractor.sampleTime
                    val inferredDurationUs = (sampleTimeUs - previousTimeUs).takeIf { it > 0L } ?: DEFAULT_PACKET_DURATION_US
                    val endTimeUs =
                        when {
                            nextTimeUs >= sampleTimeUs -> nextTimeUs
                            durationUs > sampleTimeUs -> durationUs
                            else -> sampleTimeUs + inferredDurationUs
                        }
                    val granule = preSkip + ((endTimeUs - firstTimeUs).coerceAtLeast(0L) * OPUS_SAMPLE_RATE / 1_000_000L)
                    writer.writePacket(packet, granulePosition = granule, endOfStream = nextTimeUs < 0L)
                    previousTimeUs = sampleTimeUs
                }
                check(firstTimeUs >= 0L) { "No Opus samples to export" }
            }
            check(target.length() > 0L)
            true
        } finally {
            extractor.release()
        }
    }.getOrDefault(false)

internal fun opusTagsPacket(metadata: AudioExportMetadata): ByteArray {
    val vendor = "Metrolist".encodeToByteArray()
    val comments =
        buildList {
            add("TITLE=${metadata.title}")
            add("ARTIST=${metadata.artist}")
            metadata.album?.takeIf(String::isNotBlank)?.let { add("ALBUM=$it") }
            metadata.albumArtist?.takeIf(String::isNotBlank)?.let { add("ALBUMARTIST=$it") }
            metadata.trackNumber?.takeIf { it > 0 }?.let { add("TRACKNUMBER=$it") }
            metadata.discNumber?.takeIf { it > 0 }?.let { add("DISCNUMBER=$it") }
            metadata.year?.takeIf { it in 1..9999 }?.let { add("DATE=$it") }
            metadata.artwork?.toOpusPictureComment()?.let(::add)
        }.map(String::encodeToByteArray)
    return ByteArrayOutputStream()
        .apply {
            write(OPUS_TAGS)
            writeLittleEndian(vendor.size)
            write(vendor)
            writeLittleEndian(comments.size)
            comments.forEach { comment ->
                writeLittleEndian(comment.size)
                write(comment)
            }
        }.toByteArray()
}

private fun AudioExportArtwork.toOpusPictureComment(): String? {
    val type = supportedMimeType?.encodeToByteArray() ?: return null
    val block = ByteArrayOutputStream(type.size + bytes.size + 32)
    DataOutputStream(block).apply {
        writeInt(3) // Front cover
        writeInt(type.size)
        write(type)
        writeInt(0) // No description
        writeInt(width)
        writeInt(height)
        writeInt(0) // Color depth is unspecified
        writeInt(0) // No indexed palette
        writeInt(bytes.size)
        write(bytes)
    }
    return "METADATA_BLOCK_PICTURE=${Base64.encode(block.toByteArray())}"
}

internal class OggPageWriter(
    private val output: OutputStream,
    private val serialNumber: Int = ThreadLocalRandom.current().nextInt(),
) {
    private var sequenceNumber = 0

    fun writePacket(
        packet: ByteArray,
        granulePosition: Long,
        beginningOfStream: Boolean = false,
        endOfStream: Boolean = false,
    ) {
        require(!beginningOfStream || packet.size < MAX_OGG_PAGE_PAYLOAD_BYTES)
        var offset = 0
        do {
            val remaining = packet.size - offset
            val complete = remaining < MAX_OGG_PAGE_PAYLOAD_BYTES
            val payloadSize = minOf(remaining, MAX_OGG_PAGE_PAYLOAD_BYTES)
            val flags =
                (if (offset > 0) 1 else 0) or (if (beginningOfStream) 2 else 0) or (if (complete && endOfStream) 4 else 0)
            writePage(packet, offset, payloadSize, complete, flags, if (complete) granulePosition else -1L)
            offset += payloadSize
        } while (!complete)
    }

    private fun writePage(
        packet: ByteArray,
        offset: Int,
        payloadSize: Int,
        complete: Boolean,
        flags: Int,
        granulePosition: Long,
    ) {
        val wholeSegments = payloadSize / 255
        val page =
            ByteArrayOutputStream()
                .apply {
                    write(OGG_CAPTURE)
                    write(0)
                    write(flags)
                    writeLittleEndian(granulePosition)
                    writeLittleEndian(serialNumber)
                    writeLittleEndian(sequenceNumber++)
                    writeLittleEndian(0)
                    write(wholeSegments + if (complete) 1 else 0)
                    repeat(wholeSegments) { write(255) }
                    if (complete) write(payloadSize % 255)
                    write(packet, offset, payloadSize)
                }.toByteArray()
        val checksum = oggCrc(page)
        repeat(4) { index -> page[22 + index] = (checksum ushr (index * 8)).toByte() }
        output.write(page)
    }
}

internal fun oggCrc(bytes: ByteArray): Int {
    var crc = 0
    bytes.forEach { byte ->
        crc = crc xor ((byte.toInt() and 0xff) shl 24)
        repeat(8) {
            crc = if (crc < 0) (crc shl 1) xor OGG_CRC_POLYNOMIAL else crc shl 1
        }
    }
    return crc
}

private fun ByteArrayOutputStream.writeLittleEndian(value: Int) = repeat(Int.SIZE_BYTES) { index -> write(value ushr (index * 8)) }

private fun ByteArrayOutputStream.writeLittleEndian(value: Long) =
    repeat(Long.SIZE_BYTES) { index -> write((value ushr (index * 8)).toInt()) }

private fun ByteBuffer.remainingBytes(): ByteArray = ByteArray(remaining()).also(::get)

private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

private fun MediaFormat.getLongOrDefault(
    key: String,
    default: Long,
): Long = if (containsKey(key)) getLong(key) else default

private fun MediaFormat.getIntegerOrDefault(
    key: String,
    default: Int,
): Int = if (containsKey(key)) getInteger(key) else default

private val OGG_CAPTURE = "OggS".encodeToByteArray()
private val OPUS_HEAD = "OpusHead".encodeToByteArray()
private val OPUS_TAGS = "OpusTags".encodeToByteArray()
private val JPEG_SIGNATURE = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
private const val OGG_CRC_POLYNOMIAL = 0x04c11db7
private const val MAX_OGG_PAGE_PAYLOAD_BYTES = 255 * 255
private const val OPUS_SAMPLE_RATE = 48_000L
private const val DEFAULT_PACKET_DURATION_US = 20_000L

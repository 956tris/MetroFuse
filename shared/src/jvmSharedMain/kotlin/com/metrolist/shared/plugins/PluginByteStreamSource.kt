package com.metrolist.shared.plugins

import com.metrolist.shared.playback.SeekableMediaSource
import dev.metrofuse.runtime.PluginByteStream
import dev.metrofuse.runtime.PluginByteStreamRegistry
import kotlinx.coroutines.runBlocking
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Adapts an API 1.3.0 [PluginByteStream] to both [InputStream] (Desktop FFmpeg)
 * and [SeekableMediaSource] (Android ExoPlayer & Desktop seeking).
 */
class PluginByteStreamInputStream(
    private val stream: PluginByteStream,
) : InputStream(),
    SeekableMediaSource {
    private val closed = AtomicBoolean(false)
    private var position: Long = 0L
    private var buffer = ByteArray(0)
    private var bufferStart = 0L
    private var bufferLength = 0

    override val mediaSize: Long? get() = stream.mediaSize
    override val mediaPosition: Long get() = position
    override val bufferedBytePosition: Long get() = bufferStart + bufferLength

    override fun read(): Int {
        val single = ByteArray(1)
        val count = read(single, 0, 1)
        return if (count <= 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (closed.get() || length <= 0) return if (closed.get()) -1 else 0
        val count = readAtMediaPosition(position, buffer, offset, length)
        if (count > 0) position += count
        return count
    }

    override fun readAtMediaPosition(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (closed.get() || position < 0L || length <= 0) return if (closed.get()) -1 else 0
        val total = stream.mediaSize
        if (total != null && position >= total) return -1
        val bufferedEnd = bufferStart + bufferLength
        if (position < bufferStart || position >= bufferedEnd) {
            val fetchSize =
                maxOf(length, DEFAULT_FETCH_BYTES)
                    .coerceAtMost(PluginByteStreamRegistry.MAX_READ_BYTES)
                    .let { req -> if (total != null) minOf(req.toLong(), total - position).toInt() else req }
            if (fetchSize <= 0) return -1
            val chunk =
                try {
                    runBlocking { stream.read(position, fetchSize) }
                } catch (_: Exception) {
                    return -1
                }
            if (chunk.isEmpty()) return -1
            this.buffer = chunk
            this.bufferStart = position
            this.bufferLength = chunk.size
        }
        val inBufOffset = (position - bufferStart).toInt()
        val available = bufferLength - inBufOffset
        if (available <= 0) return -1
        val copyCount = minOf(length, available)
        this.buffer.copyInto(buffer, offset, inBufOffset, inBufOffset + copyCount)
        return copyCount
    }

    override fun seekToMediaPosition(position: Long): Long {
        val total = stream.mediaSize
        val clamped =
            when {
                position < 0L -> 0L
                total != null -> position.coerceAtMost(total)
                else -> position
            }
        this.position = clamped
        return clamped
    }

    override fun updatePlaybackPosition(positionMs: Long) {
        // Pull-based streams read on demand.
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            buffer = ByteArray(0)
            bufferLength = 0
            runCatching { stream.close() }
        }
    }

    companion object {
        private const val DEFAULT_FETCH_BYTES = 64 * 1024
    }
}

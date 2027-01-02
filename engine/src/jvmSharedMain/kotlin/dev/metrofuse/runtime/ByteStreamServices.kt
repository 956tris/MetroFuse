package dev.metrofuse.runtime

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Pull-based byte stream exposed by API 1.3.0 plugins via `StreamTransport.BYTE_STREAM`.
 */
interface PluginByteStream {
    val mediaSize: Long?
    val mimeType: String?

    suspend fun read(
        offset: Long,
        length: Int,
    ): ByteArray

    fun close()
}

/**
 * Tracks active plugin byte streams by opaque `metrofuse-stream://<owner>/<seq>` locator.
 */
class PluginByteStreamRegistry {
    private data class Entry(
        val owner: String,
        val stream: PluginByteStream,
        val createdOrder: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private val sequence = AtomicLong()

    fun register(
        owner: String,
        stream: PluginByteStream,
    ): String {
        val ownerEntries = entries.entries.filter { it.value.owner == owner }.sortedBy { it.value.createdOrder }
        if (ownerEntries.size >= MAX_STREAMS_PER_PLUGIN) {
            ownerEntries.take(ownerEntries.size - MAX_STREAMS_PER_PLUGIN + 1).forEach { (key, value) ->
                if (entries.remove(key, value)) {
                    runCatching { value.stream.close() }
                }
            }
        }
        val seq = sequence.incrementAndGet()
        val locator = "metrofuse-stream://$owner/$seq"
        entries[locator] = Entry(owner, stream, seq)
        return locator
    }

    fun get(locator: String): PluginByteStream? = entries[locator]?.stream

    fun close(locator: String) {
        entries.remove(locator)?.let { runCatching { it.stream.close() } }
    }

    fun closeOwner(owner: String) {
        entries.entries
            .filter { it.value.owner == owner }
            .forEach { (key, value) ->
                if (entries.remove(key, value)) {
                    runCatching { value.stream.close() }
                }
            }
    }

    companion object {
        const val MAX_STREAMS_PER_PLUGIN = 16
        const val MAX_READ_BYTES = 1024 * 1024
    }
}

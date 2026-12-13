package com.metrolist.android.playback

import com.metrolist.shared.youtube.playback.PlaybackResource
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

private fun digest(value: String) =
    MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).toHexString()

internal fun audioFileKey(id: String): String =
    if (id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) id else "media-${digest(id)}"

/** Completed chunks only. Never store a signed locator, headers or credentials. */
internal class DownloadParts(directory: File, id: String) {
    val file = File(directory, "${digest(id)}.part")
    private val journal = File(directory, "${file.name}.ranges")
    @Volatile
    var validator: String? = null
        private set

    fun clear() {
        journal.delete()
        file.delete()
    }

    fun restore(resource: PlaybackResource, total: Long, chunk: Long): Set<Long> {
        file.parentFile?.mkdirs()
        val identity = digest(listOf(resource.url, resource.itag, resource.mimeType, resource.codecs, total, chunk).joinToString("|"))
        if (file.length() == total && journal.isFile) {
            val lines = journal.readLines()
            if (lines.firstOrNull() == identity) {
                validator = lines.getOrNull(1)?.takeIf { it.startsWith('"') && it.endsWith('"') }
                if (validator != null) {
                    return lines.drop(2).mapNotNull { it.removePrefix("done:").toLongOrNull() }
                        .filterTo(mutableSetOf()) { it in 0 until total && it % chunk == 0L }
                }
            }
        }
        clear()
        journal.writeText("$identity\n")
        return emptySet()
    }

    @Synchronized
    fun record(start: Long, etag: String?) {
        // Without a strong validator a server can replace a representation with
        // another of exactly the same length. Never splice those across runs.
        if (validator != null) check(validator == etag) { "Audio representation changed" }
        if (etag == null || !etag.startsWith('"') || !etag.endsWith('"')) return
        RandomAccessFile(journal, "rw").use { out ->
            out.seek(out.length())
            if (validator == null) {
                validator = etag
                out.write("$etag\n".encodeToByteArray())
            }
            out.write("done:$start\n".encodeToByteArray())
            out.fd.sync()
        }
    }
}

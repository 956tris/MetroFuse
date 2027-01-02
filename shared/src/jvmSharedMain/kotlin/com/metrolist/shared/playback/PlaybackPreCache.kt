package com.metrolist.shared.playback

import com.metrolist.shared.playback.ffmpeg.DirectPlaybackCache
import com.metrolist.shared.playback.ffmpeg.HttpRangeInputStream
import com.metrolist.shared.playback.ffmpeg.directMediaHttpClient
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

const val PLAYBACK_PRE_CACHE_DELAY_MS = 5_000L
const val PLAYBACK_PRE_CACHE_BYTES = 1_048_576L
const val PLAYBACK_PRE_CACHE_METERED_BYTES = 262_144L

object PlaybackPreCache {
    private val probeClient by lazy {
        directMediaHttpClient
            .newBuilder()
            .callTimeout(3, TimeUnit.SECONDS)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
    }

    private fun probeContentLength(resource: PlaybackResource): Long? {
        val headReq =
            Request
                .Builder()
                .url(resource.url)
                .head()
                .apply { resource.headers.forEach { (k, v) -> header(k, v) } }
                .build()
        runCatching {
            probeClient.newCall(headReq).execute().use { res ->
                if (res.isSuccessful) {
                    res.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
                }
            }
        }
        val rangeReq =
            Request
                .Builder()
                .url(resource.url)
                .header("Range", "bytes=0-0")
                .apply { resource.headers.forEach { (k, v) -> header(k, v) } }
                .build()
        return runCatching {
            probeClient.newCall(rangeReq).execute().use { res ->
                if (res.code == 206) {
                    res
                        .header("Content-Range")
                        ?.substringAfterLast('/')
                        ?.trim()
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    suspend fun prefetch(
        resource: PlaybackResource,
        directory: File,
        budgetBytes: Long,
        prefetchBytes: Long = PLAYBACK_PRE_CACHE_BYTES,
    ): PlaybackResource {
        if (!resource.isDirectFile || !resource.url.startsWith("https://")) return resource
        val mediaSize =
            resource.contentLengthBytes?.takeIf { it > 0L }
                ?: probeContentLength(resource)
                ?: return resource
        val enriched =
            if (resource.contentLengthBytes == mediaSize) resource else resource.copy(contentLengthBytes = mediaSize)
        val targetBytes = minOf(prefetchBytes.coerceAtLeast(65_536L), mediaSize)
        val capture = DirectPlaybackCache.begin(enriched, directory, budgetBytes, prefetch = true) ?: return enriched
        val stream =
            try {
                HttpRangeInputStream(
                    url = enriched.url,
                    requestHeaders = enriched.headers,
                    mediaSize = mediaSize,
                    chunkSize = targetBytes.toInt(),
                    initialChunkSize = targetBytes.toInt(),
                    cacheCapture = capture,
                    cacheCapturePrefetch = true,
                )
            } catch (error: Exception) {
                capture.discard()
                throw error
            }
        try {
            val buffer = ByteArray(64 * 1024)
            var remaining = targetBytes
            while (remaining > 0L) {
                currentCoroutineContext().ensureActive()
                val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) break
                remaining -= read
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        } finally {
            stream.close()
        }
        return enriched
    }
}

package com.metrolist.shared.storage

import com.metrolist.shared.utils.Logger
import com.metrolist.shared.model.LyricsProvider
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.repository.LyricsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

class DownloadLyricsEnricher(
    private val scope: CoroutineScope,
    private val cachedIds: suspend (List<String>) -> Set<String>,
    private val fetch: suspend (SongItem) -> Unit,
    private val isDownloaded: suspend (String) -> Boolean,
    private val awaitConnection: suspend () -> Unit = { PlaybackNetworkStateStore.state.first { it.connected } },
) {
    private val jobs = ConcurrentHashMap<String, Job>()

    private val semaphore = Semaphore(1)

    suspend fun restore(songs: List<SongItem>) {
        songs.chunked(500).forEach { batch ->
            val completed = cachedIds(batch.map { it.id })
            batch.filter { it.id !in completed }.forEach(::enqueue)
        }
    }

    fun enqueue(song: SongItem) {
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                var retryDelay = 60_000L
                try {
                    var attemptsRemaining = 4
                    while (attemptsRemaining-- > 0 && isDownloaded(song.id)) {
                        val completed =
                            try {
                                semaphore.withPermit {
                                    awaitConnection()
                                    if (song.id in cachedIds(listOf(song.id))) {
                                        true
                                    } else {
                                        fetch(song)
                                        song.id in cachedIds(listOf(song.id))
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Logger.w("DownloadManager", "Lyrics remain pending for ${song.id}", e)
                                false
                            }
                        if (completed || attemptsRemaining == 0) break
                        delay(retryDelay)
                        retryDelay = (retryDelay * 2).coerceAtMost(3_600_000L)
                    }
                } finally {
                    jobs.remove(song.id, coroutineContext[Job])
                }
            }
        if (jobs.putIfAbsent(song.id, job) == null) job.start() else job.cancel()
    }

    fun cancel(ids: Set<String>) {
        ids.forEach { jobs.remove(it)?.cancel() }
    }
}

suspend fun LyricsRepository.prefetchDownloadLyrics(
    song: SongItem,
    preferredProviders: List<LyricsProvider>,
) = getLyrics(
    videoId = song.id,
    title = song.title,
    artist = song.artists.joinToString(", ") { it.name },
    duration = song.duration?.times(1000L),
    album = song.album?.name,
    preferredProviders = preferredProviders - LyricsProvider.SPICYLYRICS,
)

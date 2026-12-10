package com.metrolist.shared.api.artwork

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.artworkExplicitness
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.utils.persistentArtworkUrl
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Global store that resolves and caches Apple Music static album artwork overrides for remote
 * thumbnail URLs with per-key Compose observation so resolving one cover does not recompose others.
 */
object AppleMusicAlbumArtworkStore {
    private const val MAX_OVERRIDES = 1024
    private const val MAX_NORMALIZED_KEYS = 512

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val concurrency = Semaphore(4)
    private val lock = SynchronizedObject()
    private val sourceUrlOverrides = LinkedHashMap<String, String>(256, 0.75f, true)
    private val observedOverrides = mutableMapOf<String, MutableList<MutableState<String?>>>()
    private val inFlightKeys = mutableSetOf<String>()
    private val completedMissKeys = mutableSetOf<String>()

    private val keyCacheLock = SynchronizedObject()
    private val normalizedKeyCache = LinkedHashMap<String, String>(256, 0.75f, true)

    @Volatile
    private var service: AnimatedArtworkService? = null

    fun attach(animatedArtworkService: AnimatedArtworkService) {
        service = animatedArtworkService
    }

    fun overrideFor(url: String?): String? {
        if (!Settings.shared.preferAppleMusicAlbumArtwork || url.isNullOrBlank()) return null
        val key = normalizedSourceKey(url) ?: return null
        return synchronized(lock) { sourceUrlOverrides[key] }
    }

    @Composable
    fun rememberOverrideFor(url: String?): String? {
        if (!Settings.shared.preferAppleMusicAlbumArtwork || url.isNullOrBlank()) return null
        val key = remember(url) { normalizedSourceKey(url) } ?: return null
        val state = remember(key) { mutableStateOf(synchronized(lock) { sourceUrlOverrides[key] }) }
        DisposableEffect(key, state) {
            synchronized(lock) {
                state.value = sourceUrlOverrides[key]
                observedOverrides.getOrPut(key) { mutableListOf() }.add(state)
            }
            onDispose {
                synchronized(lock) {
                    val list = observedOverrides[key] ?: return@synchronized
                    list.remove(state)
                    if (list.isEmpty()) observedOverrides.remove(key)
                }
            }
        }
        return state.value
    }

    fun cachedFor(
        title: String,
        artist: String,
        album: String? = null,
        explicit: Boolean? = null,
    ): String? {
        if (!Settings.shared.preferAppleMusicAlbumArtwork) return null
        return service?.cachedStaticAlbumArtwork(title, artist, album, explicit)
    }

    fun recordOverride(
        sourceUrl: String?,
        appleArtworkUrl: String?,
    ) {
        val key = normalizedSourceKey(sourceUrl) ?: return
        val appleUrl = appleArtworkUrl?.takeIf { it.isNotBlank() } ?: return
        putOverride(key, appleUrl)
    }

    fun request(
        sourceUrl: String?,
        title: String?,
        artist: String?,
        album: String? = null,
        explicit: Boolean? = null,
    ) {
        if (!Settings.shared.preferAppleMusicAlbumArtwork) return
        val attached = service ?: return
        val key = normalizedSourceKey(sourceUrl) ?: return
        val normalizedArtist = artist?.trim().orEmpty()
        val normalizedTitle = title?.trim().orEmpty()
        val normalizedAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedArtist.isBlank() || (normalizedTitle.isBlank() && normalizedAlbum == null)) return
        if (synchronized(lock) { sourceUrlOverrides[key] != null }) return

        attached.cachedStaticAlbumArtwork(normalizedTitle, normalizedArtist, normalizedAlbum, explicit)?.let { hit ->
            putOverride(key, hit)
            return
        }

        val requestKey = "$key|${Settings.shared.lastResolvedContentCountry}|$normalizedArtist|$normalizedAlbum|$normalizedTitle"
        synchronized(lock) {
            if (requestKey in inFlightKeys || requestKey in completedMissKeys) return
            inFlightKeys.add(requestKey)
        }
        scope.launch {
            try {
                val resolved =
                    concurrency.withPermit {
                        attached.fetchStaticAlbumArtwork(
                            title = normalizedTitle,
                            artist = normalizedArtist,
                            album = normalizedAlbum,
                            explicit = explicit,
                        )
                    }
                if (resolved != null) {
                    putOverride(key, resolved)
                } else {
                    synchronized(lock) {
                        if (completedMissKeys.size > 512) completedMissKeys.clear()
                        completedMissKeys.add(requestKey)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            } finally {
                synchronized(lock) { inFlightKeys.remove(requestKey) }
            }
        }
    }

    private fun putOverride(
        key: String,
        appleUrl: String,
    ) {
        synchronized(lock) {
            if (sourceUrlOverrides[key] == appleUrl) return
            sourceUrlOverrides[key] = appleUrl
            if (sourceUrlOverrides.size > MAX_OVERRIDES) {
                sourceUrlOverrides.remove(sourceUrlOverrides.keys.first())
            }
            observedOverrides[key]?.forEach { it.value = appleUrl }
        }
    }

    internal fun clear() {
        synchronized(lock) {
            sourceUrlOverrides.clear()
            inFlightKeys.clear()
            completedMissKeys.clear()
            observedOverrides.values.forEach { states -> states.forEach { it.value = null } }
        }
    }

    private fun normalizedSourceKey(url: String?): String? {
        val raw = url ?: return null
        synchronized(keyCacheLock) {
            normalizedKeyCache[raw]?.let { cached -> return cached.ifEmpty { null } }
        }
        val computed = computeNormalizedSourceKey(raw)
        synchronized(keyCacheLock) {
            normalizedKeyCache[raw] = computed.orEmpty()
            if (normalizedKeyCache.size > MAX_NORMALIZED_KEYS) {
                normalizedKeyCache.remove(normalizedKeyCache.keys.first())
            }
        }
        return computed
    }

    private fun computeNormalizedSourceKey(url: String): String? {
        val candidate = url.trim().takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        val host =
            candidate
                .substringAfter("://", "")
                .substringBefore('/')
                .substringBefore(':')
                .lowercase()
        if (host == "mzstatic.com" || host.endsWith(".mzstatic.com")) return null
        return persistentArtworkUrl(candidate.substringBefore('#'))
    }
}

@Composable
fun PrefetchAppleMusicAlbumArtwork(item: YTItem) {
    if (!Settings.shared.preferAppleMusicAlbumArtwork) return
    when (item) {
        is SongItem -> {
            if (item.isLocal || item.isUploaded || item.isVideoSong) return
            val artist = item.artists.joinToString(", ") { it.name }
            PrefetchAppleMusicAlbumArtwork(
                key = item.id,
                thumbnailUrl = item.thumbnail,
                title = item.title,
                artist = artist,
                album = item.album?.name,
                explicit = item.artworkExplicitness,
            )
        }

        is AlbumItem -> {
            val artist = item.artists.joinToString(", ") { it.name }
            PrefetchAppleMusicAlbumArtwork(
                key = item.id,
                thumbnailUrl = item.thumbnail,
                title = item.title,
                artist = artist,
                album = item.title,
                explicit = item.isExplicit,
            )
        }

        else -> {
            Unit
        }
    }
}

@Composable
fun PrefetchAppleMusicAlbumArtwork(
    key: Any?,
    thumbnailUrl: String?,
    title: String?,
    artist: String?,
    album: String?,
    explicit: Boolean? = null,
    enabled: Boolean = true,
) {
    if (!enabled || !Settings.shared.preferAppleMusicAlbumArtwork || thumbnailUrl.isNullOrBlank()) return
    LaunchedEffect(key, thumbnailUrl, title, artist, album, explicit) {
        AppleMusicAlbumArtworkStore.request(
            sourceUrl = thumbnailUrl,
            title = title,
            artist = artist,
            album = album,
            explicit = explicit,
        )
    }
}

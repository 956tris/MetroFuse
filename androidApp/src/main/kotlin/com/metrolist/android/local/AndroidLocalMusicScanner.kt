/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.local

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.CommentFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.inspector.MetadataRetriever
import com.metrolist.shared.local.LocalLibraryImporter
import com.metrolist.shared.local.LocalTrack
import com.metrolist.shared.local.MAX_LOCAL_LYRICS_LENGTH
import com.metrolist.shared.local.parseLocalReplayGain
import com.metrolist.shared.local.parseLocalTrackNumber
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import timber.log.Timber
import java.io.File
import java.util.concurrent.TimeUnit

enum class LocalMusicScanStatus { IDLE, SCANNING, COMPLETE, PERMISSION_REQUIRED, FAILED }

data class LocalMusicScanState(
    val status: LocalMusicScanStatus = LocalMusicScanStatus.IDLE,
    val found: Int = 0,
    val imported: Int = 0,
)

class AndroidLocalMusicScanner(
    private val context: Context,
    private val importer: LocalLibraryImporter,
    private val metadataOverride: (suspend (Uri, LocalTrack) -> LocalTrack)? = null,
) {
    private data class ScanResult(
        val changedTracks: List<PendingTrack>,
        val found: Int,
        val presentUris: Set<String>,
        val eligibleUris: Set<String>,
    )

    private data class PendingTrack(
        val track: LocalTrack,
        val audioUri: Uri,
        val audioFile: File?,
        val folder: AndroidScanFolder,
    )

    private val gate = Mutex()
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val probeDispatcher = Dispatchers.IO.limitedParallelism(2)
    // Both the queue and its worker are guarded by gate, including when publishing enrichment.
    private val pendingProbes = linkedMapOf<String, PendingTrack>()
    private var probeJob: Job? = null
    private val mutableState = MutableStateFlow(LocalMusicScanState())
    val state = mutableState.asStateFlow()

    val permission: String
        get() =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }

    fun hasPermission(): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    suspend fun scan(): LocalMusicScanState =
        gate.withLock {
            if (!hasPermission()) {
                return@withLock LocalMusicScanState(LocalMusicScanStatus.PERMISSION_REQUIRED).also { mutableState.value = it }
            }
            mutableState.value = LocalMusicScanState(LocalMusicScanStatus.SCANNING)
            try {
                val existing = importer.scanEntries()
                val existingModified =
                    existing.filterNot { it.isUnavailable }.mapNotNull { entry ->
                        entry.dateModified?.toInstant(TimeZone.UTC)?.toEpochMilliseconds()?.let { entry.id to it }
                    }.toMap()
                val tracks = readTracks(existingModified)
                pendingProbes.keys.retainAll(tracks.eligibleUris)
                if (!hasPermission()) throw SecurityException("Audio permission changed during scan")
                val mounted =
                    Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED ||
                        Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED_READ_ONLY
                val collectionPrefix = "${MediaStore.Audio.Media.EXTERNAL_CONTENT_URI}/"
                val missing =
                    if (mounted) {
                        existing.mapNotNullTo(mutableSetOf()) { entry ->
                            entry.id.takeIf {
                                !entry.isUnavailable && it.startsWith(collectionPrefix) &&
                                    it.removePrefix(collectionPrefix).toLongOrNull() != null && it !in tracks.presentUris
                            }
                        }
                    } else {
                        emptySet()
                    }
                val imported =
                    if (metadataOverride != null) {
                        importer.importTracks(tracks.changedTracks.map { metadataOverride.invoke(it.audioUri, it.track) }, missing)
                    } else {
                        val available = existing.asSequence().filterNot { it.isUnavailable }.map { it.id }.toSet()
                        // Make the library visible before opening the audio files for optional enrichment.
                        // Leave the timestamp unset for newly imported tracks until that probe completes.
                        val basic =
                            tracks.changedTracks.mapNotNull { pending ->
                                pending.track.takeUnless { it.uri in available }?.copy(dateModifiedMillis = null)
                            }
                        val count = importer.importTracks(basic, missing)
                        tracks.changedTracks.forEach {
                            if (pendingProbes[it.track.uri] != it) pendingProbes[it.track.uri] = it
                        }
                        startProbes()
                        count
                    }
                LocalMusicScanState(LocalMusicScanStatus.COMPLETE, tracks.found, imported).also { mutableState.value = it }
            } catch (cancelled: CancellationException) {
                mutableState.value = LocalMusicScanState()
                throw cancelled
            } catch (denied: SecurityException) {
                LocalMusicScanState(LocalMusicScanStatus.PERMISSION_REQUIRED).also { mutableState.value = it }
            } catch (failure: Exception) {
                Timber.w(failure, "Local music scan failed")
                LocalMusicScanState(LocalMusicScanStatus.FAILED).also { mutableState.value = it }
            }
        }

    private fun startProbes() {
        if (pendingProbes.isEmpty() || probeJob?.isActive == true) return
        probeJob =
            probeScope.launch {
                while (true) {
                    val batch =
                        gate.withLock {
                            if (pendingProbes.isEmpty()) {
                                probeJob = null
                                return@launch
                            }
                            pendingProbes.values.take(16)
                        }
                    val enriched =
                        coroutineScope {
                            batch.map { pending -> async(probeDispatcher) { readEmbeddedTags(pending) } }.awaitAll()
                        }
                    gate.withLock {
                        val filters = readFolderFilters()
                        val current =
                            batch.zip(enriched).mapNotNull { (pending, track) ->
                                track.takeIf {
                                    pendingProbes[it.uri] === pending &&
                                        filters.allows(pending.folder, pending.track.durationSeconds * 1000L)
                                }
                            }
                        try {
                            if (hasPermission()) importer.importTracks(current)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Timber.w(failure, "Could not save optional local audio metadata")
                        }
                        batch.forEach { pending ->
                            if (pendingProbes[pending.track.uri] === pending) pendingProbes.remove(pending.track.uri)
                        }
                    }
                }
            }
    }

    @SuppressLint("InlinedApi")
    private suspend fun readTracks(existingModified: Map<String, Long>): ScanResult =
        withContext(Dispatchers.IO) {
            val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val filters = readFolderFilters()
            val coreProjection =
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.YEAR,
                    MediaStore.Audio.Media.TRACK,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.MIME_TYPE,
                )
            val extendedProjection =
                buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        add(MediaStore.Audio.Media.IS_PENDING)
                        add(MediaStore.Audio.Media.RELATIVE_PATH)
                        add(MediaStore.Audio.Media.VOLUME_NAME)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        add(MediaStore.Audio.Media.IS_TRASHED)
                    }
                }
            val changed = mutableListOf<PendingTrack>()
            val presentUris = mutableSetOf<String>()
            val eligibleUris = mutableSetOf<String>()
            var found = 0
            fun query(columns: Array<String>) =
                context.contentResolver.query(collection, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null)
            val extended = coreProjection + extendedProjection
            val optional = extended + MediaStore.Audio.Media.DATA +
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) listOf(MediaStore.Audio.Media.GENRE) else emptyList())
            val cursor =
                queryOptional { query(optional) }
                    ?: queryOptional { query(extended) }
                    ?: queryOptional { query(coreProjection + MediaStore.Audio.Media.DATA) }
                    ?: requireNotNull(query(coreProjection))
            val onlyVolume =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching { MediaStore.getExternalVolumeNames(context).singleOrNull() }.getOrNull()
                } else {
                    "primary"
                }
            cursor.use {
                val indices = cursor.columnNames.associateWith(cursor::getColumnIndex)
                val sizeIndex = indices[MediaStore.Audio.Media.SIZE] ?: -1
                val mimeIndex = indices[MediaStore.Audio.Media.MIME_TYPE] ?: -1
                val pendingIndex =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        indices[MediaStore.Audio.Media.IS_PENDING] ?: -1
                    } else {
                        -1
                    }
                val trashedIndex =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        indices[MediaStore.Audio.Media.IS_TRASHED] ?: -1
                    } else {
                        -1
                    }

                fun text(column: String): String? {
                    val index = indices[column] ?: -1
                    if (index < 0 || cursor.isNull(index)) return null
                    return cursor
                        .getString(index)
                        ?.trim()
                        ?.takeIf { it.isNotBlank() && it != MediaStore.UNKNOWN_STRING }
                }
                fun number(column: String): Long? =
                    indices[column]?.takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)

                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    if (pendingIndex >= 0 && !cursor.isNull(pendingIndex) && cursor.getInt(pendingIndex) != 0) continue
                    if (trashedIndex >= 0 && !cursor.isNull(trashedIndex) && cursor.getInt(trashedIndex) != 0) continue
                    val id = number(MediaStore.Audio.Media._ID) ?: continue
                    val audioUri = ContentUris.withAppendedId(collection, id)
                    val uri = audioUri.toString()
                    presentUris.add(uri)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex) && cursor.getLong(sizeIndex) <= 0L) continue
                    val durationMillis = number(MediaStore.Audio.Media.DURATION) ?: continue
                    if (durationMillis <= 0L) continue
                    val audioFile = text(MediaStore.Audio.Media.DATA)?.let(::File)
                    val absoluteFolder = audioFile?.parent?.let(::androidScanFolder)
                    val folder =
                        AndroidScanFolder(
                            (text(MediaStore.Audio.Media.VOLUME_NAME) ?: absoluteFolder?.volume ?: onlyVolume)?.androidVolume(),
                            text(MediaStore.Audio.Media.RELATIVE_PATH)?.trim('/') ?: absoluteFolder?.relativePath.orEmpty(),
                        )
                    if (!filters.allows(folder, durationMillis)) continue
                    val mimeType =
                        if (mimeIndex >= 0 && !cursor.isNull(mimeIndex)) {
                            cursor.getString(mimeIndex)?.trim()?.takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                    if (mimeType != null && !mimeType.startsWith("audio/", ignoreCase = true) && mimeType !in EXTRA_SUPPORTED_AUDIO_MIMES) {
                        continue
                    }
                    val title =
                        text(MediaStore.Audio.Media.TITLE)
                            ?: text(MediaStore.Audio.Media.DISPLAY_NAME)?.let { it.substringBeforeLast('.').ifBlank { it } }
                            ?: continue
                    val encodedTrack = number(MediaStore.Audio.Media.TRACK)?.toInt() ?: 0
                    val year = number(MediaStore.Audio.Media.YEAR)?.toInt()?.takeIf { it > 0 }
                    val modified = number(MediaStore.Audio.Media.DATE_MODIFIED)?.coerceAtLeast(0) ?: 0
                    val scanModified = modified * 1000L
                    eligibleUris.add(uri)
                    found++
                    if (scanModified > 0 && existingModified[uri] == scanModified) continue
                    changed +=
                        PendingTrack(
                            LocalTrack(
                                uri = uri,
                                title = title,
                                durationSeconds = (durationMillis / 1000L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
                                artist = text(MediaStore.Audio.Media.ARTIST),
                                album = text(MediaStore.Audio.Media.ALBUM),
                                year = year,
                                trackNumber = (encodedTrack % 1000).takeIf { it > 0 },
                                artworkUri = localAudioArtworkUri(audioUri, modified.takeIf { it > 0 }),
                                dateModifiedMillis = scanModified.takeIf { it > 0 },
                                discNumber = (encodedTrack / 1000).takeIf { it > 0 },
                                genre = text(MediaStore.Audio.Media.GENRE),
                            ),
                            audioUri,
                            audioFile,
                            folder,
                        )
                }
            }
            ScanResult(changed, found, presentUris, eligibleUris)
        }

    @OptIn(UnstableApi::class)
    private suspend fun readEmbeddedTags(pending: PendingTrack): LocalTrack {
        val tags = mutableMapOf<String, String>()
        try {
            MetadataRetriever.Builder(context, MediaItem.fromUri(pending.audioUri)).build().use { retriever ->
                val groups = runInterruptible { retriever.retrieveTrackGroups().get(2, TimeUnit.SECONDS) }
                for (groupIndex in 0 until groups.length) {
                    val group = groups[groupIndex]
                    for (trackIndex in 0 until group.length) {
                        val format = group.getFormat(trackIndex)
                        if (format.sampleMimeType?.startsWith("audio/") != true) continue
                        val metadata = format.metadata ?: continue
                        for (index in 0 until minOf(metadata.length(), 256)) {
                            when (val entry = metadata[index]) {
                                is VorbisComment -> tags[entry.key.lowercase()] = entry.value
                                is TextInformationFrame -> {
                                    entry.values.firstOrNull()?.let { tags[(entry.description ?: entry.id).lowercase()] = it }
                                }
                                is CommentFrame -> tags[entry.description.lowercase()] = entry.text
                                is InternalFrame -> tags[entry.description.lowercase()] = entry.text
                                is MdtaMetadataEntry -> {
                                    if (entry.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_STRING &&
                                        entry.value.size <= MAX_LOCAL_LYRICS_LENGTH
                                    ) {
                                        val key = entry.key.lowercase().removePrefix("com.apple.quicktime.")
                                        tags[key] = entry.value.toString(Charsets.UTF_8)
                                    }
                                }
                                is BinaryFrame -> {
                                    if (entry.id == "USLT" || entry.id == "ULT") {
                                        decodeUnsynchronizedLyrics(entry.data)?.let { tags["lyrics"] = it }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The MediaStore fields remain useful when an extractor cannot read an optional tag.
        }
        fun tag(vararg keys: String): String? = keys.firstNotNullOfOrNull { tags[it]?.trim()?.takeIf(String::isNotEmpty) }
        return pending.track.copy(
            albumArtist = tag("albumartist", "album_artist", "tpe2") ?: pending.track.albumArtist,
            discNumber = parseLocalTrackNumber(tag("discnumber", "tpos")) ?: pending.track.discNumber,
            trackNumber = parseLocalTrackNumber(tag("tracknumber", "trck")) ?: pending.track.trackNumber,
            genre = tag("genre", "tcon") ?: pending.track.genre,
            replayGainTrackDb = parseLocalReplayGain(tag("replaygain_track_gain")),
            replayGainAlbumDb = parseLocalReplayGain(tag("replaygain_album_gain")),
            iTunNorm = tag("itunnorm"),
            lyrics = pending.audioFile?.let(::findSidecarLyrics)?.let(::readSidecarLyrics)
                ?: tag("syncedlyrics", "lyrics", "unsyncedlyrics", "uslt"),
        )
    }

    private companion object {
        val EXTRA_SUPPORTED_AUDIO_MIMES = setOf("application/ogg", "application/x-flac")
    }
}

private data class AndroidScanFilters(
    val includes: List<AndroidScanFolder>,
    val excludes: List<AndroidScanFolder>,
    val minimumDurationMs: Long,
) {
    fun allows(folder: AndroidScanFolder, durationMs: Long): Boolean =
        durationMs >= minimumDurationMs && excludes.none { it.contains(folder) } &&
            (includes.isEmpty() || includes.any { it.contains(folder) })
}

private fun readFolderFilters(): AndroidScanFilters {
    val settings = Settings.shared
    return AndroidScanFilters(
        settings.localMusicIncludeFolders.lineSequence().mapNotNull(::androidScanFolder).toList(),
        settings.localMusicExcludeFolders.lineSequence().mapNotNull(::androidScanFolder).toList(),
        settings.localMusicMinDurationSeconds.coerceAtLeast(0) * 1000L,
    )
}

internal data class AndroidScanFolder(val volume: String?, val relativePath: String) {
    fun contains(folder: AndroidScanFolder): Boolean =
        (volume == null || volume.equals(folder.volume, ignoreCase = true)) &&
            (relativePath.isEmpty() || relativePath.equals(folder.relativePath, ignoreCase = true) ||
                folder.relativePath.startsWith("$relativePath/", ignoreCase = true))
}

internal fun androidScanFolder(raw: String): AndroidScanFolder? {
    val path = raw.trim().replace('\\', '/').trimEnd('/').takeIf(String::isNotEmpty) ?: return null
    if (path.startsWith("content://", ignoreCase = true)) {
        val uri = Uri.parse(path)
        if (uri.authority != "com.android.externalstorage.documents" || !DocumentsContract.isTreeUri(uri)) return null
        return runCatching { androidScanFolder(DocumentsContract.getTreeDocumentId(uri)) }.getOrNull()
    }
    val primaryPaths = listOf("/sdcard", "/storage/self/primary", "/mnt/sdcard")
    primaryPaths.firstOrNull { path == it || path.startsWith("$it/") }?.let { prefix ->
        return AndroidScanFolder("primary", path.removePrefix(prefix).trim('/'))
    }
    if (path.startsWith("/storage/emulated/")) {
        val pathInVolume = path.removePrefix("/storage/emulated/").substringAfter('/', "")
        return AndroidScanFolder("primary", pathInVolume)
    }
    if (path.startsWith("/storage/")) {
        val pathInVolume = path.removePrefix("/storage/")
        return AndroidScanFolder(pathInVolume.substringBefore('/').androidVolume(), pathInVolume.substringAfter('/', ""))
    }
    val volume = path.substringBefore(':').takeIf { ':' in path && '/' !in it }
    return AndroidScanFolder(volume?.androidVolume(), path.substringAfter(':', path).trim('/'))
}

private fun String.androidVolume(): String =
    if (equals("external_primary", ignoreCase = true) || equals("primary", ignoreCase = true)) "primary" else this

private inline fun <T> queryOptional(query: () -> T): T? =
    try {
        query()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SecurityException) {
        null
    }

private fun findSidecarLyrics(audio: File): File? =
    runCatching {
        listOf("lrc", "LRC").firstNotNullOfOrNull { extension ->
            audio.resolveSibling("${audio.nameWithoutExtension}.$extension").takeIf { it.isFile && it.canRead() }
        }
    }.getOrNull()

private fun readSidecarLyrics(file: File): String? =
    runCatching {
        file.inputStream().use { stream ->
            val buffer = ByteArray(MAX_LOCAL_LYRICS_LENGTH + 1)
            var size = 0
            while (size < buffer.size) {
                val count = stream.read(buffer, size, buffer.size - size)
                if (count <= 0) break
                size += count
            }
            if (size > MAX_LOCAL_LYRICS_LENGTH) return@use null
            val charset =
                when {
                    size >= 2 && buffer[0] == 0xff.toByte() && buffer[1] == 0xfe.toByte() -> Charsets.UTF_16LE
                    size >= 2 && buffer[0] == 0xfe.toByte() && buffer[1] == 0xff.toByte() -> Charsets.UTF_16BE
                    else -> Charsets.UTF_8
                }
            String(buffer, 0, size, charset).removePrefix("\uFEFF").trim().takeIf(String::isNotEmpty)
        }
    }.getOrNull()

internal fun decodeUnsynchronizedLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 5..MAX_LOCAL_LYRICS_LENGTH) return null
    val charset =
        when (bytes[0].toInt()) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> return null
        }
    val terminatorLength = if (bytes[0] == 1.toByte() || bytes[0] == 2.toByte()) 2 else 1
    var offset = 4
    while (offset <= bytes.size - terminatorLength) {
        if ((0 until terminatorLength).all { bytes[offset + it] == 0.toByte() }) {
            val lyricsStart = offset + terminatorLength
            return String(bytes, lyricsStart, bytes.size - lyricsStart, charset).trim('\uFEFF', '\u0000', ' ', '\n', '\r')
                .takeIf(String::isNotEmpty)
        }
        offset += terminatorLength
    }
    return null
}

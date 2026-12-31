package com.metrolist.desktop.storage

import com.metrolist.shared.local.LocalTrack
import com.metrolist.shared.local.MAX_LOCAL_LYRICS_LENGTH
import com.metrolist.shared.local.parseLocalReplayGain
import com.metrolist.shared.local.parseLocalTrackNumber
import com.metrolist.shared.playback.ffmpeg.FFmpegFrameGrabber
import com.metrolist.shared.utils.OsUtil
import com.metrolist.shared.utils.XdgUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bytedeco.ffmpeg.avformat.AVIOInterruptCB
import org.bytedeco.ffmpeg.avformat.AVIOInterruptCB.Callback_Pointer
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVDictionaryEntry
import org.bytedeco.ffmpeg.global.avformat.AV_DISPOSITION_ATTACHED_PIC
import org.bytedeco.ffmpeg.global.avformat.avformat_alloc_context
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_find_stream_info
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_AUDIO
import org.bytedeco.ffmpeg.global.avutil.AV_DICT_IGNORE_SUFFIX
import org.bytedeco.ffmpeg.global.avutil.AV_TIME_BASE
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_get
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.javacpp.Pointer
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale

internal data class DesktopLocalMusicScan(
    val tracks: List<LocalTrack>,
    val unreadablePaths: List<String>,
    val skippedUnchangedCount: Int = 0,
    val scannedRoots: Set<Path> = emptySet(),
    val observedUris: Set<String> = emptySet(),
    val metadataReadAborted: Boolean = false,
)

internal class DesktopLocalMusicScanner(
    private val metadataParallelism: Int = 4,
    private val metadata: ((File, Job?) -> LocalTrack?)? = null,
) {
    private data class Candidate(val file: File, val uri: String, val lastModified: Long)

    suspend fun scan(
        folders: List<File>,
        minimumDurationSeconds: Int = 0,
        includesFolder: (String) -> Boolean = { true },
        shouldSkip: (uri: String, lastModifiedMillis: Long) -> Boolean = { _, _ -> false },
    ): DesktopLocalMusicScan =
        withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            val visited = mutableSetOf<Path>()
            val failures = mutableListOf<String>()
            val scannedRoots = mutableSetOf<Path>()
            val observedUris = mutableSetOf<String>()
            val candidates = mutableListOf<Candidate>()
            var skippedUnchanged = 0
            for (folder in folders.distinctBy { it.canonicalPath }) {
                context.ensureActive()
                if (!folder.isDirectory || !folder.canRead()) {
                    failures += folder.absolutePath
                    continue
                }
                val rootPath = folder.canonicalFile.toPath()
                scannedRoots.add(rootPath)
                Files.walkFileTree(
                    rootPath,
                    object : SimpleFileVisitor<Path>() {
                        override fun preVisitDirectory(
                            directory: Path,
                            attributes: BasicFileAttributes,
                        ): FileVisitResult {
                            context.ensureActive()
                            if (directory != rootPath && directory.fileName?.toString() in SKIPPED_DIRECTORIES) {
                                return FileVisitResult.SKIP_SUBTREE
                            }
                            return try {
                                if (visited.add(directory.toRealPath())) FileVisitResult.CONTINUE else FileVisitResult.SKIP_SUBTREE
                            } catch (_: IOException) {
                                failures += directory.toString()
                                FileVisitResult.SKIP_SUBTREE
                            }
                        }

                        override fun visitFile(
                            path: Path,
                            attributes: BasicFileAttributes,
                        ): FileVisitResult {
                            context.ensureActive()
                            if (!attributes.isRegularFile) return FileVisitResult.CONTINUE
                            val file = path.toFile()
                            if (file.extension.lowercase(Locale.ROOT) !in AUDIO_EXTENSIONS) return FileVisitResult.CONTINUE
                            try {
                                val canonical = file.canonicalFile
                                val uri = canonical.toURI().toASCIIString()
                                if (!includesFolder(canonical.parent) || !observedUris.add(uri)) return FileVisitResult.CONTINUE
                                val lastModified = maxOf(attributes.lastModifiedTime().toMillis(), sidecarLyrics(canonical)?.lastModified() ?: 0)
                                if (shouldSkip(uri, lastModified)) {
                                    skippedUnchanged++
                                    return FileVisitResult.CONTINUE
                                }
                                candidates += Candidate(canonical, uri, lastModified)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failures += file.absolutePath
                            }
                            return FileVisitResult.CONTINUE
                        }

                        override fun visitFileFailed(
                            path: Path,
                            error: IOException,
                        ): FileVisitResult {
                            context.ensureActive()
                            failures += path.toString()
                            return FileVisitResult.CONTINUE
                        }

                        override fun postVisitDirectory(
                            directory: Path,
                            error: IOException?,
                        ): FileVisitResult {
                            context.ensureActive()
                            if (error != null) failures += directory.toString()
                            return FileVisitResult.CONTINUE
                        }
                    },
                )
            }
            val tracks = mutableListOf<LocalTrack>()
            val worker = if (metadata == null && OsUtil.isWindows) WindowsLocalMusicMetadataWorker() else null
            try {
                if (worker != null) {
                    for (candidate in candidates) {
                        context.ensureActive()
                        try {
                            worker.read(candidate.file)?.accepted(candidate, minimumDurationSeconds)?.let(tracks::add)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: IOException) {
                            failures += candidate.file.absolutePath
                        }
                        if (worker.unavailable) break
                    }
                } else {
                    val readMetadata = metadata ?: DesktopLocalMusicMetadata()::read
                    val dispatcher = Dispatchers.IO.limitedParallelism(metadataParallelism)
                    for (batch in candidates.chunked(METADATA_BATCH_SIZE)) {
                        val results =
                            coroutineScope {
                                batch
                                    .map { candidate ->
                                        async(dispatcher) {
                                            ensureActive()
                                            try {
                                                readMetadata(candidate.file, coroutineContext[Job])
                                                    ?.accepted(candidate, minimumDurationSeconds) to null
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                null to candidate.file.absolutePath
                                            }
                                        }
                                    }.awaitAll()
                            }
                        results.forEach { (track, failedPath) ->
                            if (track != null) tracks += track
                            if (failedPath != null) failures += failedPath
                        }
                    }
                }
            } finally {
                worker?.close()
            }
            DesktopLocalMusicScan(tracks, failures.distinct(), skippedUnchanged, scannedRoots, observedUris, worker?.unavailable == true)
        }

    private fun LocalTrack.accepted(candidate: Candidate, minimumDurationSeconds: Int): LocalTrack? =
        takeIf { durationSeconds >= minimumDurationSeconds }
            ?.copy(uri = candidate.uri, dateModifiedMillis = candidate.lastModified.takeIf { it > 0 })

    companion object {
        private val SKIPPED_DIRECTORIES = setOf(".git", "node_modules")
        private const val METADATA_BATCH_SIZE = 32
        private val AUDIO_EXTENSIONS =
            setOf("mp3", "m4a", "mp4", "aac", "flac", "wav", "ogg", "opus", "wma", "aif", "aiff", "mka", "ape", "wv", "alac", "ac3", "dts")
    }
}

internal fun DesktopLocalMusicScan.confirmedMissingFiles(
    knownUris: Iterable<String>,
    includesFolder: (String) -> Boolean,
): Set<String> {
    if (metadataReadAborted) return emptySet()
    val failed = unreadablePaths.map { path ->
        val file = File(path)
        runCatching { file.canonicalFile.toPath() }.getOrElse { file.toPath().toAbsolutePath().normalize() }
    }
    return knownUris.filterTo(mutableSetOf()) { uri ->
        if (!uri.startsWith("file:") || uri in observedUris) return@filterTo false
        // Older entries can use an alias of the canonical scan root.
        val file = runCatching { File(URI(uri)).canonicalFile }.getOrNull() ?: return@filterTo false
        if (file.toURI().toASCIIString() in observedUris) return@filterTo false
        val path = file.toPath()
        val parent = path.parent ?: return@filterTo false
        scannedRoots.any { path.startsWith(it) && Files.isReadable(it) } &&
            includesFolder(parent.toString()) && failed.none { path.startsWith(it) } && Files.notExists(path)
    }
}

/** Reads local containers through the same bundled FFmpeg libraries as the player. */
internal class DesktopLocalMusicMetadata(
    private val artworkDirectory: File = File(XdgUtils.getXdgCacheHome(), "metrolist/local-artwork"),
) {
    fun read(
        file: File,
        job: Job? = null,
    ): LocalTrack? {
        FFmpegFrameGrabber.tryLoad()
        val deadline = System.nanoTime() + 10_000_000_000L
        val interrupt =
            object : Callback_Pointer() {
                override fun call(pointer: Pointer?): Int = if (job?.isActive == false || System.nanoTime() >= deadline) 1 else 0
            }
        val context = avformat_alloc_context() ?: throw IOException("Could not allocate audio metadata context")
        val options = AVDictionary(null)
        var opened = false
        try {
            context.interrupt_callback(AVIOInterruptCB().callback(interrupt))
            context.max_streams(64)
            av_dict_set(options, "protocol_whitelist", "file", 0)
            av_dict_set(options, "probesize", "1048576", 0)
            av_dict_set(options, "analyzeduration", "2000000", 0)
            if (avformat_open_input(context, file.absolutePath, null, options) < 0) {
                job?.ensureActive()
                throw IOException("Could not inspect local audio file")
            }
            opened = true
            if (avformat_find_stream_info(context, null as AVDictionary?) < 0) {
                job?.ensureActive()
                throw IOException("Could not read local audio streams")
            }
            job?.ensureActive()
            val audio =
                (0 until context.nb_streams())
                    .map { context.streams(it) }
                    .firstOrNull { it.codecpar().codec_type() == AVMEDIA_TYPE_AUDIO } ?: return null
            val tags = readTags(context.metadata()) + readTags(audio.metadata())

            fun tag(vararg names: String): String? = names.firstNotNullOfOrNull { tags[it]?.trim()?.takeIf(String::isNotBlank) }
            val lrc = sidecarLyrics(file)
            val cover =
                (0 until context.nb_streams())
                    .asSequence()
                    .map { context.streams(it) }
                    .firstOrNull { it.disposition() and AV_DISPOSITION_ATTACHED_PIC != 0 }
                    ?.attached_pic()
                    ?.let { packet ->
                        if (packet.size() !in 1..10_485_760) return@let null
                        val bytes = ByteArray(packet.size())
                        packet.data().get(bytes)
                        storeArtwork(bytes)
                    } ?: sidecarArtwork(file.parentFile)
            return LocalTrack(
                uri = file.toURI().toASCIIString(),
                title = tag("title") ?: file.nameWithoutExtension.ifBlank { file.name },
                artist = tag("artist"),
                album = tag("album"),
                year = tag("date", "year")?.take(4)?.toIntOrNull(),
                trackNumber = parseLocalTrackNumber(tag("track", "tracknumber")),
                durationSeconds = (context.duration() / AV_TIME_BASE).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
                artworkUri = cover?.toURI()?.toASCIIString(),
                dateModifiedMillis = maxOf(file.lastModified(), lrc?.lastModified() ?: 0L).takeIf { it > 0 },
                albumArtist = tag("album_artist", "albumartist"),
                discNumber = parseLocalTrackNumber(tag("disc", "discnumber", "disc_number")),
                genre = tag("genre"),
                replayGainTrackDb = parseLocalReplayGain(tag("replaygain_track_gain")),
                replayGainAlbumDb = parseLocalReplayGain(tag("replaygain_album_gain")),
                iTunNorm = tag("itunnorm"),
                lyrics = lrc?.let(::readSidecarLyrics)
                    ?: tag("syncedlyrics", "lyrics", "unsyncedlyrics", "uslt")
                    ?: tags.entries.firstOrNull { it.key.startsWith("lyrics-") }?.value,
            )
        } finally {
            av_dict_free(options)
            if (opened) avformat_close_input(context)
            context.close()
            interrupt.close()
        }
    }

    private fun readTags(dictionary: AVDictionary?): Map<String, String> {
        if (dictionary == null || dictionary.isNull) return emptyMap()
        val tags = mutableMapOf<String, String>()
        var entry: AVDictionaryEntry? = null
        repeat(256) {
            entry = av_dict_get(dictionary, "", entry, AV_DICT_IGNORE_SUFFIX)
            if (entry == null || entry!!.isNull) return tags
            tags[entry!!.key().string.lowercase(Locale.ROOT)] = entry!!.value().string
        }
        return tags
    }

    private fun storeArtwork(bytes: ByteArray): File? {
        val extension =
            when {
                bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "jpg"

                bytes.size >= 8 &&
                    bytes
                        .copyOfRange(
                            0,
                            8,
                        ).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
                -> "png"

                else -> return null
            }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        var temporary: Path? = null
        return try {
            if (!artworkDirectory.mkdirs() && !artworkDirectory.isDirectory) return null
            val destination = File(artworkDirectory, "$digest.$extension")
            if (destination.isFile && destination.length() == bytes.size.toLong()) return destination
            temporary = Files.createTempFile(artworkDirectory.toPath(), "cover-", ".tmp")
            Files.write(temporary, bytes)
            try {
                Files.move(temporary, destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            destination
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            temporary?.let {
                try {
                    Files.deleteIfExists(it)
                } catch (_: IOException) {
                } catch (_: SecurityException) {
                }
            }
        }
    }

    private fun sidecarArtwork(folder: File): File? =
        folder.listFiles()?.firstOrNull {
            it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("jpg", "jpeg", "png", "webp") &&
                it.nameWithoutExtension.lowercase(Locale.ROOT) in setOf("cover", "folder", "front", "album")
        }
}

private fun sidecarLyrics(file: File): File? =
    listOf("lrc", "LRC").firstNotNullOfOrNull { extension ->
        file.resolveSibling("${file.nameWithoutExtension}.$extension").takeIf(File::isFile)
    }

private fun readSidecarLyrics(file: File): String? =
    runCatching {
        file.inputStream().use { stream ->
            val bytes = stream.readNBytes(MAX_LOCAL_LYRICS_LENGTH + 1)
            if (bytes.size > MAX_LOCAL_LYRICS_LENGTH) return@use null
            val text =
                when {
                    bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> bytes.toString(Charsets.UTF_16LE)
                    bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> bytes.toString(Charsets.UTF_16BE)
                    else -> bytes.toString(Charsets.UTF_8)
                }
            text.removePrefix("\uFEFF").trim().takeIf(String::isNotEmpty)
        }
    }.getOrNull()

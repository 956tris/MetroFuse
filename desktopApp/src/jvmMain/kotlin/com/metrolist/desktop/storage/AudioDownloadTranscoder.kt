package com.metrolist.desktop.storage

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.ffmpeg.FFmpegFrameGrabber
import com.metrolist.shared.playback.ffmpeg.FFmpegLogCallback
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.bytedeco.ffmpeg.avcodec.AVCodec
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avformat.AVIOInterruptCB
import org.bytedeco.ffmpeg.avformat.AVOutputFormat
import org.bytedeco.ffmpeg.avformat.AVStream
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_FLAG_GLOBAL_HEADER
import org.bytedeco.ffmpeg.global.avcodec.AV_PKT_FLAG_CORRUPT
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_rescale_ts
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_encoder_by_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_get_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_parameters_from_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_packet
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_frame
import org.bytedeco.ffmpeg.global.avformat.AVFMT_GLOBALHEADER
import org.bytedeco.ffmpeg.global.avformat.AVIO_FLAG_WRITE
import org.bytedeco.ffmpeg.global.avformat.AV_DISPOSITION_ATTACHED_PIC
import org.bytedeco.ffmpeg.global.avformat.av_read_frame
import org.bytedeco.ffmpeg.global.avformat.av_interleaved_write_frame
import org.bytedeco.ffmpeg.global.avformat.av_write_trailer
import org.bytedeco.ffmpeg.global.avformat.avformat_alloc_output_context2
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_find_stream_info
import org.bytedeco.ffmpeg.global.avformat.avformat_free_context
import org.bytedeco.ffmpeg.global.avformat.avformat_new_stream
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avformat.avformat_write_header
import org.bytedeco.ffmpeg.global.avformat.avio_closep
import org.bytedeco.ffmpeg.global.avformat.avio_open2
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EAGAIN
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.ffmpeg.global.avutil.AV_LOG_WARNING
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_AUDIO
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_VIDEO
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLTP
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_copy
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_default
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_get
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_frame_get_buffer
import org.bytedeco.ffmpeg.global.avutil.av_frame_make_writable
import org.bytedeco.ffmpeg.global.avutil.av_make_q
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.FloatPointer
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer

internal data class DesktopDownloadFormat(val extension: String, val mimeType: String, val codec: String)

internal object AudioDownloadTranscoder {
    private const val AAC_BITRATE = 192_000L
    val m4a = DesktopDownloadFormat("m4a", "audio/mp4", "aac")

    /**
     * Detects the actual audio container before publishing the unchanged source. Demuxing the
     * entire file checks packet integrity without decoding or re-encoding it.
     */
    suspend fun nativeFormat(source: File, mp4Only: Boolean = false): DesktopDownloadFormat? {
        val context = currentCoroutineContext()
        context.ensureActive()
        FFmpegFrameGrabber.tryLoad()
        val input = AVFormatContext(null)
        val options = AVDictionary(null)
        val packet = av_packet_alloc()
        try {
            av_dict_set(options, "protocol_whitelist", "file", 0)
            if (avformat_open_input(input, source.path, null, options) < 0 || avformat_find_stream_info(input, null as AVDictionary?) < 0) {
                throw IOException("Downloaded file does not contain readable audio")
            }
            val streams = (0 until input.nb_streams()).map { input.streams(it) }
            val audio = streams.firstOrNull { it.codecpar().codec_type() == AVMEDIA_TYPE_AUDIO }
                ?: throw IOException("Downloaded file contains no audio stream")
            if (streams.any { it.codecpar().codec_type() == AVMEDIA_TYPE_VIDEO && it.disposition() and AV_DISPOSITION_ATTACHED_PIC == 0 }) {
                return null
            }
            val codec = avcodec_get_name(audio.codecpar().codec_id())?.string ?: return null
            val format = when (input.iformat().name().string.substringBefore(',')) {
                "mov" -> {
                    val brand = av_dict_get(input.metadata(), "major_brand", null, 0)?.value()?.string?.trim()
                    if (codec in setOf("aac", "alac") && !brand.isNullOrEmpty() && brand != "qt") m4a.copy(codec = codec) else null
                }
                "matroska" -> when (ebmlDocType(source)) {
                    "webm" -> DesktopDownloadFormat("webm", "audio/webm", codec)
                    "matroska" -> DesktopDownloadFormat("mka", "audio/x-matroska", codec)
                    else -> null
                }
                "ogg" -> if (codec == "opus") DesktopDownloadFormat("opus", "audio/ogg", codec) else DesktopDownloadFormat("ogg", "audio/ogg", codec)
                "aac" -> DesktopDownloadFormat("aac", "audio/aac", codec)
                "flac" -> DesktopDownloadFormat("flac", "audio/flac", codec)
                "mp3" -> DesktopDownloadFormat("mp3", "audio/mpeg", codec)
                "wav" -> DesktopDownloadFormat("wav", "audio/wav", codec)
                else -> null
            } ?: return null
            if (mp4Only && format.extension != m4a.extension) return null
            var hasAudio = false
            while (true) {
                context.ensureActive()
                val result = av_read_frame(input, packet)
                if (result == AVERROR_EOF) break
                if (result < 0 || packet.flags() and AV_PKT_FLAG_CORRUPT != 0) throw IOException("Downloaded audio contains corrupt packets")
                if (packet.stream_index() == audio.index() && packet.size() > 0) hasAudio = true
                av_packet_unref(packet)
            }
            if (!hasAudio) throw IOException("Downloaded file contains no audio packets")
            return format
        } finally {
            av_packet_free(packet)
            av_dict_free(options)
            if (!input.isNull) avformat_close_input(input)
        }
    }

    // FFmpeg uses the same demuxer for Matroska and WebM, so read the EBML document type.
    private fun ebmlDocType(source: File): String? =
        runCatching {
            DataInputStream(source.inputStream().buffered()).use { input ->
                if (input.readEbmlInteger(true) != 0x1a45dfa3L) return@use null
                val length = input.readEbmlInteger(false)
                if (length !in 1..4096) return@use null
                val header = ByteArray(length.toInt()).also(input::readFully)
                val elements = DataInputStream(ByteArrayInputStream(header))
                while (elements.available() > 0) {
                    val id = elements.readEbmlInteger(true)
                    val size = elements.readEbmlInteger(false)
                    if (size !in 0..elements.available().toLong()) return@use null
                    if (id == 0x4282L && size in 1..16) return@use ByteArray(size.toInt()).also(elements::readFully).decodeToString()
                    elements.skipNBytes(size)
                }
                null
            }
        }.getOrNull()

    private fun DataInputStream.readEbmlInteger(keepMarker: Boolean): Long {
        val first = readUnsignedByte()
        require(first != 0)
        val length = Integer.numberOfLeadingZeros(first) - 23
        var value = (if (keepMarker) first else first and (0xff ushr length)).toLong()
        repeat(length - 1) { value = (value shl 8) or readUnsignedByte().toLong() }
        return value
    }

    suspend fun transcodeToM4a(
        source: File,
        destination: File,
        song: SongItem,
        onProgress: (Float) -> Unit = {},
    ) {
        val context = currentCoroutineContext()
        context.ensureActive()
        FFmpegLogCallback.set()
        FFmpegLogCallback.setLevel(AV_LOG_WARNING)
        val temp = File(destination.parentFile, ".${destination.name}.${System.nanoTime()}.tmp.m4a")
        val grabber = FFmpegFrameGrabber(source).apply { sampleFormat = AV_SAMPLE_FMT_FLTP }
        var grabberStarted = false
        var encoder: AacM4aEncoder? = null
        try {
            grabber.start()
            grabberStarted = true
            val sampleRate = grabber.sampleRate.takeIf { it > 0 } ?: throw IOException("Audio sample rate is unavailable")
            val channels = grabber.audioChannels.takeIf { it > 0 } ?: throw IOException("Audio channel count is unavailable")
            val durationMicros = grabber.getLengthInTime().takeIf { it > 0 }

            encoder = AacM4aEncoder(temp, sampleRate, channels, metadata(song))
            while (true) {
                context.ensureActive()
                val frame = grabber.grabSamples() ?: break
                val planes = frame.samples ?: continue
                encoder.write(Array(channels) { planes[it] as FloatBuffer })
                val progress = durationMicros?.let { (grabber.timestamp.toFloat() / it).coerceIn(0f, 1f) } ?: 0f
                onProgress(progress)
            }
            encoder.finish()
            encoder.close()
            encoder = null
            context.ensureActive()
            check(DownloadManager.promoteTempFile(temp, destination, minimumBytes = 1024)) {
                "Failed to finalize M4A download"
            }
            onProgress(1f)
        } finally {
            runCatching { encoder?.close() }
            if (grabberStarted) {
                runCatching { grabber.stop() }
            }
            runCatching { grabber.release() }
            temp.delete()
        }
    }

    private fun metadata(song: SongItem): Map<String, String> =
        buildMap {
            put("title", song.title)
            song.artists
                .joinToString(", ") { it.name }
                .takeIf(String::isNotBlank)
                ?.let { put("artist", it) }
            song.album
                ?.name
                ?.takeIf(String::isNotBlank)
                ?.let { put("album", it) }
            song.year?.let { put("date", it.toString()) }
            song.genre?.takeIf(String::isNotBlank)?.let { put("genre", it) }
            song.trackNumber?.let { track ->
                put("track", song.totalTrackCount?.let { "$track/$it" } ?: track.toString())
            }
            val origin = "https://music.youtube.com/watch?v=${song.id}"
            put("comment", origin)
            put("purl", origin)
        }

    private class AacM4aEncoder(
        file: File,
        sampleRate: Int,
        private val channels: Int,
        metadata: Map<String, String>,
    ) : AutoCloseable {
        private val format = AVFormatContext(null)
        private val codec: AVCodecContext
        private val stream: AVStream
        private val frame: AVFrame = av_frame_alloc()
        private val packet: AVPacket = av_packet_alloc()
        private val frameSize: Int

        private val pending = Array(channels) { FloatArray(0) }
        private var pendingCount = 0
        private var nextPts = 0L
        private var closed = false

        init {
            val encoder = avcodec_find_encoder_by_name("aac")
            codec = avcodec_alloc_context3(encoder)
            try {
                if (encoder == null || encoder.isNull) throw IOException("AAC encoder is unavailable")
                ffmpeg(avformat_alloc_output_context2(format, null as AVOutputFormat?, "ipod", file.path), "create the M4A muxer")
                codec.sample_fmt(AV_SAMPLE_FMT_FLTP)
                codec.sample_rate(sampleRate)
                codec.bit_rate(AAC_BITRATE)
                codec.time_base(av_make_q(1, sampleRate))
                av_channel_layout_default(codec.ch_layout(), channels)
                if (format.oformat().flags() and AVFMT_GLOBALHEADER != 0) {
                    codec.flags(codec.flags() or AV_CODEC_FLAG_GLOBAL_HEADER)
                }
                ffmpeg(avcodec_open2(codec, encoder, null as AVDictionary?), "open the AAC encoder")
                frameSize = codec.frame_size()
                stream = avformat_new_stream(format, null as AVCodec?) ?: throw IOException("Could not create the audio stream")
                stream.time_base(codec.time_base())
                ffmpeg(avcodec_parameters_from_context(stream.codecpar(), codec), "configure the audio stream")

                val tags = AVDictionary(null)
                metadata.forEach { (key, value) -> av_dict_set(tags, BytePointer(key, "UTF-8"), BytePointer(value, "UTF-8"), 0) }
                format.metadata(tags)

                val io = AVIOContext(null)
                ffmpeg(avio_open2(io, file.path, AVIO_FLAG_WRITE, null as AVIOInterruptCB?, null as AVDictionary?), "open ${file.name}")
                format.pb(io)
                ffmpeg(avformat_write_header(format, null as AVDictionary?), "write the M4A header")

                frame.format(AV_SAMPLE_FMT_FLTP)
                frame.sample_rate(sampleRate)
                av_channel_layout_copy(frame.ch_layout(), codec.ch_layout())
                frame.nb_samples(frameSize)
                ffmpeg(av_frame_get_buffer(frame, 0), "allocate an audio frame")
            } catch (error: Throwable) {
                close()
                throw error
            }
        }

        fun write(planes: Array<FloatBuffer>) {
            val count = planes[0].remaining()
            for (channel in 0 until channels) {
                val buffer = pending[channel]
                val grown = if (buffer.size < pendingCount + count) buffer.copyOf(pendingCount + count) else buffer
                planes[channel].duplicate().get(grown, pendingCount, count)
                pending[channel] = grown
            }
            pendingCount += count
            var offset = 0
            while (pendingCount - offset >= frameSize) {
                encode(offset, frameSize)
                offset += frameSize
            }
            if (offset > 0) {
                for (channel in 0 until channels) {
                    pending[channel].copyInto(pending[channel], 0, offset, pendingCount)
                }
                pendingCount -= offset
            }
        }

        fun finish() {
            // The AAC encoder accepts a shorter final frame.
            if (pendingCount > 0) encode(0, pendingCount)
            pendingCount = 0
            drain(null)
            ffmpeg(av_write_trailer(format), "finish the M4A file")
        }

        private fun encode(
            offset: Int,
            samples: Int,
        ) {
            ffmpeg(av_frame_make_writable(frame), "reuse the audio frame")
            frame.nb_samples(samples)
            for (channel in 0 until channels) {
                FloatPointer(frame.data(channel)).put(pending[channel], offset, samples)
            }
            frame.pts(nextPts)
            nextPts += samples
            drain(frame)
        }

        private fun drain(input: AVFrame?) {
            ffmpeg(avcodec_send_frame(codec, input), "encode audio")
            while (true) {
                val result = avcodec_receive_packet(codec, packet)
                if (result == AVERROR_EAGAIN() || result == AVERROR_EOF) return
                ffmpeg(result, "receive an AAC packet")
                av_packet_rescale_ts(packet, codec.time_base(), stream.time_base())
                packet.stream_index(stream.index())
                ffmpeg(av_interleaved_write_frame(format, packet), "write an AAC packet")
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            av_packet_free(packet)
            av_frame_free(frame)
            avcodec_free_context(codec)
            if (!format.isNull) {
                format.pb()?.takeUnless { it.isNull }?.let { avio_closep(it) }
                avformat_free_context(format)
            }
        }

        private fun ffmpeg(
            result: Int,
            action: String,
        ) {
            if (result < 0) throw IOException("Could not $action (FFmpeg error $result)")
        }
    }
}

package com.metrolist.desktop.storage

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.desktop.utils.prepareDesktopRelaunch
import com.metrolist.desktop.utils.withJvmErrorFile
import com.metrolist.shared.local.LocalTrack
import com.metrolist.shared.local.normalizedLocalLyrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class WindowsLocalMusicMetadataWorker(
    private val startTimeoutMs: Long = 20_000,
    private val probeTimeoutMs: Long = 15_000,
    private val start: (File) -> LocalMetadataConnection = { startLocalMetadataProcess(it) },
) : Closeable {
    private var crashDirectory: File? = null
    private var connection: LocalMetadataConnection? = null
    private var consecutiveFailures = 0
    var unavailable = false
        private set

    suspend fun read(file: File): LocalTrack? {
        if (unavailable) throw IOException("Local metadata worker is unavailable")
        if (connection == null) {
            try {
                withTimeoutOrNull(startTimeoutMs) {
                    runInterruptible(Dispatchers.IO) {
                        val directory = crashDirectory ?: Files.createTempDirectory("metrofuse-local-metadata-").toFile()
                            .also { crashDirectory = it }
                        connection = start(directory)
                    }
                    true
                } ?: throw IOException("Local metadata worker did not start in time")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                unavailable = true
                discardConnection()
                AppLogger.warning("LocalMusic", "Could not start isolated metadata reader", failure)
                throw IOException("Could not start local metadata worker", failure)
            }
        }

        val reply =
            try {
                withTimeoutOrNull(probeTimeoutMs) {
                    runInterruptible(Dispatchers.IO) { checkNotNull(connection).probe(file) }
                } ?: throw IOException("Local metadata worker timed out")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                discardConnection()
                unavailable = ++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES
                AppLogger.warning("LocalMusic", "Isolated metadata reader stopped while scanning a file", failure)
                throw IOException("Local metadata worker could not complete the probe", failure)
            }

        consecutiveFailures = 0
        return when (reply) {
            LocalMetadataReply.NoAudio -> null
            LocalMetadataReply.FileError -> throw IOException("Could not inspect local audio file")
            is LocalMetadataReply.Track -> reply.track
        }
    }

    private fun discardConnection() {
        val previous = connection
        connection = null
        runCatching { previous?.close() }
    }

    override fun close() {
        discardConnection()
        runCatching { crashDirectory?.deleteRecursively() }
    }

    private companion object {
        const val MAX_CONSECUTIVE_FAILURES = 3
    }
}

internal interface LocalMetadataConnection : Closeable {
    fun probe(file: File): LocalMetadataReply
}

internal sealed interface LocalMetadataReply {
    data object NoAudio : LocalMetadataReply
    data object FileError : LocalMetadataReply
    data class Track(val track: LocalTrack) : LocalMetadataReply
}

internal const val LOCAL_METADATA_WORKER_ARGUMENT = "--local-metadata-worker"
private const val WORKER_TOKEN_ENV = "METROFUSE_LOCAL_METADATA_WORKER_TOKEN"
private const val MAX_FRAME_BYTES = 2 * 1024 * 1024
private const val NO_AUDIO = -1
private const val FILE_ERROR = -2
private const val WORKER_HOST = "127.0.0.1"

internal fun startLocalMetadataProcess(
    crashDirectory: File,
    executable: String? = System.getProperty("jpackage.app-path")?.takeIf(String::isNotBlank),
    environmentOverrides: Map<String, String> = emptyMap(),
    onAuthenticated: (ProcessHandle) -> Unit = {},
): LocalMetadataConnection {
    val command =
        if (executable != null) {
            listOf(executable)
        } else {
            val java = File(System.getProperty("java.home"), "bin/java.exe").path
            val classPath = System.getProperty("java.class.path")
                .split(File.pathSeparator)
                .joinToString(File.pathSeparator) { File(it).absolutePath }
            // The development classpath can exceed the Windows command-line length limit.
            val args = File(crashDirectory, "java-args.txt")
            val escapedClassPath = classPath.replace("\\", "\\\\").replace("\"", "\\\"")
            args.writeText("-cp\n\"$escapedClassPath\"\n${LocalMetadataWorkerMain::class.java.name}\n", Charset.defaultCharset())
            listOf(java, "@${args.absolutePath}")
        }
    return ServerSocketChannel.open().use { listener ->
        listener.bind(InetSocketAddress(WORKER_HOST, 0))
        val address = listener.localAddress as InetSocketAddress
        val token = UUID.randomUUID().toString()
        val process =
            ProcessBuilder(command + listOf(LOCAL_METADATA_WORKER_ARGUMENT, address.port.toString(), ProcessHandle.current().pid().toString()))
                .prepareDesktopRelaunch()
                .withJvmErrorFile(crashDirectory)
                .apply {
                    val environment = environment()
                    environment.putAll(environmentOverrides)
                    environment[WORKER_TOKEN_ENV] = token
                    environment["_JAVA_OPTIONS"] =
                        listOfNotNull(environment["_JAVA_OPTIONS"], "-Djava.awt.headless=true -Xms24m -Xmx192m -XX:ActiveProcessorCount=2")
                            .joinToString(" ")
                }.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .directory(crashDirectory)
                .start()
        var connected = false
        var authenticatedWorker: ProcessHandle? = null
        try {
            process.onExit().thenRun { runCatching { listener.close() } }
            // The GUI jpackage launcher need not expose usable standard streams.
            val socket = listener.accept()
            try {
                val channel = LocalMetadataChannel(socket)
                if (channel.readText() != token) throw IOException("Invalid local metadata worker token")
                val pid = channel.readText().toLongOrNull() ?: throw IOException("Invalid local metadata worker PID")
                val worker =
                    if (pid == process.pid()) {
                        process.toHandle()
                    } else {
                        process.descendants().use { children ->
                            children.filter { it.pid() == pid }.findFirst()
                                .orElseThrow { IOException("Unrecognized local metadata worker process") }
                        }
                    }
                authenticatedWorker = worker
                onAuthenticated(worker)
                val connection =
                    object : LocalMetadataConnection {
                        override fun probe(file: File): LocalMetadataReply {
                            channel.writeText(file.absolutePath)
                            return channel.readReply()
                        }

                        override fun close() {
                            try {
                                channel.close()
                            } finally {
                                stopLocalMetadataProcess(process, worker, allowCleanExit = true)
                            }
                        }
                    }
                connected = true
                connection
            } finally {
                if (!connected) socket.close()
            }
        } catch (failure: IOException) {
            if (!process.isAlive) throw IOException("Local metadata worker exited with code ${process.exitValue()}", failure)
            throw failure
        } finally {
            if (!connected) stopLocalMetadataProcess(process, authenticatedWorker)
        }
    }
}

private fun stopLocalMetadataProcess(process: Process, worker: ProcessHandle?, allowCleanExit: Boolean = false) {
    if (allowCleanExit && !Thread.currentThread().isInterrupted &&
        process.waitFor(250, TimeUnit.MILLISECONDS) && worker?.isAlive != true
    ) {
        return
    }
    val children = process.descendants().use { it.toList() }
    (children.asReversed() + listOfNotNull(worker)).distinct().forEach {
        if (it.isAlive) it.destroyForcibly()
    }
    if (process.isAlive) process.destroyForcibly()
    if (!Thread.currentThread().isInterrupted) process.waitFor(2, TimeUnit.SECONDS)
}

internal object LocalMetadataWorkerMain {
    @JvmStatic
    fun main(args: Array<String>) {
        runLocalMetadataWorkerMode(args)
    }
}

internal fun runLocalMetadataWorkerMode(
    args: Array<String>,
    token: String? = null,
    runWorker: (Int, Long, String) -> Unit = ::runLocalMetadataWorker,
): Boolean {
    if (args.firstOrNull() != LOCAL_METADATA_WORKER_ARGUMENT) return false
    val port = args.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
    val parentPid = args.getOrNull(2)?.toLongOrNull()?.takeIf { it > 0 }
    val workerToken = token ?: System.getenv(WORKER_TOKEN_ENV)
    if (args.size == 3 && port != null && parentPid != null && !workerToken.isNullOrBlank()) {
        runWorker(port, parentPid, workerToken)
    }
    return true
}

private fun runLocalMetadataWorker(port: Int, parentPid: Long, token: String) {
    val parent = ProcessHandle.of(parentPid).orElse(null) ?: return
    parent.onExit().thenRun { Runtime.getRuntime().halt(0) }
    val metadata = DesktopLocalMusicMetadata()
    try {
        LocalMetadataChannel(SocketChannel.open(InetSocketAddress(WORKER_HOST, port))).use { channel ->
            channel.writeText(token)
            channel.writeText(ProcessHandle.current().pid().toString())
            while (true) {
                val file = File(channel.readText())
                val reply =
                    try {
                        metadata.read(file)?.let { LocalMetadataReply.Track(it) } ?: LocalMetadataReply.NoAudio
                    } catch (_: IOException) {
                        LocalMetadataReply.FileError
                    }
                channel.writeReply(reply)
            }
        }
    } catch (_: IOException) {
        // A closed connection ends the scan, including cancellation and parent shutdown.
    }
}

private class LocalMetadataChannel(private val socket: SocketChannel) : Closeable {
    private val input = DataInputStream(BufferedInputStream(Channels.newInputStream(socket)))
    private val output = DataOutputStream(BufferedOutputStream(Channels.newOutputStream(socket)))

    init {
        socket.socket().tcpNoDelay = true
    }

    fun readText(): String = input.readLocalMetadataText()

    fun writeText(text: String) {
        val bytes = text.encodeToByteArray()
        if (bytes.size > MAX_FRAME_BYTES) throw IOException("Local metadata frame is too large")
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    fun readReply(): LocalMetadataReply = input.readLocalMetadataReply()

    fun writeReply(reply: LocalMetadataReply) = output.writeLocalMetadataReply(reply)

    override fun close() = socket.close()
}

private fun DataInputStream.readLocalMetadataText(size: Int = readInt()): String {
    if (size !in 0..MAX_FRAME_BYTES) throw IOException("Invalid local metadata frame")
    return readNBytes(size).also { if (it.size != size) throw EOFException() }.decodeToString()
}

internal fun DataInputStream.readLocalMetadataReply(): LocalMetadataReply =
    when (val size = readInt()) {
        NO_AUDIO -> LocalMetadataReply.NoAudio
        FILE_ERROR -> LocalMetadataReply.FileError
        else -> LocalMetadataReply.Track(Json.decodeFromString(LocalTrack.serializer(), readLocalMetadataText(size)))
    }

@OptIn(ExperimentalSerializationApi::class)
internal fun DataOutputStream.writeLocalMetadataReply(reply: LocalMetadataReply) {
    when (reply) {
        LocalMetadataReply.NoAudio -> writeInt(NO_AUDIO)
        LocalMetadataReply.FileError -> writeInt(FILE_ERROR)
        is LocalMetadataReply.Track -> {
            val track = reply.track.copy(lyrics = normalizedLocalLyrics(reply.track.lyrics))
            val payload = LocalMetadataPayload()
            try {
                Json.encodeToStream(LocalTrack.serializer(), track, payload)
            } catch (_: LocalMetadataPayloadTooLarge) {
                writeInt(FILE_ERROR)
                flush()
                return
            }
            writeInt(payload.size())
            payload.writeTo(this)
        }
    }
    flush()
}

private class LocalMetadataPayloadTooLarge : IOException()

private class LocalMetadataPayload : ByteArrayOutputStream(1024) {
    override fun write(value: Int) {
        reserve(1)
        super.write(value)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        reserve(length)
        super.write(bytes, offset, length)
    }

    private fun reserve(length: Int) {
        if (length > MAX_FRAME_BYTES - count) throw LocalMetadataPayloadTooLarge()
        val required = count + length
        if (required > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, required).coerceAtMost(MAX_FRAME_BYTES))
    }
}

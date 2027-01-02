package dev.metrofuse.runtime

import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.wasm.Parser
import com.dylibso.chicory.wasm.types.ExternalType
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM / ART sandboxed WebAssembly host manager backed by Chicory.
 * Runs inside both Android and Desktop with zero native JNI libraries.
 */
class PluginWasmManager(
    private val pluginDir: File,
) {
    private class LoadedModule(
        val instance: Instance,
        val functionExports: List<String>,
    )

    private val modules = ConcurrentHashMap<String, LoadedModule>()
    private val sequence = AtomicLong()

    fun load(relativePath: String): String {
        PackageStore.validatePath(relativePath)
        require(modules.size < MAX_INSTANCES) { "WASM instance limit ($MAX_INSTANCES) exceeded" }
        val canonicalRoot = pluginDir.canonicalPath + File.separator
        val file = File(pluginDir, relativePath)
        require(file.canonicalPath.startsWith(canonicalRoot)) { "WASM path escapes plugin directory" }
        require(file.isFile) { "WASM module not found: $relativePath" }
        require(file.length() in 8..MAX_WASM_BYTES) { "WASM module exceeds size limit ($MAX_WASM_BYTES bytes)" }
        val bytes = file.readBytes()
        require(
            bytes.size >= 8 &&
                bytes[0] == 0x00.toByte() &&
                bytes[1] == 0x61.toByte() &&
                bytes[2] == 0x73.toByte() &&
                bytes[3] == 0x6D.toByte(),
        ) { "Invalid WASM magic header" }
        val module = Parser.parse(bytes)
        val instance = Instance.builder(module).build()
        val exports = mutableListOf<String>()
        val section = module.exportSection()
        for (i in 0 until section.exportCount()) {
            val export = section.getExport(i)
            if (export.exportType() == ExternalType.FUNCTION) {
                exports += export.name()
            }
        }
        val handle = "wasm-${sequence.incrementAndGet()}"
        modules[handle] = LoadedModule(instance, exports)
        return handle
    }

    private fun requireModule(handle: String): LoadedModule =
        requireNotNull(modules[handle]) { "Unknown or disposed WASM handle: $handle" }

    fun exports(handle: String): List<String> = requireModule(handle).functionExports

    fun call(
        handle: String,
        functionName: String,
        args: List<Long>,
    ): List<Long> {
        val loaded = requireModule(handle)
        return synchronized(loaded) {
            val fn = loaded.instance.export(functionName)
            val result = if (args.isEmpty()) fn.apply() else fn.apply(*args.toLongArray())
            result?.toList().orEmpty()
        }
    }

    fun memorySize(handle: String): Int {
        val loaded = requireModule(handle)
        return synchronized(loaded) {
            loaded.instance.memory()?.pages()?.times(65_536) ?: 0
        }
    }

    fun readMemoryBase64(
        handle: String,
        offset: Int,
        length: Int,
    ): String {
        require(offset >= 0 && length in 0..MAX_MEMORY_IO_BYTES) { "Invalid WASM memory read range" }
        if (length == 0) return ""
        val loaded = requireModule(handle)
        val bytes =
            synchronized(loaded) {
                val memory = requireNotNull(loaded.instance.memory()) { "WASM module has no exported memory" }
                val total = memory.pages().toLong() * 65_536L
                require(offset.toLong() + length.toLong() <= total) { "WASM memory read out of bounds" }
                memory.readBytes(offset, length)
            }
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun writeMemoryBase64(
        handle: String,
        offset: Int,
        base64: String,
    ) {
        require(offset >= 0 && base64.length <= ((MAX_MEMORY_IO_BYTES * 4) / 3) + 16) { "Invalid WASM memory write" }
        val bytes = Base64.getDecoder().decode(base64)
        require(bytes.size <= MAX_MEMORY_IO_BYTES) { "WASM memory write exceeds limit" }
        if (bytes.isEmpty()) return
        val loaded = requireModule(handle)
        synchronized(loaded) {
            val memory = requireNotNull(loaded.instance.memory()) { "WASM module has no exported memory" }
            val total = memory.pages().toLong() * 65_536L
            require(offset.toLong() + bytes.size.toLong() <= total) { "WASM memory write out of bounds" }
            memory.write(offset, bytes)
        }
    }

    fun dispose(handle: String) {
        modules.remove(handle)
    }

    fun closeAll() {
        modules.clear()
    }

    companion object {
        const val MAX_INSTANCES = 8
        const val MAX_WASM_BYTES = 8L * 1024 * 1024
        const val MAX_MEMORY_IO_BYTES = 4 * 1024 * 1024
    }
}

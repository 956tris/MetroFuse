package dev.metrofuse.runtime

import dev.metrofuse.api.AudioQuery
import dev.metrofuse.api.HostLogger
import dev.metrofuse.api.HostNavigation
import dev.metrofuse.api.HostServices
import dev.metrofuse.api.HostSettings
import dev.metrofuse.api.Manifest
import dev.metrofuse.api.Player
import dev.metrofuse.api.StreamTransport
import dev.metrofuse.api.Track
import dev.metrofuse.api.TrackCatalog
import dev.metrofuse.api.TrackIdentity
import dev.metrofuse.api.isSupportedApiVersion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Api130WasmAndByteStreamTest {
    @get:Rule
    val temp = TemporaryFolder()

    /**
     * Minimal valid WebAssembly module (zero imports) exporting:
     * - memory (1 page = 65536 bytes)
     * - add(i32, i32) -> i32
     * - writeByte(ptr: i32, val: i32)
     */
    private val testWasmBytes =
        byteArrayOf(
            // magic + version 1
            0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00,
            // Type section (1): 2 types
            0x01, 0x0C, 0x02,
            // type 0: (i32, i32) -> i32
            0x60, 0x02, 0x7F, 0x7F, 0x01, 0x7F,
            // type 1: (i32, i32) -> ()
            0x60, 0x02, 0x7F, 0x7F, 0x00,
            // Function section (3): 2 funcs [type 0, type 1]
            0x03, 0x03, 0x02, 0x00, 0x01,
            // Memory section (5): 1 memory, min=1 page
            0x05, 0x03, 0x01, 0x00, 0x01,
            // Export section (7): memory, add, writeByte
            0x07, 0x1C, 0x03,
            // "memory" -> mem 0
            0x06, 'm'.code.toByte(), 'e'.code.toByte(), 'm'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'y'.code.toByte(), 0x02, 0x00,
            // "add" -> func 0
            0x03, 'a'.code.toByte(), 'd'.code.toByte(), 'd'.code.toByte(), 0x00, 0x00,
            // "writeByte" -> func 1
            0x09, 'w'.code.toByte(), 'r'.code.toByte(), 'i'.code.toByte(), 't'.code.toByte(), 'e'.code.toByte(),
            'B'.code.toByte(), 'y'.code.toByte(), 't'.code.toByte(), 'e'.code.toByte(), 0x00, 0x01,
            // Code section (10): 2 bodies
            0x0A, 0x13, 0x02,
            // func 0: local.get 0, local.get 1, i32.add, end
            0x07, 0x00, 0x20, 0x00, 0x20, 0x01, 0x6A, 0x0B,
            // func 1: local.get 0, local.get 1, i32.store8 align=0 offset=0, end
            0x09, 0x00, 0x20, 0x00, 0x20, 0x01, 0x3A, 0x00, 0x00, 0x0B,
        )

    private fun stubHost(): HostServices {
        val emptyTrack = Track("", "", "", "")
        val state = MutableStateFlow(dev.metrofuse.api.PlaybackState(emptyTrack))
        return object : HostServices {
            override val playback =
                object : Player {
                    override val state: StateFlow<dev.metrofuse.api.PlaybackState> = state

                    override fun toggle() {}

                    override fun seek(position: Long) {}

                    override fun next() {}
                }
            override val navigation =
                object : HostNavigation {
                    override val destination: StateFlow<String> = MutableStateFlow("home")

                    override fun navigate(destination: String) {}
                }
            override val catalog =
                object : TrackCatalog {
                    override val tracks: List<Track> = emptyList()

                    override suspend fun identify(identity: TrackIdentity): Track? = null
                }
            override val settings =
                object : HostSettings {
                    override fun get(key: String): String? = null

                    override fun set(
                        key: String,
                        value: String?,
                    ) {}
                }
            override val logger = HostLogger { _, _ -> }
        }
    }

    private fun packMfp(
        manifest: String,
        script: String,
        wasm: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.encodeToByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("index.js"))
            zip.write(script.encodeToByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("core.wasm"))
            zip.write(wasm)
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun apiVersions110And120And130AreAllSupported() {
        assertTrue(isSupportedApiVersion("1.1.0"))
        assertTrue(isSupportedApiVersion("1.2.0"))
        assertTrue(isSupportedApiVersion("1.3.0"))
        listOf("1.1.0", "1.2.0", "1.3.0").forEach { api ->
            PackageStore.validateManifest(
                Manifest(
                    id = "test.compat",
                    name = "Compat",
                    version = "1.0.0",
                    author = "MetroFuse",
                    api = api,
                    runtime = "javascript",
                    script = "index.js",
                    platforms = listOf("desktop", "android"),
                ),
                "desktop",
            )
        }
    }

    @Test
    fun wasmAndByteStreamWorkEndToEndInsideMfp() =
        runBlocking {
            val storageDir = temp.newFolder("plugins")
            val manifest =
                """
                {
                  "id": "test.wasm.stream",
                  "name": "WASM Stream Test",
                  "version": "1.0.0",
                  "author": "MetroFuse",
                  "api": "1.3.0",
                  "runtime": "javascript",
                  "platforms": ["desktop", "android", "web"],
                  "script": "index.js",
                  "capabilities": ["audio", "wasm"]
                }
                """.trimIndent()
            val script =
                """
                let mod;
                globalThis.plugin = {
                  async init(host) {
                    const raw = await host.readAssetBytes('core.wasm');
                    if (raw[0] !== 0 || raw[1] !== 97) throw Error('Bad wasm asset bytes');
                    mod = await host.wasm.load('core.wasm');
                    const ex = mod.exports();
                    if (!ex.includes('add') || !ex.includes('writeByte')) throw Error('Missing exports: ' + ex);
                    if (mod.call('add', 19, 23) !== 42) throw Error('add failed');
                    if (mod.memorySize() < 65536) throw Error('memorySize failed');
                    mod.writeMemory(0, new Uint8Array([10, 20, 30, 40]));
                    mod.call('writeByte', 4, 50);
                    const out = mod.readBytes(0, 5);
                    if (out[0] !== 10 || out[4] !== 50) throw Error('memory roundtrip failed');
                    host.audioSource('test.wasm.audio', {transports: ['BYTE_STREAM']}, async req => {
                      const locator = host.openByteStream({
                        size: 5,
                        mimeType: 'application/octet-stream',
                        read(offset, length) {
                          if (offset >= 5) return null;
                          return mod.readBytes(offset, Math.min(length, 5 - offset));
                        }
                      });
                      return {
                        stream: {
                          transport: 'BYTE_STREAM',
                          locator,
                          mimeType: 'application/octet-stream',
                          contentLength: 5
                        }
                      };
                    });
                  },
                  dispose() {
                    if (mod) mod.dispose();
                  }
                };
                """.trimIndent()

            val runtime = Runtime(storageDir, "desktop", this, stubHost())
            try {
                runtime.initialize()
                val pkg = packMfp(manifest, script, testWasmBytes)
                runtime.install(pkg.inputStream(), "wasm-stream.mfp")
                runtime.enable("test.wasm.stream")
                val result = runtime.pipelines.audio(AudioQuery(TrackIdentity("t1"), "desktop"), includeBuiltin = false)
                assertNotNull("Expected stream descriptor, got error=${result.error}", result.stream)
                val stream = requireNotNull(result.stream)
                assertEquals(StreamTransport.BYTE_STREAM, stream.transport)
                val byteStream = requireNotNull(runtime.openByteStream(stream.locator))
                assertEquals(5L, byteStream.mediaSize)
                assertArrayEquals(byteArrayOf(10, 20, 30, 40, 50), byteStream.read(0, 16))
                assertArrayEquals(byteArrayOf(30, 40, 50), byteStream.read(2, 3))
                assertArrayEquals(byteArrayOf(), byteStream.read(5, 8))
                runtime.byteStreams.close(stream.locator)
                assertNull(runtime.openByteStream(stream.locator))
            } finally {
                runtime.close()
            }
        }
}

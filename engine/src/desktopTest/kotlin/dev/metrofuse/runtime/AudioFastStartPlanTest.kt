package dev.metrofuse.runtime

import dev.metrofuse.api.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioFastStartPlanTest {
    private fun source(
        id: String,
        codecs: Set<String>,
        locator: String,
        delayMs: Long = 0L,
    ): AudioSource =
        object : AudioSource {
            override val id: String = id
            override val capabilities: AudioCapabilities =
                AudioCapabilities(transports = setOf(StreamTransport.RANGE_HTTP, StreamTransport.DIRECT), codecs = codecs)

            override suspend fun resolve(request: AudioQuery): AudioResult {
                if (delayMs > 0L) delay(delayMs)
                return AudioResult(
                    stream =
                        StreamDescriptor(
                            transport = StreamTransport.DIRECT,
                            locator = locator,
                            mimeType = if ("flac" in codecs) "audio/flac" else "audio/aac",
                            codec = codecs.firstOrNull(),
                            expiresAtMillis = System.currentTimeMillis() + 60_000L,
                        ),
                )
            }
        }

    @Test
    fun `plans sequential fast-start behind lossless top source and resolves onlyProviders`() =
        runBlocking {
            val registry = Registry()
            registry.audioSource("a.flac", source("a.flac.audio", setOf("flac"), "https://example.test/lossless.flac", delayMs = 20))
            registry.audioSource("z.fast", source("z.fast.audio", setOf("aac"), "https://example.test/fast.m4a", delayMs = 5))
            val pipelines = ProviderPipelines(registry)

            val query = AudioQuery(TrackIdentity("z.fast:track1"), platform = "desktop", quality = QualityPreference(preset = QualityPreset.AUTO))
            val plan = pipelines.audioFastStartPlan(query, includeBuiltin = false)
            assertNotNull(plan)
            assertEquals("z.fast.audio", plan.fastProviderId)
            assertEquals(listOf("a.flac.audio"), plan.upgradeProviderIds)

            val fastResult = pipelines.audio(query, includeBuiltin = false, onlyProviders = setOf(plan.fastProviderId))
            assertEquals("z.fast.audio", fastResult.stream?.attributes?.get("providerId"))
            assertNotNull(pipelines.audioSpeedMs("z.fast.audio"))

            val upgradeResult = pipelines.audio(query, includeBuiltin = false, onlyProviders = plan.upgradeProviderIds.toSet())
            assertEquals("a.flac.audio", upgradeResult.stream?.attributes?.get("providerId"))
            assertTrue((pipelines.audioSpeedMs("a.flac.audio") ?: 0L) > 0L)
        }

    @Test
    fun `skips fast-start for LOW quality and manual source pin`() {
        val registry = Registry()
        registry.audioSource("a.flac", source("a.flac.audio", setOf("flac"), "https://example.test/lossless.flac"))
        registry.audioSource("z.fast", source("z.fast.audio", setOf("aac"), "https://example.test/fast.m4a"))
        val pipelines = ProviderPipelines(registry)

        assertNull(
            pipelines.audioFastStartPlan(
                AudioQuery(TrackIdentity("track1"), "android", QualityPreference(preset = QualityPreset.LOW)),
                includeBuiltin = false,
            ),
        )
        assertNull(
            pipelines.audioFastStartPlan(
                AudioQuery(TrackIdentity("track1"), "desktop", QualityPreference(preset = QualityPreset.HIGH), sourceId = "flac.audio"),
                includeBuiltin = false,
            ),
        )
    }
}

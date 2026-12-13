package com.metrolist.shared.network

import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.request.get
import kotlinx.coroutines.runBlocking
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class HttpFailureLogJvmTest {
    @Test
    fun offlineModeRejectsHostHttpBeforeDnsOrSocketCreation() {
        val store = com.metrolist.shared.settings.Settings
        val previous = store.sharedOverrideForTest()
        val settings = com.metrolist.shared.settings.Settings(com.russhwolf.settings.MapSettings())
        settings.offlineMode = true
        store.replaceSharedForTest(settings)
        var attempts = 0
        try {
            val client = sharedOkHttpClient.newBuilder().dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> {
                    attempts++
                    error("Offline request reached DNS")
                }
            }).build()
            kotlin.test.assertFailsWith<IOException> {
                client.newCall(okhttp3.Request.Builder().url("https://offline-check.invalid/audio").build()).execute().close()
            }
            assertEquals(0, attempts)
        } finally {
            store.replaceSharedForTest(previous)
        }
    }

    @AfterTest
    fun tearDown() {
        PlaybackEventLog.clear()
    }

    @Test
    fun doesNotRelogIoExceptionSubtypesAlreadyHandledByTransport() =
        runBlocking {
            PlaybackEventLog.clear()
            val failure = EOFException("transport closed")
            val client =
                HttpClient(
                    MockEngine {
                        PlaybackEventLog.error(
                            PlaybackEventKind.NETWORK,
                            "HttpClient",
                            "HTTP call failed for example.test",
                            failure,
                        )
                        throw failure
                    },
                ) {
                    install(HttpFailureLog) { transportHandledByEngine = true }
                }
            try {
                runCatching { client.get("https://example.test/resource") }

                assertEquals(1, PlaybackEventLog.events.value.size)
            } finally {
                client.close()
            }
        }

    @Test
    fun canceledCallsAreLoggedOnlyWhenTheyFailedWithATimeout() {
        assertEquals(true, shouldLogHttpCallFailure(callWasCanceled = true, error = InterruptedIOException("timeout")))
        assertEquals(false, shouldLogHttpCallFailure(callWasCanceled = true, error = InterruptedIOException("interrupted")))
        assertEquals(false, shouldLogHttpCallFailure(callWasCanceled = true, error = IOException("Canceled")))
        assertEquals(true, shouldLogHttpCallFailure(callWasCanceled = false, error = IOException("connection reset")))
    }
}

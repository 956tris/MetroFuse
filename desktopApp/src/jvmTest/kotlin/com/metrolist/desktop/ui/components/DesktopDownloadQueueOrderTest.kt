package com.metrolist.desktop.ui.components

import com.metrolist.desktop.storage.DownloadState
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopDownloadQueueOrderTest {
    @Test
    fun showsRunningThenManagerQueueAndIgnoresStaleQueueIds() {
        val states = linkedMapOf(
            "first" to DownloadState.QUEUED,
            "failed" to DownloadState.FAILED,
            "second" to DownloadState.QUEUED,
            "running" to DownloadState.DOWNLOADING,
            "pendingState" to DownloadState.QUEUED,
            "completed" to DownloadState.DOWNLOADED,
        )

        assertEquals(
            listOf("running", "second", "first", "pendingState"),
            desktopActiveDownloadOrder(states, listOf("second", "first", "completed", "missing")),
        )
    }
}

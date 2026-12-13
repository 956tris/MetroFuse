package com.metrolist.android.ui

import com.metrolist.shared.youtube.playback.PlaybackNetworkState
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore

object PlaybackNetworkStateAdapter {
    @Volatile
    var latest: PlaybackNetworkState = PlaybackNetworkState(scope = "", connected = true)
        private set

    fun publish(
        scope: String,
        connected: Boolean,
        isCellular: Boolean = false,
        isMetered: Boolean = false,
        lowBandwidth: Boolean = false,
    ) {
        latest = PlaybackNetworkState(scope, connected, isCellular, isMetered, lowBandwidth)
        PlaybackNetworkStateStore.publish(latest)
    }
}

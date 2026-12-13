package com.metrolist.shared.youtube.playback

import androidx.compose.runtime.snapshotFlow
import com.metrolist.innertubex.extraction.AudioQuality
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.minutes
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

data class PlaybackNetworkState(
    val scope: String,
    val connected: Boolean = true,
    val isCellular: Boolean = false,
    val isMetered: Boolean = false,
    val lowBandwidth: Boolean = false,
) {
    init {
        require(scope.length <= 128) { "Network scope is too long" }
        require(scope.none { it.isWhitespace() }) { "Network scope must be normalized" }
    }
}

object PlaybackNetworkStateStore {
    // Consult the deadline only when choosing a new stream. No timer, probe or mid-song switch.
    private val recovery = MutableStateFlow<Pair<String, TimeMark>?>(null)

    fun noteNetworkFailure() {
        val network = current
        if (network.connected) recovery.value = network.scope to (TimeSource.Monotonic.markNow() + 2.minutes)
    }

    fun streamingQuality(requested: AudioQuality): AudioQuality {
        if (requested != AudioQuality.AUTO) return requested
        val network = current
        val recentFailure = recovery.value?.let { it.first == network.scope && it.second.hasNotPassedNow() } == true
        return if (network.connected && (network.isMetered || network.lowBandwidth || network.isCellular || recentFailure)) {
            AudioQuality.LOW
        } else {
            requested
        }
    }

    private val physicalState = MutableStateFlow(PlaybackNetworkState(scope = "", connected = true))
    private val offlineState = PlaybackNetworkState(scope = "offline-mode", connected = false)

    val current: PlaybackNetworkState
        get() = if (Settings.shared.offlineMode) offlineState else physicalState.value

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    val state: StateFlow<PlaybackNetworkState> =
        object : StateFlow<PlaybackNetworkState> {
            override val value: PlaybackNetworkState get() = current
            override val replayCache: List<PlaybackNetworkState> get() = listOf(value)

            override suspend fun collect(collector: FlowCollector<PlaybackNetworkState>): Nothing {
                combine(physicalState, snapshotFlow { Settings.shared.offlineMode }) { network, offline ->
                    if (offline) offlineState else network
                }.distinctUntilChanged().collect(collector)
                awaitCancellation()
            }
        }

    fun publish(state: PlaybackNetworkState) {
        if (physicalState.value.scope != state.scope) recovery.value = null
        physicalState.value = state
    }
}

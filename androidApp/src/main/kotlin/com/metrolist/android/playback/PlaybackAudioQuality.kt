package com.metrolist.android.playback

import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore

internal fun playbackAudioQuality(): AudioQuality =
    PlaybackNetworkStateStore.streamingQuality(
        AudioQuality.entries.firstOrNull { it.name == Settings.shared.audioQuality } ?: AudioQuality.AUTO,
    )

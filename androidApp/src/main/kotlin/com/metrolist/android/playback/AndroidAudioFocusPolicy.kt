package com.metrolist.android.playback

import android.app.AppOpsManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.annotation.RequiresApi

internal const val TAKE_AUDIO_FOCUS_OP = "android:take_audio_focus"

@Suppress("DEPRECATION")
internal fun shouldHandleAndroidAudioFocus(context: Context): Boolean =
    try {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val mode =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps?.unsafeCheckOpRawNoThrow(TAKE_AUDIO_FOCUS_OP, Process.myUid(), context.packageName)
            } else {
                appOps?.checkOpNoThrow(TAKE_AUDIO_FOCUS_OP, Process.myUid(), context.packageName)
            }
        // MixedAudio explicitly blocks this app's focus requests. Keep ordinary focus handling
        // for other modes and while Android reports a call or another non-normal audio mode.
        (mode != AppOpsManager.MODE_IGNORED && mode != AppOpsManager.MODE_ERRORED) ||
            context.getSystemService(AudioManager::class.java)?.mode != AudioManager.MODE_NORMAL
    } catch (_: RuntimeException) {
        true
    }

internal class MixedAudioModeMonitor(
    private val context: Context,
    private val onInterrupted: () -> Unit,
) {
    private val audioManager by lazy { context.getSystemService(AudioManager::class.java) }
    private var active = false
    private var closed = false
    private var removeListener: (() -> Unit)? = null
    private var nextPollMs = 0L

    fun setActive(active: Boolean) {
        if (closed || this.active == active) return
        this.active = active
        if (!active) {
            stopListening()
            return
        }
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            removeListener = listen(manager)
        }
        nextPollMs = SystemClock.elapsedRealtime() + POLL_INTERVAL_MS
        checkCurrentMode()
    }

    fun poll(nowMs: Long) {
        if (!active || removeListener != null || nowMs < nextPollMs) return
        nextPollMs = nowMs + POLL_INTERVAL_MS
        checkCurrentMode()
    }

    fun close() {
        closed = true
        active = false
        stopListening()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun listen(manager: AudioManager): (() -> Unit)? =
        try {
            val listener = AudioManager.OnModeChangedListener { checkCurrentMode() }
            manager.addOnModeChangedListener(context.mainExecutor, listener)
            val remove: () -> Unit = { manager.removeOnModeChangedListener(listener) }
            remove
        } catch (_: RuntimeException) {
            null
        }

    private fun checkCurrentMode() {
        if (!active) return
        val mode = try {
            audioManager?.mode
        } catch (_: RuntimeException) {
            null
        }
        if (mode != null && mode != AudioManager.MODE_NORMAL) {
            setActive(false)
            onInterrupted()
        }
    }

    private fun stopListening() {
        val remove = removeListener
        removeListener = null
        if (remove != null) runCatching(remove)
    }

    private companion object {
        const val POLL_INTERVAL_MS = 1_000L
    }
}

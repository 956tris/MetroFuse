package com.metrolist.android.playback

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.CoroutineWorker
import com.metrolist.android.App
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit

internal fun downloadWorkers(context: Context): Int {
    val settings = Settings.shared
    if (settings.offlineMode) return 0
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return 0
    val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return 0
    val wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return 0
    if (settings.downloadWifiOnly && !wifi) return 0
    if (settings.downloadPauseMetered && connectivity.isActiveNetworkMetered) return 0
    if (settings.downloadPauseLowBattery) {
        val battery = context.getSystemService(BatteryManager::class.java)
        if (battery != null && !battery.isCharging && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..15) return 0
    }
    if (context.filesDir.usableSpace <= settings.downloadReserveMb * 1024L * 1024L) return 0
    return if (wifi && !connectivity.isActiveNetworkMetered) settings.downloadConcurrency.coerceIn(1, 4) else 1
}

internal suspend fun drainDownloadBatch(count: Int, next: suspend (Int) -> Boolean) = coroutineScope {
    repeat(count.coerceIn(0, 4)) { index ->
        launch {
            while (isActive && next(index)) {
                // Each callback claims its next song atomically before resolving it.
            }
        }
    }
}

// Register only while a batch is active. A constraint change cancels open HTTP calls
// through the same controls as Pause, without turning a manual pause into a retry.
private fun batteryChanges(context: Context) = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { trySend(Unit) }
    }
    ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    trySend(Unit)
    awaitClose { context.unregisterReceiver(receiver) }
}

internal suspend fun SongDownloadManager.drainAllowed(
    context: Context,
    maxWorkers: Int,
    deadlineMs: Long = Long.MAX_VALUE,
) = drainMutex.withLock {
    coroutineScope {
        val observer = launch {
            combine(
                PlaybackNetworkStateStore.state,
                batteryChanges(context),
                snapshotFlow {
                    val settings = Settings.shared
                    listOf(settings.downloadWifiOnly, settings.downloadPauseMetered, settings.downloadPauseLowBattery,
                        settings.offlineMode, settings.downloadReserveMb)
                },
            ) { _, _, _ -> downloadWorkers(context) }.first { it == 0 }
            if (hasRunnableDownloads()) deferTransfers()
        }
        try {
            drainDownloadBatch(minOf(maxWorkers, downloadWorkers(context))) { worker ->
                android.os.SystemClock.elapsedRealtime() < deadlineMs &&
                    worker < downloadWorkers(context) && processNext()
            }
        } finally {
            observer.cancel()
        }
    }
}

internal fun scheduleDownloadRecovery(context: Context) {
    val settings = Settings.shared
    val constraints = Constraints.Builder()
        .setRequiredNetworkType(if (settings.downloadPauseMetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(settings.downloadPauseLowBattery)
        .setRequiresStorageNotLow(true)
        .build()
    val work = OneTimeWorkRequestBuilder<DownloadRecoveryWorker>()
        .setConstraints(constraints)
        .setInitialDelay(30, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork("metrofuse-download-recovery", ExistingWorkPolicy.KEEP, work)
}

class DownloadRecoveryWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? App ?: return Result.retry()
        if (!app.infrastructureReady) return Result.retry()
        app.startup.await()
        val manager = GlobalContext.get().get<SongDownloadManager>()
        if (!manager.hasRunnableDownloads()) return Result.success()
        if (!Settings.shared.downloadAutoResume || Settings.shared.offlineMode) return Result.success()
        if (downloadWorkers(app) == 0) return Result.retry()
        if (manager.drainMutex.isLocked) return Result.retry()
        // Avoid exponential WorkManager retry delays between successful songs.
        val deadline = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(8)
        try {
            manager.drainAllowed(app, 1, deadline)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { manager.flushQueue() }
        }
        return if (manager.hasRunnableDownloads()) Result.retry() else Result.success()
    }
}

internal fun scheduleSmartMix(context: Context, gb: Int) {
    val work = WorkManager.getInstance(context)
    if (gb == 0) {
        work.cancelUniqueWork("metrofuse-smart-mix")
        return
    }
    val request = androidx.work.PeriodicWorkRequestBuilder<SmartMixWorker>(6, TimeUnit.HOURS)
        .setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true)
                .setRequiresStorageNotLow(true).build(),
        ).build()
    work.enqueueUniquePeriodicWork("metrofuse-smart-mix", androidx.work.ExistingPeriodicWorkPolicy.UPDATE, request)
}

class SmartMixWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? App ?: return Result.retry()
        if (!app.infrastructureReady) return Result.retry()
        app.startup.await()
        if (Settings.shared.smartMixGb == 0) {
            scheduleSmartMix(app, 0)
            return Result.success()
        }
        if (Settings.shared.offlineMode) return Result.success()
        val network = app.getSystemService(ConnectivityManager::class.java) ?: return Result.retry()
        if (network.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true ||
            downloadWorkers(app) == 0
        ) return Result.retry()
        GlobalContext.get().get<SongDownloadManager>().refreshMix()
        return Result.success()
    }
}

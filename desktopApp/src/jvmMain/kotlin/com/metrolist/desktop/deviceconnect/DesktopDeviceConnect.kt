package com.metrolist.desktop.deviceconnect

import com.metrolist.desktop.storage.DownloadManager
import com.metrolist.shared.deviceconnect.DeviceConnectDeviceType
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.deviceconnect.DeviceDownloadManifestSendResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DesktopDeviceConnect {
    val manager = DeviceConnectManager(localDeviceType = DeviceConnectDeviceType.DESKTOP, downloadManifestsEnabled = true)

    suspend fun shareDownloads(deviceId: String): DeviceDownloadManifestSendResult =
        withContext(Dispatchers.IO) {
            val songs =
                DownloadManager.downloadedFiles.value.mapNotNull {
                    it.takeIf { entry -> DownloadManager.verifiedPath(entry) != null }?.toSongItem()
                }
            manager.sendDownloadManifest(deviceId, songs)
        }

    suspend fun acceptDownloads(offerId: String): Boolean {
        val songs = manager.acceptDownloadOffer(offerId) ?: return false
        withContext(Dispatchers.IO) { DownloadManager.downloadAll(songs) }
        return true
    }
}

package com.metrolist.desktop.storage

import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import java.net.NetworkInterface

private interface PowerStatus : StdCallLibrary {
    fun GetSystemPowerStatus(status: ByteArray): Int
}

private val power by lazy { Native.load("kernel32", PowerStatus::class.java) }

/** Fail closed when power status or the network type cannot be established. */
internal fun windowsWifiOnPower(): Boolean {
    if (!System.getProperty("os.name").startsWith("Windows")) return false
    return runCatching {
        val status = ByteArray(12)
        power.GetSystemPowerStatus(status) != 0 && status[0].toInt() == 1 &&
            NetworkInterface.getNetworkInterfaces().asSequence().any { adapter ->
                adapter.isUp && !adapter.isVirtual && !adapter.isLoopback &&
                    adapter.inetAddresses.asSequence().any { it.isSiteLocalAddress } &&
                    listOf("wi-fi", "wifi", "wireless", "wlan", "802.11").any {
                        adapter.displayName.orEmpty().contains(it, ignoreCase = true)
                    }
            }
    }.getOrDefault(false)
}

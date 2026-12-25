// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import btm.m.auraplayer.data.AppJournal
import java.net.InetAddress

/** The service's main thread owns this lease. Never bind the whole process or switch the default network. */
internal class DlnaNetworkGuard(context: Context, private val handler: Handler, private val recheck: () -> Unit) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var radio: WifiManager.WifiLock? = null
    private var registration: ConnectivityManager.NetworkCallback? = null
    private var address: InetAddress? = null
    @Volatile var status: String = "off"
        private set

    private fun report(value: String) {
        if (status == value) return
        status = value
        AppJournal.activity("DLNA_LINK", "wifi=$value legacyLock=" + (radio?.isHeld == true))
    }

    @Suppress("DEPRECATION")
    fun update(local: InetAddress?) {
        if (local == address) return
        close()
        if (local == null) return
        val cm = connectivity ?: return
        // Request Wi-Fi only if the address the renderer is already reading is on a Wi-Fi interface.
        val selected = runCatching { cm.allNetworks.firstOrNull { network ->
            val caps = cm.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                cm.getLinkProperties(network)?.linkAddresses?.any { it.address == local } == true
        } }.getOrNull() ?: return
        address = local
        // Since Android 14 HIGH_PERF maps to LOW_LATENCY, which is inactive with the display off.
        if (Build.VERSION.SDK_INT < 34) runCatching {
            radio = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Tingchuan:DLNA")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { AppJournal.activity("DLNA_LINK", "legacyLockError=" + it.javaClass.simpleName) }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (registration !== this) return
                if (network != selected) {
                    // The old relay cannot move to a new LAN. Do not steer traffic to a different interface.
                    close()
                    report("changed")
                    recheck()
                    return
                }
                report("available")
                recheck()
            }
            override fun onLost(network: Network) {
                if (registration === this && network == selected) {
                    report("lost")
                    recheck()
                }
            }
            override fun onLinkPropertiesChanged(network:Network, properties:android.net.LinkProperties) {
                if (registration!==this || network!=selected) return
                if (properties.linkAddresses.none { it.address==local }) {
                    report("changed")
                    recheck()
                }
            }
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (registration !== this || network != selected) return
                val wasBlocked = status == "blocked"
                report(if (blocked) "blocked" else "available")
                if (wasBlocked != blocked) recheck()
            }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        registration = callback
        try {
            cm.requestNetwork(request, callback, handler)
            report("requested")
        } catch (e: RuntimeException) {
            registration = null
            report("unavailable_" + e.javaClass.simpleName)
        }
    }

    fun close() {
        val callback = registration
        registration = null
        address = null
        if (callback != null) runCatching { connectivity?.unregisterNetworkCallback(callback) }
        radio?.let { runCatching { if (it.isHeld) it.release() } }
        radio = null
        report("off")
    }
}

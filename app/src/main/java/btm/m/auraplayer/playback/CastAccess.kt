// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address

internal fun Throwable.lanDenied() = generateSequence(this) { it.cause }.take(8).any { error ->
    error is SecurityException || listOf("EPERM", "EACCES", "Permission denied", "Operation not permitted").any {
        error.message?.contains(it, ignoreCase = true) == true
    }
}

internal data class CastLan(val network: android.net.Network, val address: Inet4Address, val prefix: Int, val wifi: Boolean) {
    // Only SSDP and renderer control use this interface. The player keeps its normal Internet route.
    val http by lazy { Dlna.clientFor(network) }
}

internal data class CastAccess(
    val permission: String?, val granted: Boolean, val lan: CastLan?, val wifiEnabled: Boolean?,
    val notifications: Boolean, val channel: Boolean, val restrictedData: Boolean, val vpn: Boolean
) {
    val missingNetwork get()=if (wifiEnabled==false) "Wi-Fi 已关闭，请先连接音箱所在的 Wi-Fi 或有线局域网"
        else "未连接可用的 IPv4 局域网，请与接收端连接同一 Wi-Fi 或有线网络"
    val emptySearch get()=when {
        vpn -> "未发现设备。请确认 VPN 允许局域网访问，接收端已开启 DLNA。"
        else -> "未发现设备。请确认电视或音箱已开启 DLNA，与手机在同一网段，路由器未开启访客隔离。"
    }
    companion object {
        const val LOCAL = "android.permission.ACCESS_LOCAL_NETWORK"
        const val NEARBY = Manifest.permission.NEARBY_WIFI_DEVICES
        internal fun permission(sdk:Int, restricted16:Boolean):String? = when {
            sdk>=37 -> LOCAL
            sdk==36 && restricted16 -> NEARBY
            else -> null
        }
        // The Android 16 restriction is opt-in. Do not request nearby devices just to scan on 13–16.
        @Volatile private var restricted16=false
        fun sawAccessDenial() { if (Build.VERSION.SDK_INT==36) restricted16=true }
        private fun key()=permission(Build.VERSION.SDK_INT,restricted16)
        fun localGranted(context:Context) = key()?.let { context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED } ?: true
        fun read(context:Context):CastAccess {
            val cm=context.getSystemService(ConnectivityManager::class.java)
            val nm=context.getSystemService(NotificationManager::class.java)
            val lan=runCatching { castLan(context) }.getOrNull()
            val wifi=if (lan!=null) lan.wifi else runCatching {
                context.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled
            }.getOrNull()
            val notices=context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED &&
                runCatching { nm?.areNotificationsEnabled() == true }.getOrDefault(false)
            val channel=runCatching { nm?.getNotificationChannel(CastNetworkService.CHANNEL)?.importance }.getOrNull()
            val dataSaver=runCatching { cm?.restrictBackgroundStatus==ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED &&
                cm.isActiveNetworkMetered }.getOrDefault(false)
            val vpn=runCatching { cm?.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true }.getOrDefault(false)
            return CastAccess(key(),localGranted(context),lan,wifi,notices,channel!=NotificationManager.IMPORTANCE_NONE,dataSaver,vpn)
        }
    }
}

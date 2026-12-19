// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.os.Build

internal object DeviceProfile {
    private val propertyCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    val isHyperOs: Boolean by lazy {
        listOf(
            "ro.mi.os.version.code",
            "ro.mi.os.version.name",
            "ro.miui.ui.version.name",
        ).any { systemProperty(it).isNotEmpty() }
    }

    val marketName: String by lazy {
        systemProperty("ro.product.marketname").ifBlank { Build.MODEL.orEmpty() }
    }

    val looksLikeTablet: Boolean by lazy {
        marketName.contains("pad", ignoreCase = true) ||
            marketName.contains("tablet", ignoreCase = true) ||
            marketName.contains("平板")
    }

    fun systemProperty(name: String): String {
        propertyCache[name]?.let { return it }
        val reflected = runCatching { readSystemProperty(name) }.getOrDefault("")
        val value = reflected.ifBlank {
            // Some Android builds restrict non-SDK access to SystemProperties; getprop is the fallback.
            runCatching {
                ProcessBuilder("/system/bin/getprop", name).start().inputStream
                    .bufferedReader().use { reader -> reader.readLine().orEmpty().trim() }
            }.getOrDefault("")
        }
        propertyCache[name] = value
        return value
    }

    private fun readSystemProperty(name: String): String = (
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
            .invoke(null, name) as? String
    ).orEmpty().trim()
}

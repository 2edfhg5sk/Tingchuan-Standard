// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import btm.m.auraplayer.data.AppJournal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val MIPLAY_CAST_STATE_KEY = "miplay_audio_cast_state"
internal const val MIPLAY_CAST_STATE_URI = "content://settings/global/$MIPLAY_CAST_STATE_KEY"
internal const val MIPLAY_DETAIL_ACTION = "miui.intent.action.ACTIVITY_MIPLAY_DETAIL"
internal const val MIPLAY_CAST_SETTINGS_ACTION = "android.settings.CAST_SETTINGS"
internal const val MILINK_PACKAGE = "com.milink.service"

/** Parses Settings.Global miplay_audio_cast_state: 0 idle, 1 casting. Unknown values degrade to idle. */
internal fun parseMiplayCastState(raw: String?): Int {
    val value = raw?.trim()?.toIntOrNull() ?: return 0
    return if (value == 1) 1 else 0
}

internal fun isMiplayCasting(state: Int): Boolean = state == 1

/** Reads the current MiPlay cast state without requiring a live monitor instance. */
internal fun readMiplayCastState(context: Context): Int = runCatching {
    parseMiplayCastState(
        Settings.Global.getString(context.contentResolver, MIPLAY_CAST_STATE_KEY),
    )
}.getOrDefault(0)

/**
 * Xiaomi MiPlay exposes its cast state through Settings.Global, replacing the deprecated
 * CastStateCallback. Some ROMs do not define the key at all, which reads back as idle.
 */
internal class MiplayCastMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutable = MutableStateFlow(read())
    val state: StateFlow<Int> = mutable.asStateFlow()
    private var registered = false
    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            val next = read()
            if (next != mutable.value) {
                runCatching { AppJournal.activity("MIPLAY", "cast_state=$next") }
            }
            mutable.value = next
        }
    }

    private fun read(): Int = runCatching {
        parseMiplayCastState(Settings.Global.getString(resolver, MIPLAY_CAST_STATE_KEY))
    }.getOrDefault(0)

    fun refresh() {
        mutable.value = read()
    }

    fun register() {
        if (registered) return
        runCatching {
            resolver.registerContentObserver(Settings.Global.getUriFor(MIPLAY_CAST_STATE_KEY), false, observer)
            registered = true
            AppJournal.activity("MIPLAY", "monitor_register state=${mutable.value}")
        }
    }

    fun unregister() {
        if (!registered) return
        runCatching { resolver.unregisterContentObserver(observer) }
        registered = false
    }
}

/**
 * True when the device ships MiLink/MiPlay (HyperOS/MIUI with com.milink.service).
 * The package lookup needs `com.milink.service` in <queries>; the global cast-state key is used as
 * a second signal for ROMs that still hide the package.
 */
internal fun isMiplaySupported(context: Context): Boolean {
    val hasService = runCatching {
        context.packageManager.getPackageInfo(MILINK_PACKAGE, 0)
    }.isSuccess
    if (hasService) return true
    return runCatching {
        Settings.Global.getString(context.contentResolver, MIPLAY_CAST_STATE_KEY) != null
    }.getOrDefault(false)
}

/**
 * Opens the system MiPlay panel. The dedicated HyperOS action is tried first; the standard cast
 * settings screen is the fallback for ROMs that rename or restrict the activity.
 */
internal fun openMiplayPanel(context: Context): Boolean {
    for (action in listOf(MIPLAY_DETAIL_ACTION, MIPLAY_CAST_SETTINGS_ACTION)) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) {
            runCatching { AppJournal.activity("MIPLAY", "panel_open") }
            return true
        }
    }
    runCatching { AppJournal.activity("MIPLAY", "panel_open_failed") }
    return false
}

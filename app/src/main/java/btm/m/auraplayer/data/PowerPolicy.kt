// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Visual budgets only. DSP, transport, media controls and notification updates are independent. */
enum class PowerMode {
    AUTO, ECONOMY, STANDARD;

    fun reduced(saver: Boolean, lowRam: Boolean): Boolean = when (this) {
        AUTO -> saver || lowRam
        ECONOMY -> true
        STANDARD -> false
    }

    companion object {
        fun read(raw: String?) = entries.firstOrNull { it.name == raw } ?: AUTO
    }
}

internal fun positionPollMs(playing: Boolean, foreground: Boolean, reduced: Boolean, projecting: Boolean) = when {
    !playing -> 1000L
    projecting -> 100L
    !foreground -> 500L
    reduced -> 200L
    else -> 100L
}

/** One receiver for this process, including the rear display and overlay windows. */
internal class DisplayPower(context: Context, private val onScreenChange: () -> Unit) {
    private val power = context.getSystemService(PowerManager::class.java)
    val lowRam = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
    var saver by mutableStateOf(power?.isPowerSaveMode == true)
        private set
    var interactive by mutableStateOf(power?.isInteractive != false)
        private set
    init {
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        context.applicationContext.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { refresh() }
        }, filter, Context.RECEIVER_NOT_EXPORTED)
    }
    fun refresh() {
        saver = power?.isPowerSaveMode == true
        interactive = power?.isInteractive != false
        onScreenChange()
    }
    fun reduced(mode: PowerMode) = mode.reduced(saver,lowRam)
}

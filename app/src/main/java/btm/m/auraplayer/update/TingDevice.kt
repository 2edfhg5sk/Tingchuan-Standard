// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.update

import android.content.Context
import java.util.UUID

/** Opaque per-install identifier shared by feedback, reply popups and announcements. */
internal object TingDevice {
    private const val PREFS = "ting.device"
    private const val LEGACY_PREFS = "ting.announcements"
    private val pattern = Regex("[A-Za-z0-9._:-]{6,64}")

    fun id(c: Context): String {
        val store = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = store.getString("deviceId", null)
        if (!current.isNullOrBlank() && pattern.matches(current)) return current
        val legacy = c.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE).getString("deviceId", null)
        if (!legacy.isNullOrBlank() && pattern.matches(legacy)) {
            store.edit().putString("deviceId", legacy).apply()
            return legacy
        }
        val created = "tc-" + UUID.randomUUID().toString().replace("-", "").take(24)
        store.edit().putString("deviceId", created).apply()
        c.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE).edit().putString("deviceId", created).apply()
        return created
    }
}

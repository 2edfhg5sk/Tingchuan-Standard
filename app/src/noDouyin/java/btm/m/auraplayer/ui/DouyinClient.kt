// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.Activity
import android.content.Intent

internal object DouyinClient {
    const val configured = false
    fun begin(activity: Activity, done: (String?) -> Unit) = done(null)
    fun cancel() = Unit
    fun receive(activity: Activity, intent: Intent) = Unit
}

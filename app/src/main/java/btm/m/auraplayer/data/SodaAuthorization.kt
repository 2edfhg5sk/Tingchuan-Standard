// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import java.util.UUID

/** A Douyin result proves neither a music identity nor access to playlists. */
internal class SodaAttempt(private val elapsed: () -> Long) {
    private var pending: String? = null
    private var started = 0L
    @Synchronized fun start(): String {
        started = elapsed()
        return UUID.randomUUID().toString().also { pending = it }
    }
    @Synchronized fun cancel() { pending = null }
    @Synchronized fun consume(state: String?): Boolean {
        if (state == null || state != pending) return false
        pending = null
        return elapsed() - started in 0L..180_000L
    }
}

internal enum class SodaAccess { MISSING_CLIENT, UNCONFIGURED, MUSIC_UNAVAILABLE, READY }
internal fun sodaAccess(installed: Boolean, registered: Boolean, partner: Boolean) = when {
    !registered -> SodaAccess.UNCONFIGURED
    !partner -> SodaAccess.MUSIC_UNAVAILABLE
    !installed -> SodaAccess.MISSING_CLIENT
    else -> SodaAccess.READY
}

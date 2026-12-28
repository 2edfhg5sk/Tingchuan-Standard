// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

/** Hold only the short rebuffer immediately following a seek in an already playing item.
 * The player, queue, seek position and actual playback/analytics callbacks are untouched. */
internal class SessionSeekContinuity {
    companion object { const val MAX_MS = 240L }
    private var playingId: String? = null
    private var playingSlot = -1
    var expiresAt = 0L
        private set

    fun clear() {
        playingId = null
        playingSlot = -1
        expiresAt = 0L
    }

    fun hold(now: Long, id: String?, slot: Int, requested: Boolean, ready: Boolean,
             buffering: Boolean, seek: Boolean): Boolean {
        if (!requested || id.isNullOrEmpty() || slot < 0) {
            clear()
            return false
        }
        if (ready) {
            playingId = id
            playingSlot = slot
            expiresAt = 0L
            return false
        }
        if (!buffering || playingId != id || playingSlot != slot || (!seek && expiresAt == 0L)) {
            clear()
            return false
        }
        // Repeated callbacks and additional drags during a genuine stall cannot renew the timer.
        if (expiresAt == 0L) expiresAt = now + MAX_MS
        if (now < expiresAt) return true
        clear()
        return false
    }
}

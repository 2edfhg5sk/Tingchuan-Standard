// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

/** An inactive invitation expires normally. An established peer gets one reconnect
 * window after a scheduling gap, even if the timeout task runs before socket IO. */
internal class CastActivityWindow(start:Long) {
    private var lastCheck = start
    private var graceUntil = 0L
    private var grantedFor = Long.MIN_VALUE
    fun expired(now:Long, seen:Long, connected:Boolean, remaining:Long = 0L):Boolean {
        if (connected && now-lastCheck > 15_000 && seen > grantedFor) {
            graceUntil = now + 30_000
            grantedFor = seen
        }
        lastCheck = now
        val budget = if (connected) remaining.coerceIn(0, 1_800_000) else 0L
        return now >= graceUntil && castIdle(now, seen + budget)
    }
}

internal class CastOrder {
    private var last = 0L
    fun accept(sequence:Long):Boolean {
        if (sequence <= last) return false
        last = sequence
        return true
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

/** This is a ceiling on a TCP hint, not a promise that a speaker has cached this many seconds. */
internal object DlnaTransfer {
    private const val MIB = 1024 * 1024
    fun bufferHint(bytes: Long, duration: Long): Int {
        if (bytes <= 0 || duration <= 0) return 3 * MIB
        val wanted = bytes.toDouble() * 32_000.0 / duration
        return wanted.coerceIn(512.0 * 1024, 8.0 * MIB).toInt()
    }

    fun pollDelay(position: Long, duration: Long, staged: Boolean, playing: Boolean): Long {
        if (position < 0 || duration <= 0 || !playing || staged) return 1500L
        return when (duration - position) {
            in -1800L..2100L -> 330L
            in 2101L..5400L -> 800L
            else -> 1500L
        }
    }
}

/** A single-use signal for the newest body. Requests can overlap when the renderer seeks. */
internal class DlnaTransferHealth {
    private var sequence = 0L
    @Volatile private var brokenAt = -1L
    @Synchronized fun opened(): Long {
        brokenAt = -1L
        return ++sequence
    }
    @Synchronized fun interrupted(ticket: Long, now: Long): Boolean {
        if (ticket <= 0 || ticket != sequence) return false
        brokenAt = now
        return true
    }
    fun disconnectedFor(now: Long): Long {
        val since = brokenAt
        return if (since >= 0 && now - since in 0..30_000L) now - since else -1L
    }
}

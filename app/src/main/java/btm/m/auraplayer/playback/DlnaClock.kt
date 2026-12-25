// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import kotlin.math.abs

/** A DLNA position and its monotonic observation time. All consumers use the same clock. */
internal data class DlnaClock(
    private val anchorMs: Long,
    private val observedAt: Long,
    val playing: Boolean,
    private val correctionMs: Long = 0L,
    val preparing: Boolean = false,
) {
    fun at(now: Long, duration: Long = 0L): Long {
        val elapsed = if (playing && !preparing) (now - observedAt).coerceAtLeast(0) else 0L
        // Limit drift correction to 12.5% and stop correcting once the target is reached.
        val limit = elapsed / 8
        val position = anchorMs + elapsed + correctionMs.coerceIn(-limit, limit)
        return if (duration > 0) position.coerceIn(0, duration) else position.coerceAtLeast(0)
    }

    fun sample(remoteMs: Long, now: Long, running: Boolean): DlnaClock {
        val predicted = at(now)
        if (remoteMs < 0) return DlnaClock(predicted, now, running)
        // Many renderers truncate RelTime to whole seconds. The entire second is valid.
        val upper = if (remoteMs % 1000L == 0L) remoteMs + 1000L else remoteMs
        val error = predicted.coerceIn(remoteMs, upper) - predicted
        if (abs(error) >= 2500L || (!running && abs(error) >= 500L))
            return DlnaClock(remoteMs, now, running)
        return DlnaClock(predicted, now, running, if (running) error else 0L)
    }
}

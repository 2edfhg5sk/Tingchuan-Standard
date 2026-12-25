// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

/** Promotion is an optional system presentation of an already allowed notification. */
internal enum class IslandDelivery { OFF, CHANNEL_BLOCKED, NOTIFICATION, LIVE_REQUEST;
    companion object {
        fun choose(enabled:Boolean, permission:Boolean, channelEnabled:Boolean, promotion:Boolean,
                   playing:Boolean, test:Boolean=false):IslandDelivery = when {
            (!enabled && !test) || !permission -> OFF
            !channelEnabled -> CHANNEL_BLOCKED
            promotion && (playing || test) -> LIVE_REQUEST
            else -> NOTIFICATION
        }
    }
}

/** An initial cleanup can remove an orphaned card from a previous process. */
internal class IslandVisibility {
    // A task swipe dismisses the auxiliary lyrics card, even if the audio service stays alive.
    // A late worker from the old task must not post into the new task after a fast reopen.
    @Volatile var removed = false
        private set
    @Volatile var generation = 0L
        private set
    @Synchronized fun removeTask() { removed = true; generation++ }
    @Synchronized fun resumeTask() { removed = false }
    fun accepts(ticket: Long) = !removed && ticket == generation
    private var needsCancel=true
    private var cleanLegacy=true
    @Synchronized fun posted(){ needsCancel=true }
    @Synchronized fun cancelOnce(): Boolean {
        generation++
        return needsCancel.also { needsCancel=false }
    }
    @Synchronized fun cleanLegacyOnce()=cleanLegacy.also { cleanLegacy=false }
}

/** Preserve a real playback or cast session when the launcher's task goes away. */
internal fun keepPlaybackAfterRemoval(network: Boolean, playing: Boolean, requested: Boolean,
                                     ended: Boolean, failed: Boolean): Boolean =
    network || playing || (requested && !ended && !failed)

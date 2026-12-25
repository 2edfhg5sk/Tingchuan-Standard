// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Outcome of the background MV availability check for the currently playing song. */
internal enum class MvAvailability { UNKNOWN, CHECKING, AVAILABLE, UNAVAILABLE }

/**
 * Bounded per-song cache of MV availability results. Only definitive outcomes (available or
 * unavailable) are stored; transient failures stay unknown so a later playback retries.
 */
internal class MvAvailabilityCache(private val limit: Int = 512) {
    private val entries = LinkedHashMap<String, MvAvailability>(16, .75f, true)

    fun peek(key: String): MvAvailability? = entries[key]

    fun put(key: String, value: MvAvailability) {
        if (value != MvAvailability.AVAILABLE && value != MvAvailability.UNAVAILABLE) return
        entries[key] = value
        while (entries.size > limit.coerceAtLeast(1)) {
            val oldest = entries.entries.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
    }

    fun clear() = entries.clear()

    val size: Int get() = entries.size
}

/**
 * Decides the MV badge state for the playing [song]. Unsupported platforms and offline songs
 * never show a badge; definitive cached answers win over a fresh check.
 */
internal fun mvBadgeState(song: Song?, cached: MvAvailability?): MvAvailability = when {
    song == null || !mvSupports(song) -> MvAvailability.UNAVAILABLE
    cached == MvAvailability.AVAILABLE -> MvAvailability.AVAILABLE
    cached == MvAvailability.UNAVAILABLE -> MvAvailability.UNAVAILABLE
    else -> MvAvailability.CHECKING
}

/** Providers whose MV availability can be probed directly by platform id (MV search results). */
internal fun mvBadgeProvider(provider: String): String? = when (provider) {
    PROVIDER_QQ, "netease", KG, KG_APP, KW, BD, QS -> provider
    else -> null
}

/** Maps an MV probe result onto a cache value. Failures are never cached. */
internal fun mvAvailabilityOf(result: MvResult): MvAvailability = when (result) {
    is MvResult.Ready -> MvAvailability.AVAILABLE
    is MvResult.Unsupported -> MvAvailability.UNAVAILABLE
    is MvResult.Failed -> MvAvailability.UNKNOWN
}

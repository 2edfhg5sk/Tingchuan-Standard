package btm.m.auraplayer.data

/** A transport is temporary. Match the exact attempt even when two queue items share a key. */
internal class PlaybackAttempt(val song: Song, val tag: String, val token: Long, val sourceTrack: Song = song) {
    private var reported: Boolean? = null

    fun accept(key: String?, eventToken: Long?, playing: Boolean, failed: Boolean): Boolean? {
        if (key != song.key || token != eventToken || reported == false) return null
        if (failed) {
            reported = false
            return false
        }
        if (!playing || reported == true) return null
        reported = true
        return true
    }
}

internal fun canCommitQueueDrag(before: List<String>, current: List<String>, visibleCount: Int,
                                from: Int, to: Int, cancelled: Boolean): Boolean =
    !cancelled && from != to && from in 0 until visibleCount && to in 0 until visibleCount &&
        visibleCount <= before.size && before == current

/** Only retain recording metadata. Do not retain or serialize temporary URLs. */
internal class ReturnRoutes {
    data class Route(val original: Song, val source: Song, val tag: String, val denied: Boolean)
    private val slots = linkedMapOf<Long,Route>()
    fun put(token: Long, route: Route) {
        slots[token]=route
        if (slots.size>96) slots.remove(slots.keys.first())
    }
    fun get(token: Long?, key: String?): Route? = token?.let { slots[it] }?.takeIf { it.original.key==key }
    // A previous transport is a hint, never a permission to reuse a stream URL.
    fun manualCandidate(token: Long?, song: Song): Song? =
        get(token,song.key)?.takeUnless { it.denied }?.source
            ?.takeIf { it.cloud && !it.vip && Recording.playbackScore(song,it)!=null }
    fun clear() = slots.clear()
}

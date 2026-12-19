package btm.m.auraplayer.playback

/** MediaItem is immutable. Identity keeps different metadata/extras distinct for repeated IDs. */
internal class QueueSnapshot<T : Any> {
    private var items: List<T>? = null

    fun update(count: Int, timelineChanged: Boolean, read: (Int) -> T, write: (Int, T) -> Unit) {
        val previous = items
        if (!timelineChanged && previous?.size == count) return
        val next = List(count, read)
        next.forEachIndexed { index, item ->
            if (previous?.getOrNull(index) !== item) write(index, item)
        }
        items = next
    }
}

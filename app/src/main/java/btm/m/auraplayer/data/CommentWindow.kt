// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Account-scoped, bounded window for comments, accessed by the view model on main. */
internal class CommentWindow(
    private val capacity: Int = 24,
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    data class Key(val scope:String, val sort: CommentSort, val page:Int, val cursor:String)
    private data class Entry(val at:Long, val page:CommentPage)
    private val entries = LinkedHashMap<Key, Entry>(capacity, .75f, true)
    private var generation = 0L

    fun epoch() = generation
    fun clear() { generation++; entries.clear() }
    operator fun get(key:Key):CommentPage? {
        val entry = entries[key] ?: return null
        if (clock() - entry.at in 0L until 60_000L) return entry.page
        entries.remove(key)
        return null
    }
    fun put(key:Key, page:CommentPage, epoch:Long) {
        if (generation!=epoch || capacity<=0) return
        entries[key]=Entry(clock(),page)
        if (entries.size>capacity) entries.remove(entries.keys.first())
    }
}

/** A reply can belong to a parent that isn't on this page. Retain it until that parent arrives. */
internal fun remainingCommentReplies(
    pending:Map<String,List<Comment>>,
    page:List<Comment>,
    stillPending:Map<String,List<Comment>>,
): Map<String,List<Comment>> {
    val next = pending.toMutableMap()
    page.forEach { next.remove(it.id) }
    next.putAll(stillPending)
    return next
}

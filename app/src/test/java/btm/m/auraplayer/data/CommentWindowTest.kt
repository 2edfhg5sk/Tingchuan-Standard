// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class CommentWindowTest {
    private val key=CommentWindow.Key("userA.song",CommentSort.HOT,0,"a")
    private val page=CommentPage(listOf(Comment("1","A",own=true)))
    @Test fun accountSortCursorAndOffsetAreIsolated() {
        val cache=CommentWindow { 1L }
        cache.put(key,page,cache.epoch())
        assertSame(page,cache[key])
        assertNull(cache[key.copy(scope="userB.song")])
        assertNull(cache[key.copy(sort=CommentSort.LATEST)])
        assertNull(cache[key.copy(cursor="b")])
        assertNull(cache[key.copy(page=1)])
    }
    @Test fun lateResponsesCannotUndoExplicitRefreshOrDeletion() {
        val cache=CommentWindow { 1L }
        val old=cache.epoch()
        cache.clear()
        cache.put(key,page,old)
        assertNull(cache[key])
    }
    @Test fun expiryAndRecencyBoundMemory() {
        var now=100L
        val cache=CommentWindow(2) { now }
        cache.put(key,page,0)
        cache.put(key.copy(page=1),page,0)
        assertSame(page,cache[key])
        cache.put(key.copy(page=2),page,0)
        assertNull(cache[key.copy(page=1)])
        now+=60_000
        assertNull(cache[key])
    }
    @Test fun offPageRepliesSurviveUntilTheirParentArrives() {
        val pending=mapOf("one" to page.items,"two" to page.items)
        val next=remainingCommentReplies(pending,listOf(Comment("one","me")),emptyMap())
        assertEquals(setOf("two"),next.keys)
        assertEquals(next,remainingCommentReplies(next,listOf(Comment("two","me")),next))
        assertTrue(remainingCommentReplies(next,listOf(Comment("two","me")),emptyMap()).isEmpty())
    }
}

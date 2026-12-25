@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import androidx.media3.common.Player
import androidx.media3.exoplayer.source.ShuffleOrder
import btm.m.auraplayer.widget.persistedShuffleUpcoming
import org.junit.Assert.*
import org.junit.Test

class QueueMode63Test {
    private fun sequenceOf(order:ShuffleOrder):List<Int> {
        val rows=mutableListOf<Int>()
        var cursor=order.firstIndex
        repeat(order.length) {
            assertTrue(cursor in 0 until order.length)
            assertEquals(rows.lastOrNull() ?: -1,order.getPreviousIndex(cursor))
            rows.add(cursor)
            cursor=order.getNextIndex(cursor)
        }
        assertEquals(-1,cursor)
        assertEquals(rows.lastOrNull() ?: -1,order.lastIndex)
        assertEquals(order.length,rows.distinct().size)
        return rows
    }
    @Test fun replaceCurrentOrPreloadDoesNotRedrawShuffleOrder() {
        for (size in listOf(1,2,9,35,211)) for(seed in 1L..8L) {
            var order:ShuffleOrder=QueueShuffle.create(size,null,seed)
            val sequence=sequenceOf(order)
            for(slot in sequence) {
                order=order.cloneAndInsert(slot+1,1).cloneAndRemove(slot,slot+1)
            }
            assertEquals(sequence,sequenceOf(order))
            assertEquals(sequence,sequenceOf(QueueShuffle.create(size,sequence.joinToString(","),seed+99)))
            if(size>=3) assertEquals(sequence,sequenceOf(order.cloneAndInsert(3,2).cloneAndRemove(1,3)))
        }
    }
    @Test fun playerControlsRoundTripAllModesIncludingExplicitNextAndRestart() {
        var repeat=Player.REPEAT_MODE_OFF
        var shuffle=false
        var next=2
        val player=java.lang.reflect.Proxy.newProxyInstance(Player::class.java.classLoader,arrayOf(Player::class.java)) { _,method,args ->
            when(method.name) {
                "getRepeatMode" -> repeat
                "setRepeatMode" -> { repeat=args[0] as Int; null }
                "getShuffleModeEnabled" -> shuffle
                "setShuffleModeEnabled" -> { shuffle=args[0] as Boolean; null }
                "getCurrentMediaItemIndex" -> 1
                "getNextMediaItemIndex" -> next
                else -> error(method.name)
            }
        } as Player
        var mode=LIST_LOOP
        for((wanted,repeatFlag,shuffleFlag) in listOf(Triple(LIST_LOOP,Player.REPEAT_MODE_ALL,false),
            Triple(SHUFFLE,Player.REPEAT_MODE_ALL,true), Triple(TRACK_LOOP,Player.REPEAT_MODE_ONE,false),
            Triple(SEQUENTIAL,Player.REPEAT_MODE_OFF,false))) {
            assertEquals(wanted,mode)
            player.applyQueueMode(mode)
            assertEquals(wanted,player.queueMode())
            assertEquals(repeatFlag,repeat)
            assertEquals(shuffleFlag,shuffle)
            next=2
            assertEquals(2,player.nextMediaItemIndex)
            assertEquals(if(mode==TRACK_LOOP)QueueBoundary.REPLAY else QueueBoundary.ADVANCE,player.boundary())
            next=if(mode==SEQUENTIAL || mode==TRACK_LOOP)-1 else 0
            assertEquals(when(mode) { TRACK_LOOP -> QueueBoundary.REPLAY; SEQUENTIAL -> QueueBoundary.END; else -> QueueBoundary.ADVANCE },player.boundary())
            assertEquals(if(mode==SEQUENTIAL)0 else 1,player.replayIndex())
            mode=nextQueueMode(mode)
        }
        assertEquals(LIST_LOOP,mode)
    }
    @Test fun rebuildingMovingAndChangingQualityKeepsTheOrderWrapper() {
        var order:ShuffleOrder=QueueShuffle.create(0,null,63L)
        order=order.cloneAndSet(18,3).cloneAndMove(0,2,10)
        assertTrue(order is QueueShuffle)
        val seq=sequenceOf(order)
        assertEquals(18,seq.size)
        repeat(18) { order=order.cloneAndInsert(it+1,1).cloneAndRemove(it,it+1) }
        assertEquals(seq,sequenceOf(order))
        val larger=order.cloneAndInsert(6,1).cloneAndMove(1,2,3)
        assertEquals(19,sequenceOf(larger).size)
        assertEquals(18,sequenceOf(larger.cloneAndRemove(5,6)).size)
    }
    @Test fun actualQueueEditsStillUseValidMedia3Orders() {
        val order=QueueShuffle.create(6,"4,0,2,3,5,1")
        assertEquals(listOf(4,0,2,3,5,1),sequenceOf(order))
        assertEquals(9,sequenceOf(order.cloneAndInsert(2,3)).size)
        assertEquals(listOf(2,0,3,1),sequenceOf(order.cloneAndRemove(2,4)))
        assertEquals(0,sequenceOf(order.cloneAndClear()).size)
        assertEquals(3,sequenceOf(order.cloneAndClear().cloneAndInsert(0,3)).size)
        for (bad in listOf(null,"", "1,2,0,0","0,0,1", "1,2,-1", "1,2,3", "x,1,0", "1,2"))
            assertNull(QueueShuffle.decode(3,bad))
    }
    @Test fun remoteEndAndManualSkipAreSeparate() {
        assertEquals(QueueBoundary.REPLAY, queueBoundary(TRACK_LOOP,1,2))
        assertEquals(QueueBoundary.REPLAY, queueBoundary(LIST_LOOP,0,0))
        assertEquals(QueueBoundary.REPLAY, queueBoundary(SHUFFLE,0,0))
        assertEquals(QueueBoundary.ADVANCE,queueBoundary(SHUFFLE,7,1))
        assertEquals(QueueBoundary.ADVANCE,queueBoundary(LIST_LOOP,5,0))
        assertEquals(QueueBoundary.ADVANCE,queueBoundary(SEQUENTIAL,1,2))
        assertEquals(QueueBoundary.END,queueBoundary(SEQUENTIAL,2,-1))
        assertEquals(QueueBoundary.END,queueBoundary(SEQUENTIAL,0,0))
        assertEquals(QueueBoundary.END,queueBoundary(TRACK_LOOP,-1,-1))
        assertEquals(TRACK_LOOP,queueMode(Player.REPEAT_MODE_ONE,true))
        assertEquals(listOf(5,0),persistedShuffleUpcoming(2,8,5,0))
        assertEquals(listOf(0),persistedShuffleUpcoming(1,2,0,1))
        assertEquals(emptyList<Int>(),persistedShuffleUpcoming(2,8,-1,-1))
    }
}

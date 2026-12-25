// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.source.ShuffleOrder

/** Keep the permutation of queue positions when only a transport is replaced.
 * Media3 1.9 inserts replacements at toIndex before removing [fromIndex,toIndex).
 * Only the immediately preceding insertion can pair with the removal. No chain of
 * historical orders or media URLs is retained. Normal edits still use Media3. */
internal class QueueShuffle private constructor(
    private val order: ShuffleOrder, private val before: ShuffleOrder? = null,
    private val insertion: Int = -1, private val inserted: Int = 0,
) : ShuffleOrder by order {
    override fun cloneAndInsert(insertionIndex:Int,insertionCount:Int):ShuffleOrder {
        val next=order.cloneAndInsert(insertionIndex,insertionCount)
        if (insertionCount<=0 || insertionIndex<insertionCount) return QueueShuffle(next)
        return QueueShuffle(next,order,insertionIndex,insertionCount)
    }
    override fun cloneAndRemove(indexFrom:Int,indexToExclusive:Int):ShuffleOrder {
        if (before!=null && indexToExclusive==insertion && indexToExclusive-indexFrom==inserted)
            return QueueShuffle(before)
        return QueueShuffle(order.cloneAndRemove(indexFrom,indexToExclusive))
    }
    override fun cloneAndSet(mediaItemCount:Int,startIndex:Int):ShuffleOrder =
        QueueShuffle(order.cloneAndSet(mediaItemCount,startIndex))
    override fun cloneAndMove(fromIndex:Int,toIndex:Int,newIndex:Int):ShuffleOrder =
        QueueShuffle(order.cloneAndMove(fromIndex,toIndex,newIndex))
    override fun cloneAndClear():ShuffleOrder = QueueShuffle(order.cloneAndClear())

    companion object {
        const val KEY="shuffle.order.v1"
        fun create(count:Int, encoded:String?, seed:Long=System.nanoTime()):QueueShuffle {
            val saved=decode(count,encoded)
            return QueueShuffle(if(saved==null) ShuffleOrder.DefaultShuffleOrder(count,seed)
                else ShuffleOrder.DefaultShuffleOrder(saved,seed))
        }
        fun decode(count:Int, encoded:String?):IntArray? {
            if(count<=0 || encoded.isNullOrEmpty() || encoded.length<count || encoded.length>count*11L)return null
            val seen=BooleanArray(count)
            val result=IntArray(count)
            var n=0
            for (field in encoded.splitToSequence(',')) {
                val index=field.toIntOrNull() ?: return null
                if(n>=count || index !in result.indices || seen[index]) return null
                result[n++]=index
                seen[index]=true
            }
            return result.takeIf { n==count }
        }
        fun encode(timeline:Timeline):String? {
            val count=timeline.windowCount
            if(count<=1) return null
            var index=timeline.getFirstWindowIndex(true)
            val encoded=StringBuilder(count*4)
            repeat(count) {
                if(index !in 0 until count) return null
                if(it>0)encoded.append(',')
                encoded.append(index)
                index=timeline.getNextWindowIndex(index,Player.REPEAT_MODE_OFF,true)
            }
            return encoded.toString().takeIf { index==C.INDEX_UNSET }
        }
    }
}

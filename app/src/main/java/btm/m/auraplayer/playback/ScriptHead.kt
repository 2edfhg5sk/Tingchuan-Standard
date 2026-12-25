@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import androidx.media3.datasource.*
import java.io.Closeable

/** Single owner at a time: an expired job cannot close a stream already handed to the player. */
internal class NextSlot<T:Closeable> {
    private var generation=0L
    private var entry:Pair<String,T>?=null
    private var stopped=false

    @Synchronized fun begin():Long = ++generation
    fun offer(ticket:Long, key:String, value:T):Boolean {
        val old=synchronized(this){
            if (stopped || ticket!=generation) return false
            entry.also { entry=key to value }
        }
        old?.second?.let { runCatching { it.close() } }
        return true
    }
    @Synchronized fun take(key:String):T? {
        val hit=entry ?: return null
        if(hit.first!=key)return null
        entry=null
        return hit.second
    }
    fun expire(value:T) {
        synchronized(this) {
            if(entry?.second !== value)return
            entry=null
        }
        runCatching { value.close() }
    }
    fun shutdown(){
        val old=synchronized(this) {
            stopped=true
            entry.also { entry=null }
        }
        old?.second?.let { runCatching { it.close() } }
    }
}

/** Reuse the same isolated response. No URL on disk, range stitching or second client. */
internal class ScriptHead(private val source:DataSource):DataSource by source, Closeable {
    private val bytes=ByteArray(128*1024)
    private var filled=0
    private var cursor=0
    var total=-1L
        private set
    fun prime(spec:DataSpec):Int {
        total=source.open(spec)
        while(filled<bytes.size && !Thread.currentThread().isInterrupted){
            val n=source.read(bytes,filled,bytes.size-filled)
            if(n<=0) break
            filled+=n
        }
        return filled
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
        if(length==0)return 0
        if(cursor==filled)return source.read(buffer,offset,length)
        val count=minOf(filled-cursor,length)
        bytes.copyInto(buffer,offset,cursor,cursor+count)
        cursor+=count
        return count
    }
    override fun close()=source.close()
}

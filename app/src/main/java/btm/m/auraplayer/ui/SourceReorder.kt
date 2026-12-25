// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import kotlin.math.*

/** All coordinates are in the workshop viewport, including the parts covered by the app bars. */
internal object SourceDragPolicy {
    fun step(y:Float,top:Float,bottom:Float,first:Float,last:Float,density:Float,ms:Float):Float {
        if(bottom<=top || density<=0f || !y.isFinite()) return 0f
        val zone=min(76f*density,(bottom-top)*.25f)
        val proximity=when {
            y<top+zone -> (y-top-zone)/zone
            y>bottom-zone -> (y-bottom+zone)/zone
            else -> return 0f
        }.coerceIn(-1f,1f)
        val speed=proximity*(.28f+.72f*abs(proximity))*780f*density
        val delta=speed*ms.coerceIn(0f,34f)/1000f
        return delta.coerceIn(min(first-top,0f),max(last-bottom,0f))
    }
    inline fun target(from:Int,center:Float,range:IntRange,measured:(Int)->Float?):Int {
        var i=from
        while(i<range.last) {
            if(center < (measured(i+1) ?: break)) break
            i++
        }
        while(i>range.first) {
            if(center > (measured(i-1) ?: break)) break
            i--
        }
        return i
    }
    fun extend(current:IntRange,target:Int,direction:Int,count:Int):IntRange = when {
        direction<0 && target==current.first && current.first>0 -> max(0,current.first-10)..current.last
        direction>0 && target==current.last && current.last<count-1 -> current.first..min(count-1,current.last+10)
        else -> current
    }
}

internal class SourceViewport(val list:LazyListState) {
    var layout:LayoutCoordinates?=null
    val top get()=list.layoutInfo.beforeContentPadding.toFloat()
    val bottom get()=list.layoutInfo.run { (viewportSize.height-afterContentPadding).toFloat() }
}

/** The entire source editor is ONE lazy item. Track its child rows, not lazy item indices. */
internal class SourceReorder(
    private val viewport:SourceViewport,
    private val keys:List<String>,
    private val visible:List<String>,
    private val page:Int,
    private val density:Float,
) {
    private val list get()=viewport.list
    private val positions=mutableMapOf<String,LayoutCoordinates>()
    private val pageStart=page*10
    private val pageEnd=min(pageStart+10,visible.size)
    private val initial:IntRange=run {
        val pageKeys=visible.subList(pageStart,pageEnd).toSet()
        val start=keys.indexOfFirst { it in pageKeys }
        if(start<0) IntRange.EMPTY else start..keys.indexOfLast { it in pageKeys }
    }
    private var range:IntRange by mutableStateOf<IntRange>(initial)
    var active by mutableStateOf<String?>(null)
        private set
    var target by mutableIntStateOf(-1)
        private set
    private var from=-1
    private var height=0f
    private var anchor=0f
    private var finger=0f
    private var down=0f
    private var moved=false
    private var translation by mutableFloatStateOf(0f)
    private var prependAnchor:Float?=null
    val first get()=if(active==null) pageStart else min(pageStart,visible.indexOf(keys[range.first]).coerceAtLeast(0))
    val end get()=if(active==null) pageEnd else max(pageEnd,visible.indexOf(keys[range.last])+1)

    fun measured(key:String,coordinates:LayoutCoordinates) { positions[key]=coordinates }
    fun forget(key:String) { positions.remove(key) }
    private fun topOf(key:String):Float? {
        val host=viewport.layout?.takeIf { it.isAttached } ?: return null
        val row=positions[key]?.takeIf { it.isAttached } ?: return null
        return host.localPositionOf(row,Offset.Zero).y.takeIf { it.isFinite() }
    }
    private fun heightOf(key:String)=(positions[key]?.size?.height ?: 0).toFloat()
    private fun middle(i:Int)=topOf(keys[i])?.let { it+heightOf(keys[i])*.5f }
    fun start(key:String,y:Float) {
        val index=keys.indexOf(key)
        if(active!=null || index !in initial)return
        val top=topOf(key) ?: return
        height=heightOf(key)
        if(height<1f)return
        anchor=y.coerceIn(0f,height)
        down=top+anchor;finger=down;moved=false
        range=initial;target=index;from=index;translation=0f;active=key
    }
    fun drag(key:String,dy:Float) {
        if(active!=key)return
        finger+=dy
        if(abs(finger-down)>3*density)moved=true
        if(moved)update()
    }
    private fun update() {
        val key=active ?: return
        val origin=topOf(key) ?: return
        if(!moved || prependAnchor!=null)return
        val center=finger-anchor+height*.5f
        target=SourceDragPolicy.target(from,center,range,::middle)
        val firstTop=topOf(keys[range.first]) ?: origin
        val lastBottom=topOf(keys[range.last])?.plus(heightOf(keys[range.last])) ?: origin+height
        translation=(finger-anchor).coerceIn(firstTop,max(firstTop,lastBottom-height))-origin
        val direction=when {
            finger<down && finger-anchor<firstTop+height*.2f -> -1
            finger>down && finger-anchor+height>lastBottom-height*.2f -> 1
            else -> 0
        }
        val next=SourceDragPolicy.extend(range,target,direction,keys.size)
        if(next.first<range.first)prependAnchor=origin
        range=next
    }
    fun shift(index:Int):Float=when {
        active==null || index<0 -> 0f
        index==from -> translation
        from<index && index<=target -> -height
        target<=index && index<from -> height
        else -> 0f
    }
    fun rank(index:Int):Int=when {
        active==null || index<0 -> index
        index==from -> target
        from<index && index<=target -> index-1
        target<=index && index<from -> index+1
        else -> index
    }
    suspend fun follow(key:String) {
        var lastFrame=withFrameNanos { it }
        while(active==key) {
            val frame=withFrameNanos { it }
            val elapsed=(frame-lastFrame)/1_000_000f
            lastFrame=frame
            if(active!=key || !moved)continue
            val firstTop=topOf(keys[range.first]) ?: continue
            val lastBottom=topOf(keys[range.last])?.plus(heightOf(keys[range.last])) ?: continue
            val before=prependAnchor
            if(before!=null) {
                // Preserve the original row's on-screen anchor when adding the previous page above it.
                val after=topOf(key) ?: continue
                prependAnchor=null
                list.scrollBy(after-before)
                update()
                continue
            }
            val delta=SourceDragPolicy.step(finger,viewport.top,viewport.bottom,firstTop,lastBottom,density,elapsed)
            if(abs(delta)>.01f)list.scrollBy(delta)
            if(active==key)update()
        }
    }
    /** Preserve the visible slice when dropping a row from a temporarily extended page. */
    fun finish(key:String,cancel:Boolean=false):Int? {
        if(active!=key)return null
        if(!cancel)update()
        val dest=target.takeIf { !cancel && moved && it!=from && it in keys.indices }
        if(range!=initial) {
            val start=dest?.let { visible.indexOf(keys[it]).coerceAtLeast(0)/10*10 } ?: pageStart
            val firstY=topOf(visible[first]);val pageY=topOf(visible[start])
            val editor=list.layoutInfo.visibleItemsInfo.firstOrNull { it.key=="workshop_scripts" }
            if(editor!=null && firstY!=null && pageY!=null) {
                list.requestScrollToItem(editor.index,-editor.offset-(pageY-firstY).roundToInt())
            }
        }
        active=null;from=-1;target=-1;translation=0f;prependAnchor=null;range=initial
        return dest
    }
    suspend fun reveal(key:String,center:Boolean) {
        repeat(5) {
            withFrameNanos { it }
            val y=topOf(key) ?: return@repeat
            val top=viewport.top;val bottom=viewport.bottom;val h=heightOf(key)
            if(bottom<=top || h<=0f)return@repeat
            val delta=when {
                center -> y+h/2-(top+bottom)/2
                y<top -> y-top-6*density
                y+h>bottom -> y+h-bottom+6*density
                else -> 0f
            }
            if(abs(delta)>1f)list.animateScrollBy(delta)
            return
        }
    }
}

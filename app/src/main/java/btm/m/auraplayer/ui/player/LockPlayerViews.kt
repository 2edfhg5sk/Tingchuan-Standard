// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.ui.player

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import android.widget.SeekBar
import btm.m.auraplayer.data.ScreenPlayerConfig
import btm.m.auraplayer.playback.PlaybackService
import btm.m.auraplayer.ui.*
import kotlin.math.*

/** The lock screen uses a small, read-only window of lyric rows. No text selection or lyric editor. */
internal class LockLyrics(context:Context):View(context) {
    private val d=resources.displayMetrics.density
    private var rows=emptyList<Row>()
    private data class Row(val index:Int,val text:TimedLyricText,val sub:TimedLyricText?)
    private var current:SurfaceFrame?=null
    private var index=-1
    private var size=0f
    private var shift=0
    private var start=0L
    private var gap=0f
    private var ink=Color.WHITE
    private var inkActive=Color.WHITE
    private var many=false
    private var translate=false
    private var sweep=false
    private var motion=false
    private var scale=1f
    fun bind(f:SurfaceFrame,c:ScreenPlayerConfig,color:Int,accent:Int,sp:Float,full:Boolean) {
        val prev=current
        val next=f.index.coerceAtLeast(0)
        val changed=prev?.song?.key!=f.song.key || prev.lines!==f.lines || prev.face!==f.face
        val nextSize=sp*d*resources.configuration.fontScale.coerceIn(.85f,1.6f)
        val refresh=changed || size!=nextSize || translate!=c.translation || next!=index || full!=many
        current=f;ink=color;inkActive=accent;many=full;translate=c.translation;size=nextSize;sweep=c.sweep
        motion=!f.reduced && ValueAnimator.areAnimatorsEnabled()
        if(refresh) {
            shift=if(!changed && motion && abs(next-index)==1) next-index else 0
            start=SystemClock.elapsedRealtime();index=next
            rebuild()
        }
        invalidate()
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) { super.onSizeChanged(w,h,oldw,oldh);rebuild() }
    private fun rebuild() {
        val f=current ?: return
        if(height<=0) return
        val hasSub=translate && (index-3..index+3).any { i -> f.lines.getOrNull(i)?.let { !it.translation.isNullOrBlank() || !it.roma.isNullOrBlank() }==true }
        scale=min(1f,height/(size*if(hasSub)2.63f else 1.65f)).coerceAtLeast(.55f)
        val em=size*scale
        val pad=if(many) 20*d else 9*d
        val count=if(many) max(2,min(8,ceil(height/(em*3f)).toInt()+1)) else 1
        rows=(index-count..index+count).mapNotNull { i ->
            val source=f.lines.getOrNull(i) ?: return@mapNotNull null
            val translated=if(translate) source.translation?.takeIf { it.isNotBlank() } ?: source.roma else null
            Row(i,TimedLyricText(source.text,em,f.face,true,.014f),
                translated?.takeIf { it.isNotBlank() }?.let { TimedLyricText(it,em*.66f,f.face) })
        }
        gap=(rows.maxOfOrNull { it.text.height+(it.sub?.height ?: 0f) } ?: em)+pad
        contentDescription=f.lines.getOrNull(index)?.text.orEmpty()
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val f=current ?: return
        val now=SystemClock.elapsedRealtime()
        val at=f.position(now)
        val t=if(shift!=0 && motion)((now-start)/300f).coerceIn(0f,1f) else 1f
        val slide=(1f-t)*(1f-t)*(1f-t)*shift
        val widthPx=width-6*d
        var moving=false
        for(row in rows) {
            val relative=row.index-index+slide
            if(!many && abs(relative)>=1f)continue
            val middle=height/2f+relative*(if(many)gap else 11*d)
            if(middle<0f || middle>height)continue
            val distance=abs(relative)
            val currentLine=row.index==f.index
            val intensity=(1f-distance).coerceIn(0f,1f)
            val alpha=if(many) (.6f+.4f*intensity-.35f*(abs(middle-height*.5f)/(height*.5f))).coerceIn(.18f,1f) else intensity
            val subHeight=row.sub?.let { it.height+3*d } ?: 0f
            val line=f.lines[row.index]
            if(currentLine && (row.text.width>widthPx || (row.sub?.width ?: 0f)>widthPx || line.hasWordTiming() && sweep))moving=true
            val col=if(currentLine) inkActive else ink
            val ratio=((at-line.start).toFloat()/(line.end-line.start).coerceAtLeast(1)).coerceIn(0f,1f)
            val left=3*d
            row.text.draw(canvas,left,middle-subHeight*.5f,widthPx,col,alpha,line.takeIf { currentLine },at,sweep,centered=!many)
            row.sub?.draw(canvas,left,middle+row.text.height*.5f+1.5f*d,widthPx,ink,alpha*.77f,offset=ratio,centered=!many)
        }
        if(isShown && motion && (t<1 || f.clock.isPlaying && moving))postInvalidateDelayed(if(t<1)16L else 32L)
    }
}

@SuppressLint("AppCompatCustomView")
internal class SurfaceTimeline(context:Context,private val showTimes:Boolean=false):SeekBar(context) {
    val tracking get()=dragKey!=null
    var onTracking:((Boolean)->Unit)?=null
    private val times=Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        textAlign=Paint.Align.CENTER
    }
    private var trackInset=0
    private var elapsedSecond=-1L
    private var durationMs=-1L
    private var elapsedLabel=""
    private var durationLabel=""
    private val d=resources.displayMetrics.density
    private val river=RiverLine(d)
    private var color=Color.WHITE
    private var ripple=false
    private var frame:SurfaceFrame?=null
    private var dragKey:String?=null
    private var cancelled=false
    override fun onTouchEvent(event:android.view.MotionEvent):Boolean {
        if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN)cancelled=false
        if(event.actionMasked==android.view.MotionEvent.ACTION_CANCEL)cancelled=true
        val handled=super.onTouchEvent(event)
        if(event.actionMasked==android.view.MotionEvent.ACTION_UP || event.actionMasked==android.view.MotionEvent.ACTION_CANCEL)cancelled=false
        return handled
    }
    fun cancelTracking() {
        if(dragKey!=null) {
            cancelled=true
            dragKey=null
            onScrub?.invoke(null)
            onTracking?.invoke(false)
        }
    }
    override fun onDetachedFromWindow() {
        cancelTracking()
        super.onDetachedFromWindow()
    }
    var onScrub:((Long?)->Unit)?=null
    init {
        max=10000
        contentDescription="播放进度"
        background=null
        thumb=null
        setPadding((8*d).toInt(),0,(8*d).toInt(),0)
        setOnSeekBarChangeListener(object:OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar:SeekBar) {
                dragKey=frame?.song?.key
                onTracking?.invoke(true)
            }
            override fun onStopTrackingTouch(bar:SeekBar) {
                if(isEnabled && !cancelled && isAttachedToWindow) dragKey?.let { PlaybackService.activeInstance?.surfaceSeek(it,progress/10000f) }
                dragKey=null;onScrub?.invoke(null);onTracking?.invoke(false)
            }
            override fun onProgressChanged(bar:SeekBar,value:Int,user:Boolean) {
                if(!user || !isEnabled || cancelled)return
                val active=frame ?: return
                if(dragKey!=null) onScrub?.invoke((active.clock.durationMs*(value/10000.0)).toLong())
                else PlaybackService.activeInstance?.surfaceSeek(active.song.key,value/10000f)
            }
        })
    }
    fun update(next:SurfaceFrame,ink:Int,showRipples:Boolean,canSeek:Boolean) {
        if(dragKey!=null && (next.song.key!=dragKey || !canSeek || next.clock.durationMs<=0L)) cancelTracking()
        frame=next;color=ink;ripple=showRipples && !next.reduced && ValueAnimator.areAnimatorsEnabled()
        val duration=next.clock.durationMs
        if(showTimes && durationMs!=duration) {
            durationMs=duration
            durationLabel=if(duration>0) SurfacePolicy.time(duration) else "–:––"
            times.textSize=d*(if(duration>=3600000L)9.5f else 10.5f)
            updateTimeInsets(width)
        }
        isEnabled=canSeek && duration>0
        if(dragKey==null)progress=if(duration>0)((next.clock.positionMs.toDouble()/duration)*10000).roundToInt().coerceIn(0,10000) else 0
        invalidate()
    }
    private fun updateTimeInsets(w:Int) {
        val wanted=if(durationMs>=3600000L)62 else 48
        trackInset=if(w>(wanted*2+70)*d) (wanted*d).roundToInt() else 0
        val inset=if(trackInset>0)trackInset else (15*d).roundToInt()
        setPadding(inset,0,inset,0)
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        if(showTimes && w!=oldw) updateTimeInsets(w)
        super.onSizeChanged(w,h,oldw,oldh)
    }
    override fun onDraw(canvas:Canvas) {
        val f=frame ?: return
        val at=f.position(SystemClock.elapsedRealtime())
        val animate=ripple && f.clock.isPlaying && dragKey==null
        if(showTimes && trackInset>0) {
            val seconds=(if(tracking || kotlin.math.abs(progress/10000.0*durationMs-at)>900.0)(progress/10000.0*durationMs).toLong() else at)/1000
            if(seconds!=elapsedSecond) {
                elapsedSecond=seconds
                elapsedLabel=SurfacePolicy.time(seconds*1000)
            }
            times.color=fadeInk(color,if(tracking)1f else .69f)
            val base=(height-times.descent()-times.ascent())*.5f
            val x=trackInset*.52f
            canvas.drawText(elapsedLabel,x,base,times)
            canvas.drawText(durationLabel,width-x,base,times)
        }
        if(showTimes && !tracking && !ripple) {
            val start=paddingLeft.toFloat()
            val space=(width-paddingLeft-paddingRight).coerceAtLeast(0)
            times.strokeCap=Paint.Cap.ROUND;times.strokeWidth=d*3.6f
            times.color=fadeInk(color,.21f);canvas.drawLine(start,height/2f,start+space,height/2f,times)
            times.color=fadeInk(color,.94f);canvas.drawLine(start,height/2f,start+space*progress/10000f,height/2f,times)
        } else river.draw(canvas,paddingLeft.toFloat(),width-paddingRight.toFloat(),height/2f,progress/10000f,color,at,animate,true)
        if(isShown && animate) postInvalidateDelayed(36)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.os.SystemClock
import android.view.*
import android.widget.*
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.R
import btm.m.auraplayer.data.*
import btm.m.auraplayer.lyrics.LyricLine
import btm.m.auraplayer.ui.player.SurfaceTimeline
import kotlin.math.*

internal interface CapsuleCallbacks {
    val followGlass:Boolean
    fun resize(w:Int,h:Int,radius:Float,stable:Boolean)
    fun drag(delta:Int,commit:Boolean)
    fun action(key:String,action:PillAction)
    fun unlock():Boolean
    fun closeCapsule()
    fun landed()
}

/** Layout, preview and live rendering use the exact same text metrics. A real overlay only grows
 * to the larger of the old and new bounds during a transition, never across the display. */
internal class CapsuleView(context:Context, private val callbacks:CapsuleCallbacks?=null):FrameLayout(context) {
    private val d=resources.displayMetrics.density
    private fun dp(px:Float)=px*d
    private fun px(v:Int)=(v*d).roundToInt()
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private val doubleSlop=ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()
    private val fill=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    private val timer=Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize=dp(8.4f);textAlign=Paint.Align.CENTER; typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private val bounds=RectF()
    private val coverRect=RectF()
    private val albumClip=Path()
    private val bodyClip=Path()
    private val lights=CapsuleLights(d)
    private val morph=CapsuleMorph()
    private val flightClock=CapsuleExitClock()
    val firstBufferMs get()=flightClock.firstBufferMs
    fun startTransfer(at:Long,ms:Int) {
        flightClock.start(at,ms)
        landingQueued=false
    }
    val flightFrames get()=flightClock.frames
    private val heading=CapsuleHeading(context)
    private var highRate=false
    private var focusStep=0
    private val blurSteps by lazy { arrayOf(null,*floatArrayOf(1.5f,3f,5f,7f).map {
        RenderEffect.createBlurEffect(d*it,d*it,Shader.TileMode.CLAMP)
    }.toTypedArray()) }
    private fun preferHighRate(active:Boolean) {
        if(android.os.Build.VERSION.SDK_INT>=35 && highRate!=active) {
            highRate=active
            requestedFrameRate=if(active)View.REQUESTED_FRAME_RATE_CATEGORY_HIGH else View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
        }
    }
    private val widthSpring=CapsuleSpring()
    private val heightSpring=CapsuleSpring()
    private val radiusSpring=CapsuleSpring()
    private val press=CapsuleSpring().also { it.snap(1f) }
    private var morphing=false
    private var landingQueued=false
    internal var landing:CapsuleLanding?=null
    private val controlsSpring=CapsuleSpring()
    private val menuSpring=CapsuleSpring()
    private val headerSpring=CapsuleSpring()
    private var headerNow=0f
    private var durationMs=300
    private var panelChanged=false
    private var shapeChanged=false
    private var outsideDismissed=false
    private var cornerNow=0f
    private var menuAmount=0f
    private var toolbarAmount=0f
    private var glint:LinearGradient?=null
    private val river=RiverLine(d)
    private val src=Rect()
    private val buttonStrip=LinearLayout(context).apply { gravity=Gravity.CENTER;orientation=LinearLayout.HORIZONTAL }
    private val menu=LinearLayout(context).apply { gravity=Gravity.CENTER;orientation=LinearLayout.HORIZONTAL }
    private val tools=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL;visibility=View.GONE }
    private val seek=SurfaceTimeline(context,showTimes=true)
    private val buttons=mutableListOf<ImageButton>()
    private val optionsButton=ImageButton(context)
    private var textButton:TextView?=null
    private var cfg=CapsuleConfig()
    private var frame:SurfaceFrame?=null
    private var limit=0
    private var high=0
    private var expanded=false
    private var more=false
    private var mini=false
    private var old:Caption?=null
    private var folded:Caption?=null
    private var caption:Caption?=null
    private var previousArt:Bitmap?=null
    private var artChanged=0L
    private var cachedTime=""
    private var second=-1L
    private var widthTo=0f
    private var heightTo=0f
    private var widthNow=0f
    private var heightNow=0f
    private var headerHeight=0f
    private var transitionAt=0L
    private var tweening=false
    private var glassResize=false
    private var hasBackdrop=false
    private var glassSince=0L
    internal fun setBackdrop(live:Boolean) {
        if(live==hasBackdrop)return
        hasBackdrop=live
        glassSince=SystemClock.elapsedRealtime()
        invalidate()
    }
    // Cross-window blur follows the actual window, not the Canvas clip. For a lyric/translation
    // resize sample in the animation phase, before WindowManager's traversal. Draw against the
    // bounds it actually applied. Keep the blur radius intact, even if a frame arrives late.
    private val glassFrame=object:Runnable {
        override fun run() {
            if(!glassResize || !tweening || !isAttachedToWindow)return
            val at=SystemClock.elapsedRealtime()
            val w=widthSpring.sample(at).roundToInt().coerceIn(1,limit)
            val h=heightSpring.sample(at).roundToInt().coerceIn(1,high)
            callbacks?.resize(w,h,min(w,h)*.5f,true)
            invalidate()
            if(at-transitionAt<durationMs*1.22f && isAttachedToWindow)postOnAnimation(this)
        }
    }
    private var surface=0
    private var tintFrom=0
    private var tintTo=0
    private var tintAt=0L
    private var highlight=Color.WHITE
    private var shadow:LinearGradient?=null
    private var lastSpin=0L
    private var spin=0f
    private var oldControls=""
    private var animate=false
    private val collapse=Runnable { if(expanded && !seek.tracking) panel(false,false) }
    private data class Caption(val key:String,val text:TimedLyricText,val sub:TimedLyricText?,val line:LyricLine?,
        val header:Float,val art:Float,val progress:Boolean,val time:Boolean,val before:Float,val after:Float,val mini:Boolean)
    init {
        setWillNotDraw(false)
        clipChildren=false
        isClickable=callbacks!=null
        isFocusable=callbacks!=null
        if(callbacks!=null) {
            seek.onTracking={ if(it) removeCallbacks(collapse) else autoHide() }
            val titleRow=LinearLayout(context).apply {
                orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
                addView(heading,LinearLayout.LayoutParams(0,-1,1f))
                addView(optionsButton.apply {
                    background=null;scaleType=ImageView.ScaleType.FIT_CENTER
                    setImageResource(R.drawable.ic_player_more);imageTintList=ColorStateList.valueOf(0xffeeeeee.toInt())
                    setPadding(px(11),px(13),px(13),px(11));contentDescription="快捷菜单"
                    setOnClickListener { dispatch(PillAction.MORE) }
                },LinearLayout.LayoutParams(px(48),px(48)).apply {rightMargin=px(7)})
            }
            tools.addView(titleRow,LinearLayout.LayoutParams(-1,px(80)))
            tools.addView(seek,LinearLayout.LayoutParams(-1,px(34)))
            tools.addView(buttonStrip,LinearLayout.LayoutParams(-1,px(53)))
            tools.addView(menu,LinearLayout.LayoutParams(-1,px(44)))
            addView(tools,LayoutParams(-1,-2,Gravity.TOP))
            val actions=listOf(PillAction.PLAYER,PillAction.PREVIOUS,PillAction.PLAY,PillAction.NEXT,PillAction.LIKE)
            for(action in actions) {
                val btn=ImageButton(context).apply {
                    background=null;scaleType=ImageView.ScaleType.FIT_CENTER
                    val pad=px(when(action) {
                        PillAction.LIKE -> 10
                        PillAction.PLAY -> 13
                        PillAction.PLAYER -> 12
                        else -> 16
                    })
                    setPadding(pad,pad,pad,pad)
                    contentDescription=action.title
                    setOnClickListener { dispatch(action,control=true) }
                }
                buttons.add(btn); buttonStrip.addView(btn,LinearLayout.LayoutParams(0,-1,1f))
            }
            for(title in listOf("翻译","迷你","锁定","关闭")) {
                val b=TextView(context).apply {
                    gravity=Gravity.CENTER;textSize=13f;text=title;isSingleLine=true
                    setOnClickListener {
                        if(cfg.locked)return@setOnClickListener
                        when(title) {
                            "翻译" -> {
                                (context.applicationContext as? AuraApplication)?.surfaceSettings?.update {
                                    it.copy(second=!it.second,sub=PillSub.AUTO,text=PillText.LYRIC)
                                }
                                autoHide()
                            }
                            "迷你" -> dispatch(PillAction.MINI)
                            "锁定" -> dispatch(PillAction.LOCK)
                            else -> callbacks.closeCapsule()
                        }
                    }
                }
                if(title=="翻译") textButton=b
                menu.addView(b,LinearLayout.LayoutParams(0,-1,1f))
            }
        }
    }
    private fun autoHide() {
        removeCallbacks(collapse)
        if(expanded && !seek.tracking) postDelayed(collapse,5500L)
    }
    private fun panel(show:Boolean,options:Boolean) {
        shapeChanged=expanded!=show
        val menuOpen=options && show && !cfg.locked
        panelChanged=shapeChanged || more!=menuOpen
        expanded=show;more=menuOpen
        if(show) mini=false
        if(!expanded) seek.cancelTracking()
        autoHide(); refresh(force=false)
    }
    fun outsideTouch() {
        // Also suppress a pending single tap if another window is touched during the double-tap timeout.
        outsideDismissed=true
        cancelLockedPress()
        if(CapsuleMotion.outside(expanded,landing!=null)) panel(false,false)
    }
    // While pinned, ignore the user's drag/swipe/cover shortcuts. A hold anywhere, including over
    // a transport button, consumes the entire pointer sequence even if settings change before UP.
    private var lockedSequence=false
    private var lockedTap=false
    private var pressedControl:ImageButton?=null
    private val location=IntArray(2)
    private val unlockAfterHold=Runnable {
        if(lockedTap && cfg.locked && isAttachedToWindow) {
            cancelLockedPress()
            performLongClick()
        }
    }
    private fun cancelLockedPress() {
        removeCallbacks(unlockAfterHold)
        pressedControl?.isPressed=false;pressedControl=null;lockedTap=false
    }
    private fun lockedTouch(ev:MotionEvent):Boolean {
        if(ev.actionMasked==MotionEvent.ACTION_DOWN) {
            cancelLockedPress()
            lockedSequence=true;outsideDismissed=false
            downX=ev.rawX;downY=ev.rawY;downKey=frame?.song?.key.orEmpty()
            lockedTap=CapsuleMotion.inside(ev.x-bounds.left,ev.y-bounds.top,bounds.width(),bounds.height(),cornerNow)
            if(lockedTap) {
                removeCallbacks(collapse)
                if(expanded && toolbarAmount>.96f) pressedControl=buttons.firstOrNull { button ->
                    button.getLocationOnScreen(location)
                    downX>=location[0] && downX<location[0]+button.width && downY>=location[1] && downY<location[1]+button.height
                }
                pressedControl?.isPressed=true
                postDelayed(unlockAfterHold,ViewConfiguration.getLongPressTimeout().toLong())
            }
        } else if(!cfg.locked || ev.pointerCount!=1 || ev.actionMasked==MotionEvent.ACTION_CANCEL ||
            abs(ev.rawX-downX)>slop || abs(ev.rawY-downY)>slop) cancelLockedPress()
        if(ev.actionMasked==MotionEvent.ACTION_UP || ev.actionMasked==MotionEvent.ACTION_CANCEL) {
            val button=pressedControl
            val commit=lockedTap && !outsideDismissed && downKey==frame?.song?.key
            cancelLockedPress();lockedSequence=false
            if(commit) { if(button!=null)button.performClick() else performClick() }
            autoHide()
        }
        return true
    }
    override fun dispatchTouchEvent(ev:MotionEvent):Boolean {
        if(ev.actionMasked==MotionEvent.ACTION_OUTSIDE) { outsideTouch();return true }
        if(ev.actionMasked==MotionEvent.ACTION_DOWN && expanded && !awaitingSecondTap(ev) && !bounds.isEmpty &&
            !CapsuleMotion.inside(ev.x-bounds.left,ev.y-bounds.top,bounds.width(),bounds.height(),cornerNow)) {
            outsideTouch()
            return true
        }
        if(ev.actionMasked==MotionEvent.ACTION_DOWN)lockedSequence=false
        if(lockedSequence || cfg.locked && ev.actionMasked==MotionEvent.ACTION_DOWN)return lockedTouch(ev)
        return super.dispatchTouchEvent(ev)
    }
    private fun dispatch(action:PillAction,control:Boolean=false) {
        if(callbacks==null || !isAttachedToWindow) return
        if(cfg.locked && !CapsuleMotion.lockedAction(action,control && expanded))return
        val key=frame?.song?.key ?: return
        autoHide()
        when(action) {
            PillAction.EXPAND -> panel(!expanded,false)
            PillAction.MORE -> panel(true,!more)
            PillAction.MINI -> { mini=!mini; panel(false,false) }
            PillAction.NONE -> Unit
            else -> callbacks.action(key,action)
        }
    }
    private var downX=0f
    private var downY=0f
    private var downKey=""
    private var pressCover=false
    private var tapHandled=false
    private var vertical=false
    private var longPressed=false
    private var openedDownTime=-1L
    private var openedAt=-1000L
    private var openedX=0f
    private var openedY=0f
    private fun awaitingSecondTap(event:MotionEvent):Boolean {
        if(outsideDismissed || event.eventTime-openedAt !in 0L..ViewConfiguration.getDoubleTapTimeout().toLong())return false
        val dx=event.rawX-openedX;val dy=event.rawY-openedY
        return dx*dx+dy*dy<doubleSlop*doubleSlop
    }
    private val gesture=GestureDetector(context,object:GestureDetector.SimpleOnGestureListener(){
        override fun onDown(e:MotionEvent)=true
        override fun onSingleTapUp(e:MotionEvent):Boolean {
            // The first part of the fold is reversible. Start on lift for the default pair only.
            if(!expanded && !outsideDismissed && !vertical && !longPressed && downKey==frame?.song?.key &&
                CapsuleMotion.earlyExpand(cfg,pressCover)) {
                openedDownTime=e.downTime;openedAt=e.eventTime;openedX=downX;openedY=downY
                performClick()
                return true
            }
            return false
        }
        override fun onSingleTapConfirmed(e:MotionEvent):Boolean {
            if(cfg.locked || openedDownTime==e.downTime)return true
            if(!outsideDismissed && downKey==frame?.song?.key && !vertical && !longPressed) {
                if(pressCover && cfg.coverTap!=PillAction.NONE) dispatch(cfg.coverTap) else performClick()
            }
            return true
        }
        override fun onDoubleTap(e:MotionEvent):Boolean {
            openedAt=-1000L
            if(!vertical && !longPressed && downKey==frame?.song?.key) { tapHandled=true;dispatch(cfg.doubleTap) }
            return true
        }
        override fun onLongPress(e:MotionEvent) {
            if(!vertical && downKey==frame?.song?.key) { longPressed=true;dispatch(cfg.longPress) }
        }
    })
    override fun performClick():Boolean { super.performClick();dispatch(if(cfg.locked)PillAction.EXPAND else cfg.tap);return true }
    override fun performLongClick():Boolean {
        if(cfg.locked && isAttachedToWindow && callbacks?.unlock()==true) {
            performAuraHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            return true
        }
        return super.performLongClick()
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(cfg.locked || callbacks==null) return false
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            outsideDismissed=false;downX=event.rawX;downY=event.rawY;vertical=false;longPressed=false;tapHandled=false
            if(animate) {
                press.target(.977f,SystemClock.elapsedRealtime(),183,4)
                postInvalidateOnAnimation()
            }
            pressCover=coverRect.contains(event.x,event.y)
            downKey=frame?.song?.key.orEmpty()
        }
        if(event.actionMasked==MotionEvent.ACTION_CANCEL || event.actionMasked==MotionEvent.ACTION_UP || event.pointerCount>1) {
            press.target(1f,SystemClock.elapsedRealtime(),if(animate)300 else 0,16)
            postInvalidateOnAnimation()
        }
        if(event.pointerCount>1) {
            if(vertical) callbacks.drag(0,true)
            longPressed=true;vertical=false
            return true
        }
        val dx=event.rawX-downX;val dy=event.rawY-downY
        if(event.actionMasked==MotionEvent.ACTION_MOVE && abs(dy)>slop && abs(dy)>abs(dx)*1.25f) vertical=true
        // Window coordinates change when the pill opens. Feed the detector stable screen positions.
        val stable=MotionEvent.obtain(event)
        try {
            stable.offsetLocation(event.rawX-event.x,event.rawY-event.y)
            gesture.onTouchEvent(stable)
        } finally { stable.recycle() }
        if(!longPressed && vertical && cfg.drag && event.actionMasked==MotionEvent.ACTION_MOVE) callbacks.drag(dy.roundToInt(),false)
        if(vertical && (event.actionMasked==MotionEvent.ACTION_CANCEL || downKey!=frame?.song?.key)) callbacks.drag(0,true)
        if(event.actionMasked==MotionEvent.ACTION_UP && !longPressed && !tapHandled && downKey==frame?.song?.key) {
            when {
                vertical && dy < -dp(34f) && event.eventTime-event.downTime<320L -> {
                    callbacks.drag(0,true)
                    if(expanded)panel(false,false) else dispatch(PillAction.MINI)
                }
                vertical && cfg.drag -> callbacks.drag(dy.roundToInt(),true)
                !vertical && abs(dx)>max(2*slop.toFloat(),dp(34f)) && abs(dx)>abs(dy)*1.4f -> dispatch(if(dx>0) cfg.right else cfg.left)
            }
        }
        return true
    }
    fun bind(next:SurfaceFrame,c:CapsuleConfig,available:Int,heightLimit:Int) {
        val prior=frame
        if(prior?.song?.key!=next.song.key) {
            // Preserve the down key until release, including a queue transition mid-drag.
            if(prior!=null && prior.song.key!=next.song.key && next.cover==null) previousArt=null
            mini=false;lastSpin=0;spin=0f
            oldControls=""
        }
        val lockChanged=c.locked!=cfg.locked
        val changed=(if(lockChanged)c!=cfg.copy(locked=c.locked) else c!=cfg) || available!=limit || heightLimit!=high || next.face!==prior?.face || next.reduced!=prior?.reduced
        frame=next;cfg=c;limit=available;high=heightLimit
        if(lockChanged) {
            cancelLockedPress();openedAt=-1000L;press.snap(1f)
            isLongClickable=cfg.locked && callbacks!=null
            optionsButton.isClickable=!cfg.locked
            optionsButton.setImageResource(if(cfg.locked)android.R.drawable.ic_lock_lock else R.drawable.ic_player_more)
            optionsButton.contentDescription=if(cfg.locked)"已锁定，长按胶囊解锁" else "快捷菜单"
            if(cfg.locked) {
                shapeChanged=expanded;panelChanged=expanded || more
                expanded=false;more=false;mini=false;seek.cancelTracking();removeCallbacks(collapse)
            }
        }
        if(prior?.cover!==next.cover) {
            if(prior?.cover!=null && next.cover!=null) previousArt=prior.cover
            artChanged=SystemClock.elapsedRealtime()
        }
        if(changed || prior.accent!=next.accent || prior.theme!=next.theme) colors(next)
        refresh(changed)
    }
    private fun colors(state:SurfaceFrame) {
        animate=!state.reduced && cfg.motion!=PillMotion.NONE && ValueAnimator.areAnimatorsEnabled()
        val dest=if(cfg.tinted)mixInk(cfg.surface,state.accent,if(cfg.style==PillStyle.RIVER).17f else .25f) else cfg.surface
        if(!animate)press.snap(1f)
        if(tintTo!=dest) {
            if(surface==0 || !animate) surface=dest
            tintFrom=surface;tintTo=dest;tintAt=SystemClock.elapsedRealtime()
        }
        val baseInk=legibleInk(when(cfg.color) {
            PillColor.WHITE -> Color.WHITE
            PillColor.THEME -> state.theme
            PillColor.COVER -> state.accent
            PillColor.CUSTOM -> cfg.customInk
        },dest)
        highlight=if(cfg.hasLighting)mixInk(baseInk,legibleInk(Color.WHITE,dest),cfg.lightStrength*.0058f) else baseInk
        oldControls=""
    }
    private fun refresh(force:Boolean) {
        val f=frame ?: return
        if(limit<=0) return
        // A new lyric can arrive mid-flight. Keep the receiving edge fixed until the page lands.
        if (landing != null && caption != null && !force) { invalidate();return }
        val title=cfg.text==PillText.TITLE
        val active=f.active?.takeIf { !title && it.text.isNotBlank() }
        val pos=f.clock.positionMs
        val hasGap=f.lines.isNotEmpty() && (active==null ||
            (active.end>active.start && pos>active.end+1400L && (f.lines.getOrNull(f.index+1)?.start?.toLong() ?: Long.MAX_VALUE)-pos>400L))
        val small=!expanded && (mini || (cfg.autoMini && !title && hasGap))
        val visibleLine=active?.takeUnless { hasGap || small }
        val titleLine=visibleLine?.text ?: f.song.title.ifBlank { "听川" }
        val second=when {
            small -> ""
            cfg.text==PillText.BOTH && visibleLine!=null -> f.byline
            visibleLine==null && (cfg.second || expanded) -> f.song.artist
            cfg.second -> SurfacePolicy.second(cfg,active,f.next,f.byline)
            else -> ""
        }
        val details=when {
            f.device.isNotBlank() -> f.device
            cfg.quality -> f.quality
            else -> ""
        }
        val line=when {
            small -> if(f.clock.isPlaying) "" else "已暂停"
            visibleLine==null && second.isBlank() && f.song.artist.isNotBlank() -> f.byline
            else -> titleLine
        }
        val sub=if(second.isNotBlank()) second else if(!small && details.isNotBlank()) details else ""
        val key="${f.song.key}|${visibleLine?.start}|$line|$sub|$small|$expanded|$more|${cfg.locked}"
        if(force || key!=caption?.key || visibleLine!==caption?.line) {
            val face=if(cfg.useLyricFont) f.face else null
            val scale=resources.configuration.fontScale.coerceIn(.8f,1.65f)
            val primary=TimedLyricText(line,dp(cfg.size.toFloat())*scale,face,cfg.bold,cfg.letterSpace/100f)
            val secondary=sub.takeIf { it.isNotBlank() }?.let {
                TimedLyricText(it,dp(max(10.5f,cfg.size*.77f))*scale,face,false,.025f)
            }
            val stack=primary.height+(secondary?.height ?: 0f)+dp(if(secondary!=null)13f else 9f)
            val h=if(small)dp(34f) else maxOf(dp(cfg.height.toFloat()),stack+if(cfg.ripple)dp(7f) else 0f)
            // On narrow windows keep room for characters first, then art, time and the extra bar.
            val bound=when {
                small -> limit
                expanded -> min(limit,px(414))
                else -> SurfacePolicy.width(limit,px(488),limit,cfg,false,false)
            }
            val budget=bound-min(dp(96f),primary.height*4f)-dp(26f)
            val side=min(dp(cfg.coverSize.toFloat()),h-dp(8f))
            val art=if(small || cfg.cover && budget>=side) side else 0f
            val showTime=!expanded && (small && limit>px(112) || cfg.time && budget>=art+dp(15f)) &&
                (h>=dp(36f) || f.clock.positionMs<3600000L)
            val progress=cfg.progress && !small && !expanded && budget>=art+dp(if(showTime)24f else 9f)
            val before=(if(art>0)art+dp(6f) else dp(10f))+(if(progress)dp(9f) else 0f)+(if(showTime)dp(15f) else 0f)+dp(5f)
            val after=dp(if(small)8f else 14f)
            val content=max(primary.width,secondary?.width ?: 0f)
            var w=SurfacePolicy.width(limit,px(488),ceil(before+content+after).toInt(),cfg,false,small)
            if(small) w=minOf(limit,maxOf(px(72),w))
            if(expanded) w=bound
            if(expanded && high<px(223)) more=false
            val targetH=if(expanded)px(179+if(more)44 else 0) else ceil(h).toInt().coerceAtMost(high)
            if(expanded && high<targetH) { panel(false,false);return }
            old=caption?.takeIf { !force && !expanded && !shapeChanged && !morph.running && it.key!=key && animate && (it.line!==visibleLine || it.sub!=null || secondary!=null || small!=it.mini || it.before!=before) }
            if(shapeChanged && expanded)folded=caption
            caption=Caption(key,primary,secondary,visibleLine,h,art,progress,showTime,before,after,small)
            headerHeight=h
            val at=SystemClock.elapsedRealtime()
            widthTo=w.toFloat();heightTo=targetH.toFloat()
            val move=animate && !force && widthNow>0f && landing==null
            if(shapeChanged && move) {
                morph.begin(expanded,widthNow,heightNow,cornerNow,d,limit,cfg.transition,cfg.spring)
                morphing=true
            }
            shapeChanged=false
            durationMs=if(panelChanged)CapsuleMotion.panelDuration(cfg.transition,expanded) else cfg.transition
            panelChanged=false
            tweening=move && (morph.running || old!=null || widthTo!=widthNow || heightTo!=heightNow)
            transitionAt=at
            if(!tweening) {
                morphing=false;morph.snap(expanded)
                widthSpring.snap(widthTo);heightSpring.snap(heightTo);radiusSpring.snap(corner())
                widthNow=widthTo;heightNow=heightTo;old=null
                toolbarAmount=if(expanded)1f else 0f
                menuAmount=if(more)1f else 0f
                controlsSpring.snap(toolbarAmount);menuSpring.snap(menuAmount)
                headerNow=h;headerSpring.snap(h)
            } else {
                widthSpring.target(widthTo,at,durationMs,cfg.spring)
                heightSpring.target(heightTo,at,durationMs,cfg.spring)
                radiusSpring.target(corner(),at,durationMs,cfg.spring)
                headerSpring.target(h,at,durationMs,cfg.spring)
                controlsSpring.target(if(expanded)1f else 0f,at,if(expanded)durationMs else durationMs*2/3,0)
                menuSpring.target(if(more)1f else 0f,at,if(more)durationMs else durationMs*2/3,0)
            }
            // Include a few pixels for the tail of the spring. The settled touch target always hugs the pill.
            val allowance=if(tweening && cfg.spring>0)min(px(9), (abs(widthTo-widthNow)*.065f).roundToInt()) else 0
            val envelopeW=(max(widthTo,widthNow).roundToInt()+allowance).coerceAtMost(limit)
            val envelopeH=(max(heightTo,heightNow).roundToInt()+if(morphing && expanded)px(5) else 0).coerceAtMost(high)
            shadow=LinearGradient(0f,0f,0f,heightTo.coerceAtLeast(1f),
                intArrayOf(fadeInk(Color.WHITE,cfg.glare/100f),Color.TRANSPARENT,fadeInk(Color.BLACK,.14f)),
                floatArrayOf(0f,.52f,1f),Shader.TileMode.CLAMP)
            glint=LinearGradient(0f,0f,0f,heightTo.coerceAtLeast(1f),fadeInk(Color.WHITE,cfg.edge/52f),
                fadeInk(highlight,cfg.edge/250f), Shader.TileMode.CLAMP)
            val reshaping=morphing || widthNow!=widthTo || heightNow!=heightTo
            if(glassResize)removeCallbacks(glassFrame)
            glassResize=tweening && reshaping && !morphing && !expanded && callbacks?.followGlass==true && isAttachedToWindow
            if(glassResize)postOnAnimation(glassFrame)
            else if(reshaping || force || width!=envelopeW || height!=envelopeH || !tweening)
                callbacks?.resize(envelopeW,envelopeH,corner(),!reshaping)
            tools.visibility=if(expanded || morph.running || tweening && toolbarAmount>.01f) View.VISIBLE else View.GONE
            placeTools()
            tools.importantForAccessibility=if(expanded)IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            menu.visibility=if(more || tweening && menuAmount>.001f) View.VISIBLE else View.GONE
            menu.importantForAccessibility=if(more)IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            seek.visibility=View.VISIBLE
            contentDescription="听川 · "+(if(line.isBlank())f.song.title else line)+if(cfg.locked)"，已锁定，轻点展开或收起，长按解锁" else ""
            if(callbacks==null) requestLayout()
        }
        if(expanded) controls(f)
        invalidate()
    }
    fun refreshAfterLanding() = refresh(force = false)
    private fun placeTools() {
        val t=morph.card
        heading.movingCover=morph.running && cfg.cover
        tools.alpha=t
        tools.translationY=dp(9f)*(1f-t)
        tools.scaleX=.88f+.12f*t;tools.scaleY=tools.scaleX
        val step=if(!isHardwareAccelerated || !morph.running || t<=.015f || t>=.88f)0 else ((1f-t)*3f).roundToInt().coerceIn(1,3)
        if(step!=focusStep) { focusStep=step;tools.setRenderEffect(blurSteps[step]) }
        seek.alpha=CapsuleMotion.step(t,.04f,.85f)
        buttonStrip.alpha=CapsuleMotion.step(t,.09f,.99f)
        buttonStrip.translationY=dp(7f)*(1f-t)
        menu.alpha=CapsuleMotion.step(menuAmount,.33f,.99f)
        menu.translationY=dp(8f)*(1f-menu.alpha)
    }
    private fun corner()=if(expanded)dp(32f) else headerHeight*.5f
    private fun controls(f:SurfaceFrame) {
        heading.bind(f,cfg,animate,highlight)
        seek.update(f,Color.WHITE,false,!cfg.locked)
        val state="${f.favorite}:${f.clock.isPlaying}:$highlight:${cfg.second}:$more"
        if(oldControls==state || buttons.size<5)return
        oldControls=state
        val ink=Color.WHITE
        val ids=intArrayOf(R.drawable.ic_sonora_mono,
            R.drawable.ic_player_previous,if(f.clock.isPlaying)R.drawable.ic_player_pause else R.drawable.ic_player_play,
            R.drawable.ic_player_next,if(f.favorite)R.drawable.ic_player_favorite_on else R.drawable.ic_player_favorite)
        buttons.forEachIndexed { i,b ->
            b.setImageResource(ids[i])
            b.imageTintList=ColorStateList.valueOf(when {
                i==4 && f.favorite -> 0xffff6a82.toInt()
                else -> ink
            })
        }
        buttons[4].contentDescription=if(f.favorite)"取消收藏" else "收藏"
        buttons[2].contentDescription=if(f.clock.isPlaying)"暂停" else "播放"
        textButton?.text=if(cfg.second) "单行" else "翻译"
        for(i in 0 until menu.childCount)(menu.getChildAt(i) as TextView).setTextColor(ink)
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        if(callbacks==null && w>0 && limit!=w) { limit=w;high=h.coerceAtLeast(px(46));refresh(true) }
    }
    private fun art(c:Canvas,bitmap:Bitmap?,alpha:Float,accent:Int) {
        if(alpha<=0)return
        if(bitmap==null || bitmap.isRecycled) {
            fill.color=fadeInk(mixInk(accent,Color.BLACK,.44f),alpha);c.drawRect(coverRect,fill)
            fill.color=fadeInk(Color.WHITE,.84f*alpha)
            val step=coverRect.width()*.126f
            for(i in -2..2) {
                val x=coverRect.centerX()+step*i
                val t=step*when(abs(i)){ 0->1.8f;1->1.15f;else->.57f }
                fill.strokeWidth=step*.56f;c.drawLine(x,coverRect.centerY()-t,x,coverRect.centerY()+t,fill)
            }
        } else {
            val side=min(bitmap.width,bitmap.height)
            src.set((bitmap.width-side)/2,(bitmap.height-side)/2,(bitmap.width+side)/2,(bitmap.height+side)/2)
            fill.color=fadeInk(Color.WHITE,alpha)
            c.drawBitmap(bitmap,src,coverRect,fill)
        }
    }
    private fun drawCaption(c:Canvas,cap:Caption,alpha:Float,dy:Float,at:Long,ink:Int) {
        val available=bounds.width()-cap.before-cap.after
        if(available<=0f || alpha<=0f)return
        val x=bounds.left+cap.before
        val y=bounds.top+headerNow*.5f+dy-if(cfg.ripple && !cap.mini)dp(3f)*(1f-toolbarAmount) else 0f
        val h=cap.sub?.let { it.height+dp(1f) } ?: 0f
        val ratio=if(cap.line==null) ((at%12500L-1750L)/8400f).coerceIn(0f,1f) else 0f
        cap.text.draw(c,x,y-h/2,available,highlight,alpha,cap.line,at,cfg.sweep,offset=ratio)
        cap.sub?.draw(c,x,y+cap.text.height/2+dp(.5f),available,ink,alpha*.75f,
            position=at,offset=cap.line?.let { (at-it.start).toFloat()/(it.end-it.start).coerceAtLeast(1) } ?: ratio)
    }
    private fun movingAlbum(c:Canvas,cap:Caption,f:SurfaceFrame) {
        val t=morph.artwork
        val start=cap.art.takeIf { it>0f } ?: dp(28f)
        val end=min(heading.height*.68f,heading.width*.18f).coerceAtLeast(start)
        val side=min((heightNow-dp(7f)).coerceAtLeast(1f),start+(end-start)*t)
        val left=bounds.left+dp(5f)+(min(dp(24f),heading.width*.065f)-dp(5f))*t
        val cy=bounds.top+min(heightNow*.5f,cap.header*.5f*(1f-t)+heading.height*.56f*t)
        coverRect.set(left,cy-side*.5f,left+side,cy+side*.5f)
        val r=side*((if(cfg.round).5f else .28f)*(1f-t)+.17f*t)
        albumClip.rewind();albumClip.addRoundRect(coverRect,r,r,Path.Direction.CW)
        c.save();c.clipPath(albumClip)
        if(cfg.round && cfg.secondsPerTurn>0)c.rotate(((spin+180f)%360f-180f)*(1f-t),coverRect.centerX(),cy)
        art(c,f.cover,1f,f.accent)
        c.restore()
    }
    override fun onDraw(c:Canvas) {
        super.onDraw(c)
        val f=frame ?: return
        val cap=if(morphing && expanded)folded ?: caption ?: return else caption ?: return
        val now=SystemClock.elapsedRealtime()
        val playing=f.clock.isPlaying
        val illuminate=cfg.hasLighting && !f.reduced
        val movingLight=illuminate && animate && (playing || callbacks==null)
        lights.motion(now,movingLight,cfg.lightSpeed)
        val nowMs=f.position(now)
        val fraction=if(f.clock.durationMs<=0)0f else (nowMs.toFloat()/f.clock.durationMs).coerceIn(0f,1f)
        val p=if(tweening)((now-transitionAt).toFloat()/durationMs).coerceIn(0f,1.24f) else 1.24f
        preferHighRate(animate && (tweening || landing!=null))
        if(tweening && morphing) {
            morph.update(now,widthTo,heightTo,corner())
            widthNow=morph.width.coerceIn(1f,max(1f,width.toFloat()))
            heightNow=morph.height.coerceIn(1f,max(1f,height.toFloat()))
            toolbarAmount=morph.card
            menuAmount=if(more)morph.card else 0f
            headerNow=headerHeight
            placeTools()
            if(!morph.running) {
                morphing=false;tweening=false;old=null
                widthSpring.snap(widthTo);heightSpring.snap(heightTo);radiusSpring.snap(corner())
                headerSpring.snap(headerHeight);controlsSpring.snap(toolbarAmount);menuSpring.snap(menuAmount)
                tools.visibility=if(expanded) View.VISIBLE else View.GONE
                menu.visibility=if(more) View.VISIBLE else View.GONE
                post { if(!tweening && isAttachedToWindow) callbacks?.resize(widthTo.roundToInt(),heightTo.roundToInt(),corner(),true) }
            }
        } else if(tweening) {
            widthNow=if(glassResize)width.toFloat() else widthSpring.sample(now).coerceIn(1f,max(1f,width.toFloat()))
            heightNow=if(glassResize)height.toFloat() else heightSpring.sample(now).coerceIn(1f,max(1f,height.toFloat()))
            headerNow=headerSpring.sample(now).coerceIn(1f,heightNow)
            toolbarAmount=controlsSpring.sample(now).coerceIn(0f,1f)
            menuAmount=menuSpring.sample(now).coerceIn(0f,1f)
            placeTools()
            if(p>=1.22f) {
                glassResize=false;tweening=false;old=null;widthNow=widthTo;heightNow=heightTo
                tools.visibility=if(expanded) View.VISIBLE else View.GONE
                menu.visibility=if(more) View.VISIBLE else View.GONE
                toolbarAmount=if(expanded)1f else 0f
                menuAmount=if(more)1f else 0f
                headerNow=headerHeight
                placeTools()
                post { if(!tweening && isAttachedToWindow) callbacks?.resize(widthTo.roundToInt(),heightTo.roundToInt(),corner(),true) }
            }
        }
        val tint=if(animate)CapsuleMotion.step((now-tintAt)/420f) else 1f
        surface=mixInk(tintFrom,tintTo,tint)
        val dock=landing
        if(animate && dock?.from?.page?.waitForFrame(now,cfg.foldDuration)==true) {
            postInvalidateOnAnimation()
            return
        }
        val flight=if(dock==null || !animate)1f else flightClock.advance(now)
        val open=CapsuleMotion.reveal(flight)
        val w=if(dock!=null) min(heightNow,widthNow)+(widthNow-min(heightNow,widthNow))*open else widthNow
        val x=if(dock!=null) dock.x+(dock.width-w)*.5f else (width-w)*(if(callbacks==null).5f else (cfg.horizontal+100)/200f)
        val y=if(dock!=null)dock.y else if(callbacks==null) (height-heightNow)/2 else 0f
        bounds.set(x,y,x+w,y+heightNow)
        val r=(if(morphing)morph.radius else if(glassResize)heightNow*.5f else radiusSpring.sample(now)).coerceIn(0f,min(w,heightNow)*.5f)
        cornerNow=r
        val scale=press.sample(now)
        if(dock!=null && flight<1f) postInvalidateOnAnimation()
        if(dock!=null && flight>=1f && !landingQueued) {
            landingQueued=true
            post { if(isAttachedToWindow && landing!=null)callbacks?.landed() }
        }
        val reveal=CapsuleMotion.ease(flight,.445f,.624f)
        val imageBlend=CapsuleMotion.step(flight,.556f,.698f)
        if(dock!=null && imageBlend<1f) {
            val initial=dock.from
            val page=initial.page
            val finalSize=if(initial.carry && cap.art>0f)cap.art else min(heightNow,widthNow)
            val destination=if(initial.carry && cap.art>0f)x+dp(5f)+cap.art*.5f else bounds.centerX()
            val cx=initial.x+(destination-initial.x)*CapsuleMotion.travelX(flight)
            val cy=initial.y+(bounds.centerY()-initial.y)*CapsuleMotion.travelY(flight)
            val squeeze=CapsuleMotion.squeeze(flight)
            val fadeToSong=when {
                page==null -> 1f
                initial.carry -> CapsuleMotion.step(flight,.23f,.48f)
                else -> CapsuleMotion.step(flight,.39f,.625f)
            }
            val widthPx=finalSize+(initial.side-finalSize)*(1f-squeeze)
            val pageHeight=finalSize+(dock.sourceHeight-finalSize)*(1f-CapsuleMotion.lift(flight))
            val heightPx=if(page==null)widthPx else pageHeight+(widthPx-pageHeight)*fadeToSong
            coverRect.set(cx-widthPx*.5f,cy-heightPx*.5f,cx+widthPx*.5f,cy+heightPx*.5f)
            val round=if(cfg.round || !initial.carry).5f else .28f
            val arc=min(widthPx,heightPx)*(.066f+(round-.066f)*CapsuleMotion.step(flight,.10f,.62f))
            val alpha=(1f-imageBlend)*CapsuleMotion.handoffAlpha(flight,firstBufferMs)
            fill.style=Paint.Style.FILL
            albumClip.rewind();albumClip.addRoundRect(coverRect,arc,arc,Path.Direction.CW)
            c.save();c.clipPath(albumClip)
            fill.color=fadeInk(mixInk(surface,f.accent,.18f*(1f-imageBlend)),alpha)
            c.drawRect(coverRect,fill)
            page?.draw(c,coverRect,(1f-fadeToSong)*alpha)
            if(initial.carry && fadeToSong>0f) {
                // Use the same moving silhouette for the page and the artwork. A cover-only exit
                // starts at the actual player or mini-player, and never asks for a PixelCopy.
                val side=min(widthPx,heightPx)
                coverRect.set(cx-side*.5f,cy-side*.5f,cx+side*.5f,cy+side*.5f)
                art(c,f.cover,alpha*fadeToSong,f.accent)
            }
            c.restore()
            if(reveal==0f)return
        }
        c.save()
        c.scale(scale,scale,bounds.centerX(),bounds.centerY())
        bodyClip.rewind();bodyClip.addRoundRect(bounds,r,r,Path.Direction.CW)
        c.clipPath(bodyClip)
        fill.style=Paint.Style.FILL
        // If the compositor has no glass (power saver or a temporary travel window), replace it
        // with a tinted backing. Dissolve it only once the real blur has had time to appear.
        val frost=when {
            callbacks==null || cfg.blur==0 -> 0f
            !hasBackdrop -> 1f
            !animate -> 0f
            else -> 1f-CapsuleMotion.step((now-glassSince)/145f,.12f,1f)
        }
        if(frost>0f && hasBackdrop)postInvalidateOnAnimation()
        val opacity=CapsuleMotion.backingOpacity(cfg.opacity,morph.black,frost)
        fill.color=fadeInk(mixInk(surface,0xff030406.toInt(),morph.black),opacity*reveal)
        c.drawRoundRect(bounds,r,r,fill)
        if(morph.compact>.001f && (cfg.glare>0 || cfg.style==PillStyle.RIVER)) {
            fill.color=fadeInk(Color.WHITE,reveal*morph.compact);fill.shader=shadow;c.drawRoundRect(bounds,r,r,fill);fill.shader=null
        }
        if(illuminate) {
            val flare=if(tweening)sin(p.coerceIn(0f,1f)*3.1415927f) else if(dock!=null)sin(open*3.1415927f) else 0f
            lights.draw(c,bounds,r,f.accent,cfg,reveal,morph.black,flare.coerceAtLeast(0f))
        }
        if(cfg.edge>0 && morph.compact>.001f) {
            fill.style=Paint.Style.STROKE;fill.strokeWidth=dp(1.4f);fill.color=fadeInk(Color.WHITE,reveal*morph.compact)
            fill.shader=glint;c.drawRoundRect(bounds,r,r,fill);fill.shader=null;fill.style=Paint.Style.FILL
        }
        val carry=morphing && cfg.cover
        if(carry)movingAlbum(c,cap,f)
        val compact=morph.compact
        if(compact<.001f) {
            c.restore()
            if(tweening || tint<1 || scale!=press.goal)postInvalidateOnAnimation()
            else if(movingLight)postInvalidateDelayed(16L)
            return
        }
        if(compact<.999f)c.saveLayerAlpha(bounds,(255*compact).roundToInt())
        val ink=legibleInk(Color.WHITE,surface)
        val middle=y+min(headerNow,heightNow)*.5f
        var start=x+dp(5f)
        val turn=animate && cfg.round && cfg.secondsPerTurn>0 && cap.art>0 && playing
        val cross=if(animate && dock==null)((now-artChanged)/310f).coerceIn(0f,1f) else 1f
        if(carry) {
            start+=cap.art+dp(6f)
        } else if(cap.art>0 && imageBlend>0f) {
            val side=cap.art.coerceAtMost(heightNow-dp(3f))
            coverRect.set(start,middle-side*.5f,start+side,middle+side*.5f)
            val arc=if(cfg.round) side*.5f else side*.28f
            albumClip.rewind();albumClip.addRoundRect(coverRect,arc,arc,Path.Direction.CW)
            c.save();c.clipPath(albumClip)
            if(turn && lastSpin!=0L) spin=(spin+360f*(now-lastSpin).coerceIn(0L,90L)/(cfg.secondsPerTurn*1000))%360f
            if(cfg.round && cfg.secondsPerTurn>0) c.rotate(spin,coverRect.centerX(),middle)
            if(cross<1)art(c,previousArt,1f,f.accent)
            art(c,f.cover,cross*imageBlend,f.accent)
            c.restore()
            if((cfg.ring || cap.mini) && imageBlend>.45f && toolbarAmount<.99f) {
                coverRect.inset(-dp(1.15f),-dp(1.15f))
                fill.style=Paint.Style.STROKE;fill.strokeWidth=dp(1.4f)
                fill.color=fadeInk(ink,.24f*(1f-toolbarAmount));c.drawOval(coverRect,fill)
                fill.color=fadeInk(highlight,1f-toolbarAmount);c.drawArc(coverRect,-90f,360f*fraction,false,fill)
                fill.style=Paint.Style.FILL
            }
            start+=side+dp(6f)
        } else { coverRect.setEmpty();start+=dp(6f) }
        lastSpin=if(turn)now else 0L
        if(cross>=1)previousArt=null
        if(cap.progress && open>.54f) {
            val half=min(dp(13f),headerHeight*.32f)
            fill.strokeWidth=dp(1.55f);fill.color=fadeInk(ink,.28f)
            c.drawLine(start,middle+half,start,middle-half,fill)
            fill.color=highlight
            c.drawLine(start,middle+half,start,middle+half-2*half*fraction,fill)
            start+=dp(8f)
        }
        if(cap.time && open>.54f) {
            if(second!=nowMs/1000) { second=nowMs/1000;cachedTime=SurfacePolicy.time(nowMs) }
            timer.color=fadeInk(ink,.79f)
            timer.textSize=dp(if(cachedTime.length>5)7.3f else 8.7f)
            c.save();c.rotate(-90f,start+dp(3f),middle)
            c.drawText(cachedTime,start+dp(3f),middle-(timer.descent()+timer.ascent())*.5f,timer);c.restore()
        }
        val shift=if(cfg.motion==PillMotion.SLIDE)min(headerHeight*.27f,dp(12f)) else 0f
        val arrive=if(old==null)1f else CapsuleMotion.ease(p,.13f,.89f)
        val depart=CapsuleMotion.ease(p,0f,.58f)
        val entry=CapsuleMotion.caption(flight)
        // The header stays fixed. Outgoing lyrics leave first, new text follows the opening edge.
        c.save();c.clipRect(bounds.left+min(cap.before,old?.before ?: cap.before),y,bounds.right-dp(3f),y+min(heightNow,headerNow))
        old?.let { drawCaption(c,it,1f-depart,-depart*shift,nowMs,ink) }
        drawCaption(c,cap,arrive*entry,(1f-arrive*entry)*shift,nowMs,ink)
        c.restore()
        if(cfg.ripple && !cap.mini && entry>.25f && toolbarAmount<.99f) {
            river.draw(c,bounds.left+maxOf(cap.before,dp(18f)),bounds.right-maxOf(cap.after,dp(19f)),
                y+min(heightNow,headerNow)-dp(7.5f),fraction,fadeInk(highlight,1f-toolbarAmount),nowMs,animate && playing)
        }
        if(compact<.999f)c.restore()
        c.restore()
        val scrolling=cap.text.width>widthNow-cap.before-cap.after || (cap.sub?.width ?: 0f)>widthNow-cap.before-cap.after
        if(isAttachedToWindow && isShown) {
            if(tweening || tint<1 || cross<1 || scale!=press.goal || abs(press.velocity)>.0001f) postInvalidateOnAnimation()
            else if(playing && animate && (turn || (cfg.ripple && !cap.mini && !expanded) || scrolling || cap.line?.hasWordTiming()==true && cfg.sweep))
                postInvalidateOnAnimation()
            else if(movingLight)postInvalidateDelayed(16L)
        }
    }
    override fun dispatchDraw(canvas:Canvas) {
        if(tools.visibility!=VISIBLE || tools.alpha<.01f)return
        canvas.save();canvas.clipPath(bodyClip);super.dispatchDraw(canvas);canvas.restore()
    }
    override fun onInterceptTouchEvent(event:MotionEvent):Boolean =
        if(!expanded || toolbarAmount<.70f || !more && event.y>dp(169f) ||
            event.actionMasked==MotionEvent.ACTION_DOWN && awaitingSecondTap(event)) true else super.onInterceptTouchEvent(event)
    override fun onDetachedFromWindow() {
        glassResize=false;removeCallbacks(glassFrame)
        cancelLockedPress();lockedSequence=false;preferHighRate(false);seek.cancelTracking();removeCallbacks(collapse)
        super.onDetachedFromWindow()
    }
}

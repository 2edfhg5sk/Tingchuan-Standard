// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.Dialog
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.*
import android.view.WindowManager.LayoutParams
import android.widget.Toast
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.MainActivity
import btm.m.auraplayer.data.*
import btm.m.auraplayer.widget.WidgetActionReceiver
import java.util.function.Consumer
import kotlin.math.*

/** One bounded window. No full-screen transparent touch layer and no system-wide dim/blur. */
internal class CapsuleWindow(private val app:AuraApplication):CapsuleCallbacks {
    private var dialog:Dialog?=null
    private var view:CapsuleView?=null
    private var manager:WindowManager?=null
    private var viewContext:android.content.Context?=null
    private val safe=Rect()
    private var dirty=true
    private var density=1f
    private var wide=false
    private var canBlur=false
    private var blurListener:Consumer<Boolean>?=null
    override val followGlass get()=canBlur && cfg.blur>0 && !app.lowPower && entrance==null
    private var lastBlur=-1
    private var wasStable=true
    private var back=GradientDrawable()
    private var cfg=CapsuleConfig()
    private var dragOrigin:Int?=null
    private var dragged:Int?=null
    private var lastFailure=-10000L
    private var lastRound=0f
    private var geometryId=""
    private var lastOrientation=0
    private var lastScale=0f
    private var lastDensity=0
    private var opacityLimit=.78f
    private var entrance:CapsuleOrigin?=null
    private var requestedWidth=0
    private var requestedHeight=0
    private val area=Rect()
    private var fromTime=0L
    private val appKeys=app.getSystemService(KeyguardManager::class.java)
    fun invalidateGeometry() {
        // Refresh-rate changes are common on Home. Keep the in-flight window if its bounds are unchanged.
        if(entrance!=null) {
            val prior=Rect(safe)
            if(runCatching { updateBounds();safe==prior }.getOrDefault(false))return
            hide()
        }
        dirty=true
    }
    private fun dp(value:Int)=(value*density).roundToInt()
    private fun updateBounds() {
        val wm=manager ?: return
        val metrics=wm.currentWindowMetrics
        density=viewContext?.resources?.displayMetrics?.density ?: app.resources.displayMetrics.density
        val insets=metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val w=metrics.bounds.width();val h=metrics.bounds.height()
        wide=w>h
        safe.set(insets.left+dp(6),insets.top,w-insets.right-dp(6),h-insets.bottom-dp(6))
        canBlur=runCatching { wm.isCrossWindowBlurEnabled }.getOrDefault(false)
        geometryId="";dirty=false
    }
    private fun attach() {
        val display=app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val base=app.createWindowContext(display,LayoutParams.TYPE_APPLICATION_OVERLAY,null)
        manager=base.getSystemService(WindowManager::class.java) ?: return
        viewContext=base
        opacityLimit=FloatingLyricsBrandAdapter.passThroughAlpha(base)
        updateBounds()
        val theme=android.R.style.Theme_Translucent_NoTitleBar
        val ctx=ContextThemeWrapper(base,theme)
        val v=CapsuleView(ctx,this)
        val host=object:Dialog(ctx,theme) {
            override fun dispatchTouchEvent(ev:MotionEvent):Boolean {
                if(ev.actionMasked==MotionEvent.ACTION_OUTSIDE) {
                    // Only a dismissal signal. Do not inspect coordinates or capture the other window's gesture.
                    v.outsideTouch()
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(false);setCanceledOnTouchOutside(false)
            setContentView(v,ViewGroup.LayoutParams(-1,-1))
        }
        val win=host.window ?: return
        back=GradientDrawable().apply { setColor(Color.TRANSPARENT) }
        win.setType(LayoutParams.TYPE_APPLICATION_OVERLAY)
        win.setBackgroundDrawable(back)
        win.decorView.setPadding(0,0,0,0)
        win.setDimAmount(0f)
        win.setWindowAnimations(0)
        win.attributes=win.attributes.apply {
            width=1;height=1;gravity=Gravity.TOP or Gravity.LEFT
            type=LayoutParams.TYPE_APPLICATION_OVERLAY
            flags=windowFlags()
            format=PixelFormat.TRANSLUCENT
            dimAmount=0f;blurBehindRadius=0
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode=LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title="TingchuanLyricsCapsule"
        }
        dialog=host;view=v;lastBlur=-1
    }
    private fun windowFlags()=LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
        LayoutParams.FLAG_LAYOUT_IN_SCREEN or (if(entrance!=null) LayoutParams.FLAG_NOT_TOUCHABLE else LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
    private fun watchBlur() {
        val wm=manager ?: return
        val listener=Consumer<Boolean> { enabled ->
            if(manager===wm && enabled!=canBlur) {
                canBlur=enabled
                geometryId=""
                resize(requestedWidth,requestedHeight,lastRound,wasStable)
            }
        }
        runCatching { wm.addCrossWindowBlurEnabledListener(app.mainExecutor,listener) }
            .onSuccess { blurListener=listener }
    }
    /** Inflate while music plays, without adding any overlay to WindowManager. */
    fun prepare(c:CapsuleConfig):Boolean {
        if(SystemClock.elapsedRealtime()-lastFailure<5000) return false
        return try {
            val conf=app.resources.configuration
            if(lastOrientation!=conf.orientation || lastScale!=conf.fontScale || lastDensity!=conf.densityDpi) {
                hide(); lastOrientation=conf.orientation;lastScale=conf.fontScale;lastDensity=conf.densityDpi
            }
            if(c.locked && !cfg.locked) { dragged=null;dragOrigin=null }
            cfg=c
            if(dialog==null)attach()
            dialog!=null
        } catch(e:Exception) { failed(e);false }
    }
    val waitingForExit get()=dialog?.isShowing==false
    fun show(f:SurfaceFrame,c:CapsuleConfig,entry:CapsuleOrigin?):Boolean {
        if(!prepare(c)) { entry?.page?.release();return false }
        return try {
            if(entry!=null && waitingForExit && opacityLimit>.12f && SystemClock.elapsedRealtime()-entry.requestedAt<c.foldDuration) {
                entrance=entry
                fromTime=entry.requestedAt
                view?.startTransfer(fromTime,c.foldDuration)
                AppJournal.activity("CAPSULE_MOTION","exit artwork=${entry.side>0f} pageRequested=${entry.page!=null} cover=${entry.carry} ms=${c.foldDuration}")
            } else entry?.page?.release()
            val host=dialog ?: return false
            val v=view ?: return false
            val reposition=dirty
            if(dirty)updateBounds()
            if(safe.width()<dp(100) || safe.height()<dp(36)) { hide();return false }
            v.bind(f,c,safe.width(),safe.height())
            if(!host.isShowing) {
                if(appKeys?.isKeyguardLocked==true) { hide();return false }
                host.show()
                val flight=entrance
                if(flight==null)watchBlur()
                else v.postDelayed({
                    if(entrance===flight && view===v && v.isAttachedToWindow) landed()
                },(fromTime+c.foldDuration+64L-SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                geometryId=""
                resize(requestedWidth,requestedHeight,lastRound,wasStable)
            } else if(reposition) resize(requestedWidth,requestedHeight,lastRound,wasStable)
            true
        } catch(e:Exception) { failed(e);false }
    }
    private fun failed(e:Exception) {
        lastFailure=SystemClock.elapsedRealtime()
        AppJournal.activity("CAPSULE_WINDOW","unavailable=${e.javaClass.simpleName}")
        hide()
    }
    private fun vertical(h:Int):Int {
        val position=if(wide)cfg.landscapePos else cfg.portraitPos
        return SurfacePolicy.top(safe.top,safe.height()-h,dp(if(wide)cfg.landscapeTop else cfg.top),position)
    }
    override fun resize(w:Int,h:Int,radius:Float,stable:Boolean) {
        val win=dialog?.window ?: return
        if(safe.width()<=0 || safe.height()<=0)return
        val targetW=w.coerceIn(1,safe.width());val targetH=h.coerceIn(1,safe.height())
        requestedWidth=targetW;requestedHeight=targetH
        val left=safe.left+((safe.width()-targetW)*(cfg.horizontal+100)/200f).roundToInt()
        val top=(dragged ?: vertical(targetH)).coerceIn(safe.top,safe.bottom-targetH)
        val start=entrance
        val rect=area.apply { set(left,top,left+targetW,top+targetH) }
        if(start!=null) {
            // The non-touchable transfer covers only the travel area, with Android's pass-through alpha.
            val origin=when {
                start.page!=null -> start.copy(x=safe.exactCenterX(),y=safe.exactCenterY(),side=safe.width()*.68f)
                start.side>0f && safe.contains(start.x.toInt(),start.y.toInt()) -> start
                else -> start.copy(x=safe.exactCenterX(),y=safe.top+safe.height()*.55f,side=dp(76).toFloat())
            }
            val half=if(start.page!=null)origin.side*.5f else
                (origin.side*.5f).coerceIn(dp(12).toFloat(),min(safe.width(),safe.height())*.44f)
            val halfHeight=if(start.page!=null)safe.height()*.34f else half
            rect.union(floor(origin.x-half).toInt(),floor(origin.y-halfHeight).toInt(),ceil(origin.x+half).toInt(),ceil(origin.y+halfHeight).toInt())
            if(!rect.intersect(safe)) { hide();return }
            view?.landing=CapsuleLanding(origin.copy(x=origin.x-rect.left,y=origin.y-rect.top,side=half*2),
                (left-rect.left).toFloat(),(top-rect.top).toFloat(),targetW,targetH,halfHeight*2f)
        }
        val fixed=stable && start==null
        // Stable here means a tight silhouette, including every displayed frame of a lyric resize.
        // Never blur the transparent travel area used for an app exit or a menu transition.
        val blur=if(followGlass && fixed) dp(cfg.blur).coerceIn(0,140) else 0
        val id="${rect.left}/${rect.top}/${rect.width()}/${rect.height()}/$radius/$blur/${cfg.locked}/${cfg.shadow}/$fixed/${start!=null}"
        lastRound=radius;wasStable=stable
        if(geometryId==id)return
        try {
            geometryId=id
            if(back.cornerRadius!=radius)back.cornerRadius=radius
            val background=if(fixed && (blur>0 || cfg.shadow>0))0x01000000 else Color.TRANSPARENT
            if(back.color?.defaultColor!=background)back.setColor(background)
            val params=win.attributes
            val newFlags=windowFlags()
            val opacity=if(start!=null)opacityLimit else 1f
            if(params.width!=rect.width() || params.height!=rect.height() || params.x!=rect.left || params.y!=rect.top ||
                params.flags!=newFlags || params.alpha!=opacity) {
                win.attributes=params.apply {
                    width=rect.width();height=rect.height();x=rect.left;y=rect.top
                    flags=newFlags;alpha=opacity
                }
            }
            win.decorView.elevation=if(fixed)dp(cfg.shadow)/4f else 0f
            if(lastBlur!=blur) {
                lastBlur=runCatching { win.setBackgroundBlurRadius(blur);blur }.getOrElse { 0 }
                view?.setBackdrop(lastBlur>0)
            }
        } catch(e:RuntimeException) { failed(e) }
    }
    fun abortEntry() { if(entrance!=null) hide() }
    override fun landed() {
        if(entrance==null || dialog==null) return
        val travelMs=SystemClock.elapsedRealtime()-fromTime
        val page=entrance?.page
        val pageDrawn=page?.used==true
        page?.release()
        entrance=null
        view?.landing=null
        geometryId=""
        if(blurListener==null) watchBlur()
        resize(requestedWidth,requestedHeight,lastRound,wasStable)
        view?.refreshAfterLanding()
        AppJournal.activity("CAPSULE_MOTION","landed elapsedMs=${SystemClock.elapsedRealtime()-fromTime} travelMs=$travelMs page=$pageDrawn frames=${view?.flightFrames} bufferMs=${view?.firstBufferMs} ${page?.report.orEmpty()}")
    }
    override fun drag(delta:Int,commit:Boolean) {
        if(cfg.locked) { dragged=null;dragOrigin=null;return }
        val attrs=dialog?.window?.attributes ?: return
        val start=dragOrigin ?: attrs.y.also { dragOrigin=it }
        val span=(safe.height()-attrs.height).coerceAtLeast(0)
        val y=(start+delta).coerceIn(safe.top,safe.top+span)
        if(!commit) {
            dragged=y; resize(attrs.width,attrs.height,lastRound,wasStable);return
        }
        dragged=null;dragOrigin=null
        if(delta!=0) {
            val f=SurfacePolicy.fraction(y,safe.top,span)
            app.surfaceSettings.update { if(wide)it.copy(landscapePos=f) else it.copy(portraitPos=f) }
        }
        resize(attrs.width,attrs.height,lastRound,wasStable)
    }
    override fun action(key:String,action:PillAction) {
        if(appKeys?.isKeyguardLocked==true || !app.surfaceSettings.capsule.value.enabled)return
        when(action) {
            PillAction.PLAY -> surfaceCommand(app,key,WidgetActionReceiver.ACTION_PLAY_PAUSE)
            PillAction.NEXT -> surfaceCommand(app,key,WidgetActionReceiver.ACTION_NEXT)
            PillAction.PREVIOUS -> surfaceCommand(app,key,WidgetActionReceiver.ACTION_PREV)
            PillAction.LIKE -> surfaceCommand(app,key,WidgetActionReceiver.ACTION_TOGGLE_FAVORITE)
            PillAction.PLAYER -> runCatching {
                app.startActivity(Intent(app,MainActivity::class.java).setAction(MainActivity.ACTION_CAPSULE_PLAYER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }.onFailure { AppJournal.activity("CAPSULE_OPEN",it.javaClass.simpleName) }
            PillAction.LOCK -> {
                app.surfaceSettings.update { it.copy(locked=true) }
                Toast.makeText(app,"位置已锁定，轻点展开，长按解锁",Toast.LENGTH_SHORT).show()
            }
            else -> Unit
        }
    }
    override fun unlock():Boolean {
        if(appKeys?.isKeyguardLocked==true || !app.surfaceSettings.capsule.value.locked)return false
        app.surfaceSettings.update { it.copy(locked=false) }
        Toast.makeText(app,"灵动胶囊已解锁",Toast.LENGTH_SHORT).show()
        return true
    }
    override fun closeCapsule() { if(!cfg.locked)app.surfaceSettings.update { it.copy(enabled=false,locked=false) } }
    fun hide() {
        val old=dialog
        blurListener?.let { listener -> runCatching { manager?.removeCrossWindowBlurEnabledListener(listener) } }
        blurListener=null
        entrance?.page?.release()
        entrance=null
        dialog=null;view=null;viewContext=null;manager=null;dragOrigin=null;dragged=null
        geometryId="";dirty=true
        if(old!=null) runCatching { old.dismiss() }
    }
}

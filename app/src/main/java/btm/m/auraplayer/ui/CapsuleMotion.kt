// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import kotlin.math.*
import btm.m.auraplayer.data.*

internal data class CapsuleOrigin(val x:Float,val y:Float,val side:Float,val page:CapsuleDeparture?=null,
                                  val carry:Boolean=true,val requestedAt:Long=0L)
internal data class CapsuleLanding(val from:CapsuleOrigin,val x:Float,val y:Float,val width:Int,val height:Int,val sourceHeight:Float)

/** Leave the app on the launcher's timeline. A missed frame never adds another leg of travel. */
internal class CapsuleExitClock {
    var requestedAt=0L;private set
    var frames=0;private set
    var firstBufferMs=-1L;private set
    private var duration=1
    fun start(at:Long,ms:Int) {
        requestedAt=at
        duration=ms.coerceIn(FOLD_MIN_MS,FOLD_MAX_MS)
        firstBufferMs=-1L
        frames=0
    }
    fun advance(now:Long):Float {
        val elapsed=(now-requestedAt).coerceAtLeast(0L)
        if(frames++==0)firstBufferMs=elapsed
        return (elapsed.toFloat()/duration).coerceAtMost(1f)
    }
}

/** Closed form damped spring. Retargeting samples the current velocity instead of restarting at rest. */
internal class CapsuleSpring {
    var value=0f
        private set
    var velocity=0f
        private set
    var goal=0f
        private set
    private var from=0f
    private var speed=0f
    private var time=0L
    private var ms=1f
    private var b=0f
    private var running=false
    fun snap(x:Float) {
        value=x;goal=x;velocity=0f;running=false
    }
    fun target(x:Float,at:Long,duration:Int,elastic:Int) {
        sample(at)
        if(goal==x && running) return
        if(duration<=0 || (abs(value-x)<.0001f && abs(velocity)<.00001f)) {snap(x);return}
        from=value
        goal=x
        ms=duration.toFloat()
        val limit=abs(x-from)*5f
        speed=(velocity*ms).coerceIn(-limit,limit)
        time=at
        b=elastic.coerceIn(0,40)*.154f
        running=true
    }
    fun sample(at:Long):Float {
        if(!running) return value
        val t=((at-time)/ms).coerceAtLeast(0f)
        if(t>=1.22f) {snap(goal);return value}
        val friction=7.9f-b*.43f
        val delta=from-goal
        val k=speed+friction*delta
        val decay=exp(-friction*t)
        val c=cos(b*t)
        val s=if(b<.001f)t else sin(b*t)/b
        val dx=delta*c+k*s
        value=goal+decay*dx
        velocity=decay*(k*c-delta*b*b*s-friction*dx)/ms
        return value
    }
}

internal object CapsuleMotion {
    fun step(x:Float,start:Float=0f,end:Float=1f):Float {
        val t=((x-start)/(end-start)).coerceIn(0f,1f)
        return t*t*(3f-2f*t)
    }
    /** Zero initial and terminal acceleration keeps the roll-out smooth on a variable refresh display. */
    fun ease(x:Float,start:Float=0f,end:Float=1f):Float {
        val t=((x-start)/(end-start)).coerceIn(0f,1f)
        return t*t*t*(t*(t*6f-15f)+10f)
    }
    private val privateRoutes=setOf("login","qq_login","catalog_login","switch_user","qq_switch_user",
        "llm_translation","llm_raw_output_history","app_log","diagnostics","qr_login","password")
    fun allowPageImage(route:String?):Boolean {
        val screen=route?.substringBefore(':') ?: return true
        return screen !in privateRoutes && !screen.endsWith("_login")
    }
    fun reveal(p:Float)=ease(p,.43f,.95f)
    fun caption(p:Float)=ease(p,.54f,.91f)
    // A late buffer starts partway along the path and must already have enough opacity.
    fun handoffAlpha(p:Float,latency:Long):Float {
        val initial=.08f+.80f*step(latency.toFloat(),28f,174f)
        return initial+(1f-initial)*step(p,0f,.113f)
    }
    fun backingOpacity(opacity:Int,card:Float,frost:Float):Float {
        val base=opacity.coerceIn(0,100)*.01f
        val covered=base+(1f-base)*(.86f*frost.coerceIn(0f,1f))
        return covered+(1f-covered)*card.coerceIn(0f,1f)
    }
    // The launcher has already started to scale the task. Continue from a nonzero velocity,
    // then ease the centre to rest just as the collapsed capsule starts to unfold.
    fun squeeze(p:Float):Float {
        val t=(p/.615f).coerceIn(0f,1f)
        return t*(1.56f-.12f*t-.44f*t*t)
    }
    fun lift(p:Float):Float {
        val t=(p/.628f).coerceIn(0f,1f)
        return t*(.62f+1.76f*t-1.38f*t*t)
    }
    fun travelX(p:Float)=step(p,.032f,.64f)
    fun travelY(p:Float)=lift(p)
    fun waitForPage(firstDrawMs:Long,elapsedMs:Long,ms:Int)=
        elapsedMs-firstDrawMs in 0L..23L && elapsedMs<min(54,ms/5)
    fun panelDuration(duration:Int,opening:Boolean)=(duration*(if(opening)1.32f else 1.08f)).roundToInt()
    fun earlyExpand(cfg:CapsuleConfig,cover:Boolean)=cfg.tap==PillAction.EXPAND &&
        cfg.doubleTap==PillAction.PLAYER && (!cover || cfg.coverTap==PillAction.NONE)
    fun outside(expanded:Boolean,entering:Boolean)=expanded && !entering
    fun lockedAction(action:PillAction,expanded:Boolean):Boolean = action==PillAction.EXPAND ||
        expanded && when(action) {
            PillAction.PLAY,PillAction.PLAYER,PillAction.PREVIOUS,PillAction.NEXT,PillAction.LIKE -> true
            else -> false
        }
    fun inside(x:Float,y:Float,w:Float,h:Float,radius:Float):Boolean {
        if(w<=0f || h<=0f || x<0f || y<0f || x>w || y>h)return false
        val r=radius.coerceIn(0f,min(w,h)*.5f)
        val dx=(r-min(x,w-x)).coerceAtLeast(0f)
        val dy=(r-min(y,h-y)).coerceAtLeast(0f)
        return dx*dx+dy*dy<=r*r
    }
    fun exitAllowed(c:CapsuleConfig,foreground:Boolean,interactive:Boolean,guard:Boolean,playing:Boolean,
                    reduced:Boolean,animators:Boolean):Boolean =
        c.enabled && c.hideInApp && c.collapseOnExit && c.motion!=PillMotion.NONE && foreground &&
            interactive && !guard && playing && !reduced && animators
}

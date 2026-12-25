// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import kotlin.math.*

/** Sample on presented frames. A delayed WindowManager resize must not consume an entire gesture. */
internal class CapsuleTime {
    private var last=0L
    private var start=0L
    var elapsed=0L;private set
    var frames=0;private set
    fun reset(){last=0L;start=0L;elapsed=0L;frames=0}
    fun advance(now:Long,ms:Int):Float {
        if(last==0L){last=now;start=now}
        frames++
        val budget=(ms/12).coerceIn(16,42).toLong()
        elapsed+=(now-last).coerceIn(0L,budget)
        last=now
        // Bounded even if the system stops drawing this window for an extended time.
        if(now-start>max(1350L,ms*3L))elapsed=ms.toLong()
        return (elapsed.toFloat()/ms.coerceAtLeast(1)).coerceIn(0f,1f)
    }
}

/** Keep the album visible through the narrowest point. Shape, colour and text have separate timings. */
internal class CapsuleMorph {
    private val clock=CapsuleTime()
    var running=false;private set
    private var opening=false
    private var initialW=0f
    private var initialH=0f
    private var initialR=0f
    private var initialHeader=0f
    private var initialCard=0f
    private var initialBlack=0f
    private var startArt=0f
    var artwork=0f;private set
    private var bridgeW=0f
    private var bridgeH=0f
    private var duration=0
    private var bounce=0f
    var width=0f;private set
    var height=0f;private set
    var radius=0f;private set
    var compact=1f;private set
    var card=0f;private set
    var black=0f;private set
    val frames get()=clock.frames
    fun snap(show:Boolean) {
        running=false
        card=if(show)1f else 0f;compact=1f-card;black=card;artwork=card
    }
    fun begin(show:Boolean,w:Float,h:Float,r:Float,density:Float,limit:Int,ms:Int,elastic:Int) {
        initialW=w;initialH=h;initialR=r
        initialHeader=compact;initialCard=card;initialBlack=black;startArt=artwork
        opening=show
        duration=(ms*(if(show)1.49f else 1.28f)).roundToInt().coerceIn(175,850)
        bridgeW=minOf(limit*.243f,98f*density,w).coerceAtLeast(1f)
        bridgeH=minOf(bridgeW*.40f,36f*density,h).coerceAtLeast(1f)
        bounce=elastic.coerceIn(0,40)*.00065f
        clock.reset();running=true
    }
    fun update(now:Long,endW:Float,endH:Float,endR:Float) {
        if(!running)return
        val t=clock.advance(now,duration)
        val a=if(opening)CapsuleMotion.step(t,0f,.307f) else CapsuleMotion.step(t,0f,.554f)
        val z=if(opening)CapsuleMotion.step(t,.291f,.933f) else CapsuleMotion.step(t,.533f,.989f)
        val b=if(opening)z*(1.68f-.68f*z) else z*(1.36f-.36f*z)
        val bend=if(opening) CapsuleMotion.step(t,.67f,.84f)*(1f-CapsuleMotion.step(t,.84f,1f)) else 0f
        width=mix(mix(initialW,bridgeW,a),endW,b)+endW*bounce*bend
        val rise=if(opening)b*(.82f+.18f*b) else b
        height=mix(mix(initialH,bridgeH,a),endH,rise)+endH*bounce*bend
        radius=mix(mix(initialR,bridgeH*.5f,a),endR,b)
        if(opening) {
            compact=initialHeader*(1f-CapsuleMotion.step(t,.015f,.31f))
            card=mix(initialCard,1f,CapsuleMotion.step(t,.345f,.818f))
            black=mix(initialBlack,1f,CapsuleMotion.step(t,.085f,.75f))
            artwork=mix(startArt,1f,CapsuleMotion.step(t,.28f,.795f))
        } else {
            card=initialCard*(1f-CapsuleMotion.step(t,.02f,.412f))
            compact=mix(initialHeader,1f,CapsuleMotion.step(t,.50f,.934f))
            black=mix(initialBlack,0f,CapsuleMotion.step(t,.12f,.833f))
            artwork=mix(startArt,0f,CapsuleMotion.step(t,.055f,.559f))
        }
        if(t>=1f) {width=endW;height=endH;radius=endR;snap(opening)}
    }
    private fun mix(x:Float,y:Float,t:Float)=x+(y-x)*t
}

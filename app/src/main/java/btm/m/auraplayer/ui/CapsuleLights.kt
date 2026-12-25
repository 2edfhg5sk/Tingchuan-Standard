// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.graphics.*
import btm.m.auraplayer.data.*
import kotlin.math.*

/** All shaders and paths belong to the tiny overlay. Nothing is captured from other windows. */
internal class CapsuleLights(private val d:Float) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    private val sheen=LinearGradient(-1f,0f,1f,0f,
        intArrayOf(0x00ffffff,0x22ffffff,0x99ffffff.toInt(),0x19ffffff,0x00ffffff),
        floatArrayOf(0f,.35f,.5f,.57f,1f),Shader.TileMode.CLAMP)
    private val outline=Path()
    private val wave=Path()
    private val trace=Path()
    private val measure=PathMeasure()
    private val inset=RectF()
    private val point=FloatArray(2)
    private val anchor=FloatArray(2)
    private val matrix=Matrix()
    private var tail:RadialGradient?=null
    private val tint=FloatArray(3)
    private var seed=0
    private var primary=0
    private var secondary=0
    private var mist:RadialGradient?=null
    private var halo:RadialGradient?=null
    private var phase=0f
    private var stamp=0L
    private var pathRadius=-1f
    private fun gradient(ink:Int)=RadialGradient(0f,0f,1f,
        intArrayOf(ink,fadeInk(ink,.38f),fadeInk(ink,0f)),floatArrayOf(0f,.54f,1f),Shader.TileMode.CLAMP)
    private fun colors(accent:Int) {
        if(seed==accent && mist!=null)return
        seed=accent
        Color.colorToHSV(accent,tint)
        if(tint[1]<.17f)tint[0]=181f
        tint[1]=tint[1].coerceIn(.48f,.72f);tint[2]=1f
        primary=Color.HSVToColor(tint)
        tint[0]=(tint[0]+65f)%360f
        tint[1]=.56f
        secondary=Color.HSVToColor(tint)
        mist=gradient(primary);halo=gradient(secondary);tail=gradient(mixInk(primary,Color.WHITE,.78f))
    }
    private fun wash(c:Canvas,x:Float,y:Float,w:Float,h:Float,shader:Shader?,strength:Float) {
        if(w<=0f || h<=0f || strength<=0f || shader==null)return
        paint.style=Paint.Style.FILL;paint.shader=shader;paint.color=fadeInk(Color.WHITE,strength)
        c.save();c.translate(x,y);c.scale(w,h);c.drawRect(-1f,-1f,1f,1f,paint);c.restore();paint.shader=null
    }
    fun motion(now:Long,run:Boolean,speed:Int) {
        if(stamp!=0L && run) phase=(phase+(now-stamp).coerceIn(0L,85L)*speed/1000000f)%1f
        stamp=if(run)now else 0L
    }
    fun draw(c:Canvas,b:RectF,r:Float,accent:Int,cfg:CapsuleConfig,alpha:Float,opening:Float,edgePulse:Float) {
        if(alpha<=.003f || cfg.lightStrength==0 || b.width()<4*d || b.height()<4*d)return
        colors(accent)
        val width=b.width();val height=b.height()
        val power=cfg.lightStrength*.01f*alpha
        val strength=power*(1f-.74f*opening)
        val a=phase*6.2831855f
        val x=b.left+width*(.45f+.34f*sin(a))
        val y=b.top+height*(.56f+.42f*cos(a))
        val h=height*(1.1f-.32f*opening)
        // The expanded card keeps the title on black and concentrates the album colour at its lower edge.
        if(opening>0f) {
            val flow=.055f*sin(a)*width
            wash(c,b.left+width*.35f+flow,b.bottom+height*.14f,width*.64f,height*.59f,mist,power*opening*1.28f)
            wash(c,b.right-width*.1f-flow,b.bottom+height*.055f,width*.54f,height*.42f,halo,power*opening*.86f)
        }
        when(cfg.ambience) {
            PillAmbience.NONE -> Unit
            PillAmbience.AURORA -> {
                wash(c,x,b.top+height*.12f,width*.59f,h*1.15f,mist,.55f*strength)
                wash(c,b.right-(x-b.left)*.80f,b.bottom,width*.61f,h*1.24f,halo,.68f*strength)
                wash(c,b.left,y,width*.36f,h*.84f,halo,.36f*strength)
            }
            PillAmbience.TIDE -> {
                wash(c,x,b.bottom,width*.8f,h,mist,.45f*strength)
                for(i in 0..5) {
                    wave.rewind()
                    val shift=i*.24f
                    val offset=b.top+height*(.51f+i*.085f)
                    val amplitude=height*(.18f+i*.008f)
                    wave.moveTo(b.left,offset+amplitude*sin(a+shift))
                    wave.cubicTo(b.left+width*.32f,offset+amplitude*1.6f*cos(a+shift),
                        b.left+width*.68f,offset-amplitude*1.9f*sin(a+shift),b.right,offset-amplitude*cos(a+shift))
                    paint.style=Paint.Style.STROKE;paint.strokeWidth=d*(if(i==3)1.1f else .57f)
                    paint.color=fadeInk(mixInk(primary,secondary,i*.18f),strength*(if(i==3).52f else .3f))
                    c.drawPath(wave,paint)
                }
            }
            PillAmbience.STARS -> {
                wash(c,x,y,width*.72f,h,halo,strength*.45f)
                paint.style=Paint.Style.FILL
                for(i in 0..25) {
                    val u=(i*.618034f+phase*(1+i%2))%1f
                    val v=.5f+.46f*sin(i*2.19f+a)
                    val life=(1f-cos(u*6.2831855f))*.5f
                    paint.color=fadeInk(if(i%4==0)primary else Color.WHITE,strength*life*(.42f+.36f*sin(a*2f+i)))
                    c.drawCircle(b.left+width*u,b.top+height*v,d*(.42f+i%4*.25f),paint)
                }
            }
        }
        when(cfg.light) {
            PillLight.NONE -> Unit
            PillLight.BREATHE -> {
                val breath=.53f+.39f*sin(a*2)
                wash(c,b.left+height*.39f,b.centerY(),h*.96f,h,mist,strength*breath)
                wash(c,b.right,b.centerY(),width*.38f,h,halo,strength*(1f-breath)*.65f)
            }
            PillLight.SHEEN -> {
                val sweep=(phase*2f)%1f
                val centre=b.left+width*(sweep*1.9f-.45f)
                c.save();c.translate(centre,b.centerY());c.skew(-.34f,0f)
                wash(c,0f,0f,width*.26f,height*.57f,sheen,.54f*strength);c.restore()
            }
            PillLight.COMET -> {
                val pad=.86f*d
                if(pathRadius!=r || inset.left!=b.left+pad || inset.top!=b.top+pad || inset.right!=b.right-pad || inset.bottom!=b.bottom-pad) {
                    pathRadius=r
                    inset.set(b);inset.inset(pad,pad)
                    val round=(r-pad).coerceAtLeast(0f)
                    outline.rewind();outline.addRoundRect(inset,round,round,Path.Direction.CW);measure.setPath(outline,true)
                }
                val len=measure.length
                if(len>0f) {
                    val head=len*((phase*2f)%1f)
                    if(measure.getPosTan(head,point,null)) {
                        wash(c,point[0],point[1],h*.91f,h*.82f,mist,strength*.55f)
                        paint.style=Paint.Style.STROKE;paint.strokeWidth=d*1.32f
                        val from=(head+len*.86f)%len
                        if(measure.getPosTan(from,anchor,null)) {
                            trace.rewind()
                            if(head<from) {measure.getSegment(from,len,trace,true);measure.getSegment(0f,head,trace,true)}
                            else measure.getSegment(from,head,trace,true)
                            val length=hypot(point[0]-anchor[0],point[1]-anchor[1]).coerceAtLeast(1f)
                            matrix.setScale(length,length);matrix.postTranslate(point[0],point[1])
                            tail?.setLocalMatrix(matrix)
                            paint.shader=tail;paint.color=fadeInk(Color.WHITE,power*.93f)
                            c.drawPath(trace,paint);paint.shader=null
                        }
                    }
                }
            }
        }
        if(cfg.light!=PillLight.NONE && edgePulse>0f) {
            wash(c,b.right,b.centerY(),width*.46f,h,halo,strength*edgePulse*.45f)
        }
    }
}

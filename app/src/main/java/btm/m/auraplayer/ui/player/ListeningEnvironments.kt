// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.*

/** A broad sheet of light, drawn as tapered facets sharing their moving Bézier boundary.
 * No per-frame paths, gradients or lists are allocated. */
internal class SilkField(private val a: Color, private val b: Color, private val dark: Boolean) {
    private val silk = Path()
    private val count = 11
    private val folds = arrayOf(
        floatArrayOf(0f,.18f,.34f,.46f,.53f,.575f,.608f,.626f,.65f,.69f,.78f,1f),
        floatArrayOf(0f,.07f,.112f,.124f,.158f,.204f,.33f,.49f,.66f,.8f,.91f,1f))
    private val reflect = floatArrayOf(.07f,.16f,.25f,.37f,.58f,.75f,.95f,.83f,.56f,.39f,.21f)
    private val layers = Array(3) { i ->
        val y = when(i){0 -> a; 1 -> b;else -> lerp(a,Color.White,.53f)}
        val m = lerp(a,b,.57f)
        Brush.horizontalGradient(0f to y,.19f to m,.46f to b.copy(.36f),.68f to m.copy(.75f),.94f to y,1f to a)
    }
    private val left = FloatArray(4)
    private val right = FloatArray(4)
    private val mist = Brush.radialGradient(0f to a,.38f to b.copy(.53f),1f to a.copy(0f),center=Offset.Zero,radius=1f)
    fun DrawScope.render(w: Float,h: Float,phase: Float,lyrics: Boolean) {
        translate(.85f*w,h*(.42f+.16f*sin(phase))) {
            scale(w*.75f,h*.58f,Offset.Zero){drawCircle(mist,1f,Offset.Zero,if(dark).275f else .19f)}
        }
        for(i in 0..2) {
            val p = phase+i*1.36f
            val q = if (lyrics) .493f else .41f
            val y = (q+.04f*i)*h
            val lift = if(lyrics) h*.21f else h*.178f
            left[0]=y+lift*(.14f+.41f*cos(p))
            left[1]=y+lift*(.74f+.39f*sin(p))
            left[2]=y+lift*(-.82f+.8f*sin(p+.5f))
            left[3]=y-lift*(1.28f+.68f*cos(p))
            right[0]=left[0]+lift*(.88f-.3f*cos(p))
            right[1]=left[1]-lift*(.19f+.19f*sin(p))
            right[2]=left[2]+lift*(.92f+.38f*cos(p))
            right[3]=left[3]+lift*(.73f+.5f*sin(p))
            for (j in 0 until count) {
                val l=folds[i%2][j]; val r=folds[i%2][j+1]
                silk.rewind();silk.moveTo(0f,heightAt(0,l))
                silk.cubicTo(.37f*w,heightAt(1,l),.66f*w,heightAt(2,l),w,heightAt(3,l))
                silk.lineTo(w,heightAt(3,r))
                silk.cubicTo(.66f*w,heightAt(2,r),.37f*w,heightAt(1,r),0f,heightAt(0,r));silk.close()
                val k = if(i%2==0) j else (j+3).coerceAtMost(count-1)
                drawPath(silk,layers[i],reflect[k]*(if(lyrics) .356f else if(dark) .292f else .42f))
            }
        }
    }
    private fun heightAt(i: Int,k: Float) = left[i]+k*(right[i]-left[i])
}

/** Fine ice travels along the ring. The distant terrain and the night side stay fixed. */
internal class OrbitalField(private val dark: Boolean, a: Color, b: Color) {
    private val light=Brush.radialGradient(listOf(Color.White,Color(0xffffdcc7).copy(.65f),b.copy(0f)),Offset.Zero,1f)
    private val haze=Brush.radialGradient(listOf(a.copy(.19f),b.copy(.08f),b.copy(0f)),Offset.Zero,1f)
    private val glint=if (dark) Color(0xfff8ecff) else Color(0xfff4dbcc)
    private val ice=Brush.radialGradient(0f to Color(0xffffe3d5),.38f to Color(0xff968dbb),.88f to Color(0xff23274c),1f to b,
        center=Offset(-.42f,-.53f),radius=1.55f)
    fun DrawScope.drawSpace(t: Float) {
        val w=size.width;val h=size.height;val s=size.minDimension
        val bounds=sceneryCrop(w,h,941,1672,.281f,.776f)
        translate(.63f*w,.24f*h){ scale(w*.68f,h*.62f,Offset.Zero){drawCircle(haze,1f,Offset.Zero,.7f+.27f*sin(t))} }
        for(i in 0..57) {
            val u = ((i*37%101)/101f + t*.15915494f*(1+i%3))%1f
            val x = bounds.x+bounds.width*u
            val y = bounds.y + bounds.height*(.333f-.141f*u+.017f*(i%3)-.028f*cos(u*3.51f))
            val f = sin(u*3.14159f)*(.54f+.42f*cos(i+5f*t))
            if (i%6==0) {
                val r=s*(.008f+.006f*sin(i+t))
                translate(x,y){scale(r,r,Offset.Zero){ drawCircle(light,1f,Offset.Zero,f) }}
            }
            drawCircle(glint,s*(.00087f+.00035f*(i%4)),Offset(x,y),f)
        }
        val angle = t+.64f
        val rad=s*(.024f+.006f*cos(angle))
        translate(w*(.159f+.077f*sin(angle)),h*(.117f+.026f*cos(angle))){
            scale(rad,rad,Offset.Zero){
                scale(2.7f,2.7f,Offset.Zero){drawCircle(light,1f,Offset.Zero,.38f)}
                drawCircle(ice,1f,Offset.Zero)
            }
        }
    }
}

/** Light moves independently through each landscape. These layers remain readable at rest. */
internal class LandscapeLight(private val dark:Boolean,private val scene:Int) {
    private val color=if (scene==5) Color(0xffffe7cf) else Color(0xffffeb9d)
    private val light=Brush.radialGradient(listOf(color,color.copy(.35f),color.copy(0f)),Offset.Zero,1f)
    private val fall=Brush.radialGradient(listOf(Color(0xffc4f6ff),Color(0xffdfe6ff).copy(.47f),Color(0xffdfe6ff).copy(0f)),Offset.Zero,1f)
    private val haze = if(dark)Color(0xff06142a) else Color(0xfffaf8f5)
    private val shade = Brush.verticalGradient(0f to haze.copy(.18f),.217f to haze.copy(.05f),.462f to haze.copy(.08f),
        .637f to haze.copy(.61f),.686f to haze.copy(.69f),.844f to haze.copy(.49f),1f to haze.copy(.58f))
    private val wideShade=Brush.horizontalGradient(0f to haze.copy(.12f),.39f to haze.copy(.06f),.57f to haze.copy(.53f),1f to haze.copy(.59f))
    fun DrawScope.light(t:Float) {
        val w=size.width;val h=size.height;val s=size.minDimension
        when(scene) {
            5 -> for(i in 0..9){
                val v = (i*.373f + t*.15915494f)%1f
                val y = h*(.385f+.045f*i)+.013f*s*sin(i+2f*t)
                translate((1.94f*v-.47f)*w,y){
                    scale(w*.632f,s*(.051f+.077f*(i%3)),Offset.Zero){drawCircle(if(i<4) light else fall,1f,Offset.Zero,.5f*sin(3.14159f*v))}
                }
            }
            7 -> {
                translate(.85f*w+.16f*w*cos(t),-.03f*h) {
                    rotate(23f+11f*cos(t*2f),Offset.Zero){
                        for (i in 0..4) {
                            translate(.093f*s*(i-2),.17f*h) {
                                scale(s*(.07f+.068f*(i%2)),h*.83f,Offset.Zero){ drawCircle(light,1f,Offset.Zero,.285f+.164f*cos(t*3f+i)) }
                            }
                        }
                    }
                }
                for(i in 0..26){
                    val u=(i*.47f+t*.15915494f)%1f
                    val x=w*(.5f+.49f*cos(i*6.512f+t))
                    val r=s*(.009f+.032f*abs(sin(i+t)))
                    translate(x,h*u) {scale(r,r,Offset.Zero){ drawCircle(light,1f,Offset.Zero,sin(3.14159f*u)*.59f) }}
                }
            }
        }
        drawRect(if (w>h) wideShade else shade)
    }
}

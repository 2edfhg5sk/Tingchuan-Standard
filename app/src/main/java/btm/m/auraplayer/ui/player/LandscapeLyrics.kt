// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.*

/** A lit local train runs along the near hillside, in the gap above the transport controls. */
internal class CoastalPlate : LyricPlate() {
    private val rail=Color(0xff09172e)
    private val glint=halo(Color(0xffff9962),65f)
    private val glass=Brush.horizontalGradient(listOf(white.copy(0f),white.copy(.065f),white.copy(0f)),-130f,155f)
    private val coach = Brush.verticalGradient(listOf(Color(0xffa28775),Color(0xff795363),Color(0xff393b5b),rail),-39f,0f)
    private val bed = Brush.verticalGradient(listOf(rail,rail.copy(.37f),rail.copy(0f)),0f,88f)
    private val window = Brush.verticalGradient(listOf(white,Color(0xffefa767)),-30f,-13f)
    private val corner = CornerRadius(3.2f)
    private val side = Path().apply {
        moveTo(2f,-5f);lineTo(2f,-31f);quadraticTo(2f,-38f,12f,-38f);lineTo(212f,-38f)
        cubicTo(224f,-38f,227f,-33f,232f,-22f);lineTo(237f,-10f)
        quadraticTo(237f,-5f,228f,-5f);close()
    }
    private fun DrawScope.coach(head: Boolean, number: Int) {
        drawRoundRect(rail,Offset(8f,-12f),Size(214f,12f),corner,alpha=.96f)
        drawRoundRect(rail,Offset(26f,-42f),Size(66f,6f),corner,alpha=.86f)
        drawRoundRect(rail,Offset(126f,-42f),Size(73f,6f),corner,alpha=.86f)
        drawPath(side,coach,.96f)
        drawLine(paper,Offset(12f,-37.4f),Offset(209f,-37.4f),1.95f,alpha=.8f)
        drawLine(Color(0xffcd6259),Offset(3f,-12f),Offset(230f,-12f),4.9f,alpha=.89f)
        for(i in 0..10){
            val x=9f+18f*i
            val door=i==1 || i==9
            drawRoundRect(rail,Offset(x,-32f),Size(16f,if(door)25f else 15f),corner,alpha=.9f)
            drawRoundRect(window,Offset(x+1.5f,-31f),Size(13.1f,if(door) 9f else 12.8f),corner,alpha=.54f+stars[number*16+i]*.42f)
            if (!door && stars[number*16+i]>.45f) drawCircle(rail,3.9f,Offset(x+10f,-19f),.76f)
        }
        drawRoundRect(rail,Offset(210f,-31f),Size(13f,12f),corner,alpha=.81f)
        if(head) {
            translate(231f,-13f){ drawCircle(glint,65f,Offset.Zero,.91f); drawCircle(white,3.1f,Offset.Zero) }
        } else drawRect(rail,Offset(223f,-20f),Size(19f,12f),.95f)
    }
    override fun DrawScope.draw(w: Float,h: Float,t: Float) {
        val wide=w>h
        if (!wide) flock(.51f*w+102f*cos(t),.323f*h,t,rail,.83f)
        // The sunset and harbour are part of the painting. Shimmer follows the actual reflected sky.
        for (i in 0..41) {
            val v=stars[i]
            val y=h*(.51f+v*v*.112f)
            val x=w*(.826f+(stars[i+89]-.5f)*(.073f+.11f*v))+5f*cos(i+22f*t)
            drawOval(paper,Offset(x,y),Size(3f+12f*stars[i+134],2.2f),.23f+.21f*sin(i+19f*t))
        }
        val trackY=h*(if(wide).717f else .775f)
        val k=if (wide).78f else 1.01f
        val progress=(t*3f/6.2831853f+.61f)%1f
        val x = progress*(w+1070f*k)-320f*k
        translate(0f,trackY) {
            rotate(-1.13f,Offset(w*.5f,0f)) {
                drawRect(bed,Offset(-20f,0f),Size(w+40f,90f),.67f)
                drawLine(rail,Offset(-20f,0f),Offset(w+20f,0f),5.3f,alpha=.91f)
                drawLine(paper,Offset(-20f,-2f),Offset(w+20f,-2f),1.8f,alpha=.51f)
                translate(x,0f){ scale(k,k,Offset.Zero){
                    for(j in 0..3) translate(-239f*j,0f) {coach(j==0,j)}
                }}
            }
        }
        translate(w*(.83f+.15f*sin(2f*t)),0f) {
            rotate(17f,Offset.Zero){drawRect(glass,Offset(-140f,-66f),Size(295f,h+200f),.67f)}
        }
    }
}

/** A translucent bell with a lobed rim, four pleated oral arms and fine trailing filaments.
 * Elastic contractions travel from the mantle into each arm with a delayed phase. */
internal class DeepSeaPlate : LyricPlate() {
    private val cyan = Color(0xff7cf6ff)
    private val rose = Color(0xffffadf8)
    private val shell = Brush.radialGradient(0f to Color(0xff8052c6).copy(.38f), .38f to rose.copy(.34f),
        .64f to Color(0xff7fb9f5).copy(.48f),.82f to cyan.copy(.72f),.94f to Color(0xffdeffff),
        1f to Color(0xff62befd),center=Offset(4f,3f),radius=108f)
    private val shadow = Brush.verticalGradient(listOf(Color(0xffd6ffff).copy(.67f),cyan.copy(0f),
        Color(0xff502692).copy(.34f),Color(0xffd489ff).copy(.56f)), -88f,17f)
    private val tissue = Brush.verticalGradient(0f to Color(0xffffd2ef),.22f to rose,.53f to Color(0xff9397fd),
        .77f to cyan.copy(.42f),1f to cyan.copy(0f), startY=-8f,endY=240f)
    private val silk = Brush.verticalGradient(listOf(Color(0xffdcfffe),cyan.copy(.69f),Color(0xff938fff).copy(.61f),
        cyan.copy(0f)),0f,315f)
    private val lamp = halo(Color(0xff465ff0),227f)
    private val core = halo(Color(0xffff83f2),85f)
    private val lobe = halo(Color(0xffffebfa),32f)
    private val mote = halo(cyan,13f)
    private val glint = halo(white,1f)
    private val strand = Stroke(1.8f,cap=StrokeCap.Round)
    private val cap = Path()
    private val trim = Path()
    private val spread = FloatArray(49)
    private val centerX = FloatArray(49)
    private val depth = FloatArray(49)

    private fun DrawScope.arms(p: Float, breadth: Float, a: Float, distant: Boolean) {
        // Different strand lengths and phase delays keep the tissue connected at every pulse.
        for(i in 0..(if(distant) 5 else 12)) {
            val ox = ((i*29f+2f)%157f-76f)*breadth
            val length = 179f+stars[i+68]*138f
            path.rewind();path.moveTo(ox,-6f)
            for(j in 1..19) {
                val u=j/19f
                val lag=p-u*5.7f+i*2.41f
                path.lineTo(ox*(1f-.5f*u)+u*(21f*sin(lag)+16f*cos(.5f*lag)),length*u+u*9f*sin(lag))
            }
            drawPath(path,silk,alpha=(if(i%3==0) .8f else .52f)*a,style=strand)
        }
        for (i in 0..(if(distant) 1 else 3)) {
            val root = (if(distant)i-.5f else i-1.5f)*23f*breadth
            val length = 123f+stars[i+123]*101f
            for(j in 0..48) {
                val v=j/48f
                val lag=p-5.4f*v+2.16f*i
                val fold = 3.4f*v+p*.15915494f+i*1.58f
                val softness = 1f-v*v
                depth[j] = -7f+v*(length+14f*cos(lag))
                centerX[j] = root*(1f-v*.6f)+sin(lag)*24f*v+sin(fold*6.28318f)*5.4f*softness
                spread[j] = (5.3f+abs(6f*cos(fold*6.28318f))+5f*sin(v*3.14159f))*softness
            }
            for(side in 0..1) {
                path.rewind();path.moveTo(centerX[0],depth[0])
                for(j in 1..48) path.lineTo(centerX[j]-spread[j]*(if(side==0)1f else -.16f),depth[j])
                for(j in 48 downTo 0) path.lineTo(centerX[j]+spread[j],depth[j])
                path.close()
                drawPath(path,if(side==0)tissue else silk,alpha=(if(side==0).62f else .54f)*a)
            }
            if (!distant) for(j in 5..43 step 7) {
                drawCircle(white,1.65f,Offset(centerX[j]-spread[j]*.55f,depth[j]),a*(.71f-.026f*j))
            }
        }
    }

    private fun DrawScope.jelly(p: Float, a: Float, distant: Boolean) {
        val pulse = .5f+.5f*cos(p+.35f*sin(p))
        val breadth = .815f+.205f*pulse
        drawCircle(lamp,227f,Offset.Zero,.38f*a)
        drawOval(rose,Offset(-92f*breadth,-17f),Size(184f*breadth,40f),a*.29f)
        arms(p,breadth,a,distant)
        scale(breadth,1.105f-.19f*pulse,Offset.Zero) {
            cap.rewind();cap.moveTo(-102f,2f)
            cap.cubicTo(-99f,-62f,-55f,-92f,1f,-92f)
            cap.cubicTo(58f,-92f,99f,-55f,102f,2f)
            trim.rewind(); trim.moveTo(102f,2f)
            for (i in 0..11) {
                val x = 102f-17f*i
                val y = 1.5f+sin((i+1)*.261799f)*13f
                val lift=y+7f+3.7f*sin(i+p)+3.5f*pulse
                cap.quadraticTo(x-8.5f,lift,x-17f,y)
                trim.quadraticTo(x-8.5f,lift,x-17f,y)
            }
            cap.close()
            drawPath(cap,shell,.97f*a);drawPath(cap,shadow,.91f*a)
            drawPath(trim,tissue,.88f*a,style=Stroke(4.2f))
            drawCircle(core,85f,Offset.Zero,.59f*a)
            // Four illuminated crescent-shaped gonads inside the translucent bell.
            for (k in 0..3) {
                val angle=k*1.570796f+.4f+.12f*cos(p*.5f)
                val x = cos(angle)*28f
                val y = -19f+sin(angle)*12f
                translate(x,y){
                    scale(.85f,.69f,Offset.Zero){drawCircle(lobe,32f,Offset.Zero,.72f*a)}
                    rotate(48f*cos(angle),Offset.Zero) {
                        drawArc(rose,62f,267f,false,Offset(-12f,-9f),Size(24f,20f),a*.84f,style=rim)
                    }
                }
            }
            if (!distant) {
                for(i in -3..3) {
                    val dx = i*23f
                    path.rewind();path.moveTo(4f,-91f)
                    path.cubicTo(dx*.67f,-80f,dx*1.15f,-42f,dx,3f)
                    path.quadraticTo(dx*1.1f-13f,-65f,4f,-91f)
                    drawPath(path,cyan,.15f*a)
                }
                for(k in 0..60) {
                    val x=stars[k]*188f-93f
                    val y=stars[k+90]*23f-14f+10f*(1f-x*x/9000f)
                    drawCircle(if(k%5==0)rose else white,.67f+stars[k+156]*1.33f,Offset(x,y),a*(.38f+stars[k+56]*.56f))
                }
            }
            rotate(-26f,Offset.Zero){translate(-15f,-77f){scale(36f,8f,Offset.Zero) {drawCircle(glint,1f,Offset.Zero,.78f*a)}}}
            drawPath(cap,cyan,.56f*a,style=fine)
        }
    }
    override fun DrawScope.draw(w: Float,h: Float,t: Float) {
        val wide = w > h
        for(i in 0..56){
            val u=(stars[i]+t*(1+i%2)/6.2831853f)%1f
            val a=sin(u*3.14159f)*(.49f+.31f*sin(i+t*9f))
            val x=w*stars[i+70]+21f*sin(i+t*3f)
            translate(x,h*(1f-u)) {
                if (i%3==0)drawCircle(mote,13f,Offset.Zero,a*.61f)
                drawCircle(cyan,1.2f+2.1f*stars[i+116],Offset.Zero,a)
            }
        }
        for(i in 0..4){
            val x=if(wide) when(i){4->.298f;3->.069f;2->.183f;1->.86f;else->.32f}
                else when(i){4->.815f;3->.16f;2->.87f;1->.717f;else->.155f}
            val y=if(wide) when(i){4->.415f;3->.47f;2->.684f;1->.124f;else->.165f}
                else when(i){4->.323f;3->.546f;2->.556f;1->.108f;else->.413f}
            val s=(if(wide).626f else 1f)*when(i){4->1.23f;3->.637f;else->.23f+.14f*stars[i]}
            val p=t*(10+2*i)+i*3.2f
            val swell=sin(t*(i%3+1)+i)*(if (wide) 26f else 52f)+sin(p)*8f
            translate(w*x+(if(wide)23f else 34f)*cos(t*2f+i),y*h+swell) {
                rotate(10f*sin(t*3f+i)+if(i==4) 12f else -9f,Offset.Zero) {
                    scale(s,s,Offset.Zero){jelly(p,if(i==4) .974f else if(i==3).75f else .42f, i<3)}
                }
            }
        }
    }
}

internal class EclipsePlate : LyricPlate() {
    private val copper = Color(0xffff8c3d)
    private val disc = Brush.radialGradient(listOf(Color(0xff100d1b),Color(0xff220d20),Color(0xff371323)),Offset(-18f,-21f),151f)
    private val sun = Brush.radialGradient(0f to paper,.86f to white,.97f to paper,1f to copper,center=Offset.Zero,radius=108f)
    private val corona = Brush.radialGradient(0f to copper,.39f to paper,.42f to copper.copy(.84f),.52f to copper.copy(.33f),1f to copper.copy(0f),center=Offset.Zero,radius=268f)
    private val star = halo(white,1f)
    private val dust = halo(copper,1f)
    override fun DrawScope.draw(w: Float,h: Float,t: Float) {
        val wide = w > h
        val transit = .5f+.5f*cos(t*2f)
        val axis = w*(if(wide).306f else .786f)
        val y = h*(if(wide).152f else .285f)
        // The moving occulting disc really covers the sun, including the rim.
        translate(axis,y) {
            val k=if(wide) .778f else 1f
            scale(k,k,Offset.Zero) {
                drawCircle(corona,268f,Offset.Zero,.82f-.12f*transit)
                drawCircle(sun,108f,Offset.Zero)
                drawCircle(white,107f,Offset.Zero,.97f,style=rim)
                drawCircle(disc,105f,Offset(-21f*transit,-6.5f*transit))
                val angle=.186f+.63f*sin(t*2f)
                translate(106f*cos(angle),106f*sin(angle)) {
                    val shine=.84f-.14f*transit
                    scale(78f,61f,Offset.Zero) {drawCircle(star,1f,Offset.Zero,shine)}
                    scale(161f,1.87f,Offset.Zero) {drawCircle(star,1f,Offset.Zero,.65f)}
                    drawCircle(white,5.43f,Offset.Zero,.92f)
                }
            }
        }
        for (i in 0..70) {
            val u=(stars[i]+t*(i%3+1)/6.2831853f)%1f
            val x=(1f-u)*w
            val depth=stars[80+i]
            val dy=h*(.501f+.192f*depth)+28f*cos(17f*u+i)
            val alpha = (.51f+.33f*cos(i+19f*t))*sin(3.14159f*u)
            if (i % 5 == 0) translate(x,dy) {
                scale(78f+112f*depth,4.6f+5.5f*depth,Offset.Zero) {drawCircle(dust,1f,Offset.Zero,alpha*.35f)}
            }
            drawOval(paper,Offset(x,dy),Size(1.7f+stars[134+i]*6.2f,1.7f),alpha)
        }
    }
}

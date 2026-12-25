// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import btm.m.auraplayer.playback.LyricTheme
import kotlin.math.*

/** Coordinates are in thousandths of the short side. No screen-size assumption, including posters. */
internal abstract class LyricPlate {
    val path = Path()
    val fine = Stroke(1.6f,cap=StrokeCap.Round)
    val rim = Stroke(3.1f,cap=StrokeCap.Round)
    val white = Color(0xfffff6df)
    val paper = Color(0xffffddb0)
    val ink = Color(0xff081626)
    val stars = FloatArray(224) { ((it*1031+it*it*233+9137) % 11621)/11621f }
    fun halo(c: Color, radius: Float) = Brush.radialGradient(0f to c,.27f to c.copy(.42f),1f to c.copy(0f),center=Offset.Zero,radius=radius)
    abstract fun DrawScope.draw(w: Float,h: Float,t: Float)
    fun DrawScope.flock(x: Float, y: Float, t: Float, color: Color, a: Float) {
        for (i in 0..4) {
            val r = 9f + i*1.65f
            val dx = x+39f*i
            val dy = y+abs(i-2.5f)*21f+sin(i*2.1f+t*4f)*14f
            val flutter = r*(.22f+.63f*cos(42f*t+i*2.1f))
            path.rewind();path.moveTo(dx-r,dy-flutter)
            path.quadraticTo(dx-r*.43f,dy-flutter-4f,dx,dy-2.6f)
            path.quadraticTo(dx+r*.41f,dy-flutter-4f,dx+r,dy-flutter)
            path.quadraticTo(dx+r*.29f,dy-flutter+2f,dx,dy+2.5f)
            path.quadraticTo(dx-r*.42f,dy-flutter+1.5f,dx-r,dy-flutter);path.close()
            drawPath(path,color,alpha=a)
        }
    }
}

internal class LyricIllustration(theme: LyricTheme) {
    private val plate: LyricPlate = when (theme) {
        LyricTheme.LUMINOUS_DRIFT -> RibbonPlate()
        LyricTheme.INK_RIVER -> RiverPlate()
        LyricTheme.MIDNIGHT_VINYL -> VinylPlate()
        LyricTheme.COASTAL_RAIL -> CoastalPlate()
        LyricTheme.JELLYFISH -> DeepSeaPlate()
        LyricTheme.ECLIPSE -> EclipsePlate()
        else -> error("No illustrated backdrop for $theme")
    }
    private val colors = when(theme) {
        LyricTheme.LUMINOUS_DRIFT -> listOf(0xff07152d,0xff11416a,0xff331e4c,0xff0d0a23)
        LyricTheme.INK_RIVER -> listOf(0xff112e40,0xff466e78,0xff79a2a0,0xff071924)
        LyricTheme.MIDNIGHT_VINYL -> listOf(0xff180f29,0xff592243,0xff2a1946,0xff100923)
        LyricTheme.COASTAL_RAIL -> listOf(0xff182946,0xff925977,0xfff58a60,0xff17234a)
        LyricTheme.JELLYFISH -> listOf(0xff14647c,0xff082840,0xff0b1644,0xff0d0924)
        else -> listOf(0xff210e28,0xff793344,0xffa4502d,0xff20122a)
    }.map { Color(it) }
    private val sky = Brush.verticalGradient(colors)
    private val lower = Color(0xff050b19)
    private val veil = Brush.verticalGradient(0f to lower.copy(.41f), .15f to lower.copy(.07f),
        .44f to lower.copy(.09f),.64f to lower.copy(.14f),.87f to lower.copy(.39f),1f to lower.copy(.62f))
    private val readingShade = Brush.horizontalGradient(0f to lower.copy(.42f),.46f to lower.copy(.335f),.81f to lower.copy(.016f),1f to lower.copy(.064f))
    private val wideShade = Brush.horizontalGradient(0f to lower.copy(.21f),.26f to lower.copy(.09f),.57f to lower.copy(.43f),1f to lower.copy(.37f))
    private val transportShade = Brush.verticalGradient(0f to lower.copy(0f),.555f to lower.copy(0f),.685f to lower.copy(.30f),.92f to lower.copy(.12f))
    fun DrawScope.render(seconds: Float, shaded: Boolean, picture: PaintedScenery?, fade: Float) {
        val factor = size.minDimension / 1000f
        if (factor <= 0f) return
        if (!shaded) {
            if (picture == null || fade < 1f) drawRect(sky)
            picture?.draw(this,fade)
        }
        val w = size.width/factor
        val h = size.height/factor
        val t = (seconds % 60f)*.104719755f
        scale(factor,factor,Offset.Zero) { with(plate) { draw(w,h,t) } }
        drawRect(if(w>h) wideShade else readingShade)
        if (w<=h && picture != null) drawRect(transportShade)
        drawRect(veil)
    }
}

private class RibbonPlate : LyricPlate() {
    private val blue = Color(0xff6ce5ff)
    private val violet = Color(0xff9598ff)
    private val mint = Color(0xff9cfff3)
    private val orb = halo(blue,14f)
    private val silk = SilkField(blue,violet,true)
    override fun DrawScope.draw(w: Float,h: Float,t: Float) {
        with(silk){render(w,h,t*3f,true)}
        for(i in 0..38){
            val v = (stars[i]+t*.15915494f*(1+i%2))%1f
            val wave = sin(v*3.14159f)
            val x = w*v
            val y = h*(.56f+.22f*stars[i+50]-.19f*v*v) + 90f*cos(v*5.4f+3f*t+i*.8f)
            translate(x,y) {
                drawCircle(orb,14f,Offset.Zero,.5f*wave)
                drawCircle(mint,1f+stars[i+100]*2f,Offset.Zero,.86f*wave)
            }
        }
    }
}

/** A lateen rig with a curved wooden hull, lit from onboard. The reflection is drawn under
 * the same hull pivot. Its pitch, lamp and wake always travel with the boat. */
private class RiverPlate : LyricPlate() {
    private val ivory = Color(0xffffe4b7)
    private val glow = halo(Color(0xffffda97),253f)
    private val moon = Brush.radialGradient(0f to Color(0xfffffde4),.78f to Color(0xffffe4ad),
        .97f to Color(0xffefb77d),1f to Color(0xffffebbd),center=Offset(-10f,-14f),radius=112f)
    private val crater = halo(Color(0xffac614e),1f)
    private val mist = halo(Color(0xffa7ded7),1f)
    private val gold = Color(0xffff9b40)
    private val sail = Brush.linearGradient(listOf(Color(0xff11363c),Color(0xff325250),Color(0xffec9a53)),Offset(33f,-77f),Offset(-7f,-6f))
    private val reflection = Brush.verticalGradient(listOf(Color(0xff03131a),Color(0xff10242a).copy(0f)),0f,81f)
    private val lamp = halo(Color(0xffff7927),36f)
    private val timber = Color(0xff061924)
    private val hull = Path().apply {
        moveTo(-91f,-21f);cubicTo(-67f,-9f,52f,-4f,87f,-21f)
        quadraticTo(71f,-6f,55f,1f);quadraticTo(12f,6f,-65f,2f);close()
    }
    private val deck = Path().apply {
        moveTo(-44f,-11f);quadraticTo(-43f,-34f,-25f,-34f);lineTo(2f,-32f)
        quadraticTo(16f,-31f,20f,-9f);close()
    }
    private val cloth = Path().apply {
        moveTo(13f,-106f);cubicTo(0f,-95f,-7f,-60f,-3f,-36f)
        quadraticTo(26f,-27f,64f,-30f);quadraticTo(36f,-63f,13f,-106f);close()
    }
    private fun DrawScope.junk(t: Float) {
        val flicker = .87f + .095f*cos(t*27f) + .035f*sin(t*61f)
        for (i in 0..12) {
            val y = 3f+i*4.8f
            val x = sin(i+t*10f)*(4f+.59f*i)
            drawOval(reflection,Offset(x-(68f-i*4f),y),Size(129f-i*8.3f,4.2f),.6f)
            drawOval(gold,Offset(x-51f,y+.5f),Size(14f+12f*stars[i],3f),(.67f-.049f*i)*flicker)
        }
        rotate(1.8f*sin(t*13f),Offset.Zero) {
            drawLine(timber,Offset(14f,-115f),Offset(12f,-4f),3.6f)
            drawLine(timber,Offset(14f,-101f),Offset(-70f,-13f),1.65f)
            drawLine(timber,Offset(14f,-100f),Offset(75f,-15f),1.5f)
            drawPath(cloth,sail);drawPath(cloth,timber,.89f,style=fine)
            for(i in 1..5) {
                val y=-97f+i*11.3f
                drawLine(timber,Offset(8f-i*2.1f,y),Offset(16f+i*7.4f,y+6.7f),2.45f,alpha=.70f)
            }
            drawPath(deck,timber)
            drawLine(paper,Offset(-36f,-31f),Offset(5f,-29f),1.73f,alpha=.56f)
            for (i in 0..3) drawRoundRect(gold,Offset(-34f+i*8f,-24f),Size(5f,9.6f),androidx.compose.ui.geometry.CornerRadius(1.2f),alpha=(.77f-i*.13f)*flicker)
            drawLine(timber,Offset(-53f,-41f),Offset(-53f,-14f),2f)
            drawPath(hull,timber);drawPath(hull,ink,.7f,style=fine)
            drawLine(gold,Offset(-69f,-12f),Offset(6f,-8f),1.7f,alpha=.54f)
            translate(-53f,-32f){
                drawCircle(lamp,36f,Offset.Zero,flicker)
                drawOval(gold,Offset(-5f,-7f),Size(10f,14f),flicker)
                drawCircle(white,3.2f,Offset.Zero,flicker)
            }
        }
    }
    override fun DrawScope.draw(w: Float,h: Float,t: Float) {
        val wide = w>h
        val axis = w * (if(wide) .318f else .807f)
        val moonY = h * (if(wide) .15f else .265f)
        val horizon = h*.556f
        translate(axis,moonY) {
            val k = if(wide) .717f else 1f
            scale(k,k,Offset.Zero) {
                drawCircle(glow,253f,Offset.Zero,.55f+.055f*sin(t*4f))
                drawCircle(moon,86f,Offset.Zero)
                for(i in 0..38) {
                    val angle=stars[i]*6.283185f
                    val r=stars[i+48]*65f
                    val z=4f+stars[i+97]*17f
                    translate(cos(angle)*r,sin(angle)*r) { scale(z,z*.74f,Offset.Zero){drawCircle(crater,1f,Offset.Zero,.083f)} }
                }
                drawCircle(white,85.6f,Offset.Zero,.76f,style=fine)
            }
        }
        for (i in 0..4) {
            val y=if(i<2) moonY+31f+i*22f else h*(.377f+.029f*i)
            val x=if(i<2) axis+136f*sin(t+i*2.1f) else w*(.52f+.31f*sin(t*2f+i*1.8f))
            translate(x,y) { scale(if(i<2) 216f else w*.42f,if(i<2) 12f else 39f,Offset.Zero){ drawCircle(mist,1f,Offset.Zero,if(i<2) .24f else .185f) } }
        }
        if (!wide) flock(w*(.537f+.039f*cos(t)),h*.164f,t,ink,.77f)
        for (i in 0..63) {
            val depth=stars[i]
            val x=axis+((stars[i+64]-.5f)*188f+13f*sin(i+9f*t))*(.32f+depth)
            val y=horizon+depth*depth*.255f*h
            drawOval(ivory,Offset(x,y),Size(5f+stars[i+128]*37f,1.9f+depth),
                (1f-depth)*(.27f+.25f*sin(i+8f*t)))
        }
        val x=if(wide) w*(.168f+.067f*sin(t)) else w*(.696f+.131f*sin(t))
        val y=h*(if(wide).699f else .603f)+2.6f*cos(t*11f)
        translate(x,y) {
            val k = if(wide) .635f else .94f
            scale(k,k,Offset.Zero){ junk(t) }
        }
    }
}

private class VinylPlate : LyricPlate() {
    private val iris=Brush.sweepGradient(0f to Color(0xff16121e),.08f to Color(0xff39334c),.16f to Color(0xff121222),
        .24f to Color(0xff211a2d),.32f to Color(0xffa57050),.37f to Color(0xff3b2936),.52f to Color(0xff131122),
        .69f to Color(0xff272338),.799f to Color(0xff83708b),.878f to Color(0xff2a1c33),1f to Color(0xff16121e),center=Offset.Zero)
    private val grooves=Brush.radialGradient(*buildList {
        add(0f to Color.Transparent)
        for(i in 0..76){
            val f=.324f+i*.0086f
            add(f to Color.Black.copy(.39f));add(f+.0039f to white.copy(if(i%13==0).33f else .064f))
        }
        add(1f to Color.Transparent)
    }.toTypedArray(),center=Offset.Zero,radius=535f)
    private val shell=Brush.linearGradient(listOf(Color(0xffbd684e),Color(0xff6e2139),Color(0xff44223b)),Offset(112f,-122f),Offset(-10f,151f))
    private val glow=halo(Color(0xffff9952),114f)
    private val vinyl=Stroke(3.1f)
    private val deck=Brush.sweepGradient(listOf(Color(0xff402736),Color(0xffefae76),Color(0xff2a1d34),Color(0xff9f7674),Color(0xff402736)),Offset.Zero)
    private val arm=Brush.horizontalGradient(listOf(ink,paper,white,Color(0xffad7f71),ink),-12f,12f)
    private val cast=halo(Color.Black,702f)
    override fun DrawScope.draw(w: Float,h: Float,t: Float) {
        val wide=w>h
        val k=if (wide) .81f else .865f
        translate(w*(if(wide).173f else .831f),h*(if(wide).415f else .401f)) {
          scale(k,k,Offset.Zero) {
            drawCircle(cast,702f,Offset.Zero,.84f)
            drawCircle(deck,566f,Offset.Zero,.92f)
            drawCircle(ink,558f,Offset.Zero,.97f)
            drawCircle(deck,547f,Offset.Zero,.75f)
            drawCircle(ink,542f,Offset.Zero,.87f)
            rotate(8f*sin(t*3f),Offset.Zero){drawCircle(iris,535f,Offset.Zero,.97f)}
            drawCircle(grooves,535f,Offset.Zero,.92f)
            drawCircle(paper,533f,Offset.Zero,.58f,style=vinyl)
            rotate(t*4f*57.29578f,Offset.Zero){
                for(i in 0..9) {
                    val r=172f+i*37f
                    drawArc(white,i*19f,41f,false,Offset(-r,-r),Size(r*2f,r*2f),.13f,style=fine)
                }
                drawCircle(shell,162f,Offset.Zero)
                drawCircle(paper,149f,Offset.Zero,.62f,style=rim)
                drawCircle(ink,75f,Offset.Zero,.4f)
                for(i in 0..24) {
                    val a=i*.1047f-2.82f
                    val p=Offset(cos(a),sin(a))
                    drawLine(paper,p*95f,p*(115f+16f*sin(i*1.09f)),6.1f,StrokeCap.Round,alpha=.68f)
                }
                drawCircle(paper,20f,Offset(0f,117f),.76f)
                drawCircle(white,14f,Offset.Zero,.91f);drawCircle(ink,9f,Offset.Zero)
            }
            // The pickup pivots at its bearing. The cartridge stays on the grooves as the disc turns.
            translate(183f,-558f) {
                rotate(21f+3.6f*sin(t),Offset.Zero) {
                    drawRoundRect(Color.Black,Offset(-7f,5f),Size(25f,330f),androidx.compose.ui.geometry.CornerRadius(6f),alpha=.44f)
                    drawRoundRect(arm,Offset(-11f,-54f),Size(22f,354f),androidx.compose.ui.geometry.CornerRadius(6f))
                    translate(0f,306f) {
                        rotate(25f,Offset.Zero){
                            drawRoundRect(arm,Offset(-30f,-18f),Size(60f,91f),androidx.compose.ui.geometry.CornerRadius(9f))
                            drawRoundRect(ink,Offset(-22f,-12f),Size(44f,70f),androidx.compose.ui.geometry.CornerRadius(4f))
                            drawLine(paper,Offset(0f,6f),Offset(0f,40f),4f)
                            drawRect(Color(0xffeb6d39),Offset(-15f,63f),Size(30f,18f))
                        }
                    }
                    drawCircle(ink,72f,Offset.Zero)
                    drawCircle(deck,63f,Offset.Zero)
                    drawCircle(ink,52f,Offset.Zero)
                    drawCircle(deck,34f,Offset.Zero)
                    drawCircle(white,9f,Offset.Zero)
                }
            }
          }
        }
        for(i in 0..6) {
            translate(stars[i+1]*w,(.13f+stars[i+40]*.81f)*h+31f*cos(t*3f+i)) {
                drawCircle(glow,114f,Offset.Zero,.12f+.075f*cos(t*4f+i))
            }
        }
    }
}

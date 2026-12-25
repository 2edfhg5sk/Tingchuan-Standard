// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.*
import btm.m.auraplayer.playback.PlayerWeather

/** Low-contrast motion stays at the periphery, below artwork, lyrics and transport. */
internal class ListeningArtwork(size: Size, private val dark: Boolean, scene: Int, motion: Int,
                                scenery: PaintedScenery?, advanced: Boolean, economy: Boolean) {
    private val w = size.width
    private val h = size.height
    private val wide = w > h
    private val a = when (scene) {
        1 -> Color(0xFF54EFD6)
        2 -> Color(0xFFFFAE7F)
        3 -> Color(0xFFBD9AFF)
        else -> Color(0xFF69CEFF)
    }
    private val b = when (scene) {
        1 -> Color(0xFF4879E7)
        2 -> Color(0xFFFF7097)
        3 -> Color(0xFFFBABD1)
        else -> Color(0xFFA693FF)
    }
    private val silk = if(motion==3) SilkField(a,b,dark) else null
    private val orbit = if(motion==4) OrbitalField(dark,a,b) else null
    private val landscape = if(motion in 5..7) LandscapeLight(dark,motion) else null
    private val river = if(motion==6 && scenery != null) Waterfront(size,scenery,advanced,economy) else null
    private val sky = Brush.linearGradient(if(dark)
        listOf(Color(0xff080f2d),lerp(Color(0xff181134),a,.29f),lerp(Color(0xff1d1032),b,.24f),Color(0xff101827))
        else listOf(Color(0xffe8eafd),lerp(Color.White,a,.43f),lerp(Color.White,b,.51f),Color(0xffefedff)),Offset.Zero,Offset(w*.71f,h))
    private val glass = if(dark) Color(0xff070a20) else Color(0xfffffdf7)
    private val veil = if (wide) Brush.horizontalGradient(listOf(glass.copy(.02f),glass.copy(.04f),glass.copy(.34f)))
        else Brush.verticalGradient(0f to glass.copy(.16f),.52f to glass.copy(.035f),.68f to glass.copy(.395f),1f to glass.copy(.32f))
    fun DrawScope.paint(motion: Int, angle: Float, picture: PaintedScenery?, fade:Float) {
        when (motion) {
            3 -> {
                drawRect(sky,alpha=.72f)
                picture?.draw(this,fade*if (dark) .91f else .64f)
                silk?.let {with(it){render(w,h,angle,false)}}
                drawRect(veil,alpha=.906f)
            }
            4 -> {
                drawRect(sky,alpha=.89f)
                picture?.draw(this,fade*if(dark).99f else .64f)
                orbit?.let {with(it){drawSpace(angle)}}
                drawRect(veil)
            }
            else -> {
                val opacity = fade*if(dark).885f else .79f
                if (picture != null && river != null) with(river) { render(picture,angle,opacity) }
                else picture?.draw(this,opacity)
                if(!dark)drawRect(glass,alpha=.15f*fade)
                landscape?.let {with(it){light(angle)}}
            }
        }
    }
}

/** Particles are deterministic and have no mutable simulation or wall-clock discontinuities. */
internal class AirborneDetails(private val dark: Boolean) {
    private val light = if (dark) Color(0xFFFFE5A4) else Color(0xFFDB7E2C)
    private val seed = if (dark) Color(0xFFFFFDDA) else Color(0xFFB35724)
    private val halo = Brush.radialGradient(0f to light,.22f to light.copy(.5f),1f to light.copy(0f),center=Offset.Zero,radius=1f)
    private val petal = Path().apply {
        moveTo(0f,1f);cubicTo(-.42f,.56f,-.99f,-.48f,-.31f,-.96f)
        lineTo(0f,-.68f);lineTo(.27f,-.97f);cubicTo(.94f,-.57f,.69f,.57f,0f,1f);close()
    }
    private val rose = Brush.linearGradient(listOf(Color(0xFFFFB8D3),if(dark)Color(0xFFFFF4E8) else Color(0xFFE97996),Color(0xFFF682AB)),Offset(-.31f,-1f),Offset(.44f,1f))
    private val pearl = Brush.sweepGradient(listOf(Color(0xFF95EDFF), Color(0xFFE995EE),Color.White,
        Color(0xFF91C0DB), Color(0xFF95EDFF)),Offset.Zero)
    private val skin = Brush.radialGradient(0f to Color.White.copy(0f),.68f to Color.White.copy(.018f),
        1f to (if(dark)Color(0xFFADCFFF) else Color(0xFF5C91C1)).copy(.40f),center=Offset.Zero,radius=1f)
    private val ring = Stroke(.084f)
    private val flash = Brush.radialGradient(0f to Color.White,.29f to Color(0xff9eccff).copy(.52f),1f to Color(0xffa3bbff).copy(0f),center=Offset.Zero,radius=1f)
    private val fold = Path().apply { moveTo(0f,1f); quadraticTo(.32f,.19f,0f,-.68f);quadraticTo(-.55f,-.41f,0f,1f); close() }
    private val gleam = Stroke(.089f,cap=StrokeCap.Round)
    private val maple = Path().apply {
        moveTo(0f,-1.23f);lineTo(.21f,-.56f);lineTo(.5f,-.71f);lineTo(.37f,-.12f)
        lineTo(.91f,-.52f);lineTo(.82f,-.22f);lineTo(1.18f,-.12f);lineTo(.51f,.26f)
        lineTo(.89f,.49f);lineTo(.62f,.56f);lineTo(.7f,.84f);lineTo(0f,.55f)
        lineTo(-.67f,.78f);lineTo(-.6f,.54f);lineTo(-.93f,.43f);lineTo(-.51f,.26f)
        lineTo(-1.17f,-.12f);lineTo(-.79f,-.18f);lineTo(-.92f,-.52f);lineTo(-.36f,-.12f)
        lineTo(-.5f,-.7f);lineTo(-.21f,-.56f);close()
    }
    private val autumn = Brush.linearGradient(listOf(Color(0xffffda6c),Color(0xffff853d),Color(0xffd42d27)),Offset(-.5f,-.8f),Offset(.45f,.73f))
    private val comet = if (dark) Color(0xffceefff) else Color(0xff4f7fbe)
    private val tail = Brush.horizontalGradient(listOf(comet.copy(0f),comet.copy(.22f),comet),-1f,0f)

    fun DrawScope.particle(type: PlayerWeather, time: Float, index: Int,
                           x: Float, y: Float, speed: Float, depth: Float) {
        val cycle = (y + time * (3 + index%7) / 120f) % 1f
        val fade = min(1f, min(cycle,1f-cycle)*8f)
        val phase = index*4.183f + time * (.05235988f * (7 + index%11))
        val drift = sin(phase)*.043f + .02f*cos(2f*phase+speed)
        val px = size.width * (x + drift)
        val relativeY = if(type==PlayerWeather.FIREFLIES || type==PlayerWeather.BUBBLES) 1f-cycle else cycle
        val obstacle = if (size.width>size.height) {
            if (x>.4f && relativeY in .17f.. .77f) .42f else 1f
        } else when {
            relativeY in .61f.. .742f && x<.69f -> .38f
            relativeY>.75f && x in .12f.. .88f -> .48f
            else -> 1f
        }
        val intensity=fade*(.52f+.29f*depth)*obstacle
        when (type) {
            PlayerWeather.MAPLE -> {
                val radius = density*(5.81f+depth*5.9f)
                translate(px+size.width*.09f*sin(phase*2f),size.height*cycle) {
                    rotate(phase*57.29578f + 21f*sin(phase*3f),Offset.Zero) {
                        scale(radius*(.16f+.84f*abs(sin(phase))),radius,Offset.Zero) {
                            drawPath(maple,autumn,alpha=intensity*.93f)
                            drawLine(Color(0xffad481f),Offset(0f,.5f),Offset(.02f,1.16f),.108f,alpha=intensity)
                            drawLine(Color(0xffffefb1),Offset(0f,.57f),Offset(.0f,-.92f),.08f,alpha=intensity*.77f)
                        }
                    }
                }
            }
            PlayerWeather.METEORS -> {
                val u = (y+time*(11+index%8)/120f)%1f
                if (u>.215f) return
                val travel = (u/.215f).coerceIn(0f,1f)
                val a=sin(travel*3.14159f)*(.31f+.26f*depth)
                val len=size.minDimension*(.098f+.108f*depth)
                val sx=size.width*(.25f+1.02f*x) - travel*len*2.7f
                val sy=size.height*((index*47%109)/160f)+travel*len*1.5f
                translate(sx,sy) {
                    rotate(151f,Offset.Zero) {
                        scale(len,density,Offset.Zero) {
                            drawRect(tail,Offset(-1f,-.84f),Size(1f,1.68f),a)
                            drawRect(tail,Offset(-1f,-2.1f),Size(1f,4.2f),a*.16f)
                        }
                    }
                    val flare = density*12f
                    scale(flare,flare,Offset.Zero){ drawCircle(flash,1f,Offset.Zero,a) }
                    drawCircle(comet,density*1.84f,Offset.Zero,a)
                }
            }
            PlayerWeather.FIREFLIES -> {
                val glow = (.5f+.5f*sin(phase*3f))
                val radius = density*(6f+8.4f*depth)*(1f+.31f*glow)
                translate(px,size.height*(1f-cycle)+density*8f*cos(phase)) {
                    scale(radius,radius,Offset.Zero) {
                        drawCircle(halo,1f,Offset.Zero,intensity*(.19f+.47f*glow))
                        drawCircle(seed,.154f,Offset.Zero,intensity*(.48f+.51f*glow))
                    }
                }
            }
            PlayerWeather.PETALS -> {
                val r = density * (4.64f + 5.7f * depth)
                translate(px + size.width*.098f*(cycle-.5f),size.height*cycle) {
                    rotate(38f*sin(phase*3f)+phase*57.29578f,Offset.Zero) {
                        scale(r*(.21f+.79f*abs(cos(phase*2f))),r,Offset.Zero) {
                            drawPath(petal,rose,alpha=intensity*.76f)
                            drawPath(fold,Color(0xffbc3f78),alpha=intensity*.43f)
                            drawLine(Color.White,Offset(0f,.91f),Offset(.1f,-.42f),.09f,alpha=intensity*.68f)
                        }
                    }
                }
            }
            PlayerWeather.BUBBLES -> {
                val radius = density*(4.9f+depth*depth*8.5f)
                translate(px,size.height*(1f-cycle)) {
                    scale(radius*(1f+.041f*sin(phase)),radius,Offset.Zero) {
                        drawCircle(skin,1f,Offset.Zero,intensity*.84f)
                        drawOval(flash,Offset(.11f,.3f),Size(.63f,.49f),alpha=intensity*.45f)
                        drawCircle(pearl,1f,Offset.Zero,intensity*.86f,style=ring)
                        drawArc(Color.White,196f,67f,false,Offset(-.82f,-.82f),Size(1.64f,1.64f),intensity*.92f,style=gleam)
                        drawCircle(Color.White,.088f,Offset(-.52f,-.39f),intensity*.9f)
                    }
                }
            }
            else -> Unit
        }
    }
}

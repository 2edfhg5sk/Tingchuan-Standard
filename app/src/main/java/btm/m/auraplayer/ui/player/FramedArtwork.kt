// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clipToBounds
import coil3.compose.AsyncImage
import btm.m.auraplayer.playback.CoverTheme
import kotlin.math.*

/** Pause the playhead in place when hidden, dragged or paused. Only the drawing layer reads it. */
@Composable
internal fun rememberTurn(running: Boolean, seconds: Float): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    val animate = running && !btm.m.auraplayer.ui.LocalLowPower.current && android.animation.ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(animate, seconds) {
        if (!animate) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val elapsed = now - last
            if (elapsed < 10_000_000L) continue
            phase.floatValue = (phase.floatValue + elapsed.coerceAtMost(100_000_000L) / (seconds * 1e9f)) % 1f
            last = now
        }
    }
    return phase
}

/** The caption rounds the lower right corner before rising. Progress comes from the shared
 * cover, so a dragging finger can stop or reverse the transition at any point. */
private fun cornerEase(p: Float, from: Float, to: Float): Float {
    val x=((p-from)/(to-from)).coerceIn(0f,1f)
    return x*x*(3f-2f*x)
}
internal fun captionBeside(p:Float) = cornerEase(p,.31f,.695f)
internal fun captionRise(p:Float) = cornerEase(p,.695f,.966f)

internal data class ArtPose(val scale: Float, val x: Float, val y: Float, val angle: Float)

internal fun artPose(theme: CoverTheme, amount: Float): ArtPose {
    val t = amount.coerceIn(0f, 1f)
    return when (theme) {
        CoverTheme.SLEEVE -> ArtPose(1f - .305f*t, -.147f*t, 0f, 0f)
        CoverTheme.LENS -> ArtPose(1f - .114f*t, 0f, 0f, 0f)
        CoverTheme.PRINT -> ArtPose(1f - .219f*t, -.008f*t, -.031f*t, -4f*t)
        CoverTheme.CASSETTE -> ArtPose(1f - .286f*t, -.046f*t, -.092f*t, -5f*t)
        CoverTheme.FILM -> ArtPose(1f - .266f*t, 0f, 0f, 0f)
        else -> ArtPose(1f,0f,0f,0f)
    }
}

/** Retain the live art (and its gesture, HDR, mix and video layers) throughout the transition. */
@Composable
internal fun FramedArtwork(
    theme: CoverTheme, modifier: Modifier, radius: Dp, amount: Float, playing: Boolean,
    tint: Color, ink: Color, previous: String?, next: String?, progress: () -> Float,
    content: @Composable (Modifier, Dp) -> Unit,
) {
    if (!theme.framed) { content(modifier, radius); return }
    val t = amount.coerceIn(0f, 1f)
    val pose = artPose(theme, t)
    val phase = rememberTurn(playing && t > .04f, when(theme) {
        CoverTheme.SLEEVE -> 14f
        CoverTheme.CASSETTE -> 4.35f
        CoverTheme.FILM -> 8f
        else -> 22f
    })
    val tapePosition = rememberUpdatedState(progress)
    val amountNow = rememberUpdatedState(t)
    val frame = if (t < .001f) Modifier else remember(theme,tint,ink) { Modifier.drawWithCache {
        val a = if (theme == CoverTheme.CASSETTE || theme == CoverTheme.FILM) null else AlbumFinish(size, tint, ink)
        val analog = if (a == null) AnalogFrame(tint) else null
        onDrawWithContent {
            val t = amountNow.value
            val turn = phase.value
            if (analog != null && a == null) {
                with(analog) { background(theme, t) }
                drawContent()
                with(analog) { foreground(theme, turn, t, if(theme==CoverTheme.CASSETTE)tapePosition.value() else 0f) }
                return@onDrawWithContent
            }
            checkNotNull(a)
            when (theme) {
                CoverTheme.SLEEVE -> with(a) { record(turn, t) }
                CoverTheme.PRINT -> with(a) { print(t) }
                CoverTheme.LENS -> with(a) { glass(turn, t) }
                else -> Unit
            }
            drawContent()
            if (theme == CoverTheme.LENS) with(a) { polish(turn, t) }
            if (theme == CoverTheme.PRINT) with(a) { stamp(turn, t) }
            if (theme == CoverTheme.SLEEVE) with(a) { spine(t) }
        }
    } }
    Box(modifier.then(frame)) {
        if (theme == CoverTheme.FILM && t > .12f) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                @Composable fun neighbour(uri: String?, direction: Float) {
                    if (uri == null) return
                    AsyncImage(uri, null, Modifier.fillMaxSize().graphicsLayer {
                        scaleX = .734f; scaleY = .734f
                        translationX = direction * size.width * .759f
                        alpha = .61f * t
                    }, contentScale = ContentScale.Crop)
                }
                neighbour(previous, -1f)
                neighbour(next, 1f)
            }
        }
        val corner = when (theme) {
            CoverTheme.LENS -> radius
            CoverTheme.PRINT, CoverTheme.CASSETTE, CoverTheme.FILM -> radius * (1f - .90f*t)
            else -> radius * (1f - .61f*t)
        }
        val lensClip = remember(theme,t) {
            if (theme == CoverTheme.LENS) androidx.compose.foundation.shape.RoundedCornerShape((50f * t).roundToInt()) else null
        }
        content(Modifier.fillMaxSize().graphicsLayer {
            translationX = pose.x * size.width
            translationY = pose.y * size.height
            scaleX = pose.scale; scaleY = pose.scale; rotationZ = pose.angle
            if (lensClip != null) { shape = lensClip; clip = true }
        }, corner)
    }
}

private class AlbumFinish(viewport: Size, val tint: Color, ink: Color) {
    val side = viewport.minDimension
    private val black = Color(0xFF080911)
    private val pearl = Color(0xFFFFFAF1)
    // The foil reflects the light of the sleeve. Keep high-chroma album accents on the cover.
    private val foil = lerp(Color(0xffa5b6d9),tint,.25f)
    private val label = Brush.linearGradient(listOf(lerp(foil,black,.62f),lerp(foil,black,.29f),
        lerp(foil,Color(0xff544f89),.67f)),Offset(-side*.07f,-side*.11f),Offset(side*.095f,side*.135f))
    private val metal = Brush.sweepGradient(
        0f to Color(0xFF15172A), .08f to Color(0xFF383C5E), .156f to Color(0xFF11121D),
        .24f to Color(0xFF373547), .31f to Color(0xFFB2ADCC), .37f to Color(0xFF252838),
        .54f to Color(0xFF0F111A), .64f to Color(0xFF372942), .75f to Color(0xFF242336),
        .812f to foil, .88f to Color(0xFF46496B), 1f to Color(0xFF15172A), center = Offset.Zero,
    )
    private val tracks = Brush.radialGradient(*buildList {
        add(0f to Color.Transparent)
        for (k in 0..40) {
            val f = .35f + .015f*k
            add(f to Color.Black.copy(.43f)); add((f+.006f) to Color.White.copy(if (k%9==0) .22f else .045f))
        }
        add(1f to Color.Transparent)
    }.toTypedArray(), center = Offset.Zero, radius = side * .335f)
    private val rim = Brush.sweepGradient(listOf(Color.White, tint, Color.White.copy(.1f),
        Color.White, Color(0xFF8DAFFF), Color.White.copy(.12f), tint, Color.White), Offset.Zero)
    private val metallic = Brush.linearGradient(listOf(Color.White.copy(.14f), Color.White.copy(.62f),
        tint.copy(.29f), Color(0xFF333646).copy(.14f), Color.White.copy(.79f)), Offset.Zero, Offset(side,side))
    private val gloss = Brush.linearGradient(listOf(Color.White.copy(.36f), Color.White.copy(.01f), Color.Transparent),
        Offset(-side * .25f,-side*.42f), Offset(0f,side*.032f))
    private val lightInk = if (ink.luminance() < .5f) Color(0xFF506879) else Color(0xFF566676)
    private val seam = Brush.horizontalGradient(listOf(Color.Black.copy(.32f), Color.White.copy(.35f),
        Color.Black.copy(.16f), Color.Transparent),0f,side * .034f)
    private val fine = Stroke(max(1f,side*.002f))
    private val ring = Stroke(side*.019f)
    private val printed = Brush.linearGradient(listOf(Color(0xfff2ebdf),pearl,Color(0xfffcf9ef),Color(0xffeee5d6)),
        Offset(side*.03f,0f),Offset(side*.8f,side))
    private val prism = Brush.sweepGradient(0f to Color(0xff6bbdea),.09f to Color(0xff3b355f),.16f to Color(0xffe5c0ed),
        .24f to Color(0xffacf7fb),.36f to Color(0xff3f4667),.49f to Color(0xff948bc5),.59f to Color(0xffffefd4),
        .652f to Color(0xffb4e9ff),.76f to Color(0xff596792),.817f to Color(0xff211439),.923f to Color(0xffdc8ac6),
        1f to Color(0xff6bbdea),center=Offset.Zero)
    private val glassEdge = Brush.radialGradient(0f to Color.Transparent,.72f to Color.Transparent,
        .86f to Color(0xff89cfff).copy(.045f),.926f to Color(0xff010625).copy(.25f),.975f to tint.copy(.29f),
        1f to Color.White.copy(.51f),center=Offset.Zero,radius=side*.447f)
    private val haze = Brush.radialGradient(0f to tint,.41f to tint.copy(.38f),1f to tint.copy(0f),center=Offset.Zero,radius=side*.56f)
    private val sheen = Brush.radialGradient(0f to Color.White,.3f to Color(0xffb9ecff).copy(.74f),1f to tint.copy(0f),center=Offset.Zero,radius=side*.102f)
    private val photoLip = Brush.verticalGradient(0f to Color.Black.copy(.27f),.015f to Color.Black.copy(.0f),
        .96f to Color.Black.copy(0f),1f to Color.White.copy(.115f), startY=side*.078f,endY=side*.86f)
    private val tines = Stroke(side*.0034f,cap=StrokeCap.Round)
    private val fibers = Path().apply {
        for(i in 0 until 1380) {
            val x=side*(.078f+.84f*((i*359+127)%1409)/1409f)
            val y=side*(.046f+.903f*((i*839+i*i*17+215)%3331)/3331f)
            if(y<side*.085f || y>side*.85f || x<side*.126f || x>side*.88f) {
                moveTo(x,y);relativeLineTo(side*(.00094f+.0011f*(i%3)),side*.0007f)
            }
        }
    }
    private val sheet = Size(.85f*side,.918f*side)
    private val cut = CornerRadius(.008f*side)

    fun DrawScope.record(phase: Float, t: Float) {
        val r = .335f * side
        translate(center.x+side*.118f,center.y){drawCircle(haze,side*.56f,Offset.Zero,.36f*t)}
        translate(center.x + side * .159f * t, center.y) {
            for(i in 0..6) drawCircle(black,r+side*(.007f+.006f*i),Offset(0f,side*.022f),.038f*t)
            drawCircle(black, r + .012f*side, Offset(0f,.007f*side), .19f*t)
            drawCircle(black, r + .005f*side, Offset.Zero, t)
            rotate(phase*360f, Offset.Zero) {
                drawCircle(metal,r,Offset.Zero,t)
                drawCircle(foil,r,Offset.Zero,.068f*t)
                drawCircle(tracks,r,Offset.Zero,t)
                drawCircle(label,r*.318f,Offset.Zero,t)
                drawCircle(foil,r*.235f,Offset.Zero,.44f*t,style=fine)
                drawCircle(pearl,r*.298f,Offset.Zero,.84f*t,style=fine)
                drawCircle(black,r*.045f,Offset.Zero,t)
                drawCircle(black,r*.022f,Offset(r*.208f,0f),.58f*t)
            }
            drawCircle(pearl, r, Offset.Zero, .64f*t, style=fine)
            drawCircle(rim, r*.973f, Offset.Zero, .52f*t,style=fine)
            drawArc(pearl,-41f,65f,false,Offset(-r,-r),Size(2f*r,2f*r),.36f*t,style=tines)
        }
    }

    fun DrawScope.spine(t: Float) {
        val inset = side * .1525f*t
        val right=side*(1f-.2995f*t)
        val top=inset+side*.011f
        val bottom=side-top
        drawRect(seam,Offset(side*.015f*t,top),Size(side*.035f,bottom-top),t)
        drawLine(pearl,Offset(right-.002f*side,top),Offset(right-.002f*side,bottom),side*.003f,alpha=.57f*t)
        for(i in 0..6) drawLine(black,Offset(right+side*(.002f+i*.002f),top),Offset(right+side*(.002f+i*.002f),bottom),side*.0024f,alpha=(.23f-i*.031f)*t)
        drawLine(pearl,Offset(side*.035f,top),Offset(right-.012f*side,top),side*.003f,alpha=.34f*t)
    }

    fun DrawScope.print(t: Float) {
        val origin = center - Offset(sheet.width/2f, sheet.height/2f)
        rotate(5f*t) {
            for(j in 1..6) {
                val r=j*.0045f*side
                drawRoundRect(black,origin+Offset(side*.017f-r,side*.032f-r),Size(sheet.width+2*r,sheet.height+2*r),cut,alpha=.026f*t)
            }
            drawRoundRect(black,origin+Offset(.017f*side,.009f*side),sheet,cut,alpha=.12f*t)
            drawRoundRect(lerp(pearl,tint,.32f),origin+Offset(.015f*side,0f),sheet,cut,alpha=t)
        }
        rotate(-4f*t) {
            for (j in 1..7) {
                val r = side*.0037f*j
                drawRoundRect(black,origin+Offset(.003f*side-r,.016f*side-r*.4f),Size(sheet.width+2*r,sheet.height+1.48f*r),cut,alpha=(.053f-.0051f*j)*t)
            }
            drawRoundRect(Color(0xffcabfb0),origin+Offset(0f,.0052f*side),sheet,cut,alpha=t)
            drawRoundRect(printed,origin,sheet,cut,alpha=t)
            drawPath(fibers,lightInk,alpha=t*.115f,style=fine)
            drawRoundRect(Color.White,origin,sheet,cut,alpha=t,style=fine)
        }
    }

    fun DrawScope.stamp(phase: Float, t: Float) {
        if (t < .86f) return
        val alpha = ((t-.86f)/.14f).coerceIn(0f,1f)
        rotate(-4f*t) {
            val y = side*.91f
            val face=Offset(side*.102f,side*.078f)
            val paperSize=Size(side*.781f,side*.781f)
            drawRoundRect(photoLip,face,paperSize,cut,alpha=.8f*alpha)
            drawRoundRect(black,face,paperSize,cut,alpha=.24f*alpha,style=fine)
            drawLine(black,Offset(.103f*side,.875f*side),Offset(.891f*side,.875f*side),side*.001f,alpha=.165f*alpha)
            drawLine(pearl,Offset(.103f*side,.877f*side),Offset(.891f*side,.877f*side),side*.002f,alpha=.98f*alpha)
            drawLine(lightInk,Offset(.360f*side,y-.015f*side),Offset(.360f*side,y+.015f*side),side*.0017f,alpha=.37f*alpha)
            // Embossed three-stroke mark on the paper rather than over the album.
            for(i in 0..2){
                val x=side*(.388f+.0135f*i)
                drawLine(lightInk,Offset(x,y-.012f*side),Offset(x-(if(i==0)side*.004f else 0f),y+.012f*side),side*.005f,StrokeCap.Round,alpha=.69f*alpha)
            }
            for (i in 0..18) {
                val h = side*(.006f + .011f * abs(sin(i*1.7f+phase*6.283f)))
                val x = side*(.117f + i*.011f)
                drawLine(lightInk, Offset(x,y-h),Offset(x,y+h),side*.0045f, cap=StrokeCap.Round, alpha=.78f*alpha)
            }
            for (i in 0..2) drawCircle(lerp(tint,black,.13f+.26f*i),side*.014f,Offset(side*(.793f+.04f*i),y),alpha)
        }
    }

    fun DrawScope.glass(turn: Float, t: Float) {
        translate(center.x,center.y) {
            drawCircle(haze,side*.56f,Offset.Zero,.52f*t)
            for(j in 0..7)drawCircle(black,side*(.487f+.004f*j), Offset(0f,side*.021f),.047f*t)
            drawCircle(black,side*.493f,Offset.Zero,.78f*t)
            drawCircle(prism,side*.489f,Offset.Zero,.967f*t)
            drawCircle(metallic,side*.486f,Offset.Zero,.47f*t)
            rotate(turn*360f,Offset.Zero) {
                drawCircle(rim,side*.476f,Offset.Zero,.92f*t,style=ring)
                drawCircle(rim,side*.49f,Offset.Zero,t,style=fine)
            }
            drawCircle(prism,side*.455f,Offset.Zero,.78f*t,style=ring)
            drawCircle(black,side*.449f,Offset.Zero,.64f*t)
            drawCircle(pearl,side*.45f,Offset.Zero,.68f*t,style=fine)
        }
    }

    fun DrawScope.polish(turn: Float, t: Float) {
        val r = side*.443f
        translate(center.x,center.y) {
            rotate(13f * sin(6.283f*turn),Offset.Zero) {
                drawCircle(gloss,r,Offset.Zero,t*.61f)
                drawCircle(glassEdge,r,Offset.Zero,.96f*t)
                drawCircle(rim,r,Offset.Zero,t,style=fine)
                drawArc(Color.White,193f,63f,false,Offset(-r,-r),Size(2*r,2*r),.7f*t,style=tines)
                drawArc(pearl,43f,43f,false,Offset(-r,-r),Size(2*r,2*r),.59f*t,style=tines)
                // Reflections have a long tangential axis and a very short radial axis.
                // Place the hotspots inside the bevel, with a softer falloff over the glass.
                rotate(-39f,Offset.Zero) {
                    translate(0f,-side*.463f) {
                        scale(1.43f,.269f,Offset.Zero) { drawCircle(sheen,side*.102f,Offset.Zero,.84f*t) }
                        scale(.78f,.074f,Offset.Zero) { drawCircle(sheen,side*.102f,Offset.Zero,.97f*t) }
                    }
                }
                rotate(-51f,Offset.Zero) {
                    translate(0f,side*.466f) {
                        scale(1.108f,.197f,Offset.Zero) { drawCircle(sheen,side*.102f,Offset.Zero,.51f*t) }
                        scale(.53f,.037f,Offset.Zero) { drawCircle(sheen,side*.102f,Offset.Zero,.78f*t) }
                    }
                }
            }
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import btm.m.auraplayer.playback.CoverTheme
import kotlin.math.*

/** A tape has constant thickness, so the area on the supply and take-up reels is conserved. */
internal fun tapeRadius(progress:Float,takeUp:Boolean):Float {
    val position = if (progress.isFinite()) progress.coerceIn(0f,1f) else 0f
    val fraction = if(takeUp) position else 1f-position
    return sqrt(74f*74f+(147f*147f-74f*74f)*fraction)
}

/** A real queue contact sheet or a clear tape shell in front of the current jacket. */
internal class AnalogFrame(private val tint: Color) {
    private val black=Color(0xff0c101c)
    private val cream=Color(0xfff5e9d2)
    private val red=Color(0xffff6849)
    private val gold=Color(0xffffb362)
    private val warm=Color(0xff391d21)
    private val hairline=Stroke(2f)
    private val border=Stroke(4f)
    private val sleeve=Brush.linearGradient(listOf(tint,cream,Color.White,tint),Offset(105f,0f),Offset(710f,702f))
    private val housing=Brush.linearGradient(listOf(Color.White.copy(.5f),tint.copy(.87f),Color(0xff192535),
        Color(0xff646b73),tint.copy(.82f)),Offset(35f,0f),Offset(420f,418f))
    private val lacquer=Brush.linearGradient(listOf(Color.White.copy(.03f),Color.White.copy(.32f),
        Color.White.copy(.046f), Color.White.copy(0f)),Offset(111f,-73f),Offset(382f,127f))
    private val highlight=Brush.sweepGradient(listOf(black, Color.White, tint, black,Color.White,black),Offset.Zero)
    private val celluloid=Brush.horizontalGradient(listOf(black,Color(0xff2a2a32),black,Color(0xff20171e),black),0f,1000f)
    private val flare=Brush.radialGradient(0f to gold,.21f to red.copy(.79f),1f to red.copy(0f),center=Offset.Zero,radius=299f)
    private val foot=Path().apply {
        moveTo(90f,393f);lineTo(119f,317f);lineTo(522f,317f);lineTo(552f,393f);close()
    }
    fun DrawScope.background(theme: CoverTheme, t: Float) {
        val k=size.minDimension/1000f
        scale(k,k,Offset.Zero) {
            if(theme==CoverTheme.CASSETTE) {
                rotate(-5f*t,Offset(500f-46f*t,500f-92f*t)) {
                    val corner=CornerRadius(13f)
                    val origin=Offset(500f-46f*t-373f,500f-92f*t-373f)
                    drawRoundRect(black,origin+Offset(7f,18f),Size(752f,752f),corner,alpha=.28f*t)
                    drawRoundRect(sleeve,origin,Size(746f,746f),corner,alpha=t)
                }
            } else {
                for(j in 1..5)drawRoundRect(black,Offset(-2f*j,55f+j),Size(1000f+4f*j,897f+3f*j),CornerRadius(13f+j),alpha=.047f*t)
                drawRoundRect(celluloid,Offset(0f,55f),Size(1000f,890f),CornerRadius(13f),alpha=t)
                for(j in 0..1) for(i in 0..16){
                    val pos=Offset(12f+i*58.6f,if(j==0) 74f else 897f)
                    drawRoundRect(black,pos+Offset(-2f,-2f),Size(40f,33f),CornerRadius(5f),alpha=.89f*t)
                    drawRoundRect(cream,pos,Size(36f,29f),CornerRadius(5f),alpha=.71f*t)
                    drawLine(cream,pos+Offset(3f,28f),pos+Offset(33f,28f),2f,alpha=.79f*t)
                    drawRoundRect(tint,pos,Size(36f,29f),CornerRadius(5f),alpha=.32f*t,style=hairline)
                }
                for (i in 0..1) {
                    val x=111f+i*759f
                    drawLine(black,Offset(x,128f),Offset(x,872f),20f,alpha=t)
                    for (j in 0..2) drawLine(gold,Offset(x-5f,124f+j*13f),Offset(x+1f,124f+j*13f),4.5f,alpha=t)
                }
            }
        }
    }
    fun DrawScope.foreground(theme: CoverTheme, phase: Float, t: Float, progress:Float) {
        val k=size.minDimension/1000f
        scale(k,k,Offset.Zero) {
            if(theme==CoverTheme.CASSETTE){
                translate(250f + 58f*t,471f + 80f*t) {
                    rotate(5.5f*t,Offset(320f,193f)){tape(phase,t*t,progress)}
                }
            } else {
                clipRect(0f,56f,1000f,944f) {
                    val angle=phase*6.283185f
                    translate(1009f+27f*cos(angle*2f),550f+327f*sin(angle)) {
                        drawCircle(flare,299f,Offset.Zero,(.21f+.11f*cos(angle))*t)
                    }
                    drawRect(filmEdges, Offset.Zero,Size(1000f,1000f),alpha=t)
                    for(j in 0..1){
                        val y=if(j==0) 116f else 881f
                        drawLine(gold,Offset(8f,y),Offset(992f,y),1.5f,alpha=.49f*t)
                        for(i in 0..12) {
                            val x=74f+6f*i
                            drawLine(gold,Offset(x,y-4f),Offset(x,y+4f),if(i%3==0) 4f else 2f,alpha=.83f*t)
                        }
                    }
                }
            }
        }
    }
    private val filmEdges=Brush.horizontalGradient(0f to black.copy(.73f),.125f to black.copy(.13f),.17f to black.copy(0f),
        .835f to black.copy(0f),.896f to red.copy(.095f),1f to black.copy(.68f),startX=0f,endX=1000f)
    private val lip=Brush.verticalGradient(listOf(Color.White,Color(0xff8c9ba9),black,Color(0xff59616c)),0f,19f)
    private val frost=Brush.linearGradient(0f to Color(0xffd4f8fd),.16f to Color(0xffc5ddef).copy(.58f),.45f to Color(0xff5c6784).copy(.22f),
        .58f to Color.White.copy(.34f),.69f to Color(0xffbbcafa).copy(.16f),1f to Color(0xffe1f2f9).copy(.59f),
        start=Offset(0f,5f),end=Offset(615f,387f))
    private val tapeStock=Brush.sweepGradient(listOf(Color(0xff23191b),Color(0xff5e3b34),Color(0xff241719),Color(0xff16161b),
        Color(0xff3b2221),Color(0xff704538),Color(0xff160f17),Color(0xff23191b)),Offset.Zero)
    private val ceramic=Brush.linearGradient(listOf(Color.White,cream,Color(0xff8a8491)) ,Offset(-12f,-36f),Offset(23f,47f))
    private val bevel=Brush.verticalGradient(listOf(black,Color(0xff4f505d),Color(0xffe4ede7)),135f,226f)
    private val sticker=Brush.linearGradient(listOf(cream,Color(0xfffff5dc),Color(0xffdcc9b0)),Offset(46f,28f),Offset(568f,302f))
    private val shield=Brush.horizontalGradient(listOf(Color(0xff1d1e2f),Color(0xff727581),Color(0xff3a3b4a),Color(0xff182533),Color(0xff42425b)),108f,511f)
    private val glare=Brush.horizontalGradient(0f to Color.White.copy(0f),.4f to Color.White.copy(.25f),.437f to Color.White.copy(.06f),
        .53f to Color.White.copy(.15f),.7f to Color.White.copy(0f), startX=-136f,endX=131f)
    private val barrier=Path().apply {
        moveTo(89f,395f);lineTo(119f,317f);lineTo(522f,317f);lineTo(552f,395f)
    }
    private val shellClip=Path().apply {addRoundRect(RoundRect(Rect(0f,0f,640f,395f),CornerRadius(24f)))}
    private val gate=Path().apply {addRoundRect(RoundRect(Rect(237f,139f,403f,218f),CornerRadius(11f)))}
    private val wound = Stroke(1.2f)
    private val pin = Stroke(2.4f)
    private val wheelLip = Stroke(7f)
    private val wheel= Path().apply {moveTo(-8f,-41f);lineTo(8f,-41f);lineTo(6f,-23f);lineTo(-6f,-23f);close()}
    private fun DrawScope.tape(phase: Float, alpha: Float, progress:Float) {
        val area=Size(640f,395f)
        val corner=CornerRadius(24f)
        // Injection-moulded layers cast onto the sleeve. The border and inspection window remain translucent.
        for (j in 6 downTo 1) {
            val r = j*4f
            drawRoundRect(black,Offset(4f-r,18f-r*.57f),Size(640f+2*r,399f+r*1.7f),CornerRadius(24f+r),alpha=(.024f+.011f*(6-j))*alpha)
        }
        drawRoundRect(black,Offset(0f,10f),area,corner,alpha=.7f*alpha)
        drawRoundRect(housing,Offset(0f,7f),area,corner,alpha=.78f*alpha)
        drawRoundRect(black,Offset.Zero,area,corner,alpha=.36f*alpha)
        drawRoundRect(frost,Offset.Zero,area,corner,alpha=.88f*alpha)
        drawRoundRect(black,Offset(11f,11f),Size(618f,373f),CornerRadius(18f),alpha=.57f*alpha,style=border)
        drawRoundRect(Color.White,Offset(14f,14f),Size(612f,366f),CornerRadius(18f),alpha=.57f*alpha,style=hairline)
        for (i in 0..1) {
            val x=if(i==0)21f else 603f
            drawRoundRect(black,Offset(x,79f),Size(16f,198f),CornerRadius(5f),alpha=.43f*alpha)
            for(k in 0..21) drawLine(cream,Offset(x+2f,84f+k*8.8f),Offset(x+14f,84f+k*8.8f),2.73f,alpha=.65f*alpha)
            val y=if(i==0)21f else 293f
            for(k in 0..18) drawLine(black,Offset(68f+k*28f,y),Offset(80f+k*28f,y),3.7f,alpha=.57f*alpha)
            translate(if(i==0)65f else 575f,325f) {
                drawCircle(black,30f,Offset.Zero,.61f*alpha)
                drawCircle(highlight,27f,Offset.Zero,.81f*alpha,style=border)
                drawCircle(highlight,15f,Offset.Zero,.76f*alpha)
                drawCircle(black,8f,Offset.Zero,.77f*alpha)
            }
        }
        drawRoundRect(black,Offset(45f,34f),Size(550f,252f),CornerRadius(17f),alpha=.55f*alpha)
        drawRoundRect(sticker,Offset(47f,32f),Size(546f,249f),CornerRadius(17f),alpha=.98f*alpha)
        drawRect(black,Offset(70f,49f),Size(52f,51f),.93f*alpha)
        drawLine(cream,Offset(82f,89f),Offset(96f,59f),6.1f,alpha=alpha)
        drawLine(cream,Offset(96f,59f),Offset(110f,89f),6.1f,alpha=alpha)
        drawLine(cream,Offset(86f,81f),Offset(106f,81f),5f,alpha=alpha)
        drawLine(black,Offset(137f,69f),Offset(493f,69f),2.4f,alpha=.44f*alpha)
        drawLine(black,Offset(137f,91f),Offset(493f,91f),2.4f,alpha=.44f*alpha)
        for (k in 0..2) drawLine(if(k==0)red else warm,Offset(519f+k*16f,88f),Offset(534f+k*16f,54f),10f,alpha=.92f*alpha)
        drawRect(red,Offset(47f,107f),Size(546f,38f),alpha)
        drawRect(gold,Offset(47f,145f),Size(546f,23f),alpha)
        drawRect(black,Offset(47f,168f),Size(546f,77f),alpha)
        for(k in 0..20)drawLine(black,Offset(65f+k*6f,261f),Offset(65f+k*6f,if(k%3==0)274f else 269f),2f,alpha=.8f*alpha)
        drawRoundRect(warm,Offset(85f,106f),Size(470f,142f),CornerRadius(71f),alpha=alpha)
        drawRoundRect(bevel,Offset(85f,106f),Size(470f,142f),CornerRadius(71f),alpha=.88f*alpha,style=border)
        drawPath(gate,black,.76f*alpha)
        drawPath(gate,frost,.64f*alpha)
        for (j in 0..1) {
            val x=if(j==0)165f else 475f
            val stock = tapeRadius(progress,j==1)
            clipPath(gate) {
                translate(x,178f) {
                    drawCircle(tapeStock,stock,Offset.Zero,alpha)
                    for (k in 0..16) {
                        val r=stock-k*3.85f
                        if (r>70f)drawCircle(if(k%2==0)black else cream,r,Offset.Zero,(if(k%2==0).51f else .22f)*alpha,style=wound)
                    }
                }
            }
            translate(x,178f){
                drawCircle(black,66f,Offset.Zero,alpha)
                drawCircle(highlight,58f,Offset.Zero,alpha,style=wheelLip)
                drawCircle(black,48f,Offset.Zero,alpha)
                drawCircle(ceramic,46f,Offset.Zero,alpha)
                drawCircle(Color.White,44f,Offset.Zero,.81f*alpha,style=pin)
                drawCircle(black,34f,Offset.Zero,alpha)
                rotate(-360f*phase,Offset.Zero) {
                    for(n in 0..5) rotate(n*60f,Offset.Zero) {
                        drawPath(wheel,cream,alpha)
                        drawLine(Color.White,Offset(-5f,-31f),Offset(-4f,-23f),1.5f,alpha=.78f*alpha)
                        drawCircle(black,2.21f,Offset(20f,-33f),.62f*alpha)
                    }
                }
            }
        }
        drawPath(gate,bevel,alpha,style=border)
        for(i in 0..16){
            val x=249f+9f*i
            drawLine(cream,Offset(x,196f),Offset(x,if(i%4==0)212f else 204f),2.8f,alpha=.94f*alpha)
        }
        drawPath(foot,shield,.67f*alpha);drawPath(barrier,cream,.75f*alpha,style=border)
        drawLine(black,Offset(67f,347f),Offset(101f,362f),5.1f,alpha=.8f*alpha)
        drawLine(black,Offset(575f,347f),Offset(537f,362f),5.1f,alpha=.8f*alpha)
        drawRoundRect(lip,Offset(110f,388f),Size(420f,10f),CornerRadius(2.7f),alpha=.75f*alpha)
        for(i in 0..3){
            val cx=if(i%2==0)32f else 608f
            val cy=if(i<2)32f else 361f
            translate(cx,cy) {
                drawCircle(black,15f,Offset.Zero,.69f*alpha)
                drawCircle(highlight,12f,Offset.Zero,.91f*alpha)
                drawCircle(cream,9f,Offset.Zero,.57f*alpha)
                rotate(21f*i,Offset.Zero) {
                    drawLine(black,Offset(-5f,5f),Offset(5f,-5f),3.5f,alpha=alpha)
                    drawLine(black,Offset(-5f,-5f),Offset(5f,5f),3.5f,alpha=alpha)
                }
            }
            val x=167f+i*101f
            drawCircle(cream,13f,Offset(x,351f),.63f*alpha)
            drawCircle(black,11f,Offset(x,350f),.87f*alpha)
            drawCircle(tint,7f,Offset(x,352f),.17f*alpha)
        }
        drawRoundRect(lacquer,Offset.Zero,area,corner,alpha=.55f*alpha)
        clipPath(shellClip) {
            translate(254f+201f*cos(phase*6.283185f),160f) {
                rotate(24f,Offset.Zero){drawRect(glare,Offset(-148f,-510f),Size(315f,990f),.48f*alpha)}
            }
        }
        drawRoundRect(Color.White,Offset.Zero,area,corner,alpha=.84f*alpha,style=border)
    }
}

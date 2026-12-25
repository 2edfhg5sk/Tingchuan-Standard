// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.cos
import kotlin.math.sin

// Independent tint + motion, rendered below artwork, controls and text. Neither
// overrides the underlying Aura theme nor requires a sensor or artwork bitmap.
@Composable
internal fun ListeningScene(scene:Int, motion:Int, dark:Boolean, alpha:Float, running:Boolean) {
    if (alpha<=0f || scene==0 && motion==0) return
    val tones=remember(scene,dark) {
        when(scene) {
            1 -> if (dark) listOf(0xff092437,0xff075761,0xff071128) else listOf(0xffb4e3ed,0xffd1f5e6,0xffbacfed)
            2 -> if (dark) listOf(0xff471932,0xff853d30,0xff1f1124) else listOf(0xfff5c2c7,0xffffe2b6,0xffebcbd9)
            else -> if (dark) listOf(0xff1a173b,0xff41336a,0xff0b1128) else listOf(0xffccccf6,0xfff7e1fc,0xffc1d4f1)
        }.map { Color(it) }
    }
    val brush=remember(tones) { Brush.verticalGradient(tones) }
    val ink=if(dark) Color.White else tones[0].let { Color(it.red*.36f,it.green*.42f,it.blue*.50f) }
    val phase by rememberTurn(motion != 0 && running, 24f)
    val path=remember { Path() }
    val layer = Modifier.fillMaxSize().graphicsLayer { this.alpha=alpha.coerceIn(0f,1f) }
    if (motion >= 3) {
        val scenery = rememberScenery(Scenery.listening(motion))
        val advanced = btm.m.auraplayer.ui.LocalAdvancedMaterialEnabled.current
        val economy = btm.m.auraplayer.ui.LocalLowPower.current
        val ready by androidx.compose.animation.core.animateFloatAsState(if(scenery == null) 0f else 1f,
            animationSpec = androidx.compose.animation.core.tween(310),label="sceneLight")
        val paint = remember(scene,dark,motion,scenery,advanced,economy) { Modifier.drawWithCache {
            val artwork = ListeningArtwork(size, dark, scene, motion, scenery, advanced, economy)
            onDrawBehind {
                with(artwork) { paint(motion,phase*6.2831855f,scenery,ready) }
                if(scene != 0) drawRect(brush,alpha=.22f)
            }
        } }
        Box(layer.then(paint))
        return
    }
    Canvas(layer) {
        if(scene!=0) drawRect(brush,alpha=.65f)
        val w=size.width
        val h=size.height
        val factor=if(w>h) .63f else 1f
        val angle=phase*6.2831855f
        if (motion==1) {
            // Follow a slow tide at the edges; keep the text column clear.
            for (i in 0..5) {
                path.reset()
                val y=h*(.74f+.036f*i)
                val crest=h*factor*.115f*sin(angle+i*.29f)
                path.moveTo(0f,y+crest)
                path.cubicTo(w*.34f,y-crest*2,w*.65f,y+crest*2,w,y-crest)
                drawPath(path,ink.copy(alpha=.16f-.016f*i),style=Stroke(width=.85f*density))
            }
        } else if (motion==2) {
            for (i in 1..36) {
                val x=((i*47)%101)/101f
                val y=((i*31)%103)/103f
                val light=.5f+.5f*cos(angle*2+i*1.82f)
                drawCircle(ink.copy(alpha=.08f+.29f*light),density*(.6f+light*.85f),
                    Offset(w*(x+.02f*sin(angle+i)),h*(y+.026f*cos(angle+i))))
            }
        }
    }
}

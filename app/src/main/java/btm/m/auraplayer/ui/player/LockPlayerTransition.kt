// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.ui.CapsuleMotion

/** One instance per visible screen cycle. Progress ticks and image loads never restart the page. */
internal class LockPlayerTransition(val animated:Boolean) {
    val entry=Animatable(if(animated)0f else 1f)
    val departure=Animatable(0f)
    var closing by mutableStateOf(false)
    suspend fun appear() {
        if(animated)entry.animateTo(1f,tween(145,easing=LinearEasing))
    }
    suspend fun disappear() {
        if(animated) {
            entry.stop()
            departure.animateTo(1f,tween(160,easing=LinearEasing))
        }
    }
    val page=if(!animated)Modifier else Modifier.graphicsLayer {
        val out=CapsuleMotion.step(departure.value)
        // Entire page and cover are readable from the very first draw, even if animation stalls.
        alpha=1f-.94f*out
        translationY=-25.dp.toPx()*out
        scaleX=1f-.024f*out;scaleY=scaleX
    }
    val cover=if(!animated)Modifier else Modifier.graphicsLayer {
        val t=entry.value
        val u=departure.value
        val rise=1f-(1f-t)*(1f-t)*(1f-t)
        val fall=CapsuleMotion.step(u,0f,.94f)
        translationY=minOf(3.dp.toPx(),size.height*.014f)*(1f-rise)-minOf(15.dp.toPx(),size.height*.08f)*fall
        scaleX=.988f+.012f*rise-.075f*fall
        scaleY=scaleX
        alpha=1f-CapsuleMotion.step(u,.03f,.92f)
    }
}

internal val LocalLockTransition=staticCompositionLocalOf<LockPlayerTransition?> { null }

/** Coil keeps memory hits instant. Only blend a fresh decode into the existing cover. */
internal const val LOCK_IMAGE_BLEND_MS=105

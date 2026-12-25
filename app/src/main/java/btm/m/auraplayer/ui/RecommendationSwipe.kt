// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Only a new pointer sequence that *starts* at rest on the last page can change the batch. */
internal class RecommendationEnd {
    private var firstPull = false
    private var eligible = false
    private var singlePage = false
    private var farEnough = false
    private var claimed = false

    fun begin(atEnd:Boolean, moving:Boolean, fits:Boolean) {
        eligible=atEnd && !moving
        singlePage=fits
        if(!eligible || !fits)firstPull=false
        claimed=false
        farEnough=false
    }

    // Distance is positive in the direction of the next column, in either layout direction.
    fun move(distance:Float, vertical:Float, slop:Float, threshold:Float):Boolean {
        if(!eligible)return false
        if(distance < -slop || abs(vertical)>maxOf(slop,distance*.65f)) {
            eligible=false
            firstPull=false
            return false
        }
        if(distance>slop)claimed=true
        farEnough=distance>=maxOf(threshold,slop*2)
        return claimed
    }

    fun finish(atEnd:Boolean):Boolean {
        val completed=eligible && atEnd && farEnough
        eligible=false
        if(!completed)return false
        // A single-column list is already at its end when first drawn. Require two pulls there too.
        if(singlePage && !firstPull) { firstPull=true;return false }
        firstPull=false
        return true
    }

    companion object {
        fun keepsPosition(before:List<String>,after:List<String>) = before.isEmpty() ||
            (after.size>=before.size && before.indices.all { before[it]==after[it] })
    }
}

@Composable internal fun Modifier.recommendationSwipe(
    batch:Any, onAdvance:(() -> Unit)?, atEnd:()->Boolean={true},
    moving:()->Boolean={false}, fits:()->Boolean={true},
):Modifier {
    if(onAdvance==null)return this
    val direction=if(LocalLayoutDirection.current==LayoutDirection.Ltr)-1f else 1f
    val advance by rememberUpdatedState(onAdvance)
    val endNow by rememberUpdatedState(atEnd)
    val inMotion by rememberUpdatedState(moving)
    val fitsNow by rememberUpdatedState(fits)
    return pointerInput(batch,direction) {
        val guard=RecommendationEnd()
        val slop=viewConfiguration.touchSlop
        val threshold=46.dp.toPx()
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            val edge=endNow()
            val scrolling=inMotion()
            guard.begin(edge,scrolling,fitsNow())
            if(!edge || scrolling)return@awaitEachGesture
            while(true) {
                val event=awaitPointerEvent(PointerEventPass.Initial)
                val change=event.changes.singleOrNull() ?: break
                if(change.id!=down.id || change.isConsumed)break
                val d=change.position-down.position
                val claimed=guard.move(d.x*direction,d.y,slop,threshold)
                if(!change.pressed) {
                    if(guard.finish(endNow())) {
                        change.consume()
                        advance()
                    }
                    break
                }
                if(claimed)change.consume()
            }
        }
    }
}

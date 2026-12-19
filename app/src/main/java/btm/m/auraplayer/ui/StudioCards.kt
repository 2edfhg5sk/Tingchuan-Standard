// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import btm.m.auraplayer.data.CloudMetadataCache
import kotlin.math.abs
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LocalStudioSection = compositionLocalOf { "" }

internal object CardOrder {
    // Opt in only stable destinations, never provider-generated content.
    fun category(section:String,slot:String):Boolean = when(slot) {
        "quick" -> section.startsWith("cloud.")
        "spotlight" -> section.startsWith("home.")
        else -> false
    }
    fun retained(key:String):Boolean {
        val scope=key.removePrefix("order:").removePrefix("off:")
        if(scope.startsWith("tracks.") || scope.startsWith("fields."))return false
        if(!scope.startsWith("cards."))return true
        val path=scope.removePrefix("cards.").substringBefore(':')
        return category(path.substringBeforeLast('.'),path.substringAfterLast('.'))
    }
    // Do not put an account name, song or playlist title in SharedPreferences.
    fun token(value: String) = CloudMetadataCache.digest(value).take(24)
    fun delta(distance: Float, span: Int, threshold: Float): Int {
        if (!distance.isFinite() || span < 1 || abs(distance) < threshold) return 0
        val n = (distance / span).roundToInt()
        return if (n != 0) n else if (distance > 0) 1 else -1
    }
    fun ids(raw: List<String>): List<String> {
        val seen = mutableMapOf<String,Int>()
        return raw.map { key ->
            val n=seen.getOrDefault(key,0)
            seen[key]=n+1
            token("$n:$key")
        }
    }
}

@Composable internal fun DragHint(off:Boolean,title:String,modifier:Modifier=Modifier) {
    Image(if(off)MiuixIcons.Symbol.Add.toImageVector() else AuraDragHandleIcon,
        if(off)"长按恢复 · "+title else "长按项目拖动，松开编辑 · "+title,
        modifier.size(26.dp).clip(CircleShape)
            .background(MiuixTheme.colorScheme.surface.copy(alpha=.88f)).padding(3.dp),
        colorFilter=ColorFilter.tint(if(off)MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary))
}

// Do not consume the event: taps, long press actions and scrolling stay native.
@Composable internal fun Modifier.studioContentOnly(): Modifier {
    val studio=LocalStudio.current ?: return this
    if(!studio.editing)return this
    return pointerInput(studio) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
            studio.gestureOwner=null
        }
    }
}

@Composable internal fun <T> StudioCarousel(
    slot:String, rows:List<T>, keyOf:(T)->String, title:(T)->String,
    padding:PaddingValues=PaddingValues(0.dp), gap:Int=12,
    content:@Composable (T)->Unit
) {
    val section=LocalStudioSection.current
    if(!CardOrder.category(section,slot)) {
        LazyRow(Modifier.studioContentOnly(),contentPadding=padding,horizontalArrangement=Arrangement.spacedBy(gap.dp)) {
            items(rows.size) { i -> content(rows[i]) }
        }
        return
    }
    val studio=rememberStudio()
    val area="cards."+section+"."+slot
    val raw=rows.map(keyOf)
    val ids=remember(raw){CardOrder.ids(raw)}
    val byId=ids.zip(rows).toMap()
    val order=studio.ordered(area,ids)
    val visible=if(studio.editing)order else order.filterNot{studio.hidden(area,it)}
    if(visible.isEmpty())return
    val scroll=rememberLazyListState()
    val custom=studio.values["order:"+area]
    // A stable anchor on the previous first card would obscure a newly moved first item.
    var previousFirst by remember(area){mutableStateOf(visible.first())}
    LaunchedEffect(custom,area,visible.first()) {
        val old=previousFirst
        previousFirst=visible.first()
        if(!scroll.isScrollInProgress && scroll.firstVisibleItemScrollOffset<=1 &&
            ((studio.editing && scroll.firstVisibleItemIndex<=1) ||
             (old!=visible.first() && scroll.firstVisibleItemIndex==visible.indexOf(old))))
        {
            // A key update is resolved during measurement, after composition.
            withFrameNanos { }
            if (!scroll.isScrollInProgress && scroll.firstVisibleItemScrollOffset<=1 &&
                (scroll.firstVisibleItemIndex<=1 || scroll.firstVisibleItemIndex==visible.indexOf(old)))
                scroll.scrollToItem(0)
        }
    }
    val port=remember(scroll){StudioViewport(scroll)}
    CompositionLocalProvider(LocalViewport provides port){
    LazyRow(Modifier.onGloballyPositioned{port.coords=it},state=scroll,contentPadding=padding,horizontalArrangement=Arrangement.spacedBy(gap.dp)) {
        items(visible,key={it}) { id ->
            val card=byId.getValue(id)
            if(!studio.editing)content(card)
            else {
                val off=studio.hidden(area,id)
                val target=StudioTarget(area,id,title(card),order,horizontal=true)
                Box(Modifier.directStudioDrag(studio,target)) {
                    Box(Modifier.alpha(if(off).36f else 1f)){ content(card) }
                    DragHint(off,target.title,Modifier.align(Alignment.TopEnd).padding(6.dp))
                }
            }
        }
    }
}
}

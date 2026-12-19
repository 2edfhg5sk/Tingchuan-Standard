// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

internal class StudioViewport(val scroll: ScrollableState) {
    var coords:LayoutCoordinates?=null
    var top=0f
    var bottom=0f
}
internal val LocalViewport=compositionLocalOf<StudioViewport?>{null}

@Composable
internal fun StudioColumn(
    modifier:Modifier, state:LazyListState=rememberLazyListState(),
    contentPadding:PaddingValues, verticalArrangement:Arrangement.Vertical=Arrangement.Top,
    overscrollEffect:OverscrollEffect?=rememberOverscrollEffect(),
    content:LazyListScope.()->Unit
) {
    val port=remember(state){ StudioViewport(state) }
    val density=androidx.compose.ui.platform.LocalDensity.current
    SideEffect {
        port.top=with(density){contentPadding.calculateTopPadding().toPx()}
        port.bottom=with(density){contentPadding.calculateBottomPadding().toPx()}
    }
    CompositionLocalProvider(LocalViewport provides port){
        LazyColumn(modifier.onGloballyPositioned{port.coords=it},state=state,
            contentPadding=contentPadding,verticalArrangement=verticalArrangement,
            overscrollEffect=overscrollEffect,content=content)
    }
}

private class Slot(val area:String,val id:String,val port:StudioViewport?){
    var coords:LayoutCoordinates?=null
    fun rect()=coords?.takeIf{it.isAttached}?.boundsInWindow(clipBounds=false)
}

internal class StudioDragBoard {
    private val slots=mutableSetOf<Slot>()
    private var layer by mutableStateOf<androidx.compose.ui.graphics.layer.GraphicsLayer?>(null)
    private var active by mutableStateOf<Slot?>(null)
    private var origin=Offset.Zero
    private var pointer by mutableStateOf(Offset.Zero)
    private var marker by mutableStateOf<Rect?>(null)
    private var horizontal=false
    private var grab=Offset.Zero
    private var destination:String?=null

    @Composable fun overlay(modifier:Modifier):Modifier {
        val color=MiuixTheme.colorScheme.primary
        val surface=MiuixTheme.colorScheme.surface
        return modifier.onGloballyPositioned{origin=it.positionInWindow()}.drawWithContent{
            drawContent()
            val image=layer ?: return@drawWithContent
            val offset=pointer-grab-origin
            clipRect {
                translate(offset.x,offset.y){
                    val bounds=Size(image.size.width.toFloat(),image.size.height.toFloat())
                    drawRoundRect(surface.copy(alpha=.86f),size=bounds,cornerRadius=CornerRadius(15.dp.toPx()))
                    drawLayer(image)
                    drawRoundRect(color,size=bounds,cornerRadius=CornerRadius(15.dp.toPx()),style=Stroke(2.dp.toPx()))
                }
                marker?.let { drawLine(color,it.topLeft-origin,it.bottomRight-origin,4.dp.toPx()) }
            }
        }
    }

    private fun locate(source:Slot,t:StudioTarget) {
        val from=t.ids.indexOf(source.id)
        val pos=if(horizontal)pointer.x else pointer.y
        val candidates=slots.mapNotNull { slot ->
            if(slot.area!=source.area || slot.port!==source.port || slot.id !in t.ids)return@mapNotNull null
            val r=slot.rect() ?: return@mapNotNull null
            if(r.isEmpty)return@mapNotNull null
            val start=if(horizontal)r.left else r.top
            val end=if(horizontal)r.right else r.bottom
            Triple(slot,r,abs(pos-pos.coerceIn(start,end)))
        }
        val pick=candidates.minByOrNull{it.third}
        destination=pick?.first?.id
        marker=pick?.let { (slot,r,_) ->
            if(slot.id==source.id)return@let null
            val after=t.ids.indexOf(slot.id)>from
            if(horizontal){
                val x=if(after)r.right else r.left
                Rect(x,r.top,x,r.bottom)
            }else{
                val y=if(after)r.bottom else r.top
                Rect(r.left,y,r.right,y)
            }
        }
    }

    @Composable fun bind(modifier:Modifier,studio:LayoutStudio,t:StudioTarget):Modifier{
        val port=LocalViewport.current
        val slot=remember(t.area,t.id,port){Slot(t.area,t.id,port)}
        val current by rememberUpdatedState(t)
        val pin=LocalPinnableContainer.current
        val scope=rememberCoroutineScope()
        val image=rememberGraphicsLayer()
        DisposableEffect(slot){
            slots.add(slot)
            onDispose{slots.remove(slot);slot.coords=null}
        }
        return modifier.onGloballyPositioned{slot.coords=it}.drawWithContent{
            image.record{this@drawWithContent.drawContent()}
            if(active!==slot)drawLayer(image)
        }.pointerInput(slot,pin){
            val threshold=10.dp.toPx()
            val edge=56.dp.toPx()
            val speed=560.dp.toPx()
            awaitEachGesture {
                val down=awaitFirstDown(false,PointerEventPass.Initial)
                studio.gestureOwner=slot
                val initial=slot.rect()?.topLeft ?: return@awaitEachGesture
                val start=initial+down.position
                var held=false
                var pinned:PinnableContainer.PinnedHandle?=null
                var ticker:kotlinx.coroutines.Job?=null
                try {
                    while(true){
                        val change=awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                        if(studio.gestureOwner!==slot || !studio.editing || change.id!=down.id || change.isConsumed)break
                        val finger=slot.coords?.takeIf{it.isAttached}?.localToWindow(change.position) ?: break
                        val shift=finger-start
                        if(!held){
                            if(change.uptimeMillis-down.uptimeMillis<viewConfiguration.longPressTimeoutMillis){
                                if(!change.pressed || shift.getDistance()>viewConfiguration.touchSlop)break
                                continue
                            }
                            held=true
                        }
                        change.consume()
                        val axis=if(t.horizontal)shift.x else shift.y
                        if(active!==slot && abs(axis)>=threshold){
                            pinned=pin?.pin()
                            active=slot
                            horizontal=t.horizontal
                            grab=down.position
                            layer=image
                            if(port!=null)ticker=scope.launch {
                                var last=withFrameNanos{it}
                                while(active===slot && studio.gestureOwner===slot){
                                    val now=withFrameNanos{it}
                                    if(active!==slot)break
                                    val r=port.coords?.takeIf{it.isAttached}?.boundsInWindow() ?: break
                                    val lo=if(horizontal)r.left else r.top+port.top.coerceAtMost(r.height*.32f)
                                    val hi=if(horizontal)r.right else r.bottom-port.bottom.coerceAtMost(r.height*.32f)
                                    val pos=if(horizontal)pointer.x else pointer.y
                                    val band=minOf(edge,(hi-lo)*.25f).coerceAtLeast(1f)
                                    val amount=((pos-(hi-band))/band).coerceIn(0f,1f)-
                                        ((lo+band-pos)/band).coerceIn(0f,1f)
                                    val seconds=((now-last)/1e9f).coerceIn(0f,.05f)
                                    last=now
                                    if(amount!=0f)port.scroll.scrollBy(amount*speed*seconds)
                                    if(active===slot)locate(slot,current)
                                }
                            }
                        }
                        if(active===slot){
                            pointer=if(horizontal)Offset(finger.x,start.y) else Offset(start.x,finger.y)
                            locate(slot,current)
                        }
                        if(!change.pressed){
                            if(active===slot){
                                val order=current.ids
                                val to=destination?.let { order.indexOf(it) } ?: -1
                                val from=order.indexOf(slot.id)
                                if(to>=0 && from>=0 && to!=from)studio.move(current,to-from)
                            }else if(shift.getDistance()<threshold)studio.target=current
                            break
                        }
                    }
                }finally{
                    ticker?.cancel()
                    if(active===slot){layer=null;marker=null;active=null;destination=null}
                    pinned?.release()
                    if(studio.gestureOwner===slot)studio.gestureOwner=null
                }
            }
        }
    }
}

internal val LocalDragBoard=staticCompositionLocalOf<StudioDragBoard?>{null}
@Composable internal fun Modifier.directStudioDrag(studio:LayoutStudio,t:StudioTarget):Modifier =
    LocalDragBoard.current?.bind(this,studio,t) ?: this


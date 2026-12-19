// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.AuraLayoutInfo
import btm.m.auraplayer.ui.LocalAuraLayout
import kotlinx.coroutines.*

internal val LocalCastFrame = compositionLocalOf<FrameTicket?> { null }

@Composable
internal fun ProjectedPlayer(songKey:String, foreground:Boolean, content:@Composable (FrameTicket)->Unit) {
    val ticket=PlayerFrames.requested.value ?: return
    if (!foreground || ticket.key!=songKey) {
        SideEffect { ticket.result.complete(null) }
        return
    }
    LaunchedEffect(ticket) {
        if(!ticket.movie) {
            delay(3200)
            if(PlayerFrames.requested.value===ticket) PlayerFrames.requested.value=null
        }
    }
    val target=ticket.size
    val dp=target.density
    val width=target.width/dp
    val height=target.height/dp
    val density=Density(dp,LocalDensity.current.fontScale)
    val layer=rememberGraphicsLayer()
    val layout=remember(target) { AuraLayoutInfo(width,height) }
    // Only record this subtree. A clipped host keeps the second control tree out of hit testing.
    Box(Modifier.size(1.dp).clipToBounds().clearAndSetSemantics {}) {
        CompositionLocalProvider(LocalCastFrame provides ticket, LocalDensity provides density, LocalAuraLayout provides layout) {
            Box(Modifier.requiredSize(width.dp,height.dp).drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                ticket.drawn.complete(Unit)
            }) {
                content(ticket)
            }
        }
    }
    LaunchedEffect(ticket) {
        try {
            ticket.drawn.await()
            if (ticket.result.isCompleted) return@LaunchedEffect
            // Allow the album loader and the layout to settle on the single scene request.
            if(ticket.clean) {
                delay(250)
                withFrameNanos { }
            }
            val image=layer.toImageBitmap().asAndroidBitmap()
            val snapshot=withContext(Dispatchers.Default) {
                image.copy(Bitmap.Config.ARGB_8888,false)
            }
            if(!ticket.result.complete(snapshot)) snapshot?.recycle()
        } catch(e:CancellationException) { throw e }
          catch(_:Exception) { ticket.result.complete(null) }
    }
}

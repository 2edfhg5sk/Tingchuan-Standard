// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp

private val inks = listOf(
    listOf(Color(0xFF5746AC), Color(0xFF17758F)),
    listOf(Color(0xFFA93665), Color(0xFF703E8F)),
    listOf(Color(0xFF116C71), Color(0xFF334987)),
    listOf(Color(0xFFBB513C), Color(0xFF713954))
)
@Composable internal fun RecordSleeve(seed:String, modifier:Modifier, symbol:Boolean=false) {
    val ink = inks[seed.hashCode() and 3]
    Canvas(modifier) {
        val unit = size.minDimension
        drawRect(Brush.linearGradient(ink))
        drawCircle(Color.White.copy(alpha=.12f),unit*.72f,Offset(0f,0f))
        drawCircle(Color.White.copy(alpha=.10f),unit*.7f,Offset(size.width,size.height))
        drawCircle(Color.Black.copy(alpha=.25f),unit*.39f)
        for(i in 0..3) drawCircle(Color.White.copy(alpha=.18f),unit*(.26f+.036f*i),style=Stroke(unit*.008f))
        if(!symbol){
            drawCircle(Color.White.copy(alpha=.9f),unit*.16f)
            drawCircle(ink.first(),unit*.041f)
        }
    }
}

@Composable internal fun ModeArtwork(mode:String, art:String) {
    val box = Modifier.padding(end=12.dp).size(46.dp).clip(RoundedCornerShape(14.dp))
    if (art.isNotBlank()) Artwork(art,box,cornerRadius=14.dp)
    else RecordSleeve(mode,box)
}

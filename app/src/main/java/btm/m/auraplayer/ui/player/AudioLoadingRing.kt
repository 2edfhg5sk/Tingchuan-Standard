package btm.m.auraplayer.ui.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp

/** Read the animation in the draw phase so loading never recomposes the player. */
@Composable
internal fun AudioLoadingRing(tint: Color, diameter: Dp) {
    val angle = rememberInfiniteTransition(label = "audioBuffer").animateFloat(
        initialValue = -90f, targetValue = 270f,
        animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing)), label = "audioAngle"
    )
    Canvas(Modifier.size(diameter * .78f)) {
        val width = size.minDimension * .095f
        val inset = Offset(width / 2, width / 2)
        val bounds = Size(size.width - width, size.height - width)
        val stroke = Stroke(width, cap = StrokeCap.Round)
        drawCircle(tint, bounds.minDimension / 2, alpha = .18f, style = stroke)
        drawArc(tint, angle.value, 265f, false, inset, bounds, style = stroke)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal val PlatformSwitchIcon: ImageVector by lazy {
    ImageVector.Builder("PlatformSwitch", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(4f, 6.5f); horizontalLineTo(17.6f); lineTo(15.3f, 4.2f)
            curveTo(14.4f, 3.3f, 15.8f, 1.9f, 16.7f, 2.8f)
            lineTo(20.7f, 6.8f); curveTo(21.3f, 7.4f, 21f, 8.5f, 20f, 8.5f)
            horizontalLineTo(4f); curveTo(2.6f, 8.5f, 2.6f, 6.5f, 4f, 6.5f); close()
            moveTo(20f, 17.5f); horizontalLineTo(6.4f); lineTo(8.7f, 19.8f)
            curveTo(9.6f, 20.7f, 8.2f, 22.1f, 7.3f, 21.2f)
            lineTo(3.3f, 17.2f); curveTo(2.7f, 16.6f, 3f, 15.5f, 4f, 15.5f)
            horizontalLineTo(20f); curveTo(21.4f, 15.5f, 21.4f, 17.5f, 20f, 17.5f); close()
        }
    }.build()
}

internal fun platformCellDp(labels: List<String>, fontScale: Float): Float {
    val units = labels.maxOfOrNull { label -> label.sumOf { if (it.code > 127) 2 else 1 } } ?: 0
    return (units * 8.5f * fontScale + 20f).coerceIn(76f, 240f * fontScale.coerceAtLeast(1f))
}

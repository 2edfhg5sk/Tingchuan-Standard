// SPDX-License-Identifier: GPL-3.0-or-later
// Width/orientation breakpoints and column counts follow Retro Music's resource qualifiers.
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import btm.m.auraplayer.data.DeviceProfile
import top.yukonga.miuix.kmp.theme.defaultTextStyles

internal data class AuraLayoutInfo(
    val width: Float = 360f,
    val height: Float = 800f,
    val smallestScreenWidthDp: Int = 0,
    val deviceLooksLikeTablet: Boolean = false,
) {
    val tablet get() = width >= 600f && (height >= 600f || smallestScreenWidthDp >= 600 || deviceLooksLikeTablet)
    val landscape get() = width > height
    val gridColumns get() = minOf(if (tablet && landscape) 6 else if (tablet || landscape) 4 else 2,
        ((width - 2 * pageMargin.value) / 132f).toInt().coerceAtLeast(2))
    val listColumns get() = minOf(if (tablet && landscape) 3 else if (tablet || landscape) 2 else 1,
        ((width - 2 * pageMargin.value) / 264f).toInt().coerceAtLeast(1))
    val pageMargin get() = if (tablet) ((width - 544f) / 6f).coerceIn(20f, 64f).dp else 16.dp
    val homeTileWidth get() = ((width - pageMargin.value * 2 - 24) / (gridColumns.coerceAtMost(4) + .3f)).coerceIn(112f, 156f).dp
}

internal fun compactPanelHeight(height: Dp, top: Dp, bottom: Dp, hasHeader: Boolean): Dp =
    (height - top - bottom - (if (hasHeader) 88.dp else 132.dp)).coerceIn(96.dp, 720.dp)

internal val LocalAuraLayout = staticCompositionLocalOf { AuraLayoutInfo() }
internal val CompactPreferencePadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

@Composable
internal fun AuraAdaptiveLayout(content: @Composable () -> Unit) {
    val smallestScreenWidthDp = LocalConfiguration.current.smallestScreenWidthDp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = remember(maxWidth, maxHeight, smallestScreenWidthDp) {
            AuraLayoutInfo(maxWidth.value, maxHeight.value, smallestScreenWidthDp, DeviceProfile.looksLikeTablet)
        }
        CompositionLocalProvider(LocalAuraLayout provides layout, content = content)
    }
}

// Native sp retains the system font scale, including nonlinear accessibility scaling.
internal fun auraTextStyles(family: androidx.compose.ui.text.font.FontFamily? = null) = defaultTextStyles(
    main = TextStyle(fontFamily = family, fontSize = 15.sp), paragraph = TextStyle(fontFamily = family, fontSize = 15.sp, lineHeight = 21.sp),
    body1 = TextStyle(fontFamily = family, fontSize = 15.sp), body2 = TextStyle(fontFamily = family, fontSize = 13.sp),
    button = TextStyle(fontFamily = family, fontSize = 15.sp), headline1 = TextStyle(fontFamily = family, fontSize = 15.sp), headline2 = TextStyle(fontFamily = family, fontSize = 14.sp),
    title1 = TextStyle(fontFamily = family, fontSize = 28.sp), title2 = TextStyle(fontFamily = family, fontSize = 22.sp),
    title3 = TextStyle(fontFamily = family, fontSize = 18.sp), title4 = TextStyle(fontFamily = family, fontSize = 16.sp),
    footnote1 = TextStyle(fontFamily = family, fontSize = 12.sp), footnote2 = TextStyle(fontFamily = family, fontSize = 10.sp),
)

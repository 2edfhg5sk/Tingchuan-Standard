// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import btm.m.auraplayer.R
import btm.m.auraplayer.data.Appearance
import btm.m.auraplayer.data.IntroTiming
import btm.m.auraplayer.data.LauncherIconMode
import btm.m.auraplayer.data.linkedIcon

/** The same Android vectors feed the launcher, SplashScreen, animation contours and picker. */
internal class OpeningMark(
    private val day: Int, private val night: Int,
    private val automatic: Int, private val lightTheme: Int, private val darkTheme: Int,
    val tips: FloatArray, private vararg val ramps: IntArray,
) {
    fun vector(dark: Boolean) = if (dark) night else day
    fun ramp(dark: Boolean, index: Int) = ramps[if (dark) index + 3 else index]
    fun theme(dark: Boolean?) = when (dark) { true -> darkTheme; false -> lightTheme; null -> automatic }
}

internal object OpeningMarks {
    private val flow = OpeningMark(
        R.drawable.scene_flow, R.drawable.scene_flow_dark,
        R.style.Theme_Aura_Launch_Flow, R.style.Theme_Aura_Launch_Flow_Light, R.style.Theme_Aura_Launch_Flow_Dark,
        floatArrayOf(172f, 113f, 82f, 348f, 413f, 168f, 251f, 348f, 408f, 212f, 309f, 414f),
        intArrayOf(0x43EAFD, 0x009DFA, 0x1944CE),
        intArrayOf(0x77D8FF, 0x2166FF, 0x3327C2),
        intArrayOf(0x9689FF, 0x6E36F7, 0x3723C5),
        intArrayOf(0xBCFFFF, 0x30CFFF, 0x3676FF),
        intArrayOf(0xE5FFFF, 0x77C9FF, 0x525DFF),
        intArrayOf(0xE6CBFF, 0xAA8AFF, 0x5854FC),
    )
    private val echo = OpeningMark(
        R.drawable.scene_echo, R.drawable.scene_echo_dark,
        R.style.Theme_Aura_Launch_Echo, R.style.Theme_Aura_Launch_Echo_Light, R.style.Theme_Aura_Launch_Echo_Dark,
        floatArrayOf(174f, 111f, 118f, 325f, 386f, 159f, 246f, 345f, 391f, 210f, 333f, 392f),
        intArrayOf(0xADBFE1, 0x48507D, 0x151432),
        intArrayOf(0x545E93, 0x292852, 0x0C102D),
        intArrayOf(0x9184D7, 0x564FAB, 0x16163D),
        intArrayOf(0xD9E8FF, 0x95AEFF, 0x5882DC),
        intArrayOf(0xFBF6FF, 0xABB3FE, 0x55438C),
        intArrayOf(0xB9A5FF, 0x888CF6, 0x504F9B),
    )
    private val haze = OpeningMark(
        R.drawable.scene_haze, R.drawable.scene_haze_dark,
        R.style.Theme_Aura_Launch_Haze, R.style.Theme_Aura_Launch_Haze_Light, R.style.Theme_Aura_Launch_Haze_Dark,
        floatArrayOf(163f, 122f, 110f, 353f, 408f, 166f, 234f, 351f, 396f, 218f, 319f, 408f),
        intArrayOf(0x89E5EA, 0x39ADCA, 0x10739F),
        intArrayOf(0x87E5FF, 0x3B99D7, 0x3957B3),
        intArrayOf(0x6BD5E2, 0x2F9CC6, 0x3A5FB6),
        intArrayOf(0xCCFFF6, 0x8EE1EB, 0x48BFED),
        intArrayOf(0xFDFEFF, 0x9FDCFF, 0x5A90FF),
        intArrayOf(0xB6F4FF, 0x62BFF2, 0x6687D9),
    )
    private val ink = OpeningMark(
        R.drawable.scene_ink, R.drawable.scene_ink_dark,
        R.style.Theme_Aura_Launch_Ink, R.style.Theme_Aura_Launch_Ink_Light, R.style.Theme_Aura_Launch_Ink_Dark,
        floatArrayOf(182f, 125f, 75f, 371f, 413f, 170f, 233f, 374f, 399f, 207f, 318f, 416f),
        intArrayOf(0x678B80, 0x214E51, 0x0D2225),
        intArrayOf(0x4E6E68, 0x203F43, 0x0F2529),
        intArrayOf(0x55877E, 0x15454C, 0x102524),
        intArrayOf(0xF1F1D8, 0x9DCFC4, 0x569C98),
        intArrayOf(0xF4EFE0, 0xC4DED0, 0x76A8A9),
        intArrayOf(0xD5E9D6, 0x90BEB4, 0x61A39D),
    )
    fun get(style: Int) = when (style) {
        1 -> echo
        2 -> haze
        IntroTiming.INK -> ink
        else -> flow
    }
}

internal fun Appearance.openingTone(): Boolean? {
    val mode = if (linkedIcon == null) LauncherIconMode.APP else launcherIconMode
    return when (mode) {
        LauncherIconMode.LIGHT -> false
        LauncherIconMode.DARK -> true
        LauncherIconMode.SYSTEM -> null
        LauncherIconMode.APP -> when (theme) { "light" -> false; "dark" -> true; else -> null }
    }
}

@Composable
internal fun InstallNextOpening(settings: Appearance) {
    val activity = androidx.activity.compose.LocalActivity.current ?: return
    // Android remembers the resource name and uses it before the next application process exists.
    val theme = if (settings.introEnabled) OpeningMarks.get(settings.introStyle).theme(settings.openingTone()) else 0
    LaunchedEffect(activity, theme) {
        runCatching { activity.splashScreen.setSplashScreenTheme(theme) }
            .onFailure { android.util.Log.w("TingchuanIntro", "System launch theme unavailable", it) }
    }
}

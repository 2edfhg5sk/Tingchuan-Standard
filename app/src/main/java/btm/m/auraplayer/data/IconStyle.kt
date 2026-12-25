package btm.m.auraplayer.data

import btm.m.auraplayer.R

enum class IconStyle(val label: String, val light: Int, val dark: Int) {
    Classic("经典", R.mipmap.ic_launcher, R.mipmap.ic_launcher_dark),
    Night("极夜", R.mipmap.tc_night, R.mipmap.tc_night_dark),
    Pearl("月白", R.mipmap.tc_pearl, R.mipmap.tc_pearl_dark),
    Aurora("流光", R.mipmap.tc_aurora, R.mipmap.tc_aurora_dark),
    Glass("琉璃", R.mipmap.tc_glass, R.mipmap.tc_glass_dark),
    Jade("山海", R.mipmap.tc_jade, R.mipmap.tc_jade_dark),
    Dusk("落霞", R.mipmap.tc_dusk, R.mipmap.tc_dusk_dark),
    Star("星河", R.mipmap.tc_star, R.mipmap.tc_star_dark),
    Vinyl("黑胶", R.mipmap.tc_vinyl, R.mipmap.tc_vinyl_dark),
    Steel("银翼", R.mipmap.tc_steel, R.mipmap.tc_steel_dark),
    Bloom("樱雪", R.mipmap.tc_bloom, R.mipmap.tc_bloom_dark),
    Mono("极简", R.mipmap.tc_mono, R.mipmap.tc_mono_dark),
    Flow("流光·川", R.mipmap.tc_scene_flow, R.mipmap.tc_scene_flow_dark),
    Echo("回声", R.mipmap.tc_scene_echo, R.mipmap.tc_scene_echo_dark),
    Haze("晨雾", R.mipmap.tc_scene_haze, R.mipmap.tc_scene_haze_dark),
    Ink("水墨", R.mipmap.tc_scene_ink, R.mipmap.tc_scene_ink_dark);

    fun alias(night: Boolean) = "Launcher" + (if (this == Classic) "" else name) + (if (night) "Dark" else "Light")
    companion object {
        fun read(raw: String?) = entries.firstOrNull { it.name == raw } ?: Classic
        fun opening(style: Int) = when (style) {
            0 -> Flow
            1 -> Echo
            2 -> Haze
            IntroTiming.INK -> Ink
            else -> null
        }
    }
}

/** Manual choice stays intact while an opening temporarily owns the visible launcher entry. */
internal val Appearance.linkedIcon: IconStyle?
    get() = if (introEnabled && introMatchIcon) IconStyle.opening(introStyle) else null

internal val Appearance.visibleIcon: IconStyle get() = linkedIcon ?: iconStyle

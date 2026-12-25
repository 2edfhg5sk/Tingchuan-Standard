// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlin.math.roundToInt

/** IDs are persisted. Never reassign the original import slot when adding another preset. */
internal object IntroTiming {
    const val CUSTOM = 3
    const val INK = 4
    const val COUNT = 5
    val builtins = listOf(0 to "流光", 1 to "回声", 2 to "晨雾", INK to "水墨山川")
    fun choices(hasFile: Boolean) = if (hasFile) builtins + (CUSTOM to "我的动画") else builtins
    const val MIN_MS = 500
    const val MAX_MS = 30_000
    const val NATIVE_MS = 2_280
    const val IMPORT_MS = 5_000

    fun defaultMs(style: Int) = when (style) {
        CUSTOM -> IMPORT_MS
        INK -> 3_200
        else -> NATIVE_MS
    }
    fun defaults() = List(COUNT, ::defaultMs)
    fun key(style: Int) = "introDurationMs.$style"
    fun read(style: Int, value: Int?) = value?.takeIf { it in MIN_MS..MAX_MS } ?: defaultMs(style)
    fun fromSeconds(seconds: Float) =
        (seconds.coerceIn(MIN_MS / 1000f, MAX_MS / 1000f) * 100f).roundToInt() * 10
    fun display(ms: Int): String = java.lang.String.format(java.util.Locale.ROOT, "%.2f", ms / 1000f)
        .trimEnd('0').trimEnd('.') + " 秒"
}

internal fun Appearance.introTime(style: Int) = IntroTiming.read(style, introDurationsMs.getOrNull(style))

internal fun Appearance.withIntroTime(style: Int, ms: Int): Appearance {
    if (style !in 0 until IntroTiming.COUNT) return this
    return copy(introDurationsMs = List(IntroTiming.COUNT) { index ->
        if (style == index) IntroTiming.read(index, ms) else introTime(index)
    })
}

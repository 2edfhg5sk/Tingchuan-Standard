// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

internal fun showIntro(seen: Boolean, enabled: Boolean, restored: Boolean) =
    !restored && (!seen || enabled)

internal fun shouldStartIntro(
    seen: Boolean, enabled: Boolean, restored: Boolean, launcher: Boolean, motionEnabled: Boolean,
) = launcher && motionEnabled && showIntro(seen, enabled, restored)

/** Normalized time is a clock, not the easing of any visible element. */
internal object IntroMotion {

    // The value and slope match the held poses at both ends, including interrupted playback.
    fun smooth(t: Float, from: Float, to: Float): Float {
        val x = ((t - from) / (to - from)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    fun settle(t: Float, from: Float, to: Float): Float {
        val x = ((t - from) / (to - from)).coerceIn(0f, 1f)
        // A short acceleration with a long, quiet landing.
        val u = 1f - x
        return (1f - u * u * u * u * (1f + 4f * x)).coerceIn(0f, 1f)
    }

    fun mark(t: Float) = 1f - smooth(t, .07f, .127f)
    fun unfold(t: Float, index: Int = 0) = smooth(t, .121f + .013f * index, .387f + .017f * index)
    fun returnStroke(t: Float, index: Int) = smooth(t, .567f + .015f * index, .904f + .013f * index)
    fun material(t: Float) = smooth(t, .065f, .114f) * (1f - smooth(t, .872f, .993f))
    fun title(t: Float) = smooth(t, .241f, .399f)
    fun welcomeHero(t: Float) = title(t) * (1f - smooth(t, .55f, .672f))
    fun welcomeLabel(t: Float) = smooth(t, .847f, .962f)
    fun clock(elapsedNanos: Long, durationMs: Int) =
        (elapsedNanos.toDouble() / (durationMs.coerceAtLeast(1) * 1_000_000.0)).coerceIn(0.0,1.0).toFloat()
    fun caption(t: Float) = smooth(t, .318f, .451f) * (1f - smooth(t, .495f, .61f))
    fun travel(t: Float) = settle(t, .545f, .967f)
    fun ascend(t: Float) = settle(t, .504f, .87f)
    fun reveal(t: Float) = smooth(t, .68f, .952f)
    fun rise(t: Float) = settle(t, .675f, .98f)
    fun undocked(t: Float) = 1f - smooth(t, .61f, .806f)
    fun fold(t: Float) = smooth(t, .572f, .91f)
    fun details(t: Float) = smooth(t, .222f, .411f) * (1f - smooth(t, .558f, .719f))
    fun disc(t: Float) = smooth(t, .282f, .388f) * (1f - smooth(t, .55f, .666f))
    fun curl(t: Float) = smooth(t, .169f, .395f) * (1f - smooth(t, .555f, .75f))
    fun customOpacity(t: Float, ms: Int): Float {
        val fade = minOf(320f / ms, .28f)
        return 1f - smooth(t, 1f - fade, 1f)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import kotlin.math.roundToInt

enum class HyperIslandLeftIconMode {
    APP_ICON,
    SONG_COVER,
}

enum class HyperIslandSummaryLayout {
    ICON_LEFT_LYRIC_RIGHT,
    LYRIC_LEFT_RING_RIGHT,
    TITLE_LEFT_LYRIC_RIGHT,
}

enum class HyperIslandExpandedStyle {
    PROGRESS_CARD,
    MEDIA_ACTIONS,
    COMPACT_TEXT,
    PLAYBACK_CONTROLS,
}

enum class HyperIslandColorMode {
    FOLLOW_COVER,
    FOLLOW_THEME,
    CLASSIC_WHITE,
    CUSTOM,
}

enum class HyperIslandBypassMode {
    DISABLED,
    STANDARD,
    AGGRESSIVE,
    CUSTOM,
}

enum class HyperIslandLyricsProvider {
    AURA_PLAYER,
    HYPERLYRICS_ENHANCED,
    LIVE_UPDATE,
}

internal const val HYPER_ISLAND_MAX_CHARS_MIN = 6
internal const val HYPER_ISLAND_MAX_CHARS_MAX = 24
internal const val HYPER_ISLAND_MAX_CHARS_DEFAULT = 12

internal const val HYPER_ISLAND_UPDATE_INTERVAL_MIN_MS = 300
internal const val HYPER_ISLAND_UPDATE_INTERVAL_MAX_MS = 2000
internal const val HYPER_ISLAND_UPDATE_INTERVAL_DEFAULT_MS = 500

internal const val HYPER_ISLAND_BYPASS_DURATION_MIN_MS = 100
internal const val HYPER_ISLAND_BYPASS_DURATION_MAX_MS = 500
internal const val HYPER_ISLAND_BYPASS_DURATION_DEFAULT_MS = 150
internal const val HYPER_ISLAND_BYPASS_STANDARD_MS = 100L
internal const val HYPER_ISLAND_BYPASS_AGGRESSIVE_MS = 500L

internal const val HYPER_ISLAND_DEFAULT_CUSTOM_COLOR = 0xFF3482FF.toInt()

/** Independent output. The old HyperLyrics Enhanced switch still works on HyperOS. */
data class LyriconOptions(
    val enabled: Boolean = false,
    val syllables: Boolean = true,
    val translation: Boolean = true,
    val roma: Boolean = true,
    val duet: Boolean = true,
    val offsetMs: Int = 0,
) {
    fun safe() = copy(offsetMs = offsetMs.coerceIn(-2000, 2000))

    internal fun position(ms: Long, duration: Long): Long =
        (ms.coerceIn(0L, Long.MAX_VALUE - 2000L) + offsetMs.coerceIn(-2000, 2000))
            .coerceIn(0L, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
}

private val noLyricon = LyriconOptions()

data class HyperIslandLyricsConfig(
    val enabled: Boolean = false,
    val provider: HyperIslandLyricsProvider = HyperIslandLyricsProvider.AURA_PLAYER,
    val leftIconMode: HyperIslandLeftIconMode = HyperIslandLeftIconMode.SONG_COVER,
    val summaryLayout: HyperIslandSummaryLayout = HyperIslandSummaryLayout.ICON_LEFT_LYRIC_RIGHT,
    val expandedStyle: HyperIslandExpandedStyle = HyperIslandExpandedStyle.PROGRESS_CARD,
    val smallIslandProgressRing: Boolean = true,
    val colorMode: HyperIslandColorMode = HyperIslandColorMode.FOLLOW_COVER,
    val customColor: Int = HYPER_ISLAND_DEFAULT_CUSTOM_COLOR,
    val highlightSummaryText: Boolean = false,
    val maxSummaryChars: Int = HYPER_ISLAND_MAX_CHARS_DEFAULT,
    val showTranslation: Boolean = true,
    val preferTranslationInSummary: Boolean = false,
    val firstFloat: Boolean = false,
    val outerGlow: Boolean = false,
    val hideInApp: Boolean = false,
    val hideWhenPaused: Boolean = true,
    val fallbackToTrackInfo: Boolean = true,
    val minUpdateIntervalMs: Int = HYPER_ISLAND_UPDATE_INTERVAL_DEFAULT_MS,
    val shizukuBypassMode: HyperIslandBypassMode = HyperIslandBypassMode.DISABLED,
    val shizukuBypassDurationMs: Int = HYPER_ISLAND_BYPASS_DURATION_DEFAULT_MS,
    val shizukuBypassInitialOnly: Boolean = false,
    val lyricon: LyriconOptions = LyriconOptions(),
) {
    internal val effectiveProvider: HyperIslandLyricsProvider
        get() = if (DeviceProfile.isHyperOs) provider else HyperIslandLyricsProvider.LIVE_UPDATE

    internal fun lyriconOutput(mode: HyperIslandLyricsProvider = effectiveProvider): LyriconOptions? = when {
        lyricon.enabled -> lyricon
        enabled && mode == HyperIslandLyricsProvider.HYPERLYRICS_ENHANCED ->
            lyricon.copy(enabled = true, translation = showTranslation)
        else -> null
    }

    internal fun wantsNotification(mode: HyperIslandLyricsProvider = effectiveProvider): Boolean =
        enabled && mode != HyperIslandLyricsProvider.HYPERLYRICS_ENHANCED

    // External lyric preferences are not part of the system card's identity.
    internal fun notificationConfig() = if (lyricon == noLyricon) this else copy(lyricon = noLyricon)

    fun normalized(): HyperIslandLyricsConfig = copy(
        lyricon = lyricon.safe(),
        customColor = customColor or 0xFF000000.toInt(),
        maxSummaryChars = maxSummaryChars.coerceIn(HYPER_ISLAND_MAX_CHARS_MIN, HYPER_ISLAND_MAX_CHARS_MAX),
        minUpdateIntervalMs = snapStep(
            minUpdateIntervalMs,
            100,
            HYPER_ISLAND_UPDATE_INTERVAL_MIN_MS,
            HYPER_ISLAND_UPDATE_INTERVAL_MAX_MS,
        ),
        shizukuBypassDurationMs = snapStep(
            shizukuBypassDurationMs,
            50,
            HYPER_ISLAND_BYPASS_DURATION_MIN_MS,
            HYPER_ISLAND_BYPASS_DURATION_MAX_MS,
        ),
    )

    fun effectiveBypassDurationMs(): Long? = when (shizukuBypassMode) {
        HyperIslandBypassMode.DISABLED -> null
        HyperIslandBypassMode.STANDARD -> HYPER_ISLAND_BYPASS_STANDARD_MS
        HyperIslandBypassMode.AGGRESSIVE -> HYPER_ISLAND_BYPASS_AGGRESSIVE_MS
        HyperIslandBypassMode.CUSTOM -> shizukuBypassDurationMs.toLong()
            .coerceIn(HYPER_ISLAND_BYPASS_DURATION_MIN_MS.toLong(), HYPER_ISLAND_BYPASS_DURATION_MAX_MS.toLong())
    }

    private fun snapStep(value: Int, step: Int, min: Int, max: Int): Int {
        val snapped = ((value.toFloat() / step).roundToInt() * step)
        return snapped.coerceIn(min, max)
    }
}

object HyperIslandLyricsCodec {
    fun encode(config: HyperIslandLyricsConfig): String {
        val safe = config.normalized()
        return JSONObject()
            .put("enabled", safe.enabled)
            .put("provider", safe.provider.name)
            .put("lyricon", JSONObject()
                .put("enabled", safe.lyricon.enabled)
                .put("syllables", safe.lyricon.syllables)
                .put("translation", safe.lyricon.translation)
                .put("roma", safe.lyricon.roma)
                .put("duet", safe.lyricon.duet)
                .put("offsetMs", safe.lyricon.offsetMs))
            .put("leftIconMode", safe.leftIconMode.name)
            .put("summaryLayout", safe.summaryLayout.name)
            .put("expandedStyle", safe.expandedStyle.name)
            .put("smallIslandProgressRing", safe.smallIslandProgressRing)
            .put("colorMode", safe.colorMode.name)
            .put("customColor", safe.customColor)
            .put("highlightSummaryText", safe.highlightSummaryText)
            .put("maxSummaryChars", safe.maxSummaryChars)
            .put("showTranslation", safe.showTranslation)
            .put("preferTranslationInSummary", safe.preferTranslationInSummary)
            .put("firstFloat", safe.firstFloat)
            .put("outerGlow", safe.outerGlow)
            .put("hideInApp", safe.hideInApp)
            .put("hideWhenPaused", safe.hideWhenPaused)
            .put("fallbackToTrackInfo", safe.fallbackToTrackInfo)
            .put("minUpdateIntervalMs", safe.minUpdateIntervalMs)
            .put("shizukuBypassMode", safe.shizukuBypassMode.name)
            .put("shizukuBypassDurationMs", safe.shizukuBypassDurationMs)
            .put("shizukuBypassInitialOnly", safe.shizukuBypassInitialOnly)
            .toString()
    }

    fun decode(raw: String?): HyperIslandLyricsConfig {
        if (raw.isNullOrBlank()) return HyperIslandLyricsConfig()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return HyperIslandLyricsConfig()
        val defaults = HyperIslandLyricsConfig()
        return HyperIslandLyricsConfig(
            lyricon = json.optJSONObject("lyricon")?.let { data ->
                LyriconOptions(
                    enabled = data.optBoolean("enabled", false),
                    syllables = data.optBoolean("syllables", true),
                    translation = data.optBoolean("translation", true),
                    roma = data.optBoolean("roma", true),
                    duet = data.optBoolean("duet", true),
                    offsetMs = data.optInt("offsetMs", 0),
                )
            } ?: defaults.lyricon,
            enabled = json.optBoolean("enabled", defaults.enabled),
            provider = parseEnum(json.optString("provider"), HyperIslandLyricsProvider.entries, defaults.provider),
            leftIconMode = parseEnum(json.optString("leftIconMode"), HyperIslandLeftIconMode.entries, defaults.leftIconMode),
            summaryLayout = parseEnum(json.optString("summaryLayout"), HyperIslandSummaryLayout.entries, defaults.summaryLayout),
            expandedStyle = parseEnum(json.optString("expandedStyle"), HyperIslandExpandedStyle.entries, defaults.expandedStyle),
            smallIslandProgressRing = json.optBoolean("smallIslandProgressRing", defaults.smallIslandProgressRing),
            colorMode = parseEnum(json.optString("colorMode"), HyperIslandColorMode.entries, defaults.colorMode),
            customColor = json.optInt("customColor", defaults.customColor),
            highlightSummaryText = json.optBoolean("highlightSummaryText", defaults.highlightSummaryText),
            maxSummaryChars = json.optInt("maxSummaryChars", defaults.maxSummaryChars),
            showTranslation = json.optBoolean("showTranslation", defaults.showTranslation),
            preferTranslationInSummary = json.optBoolean("preferTranslationInSummary", defaults.preferTranslationInSummary),
            firstFloat = json.optBoolean("firstFloat", defaults.firstFloat),
            outerGlow = json.optBoolean("outerGlow", defaults.outerGlow),
            hideInApp = json.optBoolean("hideInApp", defaults.hideInApp),
            hideWhenPaused = json.optBoolean("hideWhenPaused", defaults.hideWhenPaused),
            fallbackToTrackInfo = json.optBoolean("fallbackToTrackInfo", defaults.fallbackToTrackInfo),
            minUpdateIntervalMs = json.optInt("minUpdateIntervalMs", defaults.minUpdateIntervalMs),
            shizukuBypassMode = parseEnum(json.optString("shizukuBypassMode"), HyperIslandBypassMode.entries, defaults.shizukuBypassMode),
            shizukuBypassDurationMs = json.optInt("shizukuBypassDurationMs", defaults.shizukuBypassDurationMs),
            shizukuBypassInitialOnly = json.optBoolean("shizukuBypassInitialOnly", defaults.shizukuBypassInitialOnly),
        ).normalized()
    }

    private fun <T : Enum<T>> parseEnum(raw: String, entries: List<T>, fallback: T): T =
        entries.firstOrNull { it.name == raw } ?: fallback
}

class HyperIslandLyricsSettings(context: Context) {
    private val prefs = context.getSharedPreferences("aura.hyper_island_lyrics", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(HyperIslandLyricsCodec.decode(prefs.getString("config", null)))
    val state: StateFlow<HyperIslandLyricsConfig> = mutable.asStateFlow()

    private val mutablePreviewColor = MutableStateFlow<Int?>(null)
    val previewColor: StateFlow<Int?> = mutablePreviewColor.asStateFlow()

    fun setPreviewColor(color: Int?) {
        mutablePreviewColor.value = color?.let { it or 0xFF000000.toInt() }
    }

    fun update(transform: (HyperIslandLyricsConfig) -> HyperIslandLyricsConfig) {
        val next = transform(mutable.value).normalized()
        mutable.value = next
        prefs.edit().putString("config", HyperIslandLyricsCodec.encode(next)).apply()
    }
}

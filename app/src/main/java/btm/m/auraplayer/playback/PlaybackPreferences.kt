package btm.m.auraplayer.playback

import android.content.Context

enum class StreamQuality(val level: String) { STANDARD("standard"), HIGHER("higher"), HIGH("exhigh"), LOSSLESS("lossless"), HIRES("hires"), SPATIAL("jyeffect"), SURROUND("sky"), DOLBY("dolby"), VIVID("vivid"), MASTER("jymaster") }
enum class LyricTranslationSource { LLM, NETWORK }

internal const val DEFAULT_PLAYBACK_SPEED = 1f
internal val PLAYBACK_SPEED_RANGE = .01f..5f
internal val PLAYBACK_SPEED_PRESETS = listOf(.5f, .75f, DEFAULT_PLAYBACK_SPEED, 1.5f, 2f, 3f)

/** Kept separate from appearance/library preferences; shared with the playback service. */
class PlaybackPreferences(context: Context) {
    companion object {
        const val CELLULAR_QUALITY_FOLLOW = "follow"

        /** A legacy install can rely on the old implicit defaults. Leave it entirely intact. */
        internal fun initializeQuality(context:Context) {
            val prefs=context.getSharedPreferences("aura.playback",0)
            if(prefs.contains("defaults62"))return
            val fresh=runCatching {
                val info=context.packageManager.getPackageInfo(context.packageName,0)
                info.firstInstallTime>0 && info.firstInstallTime==info.lastUpdateTime
            }.getOrDefault(false)
            val catalog=btm.m.auraplayer.data.CatalogClient.prefs(context)
            val ids=btm.m.auraplayer.data.catalogSources
            val restored=listOf("quality","netease_quality","qq_quality","cellular_quality").any(prefs::contains) ||
                ids.any {catalog.contains("$it.quality")} ||
                context.getSharedPreferences("oobe",0).getBoolean("sceneSeen",false)
            val update=prefs.edit().putBoolean("defaults62",true)
            if(fresh && !restored) {
                val level=StreamQuality.LOSSLESS.level
                val settings=context.getSharedPreferences("aura.settings",0)
                if(!settings.contains("askSourceQuality"))settings.edit().putBoolean("askSourceQuality",false).apply()
                update.putString("quality",level).putString("netease_quality",level).putString("qq_quality",level)
                    .putString("cellular_quality",CELLULAR_QUALITY_FOLLOW)
                val editor=catalog.edit()
                ids.forEach { editor.putString("$it.quality","flac") }
                editor.apply()
            }
            update.apply()
        }
        const val DEFAULT_AUDIO_CACHE_MAX_MB = 2048
        val AUDIO_CACHE_LIMIT_OPTIONS_MB = listOf(512, 1024, 2048, 4096, 8192)
    }

    private val prefs = context.getSharedPreferences("aura.playback", Context.MODE_PRIVATE)
    // Quality and cache lookups do not need to query the global settings provider.
    private val bootCount by lazy {
        android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
    }
    var quality: StreamQuality
        get() = StreamQuality.entries.firstOrNull { it.level == prefs.getString("quality", "standard") } ?: StreamQuality.STANDARD
        set(value) { prefs.edit().putString("quality", value.level).apply() }
    var neteaseQuality: StreamQuality
        get() {
            val raw = prefs.getString("netease_quality", null) ?: prefs.getString("quality", StreamQuality.STANDARD.level)
            return StreamQuality.entries.firstOrNull { it.level == raw } ?: StreamQuality.STANDARD
        }
        set(value) { prefs.edit().putString("netease_quality", value.level).putString("quality", value.level).apply() }
    var qqQuality: StreamQuality
        get() = StreamQuality.entries.firstOrNull { it.level == prefs.getString("qq_quality", StreamQuality.STANDARD.level) }
            ?: StreamQuality.STANDARD
        set(value) { prefs.edit().putString("qq_quality", value.level).apply() }

    fun defaultQualityFor(isQq: Boolean): StreamQuality = if (isQq) qqQuality else neteaseQuality
    /** Maximum stream quality allowed on metered (cellular) networks; null means follow [quality]. */
    var cellularQuality: StreamQuality?
        get() {
            val raw = prefs.getString("cellular_quality", StreamQuality.STANDARD.level)
            if (raw == CELLULAR_QUALITY_FOLLOW) return null
            return StreamQuality.entries.firstOrNull { it.level == raw } ?: StreamQuality.STANDARD
        }
        set(value) {
            prefs.edit().putString("cellular_quality", value?.level ?: CELLULAR_QUALITY_FOLLOW).apply()
        }
    var wifiOnlyMotionCover: Boolean
        get() = prefs.getBoolean("wifi_only_motion_cover", true)
        set(value) { prefs.edit().putBoolean("wifi_only_motion_cover", value).apply() }
    var audioCacheMaxMb: Int
        get() = prefs.getInt("audio_cache_max_mb", DEFAULT_AUDIO_CACHE_MAX_MB).coerceIn(128, 32768)
        set(value) { prefs.edit().putInt("audio_cache_max_mb", value.coerceIn(128, 32768)).apply() }

    fun effectiveQuality(requested: StreamQuality, metered: Boolean): StreamQuality {
        if (!metered) return requested
        val cap = cellularQuality ?: return requested
        return if (requested.ordinal <= cap.ordinal) requested else cap
    }
    var translation: Boolean
        get() = prefs.getBoolean("translation", true)
        set(value) { prefs.edit().putBoolean("translation", value).apply() }
    var translationSource: LyricTranslationSource
        get() = LyricTranslationSource.entries.firstOrNull { it.name == prefs.getString("translation_source", "LLM") }
            ?: LyricTranslationSource.LLM
        set(value) { prefs.edit().putString("translation_source", value.name).apply() }
    var pronunciation: Boolean
        get() = prefs.getBoolean("pronunciation", true)
        set(value) { prefs.edit().putBoolean("pronunciation", value).apply() }
    internal var bluetoothLyricsEnabled: Boolean
        get() = prefs.getBoolean("bluetooth_lyrics_enabled", false)
        set(value) { prefs.edit().putBoolean("bluetooth_lyrics_enabled", value).apply() }

    internal fun stableBluetoothTitle(config: btm.m.auraplayer.data.HyperIslandLyricsConfig): Boolean =
        prefs.getBoolean("bluetooth_stable_title", defaultStableBluetoothTitle(
            btm.m.auraplayer.data.DeviceProfile.isHyperOs, config.enabled, config.lyricon.enabled))

    internal fun setStableBluetoothTitle(value: Boolean) {
        prefs.edit().putBoolean("bluetooth_stable_title", value).apply()
    }
    val speed: Float
        get() = prefs.getFloat("speed", DEFAULT_PLAYBACK_SPEED)
            .takeIf { it in PLAYBACK_SPEED_RANGE } ?: DEFAULT_PLAYBACK_SPEED
    internal val customSpeed: Float
        get() = prefs.getFloat("custom_speed", DEFAULT_PLAYBACK_SPEED)
            .takeIf { it in PLAYBACK_SPEED_RANGE } ?: DEFAULT_PLAYBACK_SPEED
    internal val usesCustomSpeed: Boolean
        get() = prefs.getBoolean("use_custom_speed", speed !in PLAYBACK_SPEED_PRESETS)

    internal fun setSpeed(value: Float, custom: Boolean) {
        prefs.edit().putFloat("speed", value).putBoolean("use_custom_speed", custom).apply {
            if (custom) putFloat("custom_speed", value)
        }.apply()
    }
    var sleepDeadline: Long
        get() = if (prefs.getInt("sleepBootCount", -2) == bootCount) prefs.getLong("sleepDeadline", 0L) else 0L
        set(value) { prefs.edit().putLong("sleepDeadline", value).putInt("sleepBootCount", bootCount).apply() }
    var sleepMinutes: Int
        get() = prefs.getInt("sleepMinutes", 0)
        set(value) { prefs.edit().putInt("sleepMinutes", value).apply() }
}


data class StreamInfo(val level: String, val codec: String, val bitrate: Int, val sampleRate: Int, val bits: Int = 0, val isTrial: Boolean = false)
data class CloudQuality(val quality: StreamQuality, val audio: AudioDetails, val sourceOption: Boolean = false,
                        val require24Bit: Boolean = false)
data class DownloadSource(val url: String, val codec: String, val quality: StreamQuality)
// The URL and its actual quality belong to one response. UI observations of the
// same song may change while the player, a quality probe and a snippet all run.
internal class ResolvedAudio(val url: String, val info: StreamInfo)

internal fun <K> recentStreams(): MutableMap<K, StreamInfo> = java.util.Collections.synchronizedMap(
    object : LinkedHashMap<K, StreamInfo>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, StreamInfo>?) = size > 256
    }
)

object PlaybackStreams {
    val records = recentStreams<Long>()
    val qqRecords = recentStreams<String>()

    fun forSong(song: btm.m.auraplayer.data.Song): StreamInfo? =
        if (song.provider == btm.m.auraplayer.data.PROVIDER_QQ) {
            val mid = song.uri.substringAfter("aura://qqmusic/", "").substringBefore('?').trim('/')
            if (mid.isNotEmpty()) qqRecords[mid] else null
        } else if (song.cloud && song.provider !in btm.m.auraplayer.data.catalogSources) {
            records[song.id]
        } else {
            null
        }
}

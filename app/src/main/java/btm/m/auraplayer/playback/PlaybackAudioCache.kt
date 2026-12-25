@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import android.content.Context
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference

internal fun playbackAudioCacheKey(
    provider: String,
    trackId: String,
    quality: String,
    scope: String = "",
): String? = when (provider) {
    "netease", "qqmusic" ->
        if (scope.isNotBlank()) "aura://$provider/$trackId?quality=$quality&scope=$scope"
        else "aura://$provider/$trackId?quality=$quality"
    else -> null
}

// Only the measured, non-preview level can satisfy a scoped quality key.
internal fun StreamInfo.fitsCacheKey(key: String): Boolean {
    val requested = key.substringAfter("?quality=", "").substringBefore('&')
    if (isTrial || requested.isBlank() || level != requested) return false
    val format = codec.substringBefore(';').substringAfterLast('/').trim().lowercase().removePrefix("x-")
    if (level == "lossless" || level == "hires") {
        if (format !in setOf("flac", "ape", "alac", "wav", "pcm")) return false
        if (level == "hires" && bits in 1..16 && sampleRate in 1..48000) return false
    }
    if (format in setOf("mp3", "mpeg", "aac", "m4a", "ogg", "opus", "vorbis")) {
        if (level == "exhigh" && bitrate in 1..299999 || level == "higher" && bitrate in 1..159999) return false
    }
    return true
}

internal fun playbackAudioCacheFlags(flags: Int): Int =
    (flags and DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN.inv()) or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION

internal fun migratePlaybackAudioCache(legacy: File, persistent: File): File = when {
    persistent.isDirectory || !legacy.isDirectory -> persistent
    legacy.renameTo(persistent) -> persistent
    else -> legacy
}

/** Count committed bytes only. The length passed to onStartFile is a reservation,
 * often several MiB larger than the prefix actually read. Evict whole recordings. */
internal class AdjustableLru(@Volatile var limit: Long) : CacheEvictor {
    private var pending: Cache? = null
    private var initialized = false
    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() {
        initialized = true
        pending?.let(::trim)
        pending = null
    }
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) = Unit
    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        if (!initialized) pending = cache else trim(cache)
    }
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) = Unit
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
    fun trim(cache: Cache) {
        if (cache.cacheSpace <= limit) return
        val oldest = cache.keys.map { key ->
            key to (cache.getCachedSpans(key).maxOfOrNull { it.lastTouchTimestamp } ?: 0L)
        }.sortedWith(compareBy<Pair<String,Long>> { it.second }.thenBy { it.first })
        for ((key, _) in oldest) {
            if (cache.cacheSpace <= limit) break
            cache.removeResource(key)
        }
    }
}

object PlaybackAudioCache {
    private val evictor by lazy { AdjustableLru(DEFAULT_MAX_BYTES) }
    private const val DEFAULT_MAX_BYTES = 2048L * 1024 * 1024
    private val holder = AtomicReference<SimpleCache?>(null)
    private const val INFO_KEY = "custom_aura_stream_info"

    // New entries live with the audio spans in Media3's cache index. Old settings
    // remain readable across upgrades, but the preference file no longer grows.
    private fun legacyMetadata(context: Context) =
        context.applicationContext.getSharedPreferences("aura.playback.stream_meta", Context.MODE_PRIVATE)

    internal fun saveStreamInfo(context: Context, key: String, info: StreamInfo) {
        if (key.isBlank()) return
        val encoded = org.json.JSONObject()
            .put("level", info.level).put("codec", info.codec).put("bitrate", info.bitrate)
            .put("sampleRate", info.sampleRate).put("bits", info.bits).put("isTrial", info.isTrial)
            .toString()
        val cache = get(context)
        if (cache.getContentMetadata(key).get(INFO_KEY, "") != encoded) {
            cache.applyContentMetadataMutations(key, ContentMetadataMutations().set(INFO_KEY, encoded))
        }
        val old = legacyMetadata(context)
        if (old.contains(key)) old.edit().remove(key).apply()
    }

    internal fun readStreamInfo(context: Context, key: String): StreamInfo? {
        if (key.isBlank()) return null
        val cache = get(context)
        val raw = cache.getContentMetadata(key).get(INFO_KEY, "").takeUnless { it.isNullOrBlank() }
            ?: legacyMetadata(context).getString(key, null) ?: return null
        return runCatching {
            val o = org.json.JSONObject(raw)
            StreamInfo(o.getString("level"), o.optString("codec"), o.optInt("bitrate"),
                o.optInt("sampleRate"), o.optInt("bits"), o.getBoolean("isTrial"))
        }.getOrNull()
    }

    internal fun removeStreamInfo(context: Context, key: String) {
        if (key.isBlank()) return
        val cache = get(context)
        if (cache.getContentMetadata(key).contains(INFO_KEY)) {
            cache.applyContentMetadataMutations(key, ContentMetadataMutations().remove(INFO_KEY))
        }
        val old = legacyMetadata(context)
        if (old.contains(key)) old.edit().remove(key).apply()
    }

    @Synchronized
    fun get(context: Context): SimpleCache {
        holder.get()?.let { return it }
        val configuredBytes = runCatching {
            PlaybackPreferences(context.applicationContext).audioCacheMaxMb * 1024L * 1024L
        }.getOrDefault(DEFAULT_MAX_BYTES)
        val cache = SimpleCache(
            migratePlaybackAudioCache(legacyDirectory(context), persistentDirectory(context)),
            evictor.apply { limit = configuredBytes },
            StandaloneDatabaseProvider(context.applicationContext),
        )
        holder.set(cache)
        return cache
    }

    fun isFullyCached(context: Context, key: String): Boolean {
        return completeInfo(context, key) != null
    }

    internal fun completeInfo(context: Context, key: String): StreamInfo? {
        if (key.isBlank()) return null
        val cache = get(context)
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        if (length <= 0L || !cache.isCached(key, 0L, length)) return null
        return readStreamInfo(context, key)?.takeIf { it.fitsCacheKey(key) }
    }

    /** Returns an already-cached NetEase quality at or above [minQuality], preferring [preferred]. */
    fun findCachedQuality(
        context: Context,
        songId: Long,
        preferred: StreamQuality,
        minQuality: StreamQuality,
    ): StreamQuality? {
        if (songId <= 0L) return null
        if (isFullyCached(context, key(context, songId, preferred))) return preferred
        for (candidate in StreamQuality.entries.asReversed()) {
            if (candidate.ordinal < minQuality.ordinal) break
            if (candidate == preferred) continue
            if (isFullyCached(context, key(context, songId, candidate))) return candidate
        }
        return null
    }

    /** Returns an already-cached QQ Music quality at or above [minQuality], preferring [preferred]. */
    fun findCachedQqQuality(
        context: Context,
        mid: String,
        preferred: StreamQuality,
        minQuality: StreamQuality,
    ): StreamQuality? {
        if (mid.isBlank()) return null
        if (isFullyCached(context, qqKey(context, mid, preferred.level))) return preferred
        for (candidate in StreamQuality.entries.asReversed()) {
            if (candidate.ordinal < minQuality.ordinal) break
            if (candidate == preferred) continue
            if (isFullyCached(context, qqKey(context, mid, candidate.level))) return candidate
        }
        return null
    }

    @Synchronized
    fun trimToLimit(context: Context, maxBytes: Long) {
        evictor.limit = maxBytes
        holder.get()?.let { cache -> synchronized(cache) { evictor.trim(cache) } }
    }

    fun key(songId: Long, quality: StreamQuality): String = key(songId, quality.level)

    fun key(context: Context, songId: Long, quality: StreamQuality): String = key(context, songId, quality.level)

    internal fun key(songId: Long, level: String): String = checkNotNull(playbackAudioCacheKey("netease", "$songId", level))

    internal fun key(context: Context, songId: Long, level: String): String {
        val scope = (context.applicationContext as? btm.m.auraplayer.AuraApplication)?.neteaseAudioCacheScope().orEmpty()
        return checkNotNull(playbackAudioCacheKey("netease", "$songId", level, scope))
    }

    internal fun qqKey(context: Context, mid: String, level: String): String {
        val scope = (context.applicationContext as? btm.m.auraplayer.AuraApplication)?.qqAudioCacheScope().orEmpty()
        return checkNotNull(playbackAudioCacheKey("qqmusic", mid, level, scope))
    }

    fun size(context: Context): Long = holder.get()?.cacheSpace ?: listOf(persistentDirectory(context), legacyDirectory(context))
        .sumOf { directory -> directory.walkTopDown().filter(File::isFile).sumOf(File::length) }

    /** Copies a complete cached item, returning false when playback has only cached a partial range. */
    fun copyIfFullyCached(context: Context, key: String, output: File): Boolean {
        if (completeInfo(context, key) == null) return false
        val cache = get(context)
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        if (length <= 0L || !cache.isCached(key, 0L, length)) return false
        val source = CacheDataSource.Factory().setCache(cache).setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .createDataSourceForDownloading()
        return runCatching {
            source.open(DataSpec.Builder().setUri(key).setPosition(0).setLength(length).build())
            output.parentFile?.mkdirs()
            output.outputStream().buffered().use { sink -> copy(source, sink) }
            source.close()
            (output.length() == length).also { complete -> if (!complete) output.delete() }
        }.getOrElse {
            runCatching { source.close() }
            output.delete()
            false
        }
    }

    @Synchronized
    fun clear(context: Context) {
        ReplayCache.clear()
        legacyMetadata(context).edit().clear().apply()
        val cache = get(context)
        synchronized(cache) { cache.keys.toList().forEach(cache::removeResource) }
    }

    private fun legacyDirectory(context: Context) = context.cacheDir.resolve("audio-streams")
    private fun persistentDirectory(context: Context) = context.noBackupFilesDir.resolve("audio-streams")

    private fun copy(source: androidx.media3.datasource.DataSource, sink: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == -1) break
            if (count > 0) sink.write(buffer, 0, count)
        }
    }
}

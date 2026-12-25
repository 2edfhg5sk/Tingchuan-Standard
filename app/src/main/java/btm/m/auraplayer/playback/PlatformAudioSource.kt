@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import android.net.Uri
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.NetworkTrafficPolicy
import btm.m.auraplayer.data.ListeningGoal
import btm.m.auraplayer.data.DefaultUpgrade
import btm.m.auraplayer.data.CatalogClient
import java.io.IOException

/** Resolve catalogue variants before choosing the cache key, also when playing lyric clips. */
internal fun catalogPlaybackSource(
    app: AuraApplication,
    http: DataSource.Factory,
    publicStreams: btm.m.auraplayer.data.PublicStreamWindow? = null,
): DataSource.Factory {
    val audioCache = PlaybackAudioCache.get(app)
    val resolving = ResolvingDataSource.Factory(http) { spec ->
        if (spec.uri.scheme == "aura" && spec.uri.host == "workshop") {
            val pluginId = spec.uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: throw java.io.IOException("INVALID_WORKSHOP_STREAM")
            val creds = app.workshop.getSourceCredentials(pluginId)
            val (resolvedUrl, headers) = btm.m.auraplayer.data.WorkshopClient.resolveWorkshopStreamBlocking(
                pluginId = pluginId,
                uri = spec.uri,
                source = app.workshop.getSourcePayload(pluginId),
                creds = creds,
            )
            spec.buildUpon()
                .setUri(Uri.parse(resolvedUrl))
                .setHttpRequestHeaders(headers)
                .build()
        } else spec
    }
    val cacheSource = androidx.media3.datasource.cache.CacheDataSource.Factory()
        .setCache(audioCache)
        .setUpstreamDataSourceFactory(resolving)
        .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    val other = ResolvingDataSource.Factory(cacheSource) { spec ->
        val uri = spec.uri
        if (uri.scheme == "aura") {
            val host = uri.host.orEmpty()
            val trackId = uri.lastPathSegment
            if (host == "workshop" && trackId != null) {
                val scope = app.workshop.sourceCacheScope(trackId)
                val mediaKey = btm.m.auraplayer.data.CloudMetadataCache.digest(uri.toString())
                spec.buildUpon().setKey("workshop:$trackId:$scope:$mediaKey")
                    .setFlags(playbackAudioCacheFlags(spec.flags)).build()
            } else {
                spec
            }
        } else {
            spec
        }
    }
    return DataSource.Factory {
        ReplayDataSource(app,http,{ uri -> CatalogClient.resolve(app,uri,publicStreams) },false,other)
    }
}

internal class InsufficientQuality: IOException("QUALITY_NOT_CONFIRMED")
internal fun Throwable.insufficientQuality()=generateSequence(this) { it.cause }.take(8).any { it is InsufficientQuality }

/** Used by playback, prefetch, separation and lyric clips. A cache hit needs no network.
 * The entitlement response must be known before a cache writer sees any bytes. */
internal class PlatformAudioSource(
    private val app: AuraApplication,
    private val http: DataSource.Factory,
    private val other: DataSource.Factory,
    private val snippet: Boolean = false,
    private val publishPlayback: Boolean = !snippet,
    private val requireFullStream: Boolean = false,
    private val resolve: (Boolean, String, String) -> ResolvedAudio = { qq, id, level ->
        if (qq) app.qq.resolveAudioBlocking(id, level) else app.api.resolveAudioBlocking(id.toLong(), level)
    },
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null
    private var original: Uri? = null
    private var failedUrl: (() -> Unit)? = null
    private var firstRead: (() -> Unit)? = null
    private var prefix:ByteArray?=null
    private var offsetInPrefix=0
    private var minimum:Int?=null

    override fun addTransferListener(listener: TransferListener) {
        if (listener !in listeners) {
            listeners.add(listener)
            active?.addTransferListener(listener)
        }
    }

    private fun start(source: DataSource, spec: DataSpec): Long {
        active = source
        listeners.forEach(source::addTransferListener)
        val total=try { source.open(spec) } catch (e: IOException) { onError(e); throw e }
        val floor=minimum ?:return total
        // Read once and replay the same bytes. A signed URI or a quality label is insufficient.
        val bytes=ByteArray(96*1024)
        var used=0
        try {
            while(used<bytes.size) {
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                val n=source.read(bytes,used,bytes.size-used)
                if(n<=0)break
                used+=n
            }
        } catch(e:IOException) { onError(e); throw e }
        val head=if(used==bytes.size)bytes else bytes.copyOf(used)
        val matches=used>=512 && try { QueueProbe.parseAudio(head,total,0L,floor) }
            catch(e:java.io.InterruptedIOException) { throw e }
            catch(_:Exception) { false }
        if(!matches)throw InsufficientQuality()
        prefix=head
        offsetInPrefix=0
        return total
    }

    override fun open(spec: DataSpec): Long {
        val uri = spec.uri
        val host = uri.host.orEmpty()
        // Try a fully verified file before any resolution. SOURCE_ONLY may read an
        // enabled script's cache here, but will never read a platform resource.
        minimum=null
        val expected=btm.m.auraplayer.data.AudioPrefixDuration.expected(spec.key)
        val replay=if (uri.scheme=="aura" && !snippet && !requireFullStream)
            ReplayCache.find(app,uri,expected) else null
        if (replay != null) {
            original=uri
            if (publishPlayback) {
                ReplayCache.opened(uri,hit=replay)
                firstRead={
                    val id=uri.lastPathSegment.orEmpty()
                    if(host=="qqmusic") PlaybackStreams.qqRecords[id]=replay.info
                    if(host=="netease") id.toLongOrNull()?.let { PlaybackStreams.records[it]=replay.info }
                    btm.m.auraplayer.data.AppJournal.activity("AUDIO_CACHE", "hit origin=$host source=${replay.source.isNotEmpty()} tier=${replay.info.level} offset=${spec.position}")
                }
            }
            val cachedSpec=spec.buildUpon().setKey(replay.key).build()
            val cached=CacheDataSource.Factory().setCache(PlaybackAudioCache.get(app)).createDataSource()
            return start(cached,cachedSpec)
        }
        // All platform readers meet here, including prefetch, snippets, cast and range retries.
        if (uri.scheme == "aura" && !btm.m.auraplayer.data.RoutePolicy.get(app).allowsAudio(uri.scheme, host)) {
            btm.m.auraplayer.data.MusicSourceLog.resolve("route source_only platform=false position=" + spec.position)
            throw NoSourceAudio()
        }
        val strict=!snippet && spec.position==0L && uri.scheme=="aura" && ListeningGoal.get(app)==ListeningGoal.EXACT
        minimum=null
        if(strict && host=="catalog") {
            val requested=StreamQuality.entries.firstOrNull { it.level==uri.getQueryParameter("quality") }
                ?: CatalogClient.quality(app,uri.pathSegments.firstOrNull().orEmpty())
            minimum=DefaultUpgrade.goal(PlaybackPreferences(app).effectiveQuality(requested,NetworkTrafficPolicy.isMetered(app)))
        }
        if (uri.scheme != "aura" || (host != "netease" && host != "qqmusic")) {
            val source=other.createDataSource()
            val length=start(source, spec)
            if (publishPlayback && host=="catalog") {
                val resolved=source as? ReplayDataSource
                ReplayCache.opened(uri,resolved?.activeRoute,reader=resolved?.gapReader)
            }
            return length
        }
        val id = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: throw IOException("INVALID_SONG")
        val qq = host == "qqmusic"
        val number = if (qq) 0L else id.toLongOrNull() ?: throw IOException("INVALID_SONG")
        val prefs = PlaybackPreferences(app)
        val requested = if (snippet || uri.getQueryParameter("manual")=="1") StreamQuality.entries.find { it.level == uri.getQueryParameter("quality") }
            ?: prefs.defaultQualityFor(qq) else prefs.defaultQualityFor(qq)
        val target = prefs.effectiveQuality(requested, NetworkTrafficPolicy.isMetered(app))
        fun scope() = if (qq) app.qqAudioCacheScope() else app.neteaseAudioCacheScope()
        val owner = scope()
        val quality = if (target == requested) target else if (qq) {
            PlaybackAudioCache.findCachedQqQuality(app, id, requested, target) ?: target
        } else PlaybackAudioCache.findCachedQuality(app, number, requested, target) ?: target
        val preferredKey = checkNotNull(playbackAudioCacheKey(host, id, quality.level, owner))
        val cache = PlaybackAudioCache.get(app)
        val cached = PlaybackAudioCache.completeInfo(app, preferredKey)?.takeIf {
            val decoded=cache.getContentMetadata(preferredKey).get("custom_tc_duration",0L)
            decoded==0L || ReplayRule.sameLength(expected,decoded)
        }
        val response = if (cached != null) null else resolve(qq, id, quality.level)
        if (scope() != owner) throw IOException("ACCOUNT_CHANGED")
        val info = cached ?: checkNotNull(response).info
        // An entitled downgrade can be saved only at its own actual tier.
        val key = if (!info.isTrial && !snippet && StreamQuality.entries.any { it.level==info.level })
            checkNotNull(playbackAudioCacheKey(host,id,info.level,owner)) else preferredKey
        if (publishPlayback) ReplayCache.opened(uri)
        if(requireFullStream && info.isTrial)throw InsufficientQuality()
        if(strict) {
            if(info.isTrial)throw InsufficientQuality()
            minimum=DefaultUpgrade.goal(target)
        }
        // A successful resolution can still be followed by a failed open. Only a player
        // that received bytes may update the quality shown for this song.
        if (publishPlayback) firstRead = {
            if (owner == scope()) {
                if (qq) PlaybackStreams.qqRecords[id] = info else PlaybackStreams.records[number] = info
            }
        }
        original = uri
        val scopedSpec = spec.buildUpon().setKey(key).setUri(uri.buildUpon().clearQuery()
            .appendQueryParameter("quality", quality.level).build())
            .setFlags(playbackAudioCacheFlags(spec.flags)).build()
        if (response == null) {
            // No HTTP upstream. Losing a span to eviction cannot leak an internal URI.
            return start(CacheDataSource.Factory().setCache(cache).createDataSource(), scopedSpec)
        }
        failedUrl = {
            if (owner == scope()) {
                if (qq) app.qq.forgetAudioUrl(id, quality.level, response.url) else app.api.forgetAudioUrl(number, quality.level, response.url)
            }
        }
        val upstream = DataSource.Factory {
            PlatformHttpSource(http.createDataSource(), Uri.parse(response.url), !qq)
        }
        // A fallback can still be played. It cannot be used to fulfil the original quality.
        if (!info.fitsCacheKey(key)) {
            if (snippet || requireFullStream || info.isTrial) return start(upstream.createDataSource(), scopedSpec)
            // Unrecognised or inconsistent labels have no reliable tier key. Give a
            // full authorised response a separate, scoped byte store, then wait for
            // the decoder to report the actual level before making it replayable.
            val reader=ReplayDataSource(app,upstream,{ response.url },publishPlayback)
            return start(reader,spec)
        }
        val knownDuration=cache.getContentMetadata(key).get("custom_tc_duration",0L)
        if (cache.getCachedSpans(key).isNotEmpty() && (PlaybackAudioCache.readStreamInfo(app, key)?.fitsCacheKey(key) != true ||
                knownDuration!=0L && !ReplayRule.sameLength(expected,knownDuration))) {
            // Legacy versions also stored previews and downgraded bytes at the requested level.
            cache.removeResource(key)
        }
        val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()
        val length = start(source, scopedSpec)
        if (publishPlayback) ReplayCache.opened(uri,ReplayCache.Binding(key,quality.level),
            reader=ReplayCache.Reader(upstream,scopedSpec))
        try { PlaybackAudioCache.saveStreamInfo(app, key, info) }
        catch (_: androidx.media3.datasource.cache.Cache.CacheException) { /* Revalidate missing info on next open. */ }
        return length
    }

    private fun onError(error: IOException) {
        if (error is HttpDataSource.InvalidResponseCodeException && error.responseCode in setOf(401,403,404,410)) {
            failedUrl?.invoke()
        }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int) = try {
        val buffered=prefix
        val read=if(buffered!=null) {
            val size=minOf(length,buffered.size-offsetInPrefix)
            buffered.copyInto(buffer,offset,offsetInPrefix,offsetInPrefix+size)
            offsetInPrefix+=size
            if(offsetInPrefix==buffered.size)prefix=null
            size
        } else checkNotNull(active).read(buffer,offset,length)
        read.also { count ->
            if (count > 0 && firstRead != null) {
                val publish = firstRead
                firstRead = null
                publish?.invoke()
            }
        }
    } catch (e: IOException) { onError(e); throw e }
    override fun getUri(): Uri? = original ?: active?.uri
    override fun getResponseHeaders() = active?.responseHeaders.orEmpty()
    override fun close() {
        try { active?.close() } finally {
            active=null;original=null;failedUrl=null;firstRead=null
            prefix=null;minimum=null;offsetInPrefix=0
        }
    }
}

// Do not persist a transient CDN redirect in Media3's cache metadata.
private class PlatformHttpSource(
    private val source: DataSource, private val remote: Uri, private val netease: Boolean,
) : DataSource by source {
    private var local: Uri? = null
    override fun open(spec: DataSpec): Long {
        local = spec.uri
        val target = spec.buildUpon().setUri(remote)
        if (netease) target.setHttpRequestHeaders(spec.httpRequestHeaders + ("Referer" to "https://music.163.com/"))
        return source.open(target.build())
    }
    override fun getUri(): Uri? = local
    override fun close() { try { source.close() } finally { local = null } }
}

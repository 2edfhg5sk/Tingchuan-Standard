@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.net.Uri
import androidx.media3.datasource.*
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.*
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** A preference can fall back while playing, but an explicit choice must stay exact.
 * No clock or address expiry participates in a complete cache decision. */
internal object ReplayRule {
    fun sameLength(expected: Long, decoded: Long): Boolean = decoded > 0 && when {
        expected >= 30000 -> !wrongRecordingLength(expected, decoded)
        expected > 0 -> kotlin.math.abs(expected - decoded) <= maxOf(1200L, expected / 10)
        else -> true
    }

    /** Only close holes inside a recording that actually reached the end. A short
     * prefix from a probe or preload must never trigger a full download. */
    fun holes(size:Long, spans:List<LongRange>):List<LongRange> {
        if(size<=0 || spans.isEmpty() || spans.last().last!=size-1L)return emptyList()
        var cursor=0L
        val missing=mutableListOf<LongRange>()
        for(span in spans) {
            if(span.isEmpty() || span.first<cursor || span.last>=size)return emptyList()
            if(cursor<span.first)missing+=cursor until span.first
            cursor=span.last+1L
        }
        return missing
    }

    fun score(target: StreamQuality, requested: String, info: StreamInfo, policy: RoutePolicy,
              goal: ListeningGoal, source: Boolean, explicit: Boolean, cap: StreamQuality?,
              measured: Boolean, offline: Boolean): Int? {
        if (info.isTrial || !source && !policy.allowsPlatform) return null
        val rank = if (measured) SourceQuality.decoded(info)?.ordinal else DefaultUpgrade.rank(info)
        val floor = DefaultUpgrade.goal(target)
        if (cap != null && (rank == null || rank > cap.ordinal)) return null
        if (explicit && (rank != floor || target > StreamQuality.HIRES && requested != target.level)) return null
        if (goal == ListeningGoal.EXACT && (rank == null || rank < floor ||
                target > StreamQuality.HIRES && requested != target.level)) return null
        // A previous fallback for this preference can start immediately. The usual
        // automatic upgrade still runs if a better enabled tier is available.
        if (rank == null && requested != target.level && !offline) return null
        // A changed preference should not force an otherwise playable local copy back online.
        // checkDefault can still search for an upgrade while the cached file plays.
        val distance = when {
            rank == null -> 100
            target > StreamQuality.HIRES -> if (rank >= floor) StreamQuality.HIRES.ordinal-rank else 20+floor-rank
            rank == floor -> 0
            rank > floor -> rank-floor
            else -> 20+floor-rank
        }
        val preferred = if (policy.prefersSources) source else !source
        return distance * 4 + (if (requested == target.level) 0 else 2) + if (preferred) 0 else 1
    }
}

/** Persistent mapping lives on the audio spans themselves. The transient route table
 * exists only to connect the loader, prefetcher and decoder for this playback. */
internal object ReplayCache {
    private const val META = "custom_tc_replay_71"
    private val generation = AtomicLong()
    private fun digest(text: String) = CloudMetadataCache.digest(text)
    private fun provider(uri: Uri): String? = if (uri.scheme != "aura") null else when (uri.host) {
        "netease" -> "netease"
        "qqmusic" -> PROVIDER_QQ
        "catalog" -> uri.pathSegments.firstOrNull()?.takeIf { it in catalogSources }
        else -> null
    }
    private fun scope(app: AuraApplication, id: String): String? {
        if (app.settings.value.cloudDisabled || id !in app.settings.value.activePlatforms) return null
        return when (id) {
            "netease" -> app.neteaseAudioCacheScope()
            PROVIDER_QQ -> app.qqAudioCacheScope()
            in catalogSources -> {
                val prefs = CatalogClient.prefs(app)
                val uid = if (!prefs.getBoolean("$id.saved",false)) "guest" else
                    prefs.getString("$id.uid", null)?.trim()?.takeIf { it.isNotEmpty() && it != "null" && it != "0" }
                        ?: return null
                "$uid|" + CatalogClient.endpoint(app,id)
            }
            else -> null
        }
    }
    private fun prefix(app: AuraApplication, uri: Uri): String? {
        val id = provider(uri) ?: return null
        val song = uri.lastPathSegment?.takeIf { it.isNotEmpty() } ?: return null
        val owner = scope(app,id) ?: return null
        // Kugou can restore the same recording with 0 in place of the numeric id.
        // The final segment is the content hash. QQ's final segment is its media mid.
        return "tc71/" + digest("$id|$song|$owner") + "/"
    }
    private fun preference(app: AuraApplication, uri: Uri): StreamQuality =
        StreamQuality.entries.firstOrNull { it.level == uri.getQueryParameter("quality") }
            ?: if (uri.host == "catalog") CatalogClient.quality(app,uri.pathSegments.firstOrNull().orEmpty())
            else PlaybackPreferences(app).defaultQualityFor(uri.host == "qqmusic")
    private fun target(app:AuraApplication,uri:Uri) =
        PlaybackPreferences(app).effectiveQuality(preference(app,uri),NetworkTrafficPolicy.isMetered(app))
    data class Binding(val key: String, val requested: String, val source: String = "",
                       val revision: String = "", val recording: String = "", val recordingOwner: String = "",
                       val recordingKey: String = "", val recordingId:Long=0L, val mid:String="",
                       val denied:Boolean=false, val epoch: Long = generation.get(),val origin:Uri?=null)
    data class Hit(val key: String, val info: StreamInfo, val source: String = "", val recordingKey: String = "",
                   val requested: String = info.level, val duration: Long = 0L,
                   val recordingId:Long=0L, val mid:String="", val denied:Boolean=false) {
        fun route(song:Song): ReturnRoutes.Route? {
            if(source.isBlank() || recordingKey.isBlank()) return null
            val track=when {
                recordingKey==song.key -> song
                recordingKey.startsWith("cloud:qq:") && mid.isNotBlank() ->
                    song.copy(id=recordingId,provider=PROVIDER_QQ,uri="aura://qqmusic/$mid")
                recordingKey=="cloud:$recordingId" ->
                    song.copy(id=recordingId,provider="netease",uri="aura://netease/$recordingId")
                else -> song.copy(id=recordingId,provider=recordingKey.removePrefix("cloud:").substringBefore(':'),
                    uri=catalogUriFromKey(recordingKey) ?: return null)
            }
            if (track.key!=recordingKey) return null
            return ReturnRoutes.Route(song,track,"script:$source",denied)
        }
    }
    // A short-lived reference to the exact same upstream and local DataSpec used for
    // playback. Never re-resolve a ticket or combine ranges from two different URLs.
    data class Reader(val factory:DataSource.Factory,val spec:DataSpec)
    private data class Opened(val binding: Binding?, val hit: Hit?)
    private class Recent<T>(private val limit:Int=256) : LinkedHashMap<String, T>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,T>?) = size > limit
    }
    private val bound = Recent<Binding>()
    private val opened = Recent<Opened>()
    private val readers = Recent<Reader>(4)
    private fun token(uri: Uri) = if (uri.scheme == "scriptmedia") uri.fragment.orEmpty().substringBefore(';') else uri.toString()
    @Synchronized fun closeReaders() { readers.clear(); opened.clear() }
    @Synchronized fun clear() { generation.incrementAndGet(); closeReaders(); bound.clear() }
    @Synchronized fun played(uri: Uri) = opened[token(uri)]?.hit
    @Synchronized fun opened(uri: Uri, binding: Binding? = null, hit: Hit? = null,reader:Reader?=null) {
        val key=token(uri)
        opened[key] = Opened(binding,hit)
        if(reader==null || binding==null) readers.remove(key) else readers[key]=reader
    }
    @Synchronized fun binding(uri: Uri): Binding? = bound[token(uri)]

    fun belongsTo(app:AuraApplication, uri:Uri, route:ReturnRoutes.Route):Boolean {
        val b=binding(uri) ?:return false
        val owner=prefix(app,Uri.parse(route.original.uri)) ?:return false
        val account=scope(app,b.recording) ?:return false
        return b.epoch==generation.get() && b.key.startsWith(owner) && b.recordingOwner==digest(account) &&
            b.recordingKey==route.source.key && route.tag=="script:"+b.source
    }

    fun bind(app: AuraApplication, tag: String, original: Song, recording: Song, media: Song,
             requested: StreamQuality? = null) {
        if (!tag.startsWith("input-") || !media.provider.startsWith("script:") ||
            !SourceHealth.live.accepted(media.provider.removePrefix("script:"),original,recording)) return
        val uri = Uri.parse(original.uri)
        val owner = prefix(app,uri) ?: return
        val provider = MixRank.source(recording)
        val account = scope(app,provider) ?: return
        val plugin = FusionScript.playbackPlugins(app).firstOrNull { it.tag == media.provider && it.supports(provider) } ?: return
        val level = (requested ?: FusionScript.automaticQuality(app,original).target).level
        // The blob fingerprint prevents byte ranges from two different recordings
        // being spliced. It is never needed to locate a completed recording.
        val revision = digest(plugin.revision)
        val key = owner + digest("${plugin.id}|$revision|${recording.key}|$account|$level|${FusionScript.routeDigest(media)}")
        val mid=if(provider==PROVIDER_QQ) Uri.parse(recording.uri).lastPathSegment.orEmpty()
            .takeIf { it.length in 1..128 && it.all { c -> c.isLetterOrDigit() || c=='-' || c=='_' } }.orEmpty() else ""
        val denied=app.returnRoutes.get(tag.removePrefix("input-").toLongOrNull(),original.key)?.denied==true
        val route=Binding(key,level,plugin.id,revision,provider,digest(account),recording.key,recording.id,mid,denied,origin=uri)
        synchronized(this) { bound[tag] = route }
    }

    fun catalog(app: AuraApplication, uri: Uri, remote: String): Binding? {
        val owner = prefix(app,uri) ?: return null
        val wanted = target(app,uri).level
        val file = if (provider(uri) == QS) CatalogClient.sodaFileKey(uri.lastPathSegment ?: return null,remote) else null
        return Binding(owner + digest("platform|$wanted|${file ?: remote}"),wanted)
    }

    private fun eligible(app: AuraApplication, origin: String, hit: Hit, meta: JSONObject,
                         policy: RoutePolicy, plugins: List<PlaybackInputs.Plugin>): Boolean {
        if (hit.source.isEmpty()) return policy.allowsPlatform
        val match = app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
        val provider = meta.optString("recording")
        if ((provider != origin || policy == RoutePolicy.PLATFORM) && !match) return false
        val account = scope(app,provider) ?: return false
        val plugin = plugins.firstOrNull { it.id == hit.source && it.supports(provider) } ?: return false
        return meta.optString("owner") == digest(account) && meta.optString("revision") == digest(plugin.revision)
    }
    private fun decode(key: String, meta: JSONObject): Hit? {
        val info = StreamInfo(meta.getString("tier"),meta.getString("codec"),meta.optInt("bps"),
            meta.getInt("hz"),meta.optInt("bits"),meta.optBoolean("trial"))
        if (info.codec.isBlank() || info.isTrial) return null
        return Hit(key,info,meta.optString("source"),meta.optString("recordingKey"),
            meta.getString("requested"),meta.getLong("duration"),meta.optLong("recordingId"),
            meta.optString("mid"),meta.optBoolean("denied"))
    }
    /** Called on an IO or Media3 loader thread. No URL resolver and no network upstream. */
    fun find(app: AuraApplication, uri: Uri, expected: Long = 0L, allowSources: Boolean = true): Hit? {
        val owner = prefix(app,uri) ?: return null
        val provider = provider(uri) ?: return null
        val id = uri.lastPathSegment ?: return null
        val policy = RoutePolicy.get(app)
        val goal = ListeningGoal.get(app)
        // The cellular limit governs network requests. A complete local file costs no data,
        // even when Android reports a metered connection during airplane mode.
        val wanted = preference(app,uri)
        val explicit = uri.getQueryParameter("quality") != null &&
            (uri.host=="catalog" || uri.getQueryParameter("manual")=="1")
        val offline = QueueProbe.offline(app)
        val cache = PlaybackAudioCache.get(app)
        val plugins by lazy { FusionScript.playbackPlugins(app) }
        var best: Hit? = null
        var score = Int.MAX_VALUE
        var touched = -1L
        fun consider(hit: Hit, measured: Boolean) {
            val rank = ReplayRule.score(wanted,hit.requested,hit.info,policy,goal,hit.source.isNotEmpty(),
                explicit,null,measured,offline) ?: return
            if (rank > score) return
            val spans = cache.getCachedSpans(hit.key)
            if (spans.isEmpty() || spans.any { it.file?.length() != it.length }) return
            val recent = spans.maxOf { it.lastTouchTimestamp }
            if (rank < score || recent > touched) { best=hit;score=rank;touched=recent }
        }
        if (policy.allowsPlatform && uri.host in setOf("netease","qqmusic")) {
            val account = scope(app,provider) ?: return null
            for (q in StreamQuality.entries) {
                val key = playbackAudioCacheKey(uri.host.orEmpty(),id,q.level,account) ?: continue
                val meta = cache.getContentMetadata(key)
                val verified = meta.get(META, "")?.takeIf { it.isNotEmpty() }
                if (verified != null) {
                    // The player may have measured a different tier than the platform
                    // reported. Reuse the complete audio at its measured quality only.
                    val size = ContentMetadata.getContentLength(meta)
                    if (size <= 0L || !cache.isCached(key,0L,size)) continue
                    val hit = runCatching { decode(key, JSONObject(verified)) }.getOrNull() ?: continue
                    if (hit.source.isEmpty() && ReplayRule.sameLength(expected,hit.duration)) consider(hit,true)
                    continue
                }
                val info = PlaybackAudioCache.completeInfo(app,key) ?: continue
                val duration = meta.get("custom_tc_duration", 0L)
                if (duration < 0 || (duration > 0 && !ReplayRule.sameLength(expected,duration))) continue
                val requested = meta.get("custom_tc_requested",q.level) ?: q.level
                consider(Hit(key,info,requested=requested,duration=duration),false)
            }
        }
        for (key in cache.keys) {
            if (!key.startsWith(owner)) continue
            val stored = cache.getContentMetadata(key)
            val raw = stored.get(META, "")?.takeIf { it.isNotBlank() } ?: continue
            val length = ContentMetadata.getContentLength(stored)
            if (length <= 0 || !cache.isCached(key,0,length)) continue
            val meta = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val hit = runCatching { decode(key,meta) }.getOrNull() ?: continue
            if (!ReplayRule.sameLength(expected,hit.duration)) continue
            if (hit.source.isNotEmpty() && (!allowSources || explicit)) continue
            if (!eligible(app,provider,hit,meta,policy,if (hit.source.isEmpty()) emptyList() else plugins)) continue
            consider(hit,true)
        }
        return best?.takeIf { prefix(app,uri)==owner && RoutePolicy.get(app)==policy }
    }

    /** Decoder evidence is associated only with the exact opened resource. A probe or
     * speculative preload alone cannot mark a partial, preview or wrong edition as playable. */
    fun confirmation(uri: Uri, expected: Long, actual: Long, audio: AudioDetails): ((AuraApplication) -> Unit)? {
        if (uri.scheme !in setOf("aura","scriptmedia") || actual <= 0 || audio.codec.isBlank()) return null
        val session = synchronized(this) { opened[token(uri)] } ?: return null
        val route = session.binding ?: return null
        val valid = ReplayRule.sameLength(expected,actual)
        val info = SourceQuality.stream(audio)
        return save@{ app ->
            if (route.epoch != generation.get() || synchronized(this) { opened[token(uri)]?.binding!=route }) return@save
            runCatching {
                val cache = PlaybackAudioCache.get(app)
                val change = ContentMetadataMutations()
                var saveMeasured = valid
                if (route.key.startsWith("aura://")) {
                    val tier = route.key.substringAfter("?quality=").substringBefore('&')
                    val declared = PlaybackAudioCache.readStreamInfo(app,route.key)
                    val allowed = valid && declared?.isTrial != true
                    change.set("custom_tc_duration",if(allowed) actual else -1L)
                        .set("custom_tc_requested",route.requested)
                    saveMeasured = allowed && SourceQuality.decoded(info) != null &&
                        StreamQuality.entries.take(5).any { it.level == tier }
                    // Never make an incorrect platform label eligible for strict playback,
                    // export or download. The measured fallback is playback-only.
                    if (!allowed || saveMeasured && !info.fitsCacheKey(route.key))
                        PlaybackAudioCache.removeStreamInfo(app,route.key)
                }
                if (saveMeasured) {
                    val json = JSONObject().put("source",route.source).put("revision",route.revision)
                        .put("recording",route.recording).put("recordingKey",route.recordingKey)
                        .put("recordingId",route.recordingId).put("mid",route.mid).put("denied",route.denied)
                        .put("owner",route.recordingOwner).put("duration",actual).put("requested",route.requested)
                        .put("tier",info.level).put("codec",info.codec).put("hz",info.sampleRate)
                        .put("bits",info.bits).put("bps",info.bitrate)
                    change.set(META,json.toString())
                } else change.remove(META)
                synchronized(cache) {
                    if (route.epoch == generation.get() && synchronized(this) { opened[token(uri)]?.binding==route })
                        cache.applyContentMetadataMutations(route.key,change)
                }
            }.onFailure { MusicSourceLog.resolve("replay metadata unavailable type="+it.javaClass.simpleName) }
        }
    }
    /** The player can seek to preserve progress when upgrading the current track.
     * Fill only the unplayed ranges, on an unmetered connection, after verification. */
    fun completeGaps(app:AuraApplication,uri:Uri) {
        val id=token(uri)
        val (route,reader)=synchronized(this) {
            val binding=opened[id]?.binding ?:return
            val input=readers[id] ?:return
            binding to input
        }
        val key=route.key
        if(key!=reader.spec.key || route.epoch!=generation.get())return
        val cache=PlaybackAudioCache.get(app)
        val meta=cache.getContentMetadata(key)
        val size=ContentMetadata.getContentLength(meta)
        if(size<=0L || size>PlaybackPreferences(app).audioCacheMaxMb*1048576L || cache.isCached(key,0L,size))return
        if(key.startsWith("aura://")) {
            if (meta.get("custom_tc_duration",0L)<=0L || meta.get(META,"").isNullOrBlank() &&
                PlaybackAudioCache.readStreamInfo(app,key)?.fitsCacheKey(key)!=true)return
        } else if (meta.get(META,"").isNullOrBlank())return
        val holes=ReplayRule.holes(size,cache.getCachedSpans(key).map { it.position until it.position+it.length })
        if(holes.isEmpty())return
        val origin=route.origin ?: uri
        val provider=provider(origin) ?:return
        fun current():Boolean {
            if(Thread.currentThread().isInterrupted || route.epoch!=generation.get() ||
                synchronized(this) { readers[id]!==reader || opened[id]?.binding!=route } ||
                NetworkTrafficPolicy.isMetered(app) || QueueProbe.offline(app))return false
            val policy=RoutePolicy.get(app)
            val account=scope(app,provider) ?:return false
            if(key.startsWith("aura://"))return policy.allowsPlatform && key.endsWith("&scope=$account")
            if(!key.startsWith(prefix(app,origin) ?:return false))return false
            if(route.source.isEmpty())return policy.allowsPlatform
            if ((route.recording!=provider || policy==RoutePolicy.PLATFORM) &&
                !app.getSharedPreferences("fusion.tools",0).getBoolean("match",true))return false
            if(digest(scope(app,route.recording) ?:return false)!=route.recordingOwner)return false
            return FusionScript.playbackPlugins(app).any { it.id==route.source && it.supports(route.recording) &&
                digest(it.revision)==route.revision }
        }
        val bytes=ByteArray(32768)
        var filled=0L
        for (hole in holes) {
            if(!current())return
            val length=hole.last+1-hole.first
            val data=CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(reader.factory).createDataSource()
            try {
                data.open(reader.spec.buildUpon().setPosition(hole.first).setLength(length).build())
                var left=length
                while(left>0) {
                    if (Thread.currentThread().isInterrupted || route.epoch!=generation.get() ||
                        (filled%524288L<bytes.size && !current())) return
                    val count=data.read(bytes,0,minOf(left,bytes.size.toLong()).toInt())
                    if(count<=0)return
                    left-=count
                    filled+=count
                }
            } finally {data.close()}
        }
        AppJournal.activity("AUDIO_CACHE","seek gaps=${holes.size} bytes=$filled complete=${cache.isCached(key,0L,size)}")
    }

    fun reject(app: AuraApplication, uri: Uri, source: String, recordingKey: String) {
        val owner = prefix(app,uri) ?: return
        synchronized(this) {
            // A late READY event for the rejected recording must not re-create its metadata.
            fun matches(b:Binding?) = b!=null && b.source==source && b.recordingKey==recordingKey && b.key.startsWith(owner)
            bound.values.removeAll { matches(it) }
            opened.values.removeAll { matches(it.binding) || it.hit?.let { h ->
                h.key.startsWith(owner) && h.source==source && h.recordingKey==recordingKey }==true }
        }
        val cache = PlaybackAudioCache.get(app)
        for (key in cache.keys) {
            if (!key.startsWith(owner)) continue
            val raw = cache.getContentMetadata(key).get(META, "") ?: continue
            val hit = runCatching { decode(key,JSONObject(raw)) }.getOrNull() ?: continue
            if (hit.source == source && hit.recordingKey == recordingKey) {
                cache.applyContentMetadataMutations(key, ContentMetadataMutations().remove(META))
            }
        }
    }
}

/** The cache only sees a local URI. Rewrites to a signed CDN URL and headers happen
 * inside the upstream reader and never reach the persistent Media3 redirect field. */
internal class ReplayDataSource(private val app: AuraApplication, private val remote: DataSource.Factory,
                                private val catalog: ((Uri) -> String)? = null,
                                private val publish: Boolean = true,
                                private val other: DataSource.Factory? = null) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var current: DataSource? = null
    private var local: Uri? = null
    internal var gapReader: ReplayCache.Reader? = null
        private set
    internal var activeRoute: ReplayCache.Binding? = null
        private set
    override fun addTransferListener(listener: TransferListener) {
        if (listener !in listeners) { listeners.add(listener);current?.addTransferListener(listener) }
    }
    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        if (other != null && (uri.scheme != "aura" || uri.host != "catalog")) {
            val source = other.createDataSource()
            current = source
            listeners.forEach(source::addTransferListener)
            return source.open(dataSpec)
        }
        val url = catalog?.invoke(uri)
        val route = if (url == null) ReplayCache.binding(uri) else ReplayCache.catalog(app,uri,url)
        val target = if (url == null) uri else Uri.parse(url)
        local = uri
        fun begin(source: DataSource, spec: DataSpec): Long {
            current = source
            listeners.forEach(source::addTransferListener)
            return source.open(spec)
        }
        if (route == null) return begin(remote.createDataSource(),dataSpec.withUri(target))
        val safe = Uri.parse("tcaudio://cache/" + route.key)
        val upstream = DataSource.Factory {
            val data = remote.createDataSource()
            object : DataSource by data {
                override fun open(dataSpec: DataSpec) = data.open(dataSpec.withUri(target))
                override fun getUri() = safe
            }
        }
        val cache = PlaybackAudioCache.get(app)
        val reader = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()
        val spec = dataSpec.buildUpon().setUri(safe).setKey(route.key)
            .setFlags(playbackAudioCacheFlags(dataSpec.flags)).build()
        val length = begin(reader,spec)
        activeRoute = route
        gapReader=ReplayCache.Reader(upstream,spec)
        if (publish) ReplayCache.opened(uri,binding=route,reader=gapReader)
        return length
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int) = checkNotNull(current).read(buffer,offset,length)
    override fun getUri() = local ?: current?.uri
    override fun getResponseHeaders() = current?.responseHeaders.orEmpty()
    override fun close() { try { current?.close() } finally { local=null;current=null;activeRoute=null;gapReader=null } }
}

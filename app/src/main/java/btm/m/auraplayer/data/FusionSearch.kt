package btm.m.auraplayer.data

import btm.m.auraplayer.AuraViewModel
import kotlinx.coroutines.*
import java.text.Normalizer

internal object Recording {
    fun canonical(input: String) = Normalizer.normalize(input, Normalizer.Form.NFKC).lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
    private val versions = listOf("live", "remix", "翻唱", "现场", "伴奏", "instrumental", "加速", "降调", "纯音乐", "cover", "acoustic", "demo", "演唱会")
    fun same(a: Song, b: Song): Boolean {
        if (a.artist.isBlank() || a.title.isBlank() || a.artist.equals("unknown", true)) return false
        if (canonical(a.title) != canonical(b.title) || canonical(a.artist) != canonical(b.artist)) return false
        if (versions.any { (a.title + a.album).contains(it,true) != (b.title + b.album).contains(it,true) }) return false
        return a.duration > 0 && b.duration > 0 && kotlin.math.abs(a.duration - b.duration) <= 2500L
    }
    private val byline = Regex("""\s*(?:[,，、;/；&×]|\bfeat\.?\s+)\s*""", RegexOption.IGNORE_CASE)
    private fun artists(value: String) = value.split(byline).map(::canonical).filter { it.isNotBlank() }.sorted()
    private val extraVersions = listOf("慢速","变速","变调","升调","降速","慢版","重制","混音","清唱","串烧","伴唱","remaster","slowed","sped up")
    // A distribution label is not a new performance. Do not remove version, singer or remix names.
    private val release = Regex("""\s*[(（](?:完整版|单曲版|正式版)[)）]\s*$""")
    fun searchTitle(title: String) = title.replace(release,"").trim()
    // A broad query improves recall, but is never evidence of recording identity.
    private val suffix = Regex("""\s*[(（]([^()（）]{1,48})[)）]\s*$""")
    fun queries(song: Song): List<String> {
        val full = song.title.trim()
        val stem = full.replace(suffix, "").trim().ifBlank { full }
        return listOf((full + " " + song.artist).trim(), stem).filter { it.isNotBlank() }.distinct()
    }
    private fun withoutSingerLabel(value: String, singer: String): String {
        val match = suffix.find(value) ?: return value
        val name = canonical(match.groupValues[1].removeSuffix("演唱版").removeSuffix("版"))
        if (name.length < 2 || (versions + extraVersions + "dj").any { name.contains(it, true) }) return value
        val alias = singer.takeWhile { it in '\u4e00'..'\u9fff' }.takeIf { it.length >= 2 &&
            singer.drop(it.length).all { ch -> ch in 'a'..'z' } }
        return if (name == singer || name == alias) value.take(match.range.first).trim() else value
    }

    // Some catalogues append 乐队 to the same Latin band credit. Do not equate
    // soloists, short initials, guest credits, or different versions. Playback only.
    private val latinBand = Regex("[a-z][a-z0-9]{3,}")
    private fun bandScore(a: Song, b: Song): Int? {
        val x = canonical(a.artist)
        val y = canonical(b.artist)
        if (x == y || artists(a.artist).size != 1 || artists(b.artist).size != 1) return null
        val name = x.removeSuffix("乐队")
        if (!latinBand.matches(name) || name != y.removeSuffix("乐队")) return null
        val delta = kotlin.math.abs(a.duration - b.duration)
        val album = canonical(a.album)
        if (delta > 1200 && (album.isBlank() || album != canonical(b.album))) return null
        return bodianScore(a, b.copy(artist = a.artist))
    }

    fun playbackScore(a: Song, b: Song): Int? {
        bodianScore(a,b)?.let { return it + 10000 }
        bandScore(a,b)?.let { return it }
        if (kotlin.math.abs(a.duration-b.duration)>1100 || canonical(a.artist)!=canonical(b.artist)) return null
        val singer = canonical(a.artist)
        fun clean(value: String) = withoutSingerLabel(searchTitle(value), singer)
        val title = clean(a.title)
        val other = clean(b.title)
        if (canonical(title).isBlank() || canonical(title)!=canonical(other)) return null
        val album = canonical(clean(a.album))
        if (album.isBlank() || album!=canonical(clean(b.album))) return null
        return bodianScore(a.copy(title=title),b.copy(title=other))
    }
    // 波点有时只在演出专辑名标注 Live，其他目录还在曲名末尾标注一次。
    // 仅接受同演出专辑、同歌手、近乎等长的录音；不能把普通录音室版当现场版。
    private val liveAlbum = Regex("""(?i)(?<![a-z])live(?![a-z])|演唱会|现场""")
    private val liveSuffix = Regex("""(?i)\s*[(（]\s*(?:live|现场版?)\s*[)）]\s*$""")
    private fun redundantLiveLabel(a: Song, b: Song): Boolean {
        if (a.provider != BD && b.provider != BD) return false
        if (!liveAlbum.containsMatchIn(a.album) || !liveAlbum.containsMatchIn(b.album) ||
            canonical(a.album) != canonical(b.album) || canonical(a.artist) != canonical(b.artist) ||
            kotlin.math.abs(a.duration-b.duration) > 1000L) return false
        val left = a.title.replace(liveSuffix, "")
        val right = b.title.replace(liveSuffix, "")
        return (left == a.title) != (right == b.title) && canonical(left).isNotBlank() &&
            canonical(left) == canonical(right)
    }
    /** Rank only authorized hits already returned by enabled services; never weaken album download checks. */
    fun bodianScore(a: Song, b: Song): Int? {
        val title = canonical(a.title)
        if (title.isBlank() || a.duration <= 0 || b.duration <= 0) return null
        val redundant = title != canonical(b.title)
        if (redundant && !redundantLiveLabel(a,b)) return null
        val diff = kotlin.math.abs(a.duration - b.duration)
        if (diff > 2500L || canonical(a.artist) in setOf("", "unknown", "unknownartist", "未知", "未知歌手", "未知艺术家")) return null
        val left = artists(a.artist)
        if (left.isEmpty() || left != artists(b.artist)) return null
        val exact = canonical(a.artist) == canonical(b.artist)
        val album = canonical(a.album).let { it.isNotBlank() && it == canonical(b.album) }
        if (!exact && (!album || diff > 1200L)) return null
        if ((versions + extraVersions).any { !(redundant && it in listOf("live","现场")) && (a.title + " " + a.album).contains(it,true) != (b.title + " " + b.album).contains(it,true) }) return null
        return (if (album) 4000 else 0) + (if (exact) 1500 else 0) - diff.toInt() - (if (redundant) 250 else 0)
    }
    fun caption(text: String): String {
        val raw = text.replace(Regex("https?://\\S+"), "").replace("#汽水音乐", "").trim()
        val title = Regex("《([^》]+)》").find(raw)?.groupValues?.get(1) ?: return raw.take(90)
        val by = Regex("(?:分享|来自|歌手[:：])\\s*([^《》【】\\n]{1,35}?)的(?:单曲|歌曲)?《").find(raw)?.groupValues?.get(1).orEmpty()
        return "$title $by".trim().take(90)
    }
    fun sodaId(text: String) = Regex("(?:^qs:|[?&]track_id=|https://(?:[\\w-]+\\.)*(?:qishui\\.douyin\\.com|qishui\\.com)/(?:track|song|music)/)([0-9]{10,22})(?=[/?#&\\s]|$)").find(text)?.groupValues?.get(1)
}
internal object FusionSearch {
    private suspend fun <T> attempt(block: suspend () -> T): T? = try { withTimeoutOrNull(8500) { block() } }
        catch (e: CancellationException) { throw e } catch (_:Exception) { null }
    suspend fun find(m: AuraViewModel, input: String, original: Song? = null, independentOnly: Boolean = false, targets: Set<String>? = null,
                     onBatch: ((List<Song>)->Unit)? = null): List<Pair<String, Song>> = supervisorScope {
        val app = m.app
        val q = if (original != null) input else Recording.caption(input)
        if (q.isBlank() || m.settings.value.cloudDisabled) return@supervisorScope emptyList()
        val keywords = q.split(' ').filter(String::isNotBlank).map(Recording::canonical)
        fun enabled(id:String) = (targets == null || id in targets) && id in m.settings.value.activePlatforms
        val songs = if (targets == null) m.songs else emptyList()
        val local = async(Dispatchers.Default) { songs.filter { s -> val text = Recording.canonical(s.title + s.artist); keywords.all { it in text } }.take(8).map { "本地" to it } }
        val limit = if (original == null) 6 else 50
        val netease = async { if (!enabled("netease") || original?.netease == true) emptyList() else attempt { app.api.search(q) }.orEmpty().take(limit).map { "网易云" to it } }
        val qq = async { if (!enabled("qq") || original?.isQq == true) emptyList() else attempt { app.qq.search(q) }?.items.orEmpty().take(limit).map { "QQ 音乐" to it } }

        val extra = app.workshop.state.value.standaloneSources.filter {
            targets == null && !independentOnly && (original == null || it.manifest.sourcePayload?.protocol != WorkshopSourceProtocol.QISHUI_BUILTIN) }.take(3).map { plugin -> async {
            val name = plugin.manifest.id
            attempt { WorkshopClient.searchSourceTracks(plugin.manifest.sourcePayload!!, app.workshop.getSourceCredentials(name), q) }.orEmpty().take(3).map { name to it.toSong(name) }
        } }
        // Only opted-in services; never recurse into search() and its cross-source fallback.
        val catalogs = catalogSources.filter { id ->
            enabled(id) && original != null && id != original.provider && (id==BD || id==KW || CatalogClient.endpoint(app,id).isNotEmpty() || id==KG || id==QS)
        }.map { id -> async(Dispatchers.IO) {
            attempt { CatalogClient.query(app, id, q, 0) }?.items.orEmpty().take(limit).map { id to it }
        } }
        val requests = listOf(local, qq, netease) + catalogs + extra
        if (original == null) {
            val results = requests.awaitAll()
            return@supervisorScope (0..7).flatMap { i -> results.mapNotNull { it.getOrNull(i) } }
                .distinctBy { it.second.key }.take(16)
        }
        // Keep completed results when another provider times out.
        requests.map { request -> async {
            val batch=withTimeoutOrNull(4400L) { request.await() } ?: run {
                request.cancel()
                emptyList()
            }
            if (batch.isNotEmpty()) onBatch?.invoke(batch.map { it.second })
            batch
        } }.awaitAll().flatten()
    }
    // A search hit is not a playable URL. Keep it only for the public-track
    // stream resolver and reject ambiguous versions, even on a fast connection.
    internal fun quickCandidate(song: Song, target: String, rows: List<Song>): Song? {
        if (song.provider != QS || song.vip || !song.cloud || target == QS || target !in nativeSources) return null
        return rows.filter { row ->
            row.cloud && !row.vip && MixRank.source(row)==target && row.key!=song.key &&
                Recording.playbackScore(song,row)!=null
        }.distinctBy { it.key }.singleOrNull()
    }

    // Playback only. Strip distribution labels, never performance or remix names.
    private val fastVersion=Regex("""(?i)(?<![a-z])dj(?![a-z])|夜店版|电音版|抖音版|加快版|降速版""")
    private fun versionTags(row:Song)=fastVersion.findAll(row.title+" "+row.album).map { it.value.lowercase() }.toSet()
    internal fun fastRecording(song:Song,target:String,rows:List<Song>,skip:Set<String>):Song? {
        if(song.provider!=QS || song.vip || !song.cloud || target==QS || target !in nativeSources) return null
        val tags=versionTags(song)
        val normalized=song.copy(title=Recording.searchTitle(song.title))
        return rows.filter { row ->
            row.cloud && !row.vip && row.key !in skip && row.key!=song.key && MixRank.source(row)==target && versionTags(row)==tags &&
                (Recording.playbackScore(song,row)!=null ||
                    (kotlin.math.abs(row.duration-song.duration)<=1100L &&
                        Recording.bodianScore(normalized,row.copy(title=Recording.searchTitle(row.title)))!=null))
        }.distinctBy { it.key }.singleOrNull()
    }

    fun allowCatalogMatch(m: AuraViewModel, origin: String, target: String): Boolean =
        origin in catalogSources && origin != target && m.cloudEnabled && m.settings.value.activePlatforms.containsAll(listOf(origin, target)) &&
            m.app.getSharedPreferences("fusion.tools", 0).getBoolean("match", true)

    suspend fun verifiedAlternative(m:AuraViewModel,original:Song):Song? {
        if(original.provider !in setOf(BD,KG,QS) || original.vip || original.album.isBlank() || original.duration<=0) return null
        fun enabled()=allowCatalogMatch(m,original.provider,KW) &&
            m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true) &&
            FusionScript.hasInput(m.app,listOf(KW),includeGeneric=false)
        if(!enabled()) return null
        val match=attempt { withContext(Dispatchers.IO){ KuwoClient.matchingFreeSong(original) } }
        return match?.takeIf { enabled() }
    }
    // Metadata only: cache neither a playback grant nor a temporary CDN URL.
    // The target still opens via its own account-aware Media3 resolver.
    private val guestMatches=TierWindow<Song>()
    private fun guestKey(song:Song,target:String)=TierWindow.Key(song.key,song.duration,target,"recording")
    private val guestTargets=listOf(BD,KW,"netease")
    internal fun guestCandidate(song:Song,rows:List<Song>,skip:Set<String>,target:String=BD):Song? {
        if(MixRank.source(song) !in setOf(KG,"qq",QS) || !song.cloud || song.vip || song.duration<=0 ||
            target !in guestTargets) return null
        val prefix=if(target=="netease") "aura://netease/" else "aura://catalog/$target/"
        return playbackCandidates(song,rows,skip).filter {
            it.cloud && !it.vip && MixRank.source(it)==target && it.uri.startsWith(prefix)
        }.singleOrNull()
    }
    private fun guestAllowed(m:AuraViewModel,song:Song,target:String):Boolean {
        val guest=when(MixRank.source(song)){
            KG -> !m.conceptAccount.saved
            "qq" -> m.qqAccount==null
            QS -> !m.sodaAccount.saved
            else -> false
        }
        return guest && !song.vip && song.cloud && target in m.settings.value.activePlatforms &&
            RoutePolicy.get(m.app)==RoutePolicy.SMART && matching(m,song)
    }
    internal fun rejectGuest(song:Song,track:Song) {
        guestMatches.reject(guestKey(song,MixRank.source(track)),track,android.os.SystemClock.elapsedRealtime())
    }
    internal fun preparedGuest(m:AuraViewModel,song:Song,skip:Set<String>):Song? {
        val now=android.os.SystemClock.elapsedRealtime()
        for(target in guestTargets){
            val row=guestMatches.hit(guestKey(song,target),now) ?: continue
            if(guestAllowed(m,song,target)) {
                guestCandidate(song,listOf(row),skip,target)?.let { return it }
                if(RoutePolicy.fast(m.app,song)) fastRecording(song,target,listOf(row),skip)?.let { return it }
            }
        }
        return null
    }
    // Only metadata for the next track. Do not retain account data or grant access.
    internal suspend fun prepareGuest(m:AuraViewModel,song:Song) {
        if(NetworkTrafficPolicy.isMetered(m.app) || preparedGuest(m,song,emptySet())!=null)return
        val query=Recording.queries(song).firstOrNull { it.isNotBlank() } ?: return
        supervisorScope {
            for(target in guestTargets) {
                if(!guestAllowed(m,song,target) ||
                    guestMatches.cooling(guestKey(song,target),android.os.SystemClock.elapsedRealtime()))continue
                launch {
                    val hit=withTimeoutOrNull(2400L) {
                        if(NetworkTrafficPolicy.isMetered(m.app) || !guestAllowed(m,song,target))return@withTimeoutOrNull null
                        attempt {
                            val rows=if(target=="netease") m.app.api.search(query)
                                else runInterruptible(Dispatchers.IO){CatalogClient.query(m.app,target,query,0).items}
                            guestCandidate(song,rows,emptySet(),target)
                                ?: if(RoutePolicy.fast(m.app,song)) fastRecording(song,target,rows,emptySet()) else null
                        }
                    } ?: return@launch
                    currentCoroutineContext().ensureActive()
                    if(guestAllowed(m,song,target) && !NetworkTrafficPolicy.isMetered(m.app) &&
                        !guestMatches.cooling(guestKey(song,target),android.os.SystemClock.elapsedRealtime()))
                        guestMatches.remember(guestKey(song,target),hit,android.os.SystemClock.elapsedRealtime())
                }
            }
        }
    }
    private var warmed:Pair<String,Song>?=null
    suspend fun prepareLocal(m:AuraViewModel,song:Song) {
        if (!matching(m,song)) { warmed=null; return }
        val library=m.downloadedSongs + m.songs
        warmed=withContext(Dispatchers.Default) {
            library.firstOrNull { !it.cloud && Recording.same(song,it) }?.let { song.key to it }
        }
    }
    internal fun playbackCandidates(original:Song, candidates:List<Song>, skip:Set<String>):List<Song> =
        candidates.asSequence().filterNot { it.key in skip || it.key == original.key ||
            (it.cloud && original.cloud && (it.provider == original.provider ||
                (it.isQq && original.isQq) || (it.netease && original.netease))) }
            .mapNotNull { candidate -> Recording.playbackScore(original,candidate)?.let { candidate to it } }
            .sortedByDescending { it.second }.distinctBy { it.first.key }.map { it.first }.toList()

    // A subscription flag describes this catalogue, not a separate source's own recording.
    // Send only the candidate's public metadata through the normal isolated playback adapter.
    internal suspend fun sourceForVip(
        rows: List<Song>, active: Collection<String>, tried: MutableSet<String>,
        lookup: suspend (Song) -> Song?
    ): Pair<Song,Song>? {
        for (row in rows) {
            val provider = MixRank.source(row)
            if (!row.vip || !row.cloud || provider !in nativeSources || provider !in active ||
                tried.size >= 3 || !tried.add(provider)) continue
            val stream = lookup(row) ?: continue
            if (stream.provider.startsWith("script:") && !stream.cloud) return row to stream
        }
        return null
    }

    // Use the two search forms for manual and automatic quality matching too.
    // Always use the target platform's own track ID, never the source catalogue ID.
    internal suspend fun qualityRows(m: AuraViewModel, original: Song, onReady: ((Song)->Unit)?=null, enabled: () -> Boolean = { matching(m,original) }): List<Song> {
        for (query in Recording.queries(original)) {
            if (!enabled()) break
            val hits = find(m, query, original, independentOnly = true, onBatch=onReady?.let { notify ->
                { batch ->
                    if (enabled()) playbackCandidates(original,batch,emptySet()).firstOrNull {
                        it.cloud && !it.vip && MixRank.source(it) in m.settings.value.activePlatforms
                    }?.let(notify)
                }
            })
            val rows = withContext(Dispatchers.Default) {
                playbackCandidates(original, hits.map { it.second }, emptySet())
            }.filter { it.cloud && MixRank.source(it) in m.settings.value.activePlatforms }
                .distinctBy(MixRank::source)
            AppJournal.record(AppEvent.MATCH_RANKED, MixRank.source(original), rows.size)
            if (rows.isNotEmpty()) return rows
        }
        return emptyList()
    }

    suspend fun lyricFallback(m:AuraViewModel,song:Song,alternate:Song?,preferred:String?) =
        btm.m.auraplayer.lyrics.RecordingLyrics.recover(m,song,alternate,preferred)

    // Search only establishes recording identity. The transfer still checks access.
    internal fun downloadAlbumQuery(song:Song):String? {
        val title=Recording.searchTitle(song.title)
        val album=song.album.trim()
        if (MixRank.source(song)!=BD || title.isBlank() || song.artist.isBlank() ||
            Recording.canonical(album).isBlank() || Recording.canonical(album)==Recording.canonical(title)) return null
        val extra="$title $album"
        return extra.takeIf { it.length<=160 && it !in Recording.queries(song) }
    }
    internal fun downloadRows(song: Song, hits: List<Song>, active: Collection<String>): List<Song> {
        val album = Recording.canonical(song.album)
        if (!song.cloud || album.isBlank() || MixRank.source(song) !in active) return emptyList()
        val selected = mutableMapOf<String,Int>()
        return hits.asSequence().filter { row ->
            val provider = MixRank.source(row)
            row.cloud && provider in nativeSources && provider in active && provider != MixRank.source(song) &&
                Recording.canonical(row.album) == album
        }.mapNotNull { row ->
            // Same album, all performers and version required. Accept reordered duet credits.
            val score=Recording.bodianScore(song,row) ?: return@mapNotNull null
            row to score
        }.sortedWith(compareByDescending<Pair<Song,Int>> { it.second }.thenBy { it.first.key })
            .map { it.first }.distinctBy { it.key }
            // A provider may list multiple IDs for the identical album master.
            // Reserve the limited download slots for public IDs before restricted ones.
            .sortedBy { it.vip }
            .filter { row ->
                val id=MixRank.source(row)
                val index=selected.getOrDefault(id,0)
                selected[id]=index+1
                index<2
            }.toList()
    }

    // Revalidate partial sheet results at transfer time. Missing exact tiers must
    // not suppress another search. Keep validated lower tiers as fallbacks.
    internal suspend fun transferRows(song: Song, menu: List<Song>, targets: Set<String>,
                                      exact: Set<String>, search: suspend () -> List<Song>): List<Song> {
        currentCoroutineContext().ensureActive()
        if (targets.isEmpty()) return emptyList()
        val active = targets + MixRank.source(song)
        val rows = downloadRows(song, menu, active)
        if (rows.any { MixRank.source(it) in exact && !it.vip }) return rows
        val fresh = search()
        currentCoroutineContext().ensureActive()
        return downloadRows(song, fresh + rows, active)
    }

    suspend fun downloadMatches(m: AuraViewModel, song: Song, quality:String?=null,
                                exclude:Set<String> = emptySet(), grants:Set<String> = emptySet(),
                                onBatch: (List<Song>) -> Unit = {}): List<Song> {
        if (!matching(m,song) || song.album.isBlank() || song.duration <= 0) return emptyList()
        fun targets()=FusionScript.downloadTargets(m.app,MixRank.source(song),m.settings.value.activePlatforms,quality,grants)-exclude
        val initial=targets()
        if (initial.isEmpty()) return emptyList()
        val hits = mutableListOf<Song>()
        // The second query can find a better match, but never expand the
        // destination set mid-flight or reuse a disabled provider's result.
        var rows = emptyList<Song>()
        val albumQuery=downloadAlbumQuery(song)
        for (text in Recording.queries(song)+listOfNotNull(albumQuery)) {
            if(text==albumQuery && (rows.any { !it.vip } || NetworkTrafficPolicy.isMetered(m.app))) break
            if (!matching(m,song)) return emptyList()
            val active=initial.intersect(targets())
            if (active.isEmpty()) return emptyList()
            hits += find(m,text,song,independentOnly=true,targets=active).map { it.second }
            if (!matching(m,song)) return emptyList()
            val eligible=initial.intersect(targets())+MixRank.source(song)
            rows = withContext(Dispatchers.Default) { downloadRows(song,hits,eligible) }
            onBatch(rows)
        }
        return rows
    }

    // A generic manifest is not evidence that the origin has a usable resolver.
    // Yield to independent matches early, retaining the deferred part for a last pass.
    internal fun guestTurn(origin:String,guest:Boolean,policy:RoutePolicy,normal:Long):Long = when {
        !guest || policy!=RoutePolicy.SMART -> normal
        origin==KG -> minOf(normal,1350L)
        origin==QS -> minOf(normal,1450L)
        else -> normal
    }
    internal fun originBudget(origin:String,policy:RoutePolicy,declared:Boolean,quick:Boolean):Long =
        when {
            origin!=QS || policy==RoutePolicy.SOURCE -> 4800L
            quick -> 1200L
            policy==RoutePolicy.SMART && !declared -> 1450L
            else -> 4800L
        }

    internal fun routingAllowed(cloud: Boolean, active: Boolean, optedIn: Boolean, ready: Boolean) =
        cloud && active && optedIn && ready

    internal fun matching(m: AuraViewModel, song: Song) =
        routingAllowed(m.cloudEnabled, MixRank.source(song) in m.settings.value.activePlatforms,
            m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true),
            FusionScript.hasInput(m.app,m.settings.value.activePlatforms))

    // Recovery can play another enabled platform directly, without a script.
    internal fun playbackMatching(m: AuraViewModel, song: Song): Boolean {
        val active = m.settings.value.activePlatforms
        val origin = MixRank.source(song)
        return routingAllowed(m.cloudEnabled, origin in active,
            m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true),
            active.any { it != origin && it in nativeSources } || FusionScript.hasInput(m.app, active))
    }

    suspend fun fallback(m: AuraViewModel, song: Song, skip: Set<String> = emptySet(), independentOnly: Boolean = false,
                         otherFirst: Boolean = false, onSource: (Song) -> Unit = {}): Song? {
        if (!song.cloud || !playbackMatching(m,song)) return null
        if (!m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)) return null
        if (song.isCatalog && song.provider !in m.settings.value.activePlatforms) return null
        val local = m.downloadedSongs + m.songs
        warmed?.takeIf { it.first==song.key }?.second?.let {
            if(it.key !in skip && Recording.same(song,it) && it in local) return it
        }
        withContext(Dispatchers.Default) { local.firstOrNull { !it.cloud && it.key !in skip && Recording.same(song,it) } }?.let { return it.takeIf { playbackMatching(m,song) } }
        // An explicit account denial is final for this provider. Only a separate
        // platform's own playback or a local copy may serve that recording.
        suspend fun input(track: Song, budget: Long): Song? {
            val provider = MixRank.source(track)
            if (!playbackMatching(m,song) || provider !in m.settings.value.activePlatforms ||
                FusionScript.candidates(FusionScript.sources(m.app),skip).isEmpty()) return null
            AppJournal.record(AppEvent.MATCH_INPUT, provider)
            val hit = FusionScript.resolve(m.app,track,skip,budgetMs=budget,origin=song)
                ?.takeIf { playbackMatching(m,song) && provider in m.settings.value.activePlatforms }
            AppJournal.record(if (hit == null) AppEvent.MATCH_MISS else AppEvent.MATCH_AUDIO, provider)
            if (hit != null) onSource(track)
            return hit
        }
        val guestTurnEnabled=!independentOnly && !song.vip && guestTargets.any { guestAllowed(m,song,it) }
        val deferOriginal = otherFirst || skip.isNotEmpty()
        var deferredOrigin=if (!independentOnly && deferOriginal) 4800L else 0L
        // Once a temporary URL has failed, reserve the next turn for another catalogue.
        // Do not spend all three opening attempts on scripts for the original ID.
        if (!independentOnly && !deferOriginal) {
            // Before waiting for a full script round, try one bounded public match.
            // Never delay an already prepared track or run searches on metered networks.
            if(skip.isEmpty() && guestTargets.any { guestAllowed(m,song,it) } &&
                preparedGuest(m,song,skip)==null) {
                withTimeoutOrNull(1250L) { prepareGuest(m,song) }
            }
            preparedGuest(m,song,skip)?.let {
                AppJournal.record(AppEvent.MATCH_FOUND,MixRank.source(it))
                return it
            }
            withTimeoutOrNull(12000L) {
                if (song.isCatalog && song.vip && skip.isEmpty()) {
                    attempt { withContext(Dispatchers.IO) { CatalogClient.configuredAudio(m.app, song) } }
                        ?.takeIf { it.key !in skip && playbackMatching(m,song) }?.let { return@withTimeoutOrNull it }
                }
                val nativeInput = FusionScript.hasInput(m.app, listOf(MixRank.source(song)))
                // Limit the first pass so that a large pool of dead extensions cannot
                // starve the verified same-recording path.
                val origin=MixRank.source(song)
                val normal=if(origin==QS && nativeInput) originBudget(origin,RoutePolicy.get(m.app),
                    FusionScript.hasDeclaredInput(m.app,song),RoutePolicy.fast(m.app,song)) else 4800L
                val policy=RoutePolicy.get(m.app)
                val quickFallback=origin==QS && !song.vip && nativeInput &&
                    !ScheduleStore.explicit(m.app,song) && policy!=RoutePolicy.SOURCE &&
                    m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
                val first=if(quickFallback) minOf(normal,1250L) else guestTurn(origin,guestTurnEnabled,policy,normal)
                if(nativeInput) deferredOrigin=SourceRoute.deferredBudget(quickFallback,first)
                (if (nativeInput) input(song, first) else null)
                    // Verified public Kuwo recordings can use their own player. Do not
                    // query the same catalogue twice or wait for a second adapter round.
                    ?: if(guestTurnEnabled && origin in setOf(QS,KG)) null
                       else verifiedAlternative(m,song)?.let { input(it, 3500L) }
            }?.let { return it }
        }
        // Playback only: the original subscription is unrelated to a different
        // provider explicitly offering a free recording. Do not query scripts
        // with the denied ID, and never extend this decision to downloads.
        if (song.provider in setOf(BD,QS,KG) && allowCatalogMatch(m,song.provider,KW) &&
            song.duration > 0 && song.album.isNotBlank() && song.artist.isNotBlank() &&
            FusionScript.hasInput(m.app,listOf(KW),includeGeneric=false)) {
            val free = if(guestTurnEnabled && guestMatches.cooling(guestKey(song,KW),android.os.SystemClock.elapsedRealtime())) null
                else withTimeoutOrNull(3500L) { attempt { runInterruptible(Dispatchers.IO) { KuwoClient.freePlaybackMatch(song) } } }
            if (free != null && playbackMatching(m,song) && allowCatalogMatch(m,song.provider,KW)) {
                // Retry a verified public recording through an enabled source only after its own transport fails.
                if (free.key !in skip) return free
                if (!independentOnly && skip.size == 1) input(free, 4000L)
                    ?.takeIf { allowCatalogMatch(m,song.provider,KW) }?.let { return it }
            }
        }
        val tried = mutableSetOf<String>()
        val inputs = FusionScript.candidates(FusionScript.sources(m.app), skip)
        for ((round, query) in Recording.queries(song).withIndex()) {
            if (!playbackMatching(m,song)) return null
            val hits = find(m, query, song, independentOnly)
            currentCoroutineContext().ensureActive()
            if (!playbackMatching(m,song)) return null
            val active = m.settings.value.activePlatforms
            if (MixRank.source(song) in nativeSources && MixRank.source(song) !in active) return null
            val ranked = withContext(Dispatchers.Default) {
                playbackCandidates(song, hits.map { it.second }, skip)
            }
            AppJournal.record(AppEvent.MATCH_SEARCH, MixRank.source(song), round + 1)
            for ((provider, group) in hits.groupBy { MixRank.source(it.second) }) {
                AppJournal.record(AppEvent.MATCH_ROWS, provider, group.size)
            }
            AppJournal.record(AppEvent.MATCH_RANKED, MixRank.source(song), ranked.size)
            if(!independentOnly && RoutePolicy.fast(m.app,song) && RoutePolicy.get(m.app)==RoutePolicy.SMART) {
                for(target in guestTargets) {
                    if(!guestAllowed(m,song,target)) continue
                    fastRecording(song,target,hits.map { it.second },skip)?.let { return it }
                }
            }
            val viaSource = mutableListOf<Song>()
            var direct: Song? = null
            for (candidate in ranked) {
                val provider = MixRank.source(candidate)
                if (candidate.cloud && provider in nativeSources && provider !in active) continue
                val permitted = (!candidate.vip || when {
                    candidate.isQq -> m.qqAccount != null && m.qqVipInfo.active
                    candidate.netease -> m.account != null && m.cloudVipInfo.active
                    candidate.provider==KG -> m.conceptAccount.profile?.member==true || m.conceptAccount.receipt==Receipt.ACTIVE
                    candidate.provider in catalogSources -> m.catalogAccount(candidate.provider).profile?.member==true
                    else -> false
                })
                if (permitted) {
                    if (direct == null && (provider!=KG || m.conceptAccount.saved)) direct = candidate
                } else {
                    AppJournal.record(AppEvent.MATCH_RESTRICTED, provider)
                    viaSource += candidate
                }
            }
            // Prefer a usable original account. Do not lose the VIP recording when a different
            // provider's ordinary hit is only a search result and later fails to open.
            if (direct != null && (!direct.cloud || direct.vip)) return direct.takeIf { playbackMatching(m,song) && (!it.cloud || MixRank.source(it) in m.settings.value.activePlatforms) }
            fun stillEnabled(id: String): Boolean {
                val enabled = m.settings.value.activePlatforms
                return playbackMatching(m,song) && id in enabled &&
                    (MixRank.source(song) !in nativeSources || MixRank.source(song) in enabled) &&
                    m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
            }
            // Prefer an independent, playable non-subscription match. An unsigned
            // Kugou entry has no direct transport here; it must not consume a retry.
            val publicMatch=ranked.firstOrNull {
                it.cloud && !it.vip && it.provider in setOf(KW,BD,QS) && stillEnabled(it.provider)
            }
            if (publicMatch!=null && !(guestTurnEnabled && guestMatches.cooling(
                guestKey(song,MixRank.source(publicMatch)),android.os.SystemClock.elapsedRealtime()))) return publicMatch
            // Do not block a direct public match behind multiple unrelated plugin attempts.
            if (RoutePolicy.get(m.app)==RoutePolicy.SMART && direct!=null &&
                !direct.vip && MixRank.source(direct) in setOf("qq","netease") &&
                stillEnabled(MixRank.source(direct))) return direct
            if (inputs.isNotEmpty() && viaSource.isNotEmpty()) {
                val hit = withTimeoutOrNull(8500L) {
                    // Preserve match quality within each group. Unknown integrations
                    // remain a fallback, without consuming the first three attempts.
                    val order=if(RoutePolicy.get(m.app)!=RoutePolicy.SMART ||
                        ScheduleStore.explicit(m.app,song)) viaSource else {
                        val known=mutableMapOf<String,Boolean>()
                        viaSource.sortedBy { candidate ->
                            !known.getOrPut(MixRank.source(candidate)) { FusionScript.hasDeclaredInput(m.app,candidate) }
                        }
                    }
                    sourceForVip(order, active, tried) { row ->
                        val id = MixRank.source(row)
                        if (!stillEnabled(id)) return@sourceForVip null
                        AppJournal.record(AppEvent.MATCH_INPUT, id)
                        val budget=if(RoutePolicy.get(m.app)==RoutePolicy.SMART &&
                            !FusionScript.hasDeclaredInput(m.app,row) && !ScheduleStore.explicit(m.app,song)) 1250L else 4000L
                        val stream = FusionScript.resolve(m.app, row, skip, budgetMs=budget,origin=song)
                        AppJournal.record(if (stream == null) AppEvent.MATCH_MISS else AppEvent.MATCH_AUDIO, id)
                        stream?.takeIf { stillEnabled(id) }
                    }
                }
                if (hit != null) {
                    onSource(hit.first)
                    return hit.second
                }
            }
            if (direct != null && playbackMatching(m,song) && (MixRank.source(direct) !in nativeSources || stillEnabled(MixRank.source(direct)))) {
                AppJournal.record(AppEvent.MATCH_FOUND, MixRank.source(direct))
                return direct
            }
        }
        if(!independentOnly && deferredOrigin>0L && playbackMatching(m,song))
            return input(song,deferredOrigin)
        return null
    }
}

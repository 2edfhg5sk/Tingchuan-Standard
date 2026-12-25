// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.os.SystemClock.elapsedRealtime
import btm.m.auraplayer.AuraApplication
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** A matched recording supplies its own catalogue ID. The queue always keeps the selected song. */
internal object PlaybackInputs {
    data class Plugin(val id: String, val revision: String, val platforms: Set<SourcePlatform>) {
        val tag get() = "script:$id"
        fun supports(provider: String) = FusionScript.sourcePlatform(provider) in platforms
    }
    data class Plan(val direct: List<Plugin>, val other: List<Plugin>, val targets: Set<String>,
                    val ordered: List<Plugin> = direct) {
        val count get() = ordered.size
    }
    data class Hit(val track: Song, val stream: Song)

    fun plan(song: Song, active: Collection<String>, matching: Boolean, plugins: List<Plugin>): Plan {
        val origin = MixRank.source(song)
        val none = Plan(emptyList(), emptyList(), emptySet())
        if (!song.cloud || origin !in nativeSources || origin !in active || plugins.isEmpty()) return none
        val direct = plugins.filter { it.supports(origin) }
        if (!matching || song.duration <= 0L || song.title.isBlank() || song.artist.isBlank() || song.album.isBlank())
            return Plan(direct, emptyList(), emptySet())
        val originCode = FusionScript.sourcePlatform(origin)
        val targets = active.filterTo(linkedSetOf()) { id ->
            id != origin && id in nativeSources && FusionScript.sourcePlatform(id) != originCode &&
                plugins.any { it.supports(id) }
        }
        val other = plugins.filter { plugin -> targets.any(plugin::supports) }
        return Plan(direct, other, targets, plugins.filter { it in direct || it in other }.distinctBy { it.id })
    }

    private fun current(app: AuraApplication, song: Song): Plan = plan(song,
        if (!app.settings.value.cloudDisabled) app.settings.value.activePlatforms else emptyList(),
        app.getSharedPreferences("fusion.tools", 0).getBoolean("match", true), FusionScript.playbackPlugins(app))

    fun count(app: AuraApplication, song: Song) = current(app, song).count
    private val recordings = TierWindow<List<Song>>()
    private fun cacheKey(song: Song, plan: Plan) = TierWindow.Key(song.key, song.duration,
        plan.targets.sorted().joinToString(","), listOf(song.title, song.artist, song.album).joinToString("\u0000"))

    // Never substitute a different edition just because it arrived first. Apply the same album,
    // artist, version and duration checks used by the download path before consulting any adapter.
    fun exact(song: Song, hits: List<Song>, targets: Set<String>): List<Song> =
        FusionSearch.downloadRows(song, hits, targets + MixRank.source(song))
            .filter { MixRank.source(it) in targets }
            .distinctBy { FusionScript.sourcePlatform(MixRank.source(it)) }

    fun ordered(plan: Plan, rows: List<Song>, skip: Set<String>): List<Pair<Plugin, List<Song>>> =
        plan.other.filterNot { it.tag in skip }.mapNotNull { plugin ->
            val tracks = rows.filter { MixRank.source(it) in plan.targets && plugin.supports(MixRank.source(it)) }
            if (tracks.isEmpty()) null else plugin to tracks
        }

    fun cachedRows(song:Song,plan:Plan):List<Song> =
        recordings.hit(cacheKey(song,plan),elapsedRealtime()).orEmpty()

    fun warm(app: AuraApplication, song: Song): Hit? {
        val plan = current(app, song)
        val first = plan.ordered.firstOrNull() ?: return null
        if (first in plan.direct) {
            FusionScript.warmInput(app, song)?.takeIf { it.provider == first.tag }?.let { return Hit(song, it) }
        }
        if (first !in plan.other) return null
        val rows = recordings.hit(cacheKey(song, plan), elapsedRealtime()) ?: return null
        for (row in rows) {
            if (!first.supports(MixRank.source(row))) continue
            val stream = FusionScript.warmInput(app, row, song) ?: continue
            if (stream.provider == first.tag) return Hit(row, stream)
        }
        return null
    }

    // The previous catalogue is evidence of a recording, not a constraint on later adapters.
    // An early hit cancels other in-flight searches. Mark only observed providers in that case.
    internal class Lookup(private val song: Song, private val plan: Plan, seed: List<Song>) {
        var rows = exact(song, seed, plan.targets)
            private set
        private val exhausted = mutableSetOf<String>()

        fun tracks(plugin: Plugin) = rows.filter { plugin.supports(MixRank.source(it)) }

        fun missing(plugin: Plugin): Set<String> {
            if (tracks(plugin).isNotEmpty()) return emptySet()
            return untried(plugin)
        }
        fun untried(plugin:Plugin):Set<String> {
            val seen=tracks(plugin).mapTo(mutableSetOf()) { MixRank.source(it) }
            return plan.targets.filterTo(linkedSetOf()) { it !in exhausted && it !in seen && plugin.supports(it) }
        }

        fun accept(requested: Set<String>, hits: List<Song>) {
            val verified = exact(song, hits, requested.intersect(plan.targets))
            if (verified.isEmpty()) exhausted.addAll(requested)
            else rows = exact(song, rows + verified, plan.targets)
        }
    }

    private suspend fun discover(app: AuraApplication, song: Song, plan: Plan, targets: Set<String>,
                                 budgetMs: Long): List<Song> = supervisorScope {
        val batches = Channel<List<Song>>(Channel.UNLIMITED)
        val search = launch {
            try {
                val queries = (Recording.queries(song) + listOfNotNull(FusionSearch.downloadAlbumQuery(song))).distinct()
                for ((index, query) in queries.withIndex()) {
                    ensureActive()
                    if (index > 0 && current(app, song) != plan) break
                    withTimeoutOrNull(if (index == 0) 1300L else 950L) {
                        FusionSearch.findCatalogues(app, query, song, independentOnly = true, targets = targets) { rows ->
                            batches.trySend(rows)
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { MusicSourceLog.resolve("catalogue lookup failed type=" + e.javaClass.simpleName) }
            finally { batches.close() }
        }
        var rows = emptyList<Song>()
        try {
            withTimeoutOrNull(budgetMs) {
                for (batch in batches) {
                    rows = exact(song, rows + batch, targets)
                    if (rows.any { !it.vip }) break
                }
            }
        } finally { search.cancel(); batches.cancel() }
        rows
    }

    /** Catalogue searches may overlap. Script calls are serialized in the user's enabled order. */
    suspend fun resolve(app: AuraApplication, song: Song, policy: RoutePolicy, budgetMs: Long,
                        skip: Set<String> = emptySet(), excludeDigest: String? = null,
                        prior: Song = song, preload: Boolean = false): Hit? = withContext(Dispatchers.IO) {
        val plan = current(app, song)
        if (plan.count == 0 || budgetMs <= 0L || (preload && !FusionScript.canWarm(app))) return@withContext null
        val end = elapsedRealtime() + budgetMs
        val quality = FusionScript.automaticQuality(app, song)
        val goal = ListeningGoal.get(app)
        fun valid() = goal == ListeningGoal.get(app) && policy == RoutePolicy.get(app) && current(app, song) == plan &&
            FusionScript.automaticQuality(app, song) == quality &&
            (!preload || !NetworkTrafficPolicy.isMetered(app))
        if (!valid()) return@withContext null
        if (skip.isEmpty() && excludeDigest == null) warm(app, song)?.let { return@withContext it }
        if (plan.other.isEmpty() && goal!=ListeningGoal.QUALITY) {
            val stream = FusionScript.resolve(app, song, skip, budgetMs = end - elapsedRealtime(),
                excludeDigest = excludeDigest,exactTier=goal==ListeningGoal.EXACT,preload=preload) ?: return@withContext null
            ensureActive()
            return@withContext if (valid()) Hit(song, stream) else null
        }
        // Preserve the enabled order within each tier, including a single plugin with many platforms.
        val choices = plan.ordered.filterNot { it.tag in skip }
        if (choices.isEmpty() || !valid()) return@withContext null
        val key = cacheKey(song, plan)
        val learned = choices.mapNotNull { SourceHealth.live.last(it.id,song) }
        val seed = learned + recordings.hit(key, elapsedRealtime()).orEmpty() + listOfNotNull(prior.takeIf { it.key != song.key })
        val lookup = Lookup(song, plan, seed)
        val sources = FusionScript.orderedSources(app).filter { it.ready }.associateBy { it.key }
        val tried = linkedSetOf<String>()
        // A degraded hit must not hide a target-tier recording on another allowed platform.
        val platforms=(plan.targets+MixRank.source(song)).mapNotNull(FusionScript::sourcePlatform).toSet()
        val ids=choices.mapTo(hashSetOf()){it.id}
        val records=MusicSourceController.get(app).state().enabledRecords.filter { it.id in ids }.associateBy { it.id }
        val levels=records.values.flatMap { it.capabilities.filterKeys(platforms::contains).values }
        val declared=if(levels.any { it.isEmpty() }) emptySet() else
            levels.flatten().mapNotNullTo(hashSetOf()) { SourceQuality.codeRank(it.code) }.apply {
                if(levels.any { MusicQuality.FLAC24BIT in it || MusicQuality.HIRES in it })
                    add(btm.m.auraplayer.playback.StreamQuality.LOSSLESS.ordinal)
            }
        // "Follow" is not a separate network cap. Respect an explicit ceiling for all
        // passes, including source-only encodings of the same lossless recording.
        val ceiling=quality.cap
        val passes=PlaybackSelection.requestPasses(quality.target,goal.passes(quality.target,declared,ceiling))
        MusicSourceLog.resolve("input plan goal=$goal policy=$policy preload=$preload requested=" +
            quality.target.level + " tiers=" + passes.joinToString(",") { it.level })
        val held = mutableSetOf<String>()
        val exact=goal!=ListeningGoal.SPEED
        for ((round,tier) in passes.withIndex()) {
            val request=PlaybackSelection.sourceTier(tier) ?: continue
            fun supports(plugin:Plugin,provider:String):Boolean {
                val platform=FusionScript.sourcePlatform(provider) ?: return false
                if(platform !in plugin.platforms)return false
                if (!exact) return true
                val offered=records[plugin.id]?.qualitiesFor(platform)?.toList() ?: return false
                return offered.isEmpty() || PlaybackSelection.playbackCodes(request,offered,true,false,
                    ceiling?.ordinal,true).isNotEmpty()
            }
            val capable=choices.filter { p -> supports(p,MixRank.source(song)) || plan.targets.any { supports(p,it) } }
            val later=passes.drop(round+1)
            val reserve=minOf(budgetMs/2,later.sumOf { when (it) {
                btm.m.auraplayer.playback.StreamQuality.LOSSLESS -> 2700L
                btm.m.auraplayer.playback.StreamQuality.HIRES -> 1800L
                else -> 500L
            } })
            val stageEnd=end-reserve
            for ((index, plugin) in capable.withIndex()) {
                if(plugin.tag in held) continue
                ensureActive()
                val source = sources[plugin.id] ?: continue
                val start = elapsedRealtime()
                val window = if (preload) minOf(3600L, stageEnd - start)
                    else sourceWindowMs(stageEnd - start, capable.size - index)
                if (!valid()) return@withContext null
                if(window < (if(preload) 1400L else 250L)) break
                val until = start + window
                var unavailable = false
                val triedRows=mutableSetOf<String>()
                suspend fun tryTrack(track: Song, left: Long): Hit? {
                    currentCoroutineContext().ensureActive()
                    if (left < (if(preload) 1400L else 250L) || !supports(plugin,MixRank.source(track)) ||
                        !valid() || !triedRows.add(track.key)) return null
                    MusicSourceLog.resolve("input attempt id=" + plugin.id + " provider=" + MixRank.source(track) +
                        " origin=" + MixRank.source(song) + " budgetMs=" + left)
                    val stream = FusionScript.resolve(app, track, only = source, origin = song,
                        budgetMs=left,excludeDigest=excludeDigest,exactTier=exact,passTier=tier,preload=preload,
                        onUnavailable = { unavailable = true; held+=plugin.tag },
                        onAttempt = { tried += plugin.tag }) ?: return null
                    currentCoroutineContext().ensureActive()
                    if (!valid() || stream.provider != plugin.tag) return null
                    return Hit(track, stream.copy(sourceAttempts = tried.toList()))
                }
                val proven=SourceHealth.live.last(plugin.id,song)?.let { priorHit ->
                    lookup.tracks(plugin).firstOrNull { it.key==priorHit.key }
                }
                if(proven!=null) {
                    tryTrack(proven,minOf(1800L,until-elapsedRealtime()))?.let { return@withContext it }
                    if(unavailable) continue
                }
                if (plugin in plan.direct) {
                    val reserve = if (choices.size == 1 && plugin in plan.other && !preload)
                        minOf(window / 3, 3500L) else 0L
                    tryTrack(song, until - elapsedRealtime() - reserve)?.let { return@withContext it }
                    ensureActive()
                    if (!valid()) return@withContext null
                }
                if (plugin !in plan.other || unavailable || plan.targets.none { supports(plugin,it) }) continue
                // A remembered or the first matching recording can itself be unavailable.
                // Give previously unseen catalogues a bounded chance before lowering the tier.
                suspend fun available():Hit? {
                    for (track in lookup.tracks(plugin).sortedBy {
                        SourceHealth.live.healthyOrder(plugin.id,FusionScript.platform(it))
                    }) {
                        if(unavailable || until-elapsedRealtime()<250L)break
                        tryTrack(track,until-elapsedRealtime())?.let { return it }
                        currentCoroutineContext().ensureActive()
                        if(!valid())return null
                    }
                    return null
                }
                available()?.let { return@withContext it }
                if(unavailable)continue
                var missing=lookup.untried(plugin)
                repeat(2) {
                    val remaining=until-elapsedRealtime()
                    if(missing.isEmpty() || remaining<650L || unavailable) return@repeat
                    val searchMs=minOf(3150L,(end-elapsedRealtime())/2,remaining-300L)
                    val hits=discover(app,song,plan,missing,searchMs)
                    ensureActive()
                    if(!valid())return@withContext null
                    lookup.accept(missing,hits)
                    if(hits.isNotEmpty())recordings.remember(key,lookup.rows,elapsedRealtime())
                    MusicSourceLog.resolve("crossInput origin="+MixRank.source(song)+" targets="+missing.size+
                        " matched="+hits.size+" plugins="+choices.size+" preload="+preload+
                        " elapsedMs="+(budgetMs-(end-elapsedRealtime())))
                    available()?.let { return@withContext it }
                    missing=lookup.untried(plugin)
                }
            }
        }
        null
    }
}

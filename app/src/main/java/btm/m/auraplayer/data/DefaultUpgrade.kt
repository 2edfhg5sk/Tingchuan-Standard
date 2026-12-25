@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package btm.m.auraplayer.data

import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.playback.*
import kotlinx.coroutines.*

/** Effects are not a bitrate ladder. Never label an ordinary FLAC as an effect. */
internal object DefaultUpgrade {
    fun goal(target: StreamQuality) =
        if (target <= StreamQuality.HIRES) target.ordinal else StreamQuality.LOSSLESS.ordinal

    // A low or uncertain VBR estimate on an already playing fallback is not a reason
    // to replace it with another unverified "standard" file and seek twice.
    // Manual quality changes and retries after an actual playback error are independent.
    fun shouldAutoProbe(base: Int, target: StreamQuality, temporary: Boolean): Boolean =
        (base < goal(target) || (!temporary && base==StreamQuality.LOSSLESS.ordinal &&
            target>StreamQuality.HIRES && PlaybackSelection.sourceTier(target)!=null)) &&
            !(temporary && target == StreamQuality.STANDARD)

    fun rank(info: StreamInfo): Int? {
        if (info.isTrial) return null
        val declared = StreamQuality.entries.firstOrNull { it.level == info.level }
        if (declared != null && declared > StreamQuality.HIRES) return null
        val audio = AudioDetails(info.codec, info.sampleRate, info.bits, info.bitrate)
        SourceQuality.measured(audio)?.let { return it.ordinal }
        if (audio.bitrate > 0 && audio.codec in setOf("MP3","AAC","Vorbis","Opus")) return -1
        return declared?.ordinal
    }

    fun improves(base: Int, candidate: Int?, target: StreamQuality): Boolean =
        candidate != null && candidate > base && candidate <= goal(target)

    // A preference is not a data cap. LX and MusicFree lack a 192k tier:
    // keep the same nearest-tier tie break as an explicit user selection.
    // Never trade an already adequate original stream for a lower one.
    fun closer(base: Int, candidate: Int?, target: StreamQuality, cap: StreamQuality? = null): Boolean =
        candidate != null && candidate in 0..StreamQuality.HIRES.ordinal &&
            (cap == null || candidate <= cap.ordinal) &&
            distance(candidate, target) < distance(base, target)

    // A user can request a lower tier. Only reject a replacement that is no
    // closer than the verified, full stream currently playing.
    fun keepPlaying(base: Int?, candidate: Int?, target: StreamQuality): Boolean =
        base != null && base >= 0 && target <= StreamQuality.HIRES &&
            !closer(base, candidate, target)

    fun bestSource(rank: Int?, target: StreamQuality): Boolean =
        rank == goal(target) || (target == StreamQuality.HIGHER && rank == StreamQuality.HIGH.ordinal)

    data class Pick(val track: Song, val media: Song, val code: String, val rank: Int, val bits:Int=0, val expiry:Long=0L)

    // Preflight only the platform's own entitled stream, at the same preference the
    // service will use when it opens that platform. Never cache or forward its URL.
    private suspend fun official(m: AuraViewModel, track: Song, target: StreamQuality, base: Int): Pick? {
        if (!track.isQq && !track.netease) return null
        val requested = if (track.isQq) m.qqQuality else m.neteaseQuality
        if (!improves(base, requested.ordinal, target)) return null
        val service=PlaybackService.activeInstance ?: return null
        val uri=android.net.Uri.parse(track.uri)
        if(uri.scheme!="aura" || uri.host!=(if(track.isQq) "qqmusic" else "netease"))return null
        // Resolve through the same account and cache scoped reader as playback. A preview
        // or a returned quality label cannot replace the full recording already playing.
        val item=androidx.media3.common.MediaItem.fromUri(uri)
        val sample=QueueProbe.inspect(m.app,item,track,false,service::newUpgradeSource) ?: return null
        val rank=sample.rank ?: return null
        return if(improves(base,rank,target)) Pick(track,track,"",rank,sample.details.bits) else null
    }

    internal fun distance(rank: Int, target: StreamQuality): Int {
        val wanted = goal(target)
        return kotlin.math.abs(wanted - rank) * 10 + SourceQuality.tieRank(wanted, rank)
    }

    // Being the previous recording does not give a plugin priority. Keep its
    // verified ID as a candidate within the turn of every compatible adapter.
    internal fun tracksFor(plugin: PlaybackInputs.Plugin, song: Song, previous: Song?,
                           rows: List<Song>, active: Collection<String>, cross: Boolean,
                           independent: Boolean): List<Song> {
        val origin = MixRank.source(song)
        val known = listOfNotNull(previous?.takeIf { it.key != song.key })
        val other = if (cross) {
            val seed = known + rows
            PlaybackInputs.exact(song,seed,active.toSet()-origin) + FusionSearch.playbackCandidates(song,seed,emptySet())
        } else emptyList()
        return (listOfNotNull(song.takeUnless { independent }) + other)
            .filter { row ->
                val provider = MixRank.source(row)
                row.cloud && provider in active && plugin.supports(provider) && (!independent || provider != origin)
            }.distinctBy { it.key }
    }

    private suspend fun choose(m: AuraViewModel, song: Song, target: StreamQuality, previous: Song?,
                               base: Int?, independent: Boolean, enabled: () -> Boolean,
                               manual: Boolean = false, except:ReturnRoutes.Route?=null,
                               excludeDigest:String?=null, require24Bit:Boolean=false): Pick? = supervisorScope {
        val policy = RoutePolicy.get(m.app)
        val active = m.settings.value.activePlatforms.toSet()
        val cross = FusionSearch.matching(m, song)
        val plugins = FusionScript.playbackPlugins(m.app)
        val plan = PlaybackInputs.plan(song, active, cross, plugins)
        val choices = plan.ordered.filter { !independent || it in plan.other }
        val records = MusicSourceController.get(m.app).state().enabledRecords.associateBy { it.id }
        val goal = ListeningGoal.get(m.app)
        fun ceiling() = if (NetworkTrafficPolicy.isMetered(m.app)) PlaybackPreferences(m.app).cellularQuality else null
        val cap = ceiling()
        val rematch = except != null
        val passes = PlaybackSelection.passes(target,base,manual,rematch,goal,cap)
        MusicSourceLog.resolve("upgrade plan manual=$manual goal=$goal target=${target.level} base=$base " +
            "tiers=" + passes.joinToString(",") { if(require24Bit) "flac24bit" else it.level })
        val budget = if (manual) 14000L else 18000L
        fun now() = android.os.SystemClock.elapsedRealtime()
        val end = now() + budget
        var best: Pick? = null
        fun valid() = enabled() && m.cloudEnabled && m.settings.value.activePlatforms.toSet() == active &&
            policy == RoutePolicy.get(m.app) && cross == FusionSearch.matching(m,song) &&
            plugins == FusionScript.playbackPlugins(m.app) && goal==ListeningGoal.get(m.app) && ceiling()==cap
        if (!valid() || MixRank.source(song) !in active || (!manual && !cross) || passes.isEmpty()) return@supervisorScope null
        val cached = PlaybackInputs.cachedRows(song,plan)
        val catalogue = async(start=CoroutineStart.LAZY) {
            if (!cross) return@async emptyList<Song>()
            try {
                FusionSearch.qualityRows(m,song,plan.targets,::valid)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        }
        try {
            withTimeoutOrNull(budget) {
                for ((round,tier) in passes.withIndex()) {
                    val requested = if(require24Bit) MusicQuality.FLAC24BIT else PlaybackSelection.sourceTier(tier) ?: continue
                    fun supports(plugin: PlaybackInputs.Plugin, provider:String):Boolean {
                        val platform=FusionScript.sourcePlatform(provider) ?:return false
                        if (platform !in plugin.platforms) return false
                        val declared=records[plugin.id]?.qualitiesFor(platform) ?: return false
                        return declared.isEmpty() || PlaybackSelection.playbackCodes(requested,declared.toList(),true,
                            false,cap?.ordinal,tier==StreamQuality.LOSSLESS && !require24Bit).isNotEmpty()
                    }
                    val capable=choices.filter { plugin ->
                        (!independent && supports(plugin,MixRank.source(song))) || plan.targets.any { supports(plugin,it) }
                    }
                    // Keep enough time for a real FLAC request and probe even when a master
                    // is advertised by many sources or a previous tier times out.
                    val later=passes.drop(round+1)
                    val reserved=if (target>=StreamQuality.LOSSLESS) minOf(budget/2,later.sumOf {
                        if(it==StreamQuality.LOSSLESS) 4300L else if (it==StreamQuality.HIRES) 3400L else 650L
                    }) else minOf(3000L,later.size*1200L)
                    if(capable.isEmpty())continue
                    if (capable.any { it in plan.other } && cached.isEmpty() && previous==null) {
                        // Search in parallel with direct resolution. With no direct candidate,
                        // do not charge the entire search to the first plugin's time budget.
                        catalogue.start()
                        if(capable.none { supports(it,MixRank.source(song)) })catalogue.await()
                    }
                    for ((index,plugin) in capable.withIndex()) {
                        ensureActive()
                        if (!valid()) return@withTimeoutOrNull
                        val remaining=end-reserved-now()
                        if (remaining < 450L) break
                        val turn=if (index==capable.lastIndex) remaining else
                            (remaining/(capable.size-index)).coerceIn(2400L,8000L).coerceAtMost(remaining)
                        val until=now()+turn
                        val proven=SourceHealth.live.last(plugin.id,song)
                        val known=listOfNotNull(proven)+cached
                        val tried=hashSetOf<String>()
                        val other=plugin in plan.other && plan.targets.any { supports(plugin,it) }
                        suspend fun probe(rows:List<Song>, more:Boolean):Boolean {
                            val tracks=tracksFor(plugin,song,previous,rows,active,cross,independent)
                                .filter { row -> supports(plugin,MixRank.source(row)) && row.key !in tried &&
                                    !(except?.tag==plugin.tag && except.source.key==row.key) &&
                                    SourceHealth.live.accepted(plugin.id,song,row) }
                                .sortedWith(compareBy<Song> { it.key!=proven?.key }
                                    .thenBy { SourceHealth.live.healthyOrder(plugin.id,FusionScript.platform(it)) }
                                    .thenBy { it.vip })
                            for ((position,track) in tracks.withIndex()) {
                                val left=until-now()
                                if (left < 450L || !valid()) return false
                                if(!tried.add(track.key)) continue
                                val window=PlaybackSelection.window(left,tracks.size-position+if(more) 1 else 0)
                                val provider=MixRank.source(track)
                                AppJournal.record(AppEvent.MATCH_INPUT,provider)
                                val hit=withTimeoutOrNull(window) {
                                    FusionScript.nearestPlayback(m.app,track,tier,plugin.id,window,song,excludeDigest,require24Bit) { measured, bits ->
                                        PlaybackSelection.confirmedPass(tier,measured) &&
                                            PlaybackSelection.accepts(target,measured,base,manual,rematch,goal==ListeningGoal.EXACT,cap,require24Bit,bits) &&
                                            (best==null || DefaultUpgrade.closer(best!!.rank,measured,target,cap))
                                    }
                                }
                                ensureActive()
                                AppJournal.record(if(hit==null) AppEvent.MATCH_MISS else AppEvent.MATCH_AUDIO,provider)
                                if (!valid()) return false
                                if (hit==null || hit.song.provider!=plugin.tag || hit.measuredRank==null) continue
                                best=Pick(track,hit.song,hit.code,hit.measuredRank,hit.bits,hit.expiresAt)
                                if (target>StreamQuality.HIRES || bestSource(hit.measuredRank,target) ||
                                    (target>=StreamQuality.LOSSLESS && hit.measuredRank>=target.ordinal) ||
                                    goal==ListeningGoal.SPEED) return true
                            }
                            return false
                        }
                        if (probe(known,other)) return@withTimeoutOrNull
                        if (!other || !valid() || until-now()<450L) continue
                        val rows=withTimeoutOrNull(minOf(4000L,until-now()-400L)) { catalogue.await() }.orEmpty()
                        if (probe(known+rows,false)) return@withTimeoutOrNull
                    }
                    if(best!=null && best!!.rank==tier.ordinal)break
                }
                if (!policy.allowsPlatform || manual || !cross || !valid() || target>StreamQuality.HIRES) return@withTimeoutOrNull
                // Only use official alternatives through the existing account-aware resolver.
                for (track in catalogue.await().filter { it.netease || it.isQq }) {
                    if (!valid()) break
                    if (MixRank.source(track) !in active ||
                        (independent && MixRank.source(track)==MixRank.source(song))) continue
                    try {
                        val pick=withTimeoutOrNull(2500L) { official(m,track,target,best?.rank ?: requireNotNull(base)) }
                        if(pick!=null && PlaybackSelection.accepts(target,pick.rank,base,false,false,goal==ListeningGoal.EXACT,cap)) best=pick
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                    if (bestSource(best?.rank,target)) break
                }
            }
        } finally { catalogue.cancel() }
        best?.takeIf { valid() && (it.expiry<=0L || it.expiry>System.currentTimeMillis()) }
    }

    suspend fun manual(m: AuraViewModel, song: Song, target: StreamQuality,
                       previous: Song?,except:ReturnRoutes.Route?=null,excludeDigest:String?=null,
                       base:Int?=null,require24Bit:Boolean=false): Pick? =
        choose(m,song,target,previous,base,except?.denied==true,{true},true,except,excludeDigest,require24Bit)

    suspend fun find(m: AuraViewModel, song: Song, target: StreamQuality, base: Int,
                     sourceTrack: Song?, independent: Boolean, enabled: () -> Boolean): Pick? =
        choose(m,song,target,sourceTrack,base,independent,enabled)
}

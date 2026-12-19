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
        base < goal(target) && !(temporary && target == StreamQuality.STANDARD)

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

    data class Pick(val track: Song, val media: Song, val code: String, val rank: Int)

    // Preflight only the platform's own entitled stream, at the same preference the
    // service will use when it opens that platform. Never cache or forward its URL.
    private suspend fun official(m: AuraViewModel, track: Song, target: StreamQuality, base: Int): Pick? {
        if (!track.isQq && !track.netease) return null
        val requested = if (track.isQq) m.qqQuality else m.neteaseQuality
        if (!improves(base, requested.ordinal, target)) return null
        return withContext(Dispatchers.IO) {
            runInterruptible {
                if (track.isQq) m.app.qq.resolveBlocking(track.qqMid(), requested.level)
                else m.app.api.resolveBlocking(track.id, requested.level)
                val rank = PlaybackStreams.forSong(track)?.let(::rank) ?: return@runInterruptible null
                if (improves(base, rank, target)) Pick(track, track, "", rank) else null
            }
        }
    }

    // Keep an approximate hit while trying an exact tier on another enabled service.
    // A slow source or platform must not consume the entire request.
    suspend fun manual(m: AuraViewModel, song: Song, target: StreamQuality,
                       previous: Song?, active: String?): Pick? = supervisorScope {
        var best: Pick? = null
        // The script renderer is serial. Give each service a short first
        // turn, then rotate back for slow sources without losing a valid hit.
        val rotate=(song.provider==KW || song.provider==QS || song.provider==KG || song.provider==BD || song.isQq) && !song.vip && FusionSearch.matching(m,song)
        // Outcome keys are scoped to the platform and level. Snapshot once per manual choice.
        val history=mutableMapOf<String,Boolean>()
        fun recent(track:Song)=history.getOrPut(MixRank.source(track)) { FusionScript.recentQuality(m.app,track,target) }
        val seen = mutableSetOf<String>()
        val retry = mutableListOf<Song>()
        suspend fun probe(track: Song, secondPass:Boolean=false) {
            val provider = MixRank.source(track)
            if (!seen.add(track.key) || provider !in m.settings.value.activePlatforms ||
                (track.key != song.key && !FusionSearch.matching(m, song))) return
            AppJournal.record(AppEvent.MATCH_INPUT, provider)
            val fast=rotate && !secondPass
            val window=when {
                !fast -> 4750L
                recent(track) -> 2600L
                FusionScript.hasDeclaredInput(m.app,track) -> 1950L
                else -> 1050L // unknown adapters still get the normal second pass
            }
            val hit = withTimeoutOrNull(window+450L) {
                FusionScript.nearestPlayback(m.app,track,target,active,passMs=window,origin=song)
            }
            if(fast && !bestSource(hit?.rank,target))retry+=track
            AppJournal.record(if (hit == null) AppEvent.MATCH_MISS else AppEvent.MATCH_AUDIO, provider)
            if (hit == null) return
            val rank = hit.rank
            if (best == null || distance(rank,target) < distance(best!!.rank,target))
                best = Pick(track,hit.song,hit.code,rank)
        }
        val first = listOfNotNull(previous,song).distinctBy { it.key }
        val defer = rotate && RoutePolicy.get(m.app)==RoutePolicy.SMART && first.none { recent(it) }
        val firstReady=CompletableDeferred<Song?>()
        val notify:((Song)->Unit)?=if(!defer)null else { row ->
            if (!firstReady.isCompleted && recent(row)) firstReady.complete(row)
        }
        val others = async {
            try { FusionSearch.qualityRows(m,song,onReady=notify) }
            finally { firstReady.complete(null) }
        }
        try {
            // Keep the current stream playing and end an unsuccessful interactive
            // request promptly. Automatic upgrades keep their independent budget.
            withTimeoutOrNull(if(rotate) 4850L else 18000L) {
                if(defer) {
                    val proven=withTimeoutOrNull(650L) { firstReady.await() }
                    if(proven!=null) {
                        probe(proven)
                        if(bestSource(best?.rank,target))return@withTimeoutOrNull
                    }
                }
                for (track in first) {
                    probe(track)
                    if (bestSource(best?.rank, target)) return@withTimeoutOrNull
                }
                suspend fun tryAlternatives() {
                    if(defer) {
                        val early=withTimeoutOrNull(400L) { firstReady.await() }
                        if(early!=null) {
                            probe(early)
                            if(bestSource(best?.rank,target))return
                        }
                    }
                    val rows=others.await()
                    // Prefer a public alternative with an enabled adapter before
                    // spending a second turn on an unavailable guest catalogue.
                    for (track in rows.sortedBy { row ->
                        if (!rotate) 0 else if (recent(row)) -1 else if (!row.vip && FusionScript.hasInput(m.app,
                            listOf(MixRank.source(row)),includeGeneric=false)) 0 else 1
                    }) {
                        probe(track)
                        if (bestSource(best?.rank, target)) return
                    }
                    if(rotate && !bestSource(best?.rank,target)) {
                        seen.clear()
                        for(track in retry) {
                            probe(track,secondPass=true)
                            if(bestSource(best?.rank,target))return
                        }
                    }
                }
                if (best==null) tryAlternatives()
                else withTimeoutOrNull(if (rotate) 5200L else 2700L) { tryAlternatives() }
            }
        } finally { others.cancel() }
        best
    }

    internal fun distance(rank: Int, target: StreamQuality): Int {
        val wanted = goal(target)
        val tie = if (wanted == 1) -rank else rank
        return kotlin.math.abs(wanted - rank) * 10 + tie
    }

    suspend fun find(m: AuraViewModel, song: Song, target: StreamQuality, base: Int,
                     sourceTrack: Song?, independent: Boolean, enabled: () -> Boolean): Pick? = supervisorScope {
        var best: Pick? = null
        fun accept(pick: Pick?) {
            if (pick == null) return
            val cap = if (NetworkTrafficPolicy.isMetered(m.app)) PlaybackPreferences(m.app).cellularQuality else null
            if (closer(best?.rank ?: base, pick.rank, target, cap)) best = pick
        }
        if (!FusionSearch.matching(m, song)) return@supervisorScope null
        fun allowed(track: Song) = !independent || MixRank.source(track) != MixRank.source(song)
        suspend fun source(track: Song) {
            if (!allowed(track)) return
            if (!FusionSearch.matching(m, song) || !enabled() || MixRank.source(track) !in m.settings.value.activePlatforms) return
            val floor = best?.rank ?: base
            AppJournal.record(AppEvent.MATCH_INPUT, MixRank.source(track))
            val match = withTimeoutOrNull(5200L) {
                FusionScript.nearestPlayback(m.app, track, target, null, floor,origin=song)
            }
            AppJournal.record(if (match == null) AppEvent.MATCH_MISS else AppEvent.MATCH_AUDIO, MixRank.source(track))
            if (match == null) return
            val rank = match.rank
            accept(Pick(track, match.song, match.code, rank))
        }
        val others = async { FusionSearch.qualityRows(m, song) }
        try {
            withTimeoutOrNull(18000L) {
                val initial = listOfNotNull(sourceTrack, song).distinctBy { it.key }.filter(::allowed)
                for (track in initial) {
                    source(track)
                    if (bestSource(best?.rank, target)) return@withTimeoutOrNull
                }
                val rows = others.await().filter(::allowed)
                for (track in rows.filter { it.netease || it.isQq }) {
                    if (!enabled() || !FusionSearch.matching(m, song)) break
                    try { accept(withTimeoutOrNull(2500) { official(m, track, target, best?.rank ?: base) }) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { /* continue */ }
                    if (bestSource(best?.rank, target)) return@withTimeoutOrNull
                }
                for (track in rows.filterNot { row -> initial.any { it.key == row.key } }.take(3)) {
                    source(track)
                    if (bestSource(best?.rank, target)) break
                }
            }
        } finally { others.cancel() }
        best?.takeIf { FusionSearch.matching(m, song) }
    }
}

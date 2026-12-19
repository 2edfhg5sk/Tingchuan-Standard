package btm.m.auraplayer.data

import btm.m.auraplayer.AuraViewModel
import kotlinx.coroutines.*

internal enum class ProbeState { PASSED, ALTERNATIVE, FAILED, UNSUPPORTED, SKIPPED }
internal data class TrackProbe(val state:ProbeState, val message:String, val cross:Boolean=false, val retryMatch:Boolean=false) {
    val accepted get()=state==ProbeState.PASSED || state==ProbeState.ALTERNATIVE
    // Only retry a missing recording. Never fan out a policy, network or account error.
    fun canTryOtherCatalog() = state==ProbeState.UNSUPPORTED || (state==ProbeState.FAILED && retryMatch)
    companion object {
        fun summary(rows:List<TrackProbe>, total:Int):String {
            val counts=rows.groupingBy { it.state }.eachCount()
            fun count(s:ProbeState)=counts[s] ?: 0
            val pass=count(ProbeState.PASSED)
            val alt=count(ProbeState.ALTERNATIVE)
            val missing=count(ProbeState.UNSUPPORTED)
            val skipped=count(ProbeState.SKIPPED)
            val failed=count(ProbeState.FAILED)
            val cross=rows.count { it.cross && it.accepted }
            return "已处理 "+rows.size+"/"+total+" · 通过 "+pass+" · 备选 "+alt+
                " · 失败 "+failed+" · 平台不符 "+missing+" · 跳过 "+skipped+
                (if(cross>0)"（通过或备选中跨平台 "+cross+"）" else "")
        }
    }
}

// Keep successful matches if the second search times out. A batch never searches per script.
internal class ProbeMatches {
    private val found = linkedMapOf<String, Song>()
    private var complete = false
    suspend fun collect(
        queries: List<String>, platforms: Set<String>,
        search: suspend (String, Set<String>) -> List<Song>
    ): List<Song> {
        if (!complete) {
            for (query in queries.distinct().take(2)) {
                val missing = platforms - found.keys
                if (missing.isEmpty()) break
                for (candidate in search(query, missing)) {
                    val id = MixRank.source(candidate)
                    if (id in missing) found.putIfAbsent(id, candidate)
                }
            }
            complete = true
        }
        return found.filterKeys { it in platforms }.values.toList()
    }
}

internal class TrackProbeSession(private val m: AuraViewModel, private val song: Song) {
    private val matches = ProbeMatches()
    private fun active() = m.cloudEnabled && m.current?.key == song.key
    private fun allowed() = active() && song.cloud && FusionSearch.matching(m, song)

    suspend fun run(source: FusionScript.Source): TrackProbe {
        if (!active()) throw CancellationException("Track changed")
        val direct = FusionScript.probe(m.app, song, source)
        if (!direct.canTryOtherCatalog() || !allowed() || source.kind=="MusicFree") return direct
        val platforms = m.settings.value.activePlatforms.toSet() - MixRank.source(song)
        val rows = matches.collect(Recording.queries(song), platforms) { query, targets ->
            if (!allowed()) return@collect emptyList()
            val active = targets.intersect(m.settings.value.activePlatforms.toSet())
            withTimeoutOrNull(4900L) {
                val hits = FusionSearch.find(m, query, song, independentOnly = true, targets = active)
                withContext(Dispatchers.Default) {
                    FusionSearch.playbackCandidates(song, hits.map { it.second }, emptySet())
                        .filter { it.cloud && MixRank.source(it) in active }
                }
            }.orEmpty()
        }
        var previous: TrackProbe? = null
        for (other in rows.filter { FusionScript.compatible(m.app, it, source) }.take(2)) {
            currentCoroutineContext().ensureActive()
            if (!allowed()) return direct
            if (MixRank.source(other) !in m.settings.value.activePlatforms) continue
            val result = if (previous == null) FusionScript.probe(m.app, other, source, requestedFor = song)
                else withTimeoutOrNull(5000L) { FusionScript.probe(m.app, other, source, requestedFor = song) } ?: break
            if (!allowed() || MixRank.source(other) !in m.settings.value.activePlatforms) return direct
            val tagged = result.copy(message = "跨平台同版 · " + result.message, cross = true)
            if (result.accepted || !result.canTryOtherCatalog()) return tagged
            previous = tagged
        }
        return previous ?: direct.copy(message = direct.message + " · 未匹配到支持的同版录音")
    }
}

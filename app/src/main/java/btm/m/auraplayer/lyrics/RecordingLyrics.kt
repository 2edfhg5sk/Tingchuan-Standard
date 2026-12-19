// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import android.content.Context
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

/** A miss in the metadata catalogues isn't necessarily a miss on a duplicate release.
 * Look up the other release by its own ID. Never change the transport or queue. */
internal object RecordingLyrics {
    private val missing = Regex("""(?i)^(?:暂无歌词|歌词暂无|暂时没有歌词|暂无滚动歌词|未找到歌词|歌词加载失败|no lyrics(?: available)?)[。.！!…\s]*$""")
    fun placeholder(rows: List<LyricLine>) = rows.isNotEmpty() &&
        rows.all { it.text.isBlank() || missing.matches(it.text.trim()) }

    fun rank(original: Song, hits: List<Song>, enabled: Collection<String>): List<Song> =
        hits.asSequence().filter { it.cloud && it.key != original.key && MixRank.source(it) in enabled }
            .mapNotNull { row -> Recording.playbackScore(original,row)?.let { row to it } }
            .sortedWith(compareByDescending<Pair<Song,Int>> { MixRank.source(it.first) == MixRank.source(original) }
                .thenByDescending { it.second }).map { it.first }.distinctBy { it.key }.toList()

    private fun exact(c: Context, song: Song): List<LyricLine> {
        val id = song.uri.substringBefore('?').substringAfterLast('/')
        return when {
            song.netease && song.id > 0 -> NcmLyrics.lyricsOf(song.id.toString(), android.os.SystemClock.uptimeMillis())
                ?.let { LyricParse.withLineFallback(it.body,it.translation,it.roma,it.lineFallback) }
            song.isQq -> qqLyricId(song)?.let {
                QqLyrics.lyrics(LyricMatch.Candidate(it,song.title,song.artist,song.album,song.duration,null))
            }?.let { LyricParse.parse(it.body,it.translation,it.roma) }
            song.provider == KW && song.uri.startsWith("aura://catalog/kuwo/") ->
                id.toLongOrNull()?.takeIf { it>0 }?.let { KuwoLyrics.parse(id,KuwoLyrics.lyrics(it)) }
                    ?.let { LyricParse.parse(it.body,it.translation,it.roma) }
            song.provider == KG && song.uri.startsWith("aura://catalog/kugou/") ->
                WebLyrics.byRecordingHash(id,NcmLyrics.Query(song.title,song.artist,song.album,song.duration))
                    ?.let { LyricParse.parse(it.body) }
            song.provider == BD -> bodianLyricId(song)?.let { BodianClient.lyrics(c,it) }?.let(LyricParse::parse)
            song.provider == QS -> CatalogClient.publicSodaLines(song)
            else -> null
        }.orEmpty()
    }

    suspend fun recover(m:AuraViewModel, song:Song, alternate:Song?, preferred:String?):ResolvedLyrics? = supervisorScope {
        val origin = MixRank.source(song)
        fun enabled(id:String) = id in nativeSources && m.cloudEnabled &&
            origin in m.settings.value.activePlatforms && id in m.settings.value.activePlatforms &&
            (id==origin || m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true))
        if (!song.cloud || !enabled(origin) || song.title.isBlank() || song.artist.isBlank()) return@supervisorScope null
        val cross = m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
        val targets = nativeSources.filter(::enabled)
        val searched = mutableSetOf<String>()
        suspend fun byId(row:Song):ResolvedLyrics? {
            if (!enabled(MixRank.source(row)) || !searched.add(row.key)) return null
            val rows = try {
                withTimeoutOrNull(2200L) { runInterruptible(Dispatchers.IO) { exact(m.app,row) } }
            } catch (e:CancellationException) { throw e } catch (_:Exception) { null }
            if (rows.isNullOrEmpty() || placeholder(rows) || !enabled(MixRank.source(row)) ||
                rows.none { it.text.isNotBlank() } || rows.any { it.start<0 || song.duration>0 && it.start>song.duration+2500 }) return null
            return ResolvedLyrics(LyricParse.splitInlineTranslations(rows))
        }
        suspend fun script(row:Song):ResolvedLyrics? {
            fun allowed() = cross && enabled(MixRank.source(row)) &&
                m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true) && FusionScript.sources(m.app).any { it.ready }
            if (!allowed()) return null
            return try {
                withTimeoutOrNull(1900L) { FusionScript.lyrics(m.app,row,preferred,::allowed) }
                    ?.takeIf { allowed() && !placeholder(it.primaryLines) && it.primaryLines.isNotEmpty() }
            } catch(e:CancellationException){ throw e } catch(_:Exception){ null }
        }
        val alt = rank(song,listOfNotNull(alternate),targets).firstOrNull()
        if (origin==KW || origin==KG) byId(song)?.let { return@supervisorScope it }
        if (alt!=null) byId(alt)?.let { return@supervisorScope it }
        if (song.duration<=0) return@supervisorScope script(song)
        val input = async { script(song) }
        val options=mutableListOf<Song>()
        try {
            for (query in Recording.queries(song)) {
                if (!enabled(origin)) break
                val batches=targets.filter(::enabled).map { id -> async(Dispatchers.IO) {
                    try {
                        withTimeoutOrNull(2300L) {
                            when(id) {
                                "netease" -> m.app.api.search(query)
                                "qq" -> m.app.qq.search(query).items
                                else -> runInterruptible { CatalogClient.query(m.app,id,query,0).items }
                            }
                        }.orEmpty().filter { MixRank.source(it)==id }
                    } catch(e:CancellationException){throw e} catch(_:Exception){emptyList()}
                } }
                val rows=rank(song,batches.awaitAll().flatten(),targets).filterNot { it.key in searched }
                if (input.isCompleted) input.await()?.let { return@supervisorScope it }
                options += rows
                for (pair in rows.take(4).chunked(2)) {
                    val results=pair.map { async { byId(it) } }.awaitAll()
                    results.filterNotNull().firstOrNull()?.let { return@supervisorScope it }
                }
                if(input.isCompleted) input.await()?.let { return@supervisorScope it }
            }
            input.await()?.let { return@supervisorScope it }
            for (row in (listOfNotNull(alt)+options).distinctBy { it.key }.take(3))
                script(row)?.let { return@supervisorScope it }
            null
        } finally { input.cancel() }
    }
}

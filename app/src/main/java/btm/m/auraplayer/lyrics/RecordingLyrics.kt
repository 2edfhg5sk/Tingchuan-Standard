// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import android.content.Context
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

/** A miss in the metadata catalogues isn't necessarily a miss on a duplicate release.
 * Look up the other release by its own ID. Never change the transport or queue. */
internal object RecordingLyrics {
    private val missing = Regex("""(?i)^(?:暂无(?:滚动|同步|该歌曲的?)?歌词|歌词暂无|暂时没有歌词|未找到歌词|歌词加载失败|歌词获取失败|(?:本|该)?(?:首)?(?:歌曲|歌词|音乐)?暂未收录(?:该歌曲|本歌曲|该曲|本首歌曲|此歌曲)?(?:的?歌词)?|歌词暂(?:时)?不可用|no lyrics(?: available| found)?|lyrics (?:unavailable|not found))[。.!！…\s]*$""")
    fun placeholder(rows: List<LyricLine>) = rows.isNotEmpty() &&
        rows.all { it.text.isBlank() || missing.matches(it.text.trim().trim('\uFEFF','\u200B').trim()) }

    fun usable(rows: List<LyricLine>, duration: Long): Boolean = rows.isNotEmpty() && !placeholder(rows) &&
        rows.none { it.start < 0L || (duration > 0 && it.start > duration + 2500L) }

    fun score(original: Song, row: Song): Int? {
        Recording.playbackScore(original, row)?.let { return it }
        // An additional credit is only safe with a shared first artist and corroborating release.
        // Never lose a named singer of the request just to get a match.
        if (original.artist.length >= row.artist.length || original.album.isBlank() ||
            Recording.canonical(original.album) != Recording.canonical(row.album)) return null
        return Recording.crossPlaybackScore(original, row)
    }

    fun rank(original: Song, hits: List<Song>, enabled: Collection<String>): List<Song> =
        hits.asSequence().filter { it.cloud && it.key != original.key && MixRank.source(it) in enabled }
            .mapNotNull { row -> score(original,row)?.let { row to it } }
            .sortedWith(compareByDescending<Pair<Song,Int>> { MixRank.source(it.first) == MixRank.source(original) }
                .thenByDescending { it.second }).map { it.first }.distinctBy { it.key }.toList()

    private val meta = Regex("""(?i)^\[(?:ti|ar|al|by|offset|re|ve|length|au|la):.*]$""")
    private val structured = Regex("""(?i)^(?:[<{]|https?://|\[\s*\d|\[\s*["{]|(?:error|forbidden|access denied)\b|请求失败|系统错误|暂无版权|应版权方要求)""")

    internal fun plainText(body: String): List<String> {
        if (body.length > 120_000) return emptyList()
        val lines = body.lineSequence().map { it.trim().trim(0xFEFF.toChar(), 0x200B.toChar()).trim() }
            .filterNot { it.isBlank() || meta.matches(it) }.take(2001).toList()
        if (lines.size !in 2..2000 || lines.any { it.length > 1000 || structured.containsMatchIn(it) }) return emptyList()
        return lines.takeIf { rows -> rows.count { !missing.matches(it) && it.any(Char::isLetterOrDigit) } >= 2 }.orEmpty()
    }

    internal fun parseVersion(duration: Long, body: String, translation: String? = null,
                              roma: String? = null, fallback: String? = null): ResolvedLyrics {
        var plain = emptyList<String>()
        for (text in listOfNotNull(body, fallback).distinct()) {
            val lines = LyricParse.splitInlineTranslations(LyricParse.parse(text, translation, roma))
            if (usable(lines, duration)) return ResolvedLyrics(lines)
            if (lines.isEmpty() && plain.isEmpty()) plain = plainText(text)
        }
        return ResolvedLyrics(emptyList(), plainLines = plain)
    }

    internal fun exact(c: Context, song: Song): List<LyricLine> = version(c, song, preview = false).primaryLines

    internal fun version(c: Context, song: Song, preview: Boolean = true): ResolvedLyrics {
        fun read(body: String, translation: String? = null, roma: String? = null, fallback: String? = null) =
            if (preview) parseVersion(song.duration, body, translation, roma, fallback)
            else ResolvedLyrics(LyricParse.withLineFallback(body, translation, roma, fallback))
        val id = song.uri.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return when {
            song.netease && song.id > 0 -> NcmLyrics.lyricsOf(song.id.toString(), android.os.SystemClock.uptimeMillis())
                ?.let { read(it.body,it.translation,it.roma,it.lineFallback) }
            song.isQq -> qqLyricId(song)?.let {
                QqLyrics.lyrics(LyricMatch.Candidate(it,song.title,song.artist,song.album,song.duration,null))
            }?.let { read(it.body,it.translation,it.roma) }
            song.provider == KW && song.uri.startsWith("aura://catalog/kuwo/") ->
                id.toLongOrNull()?.takeIf { it>0 }?.let { KuwoLyrics.parse(id,KuwoLyrics.lyrics(it)) }
                    ?.let { read(it.body,it.translation,it.roma) }
            song.provider == KG || song.provider == KG_APP ->
                kugouLyricHash(song)?.let {
                    WebLyrics.byRecordingHash(it,NcmLyrics.Query(song.title,song.artist,song.album,song.duration))
                }?.let { read(it.body) }
            song.provider == BD -> bodianLyricId(song)?.let { BodianClient.lyrics(c,it) }?.let { read(it) }
            song.provider == QS -> CatalogClient.publicSodaLines(song).takeIf { !preview || usable(it,song.duration) }
                ?.let { ResolvedLyrics(if (preview) LyricParse.splitInlineTranslations(it) else it) }
            else -> null
        } ?: ResolvedLyrics(emptyList())
    }

    suspend fun recover(m:AuraViewModel, song:Song, alternate:Song?, preferred:String?):ResolvedLyrics? = supervisorScope {
        val origin = MixRank.source(song)
        fun enabled(id:String) = id in nativeSources && m.cloudEnabled &&
            origin in m.settings.value.activePlatforms && id in m.settings.value.activePlatforms &&
            (id==origin || m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true))
        if (!song.cloud || !enabled(origin)) return@supervisorScope null
        val cross = m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
        val targets = nativeSources.filter(::enabled)
        val searched = mutableSetOf<String>()
        suspend fun byId(row:Song):ResolvedLyrics? {
            if (!enabled(MixRank.source(row)) || !searched.add(row.key)) return null
            val rows = try {
                withTimeoutOrNull(2200L) { runInterruptible(Dispatchers.IO) { exact(m.app,row) } }
            } catch (e:CancellationException) { throw e } catch (_:Exception) { null }
            if (rows == null || !usable(rows, song.duration) || !enabled(MixRank.source(row))) return null
            return ResolvedLyrics(LyricParse.splitInlineTranslations(rows))
        }
        suspend fun script(row:Song):ResolvedLyrics? {
            fun allowed() = cross && enabled(MixRank.source(row)) &&
                m.app.getSharedPreferences("fusion.tools",0).getBoolean("match",true) && FusionScript.sources(m.app).any { it.ready }
            if (!allowed()) return null
            return try {
                withTimeoutOrNull(1900L) { FusionScript.lyrics(m.app,row,preferred,::allowed) }
                    ?.takeIf { allowed() && usable(it.primaryLines, song.duration) }
            } catch(e:CancellationException){ throw e } catch(_:Exception){ null }
        }
        val incomplete = song.title.isBlank() || song.artist.isBlank() || song.duration <= 0L
        if (incomplete || origin == KW || origin == KG || origin == KG_APP) byId(song)?.let { return@supervisorScope it }
        if (incomplete) return@supervisorScope script(song)
        val alt = rank(song,listOfNotNull(alternate),targets).firstOrNull()
        if (alt!=null) byId(alt)?.let { return@supervisorScope it }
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

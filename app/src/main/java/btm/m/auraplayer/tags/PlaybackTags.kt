// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.tags

import android.content.Context
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*
import kotlin.math.abs

/** A local library overlay. Never open the playing file for writing or replace its embedded art. */
internal object PlaybackTags {
    private val unknown = setOf("", "unknown", "unknownartist", "unknownalbum", "未知", "未知艺术家", "未知歌手", "未知专辑")
    private fun missing(value: String) = Recording.canonical(value) in unknown
    // MediaStore supplies the containing folder as album when the file has no ALBUM tag.
    // Only ignore generic storage names when the scanned directory actually matches.
    private val storageAlbums = setOf("music", "download", "downloads", "audio", "音乐", "下载")
    private fun missingAlbum(song: Song): Boolean {
        if (missing(song.album)) return true
        val directory = song.relativePath.trimEnd('/').substringAfterLast('/')
        return song.uri.startsWith("content://media/") && song.album.lowercase() in storageAlbums &&
            directory.equals(song.album, ignoreCase = true)
    }

    fun batch(rows: List<Song>) = rows.asSequence()
        .filter { TagFolder.supported(it.uri, it.fileName) && target(it) != null }
        .distinctBy { it.uri }.toList()

    fun eligible(song: Song) = !song.cloud && !song.provider.startsWith("workshop:") &&
        (song.uri.startsWith("content://") || song.uri.startsWith("file://")) && song.duration > 0
    // The MediaStore artwork URI may point to an album or folder fallback.
    // Even a song with complete text tags can lack embedded artwork.

    fun target(song: Song): Song? {
        if (!eligible(song)) return null
        val base = song.fileName.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
        val name = song.title.takeUnless(::missing) ?: base
        val split = base.ifBlank { name }.split(" - ", limit = 2)
        val artist = song.artist.takeUnless(::missing).orEmpty()
        val splitTitle = split.size == 2 && (name == base || name == split.last() || name == song.fileName || name == split.joinToString(" - ")) &&
            (artist.isBlank() || Recording.canonical(artist) == Recording.canonical(split.first()))
        val title = (if (splitTitle) split.last() else name).trim()
        val singer = if (splitTitle) artist.ifBlank { split.first().trim() } else artist
        if (missing(title) || listOf(title, singer).any { it.length > 160 || it.contains("://") || '\\' in it || it.startsWith('/') || it.any(Char::isISOControl) }) return null
        return song.copy(title = title, artist = singer, album = if (missingAlbum(song)) "" else song.album)
    }

    private val edition = Regex("""(?:[（(【\[][^）)】\]]{0,40}(?:版|重录|重製|重制|remaster(?:ed)?|version|edition)[^）)】\]]{0,12}[）)】\]]|重录版|重制版|再录版|remaster(?:ed)?|deluxe edition)""", RegexOption.IGNORE_CASE)
    private fun releaseIds(value: String) = edition.findAll(value).map { Recording.canonical(it.value) }.toSet()

    // A translated subtitle is not an edition. Only compare Chinese titles with
    // short Latin translations; never erase a performance or mix descriptor.
    private val translatedTitle = Regex("""^(.+?[一-龥].*?)\s*[(（]([a-zA-Z][a-zA-Z '’.,!?]{1,60})[)）]$""")
    private val mixWord = Regex("""(?i)\b(live|mix|remix|cover|version|remaster(ed)?|edit|instrumental|acoustic|demo|deluxe|karaoke|slow(ed)?|sped|piano|radio|mono|stereo|rework|extended|vip|dj|original|feat|ft|session|ost|soundtrack|uncut|unplugged|alternate)\b""")
    private fun titleStem(value: String): String {
        val parts = translatedTitle.matchEntire(value.trim()) ?: return value
        return if (mixWord.containsMatchIn(parts.groupValues[2])) value else parts.groupValues[1].trim()
    }

    fun best(target: Song, results: List<OnlineTagCandidate>): OnlineTagCandidate? {
        val artistKnown = !missing(target.artist)
        val album = Recording.canonical(target.album)
        val knownEditions = releaseIds(target.title + " " + target.album)
        val diagnostics = if (btm.m.auraplayer.BuildConfig.DEBUG) mutableMapOf<String,Int>() else null
        fun rejected(key: String): Pair<OnlineTagCandidate,Double>? {
            if (diagnostics != null) diagnostics[key] = (diagnostics[key] ?: 0) + 1
            return null
        }
        val ranked = results.distinctBy { it.source to it.id }.mapNotNull { hit ->
            if (missing(hit.artist) || hit.durationMs <= 0 || hit.title.length > 256 || hit.artist.length > 256) return@mapNotNull rejected("invalid")
            val reference = if (artistKnown) target else target.copy(artist = hit.artist)
            val row = reference.copy(title = hit.title, artist = hit.artist, album = hit.album, duration = hit.durationMs)
            if (diagnostics != null && Recording.canonical(titleStem(reference.title)) == Recording.canonical(titleStem(hit.title)) &&
                Recording.canonical(reference.artist) == Recording.canonical(hit.artist)) {
                runCatching { android.util.Log.d("TagLookup", "delta=" + (hit.durationMs - target.duration) + " edition=" + (releaseIds(hit.title + " " + hit.album) != knownEditions)) }
            }
            val exactTitle = Recording.same(reference, row)
            if (!exactTitle && (!artistKnown || abs(target.duration - hit.durationMs) > 1000 ||
                    !Recording.same(reference.copy(title = titleStem(reference.title)), row.copy(title = titleStem(row.title))))) {
                val key = when {
                    Recording.canonical(titleStem(target.title)) != Recording.canonical(titleStem(hit.title)) -> "title"
                    Recording.canonical(reference.artist) != Recording.canonical(hit.artist) -> "artist"
                    abs(target.duration - hit.durationMs) > 2500 -> "duration"
                    else -> "variant"
                }
                return@mapNotNull rejected(key)
            }
            // Equal duration is not evidence that a re-recording belongs to this file.
            if (releaseIds(hit.title + " " + hit.album) != knownEditions) return@mapNotNull rejected("edition")
            val delta = abs(target.duration - hit.durationMs)
            if (!artistKnown && delta > 1000) return@mapNotNull null
            val sameAlbum = album.isNotEmpty() && album == Recording.canonical(hit.album)
            if (album.isNotEmpty() && !sameAlbum && hit.album.isNotBlank()) return@mapNotNull rejected("album")
            val score = (if (sameAlbum) 50 else 0) + (2500 - delta) / 100.0 +
                (if (target.year > 0 && target.year == hit.year.take(4).toIntOrNull()) 8 else 0) +
                (if (target.track > 0 && target.track % 1000 == hit.trackNumber.toIntOrNull()) 6 else 0) +
                hit.availableFields().size * .45
            hit to (score + if (exactTitle) 1.0 else 0.0)
        }
        if (diagnostics != null) runCatching { android.util.Log.d("TagLookup","rejected $diagnostics") }
        // A provider returning many compilations gets one vote per release.
        // Count only tight, independent matches and never vote across performers.
        fun albumKey(r: OnlineTagCandidate) = Recording.canonical(r.artist) to Recording.canonical(r.album)
        val support = ranked.asSequence().map { it.first }
            .filter { it.album.isNotBlank() && abs(it.durationMs - target.duration) <= 1000 }
            .groupBy(::albumKey).mapValues { (_, rows) -> rows.map { it.source }.distinct().size }
        val ordered = ranked.map { (row, points) ->
            val count = support[albumKey(row)] ?: 0
            row to (points + if (artistKnown && album.isBlank()) (count - 1).coerceIn(0, 2) * 4.0 else 0.0)
        }.sortedByDescending { it.second }
        if (btm.m.auraplayer.BuildConfig.DEBUG && ranked.isNotEmpty()) {
            val albums = ranked.map { Recording.canonical(it.first.album) }.distinct()
            val summary = ranked.take(8).joinToString { (r, _) ->
                r.source.id + ":" + (r.durationMs - target.duration) + ":group" + albums.indexOf(Recording.canonical(r.album))
            }
            runCatching { android.util.Log.d("TagLookup", "eligible " + summary) }
        }
        val (winner, score) = ordered.firstOrNull() ?: return null
        if (!artistKnown) {
            val voters = ranked.filter { Recording.canonical(it.first.artist) == Recording.canonical(winner.artist) }
            if (voters.map { it.first.source }.distinct().size < 2) return null
        }
        // An album vote cannot identify which edition of a widely reissued track
        // was purchased. Keep recording-level credits only, never an arbitrary date.
        val close = ranked.map { it.first }.filter { abs(it.durationMs - target.duration) <= 1000 }
        if (album.isBlank() && close.map { Recording.canonical(it.album) }.filter { it.isNotBlank() }.distinct().size > 2) {
            if (!artistKnown || close.any { Recording.canonical(it.artist) != Recording.canonical(target.artist) }) return null
            fun consensus(field: (OnlineTagCandidate) -> String): String {
                val rows = close.filter { !missing(field(it)) }
                return if (rows.map { it.source }.distinct().size >= 2 &&
                    rows.map { Recording.canonical(field(it)) }.distinct().size == 1) field(rows.first()) else ""
            }
            return OnlineTagCandidate(winner.source, winner.id, target.title, target.artist,
                composer = consensus { it.composer }, lyricist = consensus { it.lyricist },
                durationMs = winner.durationMs, detailsLoaded = true)
        }
        // Equally close but incompatible albums/performers need a manual decision.
        if (ordered.drop(1).any { (other, points) -> score - points < 3 &&
                (Recording.canonical(winner.artist) != Recording.canonical(other.artist) ||
                    (winner.album.isNotBlank() && other.album.isNotBlank() && Recording.canonical(winner.album) != Recording.canonical(other.album))) }) return null
        return winner
    }

    private suspend fun <T> query(block: suspend () -> T): T? = try { withTimeoutOrNull(6500) { block() } }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    internal fun sources(enabled: List<String>) = enabled.distinct().mapNotNull { id ->
        when (id) {
            "netease" -> OnlineMetadataSource.NETEASE
            PROVIDER_QQ -> OnlineMetadataSource.QQ_MUSIC
            KG, KG_APP -> OnlineMetadataSource.KUGOU
            QS -> OnlineMetadataSource.QISHUI
            BD -> OnlineMetadataSource.BODIAN
            KW -> OnlineMetadataSource.KUWO
            else -> null
        }
    }

    fun selected(active: List<String>, preferred: Set<String>?): List<String> =
        active.distinct().filter { it in nativeSources && (preferred == null || it in preferred) }

    data class Review(
        val song: Song,
        val choices: List<OnlineTagCandidate> = emptyList(),
        val reason: String = "请核对同名歌曲、专辑与发行版本",
        // Retain only the values we added, never the user's original tags or artwork.
        val added: Map<AudioTagField,String> = emptyMap(),
        val fileDigest: ByteArray? = null,
        val coverAdded:Boolean=false,
    ) {
        val changed get() = added.isNotEmpty() || coverAdded
    }

    /** Only replace fields this batch actually filled. Refuse to overwrite a later manual edit. */
    fun revise(current:AudioTagDocument, added:Map<AudioTagField,String>, replacement:AudioTagDocument):AudioTagDocument {
        require(added.all { (field,value) -> !field.multiline && value.isNotBlank() && current[field] == value }) {
            "TAG_CHANGED_AFTER_MATCH"
        }
        val restored=added.keys.fold(current) { doc, field -> doc.edited(field,"") }
        return draft(restored,replacement)
    }

    fun additions(original:AudioTagDocument, edited:AudioTagDocument) =
        edited.values.filter { (field,value) -> !field.multiline && original[field].isBlank() && value.isNotBlank() }

    // A near match may fill blanks, but must appear in the post-run review.
    // Reject unrelated titles, conflicting artists and different performances.
    fun rankedChoices(target:Song, rows:List<OnlineTagCandidate>):List<OnlineTagCandidate> {
        val title=Recording.canonical(titleStem(target.title))
        val artist=Recording.canonical(target.artist)
        val album=Recording.canonical(target.album)
        val editions=releaseIds(target.title+" "+target.album)
        if (title.isBlank() || target.duration<=0L) return emptyList()
        val candidates=rows.filter { row ->
            !missing(row.artist) && row.durationMs>0 && row.title.length<=256 &&
            row.artist.length<=256 && row.album.length<=256 &&
            Recording.canonical(titleStem(row.title))==title &&
            (missing(target.artist) || artist==Recording.canonical(row.artist)) &&
            abs(row.durationMs-target.duration)<=8000L &&
            listOf("live","现场","remix","翻唱","伴奏","instrumental","cover","acoustic","demo","加速","降调").none { version ->
                (target.title+" "+target.album).contains(version,true) != (row.title+" "+row.album).contains(version,true)
            }
        }
        fun identity(row:OnlineTagCandidate)=Recording.canonical(row.artist) to Recording.canonical(row.album)
        val votes=candidates.groupBy(::identity).mapValues { (_,v) -> v.map { it.source }.distinct().size }
        fun score(row:OnlineTagCandidate):Int {
            val delta=abs(row.durationMs-target.duration).toInt()
            val sameRelease=releaseIds(row.title+" "+row.album)==editions
            val knownAlbum=album.isNotBlank() && album==Recording.canonical(row.album)
            return (if(sameRelease) 15000 else 0) + (if(!missing(row.album)) 3500 else 0) +
                (if(row.bestCoverUrl.isNotBlank()) 360 else 0) + (if(knownAlbum) 12000 else 0) - delta +
                (if(target.year>0 && row.year.take(4).toIntOrNull()==target.year) 1800 else 0) +
                (if(target.track>0 && row.trackNumber.toIntOrNull()==target.track%1000) 1000 else 0) +
                (votes.getValue(identity(row))-1).coerceAtMost(2)*500 + row.availableFields().size*30
        }
        return candidates.sortedWith(compareByDescending<OnlineTagCandidate>(::score)
            .thenBy { it.source.id }.thenBy { it.id })
            .distinctBy { Triple(identity(it),it.year,it.trackNumber) }.take(8)
    }
    data class Lookup(val tags: AudioTagDocument?, val choices: List<OnlineTagCandidate>,
        val matching: List<OnlineTagCandidate> = choices, val reason: String = "")

    // Broaden discovery, not the criteria for silently writing a file.
    internal fun searchForms(song:Song):List<Song> {
        val raw=song.title.trim()
        val cleaned=raw.replace(Regex("""^\s*\d{1,3}[.、_]\s+"""),"")
            .replace(Regex("""(?i)\s*[【\[(（](?:FLAC|MP3|Hi-Res|SQ|HQ|无损|\d{2,3}k(?:bps)?)[】\])）]\s*$"""),"").trim()
        val forms=mutableListOf(song)
        fun add(t:String,a:String) {
            if (missing(t) || t.length>160 || a.length>160 ||
                listOf(t,a).any { it.contains("://") || it.any(Char::isISOControl) || it.startsWith('/') || '\\' in it }) return
            forms+=song.copy(title=t,artist=a)
        }
        val simple=Recording.searchTitle(cleaned)
        if (simple!=raw) add(simple,song.artist)
        val pair=simple.split(Regex("""\s+[-—–－]\s+|(?<=[一-龥])[-—－](?=[一-龥a-zA-Z])"""),limit=2).map(String::trim)
        if (pair.size==2 && pair.none(::missing)) {
            if (missing(song.artist) || Recording.canonical(pair[0])==Recording.canonical(song.artist)) add(pair[1],pair[0])
            if (missing(song.artist) || Recording.canonical(pair[1])==Recording.canonical(song.artist)) add(pair[0],pair[1])
        } else if (song.fileName.contains(" - ") && song.artist.isNotBlank() &&
            song.fileName.substringBeforeLast('.').trim()==song.artist+" - "+raw) {
            // A tagless filename may use title - singer rather than singer - title.
            add(song.artist, raw)
        }
        return forms.distinctBy { it.title to it.artist }
    }

    // Search with the same title-only fallback a manual search would use.
    // Keep an artist-free query early even when a filename yields many variants.
    internal fun lookupQueries(forms:List<Song>):List<String> {
        val original=forms.firstOrNull() ?: return emptyList()
        val queries=linkedSetOf<String>()
        fun query(text:String) {
            val value=text.trim()
            if(value.isNotEmpty() && !value.contains("://") && !value.startsWith('/') &&
                value.none(Char::isISOControl) && 92.toChar() !in value) queries.add(value)
        }
        query((original.title+" "+original.artist).trim())
        for(form in forms.drop(1).reversed()) {
            query(form.title)
            query((form.title+" "+form.artist).trim())
        }
        query(original.title)
        Recording.queries(original).forEach(::query)
        return queries.take(6)
    }

    // Manual review deliberately has wider duration tolerance than automatic writes.
    // Never suggest a different artist, or remove mix/version qualifiers from the title.
    fun reviewChoices(target: Song, rows: List<OnlineTagCandidate>): List<OnlineTagCandidate> {
        val title = Recording.canonical(titleStem(target.title))
        val artist = Recording.canonical(target.artist)
        if (title.isBlank() || missing(target.artist) || target.duration <= 0L) return emptyList()
        return rows.filter {
            it.durationMs > 0L && abs(it.durationMs - target.duration) <= 8000L &&
            it.title.length <= 256 && it.album.length <= 256 && it.artist.length <= 256 &&
            Recording.canonical(titleStem(it.title)) == title && Recording.canonical(it.artist) == artist &&
            !missing(it.album) && (target.album.isBlank() || Recording.canonical(it.album) == Recording.canonical(target.album))
        }.sortedWith(compareBy<OnlineTagCandidate>(
            { releaseIds(it.title + " " + it.album) != releaseIds(target.title + " " + target.album) },
            { abs(it.durationMs - target.duration) }, { -it.availableFields().size }
        )).distinctBy { Recording.canonical(it.album) }.take(8)
    }

    suspend fun lookup(context: Context, target: Song, enabled: List<String>): Lookup = supervisorScope {
        val providers=sources(enabled)
        val responses=java.util.concurrent.atomic.AtomicInteger()
        // Preserve fast replies even if another provider times out. Keep part
        // of the editor deadline for enrichment and optional cover art.
        val started = System.nanoTime()
        fun remaining() = 12500L - (System.nanoTime() - started) / 1000000L
        suspend fun search(text: String, timeout: Long) = providers.map { source ->
            async {
                val hits = withTimeoutOrNull(timeout) { query { OnlineTagMetadataClient.search(source, text, context) } }
                if (btm.m.auraplayer.BuildConfig.DEBUG)
                    android.util.Log.d("TagLookup", source.id + ":" + (hits?.size ?: -1))
                if(hits!=null) responses.incrementAndGet()
                hits.orEmpty().take(50)
            }
        }.awaitAll().flatten()
        val forms=searchForms(target)
        val queries=lookupQueries(forms)
        val rows = mutableListOf<OnlineTagCandidate>()
        var confident:OnlineTagCandidate? = null
        for (text in queries) {
            val left = remaining()
            if (left <= 0L) break
            rows += search(text, minOf(4000L,left))
            confident=best(target,rows)
            if (confident != null && confident.album.isNotBlank()) break
            if (rows.isNotEmpty() && forms.drop(1).any { best(it,rows)!=null }) break
        }
        val options=rankedChoices(target,rows)
        val best=confident?.takeIf { it.album.isNotBlank() || target.album.isNotBlank() }
        val winner=best ?: options.firstOrNull { !missing(it.album) }
            ?: options.firstOrNull() ?: confident ?: run {
                val reviewOnly=forms.drop(1).flatMap { rankedChoices(it,rows) }
                    .distinctBy { it.source to it.id }.take(8)
                val message=when {
                    reviewOnly.isNotEmpty() -> "按简化歌名或文件名找到候选，请确认歌手与版本后写入"
                    providers.isEmpty() -> "请在设置中选择歌曲信息平台"
                    responses.get()==0 -> "已选平台未响应，请稍后重试"
                    rows.isEmpty() -> "已选平台未返回歌曲，请手动搜索"
                    else -> "搜到相关歌曲，但歌手、版本或时长不符，请手动核对"
                }
                return@supervisorScope Lookup(null,reviewOnly,reason=message)
            }
        val review=if(best==null || abs(winner.durationMs-target.duration)>1000L ||
            missing(target.artist) || winner.album.isBlank()) {
            (listOf(winner)+options).distinctBy { it.source to it.id }.take(8)
        } else emptyList()
        val matching=(listOf(winner)+options).distinctBy { it.source to it.id }.take(8)
        val peers=rows.filter { it.bestCoverUrl.isNotEmpty() && it.album.isNotBlank() &&
            Recording.canonical(it.album)==Recording.canonical(winner.album) &&
            Recording.canonical(it.artist)==Recording.canonical(winner.artist) &&
            Recording.canonical(it.title)==Recording.canonical(winner.title) &&
            abs(it.durationMs-winner.durationMs)<=1000L }
        Lookup(document(winner,peers,4000L),review,matching)
    }

    suspend fun document(best: OnlineTagCandidate, peers:List<OnlineTagCandidate> = emptyList(), stageTimeout:Long = 6500L): AudioTagDocument {
        val details = if (best.detailsLoaded) best else withTimeoutOrNull(stageTimeout) { query { OnlineTagMetadataClient.enrichDetails(best) } } ?: best
        val safe = if (details.title == best.title && details.artist == best.artist && details.album == best.album) details else best
        val fields = safe.availableFields().filterNot { it.multiline }.associateWith { safe.fieldValue(it).trim().take(256) }
            .filter { (field, value) -> field.accepts(value) && !missing(value) && value.none(Char::isISOControl) }
        val urls=(listOf(safe,best)+peers).flatMap { listOf(it.coverUrl,it.highResCoverUrl) }
            .filter(OnlineTagMetadataClient::catalogArtUrl).distinct().take(2)
        val cover=if (urls.isEmpty()) null else withTimeoutOrNull(stageTimeout) { query {
            OnlineTagMetadataClient.downloadCover(urls.first(),urls.getOrNull(1).orEmpty(),catalogOnly=true)
        } }
        return AudioTagDocument(fields,cover)
    }

    fun overlay(song: Song, tags: AudioTagDocument): Song {
        fun text(original: String, field: AudioTagField) = if (missing(original)) tags[field].ifBlank { original } else original
        val inferred = target(song)
        val title = if (inferred != null && inferred.title != song.title && Recording.canonical(inferred.title) == Recording.canonical(tags[AudioTagField.TITLE]))
            tags[AudioTagField.TITLE] else text(song.title, AudioTagField.TITLE)
        return song.copy(title = title, artist = text(song.artist, AudioTagField.ARTIST), album = if (missingAlbum(song)) tags[AudioTagField.ALBUM].ifBlank { song.album } else song.album,
            composer = text(song.composer, AudioTagField.COMPOSER), albumArtist = text(song.albumArtist, AudioTagField.ALBUM_ARTIST),
            year = song.year.takeIf { it > 0 } ?: tags[AudioTagField.YEAR].take(4).toIntOrNull()?.takeIf { it in 1000..2999 } ?: 0,
            track = song.track.takeIf { it > 0 } ?: tags[AudioTagField.TRACK].toIntOrNull()?.takeIf { it in 1..999 } ?: 0)
    }
    fun preview(song: Song, updated: Song): String = buildList {
        fun change(label: String, old: Any, new: Any) {
            if (old != new) add("$label：$new")
        }
        change("歌名", song.title, updated.title)
        change("歌手", song.artist, updated.artist)
        change("专辑", song.album, updated.album)
        change("专辑歌手", song.albumArtist, updated.albumArtist)
        change("作曲", song.composer, updated.composer)
        change("年份", song.year, updated.year)
        change("音轨", song.track, updated.track)
    }.joinToString("\n")

    fun draft(original: AudioTagDocument, extra: AudioTagDocument): AudioTagDocument =
        extra.values.entries.fold(if (original.cover==null) original.copy(cover=extra.cover) else original) { doc, (field, value) ->
            if (!field.multiline && doc[field].isBlank() && field.accepts(value)) doc.edited(field, value) else doc
        }
}

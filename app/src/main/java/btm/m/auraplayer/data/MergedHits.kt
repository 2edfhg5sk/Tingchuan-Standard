package btm.m.auraplayer.data

private val searchSourceNames = mapOf("qq" to "QQ音乐","netease" to "网易云",KG to "酷狗概念版",KG_APP to "酷狗音乐",QS to "汽水音乐",KW to "酷我音乐",BD to "波点音乐")

/** Group only the fetched recordings; do not manufacture remote artist/album IDs. */
internal fun mergedHits(ids:List<String>,pages:List<List<Song>>,kind:SearchCategory,query:String=""):CloudPage<MusicSearchHit> {
    val labels = searchSourceNames
    val needle=Recording.canonical(query)
    val rows=(0 until (pages.maxOfOrNull { it.size } ?: 0)).flatMap { i -> pages.mapIndexedNotNull { j,row -> row.getOrNull(i)?.let { ids[j] to it } } }
        .distinctBy { (id,s) -> id to s.key }
        .sortedByDescending { (_,song) -> searchScore(song,needle) }
    val hits=if(kind==SearchCategory.ARTIST || kind==SearchCategory.ALBUM) {
        fun title(s:Song)=if(kind==SearchCategory.ARTIST) s.artist else s.album
        rows.filter { title(it.second).isNotBlank() }.groupBy { (_,s) -> Recording.canonical(title(s)) + if(kind==SearchCategory.ALBUM) ":"+Recording.canonical(s.artist) else "" }.map { (key,entries) ->
            val songs=entries.map { it.second }; val first=songs.first()
            val sources=entries.map { labels[it.first] }.distinct().joinToString(" / ")
            val by=if(kind==SearchCategory.ALBUM) first.artist+" · " else ""
            MusicSearchHit(first.id,kind,title(first),"$by$sources · 命中 ${songs.size} 首",songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(),group=songs,origin="group:$key")
        }
    } else rows.map { (id,s) -> MusicSearchHit(s.id,SearchCategory.SONG,s.title,listOfNotNull(labels[id],s.artist,s.album).filter { it.isNotBlank() }.joinToString(" · "),s.artwork,s,origin=id) }
    return CloudPage(hits,hits.size,false,hits.size)
}

internal fun searchScore(song:Song,needle:String):Int {
    if(needle.isBlank()) return 0
    val title=Recording.canonical(song.title)
    val by=Recording.canonical(song.artist)
    return when(needle) {
        title, title+by, by+title -> 100
        by -> 80
        else -> if(title.contains(needle)) 60 else 0
    } + (if(song.duration>=90000) 6 else 0) + (if(song.album.isNotBlank()) 2 else 0) + (if(song.artwork.isNotBlank()) 1 else 0)
}

/** Merges MV hits across platforms: dedupes by (provider, mvId) and ranks by title/artist match. */
internal fun mergedMvHits(ids:List<String>,pages:List<List<MusicSearchHit>>,query:String=""):CloudPage<MusicSearchHit> {
    val labels = searchSourceNames
    val needle=Recording.canonical(query)
    val rows=(0 until (pages.maxOfOrNull { it.size } ?: 0)).flatMap { i -> pages.mapIndexedNotNull { j,row -> row.getOrNull(i)?.let { ids[j] to it } } }
        .distinctBy { (_,hit) -> hit.mvProvider to hit.mvId }
        .sortedByDescending { (_,hit) -> mvSearchScore(hit,needle) }
    val merged=rows.map { (id,hit) ->
        val meta=listOfNotNull(labels[id],hit.subtitle).filter { it.isNotBlank() }.joinToString(" · ")
        hit.copy(subtitle=meta,origin=id,song=null,group=emptyList(),playlist=null)
    }
    return CloudPage(merged,merged.size,false,merged.size)
}

internal fun mvSearchScore(hit:MusicSearchHit,needle:String):Int {
    if(needle.isBlank()) return 0
    val title=Recording.canonical(hit.title)
    val by=Recording.canonical(hit.subtitle)
    return when(needle) {
        title, title+by, by+title -> 100
        by -> 80
        else -> if(title.contains(needle)) 60 else 0
    } + (if(hit.mvDurationMs>0L) 4 else 0) + (if(hit.artwork.isNotBlank()) 1 else 0)
}


// QQ returns page numbers while other providers return record offsets. A transient failure
// is allowed one retry of that very same page as the other providers advance.
internal fun nextMixOffsets(ids: List<String>, previous: Map<String,Int>, pages: List<CloudPage<*>?>,
                           retrying: Set<String> = emptySet()) =
    ids.mapIndexedNotNull { index,id ->
        val offset = previous.getValue(id)
        val page = pages[index]
        when {
            page == null -> if (id !in retrying) id to offset else null
            page.hasMore && page.nextOffset > offset -> id to page.nextOffset
            else -> null
        }
    }.toMap()

/** Stable rows across pages. Artist and album previews keep all newly discovered recordings. */
internal fun combineSearchHits(before: List<MusicSearchHit>, incoming: List<MusicSearchHit>): List<MusicSearchHit> {
    val result = linkedMapOf<String, MusicSearchHit>()
    for (hit in before + incoming) {
        val group = hit.origin.startsWith("group:") && hit.group.isNotEmpty()
        val key = if (group) "${hit.kind}:${hit.origin}" else hit.key
        val prior = result[key]
        if (prior == null) result[key] = hit
        else if (group) {
            val songs = (prior.group + hit.group).distinctBy(Song::key)
            val sources = songs.map { searchSourceNames[MixRank.source(it)] ?: MixRank.source(it) }.distinct().joinToString(" / ")
            val by = if (hit.kind == SearchCategory.ALBUM) songs.first().artist + " · " else ""
            result[key] = prior.copy(group = songs, subtitle = "$by$sources · 命中 ${songs.size} 首",
                artwork = prior.artwork.ifBlank { hit.artwork })
        }
    }
    return result.values.toList()
}

internal fun searchWindowHasMore(rows: Int, next: Int, size: Int, total: Int?, explicit: Boolean? = null): Boolean =
    rows > 0 && size > 0 && (explicit ?: total?.takeIf { it > 0 }?.let { next < it } ?: (rows >= size))

/** An empty decoded page may just mean that every row was malformed or lacked a lyric excerpt. */
internal suspend fun advanceSearchPage(offset: Int, fetch: suspend (Int) -> CloudPage<MusicSearchHit>): CloudPage<MusicSearchHit> {
    var cursor = offset
    repeat(3) { step ->
        val page = fetch(cursor)
        val more = page.hasMore && page.nextOffset > cursor
        if (page.items.isNotEmpty() || step == 2) return page.copy(hasMore = more)
        if (more) cursor = page.nextOffset
        else if (step == 0 && cursor == 0) kotlinx.coroutines.delay(250)
        else return page.copy(hasMore = false)
    }
    error("Missing search page")
}

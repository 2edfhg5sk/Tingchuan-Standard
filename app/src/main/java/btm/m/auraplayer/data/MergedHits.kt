package btm.m.auraplayer.data

/** Group only the fetched recordings; do not manufacture remote artist/album IDs. */
internal fun mergedHits(ids:List<String>,pages:List<List<Song>>,kind:SearchCategory,query:String=""):CloudPage<MusicSearchHit> {
    val labels=mapOf("qq" to "QQ音乐","netease" to "网易云",KG to "酷狗概念版",QS to "汽水音乐",KW to "酷我音乐",BD to "波点音乐")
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
            MusicSearchHit(first.id,kind,title(first),"$by$sources · 命中 ${songs.size} 首",first.artwork,group=songs,origin="group:$key")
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
    val labels=mapOf("qq" to "QQ音乐","netease" to "网易云",KG to "酷狗概念版",QS to "汽水音乐",KW to "酷我音乐",BD to "波点音乐")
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

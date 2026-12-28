// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Preserve real album/artist IDs on providers offering directory search. Other providers
 * have recording lists only. Their grouped results must open the actual matched tracks. */
internal fun mergeCategoryRows(ids: List<String>, pages: List<List<MusicSearchHit>>,
                               kind: SearchCategory, query: String): List<MusicSearchHit> {
    if (kind == SearchCategory.MV) return if (ids.size == 1) pages.single() else mergedMvHits(ids, pages, query).items
    if (kind == SearchCategory.SONG && ids.size > 1)
        return mergedHits(ids, pages.map { rows -> rows.mapNotNull { it.song } }, kind, query).items
    if (kind != SearchCategory.ARTIST && kind != SearchCategory.ALBUM) return weavePlaylists(pages)
    val groups = mergedHits(ids, pages.map { rows ->
        rows.filter { it.kind == SearchCategory.SONG }.mapNotNull { it.song }
    }, kind, query).items
    val native = pages.map { rows -> rows.filter { it.kind == kind } }
    val queryKey = Recording.canonical(query)
    return weavePlaylists(native + listOf(groups)).sortedByDescending {
        val title = Recording.canonical(it.title)
        when {
            title == queryKey -> 3
            title.startsWith(queryKey) -> 2
            queryKey in title -> 1
            else -> 0
        }
    }
}

internal suspend fun searchOverview(
    ids: List<String>, config: SearchSettingsConfig, query: String,
    fetch: suspend (String, SearchCategory) -> CloudPage<MusicSearchHit>,
): CloudPage<MusicSearchHit> = pagedOverview(ids,config,query,0,null,{}) { id,kind,_ -> fetch(id,kind) }

internal typealias OverviewOffsets = Map<Pair<String,SearchCategory>,Int>
internal suspend fun pagedOverview(
    ids:List<String>, config:SearchSettingsConfig, query:String, round:Int,
    offsets:OverviewOffsets?, save:(OverviewOffsets)->Unit,
    fetch:suspend (String,SearchCategory,Int)->CloudPage<MusicSearchHit>
): CloudPage<MusicSearchHit> = supervisorScope {
    val slots = Semaphore(6)
    val requests = ids.flatMap { id ->
        config.categories(SearchContentScope.CLOUD, id).filterNot { kind ->
            kind == SearchCategory.ALL || (id in catalogSources &&
                (kind == SearchCategory.ARTIST || kind == SearchCategory.ALBUM))
        }.map { id to it }
    }.filter { offsets == null || it in offsets }.sortedBy { (_,kind) -> if (kind == SearchCategory.SONG) 0 else 1 }
    if (requests.isEmpty()) return@supervisorScope CloudPage(emptyList(), 0, false)
    val pages = requests.associateWith { (id, kind) ->
        async {
            slots.withPermit { cloudSection { withTimeoutOrNull(8500L) { fetch(id, kind, offsets?.get(id to kind) ?: 0) } } }
        }
    }.mapValues { it.value.await() }
    if (pages.values.all { it == null }) throw java.io.IOException("SEARCH_UNAVAILABLE")
    val next = buildMap {
        for ((key,page) in pages) {
            val cursor=offsets?.get(key) ?: 0
            if (page==null && round==0) put(key,cursor)
            else if (page!=null && page.hasMore && page.nextOffset>cursor) put(key,page.nextOffset)
        }
    }
    val result = withContext(Dispatchers.Default) {
        val results = SearchCategory.entries.filterNot { it == SearchCategory.ALL }.map { kind ->
            val groups = ids.map { id ->
                val requested = if (id in catalogSources && (kind == SearchCategory.ARTIST || kind == SearchCategory.ALBUM))
                    SearchCategory.SONG else kind
                val direct = pages[id to requested]?.items.orEmpty()
                if (round==0 && direct.isEmpty() && (kind == SearchCategory.ARTIST || kind == SearchCategory.ALBUM))
                    pages[id to SearchCategory.SONG]?.items.orEmpty()
                else direct
            }
            val hits = mergeCategoryRows(ids, groups, kind, query)
            CloudPage(hits, 0, false)
        }
        if (results.all { it.items.isEmpty() } && pages.values.any { it == null })
            throw java.io.IOException("SEARCH_INCOMPLETE")
        CloudPage(combineSearchHits(emptyList(),results.flatMap { it.items }),round+1,next.isNotEmpty())
    }
    save(next)
    result
}

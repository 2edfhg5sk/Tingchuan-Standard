// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject

/** Public, read-only sections exposed by the bundled AliveSmusic service. */
internal enum class ConceptShelf(val path: String) {
    NEW("/top/song"), CHANNELS("/top/playlist"), CHARTS("/rank/list"),
    CHART("/rank/audio"), PLAYLIST("/playlist/track/all");

    fun params(offset: Int, remoteId: String = ""): Map<String, String> {
        require(offset >= 0 && offset % CatalogClient.SIZE == 0)
        if (this == CHARTS) return mapOf("withsong" to "1")
        val paging = mapOf("page" to (offset / CatalogClient.SIZE + 1).toString(), "pagesize" to CatalogClient.SIZE.toString())
        return when (this) {
            NEW -> paging + ("type" to "21608")
            CHART, PLAYLIST -> {
                require(validShelfId(remoteId))
                paging + ((if (this == CHART) "rankid" else "global_collection_id") to remoteId)
            }
            else -> paging
        }
    }
}

internal data class ConceptCollection(val id: String, val title: String, val cover: String, val shelf: ConceptShelf)
private fun validShelfId(value: String) = value.matches(Regex("[a-zA-Z0-9_-]{1,96}"))
private fun JSONObject.label(vararg fields: String) = fields.firstNotNullOfOrNull {
    optString(it).replace(Regex("<[^>]*>"), "").trim().takeIf { v -> v.isNotBlank() && v != "null" }
}.orEmpty()

internal fun conceptCollections(response: JSONObject, section: ConceptShelf): List<ConceptCollection> {
    val charts = section == ConceptShelf.CHARTS
    require(charts || section == ConceptShelf.CHANNELS)
    val rows = if (charts) AccountWire.rows(response, "info", "list", "ranks")
        else AccountWire.rows(response, "special_list", "plist", "list", "info")
    return (0 until minOf(rows.length(), 100)).mapNotNull { index ->
        val item = rows.optJSONObject(index) ?: return@mapNotNull null
        val id = if (charts) item.label("rankid", "rank_id", "id") else item.label("global_collection_id", "gid", "global_collection_id_str")
        val name = item.label("rankname", "specialname", "name", "title", "dissname")
        if (!validShelfId(id) || name.isBlank()) return@mapNotNull null
        ConceptCollection(id, name, with(CatalogClient) { item.art() }, if (charts) ConceptShelf.CHART else ConceptShelf.PLAYLIST)
    }.distinctBy { it.id }
}

internal fun conceptSongs(response: JSONObject, offset: Int, daily:Boolean=false, collection:Boolean=false): CloudPage<Song> {
    val rows = AccountWire.rows(response, "info", "songs", "list", "tracks", "songlist", "song_list")
    val limit = if (daily || collection) rows.length() else CatalogClient.SIZE
    val page = CatalogClient.decode(JSONObject().put("lists", rows), KG, offset, limit)
    check(rows.length() == 0 || page.items.isNotEmpty())
    if (daily) return CloudPage(page.items,rows.length(),false,page.items.size)
    if (!collection) return page
    // Some chart and playlist responses ignore pagesize. Keep all returned tracks,
    // but the bridge still expects page numbers calculated with the requested size.
    val body = response.optJSONObject("data") ?: response
    val envelopes = listOf(body, response)
    val total = envelopes.firstNotNullOfOrNull { obj ->
        listOf("total", "total_count", "song_count").firstNotNullOfOrNull { key -> obj.optInt(key,-1).takeIf { it > 0 } }
    }
    val explicit = envelopes.firstNotNullOfOrNull { obj ->
        listOf("has_more", "hasMore").firstNotNullOfOrNull { key -> when(obj.optString(key)) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        } }
    }
    val next = offset + CatalogClient.SIZE
    val more = rows.length() > 0 && (explicit ?: total?.let { offset + rows.length() < it }
        ?: (rows.length() >= CatalogClient.SIZE))
    return CloudPage(page.items, next, more, total)
}

internal fun accountSections(id: String, lists: List<AccountList>, page: Int): List<AccountList> = when {
    id == QS -> lists
    page == 0 -> lists.filter { it.own && !it.liked }
    else -> lists.filter { !it.own && !it.liked }
}

/** The first tab must always match the synced list, including special collections. */
internal fun catalogLibraryTabs(id: String, lists: List<AccountList>): List<Pair<String, List<AccountList>>> {
    val all = lists.distinctBy { it.key }
    return buildList {
        add("全部" to all)
        if (id == QS) all.filter { it.douyinFavorites }.takeIf { it.isNotEmpty() }?.let { add("抖音收藏" to it) }
        if (id == KG || id == KG_APP || id == BD || id == KW) {
            val own = accountSections(id, all, 0)
            val saved = accountSections(id, all, 1)
            if (own.isNotEmpty() && own.size < all.size) add("自建" to own)
            if (saved.isNotEmpty() && saved.size < all.size) add("收藏" to saved)
        }
    }
}

// Kuwo uses a row offset, not a page number. A short response can be a rotating
// first page. Try one fresh window before declaring that the provider is exhausted.
internal suspend fun nextKuwoGuess(
    cursor: Int, seen: Set<String>, fetch: suspend (Int) -> CloudPage<Song>,
): CloudPage<Song> {
    val first = fetch(cursor)
    fun fresh(page: CloudPage<Song>) = page.items.distinctBy { it.key }.filterNot { it.key in seen }
    val rows = fresh(first)
    if (rows.isNotEmpty()) return CloudPage(rows, first.nextOffset, first.nextOffset > cursor)
    if (cursor == 0) return CloudPage(emptyList(), 0, false)
    val reset = fetch(0)
    val more = fresh(reset)
    return CloudPage(more, maxOf(cursor + 1, first.nextOffset), more.isNotEmpty())
}

internal fun needsRadioBuffer(widthDp: Float, size: Int, cursor: Int): Boolean {
    val columns = ((widthDp + 12f) / 292f).toInt().coerceIn(1, 5)
    return size in 1..(columns * 5) && cursor < 6
}

internal fun dailySnapshot(rows: List<Song>) = rows.distinctBy { it.key }.take(30)
    .takeIf { it.size == 30 }.orEmpty()

/** Stable request identity only. No account handles or UI callbacks survive an account switch. */
internal sealed interface PlatformPage {
    val provider: String
    data class Discover(override val provider:String, val row:CatalogShelf, val chart:Boolean) : PlatformPage {
        init { require(provider==BD || provider==KW) }
    }
    /** Only rolling feeds have a cursor. A daily snapshot must never be appended to. */
    data class Feed(override val provider: String, val owner: String, val group: BodianGroup? = null,
                    val station: BodianStation? = null, val loginEpoch: Int? = null, val mode: String = "") : PlatformPage {
        init {
            require(owner.isNotBlank() && provider in setOf(KG, KG_APP, BD, QS, KW))
            require(provider != KW || mode == "guess")
            require(group?.title != "潮趣日推")
            require(station == null || group == null)
            require(provider == BD || (group == null && station == null))
        }
        fun accepts(profile: MemberProfile?) = profile?.id == owner
    }
    /** 波点「相似歌曲」：以一首曲目为种子读取 /rec/music/ip/relation，pn 从 1 起、可续页。 */
    data class Similar(override val provider: String, val owner: String, val seedId: String,
                       val loginEpoch: Int? = null) : PlatformPage {
        init {
            require(provider == BD && owner.isNotBlank() && bodianPattern.matches(seedId))
        }
        fun accepts(profile: MemberProfile?) = profile?.id == owner
    }
    data class Shelf(val row: ConceptCollection, override val provider: String = KG) : PlatformPage
    data class Library(override val provider: String, val owner: String, val listKey: String) : PlatformPage {
        fun resolve(profile: MemberProfile?): AccountList? = profile?.takeIf {
            owner.isNotBlank() && it.id == owner && provider in catalogSources
        }?.lists?.firstOrNull { it.key == listKey }
    }
}

/** A playlist has its own artwork; a chart or radio may instead follow its current lead track. */
internal fun PlatformPage.keepPlaylistCover(cover: String): Boolean = cover.isNotBlank() && when (this) {
    is PlatformPage.Discover -> !chart && (provider == BD || row.editorial)
    is PlatformPage.Shelf -> row.shelf == ConceptShelf.PLAYLIST
    is PlatformPage.Library -> true
    is PlatformPage.Feed -> false
    is PlatformPage.Similar -> false
}

internal fun CloudPage<Song>.canAdvance(offset: Int, added: Int): Boolean =
    hasMore && nextOffset > offset && added > 0

internal suspend fun ConceptBridge.newSongs(round:Int):List<Song> {
    val batch=linkedMapOf<String,Song>()
    for(i in 0..2) {
        val offset=((round%3)*3+i)*CatalogClient.SIZE
        val page=try { conceptSongs(discovery(ConceptShelf.NEW,offset) ?: break,offset) }
            catch(e:kotlinx.coroutines.CancellationException){ throw e }
            catch(_:Exception){ break }
        val before=batch.size
        page.items.forEach { batch.putIfAbsent(it.key,it) }
        if(batch.size==before || !page.hasMore) break
    }
    return batch.values.toList()
}

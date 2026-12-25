// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import androidx.lifecycle.viewModelScope
import btm.m.auraplayer.AuraViewModel
import kotlinx.coroutines.*
import org.json.JSONArray

/** IDs stay opaque: local UUIDs, platform IDs and user-owned shelf keys are not interchangeable. */
data class PlaylistSearchTarget(val provider: String, val id: String, val title: String, val cover: String = "",
    val count: Int? = null, val owner: String? = null, val kind: String = "native") {
    val key get() = "$provider:$kind:$owner:$id"
    internal fun hit(): MusicSearchHit {
        val label = when(provider) {
            KG -> "酷狗概念版"
            KG_APP -> "酷狗音乐"
            KW -> "酷我音乐"
            QS -> "汽水音乐"
            BD -> "波点音乐"
            PROVIDER_QQ -> "QQ音乐"
            "netease" -> "网易云音乐"
            else -> "本地"
        }
        val scope = when (kind) {
            "account" -> "我的歌单"
            "soda" -> "已收藏"
            "shelf", "editorial" -> "精选歌单"
            else -> ""
        }
        return MusicSearchHit(id.toLongOrNull() ?: 0L, SearchCategory.PLAYLIST, title,
            listOf(label, scope, count?.takeIf { it > 0 }?.let { "$it 首" }.orEmpty())
                .filter(String::isNotBlank).joinToString(" · "), cover, cloud = provider != "local", playlist = this)
    }
}

internal fun playlistHits(rows: JSONArray, provider: String): List<MusicSearchHit> =
    (0 until rows.length()).mapNotNull { i ->
        val item = rows.optJSONObject(i) ?: return@mapNotNull null
        fun field(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
            item.optString(key).trim().takeUnless { it.isBlank() || it == "null" }
        }.orEmpty()
        val id = listOf("dissid","tid","id","docid").firstNotNullOfOrNull {
            field(it).toLongOrNull()?.takeIf { n -> n > 0 }
        } ?: return@mapNotNull null
        val title = field("dissname","diss_name","name","title").replace(Regex("</?(?:em|em_hi|b)>"),"")
        if (title.isBlank()) return@mapNotNull null
        PlaylistSearchTarget(provider, id.toString(), title, field("coverImgUrl","imgurl","diss_cover","logo","cover")
            .let { if (it.startsWith("http://qpic.y.qq.com/")) "https://" + it.removePrefix("http://") else it },
            field("trackCount","song_count","songnum","songNum","song_cnt").toIntOrNull()).hit()
    }.distinctBy { it.key }

internal fun matchLists(query: String, pool: List<PlaylistSearchTarget>): List<MusicSearchHit> {
    val words = query.trim().split(Regex("""\s+""")).map(Recording::canonical).filter(String::isNotBlank)
    if (words.isEmpty()) return emptyList()
    val exact = words.joinToString("")
    return pool.distinctBy { it.key }.map { it to Recording.canonical(it.title) }
        .filter { (_, title) -> words.all { title.contains(it) } }
        .sortedBy { (_, title) -> when { title == exact -> 0; title.startsWith(exact) -> 1; else -> 2 } }
        .map { it.first.hit() }
}

internal fun weavePlaylists(pages: List<List<MusicSearchHit>>): List<MusicSearchHit> = buildList {
    val seen = hashSetOf<String>()
    repeat(pages.maxOfOrNull { it.size } ?: 0) { i ->
        for (page in pages) {
            val hit = page.getOrNull(i) ?: continue
            if (seen.add(hit.key)) add(hit)
        }
    }
}

internal suspend fun AuraViewModel.searchLists(query:String, source:String, offset:Int):CloudPage<MusicSearchHit> {
    val q = query.trim().take(256)
    if (source == "local") {
        val rows = history.playlists().map { PlaylistSearchTarget("local", it.id, it.name, count = it.songKeys.size) }
        return CloudPage(matchLists(q, rows),0,false)
    }
    val providers = settings.value.activePlatforms.filter { source == MIX || it == source }
    val qqOwner = qqAccount?.userId
    val netOwner = account?.userId
    val pages = supervisorScope {
        providers.map { id -> async {
            fun nativeLists() = when (id) {
                "netease" -> cloudPlaylists
                PROVIDER_QQ -> qqPlaylists
                else -> emptyList()
            }
            val own = mutableListOf<PlaylistSearchTarget>()
            val account = if (id in catalogSources) catalogAccount(id) else null
            val owner = account?.profile?.id
            val epoch = account?.loginEpoch
            if (owner != null) checkNotNull(account).profile?.lists.orEmpty().forEach {
                own += PlaylistSearchTarget(id,it.key,it.name,it.cover,it.count,owner,"account")
            }
            val remote = try {
                withTimeoutOrNull(7500) {
                    when (id) {
                        "netease" -> app.api.searchCategory(q, SearchCategory.PLAYLIST, offset * 50)
                        PROVIDER_QQ -> app.qq.searchCategory(q, SearchCategory.PLAYLIST, offset)
                        else -> {
                            if (offset == 0) when (id) {
                                KG, KG_APP -> app.concept.discovery(ConceptShelf.CHANNELS)?.let { data ->
                                    conceptCollections(data,ConceptShelf.CHANNELS).forEach {
                                        own += PlaylistSearchTarget(id,it.id,it.title,it.cover,kind="shelf")
                                    }
                                }
                                QS -> if (owner != null) checkNotNull(account).sodaCollections().filter { it.type == "playlist" }.forEach {
                                    own += PlaylistSearchTarget(QS,it.id,it.title,it.cover,it.count,owner,"soda")
                                }
                                KW, BD -> withContext(Dispatchers.IO) {
                                    if (id == BD) BodianClient.plaza(app,0)
                                    else KuwoClient.editorialLists() + KuwoClient.hotShelves(0).items
                                }.forEach { own += PlaylistSearchTarget(id,it.id,it.title,it.cover,it.count,
                                    kind=if(it.editorial) "editorial" else "shelf") }
                            }
                            CloudPage<MusicSearchHit>(emptyList(),0,false)
                        }
                    }
                }
            } catch (e:CancellationException) { throw e } catch (_:Exception) { null }
            ensureActive()
            if (epoch != account?.loginEpoch || owner != account?.profile?.id || !cloudEnabled ||
                id !in settings.value.activePlatforms) return@async null
            if (offset == 0) nativeLists().forEach { row ->
                val name = if (row.specialType == 5 && !row.name.contains("喜欢")) "我的喜欢 · ${row.name}" else row.name
                own += PlaylistSearchTarget(id, row.id.toString(), name, row.artwork, row.count)
            }
            val local = if (offset == 0) matchLists(q,own) else emptyList()
            if (remote == null && local.isEmpty()) null else
                CloudPage((local + remote?.items.orEmpty()).distinctBy { it.key },if (id == PROVIDER_QQ && remote != null) remote.nextOffset else offset + 1,remote?.hasMore==true)
        } }.awaitAll().filterNotNull()
    }
    if (pages.isEmpty() && providers.isNotEmpty()) throw java.io.IOException("PLAYLIST_SEARCH_UNAVAILABLE")
    if ((PROVIDER_QQ in providers && qqOwner != qqAccount?.userId) ||
        ("netease" in providers && netOwner != account?.userId)) throw java.io.IOException("ACCOUNT_CHANGED")
    return CloudPage(weavePlaylists(pages.map { it.items }),
        if (source == PROVIDER_QQ) pages.singleOrNull()?.nextOffset ?: (offset + 1) else offset + 1,
        pages.any { it.hasMore })
}

internal fun AuraViewModel.openListTarget(row:PlaylistSearchTarget) {
    val id = row.provider
    if (id == "local") {
        val list = history.playlists().firstOrNull { it.id == row.id } ?: return
        openCollection(MusicCollection("playlist:${list.id}",list.name,"",localPlaylistTracks(list)))
        return
    }
    if (!cloudEnabled || id !in settings.value.activePlatforms) return
    when {
        id == PROVIDER_QQ || id == "netease" -> openCloudPlaylist(CloudPlaylist(row.id.toLongOrNull() ?: return,
            row.title,row.count ?: 0,row.cover,provider=if(id == PROVIDER_QQ) id else ""))
        row.kind == "account" -> {
            val me = catalogAccount(id).profile?.takeIf { it.id == row.owner } ?: return
            val list = me.lists.orEmpty().firstOrNull { it.key == row.id } ?: return
            openPlatformPlaylist(id,me.id,list,list.cover)
        }
        id == KG || id == KG_APP -> openPlatformShelf(ConceptCollection(row.id,row.title,row.cover,ConceptShelf.PLAYLIST),id)
        id == QS -> viewModelScope.launch {
            val acc = catalogAccount(QS)
            if (acc.profile?.id != row.owner) return@launch
            val epoch = acc.loginEpoch
            val tracks = acc.sodaPlaylistSongs(row.id)
            ensureActive()
            if (acc.loginEpoch != epoch || !cloudEnabled || QS !in settings.value.activePlatforms) return@launch
            if (tracks.isNotEmpty()) openPlatformSongs(QS,row.title,tracks)
        }
        id == BD || id == KW -> openDiscovery(id,CatalogShelf(row.id,row.title,row.cover,row.count,row.kind=="editorial"),false)
    }
}

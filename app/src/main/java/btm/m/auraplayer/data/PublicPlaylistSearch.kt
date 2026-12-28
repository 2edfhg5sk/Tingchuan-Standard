// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

private const val LIST_SIZE = 20

/** Public directory metadata only. A Kugou shelf opens by global collection ID, not specialid. */
internal suspend fun publicPlaylistPage(id: String, query: String, offset: Int): CloudPage<MusicSearchHit> =
    withContext(Dispatchers.IO) {
        require(id == KW || id == KG || id == KG_APP)
        val url = if (id == KW) {
            "https://search.kuwo.cn/r.s".toHttpUrl().newBuilder()
                .addQueryParameter("ft", "playlist").addQueryParameter("all", query)
                .addQueryParameter("pn", offset.toString()).addQueryParameter("rn", LIST_SIZE.toString())
                .addQueryParameter("rformat", "json").addQueryParameter("encoding", "utf8")
        } else {
            "https://mobiles.kugou.com/api/v3/search/special".toHttpUrl().newBuilder()
                .addQueryParameter("keyword", query).addQueryParameter("format", "json")
                .addQueryParameter("page", (offset+1).toString()).addQueryParameter("pagesize", LIST_SIZE.toString())
        }
        val request = Request.Builder().url(url.build()).header("User-Agent", "Mozilla/5.0").build()
        CloudHttpClient.api.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("LIST_HTTP_" + response.code)
            parsePublicPlaylists(id, response.body?.string().orEmpty(), offset)
        }
    }

internal fun parsePublicPlaylists(id: String, body: String, offset: Int): CloudPage<MusicSearchHit> {
    val kuwo = id == KW
    val data = if (kuwo) parseLooseKuwoJson(body) else JSONObject(body).optJSONObject("data")
    val rows = data?.optJSONArray(if (kuwo) "abslist" else "info") ?: throw IOException("LIST_FORMAT")
    val total = data.optInt(if (kuwo) "TOTAL" else "total").takeIf { it > 0 }
    val hits = (0 until rows.length()).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val key = if (kuwo) row.optString("playlistid",row.optString("DC_TARGETID"))
            else row.optString("gid",row.optString("global_collection_id"))
        val name = row.optString(if (kuwo) "name" else "specialname").replace(Regex("<[^>]+>"), "").trim()
        if (name.isBlank() || name == "null" || key == "null" || !key.matches(Regex("[A-Za-z0-9_-]{1,96}"))) return@mapNotNull null
        val cover = if (kuwo) row.optString("hts_pic",row.optString("pic"))
            else row.optString("imgurl").replace("{size}", "240")
        PlaylistSearchTarget(id,key,name,cover.replaceFirst("http://","https://"),
            row.optInt(if (kuwo) "songnum" else "songcount",-1).takeIf { it >= 0 }, kind="directory").hit()
    }.distinctBy { it.key }
    return CloudPage(hits,offset+1,searchWindowHasMore(rows.length(),(offset+1)*LIST_SIZE,LIST_SIZE,total),total)
}

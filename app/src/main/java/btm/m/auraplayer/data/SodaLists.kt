// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject
import java.io.IOException

/** A share page's chartTracks is a changing recommendation strip, not a ranked list. */
internal object SodaLists {
    data class Chart(val id: String, val title: String, val songs: List<Song>, val total: Int? = null,
                     val fromCache: Boolean = false) {
        val complete get() = songs.isNotEmpty() && total != null && songs.size >= total
    }
    private val idPattern = Regex("[0-9]{10,22}")
    private val known = listOf(Chart("7036274230471712007", "热歌榜", emptyList()),
        Chart("7060812597884869927", "新歌榜", emptyList()), Chart("7061475546400005410", "欧美榜", emptyList()))
    private data class Snapshot(val at: Long, val endpoint: String, val rows: List<Chart>)
    @Volatile private var discovery: Snapshot? = null
    private val details = mutableMapOf<String, Snapshot>()
    private fun Snapshot?.fresh() = this != null && endpoint == SodaClient.apiBase &&
        System.currentTimeMillis() - at in 0L..600000L

    fun parseDiscovery(root: JSONObject): List<Chart> {
        val blocks = (root.optJSONObject("data") ?: root).optJSONArray("blocks") ?: return emptyList()
        val found = linkedMapOf<String, Chart>()
        for (i in 0 until blocks.length()) {
            val block = blocks.optJSONObject(i) ?: continue
            val inner = block.optJSONArray("inner_block") ?: continue
            for (j in 0 until inner.length()) {
                val item = inner.optJSONObject(j) ?: continue
                if (item.optString("type") != "discover_track_top_list" && block.optString("type") != "discover_top_song_list") continue
                val id = item.optString("inner_block_id").takeIf(idPattern::matches) ?: continue
                val title = item.optString("title").trim().takeIf { it.isNotBlank() } ?: continue
                val rows = item.optJSONArray("resources")
                val songs = (0 until (rows?.length() ?: 0)).mapNotNull { index ->
                    val entry = rows?.optJSONObject(index) ?: return@mapNotNull null
                    val entity = entry.optJSONObject("entity") ?: entry
                    SodaClient.mediaTrack(entity.optJSONObject("ranked_track") ?: entity)
                }.distinctBy { it.key }
                found.putIfAbsent(id, Chart(id, title, songs, item.optInt("count_tracks").takeIf { it > 0 }))
            }
        }
        return found.values.toList()
    }
    fun parseChart(root: JSONObject, expected: String): Chart? {
        val chart = (root.optJSONObject("data") ?: root).optJSONObject("chart") ?: return null
        if (chart.optString("id") != expected || !expected.matches(idPattern)) return null
        val rows = chart.optJSONArray("track_ranks") ?: return null
        val songs = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(SodaClient::mediaTrack) }
            .distinctBy { it.key }
        if (songs.isEmpty()) return null
        return Chart(expected, chart.optString("title"), songs, chart.optInt("count_tracks").takeIf { it > 0 })
    }
    @Synchronized fun charts(refresh: Boolean = false): List<Chart> {
        val last = discovery
        if (!refresh && last.fresh()) return last!!.rows
        val rows = runCatching { parseDiscovery(SodaClient.discover()) }.getOrDefault(emptyList())
        if (rows.isEmpty()) return last?.takeIf { it.endpoint == SodaClient.apiBase }?.rows ?: known
        discovery = Snapshot(System.currentTimeMillis(), SodaClient.apiBase, rows)
        return rows
    }
    // A discover block may be a preview, even when the API omits count_tracks.
    // Keep a known complete list through a partial refresh and make retries explicit.
    internal fun choose(chart: Chart, result: Chart?, previous: Chart?): Chart {
        val detail = result?.takeIf { it.id == chart.id }?.let { row ->
            row.copy(title = row.title.ifBlank { chart.title }, total = row.total ?: chart.total)
        }
        if (detail?.complete == true) return detail
        val preview = chart.copy(total = detail?.total ?: chart.total)
        if (preview.complete) return preview
        previous?.takeIf { it.id == chart.id && it.complete }?.let { return it.copy(fromCache = true) }
        return if (detail != null && detail.songs.size >= preview.songs.size) detail else preview
    }
    fun full(chart: Chart, refresh: Boolean = false): Chart {
        val cached = synchronized(details) { details[chart.id] }
        if (!refresh && cached.fresh()) return cached!!.rows.single()
        val result = runCatching { parseChart(SodaClient.chart(chart.id), chart.id) }.getOrNull()
        val previous = cached?.takeIf { it.endpoint == SodaClient.apiBase }?.rows?.singleOrNull()
        val best = choose(chart, result, previous)
        if (best.complete && !best.fromCache && result != null) synchronized(details) {
            details[chart.id] = Snapshot(System.currentTimeMillis(), SodaClient.apiBase, listOf(best))
        }
        MusicSourceLog.resolve("soda chart id=${chart.id} rows=${best.songs.size} total=${best.total ?: -1} detail=${result != null}")
        return best
    }

    /** The cursor counts all slots, including hidden ones. A short page need not be the end. */
    fun <T> collect(key: (T) -> String, fetch: (Int) -> CloudPage<T>): List<T> {
        val result = linkedMapOf<String, T>()
        var cursor = 0
        var stagnant = 0
        while (true) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val page = fetch(cursor)
            val before = result.size
            page.items.forEach { result.putIfAbsent(key(it), it) }
            stagnant = if (result.size == before) stagnant + 1 else 0
            if (!page.hasMore || page.nextOffset <= cursor) break
            if (stagnant >= 4) throw IOException("SODA_CURSOR_STALLED")
            cursor = page.nextOffset
        }
        return result.values.toList()
    }
}

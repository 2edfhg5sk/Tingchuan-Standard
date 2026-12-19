package btm.m.auraplayer.data

import org.json.JSONObject

internal object SodaModes {
    private val genres = mapOf("Chinese Pop" to "华语流行", "DJ" to "DJ", "Hip Hop/Rap" to "说唱",
        "Chinese Style" to "国风", "Folk" to "民谣", "Chinese Folk" to "民谣", "Cantopop" to "粤语",
        "K-Pop" to "K-pop", "Electronic" to "电音", "Electro Pop" to "电音", "R&B/Soul" to "R&B",
        "Easy Listening" to "轻音乐", "Rock" to "摇滚", "Classical" to "古典", "Country" to "乡村")
    private val labels = (genres + genres.values.associateWith { it } + mapOf(
        "Mandopop" to "华语流行", "Cantonese Pop" to "粤语", "Hip-Hop" to "说唱",
        "Rap" to "说唱", "EDM" to "电音", "Jazz" to "爵士", "R&B" to "R&B",
        "Blues" to "蓝调", "Instrumental" to "纯音乐", "Dance" to "舞曲",
        "中国风" to "国风", "电子" to "电音", "日语" to "日语", "英语" to "英语"
    )).mapKeys { it.key.lowercase() }
    private val languages = mapOf("CT" to "粤语", "YUE" to "粤语", "EN" to "英语", "JA" to "日语", "KO" to "韩语")
    fun tags(row: JSONObject) = buildSet {
        fun accept(text: String?) { text?.trim()?.lowercase()?.let(labels::get)?.let { add(it) } }
        val tags = row.optJSONArray("tags")
        for (i in 0 until (tags?.length() ?: 0)) {
            val item = tags?.optJSONObject(i)
            if (item == null) accept(tags?.optString(i)) else {
                accept(item.optString("tag_name"))
                for (key in listOf("first_level_tag", "second_level_tag", "third_level_tag"))
                    accept(item.optJSONObject(key)?.optString("tag_name"))
            }
        }
        val langs = row.optJSONArray("lang_codes")
        for (i in 0 until (langs?.length() ?: 0)) languages[langs?.optString(i)?.uppercase()]?.let { add(it) }
    }.toList()

    fun groups(tracks: List<Song>, recent: List<Song>, saved: List<Song>): Map<String,List<Song>> {
        // A chart row sometimes supplies tags absent from the directory row of the same recording.
        val pool = expand(tracks, emptyList())
        val familiar = (recent + saved).filter { it.provider == QS }.distinctBy { it.key }
        val known = familiar.mapTo(hashSetOf()) { it.key }
        val tagged = linkedMapOf<String, MutableList<Song>>()
        for (song in pool) for (tag in song.listeningTags) {
            if (tag.isNotBlank() && tag !in reserved) tagged.getOrPut(tag) { mutableListOf() }.add(song)
        }
        return buildMap {
            put("默认模式", pool)
            put("熟悉模式", familiar)
            put("新鲜模式", pool.filterNot { it.key in known })
            tagged.entries.sortedWith(compareByDescending<Map.Entry<String, List<Song>>> { it.value.size }.thenBy { it.key })
                .forEach { put(it.key,it.value) }
        }
    }
    // Keep a mode available during loading and on empty responses, without truncating the account queue.
    fun cardTracks(feed: List<Song>, groups: Map<String, List<Song>>, name: String): List<Song> =
        feed.ifEmpty { groups[name].orEmpty().take(30) }

    // Keep the largest real categories even when the first directory is small.
    fun homeCategories(groups: Map<String, List<Song>>) = groups.entries
        .filter { it.key !in reserved && it.value.size >= 5 }
        .sortedByDescending { it.value.size }
        .distinctBy { entry -> entry.value.take(30).map { it.key }.toSet() }
        .take(3)

    fun expand(pool:List<Song>, next:List<Song>):List<Song> =
        (pool + next).filter { it.provider == QS }.groupBy { it.key }.values.map { versions ->
            val tags = versions.flatMap { it.listeningTags }.distinct()
            versions.first().let { if (it.listeningTags == tags) it else it.copy(listeningTags = tags) }
        }

    fun seeds(pool:List<Song>, mode:String, visited:Set<String>):List<Song> {
        val eligible = pool.filter { it.provider==QS && it.key !in visited }
        val exact = eligible.filter { mode in it.listeningTags }
        return (exact.distinctBy { it.artist } + exact + eligible.distinctBy { it.artist } + eligible).distinctBy { it.key }.take(3)
    }
    private val reserved = setOf("默认模式", "熟悉模式", "新鲜模式", "分类")
    data class Queue(val songs: List<Song>, val exact: Int)
    fun queue(groups: Map<String,List<Song>>, name: String): Queue {
        val matches = groups[name].orEmpty()
        return Queue(matches, matches.size)
    }
}

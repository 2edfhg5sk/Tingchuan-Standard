// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import java.text.Normalizer

internal const val MIX = "mix"
internal fun validRecentKey(source:String,key:String):Boolean = when(source) {
    "netease" -> key.startsWith("cloud:") && key.removePrefix("cloud:").toLongOrNull()!=null
    else -> source in nativeSources && key.startsWith("cloud:$source:") && key.substringAfterLast(':').isNotBlank()
}
/** One edition of the combined feed. A play or a like changes the next refresh only. */
internal class MixEdition {
    private var context:List<Any?>?=null
    private var edition=emptyList<Song>()
    fun current(scope:List<Any?>):List<Song> = if(scope==context) edition else emptyList()
    fun publish(scope:List<Any?>, items:List<Song>):List<Song> {
        if(scope!=context || items.isNotEmpty()) {
            context=scope.toList()
            edition=items.distinctBy { it.key }.take(25)
        }
        return edition
    }
}
internal object MixRank {
    fun timeline(rows:List<Song>,enabled:Set<String>,time:(Song)->Long):List<Song> = rows.asSequence()
        .filter { source(it) in enabled }.distinctBy { it.key }.map { it to time(it) }
        .sortedByDescending { it.second }.map { it.first }.toList()
    private val spaces = Regex("[\\s\\p{Z}]+")
    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase().replace(spaces, " ").trim()
    private fun identity(song: Song) = if (song.artist.isBlank() || song.title.isBlank()) song.key
        else norm(song.title) + "\u0000" + norm(song.artist)
    fun source(song: Song) = if (!song.cloud) "local" else song.provider.ifBlank { "netease" }

    /** Source-local scores, then fair rounds. No changes to the chosen recording or playback key. */
    fun songs(pools: List<List<Song>>, history: List<Song>, favorites: List<Song>, limit: Int = 25): List<Song> {
        if (limit <= 0) return emptyList()
        val liked = favorites.mapTo(hashSetOf(), ::identity)
        val recent = history.take(24).mapTo(hashSetOf(), ::identity)
        val affinity = (history.take(24) + favorites.take(48)).filter { it.artist.isNotBlank() }
            .groupingBy { norm(it.artist) }.eachCount()
        val ranked = pools.map { pool -> pool.take(60).distinctBy { it.key }.withIndex().sortedByDescending { (i, song) ->
            val key = identity(song)
            60 - i + (affinity[norm(song.artist)] ?: 0).coerceAtMost(4) * 7 +
                (if (key in liked) 14 else 0) - (if (key in recent) 22 else 0)
        }.map { it.value }.toMutableList() }
        val result = mutableListOf<Song>()
        val seen = hashSetOf<String>()
        val keys = hashSetOf<String>()
        var lastArtist = ""
        while (result.size < limit) {
            val before = result.size
            for (pool in ranked) {
                pool.removeAll { it.key in keys || identity(it) in seen }
                if (pool.isEmpty()) continue
                val index = pool.indexOfFirst { norm(it.artist) != lastArtist }.coerceAtLeast(0)
                val song = pool.removeAt(index)
                result.add(song); seen.add(identity(song)); keys.add(song.key)
                lastArtist = norm(song.artist)
                if (result.size == limit) break
            }
            if (before == result.size) break
        }
        return result
    }

    fun <T> shelves(pools: List<List<T>>, limit: Int = 32): List<T> = buildList {
        for (i in 0 until (pools.maxOfOrNull { it.size } ?: 0)) {
            for (pool in pools) {
                if (size >= limit) return@buildList
                if (i < pool.size) add(pool[i])
            }
        }
    }
}

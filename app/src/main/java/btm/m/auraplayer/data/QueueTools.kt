// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** The position is the position in the unfiltered Media3 playlist, including duplicate entries. */
internal data class QueueDisplayItem(val id: String, val originalIndex: Int, val song: Song)

internal fun buildQueueDisplayItems(songs: List<Song>): List<QueueDisplayItem> {
    val counts = HashMap<String, Int>(songs.size)
    return songs.mapIndexed { index, song ->
        val key = song.key
        val occurrence = counts.getOrDefault(key, 0)
        counts[key] = occurrence + 1
        QueueDisplayItem("$key#$occurrence", index, song)
    }
}

private val words = Regex("[\\s　]+")
internal fun searchQueue(rows: List<QueueDisplayItem>, input: String): List<QueueDisplayItem> {
    val query = input.trim()
    if (query.isEmpty()) return rows
    val terms = query.split(words)
    return rows.filter { (_, index, song) ->
        terms.all { term ->
            val number = if (term.startsWith('#')) term.drop(1).toIntOrNull() else null
            if (number != null) index + 1 == number
            else song.title.contains(term, ignoreCase = true) || song.artist.contains(term, ignoreCase = true) ||
                song.album.contains(term, ignoreCase = true) || song.fileName.contains(term, ignoreCase = true)
        }
    }
}

/** Keep the exact playing occurrence. Songs with the same name on different platforms stay distinct. */
internal fun uniqueQueueIndices(keys: List<String>, current: Int): List<Int> {
    if (current !in keys.indices) return keys.indices.toList()
    val seen = hashSetOf(keys[current])
    return keys.indices.filter { it == current || keys[it].isBlank() || seen.add(keys[it]) }
}

internal data class QueuePatch(val from: Int, val until: Int, val insert: List<Int>)

/** Both lists contain original indices. Edit the right side first so the left bounds stay valid.
 * Trim common ends on either side, never replacing the playing MediaItem, even on undo. */
internal fun queuePatches(source: List<Int>, target: List<Int>, anchor: Int): List<QueuePatch> {
    val a = source.indexOf(anchor)
    val b = target.indexOf(anchor)
    require(a >= 0 && b >= 0)
    return buildList {
        fun side(startA: Int, endA: Int, startB: Int, endB: Int) {
            var left = 0
            val common = minOf(endA - startA, endB - startB)
            while (left < common && source[startA + left] == target[startB + left]) left++
            var right = 0
            while (left + right < common && source[endA - right - 1] == target[endB - right - 1]) right++
            if (startA + left != endA - right || startB + left != endB - right) {
                add(QueuePatch(startA + left, endA - right, target.subList(startB + left, endB - right)))
            }
        }
        side(a + 1, source.size, b + 1, target.size)
        side(0, a, 0, b)
    }
}

internal fun queuePlaylistSongs(
    tracks: List<Song>, localKeys: Set<String>, enabledPlugins: Set<String>, cloudEnabled: Boolean,
): List<Song> = tracks.asSequence().filter { song ->
    when {
        song.cloud -> cloudEnabled && (song.canRestoreNativeFavorite() ||
            (song.isCatalog && song.uri.startsWith("aura://catalog/${song.provider}/") &&
                '?' !in song.uri && '#' !in song.uri && song.uri.substringAfterLast('/').isNotBlank()))
        song.key in localKeys -> true
        else -> song.workshopPluginId in enabledPlugins
    }
}.distinctBy(Song::key).toList()

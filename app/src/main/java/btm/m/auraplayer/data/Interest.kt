// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import androidx.compose.runtime.*

/** Only store a fingerprint of a recording. No account IDs, links or listening data leave the device. */
internal fun interestId(song: Song): String = CloudMetadataCache.digest(HomeSingles.recording(song)).take(32)

internal class InterestStore(context: Context) {
    private val store = context.getSharedPreferences("choravia.interest", Context.MODE_PRIVATE)
    var marks by mutableStateOf(store.getString("marks", "").orEmpty().split(',').takeLast(1000)
        .filter { it.length == 33 && it.first() in "+-" }.associate { it.drop(1) to if (it.first()=='+') 1 else -1 })
        private set
    fun mark(song: Song, vote: Int) {
        require(vote in -1..1)
        val key = interestId(song)
        val updated = LinkedHashMap(marks)
        updated.remove(key)
        if (vote != 0) updated[key] = vote
        while (updated.size > 1000) updated.remove(updated.keys.first())
        store.edit().putString("marks", updated.entries.joinToString(",") { (k,v) -> (if (v > 0) "+" else "-") + k }).apply()
        marks = updated
    }
}

/** Official candidates are a weak prior, not evidence that the user listened. Never remove a row. */
internal fun orderEdition(rows: List<Song>, marks: Map<String, Int>, original: List<Song> = emptyList()): List<Song> {
    if (rows.size < 2 || (marks.isEmpty() && original.isEmpty())) return rows
    val artists = original.take(160).map { it.artist.trim().lowercase() }.filter { it.isNotBlank() }
        .groupingBy { it }.eachCount()
    val result = rows.withIndex().sortedBy { (index, song) ->
        val vote = if (marks.isEmpty()) 0 else marks[interestId(song)] ?: 0
        val affinity = (artists[song.artist.trim().lowercase()] ?: 0).coerceAtMost(3)
        index - vote * (rows.size + 5) - affinity
    }.map { it.value }
    return result
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import androidx.compose.runtime.*

/** Only store a fingerprint of a recording. No account IDs, links or listening data leave the device. */
private val fingerprints = object : LinkedHashMap<String, String>(256, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 4096
}

// Keep the existing preference format. Compute each digest once, outside sorting comparisons.
private fun fingerprint(value: String): String {
    synchronized(fingerprints) { fingerprints[value]?.let { return it } }
    val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    val hex = "0123456789abcdef"
    val result = buildString(32) {
        for (i in 0 until 16) {
            val byte = bytes[i].toInt()
            append(hex[(byte ushr 4) and 15]); append(hex[byte and 15])
        }
    }
    synchronized(fingerprints) { fingerprints[value] = result }
    return result
}

internal fun interestId(song: Song) = fingerprint(HomeSingles.recording(song))

internal fun Map<String, Int>.voteFor(song: Song): Int = if (isEmpty()) 0
    else this[interestId(song)] ?: 0

internal fun List<Song>.recommended(marks: Map<String, Int>): List<Song> =
    if (isEmpty() || !marks.containsValue(-1)) this else filterNot { marks.voteFor(it) < 0 }

internal class InterestStore(context: Context) {
    private val store = context.getSharedPreferences("choravia.interest", Context.MODE_PRIVATE)
    var marks by mutableStateOf(store.getString("marks", "").orEmpty().split(',').takeLast(20000)
        .filter { it.length == 33 && it.first() in "+-" }.associate { it.drop(1) to if (it.first()=='+') 1 else -1 })
        private set
    fun mark(song: Song, vote: Int) {
        require(vote in -1..1)
        val updated = LinkedHashMap(marks)
        // One shared vote per recording: undoing on another provider clears it everywhere.
        val key = interestId(song)
        updated.remove(key)
        if (vote != 0) updated[key] = vote
        while (updated.size > 20000) updated.remove(updated.keys.first())
        store.edit().putString("marks", updated.entries.joinToString(",") { (k,v) -> (if (v > 0) "+" else "-") + k }).apply()
        marks = updated
    }
}

/** Explicit exclusions take priority over implicit signals, even with a single candidate. */
internal fun orderEdition(rows: List<Song>, marks: Map<String, Int>, original: List<Song> = emptyList()): List<Song> {
    val eligible = rows.recommended(marks)
    if (eligible.size < 2 || (marks.isEmpty() && original.isEmpty())) return eligible
    val artists = original.take(160).map { it.artist.trim().lowercase() }.filter { it.isNotBlank() }
        .groupingBy { it }.eachCount()
    val result = eligible.mapIndexed { index, song ->
        val vote = marks.voteFor(song)
        val affinity = (artists[song.artist.trim().lowercase()] ?: 0).coerceAtMost(3)
        (index - vote * 8 - affinity) to song
    }.sortedBy { it.first }.map { it.second }
    return result
}

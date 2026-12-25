// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import androidx.compose.runtime.*
import kotlinx.coroutines.Job

/** An edition is scoped to its home section, enabled providers and account revisions. */
internal class RecommendationSource(
    val lane: String,
    val identity: List<Any?>,
    val initialRound: Int,
    val limit: Int,
    val valid: () -> Boolean,
    val load: suspend (round: Int, exclude: Set<String>) -> List<Song>,
) {
    fun sameAs(other: RecommendationSource) = lane == other.lane && identity == other.identity
}

internal data class RecommendedTail(val from: Int, val additions: List<Song>)

/** Owned by one play request. A coincidental song match never grants access to another playlist. */
internal class RecommendationQueue(val source: RecommendationSource, initial: List<Song>) {
    var job: Job? = null
    var busy by mutableStateOf(false)
    var round = source.initialRound
    private var expected = initial.map(Song::key)
    private val visited = hashSetOf<String>()
    private var attempted: String? = null
    private var generation = 0L
    private var edited = false

    fun begin(): Long {
        generation++
        job?.cancel()
        busy = false
        return generation
    }
    fun accepts(ticket: Long) = ticket == generation && source.valid()
    fun finish(ticket: Long) { if (ticket == generation) busy = false }
    fun markAttempt(key: String) { attempted = key }
    fun needsMore(index: Int, size: Int, key: String, repeatOne: Boolean, shuffled: Boolean): Boolean {
        if (index !in 0 until size) return false
        visited.add(key)
        if (busy || repeatOne || attempted == key) return false
        return if (shuffled) size - visited.size <= 2 else size - index <= 3
    }

    fun plan(keys: List<String>, index: Int, rows: List<Song>, replace: Boolean, shuffled: Boolean): RecommendedTail? {
        if (index !in keys.indices || rows.isEmpty()) return null
        // A manual insert, edit or shuffle owns its playback order. Only append in that case.
        if (keys != expected) edited = true
        val from = if (replace && !edited && !shuffled) index + 1 else keys.size
        val seen = keys.take(from).toHashSet().apply { addAll(visited) }
        val fresh = rows.asSequence().filter { seen.add(it.key) }.take(source.limit).toList()
        if (fresh.isEmpty() || keys.drop(from) == fresh.map(Song::key)) return null
        return RecommendedTail(from, fresh)
    }

    fun applied(keys: List<String>, change: RecommendedTail) {
        expected = keys.take(change.from) + change.additions.map(Song::key)
    }
}

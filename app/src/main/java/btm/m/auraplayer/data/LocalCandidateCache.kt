// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Main-thread only. One short-lived, account-scoped candidate batch per provider, never persisted. */
internal class LocalCandidateCache {
    private data class Batch(val scope: List<Any?>, val time: Long, val songs: List<Song>)
    private val batches = mutableMapOf<String, Batch>()
    fun read(provider: String, scope: List<Any?>, now: Long) = batches[provider]
        ?.takeIf { it.scope == scope && now - it.time in 0L..600000L }?.songs
    fun store(provider: String, scope: List<Any?>, now: Long, rows: List<Song>) {
        if (rows.isNotEmpty()) batches[provider] = Batch(scope.toList(), now, rows.take(150))
    }
}

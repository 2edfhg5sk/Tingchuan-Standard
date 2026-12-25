// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.withTimeoutOrNull

/** A catalogue row supplies an identity, never a reason to reorder the user's extensions. */
internal object RecoveryOrder {
    const val FINAL_MS = 12_500L

    data class Probe(val row: Song, val plugin: PlaybackInputs.Plugin?) {
        val key get() = plugin?.tag.orEmpty() to row.key
    }

    fun probes(original: Song, rows: List<Song>, active: Collection<String>,
               plugins: List<PlaybackInputs.Plugin>, skipped: Set<String>, sourceFirst: Boolean,
               independent: Boolean, scriptsOnly: Boolean = false): List<Probe> {
        val origin = MixRank.source(original)
        if (origin !in active) return emptyList()
        val eligible = rows.filter { row ->
            val provider = MixRank.source(row)
            row.cloud && provider in nativeSources && provider in active &&
                (!independent || (row.key != original.key && provider != origin))
        }.distinctBy { it.key }
        val scripts = plugins.distinctBy { it.id }.filterNot { it.tag in skipped }.flatMap { plugin ->
            eligible.filter { plugin.supports(MixRank.source(it)) }.map { Probe(it, plugin) }
        }
        if (scriptsOnly) return scripts
        val official = eligible.filter { it.key != original.key && it.key !in skipped && !it.vip }
            .map { Probe(it, null) }
        return if (sourceFirst) scripts + official else official + scripts
    }

    // A deadline or a cancelled queue cannot establish that a song is unavailable.
    suspend fun bounded(durationMs: Long = FINAL_MS, run: suspend () -> FusionSearch.LastPass): FusionSearch.LastPass =
        withTimeoutOrNull(durationMs) { run() } ?: FusionSearch.LastPass()
}

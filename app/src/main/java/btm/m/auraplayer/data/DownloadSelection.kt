// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Only compare independently validated files. A response may not obey the requested tier. */
internal object DownloadSelection {
    // Leave room for candidate search, one resolver and initial HTTP response.
    const val REFINE_MS = 3500L + DownloadBudget.RESOLVE_MS + 2500L
    data class Pick<T>(val value: T, val measured: String?)
    private fun distance(target: String, actual: String?): Int {
        val wanted = SourceQuality.codeRank(target) ?: return Int.MAX_VALUE
        val rank = AudioQuality.observedRank(actual) ?: return Int.MAX_VALUE
        // Prefer the nearer measured rate within a tier; retain source order on equal evidence.
        val rate = actual?.removePrefix("kbps:")?.toIntOrNull()
        val deviation = if (rate == null) 0 else when (wanted) {
            -1 -> kotlin.math.abs(rate - 96)
            0 -> kotlin.math.abs(rate - 128)
            1 -> kotlin.math.abs(rate - 192)
            else -> kotlin.math.abs(rate - 320)
        }
        return kotlin.math.abs(wanted - rank) * 2000 + deviation
    }

    // If the nominal tier returned a much poorer encoding, another tier on that
    // very same source may be closer. This is still inside the refinement budget.
    fun nearerTier(target:String?, attempted:String?, measured:String?, offered:Collection<String>):String? {
        if (target==null || attempted==null || measured==null) return null
        return AudioQuality.nearest(target,offered).firstOrNull {
            !AudioQuality.sameTier(it,attempted) && distance(target,it)<distance(target,measured)
        }
    }

    // A lookup deadline must not cancel an active, validated response. The
    // work stays a child of the save, so cancellation still closes the HTTP call
    // and joins it before another candidate can reuse the staging file.
    class Window {
        internal val ready = CompletableDeferred<Unit>()
        fun transferStarted() { ready.complete(Unit) }
    }

    private suspend fun <T> lookup(limit: Long, block: suspend Window.() -> T): T? = coroutineScope {
        if (limit <= 0L) return@coroutineScope null
        val window = Window()
        val work = async {
            try { window.block() } finally { window.ready.complete(Unit) }
        }
        if (withTimeoutOrNull(limit) { window.ready.await() } == null && !window.ready.isCompleted) {
            work.cancel()
            null
        } else work.await()
    }

    // A cold platform with many extensions should not monopolize all
    // resolver time. Never cancel a transfer that has passed the audio checks.
    suspend fun <T> initial(sliceMs:Long, attempt:suspend Window.()->T):T? =
        lookup(sliceMs,attempt)

    // Keep similarity order. Give another matching platform a turn before one
    // platform can spend the entire resolution budget on its other scripts.
    // null = this row has no more candidates. Only timed-out rows are resumed.
    suspend fun <T, R : Any> round(rows: List<T>, sliceMs: Long = 7000L,
                                  attempt: suspend Window.(T) -> R?): R? {
        val deferred = mutableListOf<T>()
        for (row in rows) {
            currentCoroutineContext().ensureActive()
            if (rows.size == 1) return Window().attempt(row)
            var completed = false
            val hit = lookup(sliceMs) {
                val value = attempt(row)
                completed = true
                value
            }
            currentCoroutineContext().ensureActive()
            if (hit != null) return hit
            if (!completed) deferred.add(row)
        }
        for (row in deferred) {
            currentCoroutineContext().ensureActive()
            Window().attempt(row)?.let { return it }
        }
        return null
    }

    // An optional refinement must never overwrite the first verified file. Keep the
    // earlier source on ties. Do not retry an original URL or an already downgraded request.
    suspend fun <T> refine(target: String?, attempted: String?, first: Pick<T>,
                           timeoutMs: Long = REFINE_MS, next: suspend Window.() -> Pick<T>?): Pick<T> {
        if (target == null || attempted == null || first.measured == null ||
            (target != attempted && distance(attempted, first.measured) == 0) ||
            distance(target, first.measured) in listOf(0, Int.MAX_VALUE)) return first
        var best = first
        val start = System.nanoTime()
        for (index in 0 until 2) {
            val remaining = timeoutMs - (System.nanoTime() - start) / 1_000_000L
            val candidate = lookup(remaining, next) ?: break
            val delta = distance(target, candidate.measured)
            if (delta < distance(target, best.measured)) best = candidate
            if (delta == 0) break
        }
        currentCoroutineContext().ensureActive()
        return best
    }
}

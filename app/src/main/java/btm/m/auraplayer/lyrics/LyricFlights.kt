// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** One producer per recording. Joiners receive the latest frame AND subsequent
 * improvements (e.g. timed text, translations). A cancelled waiter never owns
 * the producer. On early owner cancellation another collector can take over. */
internal class LyricFlights {
    private class Flight(val hasAlternative: Boolean) {
        var latest: ResolvedLyrics? = null
        val observers = mutableSetOf<Channel<ResolvedLyrics>>()
        @Volatile var finished = false
    }
    private val pending = mutableMapOf<String, Flight>()

    fun resolve(key: String, hasAlternative: Boolean, load: () -> Flow<ResolvedLyrics>): Flow<ResolvedLyrics> = flow {
        while (true) {
            val inbox = Channel<ResolvedLyrics>(Channel.UNLIMITED)
            val mine = Flight(hasAlternative)
            val owner = synchronized(pending) {
                val current = pending.getOrPut(key) { mine }
                if (current !== mine) {
                    current.latest?.let { inbox.trySend(it) }
                    current.observers.add(inbox)
                }
                current
            }
            if (owner !== mine) {
                var found = false
                try {
                    for (frame in inbox) {
                        if (frame.primaryLines.isNotEmpty()) found = true
                        if (found || !hasAlternative || owner.hasAlternative) emit(frame)
                    }
                } finally {
                    synchronized(pending) { owner.observers.remove(inbox) }
                    inbox.cancel()
                }
                if (owner.finished && (found || !hasAlternative || owner.hasAlternative)) return@flow
                continue
            }
            inbox.close()
            try {
                load().collect { frame ->
                    val observers = synchronized(pending) {
                        // An empty frame is terminal: a retry must not join a
                        // producer still unwinding cancelled HTTP requests.
                        if (frame.primaryLines.isEmpty() && pending[key] === mine) pending.remove(key)
                        mine.latest = frame
                        mine.observers.toList()
                    }
                    observers.forEach { it.trySend(frame) }
                    emit(frame)
                }
                mine.finished = true
            } finally {
                val observers = synchronized(pending) {
                    if (pending[key] === mine) pending.remove(key)
                    mine.observers.toList()
                }
                observers.forEach { it.close() }
            }
            return@flow
        }
    }
}

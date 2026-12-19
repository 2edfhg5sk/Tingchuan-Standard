package btm.m.auraplayer.lyrics

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Test
import org.junit.Assert.*

class LyricFlightsTest {
    private val first = ResolvedLyrics(listOf(LyricLine("A", null, 0, 1000, false, null, null, null)))
    private val improved = first.copy(networkLines = first.primaryLines)
    @Test fun retryDoesNotInheritAnEmptyFrameDuringCleanup() = runBlocking {
        val flights=LyricFlights()
        val cleanup=CompletableDeferred<Unit>()
        val firstJob=launch(start=CoroutineStart.UNDISPATCHED) {
            flights.resolve("x",false) { flow { emit(ResolvedLyrics(emptyList())); cleanup.await() } }.collect {}
        }
        val finish=CompletableDeferred<Unit>()
        val retry=async(start=CoroutineStart.UNDISPATCHED) {
            flights.resolve("x",false) { flow { emit(first); finish.await(); emit(improved) } }.toList()
        }
        cleanup.complete(Unit)
        firstJob.join()
        val other=async(start=CoroutineStart.UNDISPATCHED) {
            flights.resolve("x",false) { flow { error("lost retry") } }.toList()
        }
        finish.complete(Unit)
        assertEquals(listOf(first,improved),withTimeout(2000) { retry.await() })
        assertEquals(retry.await(),other.await())
    }
    @Test fun lateJoinerReceivesImprovements() = runBlocking {
        val flights = LyricFlights()
        val gate = CompletableDeferred<Unit>()
        var starts = 0
        val lyrics = flights.resolve("x", false) { flow {
            starts++
            emit(first)
            gate.await()
            emit(improved)
        } }
        val a = async(start = CoroutineStart.UNDISPATCHED) { lyrics.toList() }
        val b = async(start = CoroutineStart.UNDISPATCHED) { lyrics.toList() }
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { lyrics.collect {} }
        cancelled.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(listOf(first, improved), withTimeout(2000) { b.await() })
        assertEquals(b.await(), a.await())
        assertEquals(1, starts)
    }
    @Test fun cancelledProducerDoesNotStrandFollowers() = runBlocking {
        val flights = LyricFlights()
        val a = launch(start = CoroutineStart.UNDISPATCHED) {
            flights.resolve("x", false) { flow { awaitCancellation() } }.collect {}
        }
        val b = async(start = CoroutineStart.UNDISPATCHED) {
            flights.resolve("x", false) { flowOf(first) }.toList()
        }
        a.cancelAndJoin()
        assertEquals(listOf(first), withTimeout(2000) { b.await() })
    }
    @Test fun emptyPlainLookupDoesNotSuppressAnAlternative() = runBlocking {
        val flights = LyricFlights()
        val gate = CompletableDeferred<Unit>()
        val a = launch(start = CoroutineStart.UNDISPATCHED) {
            flights.resolve("x", false) { flow { gate.await(); emit(ResolvedLyrics(emptyList())) } }.collect {}
        }
        val b = async(start = CoroutineStart.UNDISPATCHED) {
            flights.resolve("x", true) { flowOf(first) }.toList()
        }
        gate.complete(Unit)
        a.join()
        assertEquals(listOf(first), withTimeout(2000) { b.await() })
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DownloadSelectionTest {
    @Test fun smartInitialYieldsOnlyBeforeVerifiedTransfer() = runBlocking {
        assertNull(DownloadSelection.initial(50) { kotlinx.coroutines.delay(1000); 1 })
        assertEquals(2,DownloadSelection.initial(100) {
            transferStarted()
            kotlinx.coroutines.delay(160)
            2
        })
    }
    @Test fun roundDoesNotSkipBestRecording() = runBlocking {
        val seen = mutableListOf<Int>()
        val pick = DownloadSelection.round(listOf(1,2,3)) { seen.add(it); it }
        assertEquals(listOf(1), seen)
        assertEquals(1, pick)
    }

    @Test fun roundResumesOnlyInterruptedRows() = runBlocking {
        val seen = mutableListOf<Int>()
        val pick = DownloadSelection.round(listOf(1,2,3), 100L) {
            seen.add(it)
            if (seen.size == 1) awaitCancellation()
            it.takeIf { it == 1 }
        }
        assertEquals(listOf(1,2,3,1), seen)
        assertEquals(1, pick)
    }

    @Test fun slowFirstProviderDoesNotBlockSecond() = runBlocking {
        val seen = mutableListOf<Int>()
        val pick = DownloadSelection.round(listOf(1,2,3), 100L) {
            seen.add(it)
            if (it == 1) awaitCancellation()
            it
        }
        assertEquals(listOf(1,2), seen)
        assertEquals(2, pick)
    }

    @Test fun singleProviderGetsFullTimeAndNoDuplicateAttempts() = runBlocking {
        var calls = 0
        val pick = DownloadSelection.round(listOf(1), 1L) { calls++; delay(25); it }
        assertEquals(1, calls)
        assertEquals(1, pick)
    }

    @Test fun roundHonorsOuterCancellation() = runBlocking {
        val seen = mutableListOf<Int>()
        try {
            DownloadSelection.round<Int, Int>(listOf(1,2)) { seen.add(it); throw CancellationException("stopped") }
            fail("cancelled save must not continue")
        } catch (_: CancellationException) {
            assertEquals(listOf(1), seen)
        }
    }

    @Test fun activeTransferOutlivesLookupSlice() = runBlocking {
        val seen = mutableListOf<Int>()
        val pick = DownloadSelection.round(listOf(1,2), 100L) {
            seen.add(it)
            transferStarted()
            delay(175)
            it
        }
        assertEquals(1,pick)
        assertEquals(listOf(1),seen)
    }

    @Test fun preciseTransferOutlivesRefinementWindow() = runBlocking {
        val best = DownloadSelection.refine("flac","flac",hit(1,"320k"),100L) {
            transferStarted()
            delay(175)
            hit(2,"flac")
        }
        assertEquals(2,best.value)
    }

    @Test fun slowTransferStillHonorsParentCancellation() = runBlocking {
        var cleaned = false
        val started = CompletableDeferred<Unit>()
        val task = launch {
            DownloadSelection.round<Int,Int>(listOf(1,2)) {
                transferStarted()
                started.complete(Unit)
                try { awaitCancellation() } finally { cleaned = true }
            }
        }
        withTimeout(2000L) { started.await() }
        task.cancel()
        task.join()
        assertTrue(cleaned)
        assertTrue(task.isCancelled)
    }

    @Test fun completedMissNeverStartsASecondRound() = runBlocking {
        val seen = mutableListOf<Int>()
        val result = DownloadSelection.round<Int,Int>(listOf(1,2)) {
            seen.add(it)
            transferStarted()
            null
        }
        assertNull(result)
        assertEquals(listOf(1,2),seen)
    }

    private fun hit(id: Int, code: String?) = DownloadSelection.Pick(id, code)
    @Test fun refinementAllowsLookupAndOneResolverWithoutUnlimitedRetries() {
        assertTrue(DownloadSelection.REFINE_MS >= 3500L + DownloadBudget.RESOLVE_MS)
        assertTrue(DownloadSelection.REFINE_MS <= 18000L)
    }

    @Test fun exactAfterOvershoot() = runBlocking {
        var calls = 0
        val result = DownloadSelection.refine("128k", "128k", hit(1,"320k")) {
            calls++
            hit(2,"128k")
        }
        assertEquals(2,result.value)
        assertEquals(1,calls)
    }
    @Test fun noRetryForAliasesFallbackOrUnknown() = runBlocking {
        for ((target,requested,actual) in listOf(Triple("high","high","320k"),
            Triple("standard","standard","128k"),Triple("super","super","flac"),
            Triple("flac24bit","flac","flac"),Triple("128k","128k",null),
            Triple(null,null,"320k"))) {
            assertEquals(1,DownloadSelection.refine(target,requested,hit(1,actual)) { error("unexpected retry") }.value)
        }
    }
    @Test fun boundedClosestAndStableOnTie() = runBlocking {
        var attempts=0
        val best=DownloadSelection.refine("128k","128k",hit(1,"flac24bit")){
            attempts++
            hit(attempts+1,"320k")
        }
        assertEquals(2,attempts)
        assertEquals(2,best.value)
    }
    @Test fun keepVerifiedOnMissAndDeadline() = runBlocking {
        val first=hit(1,"320k")
        assertSame(first,DownloadSelection.refine("128k","128k",first){null})
        assertSame(first,DownloadSelection.refine("128k","128k",first,50L){delay(1000);hit(2,"128k")})
    }
    @Test fun cancellationIsNotSuccess() = runBlocking {
        try {
            DownloadSelection.refine("128k","128k",hit(1,"320k")) { throw CancellationException("cancel") }
            fail("cancel swallowed")
        } catch (_: CancellationException) { }
    }
}

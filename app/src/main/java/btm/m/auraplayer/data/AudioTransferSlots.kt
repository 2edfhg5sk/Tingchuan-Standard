package btm.m.auraplayer.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** FIFO admission for app-managed files. Android DownloadManager owns platform concurrency. */
internal class AudioTransferSlots(limit: Int = 2) {
    private val permits = Semaphore(limit)

    suspend fun <T> run(block: suspend () -> T): T = permits.withPermit {
        currentCoroutineContext().ensureActive()
        block()
    }
}

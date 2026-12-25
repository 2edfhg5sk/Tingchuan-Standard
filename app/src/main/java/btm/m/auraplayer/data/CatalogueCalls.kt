// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.supervisorScope
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response

/** Catalogue adapters issue synchronous calls, sometimes several in sequence. Cancelling their
 * coroutine must interrupt the current socket read as well as prevent fallback requests.
 * Do not cancel a whole shared dispatcher: other songs and UI work may still be using it. */
internal object CatalogueCalls : Interceptor {
    private class Group {
        private val calls = mutableSetOf<Call>()
        private var cancelled = false

        fun register(call: Call) {
            synchronized(this) {
                if (!cancelled) {
                    calls += call
                    return
                }
            }
            call.cancel()
            throw java.io.InterruptedIOException("Cancelled catalogue request")
        }

        fun cancel() {
            val active = synchronized(this) {
                cancelled = true
                calls.toList().also { calls.clear() }
            }
            active.forEach { it.cancel() }
        }
    }

    private val current = ThreadLocal<Group?>()
    override fun intercept(chain: Interceptor.Chain): Response {
        current.get()?.register(chain.call())
        return chain.proceed(chain.request())
    }

    // Propagate ownership across the synchronous public directory's nested runBlocking.
    fun inherit(): kotlin.coroutines.CoroutineContext = current.asContextElement(current.get())

    suspend fun <T> query(block: suspend () -> T): T = supervisorScope {
        val group = Group()
        val request = async(Dispatchers.IO + current.asContextElement(group)) { block() }
        try {
            request.await()
        } finally {
            if (!isActive || request.isCancelled) group.cancel()
        }
    }
}

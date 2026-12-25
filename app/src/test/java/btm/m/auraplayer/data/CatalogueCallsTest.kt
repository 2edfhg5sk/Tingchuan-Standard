// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.system.measureTimeMillis

class CatalogueCallsTest {
    private val client = OkHttpClient.Builder().addInterceptor(CatalogueCalls).readTimeout(4, SECONDS).build()

    private fun read(server: MockWebServer, path: String) = client.newCall(Request.Builder().url(server.url(path)).build())
        .execute().use { requireNotNull(it.body).string() }
    private fun delayed(body: Boolean) = MockResponse().setBody("late").apply {
        if (body) setBodyDelay(1700, MILLISECONDS) else setHeadersDelay(1700, MILLISECONDS)
    }

    @Test fun earlyWinnerDoesNotWaitForLateCatalogueHeadersOrBody() = runBlocking {
        suspend fun measure(scoped: Boolean, body: Boolean) = supervisorScope {
            MockWebServer().use { server ->
                server.enqueue(delayed(body))
                server.enqueue(MockResponse().setBody("exact"))
                server.start()
                val job = launch(Dispatchers.IO) {
                    val readSlow: suspend () -> Unit = {
                        try { read(server, "/slow") } catch (_: java.io.IOException) { }
                    }
                    if (scoped) CatalogueCalls.query(readSlow) else readSlow()
                }
                assertEquals("/slow", server.takeRequest(3,SECONDS)?.path)
                if (body) delay(80)
                assertEquals("exact", CatalogueCalls.query { read(server, "/fast") })
                val elapsed = measureTimeMillis { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
                assertEquals(2,server.requestCount)
                elapsed
            }
        }
        val baseline = measure(false, false)
        val header = measure(true, false)
        val body = measure(true, true)
        println("slowHTTP 1700ms cancellation baseline=$baseline header=$header body=$body")
        assertTrue(baseline > 1000L && header < 950L && body < 950L)
    }

    @Test fun cancellationDuringSearchCannotReopenOrCancelAnotherRequest() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(delayed(false))
            server.enqueue(MockResponse().setBody("unrelated").setBodyDelay(300,MILLISECONDS))
            server.enqueue(MockResponse().setBody("current"))
            server.start()
            val old = async(Dispatchers.IO) {
                CatalogueCalls.query {
                    withContext(Dispatchers.Default) {
                        runCatching { read(server, "/old") }
                        runCatching { read(server, "/unwanted") }
                    }
                }
            }
            assertEquals("/old",server.takeRequest(3,SECONDS)?.path)
            val independent = async(Dispatchers.IO) { read(server, "/independent") }
            assertEquals("/independent",server.takeRequest(3,SECONDS)?.path)
            old.cancelAndJoin()
            assertEquals("unrelated", independent.await())
            assertEquals("current", CatalogueCalls.query { read(server, "/current") })
            assertEquals("/current",server.takeRequest(3,SECONDS)?.path)
            assertEquals(3,server.requestCount)
        }
    }

    @Test fun timeoutStopsAnInheritedDirectoryExpansionAndIsNotEmptySuccess() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(delayed(false))
            server.start()
            val elapsed = measureTimeMillis {
                val result = withTimeoutOrNull(550L) {
                    CatalogueCalls.query {
                        runBlocking(CatalogueCalls.inherit()) {
                            async(Dispatchers.IO) { runCatching { read(server, "/nested") }.getOrNull() }.await()
                        }
                    }
                }
                assertNull(result)
            }
            assertEquals(1,server.requestCount)
            assertTrue(elapsed < 1350L)
        }
    }
}

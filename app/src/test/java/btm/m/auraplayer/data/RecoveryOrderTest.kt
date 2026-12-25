// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class RecoveryOrderTest {
    private val origin = Song(101, "原曲", "歌手", "专辑", duration = 175000L, uri = "aura://catalog/bodian/101", cloud = true, provider = BD)
    private val kgRow = origin.copy(id = 102, provider = KG, uri = "aura://catalog/kugou/102")
    private val kwRow = origin.copy(id = 103, provider = KW, uri = "aura://catalog/kuwo/103")
    private val kw = PlaybackInputs.Plugin("primary", "v2", setOf(SourcePlatform.KW))
    private val kg = PlaybackInputs.Plugin("secondary", "v1", setOf(SourcePlatform.KG))
    private val both = PlaybackInputs.Plugin("multi", "v1", kw.platforms + kg.platforms)
    private val rows = listOf(kgRow, kwRow, kgRow)
    private val active = listOf(BD, KG, KW)

    @Test fun orderIsIndependentOfCatalogueAndMode() {
        for (policy in RoutePolicy.entries) for (guest in listOf(true,false)) {
            for (plugins in listOf(listOf(kw,kg), listOf(kg,kw))) {
                val first = policy.tryInput(true, false, guest)
                val attempts = RecoveryOrder.probes(origin, rows, active, plugins, emptySet(), first, false)
                assertEquals(plugins, attempts.mapNotNull { it.plugin })
                assertEquals(first, attempts.first().plugin != null)
                assertEquals(listOf(kgRow,kwRow), attempts.filter { it.plugin==null }.map { it.row })
                assertEquals(4, attempts.map { it.key }.toSet().size)
            }
        }
    }

    @Test fun skipAndPermissionApplyAtTheirOwnScope() {
        val vip = kwRow.copy(vip=true)
        val attempts = RecoveryOrder.probes(origin, listOf(origin,kgRow,vip), active,
            listOf(kw,kg,both,both), setOf(kg.tag,kgRow.key), true, true)
        assertEquals(listOf(kw,both,both), attempts.map { it.plugin })
        assertEquals(listOf(vip,kgRow,vip),attempts.map { it.row })
        assertTrue(RecoveryOrder.probes(origin,rows, listOf(KW, KG), listOf(both), emptySet(),true,false).isEmpty())
        assertEquals(listOf(kwRow), RecoveryOrder.probes(origin,rows, listOf(BD, KW), listOf(both),
            emptySet(),true,false, scriptsOnly=true).map { it.row })
    }

    @Test fun timeoutCannotAuthorizeSkipping() = runBlocking {
        val timed = RecoveryOrder.bounded(35) { delay(2000); FusionSearch.LastPass(complete=true) }
        assertFalse(timed.complete)
        assertFalse(canCommitCandidate(timed.result!=null, true, true, false))
        assertTrue(RecoveryOrder.bounded { FusionSearch.LastPass(complete=true) }.complete)
    }

    @Test fun externalCancellationOfFinalPassReachesItsCaller() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var continued = false
        val job = launch {
            RecoveryOrder.bounded { entered.complete(Unit); awaitCancellation() }
            continued = true
        }
        entered.await()
        job.cancelAndJoin()
        assertFalse(continued)
    }
}

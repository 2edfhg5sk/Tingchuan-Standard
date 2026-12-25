// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class PlaybackInputsTest {
    private val track = Song(500, "合唱", "甲、乙", "专辑", duration = 225000, uri = "aura://catalog/bodian/500", cloud = true, provider = BD)
    private val alt = track.copy(id = 71, provider = KW, uri = "aura://catalog/kuwo/71", duration = 225750)
    private val n = alt.copy(id = 22, provider = "netease", uri = "aura://netease/22")
    private val kw = PlaybackInputs.Plugin("one", "one:1", setOf(SourcePlatform.KW))
    private val wy = PlaybackInputs.Plugin("two", "two:1", setOf(SourcePlatform.WY))
    private val both = PlaybackInputs.Plugin("both", "both:1", kw.platforms + wy.platforms)
    private val other = PlaybackInputs.Plugin("none", "none:1", setOf(SourcePlatform.MG))
    private val plugins = listOf(kw, other, wy, both)
    private fun plan(row: Song = track, active: List<String> = nativeSources, match: Boolean = true,
                     order: List<PlaybackInputs.Plugin> = plugins) = PlaybackInputs.plan(row, active, match, order)

    @Test fun noOriginAdapterStillGetsAChanceBeforePlatform() {
        val p = plan()
        assertTrue(p.direct.isEmpty())
        assertEquals(3, p.count)
        assertEquals(setOf(KW, "netease"), p.targets)
        assertEquals(listOf(kw, wy, both), p.other)
        assertTrue(RoutePolicy.SOURCE.tryInput(p.count > 0, false))
        assertTrue(RoutePolicy.SMART.tryInput(p.count > 0, false, guest = true))
        assertFalse(RoutePolicy.SMART.tryInput(p.count > 0, false, guest = false))
        assertFalse(RoutePolicy.PLATFORM.tryInput(p.count > 0, true, guest = true))
    }

    @Test fun noMatchingStillPermitsTheSamePlatform() {
        assertEquals(0, plan(match = false).count)
        assertEquals(listOf(kw, both), plan(alt, match = false).direct)
        assertTrue(plan(alt, match = false).targets.isEmpty())
        assertEquals(0, plan(active = listOf(KW)).count)
        assertEquals(0, plan(track.copy(cloud = false)).count)
        assertEquals(0, plan(order = emptyList()).count)
        assertEquals(0, plan(active = listOf(BD)).count)
        assertTrue(plan(order = listOf(other)).targets.isEmpty())
    }

    @Test fun absentOrAmbiguousMetadataDoesNotTriggerAWeakMatch() {
        for (row in listOf(track.copy(artist = ""), track.copy(album = ""), track.copy(title = ""), track.copy(duration = 0L)))
            assertEquals(0, plan(row).count)
        for (row in listOf(alt.copy(artist = "甲"), alt.copy(duration = 229000), alt.copy(album = "精选"),
            alt.copy(title = "合唱 (Live)"), alt.copy(title = "合唱 伴奏"), alt.copy(title = "合唱·翻唱"),
            alt.copy(cloud = false), alt.copy(provider = QS), alt.copy(duration = 0)))
            assertTrue(PlaybackInputs.exact(track, listOf(row), plan().targets).isEmpty())
    }

    @Test fun strictSameRecordingCarriesItsOwnProviderAndId() {
        val reordered = alt.copy(artist = "乙、甲")
        val row = PlaybackInputs.exact(track, listOf(reordered, reordered, n), setOf(KW)).single()
        assertEquals(reordered, row)
        val input = MusicSourceInput.build(row)
        assertEquals("kw", input.getString("source"))
        assertEquals("71", input.getString("songId"))
        assertEquals("MUSIC_71", input.getString("musicrid"))
        assertEquals("cloud:bodian:500", track.key)
    }

    @Test fun orderFollowsEnabledPluginsEvenWhenMetadataArrivesInReverse() {
        fun queue(order: List<PlaybackInputs.Plugin>, skip: Set<String> = emptySet()) =
            PlaybackInputs.ordered(plan(order = order), listOf(n, alt), skip).map { it.first.id to it.second.map { row -> row.id } }
        assertEquals(listOf("one" to listOf(71L), "two" to listOf(22L), "both" to listOf(22L, 71L)), queue(plugins))
        assertEquals(listOf("two", "one"), queue(listOf(wy, kw, other)).map { it.first })
        assertEquals(listOf("two", "both"), queue(plugins, setOf(kw.tag)).map { it.first })
        assertNotEquals(plan(), plan(order = listOf(kw.copy(revision = "one:2"), wy, both)))
    }

    @Test fun noCrossAccountLookupBetweenKugouVariants() {
        val kg = PlaybackInputs.Plugin("three", "v1", setOf(SourcePlatform.KG))
        val p = plan(track.copy(provider = KG_APP), order = listOf(kg, kw))
        assertEquals(listOf(kg), p.direct)
        assertEquals(setOf(KW), p.targets)
        assertEquals(1, plan(track.copy(provider = KG), active = listOf(KG, KG_APP), order = listOf(kg)).count)
        assertTrue(plan(track.copy(provider = KG), order = listOf(kg)).targets.isEmpty())
    }

    @Test fun retryUsesPriorOrCachedRowOnlyForSupportedCatalogues() {
        for ((first, next, row) in listOf(Triple(kw, wy, alt), Triple(wy, kw, n))) {
            val lookup = PlaybackInputs.Lookup(track, plan(), listOf(row))
            assertEquals(listOf(row), lookup.tracks(first))
            assertTrue(lookup.missing(first).isEmpty())
            assertEquals(plan().targets - row.provider, lookup.missing(next))
            lookup.accept(lookup.missing(next), listOf(n, alt))
            assertTrue(lookup.missing(next).isEmpty())
            assertEquals(2, lookup.tracks(both).size)
        }
    }

    @Test fun earlySuccessDoesNotExhaustCancelledCatalogues() {
        val lookup = PlaybackInputs.Lookup(track, plan(), emptyList())
        assertEquals(plan().targets, lookup.missing(both))
        lookup.accept(lookup.missing(both), listOf(alt))
        assertEquals(setOf("netease"), lookup.missing(wy))
        assertTrue(lookup.tracks(wy).isEmpty())
        lookup.accept(lookup.missing(wy), listOf(n.copy(title = "合唱 Live")))
        assertTrue(lookup.missing(wy).isEmpty())
        assertTrue(lookup.tracks(wy).isEmpty())
        assertEquals(listOf(alt), lookup.rows)
    }

    @Test fun noDuplicateEmptyLookupsOrUseOfDisabledProviders() {
        val lookup = PlaybackInputs.Lookup(track, plan(active = listOf(BD, KW)), listOf(n, alt.copy(artist = "乙")))
        assertTrue(lookup.rows.isEmpty())
        assertEquals(setOf(KW), lookup.missing(both))
        lookup.accept(lookup.missing(kw), emptyList())
        assertTrue(lookup.missing(both).isEmpty())
        assertTrue(lookup.missing(wy).isEmpty())
        assertTrue(lookup.rows.isEmpty())
    }

    @Test fun directAndCrossInputsShareOneUserOrderedList() {
        val order = listOf(wy, both, kw, both, other)
        val p = plan(alt, order = order)
        assertEquals(listOf(wy,both,kw), p.ordered)
        assertEquals(3, p.count)
        assertEquals(listOf(wy, both), p.other.distinctBy { it.id })
        assertEquals(listOf(both, kw), plan(alt, match = false, order = order.distinct()).ordered)
        assertEquals(listOf(kw, both, wy), plan(alt, order = order.distinct().reversed()).ordered)
        assertEquals(listOf(both,kw), plan(alt, active = listOf(KW), order = order).ordered)
    }
}

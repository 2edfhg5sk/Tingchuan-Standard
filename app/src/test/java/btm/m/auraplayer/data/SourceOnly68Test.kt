// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import btm.m.auraplayer.playback.NoSourceAudio
import btm.m.auraplayer.playback.noSourceAudio
import btm.m.auraplayer.playback.isWaveContainer
import org.junit.Assert.*
import org.junit.Test

class SourceOnly68Test {
    private val policy = RoutePolicy.SOURCE_ONLY
    private val original = Song(2,"同曲","测试","专辑",duration=120000L,uri="aura://catalog/bodian/2",cloud=true,provider=BD)
    private val other = original.copy(id=4,provider=KW,uri="aura://catalog/kuwo/4")
    private val plugin = PlaybackInputs.Plugin("local-test","1",setOf(SourcePlatform.KW))

    @Test fun persistsIndependentlyOfSourcePriority() {
        assertSame(policy,RoutePolicy.parse("SOURCE_ONLY"))
        assertSame(RoutePolicy.SOURCE,RoutePolicy.parse("SOURCE"))
        assertSame(RoutePolicy.SMART,RoutePolicy.parse(null))
        assertSame(RoutePolicy.SMART,RoutePolicy.parse("invalid"))
        assertTrue(policy.prefersSources)
        assertFalse(policy.allowsPlatform)
        assertTrue(RoutePolicy.SOURCE.allowsPlatform)
        assertTrue(policy.firstPassMs(2) >= RoutePolicy.SOURCE.firstPassMs(2))
    }
    @Test fun deniesEveryNativeReaderIncludingCachedAndUnknownProviders() {
        for (host in listOf("catalog","netease","qqmusic","future",null)) {
            assertFalse(policy.allowsAudio("aura",host))
            for (p in RoutePolicy.entries.filterNot { it == policy }) assertTrue(p.allowsAudio("aura",host))
        }
        assertTrue(policy.allowsAudio("aura","workshop"))
        for (s in listOf("scriptmedia","content","file",null)) assertTrue(policy.allowsAudio(s,null))
    }
    @Test fun doesNotRequireCrossPlatformOptInForDirectSource() {
        assertTrue(policy.directAllowed(true,true,false))
        assertFalse(policy.directAllowed(true,false,true))
        assertFalse(policy.directAllowed(false,true,true))
        for (warm in listOf(true,false)) for (guest in listOf(true,false)) {
            assertTrue(policy.tryInput(true,warm,guest))
            assertFalse(policy.tryInput(false,warm,guest))
        }
    }
    @Test fun onlyEnabledUntriedScriptsMayOpenAnotherRecording() {
        fun probes(active:List<String>, plugins:List<PlaybackInputs.Plugin>, skipped:Set<String> = emptySet())=
            RecoveryOrder.probes(original,listOf(original,other),active,plugins,skipped,true,false,scriptsOnly=!policy.allowsPlatform)
        assertTrue(probes(listOf(BD,KW),emptyList()).isEmpty())
        assertTrue(probes(listOf(BD),listOf(plugin)).isEmpty())
        assertTrue(probes(listOf(BD,KW),listOf(plugin),setOf(plugin.tag)).isEmpty())
        val only=probes(listOf(BD,KW),listOf(plugin)).single()
        assertEquals(other,only.row)
        assertEquals(plugin,only.plugin)
    }
    @Test fun distinguishesUnavailableSourcesFromOtherPlaybackFailures() {
        assertTrue(java.io.IOException("load",NoSourceAudio()).noSourceAudio())
        assertFalse(java.io.IOException("unrelated").noSourceAudio())
        assertFalse(PlaybackFault.SOURCE_ONLY.canMatch)
        assertTrue(PlaybackFault.SOURCE_ONLY.trackSpecific())
    }
    @Test fun pcmNeedsARecognizedWaveContainer() {
        assertTrue(isWaveContainer(null,"sample.WAV"))
        assertTrue(isWaveContainer("audio/x-wav",null))
        assertFalse(isWaveContainer(null,"raw.pcm"))
        assertFalse(isWaveContainer("audio/mp4","sample.wav"))
    }
}

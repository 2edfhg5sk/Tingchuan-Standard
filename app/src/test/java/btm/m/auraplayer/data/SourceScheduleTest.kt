package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class SourceScheduleTest {
    @Test fun knownRoutesGetTimeForAudioHeadersWithoutExtendingDeadline() {
        assertEquals(1850L,SourceRoute.verifiedSlice(4000L,45,true,false))
        assertEquals(1100L,SourceRoute.verifiedSlice(4000L,45,false,false))
        assertEquals(2200L,SourceRoute.verifiedSlice(4000L,45,true,true))
        assertEquals(0L,SourceRoute.verifiedSlice(3000L,0,true,true))
        for(budget in listOf(3500L,4000L,8000L)) {
            var left=budget
            for(n in 3 downTo 2) left-=SourceRoute.verifiedSlice(left,n,true,false)+15L
            assertTrue(SourceRoute.verifiedSlice(left,1,true,false)>=1000L)
        }
        for(left in listOf(0L,99L,100L,1350L,1950L,3000L,8000L))
            assertTrue(SourceRoute.verifiedSlice(left,30,true,true) in 0L..(left-100).coerceAtLeast(0))
    }
    @Test fun damagedTrailingFragmentsAreNotMp3Frames() {
        for(size in listOf(45,56,127)) {
            assertTrue(AudioQuality.brokenTail("partial".toByteArray()+ByteArray(size-7)))
        }
        assertFalse(AudioQuality.brokenTail(ByteArray(60)))
        assertFalse(AudioQuality.brokenTail("TAG".toByteArray()+ByteArray(125)))
        assertFalse(AudioQuality.brokenTail("APETAGEX".toByteArray()+ByteArray(24)))
        assertFalse(AudioQuality.brokenTail("ID3".toByteArray()+ByteArray(20)))
    }
    @Test fun albumRecallStillRequiresAnExactDownloadMatch() {
        val original=Song(1,"Title","Singer","Record",duration=168000L,uri="aura://catalog/bodian/1",provider=BD,cloud=true)
        assertEquals("Title Record", FusionSearch.downloadAlbumQuery(original))
        assertNull(FusionSearch.downloadAlbumQuery(original.copy(album="")))
        assertNull(FusionSearch.downloadAlbumQuery(original.copy(album="Title")))
        fun candidate(n:Int,locked:Boolean)=original.copy(id=n.toLong(),uri="aura://catalog/kuwo/$n",provider=KW,vip=locked,duration=168000L+100L*n)
        val open=candidate(4,false)
        val rows=listOf(candidate(2,true),candidate(3,true),open,candidate(5,false).copy(album="Other"),candidate(6,false).copy(title="Title (Live)"))
        assertEquals(listOf(open,candidate(2,true)),FusionSearch.downloadRows(original,rows,listOf(KW,BD)))
        assertTrue(FusionSearch.downloadRows(original,rows,listOf(BD)).isEmpty())
    }
    @Test fun footerInsideTheLastFrameIsNeverAudio() {
        for(remainder in listOf(4,42,45,56)) {
            assertTrue(AudioQuality.overlapsTag(1000L,418,1000L+418L-(128L-remainder)))
        }
        assertFalse(AudioQuality.overlapsTag(1000L,418,1418L))
        assertFalse(AudioQuality.overlapsTag(1000L,418,1419L))
    }
    @Test fun secondPreloadOnlyAfterEligibleSmartSodaMiss() {
        assertEquals(5900L,SourceRoute.lateWarmBudget(true,true,true,true,10000))
        assertEquals(0L,SourceRoute.lateWarmBudget(false,true,true,true,10000))
        assertEquals(0L,SourceRoute.lateWarmBudget(true,true,true,false,10000))
        assertEquals(0L,SourceRoute.lateWarmBudget(true,true,false,true,10000))
        assertEquals(0L,SourceRoute.lateWarmBudget(true,true,true,true,5400))
        assertEquals(4700L,SourceRoute.lateWarmBudget(true,true,true,true,5700))
        assertEquals(3200L,SourceRoute.lateWarmBudget(true,false,false,true,20000))
    }
    @Test fun fastAndRegularSodaBothGetARankedRescue() {
        assertEquals(5600L,SourceRoute.deferredBudget(true,1200L))
        assertEquals(5550L,SourceRoute.deferredBudget(true,1250L))
        assertEquals(0L,SourceRoute.deferredBudget(false,4800L))
        for(first in listOf(1200L,1250L)) {
            val left=SourceRoute.deferredBudget(true,first)
            val enabled=SourceRoute.allowRankedRecovery(true,true,true,true)
            assertTrue(SourceRoute.rescueWindow(left,left,1100L,enabled)>=5400L)
        }
        assertFalse(SourceRoute.allowRankedRecovery(true,false,true,true))
        assertFalse(SourceRoute.allowRankedRecovery(false,true,true,true))
        assertFalse(SourceRoute.allowRankedRecovery(true,true,false,true))
        assertFalse(SourceRoute.allowRankedRecovery(true,true,true,false))
    }
    @Test fun longSodaFallbackIsOnlyForRankedAudio() {
        assertEquals(1100L,SourceRoute.rescueWindow(1250,1250,1100,true))
        assertEquals(1100L,SourceRoute.rescueWindow(5550,5550,1100,false))
        assertEquals(5450L,SourceRoute.rescueWindow(5550,5550,1100,true))
        assertEquals(0L,SourceRoute.rescueWindow(80,5550,0,true))
        val plan=SourceSchedule.parse(spec)
        assertTrue(plan.listed("qq",false,b))
        assertFalse(plan.listed("qq",false,c))
        assertFalse(plan.listed("kuwo",true,c))
    }
    @Test fun manualQualityBudgetIncludesPrefixValidation() {
        assertEquals(1650L,SourceRoute.qualityWindow(1950L,true,true))
        assertEquals(1050L,SourceRoute.qualityWindow(1050L,true,true))
        assertEquals(2050L,SourceRoute.qualityWindow(4750L,true,true))
        assertEquals(2350L,SourceRoute.qualityWindow(4750L,false,true))
        assertEquals(4750L,SourceRoute.qualityWindow(4750L,false,false))
    }
    private val a="a".repeat(64)
    private val b="b".repeat(64)
    private val c="c".repeat(64)
    private val spec="tingchuan-schedule-v1\nqq.play=$b,$a\nqq.save=$a,$b\nkuwo.play=$c"
    private fun invalid(t:String)=assertTrue(runCatching{ SourceSchedule.parse(t) }.isFailure)
    @Test fun independentRoutesAndStableFallback() {
        val plan=SourceSchedule.parse("\uFEFF"+spec.replace("\n","\r\n"))
        val rows=listOf(c,a,b,"d")
        assertEquals(listOf(b,a,c,"d"),plan.order("qq",false,rows){it})
        assertEquals(listOf(a,b,c,"d"),plan.order("qq",true,rows){it})
        assertEquals(rows,plan.order("qishui",false,rows){it})
        assertEquals(listOf(c,a),plan.order("kuwo",false,listOf(a,c)){it})
        assertEquals(listOf(a,b),plan.order("kuwo",true,listOf(a,b)){it})
        assertEquals(listOf(a,c),plan.order("qq",false,listOf(c,a)){it})
        assertEquals(plan,SourceSchedule.parse(plan.encode()))
    }
    @Test fun invalidInputCannotBecomeInstructions() {
        listOf("", "{}", "tingchuan-schedule-v2\nqq.play=$a",
            "$spec\nqq.play=$a", "$spec\nqq.playback=$b", "$spec\nother.save=$b",
            "$spec\nqq.download=http://example.invalid", "$spec\nqq.save=",
            "$spec\nnetease.save=$a,$a", "$spec\nnetease.save=$a,",
            "$spec\nnetease.play=1234567","$spec\nkuwo.save="+a.uppercase(),
            "$spec\n"+" ".repeat(131073)).forEach(::invalid)
    }
    @Test fun ignoresUnavailableKeysAndNeverAddsASource() {
        val plan=SourceSchedule.parse(spec)
        assertEquals(emptyList<String>(),plan.order("qq",true,emptyList<String>()){it})
        assertEquals(listOf(c),plan.order("qq",false,listOf(c)){it})
        assertEquals(2,plan.matchCount(setOf(a,b)))
        assertEquals(0,plan.matchCount(emptySet()))
    }
    @Test fun customOverridesSingleLaneOnly() {
        val builtin=SourceSchedule.parse(spec)
        val custom=SourceSchedule.parse("tingchuan-schedule-v1\nqq.save=$b")
        val merged=builtin.overlay(custom)
        assertEquals(listOf(b,a,c),merged.order("qq",true,listOf(a,b,c)){it})
        assertEquals(listOf(b,a,c),merged.order("qq",false,listOf(a,b,c)){it})
        assertEquals(builtin,builtin.overlay(null))
    }
    @Test fun readIsBoundedAndRejectsDamagedUtf8() {
        assertEquals(SourceSchedule.parse(spec),SourceSchedule.read(spec.byteInputStream()))
        val broken=spec.toByteArray()+byteArrayOf(-61,40)
        assertTrue(runCatching {SourceSchedule.read(broken.inputStream())}.isFailure)
        val large=spec+" ".repeat(SourceSchedule.LIMIT)
        assertTrue(runCatching {SourceSchedule.read(large.byteInputStream())}.isFailure)
    }
    @Test fun defaultOnlyWhenNoEvidence() {
        val policy=SourceSchedule.parse(spec+"\nbodian.play=auto")
        assertFalse(policy.covers("bodian",false))
        assertTrue(policy.covers("qq",true))
        assertEquals(listOf(b,a),policy.order("bodian",false,listOf(b,a)){it})
        assertEquals(policy,SourceSchedule.parse(policy.encode()))
        invalid(spec+"\nbodian.play=auto,$a")
    }
    @Test fun allLanesAreIndependentAndStable() {
        val platforms=listOf("qq","netease","kugou","kuwo","bodian","qishui")
        val schedule=SourceSchedule.parse("tingchuan-schedule-v1\n"+platforms.joinToString("\n"){
            "$it.play=$a,$b\n$it.save=$b,$a"
        })
        assertEquals(12,schedule.count)
        for(platform in platforms)for(save in listOf(false,true)){
            val rows=listOf(c,b,"unknown",a)
            assertEquals((if(save)listOf(b,a)else listOf(a,b))+listOf(c,"unknown"),schedule.order(platform,save,rows){it})
            assertEquals(listOf(c,"unknown"),schedule.order(platform,save,listOf(c,"unknown")){it})
        }
    }
    @Test fun coolingOnlyReordersKnownProvidersWithoutDroppingAny() {
        val plan=SourceSchedule.parse(spec)
        val rows=listOf(c,b,a)
        assertEquals(listOf(a,b,c),plan.order("qq",false,rows,setOf(b)){it})
        assertEquals(listOf(b,a,c),plan.order("qq",false,rows,setOf(a,b)){it})
        assertEquals(listOf(b,a,c),plan.order("qq",false,rows){it})
    }
    @Test fun resetRemovesPreviousAttempts() {
        val turns=SourceTurns()
        val rows=listOf(a,b,c).map {FusionScript.Source(it,it,"MusicFree",true)}
        turns.start("play",a)
        assertEquals(listOf(b,c,a),turns.order("play",rows,null).map {it.key})
        turns.reset()
        assertEquals(rows,turns.order("play",rows,null))
    }
}

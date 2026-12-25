// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.Song
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class HomeRecommendations63Test {
    private fun songs(n:Int)=(1..n).map { Song(it.toLong(),"Test $it","Artist","",duration=130000,uri="content://music/$it") }
    private fun ui(name:String)=File("src/main/java/btm/m/auraplayer/ui/$name.kt").readText()

    @Test fun backFromEachDeviceGroupReturnsToOneShortDeviceList() {
        val sections=btm.m.auraplayer.ui.player.DeviceSection.entries
        assertEquals(listOf("播放设备","蓝牙投放","小米妙播","局域网投放","息屏保护"),sections.map { it.label })
        assertNull(sections.first().back())
        sections.drop(1).forEach { assertEquals(sections.first(),it.back()) }
    }
    @Test fun arrivalFlingAndPlaybackAreNeverAnExtraEndSwipe() {
        val end=RecommendationEnd()
        end.begin(atEnd=false,moving=false,fits=false)
        assertFalse(end.move(450f,5f,12f,46f))
        assertFalse(end.finish(true))
        end.begin(true,true,false)
        end.move(80f,0f,12f,46f)
        assertFalse(end.finish(true))
        repeat(90) { assertFalse(end.finish(true)) }
        end.begin(true,false,false)
        assertTrue(end.move(65f,4f,12f,46f))
        assertTrue(end.finish(true))
        assertFalse(end.finish(true))
    }
    @Test fun tapsVerticalPullsReversalsAndChangedBatchesNeverRefresh() {
        val end=RecommendationEnd()
        for((x,y) in listOf(0f to 0f,10f to 0f,-72f to 2f,90f to 90f,42f to 3f)) {
            end.begin(true,false,false)
            end.move(x,y,12f,46f)
            assertFalse(end.finish(true))
        }
        end.begin(true,false,false)
        end.move(80f,3f,12f,46f)
        end.move(4f,0f,12f,46f)
        assertFalse(end.finish(true))
        end.begin(true,false,false)
        end.move(80f,3f,12f,46f)
        assertFalse(end.finish(false))
    }
    @Test fun onePageAlsoRequiresTwoSeparatePullsAndAllowsAnotherTryAfterEmptyResponse() {
        val end=RecommendationEnd()
        repeat(4){
            end.begin(true,false,true)
            repeat(9){ end.move(64f,0f,15f,46f) }
            assertEquals(it%2==1,end.finish(true))
        }
    }
    @Test fun workshopAndRadioNeverChangeBatchesWhenAnotherListPlaysTheSameSong() {
        val workshop=ui("WorkshopSourceHomePage")
        assertFalse(workshop.contains("lastAutoSinglesKey"))
        assertFalse(workshop.contains("model.current?.key"))
        assertTrue(workshop.contains("recommendationSwipe(singlesShuffleSeed"))
        val radio=ui("ExtraHome").substringAfter("internal fun RadioSection(")
        assertFalse(radio.contains("snapshotFlow { model.current"))
        assertTrue(radio.contains("model.playFeed(content, index)"))
    }
    @Test fun appendingASongKeepsTheCurrentColumnButRealReplacementResets() {
        val keys=songs(25).map { it.key }
        assertTrue(RecommendationEnd.keepsPosition(emptyList(),keys))
        assertTrue(RecommendationEnd.keepsPosition(keys,keys.toList()))
        assertTrue(RecommendationEnd.keepsPosition(keys,keys+"cloud:99"))
        assertFalse(RecommendationEnd.keepsPosition(keys,keys.reversed()))
        assertFalse(RecommendationEnd.keepsPosition(keys,keys.dropLast(1)))
        assertFalse(RecommendationEnd.keepsPosition(keys,keys.toMutableList().also { it[6]="replacement" }))
    }
    @Test fun directoryArrivingMidRequestRetriesOnlyAnEmptyFirstBatchOnce() {
        val late=CloudSinglesState()
        assertFalse(late.retryEmptyFirstBatch(true))
        late.loading=false
        assertFalse(late.retryEmptyFirstBatch(false))
        assertTrue(late.retryEmptyFirstBatch(true))
        late.loading=false
        assertFalse(late.retryEmptyFirstBatch(true))
        assertEquals(1,late.refresh)
        val good=CloudSinglesState().apply { publish(songs(5),25); loading=false }
        assertFalse(good.retryEmptyFirstBatch(true))
        assertEquals(0,good.refresh)
    }
    @Test fun refreshRetainsThePlayingBatchAndIgnoresEmptyAndDuplicateReplies() {
        val state=CloudSinglesState()
        val tracks=songs(27)
        state.publish(tracks+tracks,25)
        state.loading=false
        val playing=state.tracks
        assertEquals(tracks.take(25),playing)
        assertEquals(tracks.takeLast(2),state.reserve)
        assertTrue(state.requestRefresh())
        assertFalse(state.requestRefresh())
        assertEquals(1,state.refresh)
        state.publish(emptyList(),25)
        assertSame(playing,state.tracks)
        assertEquals(tracks.takeLast(2),state.reserve)
        state.publish(tracks.reversed(),25)
        assertEquals(tracks.take(25),playing)
        assertEquals(tracks.reversed().take(25),state.tracks)
    }
    @Test fun repeatedEmptyAndPartialRefreshesNeverBringBackTheFirstBatch() {
        val edition=btm.m.auraplayer.data.MixEdition()
        val scope=listOf(12L,"today")
        fun song(n:Int,id:String)=songs(n).last().copy(cloud=true,provider=id)
        val wy=song(1,"netease")
        val qq=song(2,"qq")
        val pools=listOf(emptyList(),listOf(wy),listOf(qq))
        edition.publish(scope,listOf(wy,qq))
        val newer=song(3,"netease")
        val later=song(4,"qq")
        val second=edition.refresh(scope,pools,mapOf("netease" to listOf(newer),"qq" to emptyList()))
        assertEquals(listOf(newer,qq),second)
        repeat(3){assertSame(second,edition.refresh(scope,pools,mapOf("netease" to emptyList(),"qq" to emptyList())))}
        assertEquals(listOf(newer,later),edition.refresh(scope,pools,mapOf("netease" to emptyList(),"qq" to listOf(later))))
        assertTrue(edition.refresh(listOf(13L,"today"),List(3){emptyList()},mapOf("qq" to emptyList())).isEmpty())
    }
    @Test fun combinedFeedDoesNotReloadDailyCardsOrRemoveLocalSectionDuringReplacement() {
        val mix=ui("MixPages").substringAfter("internal fun MixHome(").substringBefore("private data class MixFeature")
        assertTrue(mix.contains("val dailyRows = remember(scope)"))
        assertTrue(mix.contains("LaunchedEffect(scope, retry)"))
        assertFalse(mix.contains("refreshCloudHome(force = round"))
        assertTrue(mix.contains("if (personalized && mix.isNotEmpty()) LocalEditionSection"))
        assertTrue(mix.contains("val results = remember(scope)"))
        assertTrue(mix.contains("val pending = remember(scope, round)"))
    }
    @Test fun replacingAccountDiscardsThePriorDisplayAndReservedSongs() {
        val original=CloudSinglesState().apply { publish(songs(28),25) }
        val next=CloudSinglesState()
        assertTrue(original.reserve.isNotEmpty())
        assertTrue(next.tracks.isEmpty() && next.reserve.isEmpty())
        val combined=ui("MixPages")
        assertTrue(combined.contains("remember(scope) { CloudSinglesState()"))
        assertTrue(combined.contains("chosen, accounts, model.app.qqEndpoint, AccountWire.today()"))
        assertTrue(ui("ExtraHome").contains("key(id,owner,account.loginEpoch,AccountWire.today())"))
        assertTrue(ui("PlatformNativeHome").contains("key(id,attempt, needTracks, owner?.id, account.loginEpoch,day)"))
        assertTrue(ui("LocalEdition").contains("remember(scopes, combined) { CloudSinglesState() }"))
    }
    @Test fun partialAndEmptyRefreshesRespectEveryPlatformCombination() {
        val providers=listOf("local")+btm.m.auraplayer.data.nativeSources
        val template=songs(1).first()
        fun rows(id:String,version:Int):List<Song> {
            val index=providers.indexOf(id)
            val number=index*10L+version
            return listOf(template.copy(id=number,title="Track $number",artist=id,cloud=index!=0,
                provider=if(index==0 || id=="netease") "" else id,
                uri=if(index==0) "content://music/$number" else "aura://catalog/$id/$number"))
        }
        val edition=btm.m.auraplayer.data.MixEdition()
        for(mask in 1 until (1 shl providers.size)) {
            val selected=providers.filterIndexed { index,_ -> (mask and (1 shl index))!=0 }
            val scope=listOf(selected,42L)
            val pools=providers.map { if(it in selected)rows(it,1) else emptyList() }
            val cloud=selected.filter { it!="local" }
            val current=edition.publish(scope,pools.flatten())
            assertEquals(selected.size,current.size)
            if(cloud.isNotEmpty())assertSame(current,edition.refresh(scope,pools,cloud.associateWith { emptyList() }))
            val next=edition.refresh(scope,pools,cloud.associateWith { rows(it,2) })
            val expected=selected.flatMap { rows(it,if(it=="local")1 else 2) }
            assertEquals("mask=$mask",expected,next)
            assertEquals(selected,next.map { btm.m.auraplayer.data.MixRank.source(it) })
            assertEquals(pools.flatten(),current)
            assertTrue(edition.current(listOf(selected,43L)).isEmpty())
        }
    }
    @Test fun singlePlatformAndLocalRecommendationsShareTheSameNonDestructiveSection() {
        val single=ui("CloudHomePage").substringAfter("internal fun CloudSinglesSection(").substringBefore("internal fun QqHomePage(")
        assertFalse(single.contains("snapshotFlow"))
        assertTrue(single.contains("retainBatch=true"))
        for(page in listOf("CloudHomePage","LocalEdition","ExtraHome","MixPages","PlatformNativeHome")) {
            val code=ui(page)
            assertTrue(page,code.contains("CloudSinglesSection("))
            assertFalse(page,code.contains("if (!singles.loading) LocalEditionSection"))
        }
        assertTrue(ui("LocalEdition").contains("val visible=state.tracks"))
    }
}

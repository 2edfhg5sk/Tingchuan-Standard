package btm.m.auraplayer.data

import btm.m.auraplayer.ui.*
import btm.m.auraplayer.tags.*
import org.junit.Assert.*
import org.junit.Test

class Release124Test {
    private val song=Song(2,"Test","Artist","",duration=184000,uri="content://music/22")
    private val hit=OnlineTagCandidate(OnlineMetadataSource.NETEASE,"3","Test","Artist","Album",durationMs=184500)
    @Test fun noPreviewOrDowngrade() {
        assertFalse(AudioQuality.valid("320k","mp3",128000,16,184000,184000))
        assertFalse(AudioQuality.valid("128k","mp3",128000,16,184000,30000))
        assertTrue(AudioQuality.valid("128k","mp3",128000,16,184000,184300))
        assertFalse(AudioQuality.valid("flac24bit","flac",840000,16,184000,184300))
        assertFalse(AudioQuality.valid("flac","mp3",320000,16,184000,184300))
        assertTrue(AudioQuality.valid("flac24bit","flac",1300000,24,184000,184300))
    }
    @Test fun uniqueVersion() {
        assertEquals(hit,CompleteTags.match(song,listOf(hit,hit.copy(id="5",title="Test live"))))
        assertNull(CompleteTags.match(song,listOf(hit,hit.copy(id="4",album="Other"))))
        assertNull(CompleteTags.match(song,listOf(hit.copy(durationMs=181000))))
        assertNull(CompleteTags.match(song.copy(artist="未知歌手"),listOf(hit)))
    }
    @Test fun keepExistingTags() {
        val draft=AudioTagDocument(mapOf(AudioTagField.TITLE to "mine"),null)
        val next=CompleteTags.fill(draft,hit)
        assertEquals("mine",next[AudioTagField.TITLE]);assertEquals("Album",next[AudioTagField.ALBUM]);assertEquals("",draft[AudioTagField.ALBUM])
    }
    @Test fun crossPlatformBanner() {
        val shared=Appearance().withBannerConfig(HomeBannerTarget.LOCAL){it.copy(style=LocalBannerStyle.IMMERSIVE_GLASS,imagePath="abc")}
        HomeBannerTarget.entries.forEach { assertEquals(shared.bannerConfig(HomeBannerTarget.LOCAL),shared.displayBanner(it)) }
        assertEquals(LocalBannerStyle.NONE,shared.copy(sharedHomeBanner=false).displayBanner(HomeBannerTarget.QQ).style)
    }
    @Test fun oldCloudBannerMigratesWithoutOverwritingLocal() {
        val previous=Appearance(qqBannerConfig=HomeBannerConfig(style=LocalBannerStyle.IMMERSIVE,imagePath="qq"))
        assertEquals("qq",previous.migrateSharedBanner().displayBanner(HomeBannerTarget.NETEASE).imagePath)
        assertEquals("old",previous.copy(localBannerPath="old").migrateSharedBanner().localBannerPath)
    }
    @Test fun cutoutCoordinates() {
        val lens=checkNotNull(calibrateLens(515f,30f,565f,80f,1080,2.5f))
        assertEquals(CutoutRingAlignment.CENTER,lens.alignment)
        assertEquals(24f,lens.heightDp,0.01f)
        val layout=computeCutoutRingLayout(CutoutRingConfig(heightDp=lens.heightDp,widthDp=lens.widthDp,verticalOffsetDp=lens.verticalOffsetDp,horizontalOffsetDp=lens.horizontalOffsetDp,alignment=lens.alignment),1080,2.5f)
        assertEquals(540f,layout.leftPx+layout.widthPx/2f,0.75f);assertEquals(55f,layout.topPx+layout.heightPx/2f,0.75f)
        assertEquals(lens,calibrateLens(515f,0f,565f,80f,1080,2.5f,true))
        assertNull(calibrateLens(-1f,0f,2f,5f,1080,2f));assertNull(calibrateLens(4f,4f,9f,18f,1080,Float.NaN))
        assertTrue(checkNotNull(calibrateLens(450f,30f,630f,80f,1080,2.5f)).widthDp>0)
    }
    @Test fun timelineFiltersBeforeSortingAndDeduplication() {
        val qq=song.copy(cloud=true,provider="qq",uri="aura://qqmusic/abc")
        val wy=song.copy(cloud=true,uri="aura://netease/2")
        val history=listOf(song,wy,qq,wy,qq)
        assertEquals(listOf(qq,wy),MixRank.timeline(history,setOf("netease","qq")){if(it.isQq) 9 else 2})
        assertEquals(listOf(wy,qq),MixRank.timeline(history,setOf("netease","qq")){if(it.netease) 10 else 9})
        assertEquals(listOf(song),MixRank.timeline(history,setOf("local")){0})
    }
    @Test fun localCloudKeysAreNotInterchangeable() {
        assertTrue(validRecentKey("netease","cloud:25"));assertFalse(validRecentKey("qq","cloud:25"))
        assertTrue(validRecentKey("qq","cloud:qq:25"));assertFalse(validRecentKey("netease","cloud:qq:25"))
        assertFalse(validRecentKey(KG,"cloud:qq:25"));assertFalse(validRecentKey(QS,"cloud:$QS:"))
        assertEquals(MIX,normalizeCloudDisplay(null));assertEquals(MIX,normalizeCloudDisplay("all"))
    }
    @Test fun aggregateIdentityUsesOnlyExplicitLocalProfile() {
        assertEquals(HomeBannerProfile("","全部平台",""),Appearance().mixProfile())
        val custom=Appearance(localUserName="Me", localAvatarPath="avatar",localHomeSignature="Music")
        assertEquals(HomeBannerProfile("avatar","Me","Music"),custom.mixProfile())
    }
    @Test fun feedUsesStableCopiesAndRespectsAccountAndSourceChanges() {
        val feed=MixEdition()
        val rows=mutableListOf(song, song.copy(uri="content://music/8"),song)
        val scope=listOf(setOf("qq","local"),42L)
        val queue=feed.publish(scope,rows)
        rows.clear()
        assertEquals(2,queue.size)
        assertEquals(song,feed.current(scope).first())
        assertEquals(queue,feed.publish(scope,emptyList()))
        assertTrue(feed.current(listOf(setOf("local"),42L)).isEmpty())
        assertTrue(feed.current(listOf(setOf("qq","local"),43L)).isEmpty())
        assertEquals(queue.reversed(),feed.publish(scope,queue.reversed()))
    }
    @Test fun feedCapsAtVisibleCount() {
        val feed=MixEdition()
        val rows=(1..45).map {song.copy(uri="content://music/$it")}
        assertEquals(rows.take(25),feed.publish(emptyList(),rows))
    }
}

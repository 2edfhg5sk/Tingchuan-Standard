// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BannerMotion68Test {
    @Test fun extractedVideoRevisionIsTheReverseCacheKeyAcrossVisits() {
        val dir=File("motion-banners")
        val key="0e0123456789abcdef123456"
        assertEquals("$key.revpack",MotionPhotoSupport.reversePackName(dir,File(dir,"$key.mp4")))
        assertNotEquals("$key.revpack",MotionPhotoSupport.reversePackName(dir,File(dir,"1e0123456789abcdef123456.mp4")))
        assertNotEquals("$key.revpack",MotionPhotoSupport.reversePackName(dir,File("other","$key.mp4")))
    }
    @Test fun everyPageAndEveryVisibleStyleHasAllMotionModes() {
        val pages=listOf("local","netease","qq",KG,KG_APP,QS,BD,KW,MIX,"workshop:fixture")
        assertEquals(HomeBannerTarget.entries.toSet(),pages.map(HomeBannerTarget::fromPage).toSet())
        assertEquals(pages.size, HomeBannerTarget.entries.map { it.imagePrefix }.distinct().size)
        for (id in pages) for(style in LocalBannerStyle.entries) for(mode in BannerMotionPlayMode.entries) {
            val page=HomeBannerTarget.fromPage(id)
            val config=HomeBannerConfig(style,"file:///${id}.jpg",mode)
            val settings=Appearance(sharedHomeBanner=false).withBannerConfig(page) { config }
            assertEquals(config,settings.displayBanner(page))
            assertEquals(config,AuraSettings.decodeHomeBannerConfig(AuraSettings.encodeHomeBannerConfig(config)))
            assertEquals(style!=LocalBannerStyle.NONE && mode!=BannerMotionPlayMode.OFF,style.playsMotion(true,mode))
            assertFalse(style.playsMotion(false,mode))
        }
    }
    @Test fun sharedModeKeepsAllIndependentPicturesAndPlaybackSettings() {
        val common=HomeBannerConfig(LocalBannerStyle.AURORA_AMBIENT,"shared.jpg",BannerMotionPlayMode.REVERSE)
        var config=Appearance(sharedHomeBanner=true).withBannerConfig(HomeBannerTarget.LOCAL) { common }
        val others=HomeBannerTarget.entries.filterNot {it==HomeBannerTarget.LOCAL}
        for(target in others) config=config.withBannerConfig(target) { HomeBannerConfig(LocalBannerStyle.IMMERSIVE,target.name,BannerMotionPlayMode.ONCE) }
        for(target in others){
            assertEquals(common,config.displayBanner(target))
            val restored=config.copy(sharedHomeBanner=false).displayBanner(target)
            assertEquals(target.name,restored.imagePath)
            assertEquals(BannerMotionPlayMode.ONCE,restored.motionPlayMode)
        }
    }
    @Test fun oldFollowingRulesArePreservedUntilEdited() {
        val base=Appearance(sharedHomeBanner=false,mixSources=setOf(KW))
            .withBannerConfig(HomeBannerTarget.QQ){HomeBannerConfig(imagePath="qq")}
            .withBannerConfig(HomeBannerTarget.NETEASE){HomeBannerConfig(imagePath="wy")}
            .withBannerConfig(HomeBannerTarget.KUGOU){HomeBannerConfig(imagePath="kg")}
        for(page in listOf(HomeBannerTarget.MIXED,HomeBannerTarget.KUWO)) assertEquals("qq",base.displayBanner(page).imagePath)
        for(page in listOf(HomeBannerTarget.WORKSHOP,HomeBannerTarget.BODIAN)) assertEquals("wy",base.displayBanner(page).imagePath)
        assertEquals("kg",base.displayBanner(HomeBannerTarget.KUGOU_MUSIC).imagePath)
        assertFalse(base.canFollowBanner(HomeBannerTarget.NETEASE,HomeBannerTarget.MIXED))
        val detached=base.withBannerConfig(HomeBannerTarget.MIXED){ HomeBannerConfig(imagePath="mine") }
        assertTrue(detached.canFollowBanner(HomeBannerTarget.NETEASE,HomeBannerTarget.MIXED))
        assertEquals("mine",detached.copy(mixSources=setOf(BD)).displayBanner(HomeBannerTarget.MIXED).imagePath)
    }
}

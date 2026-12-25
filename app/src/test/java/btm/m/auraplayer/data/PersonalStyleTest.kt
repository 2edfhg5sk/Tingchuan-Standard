package btm.m.auraplayer.data

import btm.m.auraplayer.ui.showIntro
import org.junit.Assert.*
import org.junit.Test

class PersonalStyleTest {
    @Test fun rejectShortAnnouncementsAndIncorrectVersions() {
        assertTrue(wrongRecordingLength(230000,6296))
        assertTrue(wrongRecordingLength(201000,177941))
        assertFalse(wrongRecordingLength(203000,203883))
        assertFalse(wrongRecordingLength(203000,-1))
    }
    @Test fun distinctVisibility() {
        val a=Appearance(motionStrength=98,pageStrength=listOf(40,50,60,100)).withMotion(4,bg)
        for(slot in 0..3) {
            assertEquals(98,a.strengthFor(slot))
            assertEquals(a.pageStrength[slot],a.withMotion(slot,movie).strengthFor(slot))
        }
    }
    @Test fun onlyVerifiedAndCurrentCandidatesCanCommit() {
        assertTrue(canCommitCandidate(true,true,true,false))
        assertFalse(canCommitCandidate(false,true,true,false))
        assertFalse(canCommitCandidate(true,false,true,false))
        assertFalse(canCommitCandidate(true,true,false,false))
        assertTrue(canCommitCandidate(true,true,false,true))
        assertFalse(explicitEmpty("单个音源响应超时"))
        assertFalse(explicitEmpty("积分余额不足"))
        assertTrue(terminalSourceError("万象: 积分余额不足"))
        assertTrue(explicitEmpty("音源没有返回播放地址"))
    }
    @Test fun recentFailuresOnlyTemporarilyLowerPriority() {
        assertEquals(1,routeHealth(-10000,10001))
        assertEquals(0,routeHealth(-10000,101000))
        assertEquals(-1,routeHealth(10000,15000))
        assertEquals(0,routeHealth(0,30))
    }
    private val bg = "a".repeat(32)+".jpg"
    private val movie = "b".repeat(32)+".mp4"
    @Test fun firstLaunchOnly() {
        assertTrue(showIntro(false,false,false))
        assertFalse(showIntro(true,false,false))
        assertTrue(showIntro(true,true,false))
        assertFalse(showIntro(true,true,true))
    }
    @Test fun allPagesFollowGlobalUntilOverridden() {
        val a = Appearance().withMotion(4,bg)
        for(i in HomeMotion.pageSlots) {
            assertEquals(bg,a.wallpaper(i))
            val page=a.withMotion(i,movie)
            assertEquals(movie,page.wallpaper(i))
            assertEquals(bg,page.withMotion(i,"").wallpaper(i))
            assertEquals(movie,page.withMotion(4,"").wallpaper(i))
        }
    }
    @Test fun disabledHomeAndSeparateIntro() {
        val a=Appearance().withMotion(4,bg).withMotion(0,movie).copy(motionEnabled=false).withMotion(5,movie)
        assertEquals(bg,a.wallpaper(0))
        assertFalse(a.introEnabled)
        assertEquals(3,a.introStyle)
        assertEquals(0,a.withMotion(5,"").introStyle)
        assertEquals(movie,a.motionKey)
    }
    @Test fun searchAndSettingsCanResetReimportAndRetainSeparateVisibility() {
        val global = "c".repeat(32) + ".webp"
        val base = Appearance(motionStrength = 47, pageMotions = listOf("", "", bg),
            pageStrength = listOf(40, 50, 60, 70), globalMotion = global, introMotion = movie)
        val settings = base.withMotion(HomeMotion.SETTINGS, movie).withPageOpacity(HomeMotion.SETTINGS, 89)
        assertEquals(bg, settings.wallpaper(HomeMotion.SEARCH))
        assertEquals(70, settings.strengthFor(HomeMotion.SEARCH))
        assertEquals(89, settings.strengthFor(HomeMotion.SETTINGS))
        val cleared = settings.withMotion(HomeMotion.SEARCH, "")
        assertEquals(global, cleared.wallpaper(HomeMotion.SEARCH))
        assertEquals(47, cleared.strengthFor(HomeMotion.SEARCH))
        val second = cleared.withMotion(HomeMotion.SEARCH, movie).withPageOpacity(HomeMotion.SEARCH, 16)
        val third = second.withMotion(HomeMotion.SEARCH, bg)
        assertEquals(bg, third.wallpaper(HomeMotion.SEARCH))
        assertEquals(16, third.strengthFor(HomeMotion.SEARCH))
        assertEquals(movie, third.wallpaper(HomeMotion.SETTINGS))
        assertEquals(89, third.strengthFor(HomeMotion.SETTINGS))
        assertEquals(movie, third.introMotion)
        assertEquals(global, third.globalMotion)
        assertEquals(global, third.withMotion(HomeMotion.SETTINGS, "").wallpaper(HomeMotion.SETTINGS))
        assertEquals(movie, third.withMotion(HomeMotion.GLOBAL, "").wallpaper(HomeMotion.SETTINGS))
    }
    @Test fun onlyFiveDestinationsCanShowAWallpaper() {
        val a = Appearance(globalMotion = bg, introMotion = movie)
        assertEquals(listOf(0, 1, 2, 3, 6), HomeMotion.pageSlots)
        for (slot in listOf(-1, HomeMotion.GLOBAL, HomeMotion.INTRO, 7, 99)) {
            assertEquals("", a.wallpaper(slot))
            assertEquals(a, a.withPageOpacity(slot, 53))
        }
        assertEquals(a, a.withMotion(7, movie))
        val shared = a.withMotion(HomeMotion.SEARCH, bg).withMotion(HomeMotion.SEARCH, "")
        assertTrue(shared.usesMotion(bg))
        assertFalse(shared.withMotion(HomeMotion.GLOBAL, "").usesMotion(bg))
        assertTrue(shared.usesMotion(movie))
    }
    @Test fun invalidOrLegacyOverrideCannotMaskGlobal() {
        val a = Appearance(globalMotion=bg, motionStrength=67, pageMotions=listOf("", "", "missing"))
        assertEquals(bg, a.wallpaper(HomeMotion.SEARCH))
        assertEquals(67, a.strengthFor(HomeMotion.SEARCH))
        assertEquals(bg, a.wallpaper(HomeMotion.SETTINGS))
        assertEquals(10, a.withPageOpacity(HomeMotion.SETTINGS, 0).pageOpacity(HomeMotion.SETTINGS))
        assertEquals(100, a.withPageOpacity(HomeMotion.SEARCH, 300).pageOpacity(HomeMotion.SEARCH))
    }
}

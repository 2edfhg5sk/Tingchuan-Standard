package btm.m.auraplayer.ui

import btm.m.auraplayer.EntryGuard
import btm.m.auraplayer.data.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class IconStudioTest {
    @Test fun allAliasesAreUniqueAndDeclared() {
        val xml=File("src/main/AndroidManifest.xml").readText()
        val names=IconStyle.entries.flatMap { listOf(it.alias(false),it.alias(true)) }
        assertEquals(32,names.distinct().size)
        for (name in names) assertTrue(xml.contains("android:name=\".$name\""))
        assertEquals("LauncherLight", IconStyle.read(null).alias(false))
        assertEquals("LauncherDark",IconStyle.read("invalid").alias(true))
    }
    @Test fun appModeRespectsExplicitChoice() {
        assertTrue(LauncherIconMode.APP.usesDarkIcon(false,"dark"))
        assertFalse(LauncherIconMode.APP.usesDarkIcon(true,"light"))
        assertTrue(LauncherIconMode.APP.usesDarkIcon(true,"system"))
    }
    @Test fun everyOpeningHasItsOwnReversibleLauncherEntry() {
        val existing = Appearance(iconStyle = IconStyle.Jade, introEnabled = true)
        assertFalse(existing.introMatchIcon)
        assertEquals(IconStyle.Jade, existing.visibleIcon)
        val manual = existing.copy(introMatchIcon = true)
        val linked = IntroTiming.builtins.map { (id, _) -> manual.copy(introStyle = id) }
        assertEquals(listOf(IconStyle.Flow, IconStyle.Echo, IconStyle.Haze, IconStyle.Ink), linked.map { it.visibleIcon })
        for (a in linked) {
            assertEquals(IconStyle.Jade, a.copy(introEnabled = false).visibleIcon)
            assertEquals(IconStyle.Jade, a.copy(introStyle = IntroTiming.CUSTOM).visibleIcon)
            assertEquals(IconStyle.Jade, a.copy(introMatchIcon = false).visibleIcon)
            assertEquals(a.visibleIcon, a.withIntroTime(a.introStyle, 7240).visibleIcon)
        }
    }
    @Test fun proofCannotBeStaleOrFromFuture() {
        assertFalse(EntryGuard.fresh(0,100))
        assertFalse(EntryGuard.fresh(100,99))
        assertTrue(EntryGuard.fresh(100,600100))
        assertFalse(EntryGuard.fresh(100,600101))
    }
    @Test fun cropKeepsImageInsideBounds() {
        assertEquals(IconCrop(1f,0.5f,0f),IconCrop().adjusted(800,400,.5f,12f,12f))
        val crop=IconCrop().adjusted(400,800,12f,-12f,12f)
        assertEquals(5f,crop.scale)
        assertEquals(-2f,crop.x)
        assertEquals(4.5f,crop.y)
    }
    @Test fun recoveryDoesNotDependOnAlias() {
        val m=File("src/main/AndroidManifest.xml").readText()
        assertTrue(m.contains("android.intent.action.APPLICATION_PREFERENCES"))
        assertTrue(m.contains("android.permission.BIND_QUICK_SETTINGS_TILE"))
        assertTrue(m.contains("android:name=\".RestoreEntryActivity\" android:exported=\"true\""))
        assertTrue(m.contains("android:name=\".MainActivity\" android:exported=\"true\""))
    }
}

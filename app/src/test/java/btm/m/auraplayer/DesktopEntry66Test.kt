package btm.m.auraplayer

import org.junit.Assert.*
import org.junit.Test

class DesktopEntry66Test {
    @Test fun pinAndTileDoNotProveTheLauncherEntryDisappeared() {
        assertFalse(LauncherEntryPolicy.acceptHidden(true,1,false))
        assertFalse(LauncherEntryPolicy.acceptHidden(true,2,false))
        assertFalse(LauncherEntryPolicy.acceptHidden(true,null,false))
        assertFalse(LauncherEntryPolicy.acceptHidden(false,0,false))
        assertFalse(LauncherEntryPolicy.acceptHidden(true,0,true))
        assertTrue(LauncherEntryPolicy.acceptHidden(true,0,false))
    }
    @Test fun stockVivoFallbackIsScopedToTheAffectedLauncher() {
        assertTrue(LauncherEntryPolicy.knownFallback("V2426A",37,"com.bbk.launcher2"))
        assertTrue(LauncherEntryPolicy.knownFallback("V2426A",37,null))
        assertFalse(LauncherEntryPolicy.knownFallback("V2426A",37,"another.launcher"))
        assertFalse(LauncherEntryPolicy.knownFallback("V2426A",36,"com.bbk.launcher2"))
        assertFalse(LauncherEntryPolicy.knownFallback("other",37,"com.bbk.launcher2"))
    }
    @Test fun nativeIconNeedsExactlyOneRealEntry() {
        assertTrue(LauncherEntryPolicy.applied("LauncherDark",listOf("LauncherDark")))
        assertFalse(LauncherEntryPolicy.applied("LauncherDark",listOf("AppDetailsActivity")))
        assertFalse(LauncherEntryPolicy.applied("LauncherDark",listOf("LauncherDark","LauncherLight")))
        assertFalse(LauncherEntryPolicy.applied("LauncherDark",emptyList()))
    }
    @Test fun noSuccessMessageForUnconfirmedWidget() {
        val report=IconReport(IconTarget.WIDGET,IconStage.TIMEOUT,false)
        assertTrue(report.manualWidget)
        assertFalse(report.copy(present=true).manualWidget)
        assertFalse(report.copy(stage=IconStage.REQUESTED).manualWidget)
        assertFalse(report.copy(target=IconTarget.SHORTCUT).manualWidget)
    }
}

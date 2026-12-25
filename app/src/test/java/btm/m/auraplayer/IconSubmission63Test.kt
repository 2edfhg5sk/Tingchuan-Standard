// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer

import org.junit.Assert.*
import org.junit.Test

class IconSubmission63Test {
    @Test fun submissionAndCallbackAreNotProofOfAPlacedIcon() {
        val pending=IconStage.reconcile(IconStage.REQUESTED,500L,1500L,false)
        assertEquals(IconStage.REQUESTED,pending)
        assertTrue(pending.waiting)
        assertEquals(pending,IconStage.callback(pending,500L,100L))
        val ack=IconStage.callback(pending,500L,500L)
        assertEquals(IconStage.CALLBACK,ack)
        assertEquals(ack,IconStage.reconcile(ack,500L,3400L,false))
        assertEquals(IconStage.CONFIRMED,IconStage.reconcile(ack,500L,3500L,true))
    }
    @Test fun oemLauncherWithoutCallbackCanConfirmAndLatePlacementIsDetected() {
        assertEquals(IconStage.CONFIRMED,IconStage.reconcile(IconStage.REQUESTED,10,200,true))
        val timeout=IconStage.reconcile(IconStage.REQUESTED,10,15_010,null)
        assertEquals(IconStage.TIMEOUT,timeout)
        assertFalse(timeout.waiting)
        assertTrue(IconReport(IconTarget.SHORTCUT,timeout,false).label().contains("尚未确认"))
        assertEquals(IconStage.CONFIRMED,IconStage.reconcile(timeout,10,20_000,true))
        assertEquals(IconStage.MISSING,IconStage.reconcile(IconStage.CONFIRMED,10,21_000,false))
    }
    @Test fun aWidgetIsNeverShownAsShortcutVerification() {
        val widget=IconReport(IconTarget.WIDGET,IconStage.CONFIRMED,true)
        assertFalse(widget.opened)
        assertTrue(widget.label().contains("小组件"))
        assertFalse(widget.label().contains("已验证"))
        assertFalse(IconStage.BUSY.waiting)
        assertEquals(IconStage.ERROR,IconStage.reconcile(IconStage.ERROR,200,201,true))
        assertEquals(IconStage.TIMEOUT,IconStage.reconcile(IconStage.REQUESTED,200,100,false))
    }
}

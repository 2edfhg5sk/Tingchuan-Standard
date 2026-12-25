// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class DlnaReceiver68Test {
    @Test fun attributesAreShownOnlyWhenActuallyReported() {
        assertEquals("型号未报告\n固件版本未报告",DlnaProduct().description())
        val model=DlnaProduct(manufacturer="Sound",model="S8",number="S8",software="R-2.0")
        assertEquals("Sound · S8\n固件版本未报告 · 软件 R-2.0",model.description())
        assertTrue(model.copy(firmware="1.2.3").description().contains("固件 1.2.3"))
    }
    @Test fun storesOnlyReportedProductInformation() {
        val receiver=DlnaProduct().with("manufacturer","Sample Sound").with("modelName","Desk Mini")
            .with("modelNumber","D-68").with("x:X_FirmwareVersion","1.10.22.14").with("SWVersion","2.0.1")
        assertEquals(DlnaProduct("Sample Sound","Desk Mini","D-68","1.10.22.14","2.0.1"), receiver)
        val text=receiver.summary("urn:schemas-upnp-org:service:AVTransport:1")
        assertTrue(text.contains("firmware=1.10.22.14"))
        assertTrue(text.contains("avTransport=1"))
    }
    @Test fun absenceIsExplicitAndUnrelatedVersionsAreIgnored() {
        val empty=DlnaProduct().with("version","9").with("specVersion","1.1").with("modelDescription","Media player")
        assertEquals(DlnaProduct(),empty)
        assertTrue(empty.summary("unknown").contains("model=unreported"))
        assertTrue(empty.summary("AVTransport:2").contains("firmware=unreported"))
    }
    @Test fun doesNotReportFriendlyNamesSerialNumbersAddressesOrIds() {
        for (tag in listOf("friendlyName","UDN","serialNumber","modelURL","icon","MAC","URLBase","name","uuid")) {
            assertEquals(DlnaProduct(),DlnaProduct().with(tag,"Not public"))
        }
        for (value in listOf("01:23:45:67:89:AB","name@example.test","GUEST\nforged","192.168.1.51",
            "https://fixture.invalid/","ABC123456789012","id-112233445566","serial 1234", "x".repeat(96))) {
            assertNull(DlnaProduct().with("modelName",value).model)
        }
    }
    @Test fun slowOrForeignRepliesNeverLookLikeAValidCurrentSample() {
        assertFalse(DlnaCompatibility.stale(3999))
        assertTrue(DlnaCompatibility.stale(4000))
        assertTrue(DlnaCompatibility.stale(29418))
        assertEquals("",DlnaCompatibility.trackUri("NOT_IMPLEMENTED"))
        assertEquals("x-external:item",DlnaCompatibility.trackUri(" x-external:item "))
        assertEquals("",DlnaCompatibility.trackUri(null))
    }
    @Test fun commandsHaveActionableFailureReasons() {
        assertFalse(DlnaCompatibility.unavailableSeek(TransportRejected(701)))
        for(code in listOf(401,710,711))assertTrue(DlnaCompatibility.unavailableSeek(TransportRejected(code)))
        assertTrue(DlnaCompatibility.message(TransportRejected(714)).contains("格式"))
        assertTrue(DlnaCompatibility.message(TransportRejected(715)).contains("正忙"))
        assertTrue(DlnaCompatibility.message(java.net.SocketException("EACCES")).contains("权限"))
        assertTrue(DlnaCompatibility.message(java.net.SocketTimeoutException()).contains("超时"))
    }
}

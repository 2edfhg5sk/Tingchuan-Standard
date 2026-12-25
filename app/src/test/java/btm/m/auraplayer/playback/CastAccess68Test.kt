// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import org.junit.Assert.*
import org.junit.Test

class CastAccess68Test {
    @Test fun oldAndroidDoesNotNeedLocationOrNearbyForSsdp() {
        for (sdk in 33..35) for (restricted in listOf(true,false)) assertNull(CastAccess.permission(sdk,restricted))
        assertNull(CastAccess.permission(36,false))
        assertEquals("android.permission.NEARBY_WIFI_DEVICES",CastAccess.permission(36,true))
    }
    @Test fun localNetworkIsMandatoryFromAndroid17() {
        for (sdk in 37..40) for (restricted in listOf(true,false))
            assertEquals("android.permission.ACCESS_LOCAL_NETWORK",CastAccess.permission(sdk,restricted))
    }
    @Test fun distinguishesPermissionFromNetworkAndUpnpErrors() {
        assertTrue(SecurityException().lanDenied())
        assertTrue(java.io.IOException("outer",java.net.SocketException("sendto failed: EPERM")).lanDenied())
        assertTrue(java.net.SocketException("EACCES (Permission denied)").lanDenied())
        assertFalse(java.net.SocketTimeoutException().lanDenied())
        assertFalse(java.net.SocketException("Connection reset").lanDenied())
        assertFalse(java.io.IOException("UPnP 401 Invalid Action").lanDenied())
    }
}

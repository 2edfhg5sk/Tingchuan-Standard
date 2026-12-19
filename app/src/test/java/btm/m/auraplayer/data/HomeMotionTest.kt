package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class HomeMotionTest {
    @Test fun noArbitraryPathsFromSettings() {
        val key = "a".repeat(32)
        listOf("mp4","webp","gif").forEach { assertTrue(HomeMotion.valid("$key.$it")) }
        listOf("", "../$key.mp4", "$key.mp4.jpg", "https://a.com/$key.mp4", "/sdcard/$key.gif").forEach {
            assertFalse(HomeMotion.valid(it))
        }
    }

    @Test fun preserveReadability() {
        assertEquals(.10f,HomeMotion.opacity(-1),.001f)
        assertEquals(.55f,HomeMotion.opacity(100),.001f)
        assertFalse(Appearance().motionEnabled)
        assertEquals(.30f,HomeMotion.opacity(Appearance().motionStrength),.001f)
    }

    @Test fun orientationAndLimits() {
        assertTrue(HomeMotion.fits(1080,2400))
        assertTrue(HomeMotion.fits(3840,2160))
        assertFalse(HomeMotion.fits(3840,3840))
        assertFalse(HomeMotion.fits(0,720))
        assertFalse(HomeMotion.fits(Int.MAX_VALUE,Int.MAX_VALUE))
    }

    @Test fun exactByteLimitWithoutTrustingReportedSize() {
        val data = ByteArray(70000) { it.toByte() }
        val out = ByteArrayOutputStream()
        HomeMotion.copyLimited(data.inputStream(),out,data.size)
        assertArrayEquals(data,out.toByteArray())
        for (invalid in listOf(ByteArray(0),data + 1.toByte())) {
            val rejected = ByteArrayOutputStream()
            assertTrue(runCatching { HomeMotion.copyLimited(invalid.inputStream(),rejected,data.size) }.isFailure)
            assertTrue(rejected.size() <= data.size)
        }
    }
}

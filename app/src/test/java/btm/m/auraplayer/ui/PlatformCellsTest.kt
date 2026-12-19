package btm.m.auraplayer.ui
import org.junit.Assert.*
import org.junit.Test
class PlatformCellsTest {
    private val labels = listOf("通用","网易云音乐","QQ音乐","酷狗概念版","汽水音乐","波点音乐","酷我音乐")
    @Test fun wideScreenFitsAndPhoneScrolls() {
        val cell = platformCellDp(labels, 1f)
        assertTrue(cell >= 98f)
        assertTrue(cell * labels.size < 960f)
        assertTrue(cell * labels.size > 360f)
    }
    @Test fun fontScaleAndLongPluginName() {
        assertTrue(platformCellDp(labels,1.5f) > platformCellDp(labels,1f))
        assertTrue(platformCellDp(labels + "一个很长的第三方插件",1f) > platformCellDp(labels,1f))
        assertTrue(platformCellDp(labels + "x".repeat(500),1f) <= 240f)
    }
}

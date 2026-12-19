package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * 可选云端写：默认关闭、开关字段与设置项存在、源码门控契约（不依赖 Android 运行时）。
 */
class CloudWriteSettingsTest {
    private fun src(path: String): String {
        val file = File(path)
        assertTrue("找不到 $path（工作目录：${File("").absolutePath}）", file.exists())
        return file.readText(Charsets.UTF_8)
    }

    @Test fun appearanceCloudWriteSwitchesDefaultToFalse() {
        val text = src("src/main/java/btm/m/auraplayer/data/AuraSettings.kt")
        assertTrue(Regex("""val\s+neteaseCloudWriteEnabled\s*:\s*Boolean\s*=\s*false""").containsMatchIn(text))
        assertTrue(Regex("""val\s+qqCloudWriteEnabled\s*:\s*Boolean\s*=\s*false""").containsMatchIn(text))
        assertTrue(text.contains("prefs.getBoolean(\"neteaseCloudWriteEnabled\", false)"))
        assertTrue(text.contains("prefs.getBoolean(\"qqCloudWriteEnabled\", false)"))
    }

    @Test fun settingsPageExposesBothCloudWriteSwitches() {
        val text = src("src/main/java/btm/m/auraplayer/ui/SettingsPages.kt")
        assertTrue(text.contains("neteaseCloudWriteEnabled"))
        assertTrue(text.contains("qqCloudWriteEnabled"))
        assertTrue(text.contains("netease_cloud_write"))
        assertTrue(text.contains("qq_cloud_write"))
        // 两个开关应归入各自平台的设置分区，而不是云端「通用」分区
        val general = text.substringAfter("item(key = \"cloud_general_display\")").substringBefore("item(key = \"cloud_shortcuts\")")
        assertFalse("通用分区不应再出现云端自动写入开关", general.contains("netease_cloud_write") || general.contains("qq_cloud_write"))
        val netease = text.substringAfter("private fun LazyListScope.neteaseCloudItems(").substringBefore("private fun LazyListScope.qqCloudItems(")
        assertTrue(netease.contains("netease_cloud_write"))
        assertFalse(netease.contains("qq_cloud_write"))
        val qq = text.substringAfter("private fun LazyListScope.qqCloudItems(").substringBefore("@Composable\nfun LoginPage(")
        assertTrue(qq.contains("qq_cloud_write"))
        assertFalse(qq.contains("netease_cloud_write"))
    }

    @Test fun cloudWriteIsGatedBySwitchAndSession() {
        val vm = src("src/main/java/btm/m/auraplayer/AuraViewModel.kt")
        assertTrue(vm.contains("val neteaseCloudWriteAllowed"))
        assertTrue(vm.contains("settings.value.neteaseCloudWriteEnabled"))
        assertTrue(vm.contains("val qqCloudWriteAllowed"))
        assertTrue(vm.contains("settings.value.qqCloudWriteEnabled"))
        // 网易云收藏写入必须在门控内
        assertTrue(Regex("""if\s*\(neteaseCloudWriteAllowed\s*&&\s*song\.netease""").containsMatchIn(vm))
        // QQ 新建云端歌单不允许绕过开关
        assertTrue(vm.contains("if (trimmed.isEmpty() || !qqCloudWriteAllowed || app.qqEndpoint.isNotBlank())"))
        val edit = vm.substringAfter("internal fun editPlaylist(").substringBefore("private fun catalogPlaylistRow(")
        assertTrue(edit.contains("if (canWriteCloudPlaylist(ref)) tracks.playlistWriteGroups()[ref.platform].orEmpty() else emptyList()"))
        assertTrue(edit.contains("if (pending.isNotEmpty()) when (ref.platform)"))
        for (name in listOf("Qq", "Netease", "Catalog")) {
            assertTrue(edit.contains("write${name}PlaylistTracks(ref, pending, add)"))
        }
        val guard = vm.substringAfter("internal fun canWriteCloudPlaylist(").substringBefore("fun createNeteaseCloudPlaylist(")
        assertTrue(guard.contains("playlistRef(ref.platform, ref.remote) == ref && !isLikes(ref)"))
        assertTrue(guard.contains("qqCloudWriteAllowed && qqPlaylistForRef(ref) != null"))
        assertTrue(guard.contains("neteaseCloudWriteAllowed && neteasePlaylistForRef(ref) != null"))
        assertTrue(guard.contains("catalogExplicitPlaylistAllowed(ref.platform) && catalogPlaylistRow(ref) != null"))
    }

    @Test fun cloudWriteUsesPlatformApiOnlyWhenCalled() {
        val netease = src("src/main/java/btm/m/auraplayer/data/NeteaseApi.kt")
        assertTrue(netease.contains("suspend fun createPlaylist"))
        assertTrue(netease.contains("suspend fun updatePlaylist"))
        assertTrue(netease.contains("suspend fun deletePlaylist"))
        val qq = src("src/main/java/btm/m/auraplayer/data/QqMusicApi.kt")
        assertTrue(qq.contains("suspend fun qqEditPlaylist"))
        assertTrue(qq.contains("suspend fun qqDeletePlaylist"))
    }
}

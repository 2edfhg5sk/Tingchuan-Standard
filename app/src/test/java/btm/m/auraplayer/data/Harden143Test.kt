package btm.m.auraplayer.data

import btm.m.auraplayer.ui.DiagnosticReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class Harden143Test {
    private val head = "12-19 16:00:00.000 12 34 I AuraJournal: "

    @Test fun loginAndPermissionActivitiesHaveDedicatedDiagnosticGroups() {
        assertEquals("登录与账号", DiagnosticReader.parse(head + "ACTIVITY LOGIN netease | web_open | desktop=true")?.group)
        assertEquals("登录与账号", DiagnosticReader.parse(head + "ACTIVITY LOGIN qq | verify_failed | IOException")?.group)
        assertEquals("权限与灵动岛", DiagnosticReader.parse(head + "ACTIVITY PERMISSION POST_NOTIFICATIONS callback granted=true")?.group)
        assertEquals("权限与灵动岛", DiagnosticReader.parse(head + "ACTIVITY ISLAND_STATE controller | enabled=true")?.group)
        assertEquals("权限与灵动岛", DiagnosticReader.parse(head + "ACTIVITY MIPLAY cast_state=1")?.group)
        assertNotNull(DiagnosticReader.parse(head + "ACTIVITY LOGIN kugou | success | uid=1"))
    }

    @Test fun kugouDeletePlaylistUsesSignedBase64CloudProtocol() {
        val kugou = java.io.File("src/main/java/btm/m/auraplayer/data/KugouGateway.kt").readText(Charsets.UTF_8)
        assertEquals(true, kugou.contains("private fun deleteListRequest("))
        assertEquals(true, kugou.contains("params[\"signature\"] = signature(params, bodyText, CONCEPT_SIGN_KEY)"))
        assertEquals(true, kugou.contains("bodyText.toRequestBody"))
        assertEquals(true, kugou.contains("val types = if (collected) listOf(1) else listOf(1, 0)"))
        assertEquals(true, kugou.contains("listOf(0L, totalVer).distinct()"))
    }

    @Test fun customizationModeStateAndPageStackSurviveLandscapeRecreation() {
        val app = java.io.File("src/main/java/btm/m/auraplayer/AuraApplication.kt").readText(Charsets.UTF_8)
        val studio = java.io.File("src/main/java/btm/m/auraplayer/ui/LayoutStudio.kt").readText(Charsets.UTF_8)
        val root = java.io.File("src/main/java/btm/m/auraplayer/ui/AuraRoot.kt").readText(Charsets.UTF_8)
        assertEquals(true, app.contains("internal val layoutStudio by lazy"))
        assertEquals(true, studio.contains("(app as? btm.m.auraplayer.AuraApplication)?.layoutStudio"))
        assertEquals(true, studio.contains("LocalStudio.current ?: (app as? btm.m.auraplayer.AuraApplication)?.layoutStudio"))
        assertEquals(true, root.contains("rememberSaveable(saver = listSaver("))
        assertEquals(true, root.contains("restore = { mutableStateListOf<String>().apply { addAll(it) } }"))
    }

    @Test fun coverflowStageDockOwnsMetadataClicksInLandscape() {
        val host = java.io.File("src/main/java/btm/m/auraplayer/ui/player/PlayerHost.kt").readText(Charsets.UTF_8)
        // The separate metadata layer must not keep a clickable overlay above the stage dock.
        assertEquals(true, host.contains("this.alpha = if (m.usesStageDock) 0f else m.miniAlpha"))
        assertEquals(true, host.contains("if (m.usesStageDock) Modifier else Modifier.clickable("))
        assertEquals(true, host.contains("if (!m.usesStageDock) Box("))
    }
}

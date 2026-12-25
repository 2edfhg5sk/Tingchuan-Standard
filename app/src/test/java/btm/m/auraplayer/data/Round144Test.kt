package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class Round144Test {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun wanRequiresManualKeyAndCustomHeadersNeedConsent() {
        val wanEmpty = FusionScript.Source("3035916d00df1a4c44e5cd19fb00ee7f7b3da0cca6847e2df55c152146c3b4a7", "wan", "洛雪", true)
        assertTrue(wanEmpty.needsKey)
        assertFalse(wanEmpty.ready)
        assertTrue(wanEmpty.copy(configured = true).ready)
        assertFalse(java.io.File("src/main/assets/wan-source.js").exists())
        assertTrue(SourceRepair.metadata("洛雪", mapOf("ver" to "2.0.0", "source-ver" to "1.0.0")).isNotEmpty())
    }

    @Test fun durableJournalRotatesToCompressedSegment() {
        val f = tmp.newFile("events.log")
        val w = DurableJournal(f, 6)
        for (i in 10..16) w.append(i.toString())
        val gz = java.io.File(f.parentFile, "events.log.previous.gz")
        val plain = java.io.File(f.parentFile, "events.log.previous")
        assertTrue(gz.isFile)
        assertFalse(plain.exists())
        assertEquals(listOf("14", "15", "16"), DurableJournal(f).read())
        w.clear()
        assertTrue(DurableJournal(f).read().isEmpty())
        assertFalse(gz.exists())
    }

    @Test fun adapterSupportsCryptoModulesAndHeaderConsent() {
        val js = java.io.File("src/main/assets/music_source_preload.js").readText(Charsets.UTF_8)
        for (needle in listOf("EVENT_NAMES", "aesEncrypt", "rsaEncrypt", "randomBytes", "buffer", "md5", "fetch", "URLSearchParams", "SourceURL")) {
            assertTrue("missing $needle", js.contains(needle))
        }
        val runtime = java.io.File("src/main/java/btm/m/auraplayer/data/MusicSourceRuntime.kt").readText(Charsets.UTF_8)
        for (needle in listOf("aesEncrypt", "rsaEncrypt", "methodToken.matches(requestedMethod)", "httpRequest")) {
            assertTrue("missing runtime $needle", runtime.contains(needle))
        }
    }

    @Test fun batchEnableDisableAndProbeReasonAreInTheToolsSection() {
        val ui = java.io.File("src/main/java/btm/m/auraplayer/ui/CatalogPreferences.kt").readText(Charsets.UTF_8)
        val tools = ui.substringAfter("音源管理 ·").substringBefore("Group(\"我的音源\")")
        assertTrue(tools.contains("批量\$action"))
        assertTrue(tools.contains("visible.size > 1"))
        assertTrue(ui.contains("probeDialog"))
        assertTrue(!ui.contains("音源安全模式"))
        assertTrue(ui.contains("确认风险并导入全部"))
        assertTrue(ui.contains("确认风险并选择本地脚本"))
        assertTrue(ui.contains("允许 HTTP 和脚本自带请求头"))
        assertTrue(!ui.contains("批量允许自定义请求头"))
        assertTrue(ui.contains("MusicSourceLog.test") || ui.contains("SOURCE_TEST"))
        assertTrue(ui.contains("测试结果 ·"))
        val fs = java.io.File("src/main/java/btm/m/auraplayer/data/FusionScript.kt").readText(Charsets.UTF_8)
        assertTrue(fs.contains("setHeaderConsent"))
        assertTrue(fs.contains("httpMediaAllowed"))
        assertTrue(fs.contains("CLEAR_HTTP_HEADER"))
        assertTrue(fs.contains("allowCleartextInitial"))
        val pb = java.io.File("src/main/java/btm/m/auraplayer/playback/PlaybackService.kt").readText(Charsets.UTF_8)
        assertTrue(pb.contains(";h=1"))
        assertTrue(pb.contains(";c=1"))
        val vm = java.io.File("src/main/java/btm/m/auraplayer/AuraViewModel.kt").readText(Charsets.UTF_8)
        val input = java.io.File("src/main/java/btm/m/auraplayer/data/InputTransport.kt").readText(Charsets.UTF_8)
        val service = java.io.File("src/main/java/btm/m/auraplayer/playback/ServiceInputs.kt").readText(Charsets.UTF_8)
        assertTrue(vm.contains("InputTransport.scriptUri("))
        assertTrue(vm.contains("InputTransport.routed("))
        assertTrue(service.contains("InputTransport.routed("))
        assertTrue(input.contains("FusionScript.bindHeaders("))
        assertTrue(input.contains(";h=1"))
        assertTrue(input.contains(";c=1"))
    }

    @Test fun diagnosticsExportUsesZipAndCompression() {
        val diag = java.io.File("src/main/java/btm/m/auraplayer/ui/Diagnostics.kt").readText(Charsets.UTF_8)
        assertTrue(diag.contains("application/zip"))
        assertTrue(diag.contains("writeDiagnosticZip"))
        assertTrue(diag.contains("ZipOutputStream"))
        val log = java.io.File("src/main/java/btm/m/auraplayer/data/AppLogManager.kt").readText(Charsets.UTF_8)
        assertTrue(log.contains("BEST_COMPRESSION"))
        val journal = java.io.File("src/main/java/btm/m/auraplayer/data/DurableJournal.kt").readText(Charsets.UTF_8)
        assertTrue(journal.contains("GZIPOutputStream"))
    }

    @Test fun kugouLoginHandlesExpiryVerificationAndTransient502() {
        val bridge = java.io.File("src/main/java/btm/m/auraplayer/data/ConceptBridge.kt").readText(Charsets.UTF_8)
        assertTrue(bridge.contains("KUGOU_PROFILE_HTTP_"))
        assertTrue(bridge.contains("loginVerifyText"))
        assertTrue(bridge.contains("verify_required"))
        assertTrue(bridge.contains("酷狗要求安全验证"))
        assertTrue(bridge.contains("二维码已过期"))
        assertTrue(bridge.contains("verifyUrl"))
        assertTrue(bridge.contains("listOf(\"message\",\"msg\",\"error\",\"error_msg\",\"reason\")"))
        val sheet = java.io.File("src/main/java/btm/m/auraplayer/ui/ConceptLoginSheet.kt").readText(Charsets.UTF_8)
        assertTrue(sheet.contains("打开酷狗概念版完成安全验证"))
        assertTrue(sheet.contains("打开安全验证页面"))
        val account = java.io.File("src/main/java/btm/m/auraplayer/data/CatalogAccount.kt").readText(Charsets.UTF_8)
        assertTrue(account.contains("verify_required"))
        val protocol = java.io.File("src/main/java/btm/m/auraplayer/data/LoginProtocol.kt").readText(Charsets.UTF_8)
        assertTrue(protocol.contains("is ProfileFailure ->"))
    }
}

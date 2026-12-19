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
        val js = java.io.File("src/main/assets/fusion-adapter.js").readText(Charsets.UTF_8)
        for (needle in listOf("lxCryptoApi", "aesEncrypt", "rsaEncrypt", "randomBytes", "cxCreateHash", "HmacSHA256", "cheerio", "dayjs", "cxRequire", "allowHeaders", "window.fetch")) {
            assertTrue("missing $needle", js.contains(needle))
        }
    }

    @Test fun batchEnableDisableAndProbeReasonAreInTheToolsSection() {
        val ui = java.io.File("src/main/java/btm/m/auraplayer/ui/CatalogPreferences.kt").readText(Charsets.UTF_8)
        val tools = ui.substringAfter("音源管理 ·").substringBefore("Group(\"我的音源\")")
        assertTrue(tools.contains("批量\$action"))
        assertTrue(tools.contains("visible.size > 1"))
        assertFalse(ui.contains("probeDialog"))
        assertFalse(ui.contains("允许脚本自定义请求头"))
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

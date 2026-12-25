package btm.m.auraplayer.data
import btm.m.auraplayer.update.TingUpdate
import org.junit.Assert.*
import org.junit.Test

class TingUpdateTest {
    @Test fun recoveryGroupContainsOnlySanitizedEvents() {
        val reader=btm.m.auraplayer.ui.DiagnosticReader
        val prefix="12-18 08:03:04.000 1 2 W AuraJournal: "
        for(event in listOf("RECOVERY_OPEN","RECOVERY_HOME","RECOVERY_LOGS","RECOVERY_FEEDBACK")) {
            assertEquals("闪退保护",reader.parse(prefix+event)?.group)
            assertNull(reader.parse(prefix+event+" user@example.invalid"))
        }
    }
    @Test fun onlyFullSha256IsAccepted() {
        val sha = "ab12".repeat(16)
        assertEquals(sha, TingUpdate.installerHash(sha.uppercase()))
        for (bad in listOf(null,org.json.JSONObject.NULL,123,"","null"," $sha",sha.dropLast(1),sha+"0","g".repeat(64))) {
            assertTrue(runCatching { TingUpdate.installerHash(bad) }.isFailure)
        }
    }
    @Test fun installerBytesAreVerifiedAgainBeforeInstall() {
        val file=java.io.File.createTempFile("ting-update-test",".apk")
        try {
            file.writeText("abc")
            val sha="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            TingUpdate.verifyHash(file,sha.uppercase())
            assertTrue(runCatching { TingUpdate.verifyHash(file,"0".repeat(64)) }.isFailure)
            file.writeText("abd")
            assertTrue(runCatching { TingUpdate.verifyHash(file,sha) }.isFailure)
        } finally { file.deleteOnExit() }
    }
    @Test fun versions() {
        assertTrue(TingUpdate.newer("1.4.41",0,"1.4.40",1020117))
        assertTrue(TingUpdate.newer("1.4.40",1020118,"1.4.40",1020117))
        assertFalse(TingUpdate.newer("1.4.40",0,"1.4.40",1020117))
        assertFalse(TingUpdate.newer("1.4.42",2,"1.4.40",1020117))
        assertFalse(TingUpdate.newer("1.4.38",1020120,"1.4.40",1020117))
        assertFalse(TingUpdate.newer("1.4.x",0,"1.4.40",1020117))
    }
    @Test fun independentPackageOnStableFeed() {
        val file="Tingchuan-1.4.42-standalone-final.apk"
        assertTrue(TingUpdate.matches(file,"standalone","stable"))
        assertTrue(TingUpdate.matches(file,"standalone","standalone"))
        assertFalse(TingUpdate.matches(file,"stable","stable"))
        assertFalse(TingUpdate.matches(file,"wear","stable"))
        assertFalse(TingUpdate.matches(file,"standalone","wear"))
        assertEquals("stable",TingUpdate.url("download","1.4.42","stable").queryParameter("channel"))
    }
    @Test fun channelsRemainIsolated() {
        assertEquals(listOf("standalone","stable"),TingUpdate.channels("standalone"))
        assertEquals(listOf("stable"),TingUpdate.channels("stable"))
        assertEquals(listOf("wear"),TingUpdate.channels("wear"))
        val old="Tingchuan-1.4.40-standard.apk"
        assertTrue(TingUpdate.matches(old,"standalone","standalone"))
        assertFalse(TingUpdate.matches(old,"standalone","stable"))
        assertTrue(TingUpdate.matches(old,"stable","stable"))
        assertTrue(TingUpdate.matches("Tingchuan-1.4.42-sync-wear.apk","wear","wear"))
        for(bad in listOf("standalone-wear","standard-standalone","../standalone","standalone/../file"))
            assertFalse(TingUpdate.matches("Tingchuan-1.4.42-$bad.apk","standalone","stable"))
    }
    @Test fun parallelPackagesCannotCrossUpdate() {
        val name = "Tingchuan-1.4.62-parallel.apk"
        assertEquals(listOf("standalone"), TingUpdate.channels("parallel"))
        assertTrue(TingUpdate.matches(name, "parallel", "standalone"))
        for (source in listOf("wear", "stable", "standalone")) {
            assertFalse(TingUpdate.matches(name, source, source))
            assertFalse(TingUpdate.matches("Tingchuan-1.4.62-$source.apk", "parallel", "standalone"))
        }
        assertFalse(TingUpdate.matches("Tingchuan-1.4.62-standalone-parallel.apk", "parallel", "standalone"))
        assertFalse(TingUpdate.matches("Tingchuan-1.4.62-standalone-parallel.apk", "standalone", "standalone"))
        assertFalse(TingUpdate.matches(name, "parallel", "stable"))
    }

    @Test fun edition() {
        for (watch in listOf(true,false)) {
            assertEquals(!watch,TingUpdate.accepts("Tingchuan-1.4.41-standard.apk",watch))
            assertEquals(watch,TingUpdate.accepts("Tingchuan-1.4.41-sync-wear.apk",watch))
            assertFalse(TingUpdate.accepts("other.apk",watch))
            assertFalse(TingUpdate.accepts("Tingchuan-wear-standard.apk",watch))
            assertFalse(TingUpdate.accepts("Tingchuan-../standard.apk",watch))
        }
    }
    @Test fun journalAllowlist(){
        val r=btm.m.auraplayer.ui.DiagnosticReader
        val prefix="12-18 08:03:04.000 1 2 I AuraJournal: "
        assertEquals("预加载",r.parse(prefix+"WARM_READY qq 200")?.group)
        assertNull(r.parse(prefix+"WARM_READY https://example.org"))
        assertNull(r.parse(prefix+"UNKNOWN someuser"))
        assertNull(r.parse(prefix+"PLAY arbitrary 200"))
    }
}

package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class Dispatch61Test {
    @Test fun scanUsesOnlyIdenticalDownloadsAndPreservesUserTags() {
        val local=Song(72L,"Singer - Title","<unknown>","Music",3L,7L,201010L,
            "content://media/external_primary/audio/media/72","",fileName="Singer - Title.mp3")
        val saved=local.copy(id=8L,title="Title",artist="Singer",duration=201000L)
        assertEquals(local.copy(title="Title",artist="Singer"),local.withLocalCredits(saved))
        val edited=local.copy(artist="User")
        assertEquals(edited,edited.withLocalCredits(saved))
        assertEquals("Custom",local.copy(title="Custom").withLocalCredits(saved).title)
        for (stale in listOf(null,saved.copy(uri="other"),saved.copy(duration=220000),saved.copy(fileName="other"))) {
            assertEquals(local.copy(artist=""),local.withLocalCredits(stale))
        }
    }
    @Test fun protectedAudioRequiresAnActualSampleEntry() {
        fun box(tag:String, data:ByteArray) = java.nio.ByteBuffer.allocate(data.size+8)
            .putInt(data.size+8).put(tag.toByteArray()).put(data).array()
        fun track(tag:String) = listOf("stbl","minf","mdia","trak","moov").fold(
            box("stsd", ByteArray(8)+box(tag,ByteArray(48)))) { data, name -> box(name,data) }
        val file = java.io.File.createTempFile("sample-entry", ".mp4")
        try {
            file.writeBytes(box("mdat", "enca".toByteArray())+track("mp4a"))
            assertFalse(AudioQuality.hasProtectedAudio(file))
            file.writeBytes(box("ftyp",ByteArray(8))+track("enca"))
            assertTrue(AudioQuality.hasProtectedAudio(file))
            file.writeBytes(track("enca").dropLast(1).toByteArray())
            assertFalse(AudioQuality.hasProtectedAudio(file))
        } finally { file.delete() }
    }
    @Test fun downloadTimeoutBudgetIsPerProviderAndTransfer() {
        val budget=DownloadBudget()
        assertEquals(6000L,budget.timeoutFor("first","wy",2))
        budget.noteTimeout("first","wy")
        assertEquals(3200L,budget.timeoutFor("first","wy",2))
        budget.noteTimeout("first","wy")
        assertEquals(0L,budget.timeoutFor("first","wy",2))
        assertEquals(11000L,budget.timeoutFor("second","wy",1))
        assertEquals(11000L,budget.timeoutFor("first","kg",1))
        assertEquals(11000L,DownloadBudget().timeoutFor("first","wy",1))
    }
    @Test fun trustedSourceLongUrlsAndRedirectsPreserveRange() {
        val url = "http://localhost:12345/stream?ticket="+"x".repeat(9000)
        assertNotNull(FusionScript.mediaLink(url,true))
        assertNotNull(SourceNetwork.normalizeUrl(url))
        val req=okhttp3.Request.Builder().url("http://localhost:12345/start")
            .header("Range","bytes=0-3").header("If-Range","fixture").header("X-Device-Tag","qa").build()
        val next=FusionScript.audioRedirect(req,url,true)
        assertEquals(url,next.url.toString())
        assertEquals("fixture",next.header("If-Range"))
        assertEquals("qa",next.header("X-Device-Tag"))
        assertNull(FusionScript.mediaLink("file:///tmp/a",true))
    }
    @Test fun privacyRetainsUsefulTimeline() {
        val marker="qaSecretExample"
        val text="phase=load Authorization: Bearer $marker status=206\nCookie: a=x; b=$marker requestId=23\n"+
            "console before {\"apiKey\":\"$marker\",\"phase\":\"ready\"} https://user:$marker@example.org/$marker?sig=$marker\n"+
            "owner=42 test@example.org 13800138000"
        val safe=DiagnosticPrivacy.scrub(text)
        for (word in listOf(marker,"test@example.org","13800138000")) assertFalse(safe.contains(word))
        for (word in listOf("phase=load","status=206","requestId=23","console before","ready","owner=42")) assertTrue(word,safe.contains(word))
    }
    @Test fun credentialsAndSignedLinksAreRemovedBeforeLogging() {
        val marker="qaSecretExample"
        val raw=listOf("Cookie: a=x; b=$marker", "Authorization: Basic $marker", "https://example.org/id?sig=$marker",
            "{\"api_key\":\"$marker\"}", "sk-"+marker, "X-Api-Key: $marker", "key=$marker", "token='$marker'", "signature=$marker")
        raw.forEach { assertFalse(DiagnosticPrivacy.scrub(it).contains(marker)) }
        assertEquals("engine=45 src=43 status=206", DiagnosticPrivacy.scrub("engine=45 src=43 status=206"))
    }
    @Test fun privacyOnLegacyRecordsAndMultiPartAuth() {
        val marker = "qaPrivateProbe"
        for (field in listOf("username", "uid", "昵称", "密钥", "access-key", "session_id", "clientId")) {
            assertFalse(DiagnosticPrivacy.scrub("$field=$marker phase=ok").contains(marker))
        }
        val header = "Authorization: Digest username=demo, realm=$marker, response=$marker status=403\nrequestId=78"
        val safe = DiagnosticPrivacy.scrub(header)
        assertFalse(safe.contains(marker))
        assertTrue(safe.contains("status=403") && safe.contains("requestId=78"))
    }
    @Test fun laterTimeoutKeepsEarlierSearchResults() = kotlinx.coroutines.runBlocking {
        val called = mutableListOf<Int>()
        val result = FusionSearch.orderedSearch(listOf(2,1,3), 200L) {
            called.add(it)
            if (it == 1) kotlinx.coroutines.awaitCancellation()
            listOf(it)
        }
        assertEquals(listOf(2,1), called)
        assertEquals(listOf(2), result)
    }
    @Test fun savedAudioLabelOnlyUsesMeasuredTier() {
        val old = org.json.JSONObject().put("id",5).put("uri","content://old").put("quality","flac")
        val recent = org.json.JSONObject(old.toString()).put("uri","content://new").put("measured","kbps:96")
            .put("sourceName","第二项").put("completed",2)
        val rows = btm.m.auraplayer.download.MusicDownloads.decodeHistory(listOf(old.toString(), recent.toString()))
        assertEquals(listOf("约 96 kbps · 第二项", ""), rows.map { it.detail })
    }
    private fun record(name:String, platform:SourcePlatform=SourcePlatform.KW) =
        MusicSourceRecord(name,name,"","","","","",1,2,mapOf(platform to listOf(MusicQuality.K128)))

    @Test fun activeOrderSurvivesStaleIdsAndDuplicates() {
        val state=MusicSourceState(listOf(record("a"),record("b"),record("c"),record("other",SourcePlatform.WY)),
            listOf("b","missing","other","a","b"))
        assertEquals(listOf("b","a"),state.enabledFor(SourcePlatform.KW).map { it.id })
        assertEquals(listOf("a","b"),state.copy(enabledIds=listOf("a","b")).enabledFor(SourcePlatform.KW).map { it.id })
    }
    @Test fun modeDoesNotRequireCrossPlatformConsentToUseSameId() {
        for (policy in RoutePolicy.entries) {
            assertFalse(policy.directAllowed(false,true,true))
            assertFalse(policy.directAllowed(true,false,true))
            assertEquals(policy!=RoutePolicy.PLATFORM,policy.tryInput(true,false,true))
        }
        assertTrue(RoutePolicy.SOURCE.directAllowed(true,true,false))
        assertTrue(RoutePolicy.SMART.directAllowed(true,true,false))
        assertFalse(RoutePolicy.SMART.tryInput(true,false,false))
        assertTrue(RoutePolicy.SMART.tryInput(true,true,false))
    }
    @Test fun temporaryFailureOrRepeatAloneNeverSkips() {
        val q=QueueRecovery {100L}
        q.select(QueueSlot(3,"key"),QueueAction.CONTINUE)
        fun allows(fault:PlaybackFault,repeat:Boolean=false,global:Boolean=false)=
            q.allows(SkipOptions(),PlaybackIssue("key",3,100L,fault),repeat,false,false,global)
        assertTrue(allows(PlaybackFault.NETWORK))
        assertFalse(canCommitCandidate(false,true,true,false))
        assertFalse(allows(PlaybackFault.NETWORK,true))
        assertFalse(allows(PlaybackFault.NETWORK,global=true))
        for(fault in listOf(PlaybackFault.OUTPUT,PlaybackFault.STALLED,PlaybackFault.TIMEOUT,
            PlaybackFault.PLAYER,PlaybackFault.DECODER,PlaybackFault.PERMISSION))assertFalse(allows(fault))
    }
    @Test fun skipBudgetStopsBeforeCycleOrQueueEnd() {
        val q=QueueRecovery {100L}
        q.select(QueueSlot(3,"key"),QueueAction.CONTINUE)
        assertTrue(q.candidates(SkipOptions()){_,_->null}.isEmpty())
        assertTrue(q.candidates(SkipOptions()){_,_->QueueSlot(3,"key")}.isEmpty())
        val next=q.candidates(SkipOptions()){i,_->QueueSlot(i+1,"k"+(i+1))}
        assertEquals(3,next.size)
        q.commit(next.last())
        assertTrue(q.candidates(SkipOptions()){i,_->QueueSlot(i+1,"k"+(i+1))}.isEmpty())
    }
    @Test fun sourceDeadlineIsSharedAcrossQualities() {
        assertEquals(4100L,sourceWindowMs(12500,2))
        assertEquals(1625L,sourceWindowMs(6500,4))
        assertEquals(800L,sourceWindowMs(800,8))
        assertEquals(7800L,sourceWindowMs(7800,1))
        assertEquals(0L,sourceWindowMs(-1,4))
    }
    @Test fun maintenanceOnlySuppressesSameProviderWithinOneTransfer() {
        val budget=DownloadBudget()
        budget.recordFailure("a","tx","接口维护中")
        assertNotNull(budget.refusal("a","tx"))
        assertNull(budget.refusal("b","tx")); assertNull(budget.refusal("a","wy"))
        assertNull(DownloadBudget().refusal("a","tx"))
        budget.recordFailure("b","kw","单曲超时")
        assertNull(budget.refusal("b","kw"))
    }
}

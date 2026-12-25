package btm.m.auraplayer.data
import btm.m.auraplayer.update.*
import org.junit.Assert.*
import org.junit.Test
import org.json.*
import java.util.Base64

class FeedbackTest {
    private val f=FeedbackClient
    @Test fun privateContactSeparateFromFeedback(){
        val obj=f.contactBody("email"," test@example.org ",Receipt(8L,"b".repeat(24),"bug"))
        assertEquals("test@example.org",obj.getString("contact"))
        assertFalse(obj.has("log") || obj.has("content"))
        assertFalse(f.body("bug","问题重现步骤",null).has("contact"))
        val ticket=Receipt(9L,"a".repeat(24),"bug")
        val bound=f.contactBody("phone","+1 202 555 0100",ticket)
        assertEquals(ticket.code,bound.getString("token"))
        assertEquals(9L,bound.getLong("feedbackId"))
        assertFalse(f.validContact("email","wrong"))
        assertFalse(f.validContact("phone","------"))
        assertFalse(f.validContact("other","abc\ndef"))
        assertFalse(f.validContact("other","a".repeat(121)))
        assertTrue(runCatching{f.contactBody("other","example",Receipt(1L,"",""))}.isFailure)
        assertEquals("/api/contact",TingUpdate.url("contact","1.4.40").encodedPath)
    }
    @Test fun onlyThisReceiptCanOwnTheOptionalContact(){
        val child=Receipt(10,"c".repeat(24),"bug",9)
        val entry=FeedbackClient.Contact("email","test@example.org")
        assertNull(f.bindContact(null,entry){_,_->error("unbound")})
        assertNull(f.bindContact(child,null){_,_->error("not opted in")})
        assertNull(f.bindContact(Receipt(9,"bad","bug"),entry){_,_->error("invalid")})
        var calls=0
        assertTrue(runCatching{f.bindContact(child,entry){_,_->calls++;error("offline")}}.isFailure)
        assertEquals(1,calls)
        assertEquals(3L,f.bindContact(child,entry){owner,value->
            calls++
            val body=f.contactBody(value.kind,value.text,owner)
            assertEquals(10L,body.getLong("feedbackId"))
            assertEquals(child.code,body.getString("token"))
            3L
        }!!)
        assertEquals(2,calls)
    }
    @Test fun contactResponseBelongsToSubmittedTicket() {
        val ticket=Receipt(12,"a".repeat(24),"bug",10)
        val response=JSONObject().put("ok",true).put("id",31L)
        // WorkBuddy returns the contact id, not the feedback id.
        assertEquals(31L,f.parseContactReceipt(ticket,response))
        assertEquals(31L,f.parseContactReceipt(ticket,response.put("feedbackId",12L)))
        assertTrue(runCatching{f.parseContactReceipt(ticket,response.put("feedbackId",10L))}.isFailure)
        assertTrue(runCatching{f.parseContactReceipt(ticket,JSONObject().put("ok",true))}.isFailure)
        assertTrue(runCatching{f.parseContactReceipt(ticket,response.put("feedbackId",12L).put("ok",false))}.isFailure)
        assertTrue(runCatching{f.parseContactReceipt(ticket,response.put("ok",true).put("id",0L))}.isFailure)
    }
    @Test fun previewDetectionUsesDeclaredFrames(){
        val head=ByteArray(64)
        head[0]=(-1).toByte();head[1]=(-5).toByte()
        "Xing".toByteArray().copyInto(head,36)
        head[43]=1
        head[46]=5
        assertTrue(SourceRoute.shortSample(head,180000L))
        head[46]=27
        assertFalse(SourceRoute.shortSample(head,180000L))
        assertFalse(SourceRoute.shortSample(head.copyOf(20),180000L))
        head[43]=0;head[46]=5
        assertFalse(SourceRoute.shortSample(head,180000L))
    }
    @Test fun noAttachmentByDefault(){
        val obj=f.body("question","功能咨询测试",null)
        assertFalse(obj.has("log"))
        assertEquals("app",obj.getString("source"))
        assertEquals("android",obj.getString("platform"))
        assertFalse(f.valid("  abc "))
        assertFalse(f.valid("字".repeat(2001)))
        assertTrue(f.valid("🎶".repeat(2000)))
    }
    private fun unzip(bytes:ByteArray):Map<String,String> {
        val files=linkedMapOf<String,String>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while(true) {
                val entry=zip.nextEntry ?: break
                files[entry.name]=zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return files
    }
    @Test fun oversizedCastOnlyReportRetainsLatestEvents() {
        val bytes = ByteArray(290000).also { java.util.Random(186).nextBytes(it) }
        val log = Base64.getEncoder().encodeToString(bytes).chunked(90).joinToString("\n") + "\nCAST_CLOSE viewer_closed"
        val extras = btm.m.auraplayer.ui.DiagnosticExtras(dlnaLog=log)
        val snapshot = checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(emptyList(),extras,100000))
        assertTrue(snapshot.bytes <= 100000)
        val saved = unzip(snapshot.zip).getValue("dlna.log")
        assertTrue(saved.contains("已截取最近日志"))
        assertTrue(saved.contains("CAST_CLOSE viewer_closed"))
    }
    @Test fun webCastTraceReachesFeedbackBody() {
        val lines=listOf("CAST_OPEN mode=web","CAST_POWER event=SCREEN_OFF fg=true awake=true",
            "CAST_GAP mode=web retries=7 outageMs=18300","CAST_WEB reconnected gapMs=19000",
            "CAST_LIBRARY relay_ready","CAST_CLOSE mode=lyrics reason=viewer_closed").map {
            "12-24 00:27:31.000 41 42 W AuraJournal: ACTIVITY $it"
        }
        val rows=lines.map { checkNotNull(btm.m.auraplayer.ui.DiagnosticReader.parse(it)) }
        assertTrue(rows.all { it.group=="投放" })
        val extras=btm.m.auraplayer.ui.DiagnosticExtras(journalLines=lines,dlnaLog=lines.joinToString("\n"))
        val zip=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,extras)).zip
        val attachment=f.body("bug","投放断开重连",zip).getJSONObject("log")
        val files=unzip(Base64.getDecoder().decode(attachment.getString("base64")))
        for(name in listOf("dlna.log","诊断日志.txt","app-events.log")) {
            val log=files.getValue(name)
            for(tag in listOf("CAST_OPEN","SCREEN_OFF","outageMs=18300","gapMs=19000","relay_ready","viewer_closed"))
                assertTrue(log.contains(tag))
        }
    }
    @Test fun castOnlyAttachmentSurvivesEmptyDiagnosticList() {
        val sample=btm.m.auraplayer.ui.DiagnosticExtras(dlnaLog="CAST_GAP mainQueueMs=50400")
        val snap=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(emptyList(),sample))
        assertTrue(snap.bytes>0)
        val large=sample.copy(musicLog=(java.util.UUID.randomUUID().toString()+"\n").repeat(4000))
        val small=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(emptyList(),large,snap.bytes+16))
        assertTrue(small.bytes<=snap.bytes+16)
    }
    @Test fun dlnaWarningsReachTheExactUploadWithSecretsRemoved() {
        val line = "12-23 22:48:01.000 41 42 W AuraJournal: ACTIVITY DLNA_ERROR action=Seek http=500 upnp=710 token=dlna_fixture_secret"
        val row = checkNotNull(btm.m.auraplayer.ui.DiagnosticReader.parse(line))
        assertEquals("投放", row.group)
        assertEquals("W", row.level)
        val sample = btm.m.auraplayer.ui.DiagnosticExtras(journalLines=listOf(line), dlnaLog=line)
        val snapshot = checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(listOf(row),sample))
        val attachment = f.body("bug","模拟接收端拒绝定位",snapshot.zip).getJSONObject("log")
        val files = unzip(Base64.getDecoder().decode(attachment.getString("base64")))
        for(name in listOf("dlna.log","诊断日志.txt","app-events.log")){
            val log=files.getValue(name)
            assertTrue(log.contains("action=Seek http=500 upnp=710"))
            assertFalse(log.contains("dlna_fixture_secret"))
        }
    }

    @Test fun zipSnapshotContainsAllRowsAndEveryLogSource(){
        val rows=List(1025){btm.m.auraplayer.ui.Diagnostic("12-18 12:00:00.000","I","预加载","WARM_READY","qq",it.toString())}
        val line="12-18 12:00:00.000 1 1 I AuraJournal: ACTIVITY TEST hello"
        val extras=btm.m.auraplayer.ui.DiagnosticExtras(
            journalLines=listOf(line),
            logcat=AppLogManager.parseLogcatLines(listOf(line)),
            musicLog="auth line",
            sourceLog="source line",
            crashes=listOf("crash_test.log" to "Exception: boom"),
            deviceInfo="device info",
        )
        val snapshot=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,extras))
        assertEquals(1025,snapshot.rows.size)
        assertEquals(0,snapshot.omitted)
        val body=f.body("bug","附件大小边界测试",snapshot.zip).getJSONObject("log")
        assertEquals("Tingchuan-diagnostics.zip",body.getString("name"))
        assertEquals("application/zip",body.getString("contentType"))
        assertEquals(snapshot.bytes,body.getInt("size"))
        val files=unzip(Base64.getDecoder().decode(body.getString("base64")))
        for(name in listOf("README.txt","诊断日志.txt","app-events.log","app-logcat.txt","music-auth.log","music-source.log","crashes/crash_test.log","device-info.txt")) {
            assertTrue("missing $name",files.containsKey(name))
        }
        assertTrue(files.getValue("诊断日志.txt").contains("WARM_READY"))
        assertTrue(files.getValue("诊断日志.txt").lines().count{it.contains("WARM_READY")}==1025)
        assertTrue(files.getValue("app-events.log").contains("ACTIVITY TEST hello"))
        assertTrue(files.getValue("app-logcat.txt").contains("ACTIVITY TEST hello"))
        assertTrue(files.getValue("music-auth.log").contains("auth line"))
        assertTrue(files.getValue("music-source.log").contains("source line"))
        assertTrue(files.getValue("README.txt").contains("music-source.log"))
        assertTrue(files.getValue("crashes/crash_test.log").contains("Exception: boom"))
        val exact=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,extras,snapshot.bytes+64))
        assertEquals(1025,exact.rows.size)
        assertEquals(0,exact.omitted)
        val cap=snapshot.bytes/2
        val smaller=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,extras,cap))
        assertTrue(smaller.bytes<=cap)
        assertTrue(smaller.omitted>=1)
        assertTrue(smaller.rows.size+smaller.omitted==1025)
        assertNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,extras,1))
    }
    @Test fun attached(){
        val data="投放测试 ABC".toByteArray()
        val log=f.body("bug","联调测试反馈",data).getJSONObject("log")
        assertEquals("Tingchuan-diagnostics.zip",log.getString("name"))
        assertEquals("application/zip",log.getString("contentType"))
        assertEquals(data.size,log.getInt("size"))
        assertArrayEquals(data,Base64.getDecoder().decode(log.getString("base64")))
        assertTrue(runCatching{ f.body("bug","诊断超限测试",ByteArray(2097153){1}) }.isFailure)
    }
    @Test fun recoveryOnlyForRepeatedRecentCrashes(){
        val r=btm.m.auraplayer.ui.Recovery
        val two=listOf(800000L to android.app.ApplicationExitInfo.REASON_CRASH,900000L to android.app.ApplicationExitInfo.REASON_ANR)
        assertEquals(900000L,r.loop(two,1000000L,0L))
        assertNull(r.loop(two,1000000L,900000L))
        assertNull(r.loop(two,1150000L,0L))
        assertNull(r.loop(two.take(1)+(900000L to android.app.ApplicationExitInfo.REASON_USER_REQUESTED),1000000L,0L))
    }
    @Test fun replies(){
        val data=JSONObject("""{"feedback":{"id":7,"content":"问题","status":"read"},"replies":[{"createdAt":"2026-03","content":"第二"},{"createdAt":"2026-01","content":"第一"}]}""")
        assertEquals(listOf("第一","第二"),f.parse(7,data).replies.map{it.answer})
        assertTrue(runCatching{f.parse(8,data)}.isFailure)
        assertFalse(Receipt(4,"","").valid())
    }
    @Test fun followUpIsBoundedAndUsesOnlyReference() {
        val text="请查看补充信息"
        val follow=checkNotNull(f.followUp(9,text))
        assertEquals("补充反馈 #9\n"+text,follow)
        assertFalse(f.body("bug",follow,null).has("log"))
        assertNull(f.followUp(-1,text))
        assertNull(f.followUp(9,"不足五字"))
        val max=2000-"补充反馈 #9\n".length
        assertNotNull(f.followUp(9,"🎶".repeat(max)))
        assertNull(f.followUp(9,"🎶".repeat(max+1)))
    }
}

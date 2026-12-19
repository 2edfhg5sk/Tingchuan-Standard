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
    @Test fun wholeUtf8RowsWithNoCountLimit(){
        val rows=List(1025){btm.m.auraplayer.ui.Diagnostic("12-18 12:00:00.000","I","预加载","WARM_READY","qq",it.toString())}
        val snapshot=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(rows))
        assertEquals(1025,snapshot.rows.size)
        assertEquals(snapshot.bytes, f.body("bug","附件大小边界测试",snapshot.text).getJSONObject("log").getInt("size"))
        val exact=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,snapshot.bytes))
        assertEquals(rows,exact.rows)
        val smaller=checkNotNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,snapshot.bytes-1))
        assertEquals(1,smaller.omitted)
        assertEquals(rows.dropLast(1),smaller.rows)
        assertNull(btm.m.auraplayer.ui.LogSnapshot.build(rows,1))
    }
    @Test fun attached(){
        val text="投放测试 ABC"
        val log=f.body("bug","联调测试反馈",text).getJSONObject("log")
        assertEquals(text.toByteArray().size,log.getInt("size"))
        assertEquals(text,String(Base64.getDecoder().decode(log.getString("base64"))))
        assertTrue(runCatching{ f.body("bug","诊断超限测试","x".repeat(2097153)) }.isFailure)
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

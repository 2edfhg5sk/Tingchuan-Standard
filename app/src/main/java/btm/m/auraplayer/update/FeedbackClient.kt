// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.update

import android.content.Context
import btm.m.auraplayer.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

internal class Receipt(val id:Long, val code:String, val label:String, val parent:Long=0) {
    fun valid() = id>0 && code.matches(Regex("[a-f0-9]{24}"))
}
internal data class DeveloperNote(val question:String,val answer:String,val time:String,val author:String="开发者",val role:String="dev",val id:Long=0L)
internal data class Discussion(val question:String,val status:String,val replies:List<DeveloperNote>)
internal data class ReplyPopup(val id:Long,val feedbackId:Long,val content:String,val author:String,val time:String)
internal class FeedbackFailure(val hint:String):Exception()

/** Blocking operations run on IO. Only opaque receipts and short local labels are retained. */
internal object FeedbackClient {
    const val MAX_LOG_BYTES=2*1024*1024
    val categories=linkedMapOf("bug" to "使用问题","suggestion" to "功能建议","question" to "咨询","other" to "其他")
    private val client by lazy { OkHttpClient.Builder().retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).connectTimeout(7,TimeUnit.SECONDS)
        .callTimeout(25,TimeUnit.SECONDS).build() }
    fun valid(text:String):Boolean {
        val clean=text.trim()
        return clean.codePointCount(0,clean.length) in 5..2000 &&
            clean.none { (it<' ' && it!='\n') || it.code==127 }
    }
    fun body(type:String,text:String,attachment:ByteArray?,deviceId:String=""):JSONObject {
        require(type in categories && valid(text))
        val obj=JSONObject().put("source","app").put("platform","android")
            .put("appVersion",BuildConfig.VERSION_NAME).put("category",type).put("content",text.trim())
        if(deviceId.isNotBlank()) obj.put("deviceId",deviceId)
        if(attachment!=null) {
            require(attachment.size in 1..MAX_LOG_BYTES)
            obj.put("log",JSONObject().put("name","Tingchuan-diagnostics.zip").put("contentType","application/zip")
                .put("size",attachment.size).put("base64",Base64.getEncoder().encodeToString(attachment)))
        }
        return obj
    }
    val contactKinds=linkedMapOf("email" to "电子邮箱","phone" to "电话","other" to "其他联系方式")
    fun validContact(kind:String,text:String):Boolean {
        val value=text.trim()
        if(value.codePointCount(0,value.length) !in 3..120 || text.any { it<' ' || it.code==127 })return false
        return when(kind){
            "email" -> value.matches(Regex("""[^\s@]+@[^\s@]+\.[^\s@]{2,}"""))
            "phone" -> value.matches(Regex("""\+?[\d ()-]{6,20}""")) && value.count{it.isDigit()}>=6
            "other" -> true
            else -> false
        }
    }
    class Contact(val kind:String, val text:String) {
        init { require(validContact(kind,text)) }
    }
    fun contactBody(kind:String,text:String,ticket:Receipt):JSONObject {
        require(validContact(kind,text) && ticket.valid())
        return JSONObject().put("source","app").put("platform","android")
            .put("appVersion",BuildConfig.VERSION_NAME).put("kind",kind).put("contact",text.trim())
            .put("feedbackId",ticket.id).put("token",ticket.code)
    }
    // A follow-up owns its own receipt. Never substitute the most recent conversation.
    fun bindContact(ticket:Receipt?, contact:Contact?, send:(Receipt, Contact)->Long):Long? {
        if(contact==null || ticket==null || !ticket.valid())return null
        return send(ticket,contact).also { require(it>0L) }
    }
    fun uploadContact(c:Context,ticket:Receipt,contact:Contact):Long {
        require(history(c).any { it.id==ticket.id && it.code==ticket.code })
        val kind=contact.kind
        val text=contact.text
        val req=Request.Builder().url(TingUpdate.url("contact",BuildConfig.VERSION_NAME))
            .post(contactBody(kind,text,ticket).toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val id=parseContactReceipt(ticket,request(req))
        synchronized(this) {
            if(history(c).any { it.id==ticket.id && it.code==ticket.code })
                prefs(c).edit().putLong("contact."+ticket.id,id).apply()
        }
        return id
    }
    fun parseContactReceipt(ticket:Receipt,response:JSONObject):Long {
        require(ticket.valid() && response.optBoolean("ok"))
        if(response.has("feedbackId") && response.optLong("feedbackId")!=ticket.id)
            throw FeedbackFailure("联系方式回执与反馈编号不符")
        return response.optLong("id").takeIf{it>0L}
            ?: throw FeedbackFailure("未收到联系方式回执，请勿重复提交")
    }
    fun contactReceipt(c:Context,item:Receipt):Long? =
        prefs(c).getLong("contact."+item.id,0L).takeIf { it>0 }
    private fun request(req:Request):JSONObject=client.newCall(req).execute().use { res->
        if(res.code==429)throw FeedbackFailure("请求过于频繁，请 10 分钟后重试")
        if(res.code==404)throw FeedbackFailure("未找到反馈或服务暂未开放")
        if(!res.isSuccessful)throw FeedbackFailure("请求未成功（"+res.code+"），请稍后重试")
        val data=JSONObject(res.peekBody(1048576).string())
        check(data.optBoolean("ok"))
        data
    }
    private fun prefs(c:Context)=c.getSharedPreferences("ting.inbox",Context.MODE_PRIVATE)
    @Synchronized fun history(c:Context):List<Receipt> {
        val list=runCatching{JSONArray(prefs(c).getString("receipts","[]") ?: "[]")}.getOrElse{JSONArray()}
        return (0 until list.length()).mapNotNull{ i->
            val obj=list.optJSONObject(i) ?: return@mapNotNull null
            Receipt(obj.optLong("id"),obj.optString("code"),obj.optString("label"),obj.optLong("parent")).takeIf{it.valid()}
        }
    }
    @Synchronized private fun store(c:Context,receipt:Receipt){
        val items=JSONArray()
        (listOf(receipt)+history(c)).distinctBy{it.id}.forEach{
            items.put(JSONObject().put("id",it.id).put("code",it.code).put("label",it.label).put("parent",it.parent))
        }
        if(!prefs(c).edit().putString("receipts",items.toString()).commit())
            throw FeedbackFailure("反馈已发送，回执保存失败，请勿重复提交")
    }
    @Synchronized fun forget(c:Context){
        val store=prefs(c)
        val edit=store.edit().remove("receipts").remove("lastContactReceipt").remove("seenReplies").remove("lastReplyScan")
        store.all.keys.filter { it.startsWith("contact.") }.forEach { edit.remove(it) }
        edit.apply()
    }
    // The current public API creates a separate receipt for each follow-up.
    // Send only the public reference number, never a private query code or prior text.
    fun followUp(id:Long,text:String):String? {
        if(id<=0L || !valid(text))return null
        return ("补充反馈 #"+id+"\n"+text.trim()).takeIf(::valid)
    }
    fun submit(c:Context,type:String,text:String,attachment:ByteArray?,parent:Long=0):Pair<Receipt?,String>{
        val content=if(parent==0L)text else {
            require(history(c).any{it.id==parent})
            requireNotNull(followUp(parent,text))
        }
        val req=Request.Builder().url(TingUpdate.url("feedback",BuildConfig.VERSION_NAME))
            .post(body(type,content,attachment,TingDevice.id(c)).toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val obj=request(req)
        val item=Receipt(obj.optLong("id"),obj.optString("queryToken"),categories.getValue(type),parent)
        if(!item.valid())return null to "反馈已提交，服务未返回可查询回执，请勿重复发送"
        store(c,item)
        return item to when {
            attachment==null -> "已发送 · 点开下方会话查看回复"
            obj.optLong("logId")>0 -> "已发送 · 诊断日志已上传"
            else -> "反馈已发送，附件未确认，请勿重复发送"
        }
    }
    fun parse(id:Long,obj:JSONObject):Discussion {
        val feedback=obj.getJSONObject("feedback")
        check(feedback.getLong("id")==id)
        val replies=obj.getJSONArray("replies")
        return Discussion(feedback.getString("content"),feedback.optString("status"),
            (0 until replies.length()).map {
                val r=replies.getJSONObject(it)
                DeveloperNote("",r.getString("content"),r.optString("createdAt"),
                    r.optString("author").ifBlank{"开发者"},r.optString("role").ifBlank{"dev"},r.optLong("id",0L))
            }.sortedBy{it.time})
    }
    fun load(receipt:Receipt):Discussion {
        require(receipt.valid())
        val url=TingUpdate.url("feedback/status",BuildConfig.VERSION_NAME).newBuilder()
            .addQueryParameter("id",receipt.id.toString()).addQueryParameter("token",receipt.code).build()
        return parse(receipt.id,request(Request.Builder().url(url).build()))
    }

    fun parseRepliesPopup(raw:String):List<ReplyPopup> {
        val items=JSONObject(raw).optJSONArray("items") ?: return emptyList()
        val out=ArrayList<ReplyPopup>(minOf(items.length(),10))
        for (i in 0 until items.length()) {
            if(out.size>=10) break
            val o=items.optJSONObject(i) ?: continue
            val id=o.optLong("id"); val fid=o.optLong("feedbackId")
            val content=o.optString("content").trim().take(4000)
            if(id<=0L || fid<=0L || content.isBlank()) continue
            out.add(ReplyPopup(id,fid,content,o.optString("author").ifBlank{"开发者"},o.optString("createdAt").take(40)))
        }
        return out
    }
    fun popupReplies(c:Context):List<ReplyPopup> {
        val url=TingUpdate.url("replies/popup",BuildConfig.VERSION_NAME).newBuilder()
            .addQueryParameter("deviceId",TingDevice.id(c)).addQueryParameter("limit","5").build()
        return parseRepliesPopup(request(Request.Builder().url(url).build()).toString())
    }
    private fun seenReplyIds(c:Context):Set<Long> =
        prefs(c).getStringSet("seenReplies",emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
    @Synchronized fun markLocalRepliesSeen(c:Context,ids:List<Long>) {
        if(ids.isEmpty()) return
        val merged=(seenReplyIds(c)+ids).sorted().takeLast(500).toSet()
        prefs(c).edit().putStringSet("seenReplies",merged.map { it.toString() }.toSet()).apply()
    }
    /**
     * Fallback for feedback submitted before deviceId binding or by older app versions:
     * use the locally stored receipt + query token to read the conversation timeline and
     * surface developer replies that have not been shown on this install yet.
     */
    fun localPendingReplies(c:Context,throttleMs:Long=300_000L):List<ReplyPopup> {
        val store=prefs(c)
        val now=System.currentTimeMillis()
        val last=store.getLong("lastReplyScan",0L)
        if(last>0L && now>=last && now-last<throttleMs) return emptyList()
        val receipts=history(c).take(10)
        if(receipts.isEmpty()) return emptyList()
        val seen=seenReplyIds(c)
        val result=mutableListOf<ReplyPopup>()
        var responded=false
        for(ticket in receipts) {
            val discussion=try { load(ticket) }
            catch(e: FeedbackFailure) { continue }
            catch(_: Exception) { if(!responded) return emptyList(); break }
            responded=true
            val newest=discussion.replies.filter { it.role!="user" && it.id>0L && it.id !in seen }.maxByOrNull { it.time } ?: continue
            result.add(ReplyPopup(newest.id,ticket.id,newest.answer,newest.author.ifBlank{"开发者"},newest.time))
        }
        // Do not consume the throttle window when every status request failed offline.
        if(responded) store.edit().putLong("lastReplyScan",now).apply()
        return result.sortedByDescending { it.time }.take(5)
    }
    fun markRepliesSeen(c:Context,ids:List<Long>):Boolean {
        if(ids.isEmpty()) return false
        val arr=JSONArray(); ids.distinct().take(20).forEach(arr::put)
        val body=JSONObject().put("ids",arr).put("platform","android").put("version",BuildConfig.VERSION_NAME)
            .put("deviceId",TingDevice.id(c)).toString()
        val req=Request.Builder().url(TingUpdate.url("replies/seen",BuildConfig.VERSION_NAME))
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        request(req)
        return true
    }
    fun sendFollowup(c:Context,ticket:Receipt,text:String) {
        require(ticket.valid() && valid(text))
        val payload=JSONObject().put("id",ticket.id).put("token",ticket.code)
            .put("content",text.trim()).put("appVersion",BuildConfig.VERSION_NAME).toString()
        val req=Request.Builder().url(TingUpdate.url("feedback/followup",BuildConfig.VERSION_NAME))
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        request(req)
    }
    fun publicNotes():List<DeveloperNote>{
        val items=request(Request.Builder().url(TingUpdate.url("replies",BuildConfig.VERSION_NAME)).build())
            .getJSONArray("items")
        return (0 until minOf(items.length(),50)).map {
            val r=items.getJSONObject(it)
            DeveloperNote(r.getString("question"),r.getString("answer"),r.optString("createdAt"))
        }
    }
}

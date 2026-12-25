// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException

internal class LoginIssue(val reason: String) : Exception()
internal class LoginHttp(val status: Int) : Exception()
internal fun loginPayload(body: String): JSONObject {
    val text = body.trimStart().removePrefix("\uFEFF").trimStart()
    if (text.startsWith('<')) throw LoginIssue("平台返回验证网页，请先在官网完成验证")
    if (!text.startsWith('{')) throw LoginIssue("授权服务未返回有效数据")
    return JSONObject(text)
}
internal fun loginError(stage: String, e: Exception): String = stage + "：" + when(e) {
    is LoginIssue -> e.reason
    is ProfileFailure -> when(e.stage) {
        "verify_required" -> "酷狗要求安全验证，请到扫码的酷狗客户端完成验证后重试"
        "provider_rejected" -> "账号服务暂时拒绝，请稍后重试"
        else -> "账号验证失败，请重试"
    }
    is LoginHttp -> when(e.status) {
        429 -> "操作频繁，请稍后再试"
        403, 401 -> "平台拒绝请求，请前往官方端确认"
        else -> "授权服务异常（HTTP ${e.status}）"
    }
    is java.net.UnknownHostException -> "无法解析服务器地址"
    is javax.net.ssl.SSLException -> "安全连接失败，请核对设备时间和网络"
    is java.io.InterruptedIOException -> "连接超时，请重试"
    is IOException -> "连接中断，请重试"
    is java.security.GeneralSecurityException -> "无法安全保存授权"
    is org.json.JSONException -> "平台返回格式异常"
    else -> "未能完成，请重试"
}
/** 登录流程诊断日志：只记录平台、阶段与脱敏摘要，绝不记录 Cookie、Token、二维码或账号凭据。 */
internal fun loginTrace(provider: String, stage: String, detail: String = "") {
    val clean = detail.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
        .filter { it >= ' ' }.trim().take(180)
    runCatching {
        AppJournal.activity("LOGIN", "${provider.ifBlank { "account" }} | $stage" +
            if (clean.isBlank()) "" else " | $clean")
    }
}

/**
 * 登录网络读取重试：瞬时网络/超时/5xx 失败最多尝试 3 次（0.7s、1.4s 退避），
 * 平台业务拒绝（LoginIssue）与 429/4xx 立即返回；取消异常始终透传。
 */
internal suspend fun <T> retryLoginRead(notifyRetry: () -> Unit = {}, attempts: Int = 3, block: suspend () -> T): T {
    val max = attempts.coerceAtLeast(1)
    var last: Exception? = null
    for (round in 0 until max) {
        try { return block() }
        catch (e: CancellationException) { throw e }
        catch (e: LoginIssue) { throw e }
        catch (e: LoginHttp) {
            if (round >= max - 1 || (e.status != 408 && e.status !in 500..599)) throw e
            last = e; notifyRetry()
        } catch (e: CloudApiException) {
            if (round >= max - 1 || (e.status != 408 && e.status !in 500..599)) throw e
            last = e; notifyRetry()
        } catch (e: IOException) {
            if (round >= max - 1) throw e
            last = e; notifyRetry()
        }
        if (round < max - 1) delay(700L * (round + 1))
    }
    throw last ?: IOException("LOGIN_RETRY")
}

// Pass through a live challenge verbatim. Never synthesize an OAuth request from a home page.
internal fun catalogLink(raw: String, kg: Boolean, challenge: Boolean): Boolean {
    if (raw.length !in 10..4096 || raw.any { it <= ' ' || it == '\\' }) return false
    val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in setOf(-1,443)) return false
    val roots = if (kg) listOf("kugou.com") else listOf("douyin.com", "qishui.com")
    if (roots.none { host == it || host.endsWith(".$it") }) return false
    return !challenge || (uri.rawPath.orEmpty().trim('/').isNotEmpty() || !uri.rawQuery.isNullOrBlank()) &&
        !uri.rawPath.orEmpty().endsWith(".png",true) && !uri.rawPath.orEmpty().endsWith(".jpg",true)
}

/** Only provider-issued HTTPS challenges. Never treat a home page or QR image as an authorization intent. */
internal fun supportsChallenge(url:String,method:Int,kg:Boolean):Boolean {
    if(method==0) return catalogLink(url,kg,true)
    if(!kg || method !in 1..2) return false
    val uri=runCatching { java.net.URI(url) }.getOrNull() ?: return false
    if(uri.scheme!="https" || uri.rawUserInfo!=null || uri.port !in setOf(-1,443) || url.length>4096) return false
    val host=uri.host?.lowercase() ?: return false
    val path=uri.path.orEmpty().lowercase()
    if(method==2) return host=="open.weixin.qq.com" && path=="/connect/oauth2/authorize" && !uri.query.isNullOrBlank()
    return host in setOf("graph.qq.com","openmobile.qq.com","ssl.ptlogin2.qq.com") && path in setOf("/oauth2.0/authorize","/oauth2.0/m_authorize","/jump") && !uri.query.isNullOrBlank()
}

/** Only accept the music site's own web session. Do not mix in social login cookies. */
internal class MusicWebSession(val value:String, val accountId:String? = null)
internal fun musicWebSession(provider:String, header:String):MusicWebSession? {
    if (header.length > 16384 || header.any { it < ' ' }) return null
    val pairs = header.split(';').map { it.trim() }.filter { '=' in it }
    fun field(name:String):String? = pairs.filter { it.substringBefore('=') == name }
        .map { it.substringAfter('=') }.distinct().singleOrNull()
        ?.takeIf { it.isNotBlank() && it != "null" && it.length <= 4096 && it.all { c -> c in '!'..'~' } }
    return when (provider) {
        KG -> {
            val uid = field("userid")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val token = field("token") ?: return null
            MusicWebSession("token=$token; userid=$uid", uid.toString())
        }
        else -> null
    }
}

/** The music platform issues its own web session; only the provider can say whether a cookie set is a valid login. */
internal fun sodaWebSession(header:String):String? {
    if (header.isBlank() || header.length > 16384 || header.any { it < ' ' }) return null
    val merged=LinkedHashMap<String,String>()
    header.split(';').map { it.trim() }.filter { '=' in it }.forEach { pair ->
        val name=pair.substringBefore('=')
        val value=pair.substringAfter('=')
        if (name.isNotBlank() && value.isNotBlank() && value!="null") merged.putIfAbsent(name,value)
    }
    return merged.takeIf { it.isNotEmpty() }?.entries?.joinToString("; ") { "${it.key}=${it.value}" }
}

/** 手动导入的汽水 Cookie：去掉 Cookie: 前缀、合并重复键，并要求至少含一个会话字段。 */
internal fun sodaCookieText(raw:String):String? {
    val text=raw.trim().let { if(it.startsWith("Cookie:",true)) it.substringAfter(':').trim() else it }
    val merged=sodaWebSession(text) ?: return null
    val names=merged.split(';').map { it.trim().substringBefore('=') }.toSet()
    return merged.takeIf { names.any { it in setOf("sessionid","sessionid_ss","sid_tt","sid_guard") } }
}

internal fun authClients(origin:String, destination:String, desktop:Boolean, userAction:Boolean):List<String> {
    if (desktop || !userAction || destination.length > 4096) return emptyList()
    val page=runCatching { java.net.URI(origin) }.getOrNull() ?: return emptyList()
    val target=runCatching { java.net.URI(destination) }.getOrNull() ?: return emptyList()
    if (page.scheme!="https" || page.port !in setOf(-1,443) || page.rawUserInfo!=null || target.rawUserInfo!=null || target.rawQuery.isNullOrBlank()) return emptyList()
    val host=page.host?.lowercase() ?: return emptyList()
    val action=listOf(target.host.orEmpty()) + target.path.orEmpty().split('/')
    if (action.none { it.lowercase() in setOf("authorize","oauth","oauth2","auth","login","sso","sdklogin") }) return emptyList()
    val music=host in setOf("music.163.com","y.qq.com","www.kugou.com","login.kugou.com","passport.kugou.com","m.kugou.com")
    return when(target.scheme) {
        "mqqapi","mqqopensdkapi","mqq" -> if(music || host in setOf("graph.qq.com","openmobile.qq.com","ssl.ptlogin2.qq.com")) listOf("com.tencent.mobileqq") else emptyList()
        "weixin" -> if(music || host=="open.weixin.qq.com") listOf("com.tencent.mm") else emptyList()
        "kugou","kugoumusic" -> if(music && host.endsWith(".kugou.com")) listOf("com.kugou.android") else emptyList()
        else -> emptyList()
    }
}

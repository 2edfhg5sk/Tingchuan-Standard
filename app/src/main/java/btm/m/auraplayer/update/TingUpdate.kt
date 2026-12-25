// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.data.AppEvent
import btm.m.auraplayer.data.AppJournal
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class TingRelease(val version:String,val build:Long,val name:String,val size:Long,val sha:String,val changes:String,val channel:String)

internal object TingUpdate {
    private const val endpoint="https://app-update-server.app.workbuddy.host"
    private const val publicCode=btm.m.auraplayer.BuildConfig.TING_UPDATE_CODE
    private const val maxBytes=250L*1024*1024
    private val client by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(6,TimeUnit.SECONDS).readTimeout(18,TimeUnit.SECONDS).callTimeout(150,TimeUnit.SECONDS).build() }
    private val lock=Mutex()
    private val wear get()=BuildConfig.FLAVOR=="wear"
    private val independent get()=BuildConfig.APPLICATION_ID=="app.tingchuan.player"
    val channel get()=BuildConfig.UPDATE_CHANNEL.ifBlank { when { wear -> "wear"; independent -> "standalone"; else -> "stable" } }
    internal fun channels(edition:String)=when(edition) {
        "standalone" -> listOf("standalone","stable")
        "parallel" -> listOf("standalone")
        else -> listOf(edition)
    }
    private const val AUTO_DAILY_LIMIT = 2
    private const val AUTO_MIN_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private fun prefs(c:Context)=c.getSharedPreferences("ting.update."+channel,Context.MODE_PRIVATE)
    fun auto(c:Context)=prefs(c).getBoolean("auto",publicCode.isNotBlank())
    fun enable(c:Context,value:Boolean){prefs(c).edit().putBoolean("auto",value).apply()}
    internal fun dayKey(now:Long=System.currentTimeMillis()):String {
        val fmt=SimpleDateFormat("yyyy-MM-dd",Locale.US)
        fmt.timeZone=TimeZone.getDefault()
        return fmt.format(Date(now))
    }
    internal fun autoDue(storedDay:String,count:Int,lastAuto:Long,now:Long):Boolean {
        if(storedDay==dayKey(now) && count>=AUTO_DAILY_LIMIT) return false
        if(lastAuto>0L && now>=lastAuto && now-lastAuto<AUTO_MIN_INTERVAL_MS) return false
        return true
    }
    fun due(c:Context,now:Long=System.currentTimeMillis()):Boolean {
        val p=prefs(c)
        return autoDue(p.getString("autoDay","").orEmpty(),p.getInt("autoCount",0),p.getLong("autoLast",0L),now)
    }
    @Synchronized
    private fun claimAuto(c:Context,now:Long=System.currentTimeMillis()):Boolean {
        val p=prefs(c)
        val today=dayKey(now)
        val storedDay=p.getString("autoDay","").orEmpty()
        val count=if(storedDay==today) p.getInt("autoCount",0) else 0
        if(!autoDue(storedDay,count,p.getLong("autoLast",0L),now)) return false
        p.edit().putString("autoDay",today).putInt("autoCount",count+1).putLong("autoLast",now).apply()
        return true
    }
    internal fun url(path:String,version:String,source:String=channel)=endpoint.toHttpUrl().newBuilder().addPathSegments("api/"+path)
        .addQueryParameter("platform","android").addQueryParameter("channel",source)
        .addQueryParameter("version",version).addQueryParameter("sharecode",publicCode).build()
    fun newer(candidate:String,code:Long,current:String,installed:Long):Boolean {
        fun parts(v:String)=v.split('.').mapNotNull{it.toIntOrNull()}
        val a=parts(candidate);val b=parts(current)
        if (!candidate.matches(Regex("""\d{1,6}\.\d{1,6}\.\d{1,6}""")) || b.size!=3) return false
        if(code!=0L && code<=installed) return false
        for(i in 0..2) if(a[i]!=b[i]) return a[i]>b[i]
        return code>installed
    }
    fun accepts(name:String,watch:Boolean):Boolean {
        val n=name.lowercase()
        return n.startsWith("tingchuan-") && n.endsWith(".apk") &&
            n.matches(Regex("""[a-z0-9._-]+""")) &&
            (if(watch) "-wear" in n && "-standard" !in n else "-standard" in n && "-wear" !in n)
    }
    internal fun matches(name:String,edition:String,source:String):Boolean {
        if(source !in channels(edition)) return false
        val n=name.lowercase()
        if(!n.matches(Regex("""tingchuan-[a-z0-9._-]+\.apk""")) || ".." in n)return false
        // Parallel installs have a distinct application ID and certificate.
        if (edition == "parallel") return n.endsWith("-parallel.apk") &&
            listOf("-wear", "-standard", "-standalone").none { it in n }
        if ("-parallel" in n) return false
        val standalone="-standalone" in n
        return when(edition) {
            "wear" -> !standalone && accepts(n,true)
            "stable" -> !standalone && accepts(n,false)
            "standalone" -> (standalone && "-wear" !in n && "-standard" !in n) ||
                (source=="standalone" && !standalone && accepts(n,false))
            else -> false
        }
    }
    internal fun installerHash(value: Any?): String {
        require(value is String && value.matches(Regex("[a-fA-F0-9]{64}")))
        return value.lowercase()
    }
    internal fun verifyHash(f: File, expected: String) {
        val digest=MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf=ByteArray(65536)
            while(true){ val n=input.read(buf); if(n<0) break; digest.update(buf,0,n) }
        }
        check(digest.digest().joinToString(""){"%02x".format(it)} == installerHash(expected))
    }
    private fun fetch(source:String):TingRelease? {
        val req=Request.Builder().url(url("check-update",BuildConfig.VERSION_NAME,source)).build()
        val json=client.newCall(req).execute().use {
            check(it.isSuccessful)
            JSONObject(it.peekBody(65536).string())
        }
        check(json.getString("platform")=="android" && json.has("hasUpdate"))
        val info=json.optJSONObject("latest") ?: return null
        if(!info.optBoolean("hasInstaller"))return null
        check(info.getString("channel")==source && info.getString("platform")=="android")
        val name=info.getString("fileName")
        if(!matches(name,channel,source))return null
        val version=info.getString("version")
        val build=info.optLong("buildNumber")
        if(!newer(version,build,BuildConfig.VERSION_NAME,BuildConfig.VERSION_CODE.toLong()))return null
        return TingRelease(version,build,name,info.optLong("size"),installerHash(info.opt("sha256")),
            info.optString("changelog").take(1500),source)
    }
    private suspend fun runCheck(c:Context):TingRelease? {
        var result:TingRelease?=null
        for(source in channels(channel)) {
            currentCoroutineContext().ensureActive()
            result=fetch(source)
            if(result!=null)break
        }
        AppJournal.record(AppEvent.UPDATE_CHECK)
        prefs(c).edit().putLong("last",System.currentTimeMillis()).apply()
        return result
    }
    suspend fun checkNow(c:Context):TingRelease?=withContext(Dispatchers.IO) {
        runCheck(c)
    }
    /** Automatic startup check, capped per local day and spaced by a minimum interval. */
    suspend fun checkAuto(c:Context):TingRelease?=withContext(Dispatchers.IO) {
        if(!claimAuto(c)) return@withContext null
        runCheck(c)
    }
    private fun file(c:Context)=File(c.cacheDir,"ting-release/"+channel+".apk")
    private fun verify(c:Context,r:TingRelease,f:File) {
        check(matches(r.name,channel,r.channel))
        check(f.length() in 1..maxBytes && (r.size==0L || r.size==f.length()))
        verifyHash(f,r.sha)
        val flags=PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA
        val pm=c.packageManager
        val candidate=checkNotNull(pm.getPackageArchiveInfo(f.absolutePath,flags))
        val installed=pm.getPackageInfo(c.packageName,flags)
        check(candidate.packageName==installed.packageName && candidate.versionName==r.version)
        check(candidate.longVersionCode>installed.longVersionCode && (r.build==0L || candidate.longVersionCode==r.build))
        check(candidate.applicationInfo?.metaData?.getString("tingchuan.edition")==BuildConfig.FLAVOR)
        val certs=checkNotNull(candidate.signingInfo).apkContentsSigners.toSet()
        check(certs.isNotEmpty() && certs==checkNotNull(installed.signingInfo).apkContentsSigners.toSet())
    }
    suspend fun download(c:Context,r:TingRelease,progress:(Int)->Unit):File=withContext(Dispatchers.IO) {
        lock.withLock {
            val f=file(c)
            if(f.exists() && runCatching{verify(c,r,f)}.isSuccess)return@withLock f
            check(r.size in 0..maxBytes && matches(r.name,channel,r.channel))
            val address=url("download",r.version,r.channel)
            val link=client.newCall(Request.Builder().url(address).build()).execute().use {
                check(it.code==302)
                checkNotNull(address.resolve(checkNotNull(it.header("Location"))))
            }
            check(link.isHttps && link.host==address.host && link.port==address.port && link.username.isEmpty() &&
                link.password.isEmpty() && link.pathSegments==listOf("dl",r.name))
            f.parentFile?.mkdirs()
            try {
                client.newCall(Request.Builder().url(link).build()).execute().use { response->
                    check(response.isSuccessful)
                    val body=checkNotNull(response.body)
                    val size=r.size.takeIf{it>0} ?: body.contentLength()
                    check(size<=maxBytes)
                    val input=body.byteStream()
                    f.outputStream().use { output->
                        var total=0L
                        var last=-1
                        val buffer=ByteArray(65536)
                        while(true) {
                            ensureActive()
                            val n=input.read(buffer)
                            if(n<0)break
                            total+=n
                            check(total<=maxBytes && (size<=0 || total<=size))
                            output.write(buffer,0,n)
                            val pct=if(size>0)(total*100/size).toInt() else 0
                            if(last!=pct){last=pct;progress(pct)}
                        }
                    }
                }
                verify(c,r,f)
                AppJournal.record(AppEvent.UPDATE_READY)
                f
            } catch(e:Exception) {
                if(f.isFile) f.outputStream().close()
                throw e
            }
        }
    }
    suspend fun install(c:Context,r:TingRelease) {
        lock.withLock {
            val f=file(c)
            withContext(Dispatchers.IO){verify(c,r,f)}
            val uri=FileProvider.getUriForFile(c,c.packageName+".preset-files",f)
            c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
}

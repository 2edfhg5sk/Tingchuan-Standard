// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import javax.net.ssl.SSLPeerUnverifiedException

/** Process-local. No credentials, request strings or media locations are persisted. */
internal class SourceHealth(private val now: () -> Long) {
    enum class Problem(val label:String, val ttl:Long) {
        KEY("请检查音源配置", Long.MAX_VALUE),
        LIMIT("请求过于频繁", 60_000),
        FORBIDDEN("音源接口拒绝请求（HTTP 403）", 30_000),
        MAINTENANCE("接口维护", 900_000),
        TIMEOUT("连接超时", 30_000),
        CERTIFICATE("音频域名证书校验失败", 600_000),
        INVALID("音频未通过校验", 30_000)
    }
    data class Route(val source:String, val platform:String, val tier:String)
    data class Report(val problem:Problem?, val at:Long, val mediaHost:String?=null)
    private fun <K,V> bounded()=object:LinkedHashMap<K,V>(32,0.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<K,V>?) = size>256
    }
    data class Evidence(
        val address:Boolean=false, val readable:Boolean=false, val playing:Boolean=false,
        val decoded:String?=null, val download:Boolean=false, val at:Long=0L
    ) {
        fun detail()=listOfNotNull(if(address)"已取址" else null, if(readable)"音频可读" else null,
            if(playing)"已起播" else null, decoded?.let { "解码 $it" },
            if(download)"完整下载" else null).joinToString(" · ")
    }
    private val observations=bounded<Route,Evidence>()
    private val issued=bounded<Pair<String,String>,Route>()
    private val operations=bounded<Pair<String,String>,String>()
    private val rejected=bounded<String,Pair<Long,Long>>()
    // A short clip may be returned again under a new URL. Quarantine just this recording
    // on its exact source, platform and requested tier for the current repair window.
    private val recordingByAddress=bounded<String,Pair<Route,String>>()
    private val brokenSamples=bounded<Pair<Route,String>,Long>()
    private val routes=bounded<Route,Report>()
    private val hosts=bounded<String,Long>()
    private val served=bounded<String,MutableSet<Route>>()
    private val recordings=bounded<Pair<String,String>,Pair<Song,Long>>()
    // A wrong edition belongs to this particular mapping. It may be the right recording
    // for a different library entry, and other plugins on this platform can still work.
    private val mismatches=bounded<Triple<String,String,String>,Long>()
    data class Download(val source:String,val track:Song,val order:List<String>,val at:Long)
    private val downloads=bounded<Pair<String,String>,Download>()
    @Synchronized fun clear(){
        routes.clear();hosts.clear();served.clear();recordings.clear()
        observations.clear();issued.clear();operations.clear();rejected.clear()
        mismatches.clear();downloads.clear();recordingByAddress.clear();brokenSamples.clear()
    }
    @Synchronized fun forget(source:String) {
        routes.keys.removeAll { it.source==source }
        observations.keys.removeAll { it.source==source }
        issued.keys.removeAll { it.first==source }
        operations.keys.removeAll { it.first==source }
        served.values.forEach { set -> set.removeAll { it.source==source } }
        recordings.keys.removeAll { it.first==source }
        recordingByAddress.entries.removeAll { it.value.first.source==source }
        brokenSamples.keys.removeAll { it.first.source==source }
        mismatches.keys.removeAll { it.first==source }
        downloads.values.removeAll { it.source==source }
    }
    @Synchronized fun link(key:Route, host:String) {
        val set=served.getOrPut(host.lowercase()){linkedSetOf()}
        set.add(key)
        if(set.size>32)set.remove(set.first())
    }
    @Synchronized fun operation(source:String,digest:String?)=digest?.let { operations[source to it] }
    @Synchronized fun address(route:Route,digest:String,op:String="",recordingKey:String="") {
        if(recordingKey.isNotBlank())recordingByAddress[digest]=route to recordingKey
        issued[route.source to digest]=route
        if(op.isNotEmpty())operations[route.source to digest]=op else operations.remove(route.source to digest)
        observe(route){ copy(address=true) }
    }
    @Synchronized fun issuedRoute(source:String,digest:String?)=digest?.let { issued[source to it] }
    @Synchronized fun reject(digest:String?, wrongVersion:Boolean=false, invalidSample:Boolean=false) {
        if(digest.isNullOrBlank())return
        val at=now()
        if(wrongVersion || invalidSample)recordingByAddress[digest]?.let { brokenSamples[it]=at }
        val ttl=if(wrongVersion)86_400_000L else 60_000L
        val old=rejected[digest]
        if(old==null || at-old.first !in 0L until old.second || old.second-(at-old.first)<ttl)rejected[digest]=at to ttl
    }
    @Synchronized fun recentlyInvalid(route:Route,recordingKey:String):Boolean {
        val at=brokenSamples[route to recordingKey] ?:return false
        return now()-at in 0L until 60_000L
    }
    @Synchronized fun invalid(digest:String):Boolean {
        val (at,ttl)=rejected[digest] ?:return false
        return now()-at in 0L until ttl
    }
    private fun observe(route:Route,change:Evidence.()->Evidence) {
        observations[route]=(observations[route] ?: Evidence()).change().copy(at=now())
    }
    @Synchronized fun readable(route:Route) {
        // A successful explicit recheck reopens only this endpoint. Do not change
        // the certificate quarantine or claim that playback has started.
        if(routes[route]?.problem!=null)routes.remove(route)
        observe(route){copy(readable=true)}
    }
    @Synchronized fun decoded(route:Route, actual:String) {
        observe(route){copy(readable=true,decoded=actual)}
    }
    @Synchronized fun downloaded(route:Route) {
        observe(route){copy(download=true)}
    }
    @Synchronized fun success(source:String, platform:String, tier:String="") {
        val key=Route(source,platform,tier)
        routes[key]=Report(null,now())
        observe(key){copy(playing=true,readable=true)}
    }
    @Synchronized fun details(source:String,platform:String):List<String> {
        val keys=(observations.keys+routes.keys).filter { it.source==source && it.platform==platform }
        return keys.mapNotNull { k ->
            val evidence=observations[k]?.detail().orEmpty()
            val issue=current(k)?.problem?.label
            val text=listOfNotNull(evidence.takeIf { it.isNotEmpty() },issue).joinToString(" · ")
            if(text.isBlank())null else k.tier.ifBlank { "未知档" }+"  "+text
        }
    }
    @Synchronized fun healthyOrder(source:String,platform:String):Int {
        val active=routes.keys.filter { it.source==source && it.platform==platform }.mapNotNull {current(it)}
        return when(active.maxByOrNull {it.at}?.problem) {
            null -> if(active.isEmpty())1 else 0
            Problem.KEY,Problem.LIMIT,Problem.MAINTENANCE -> 3
            else -> 2
        }
    }
    @Synchronized fun rejectEdition(source:String, original:Song, recording:Song) {
        mismatches[Triple(source,original.key,recording.key)]=now()
        if(recordings[source to original.key]?.first?.key==recording.key)recordings.remove(source to original.key)
        downloads.entries.removeAll { it.key.first==original.key && it.value.source==source && it.value.track.key==recording.key }
    }
    @Synchronized fun rejectedEditions()=mismatches.values.count { now()-it in 0L until 86_400_000L }
    @Synchronized fun restoreEditions(){ mismatches.clear() }
    @Synchronized fun accepted(source:String, original:Song, recording:Song):Boolean {
        val at=mismatches[Triple(source,original.key,recording.key)] ?:return true
        return now()-at !in 0L until 86_400_000L
    }
    @Synchronized fun saved(original:Song, quality:String, source:String, track:Song, order:List<String>) {
        if(source !in order || !original.cloud || !track.cloud || !accepted(source,original,track))return
        if(track.key!=original.key && !Recording.same(original,track))return
        downloads[original.key to quality]=Download(source,track,order.toList(),now())
    }
    @Synchronized fun lastDownload(original:Song,quality:String,order:List<String>):Download? {
        val hit=downloads[original.key to quality] ?:return null
        return hit.takeIf { now()-it.at in 0L until 1_800_000L && it.order==order &&
            accepted(it.source,original,it.track) && (it.track.key==original.key || Recording.same(original,it.track)) }
    }
    @Synchronized fun opened(source:String, original:Song, recording:Song) {
        if(recording.key!=original.key && original.cloud && recording.cloud && accepted(source,original,recording) && Recording.same(original,recording))
            recordings[source to original.key]=recording to now()
    }
    @Synchronized fun last(source:String, song:Song):Song? {
        val (recording,time)=recordings[source to song.key] ?: return null
        return recording.takeIf { now()-time in 0L..1_800_000L && Recording.same(song,it) }
    }
    @Synchronized fun fail(key:Route, problem:Problem) {
        val scope=when(problem) {
            Problem.KEY -> key.copy(platform="",tier="")
            else -> key
        }
        routes[scope]=Report(problem,now())
    }
    @Synchronized fun rejectHost(host:String) {
        val key=host.lowercase()
        hosts[key]=now()
        served[key]?.forEach { routes[it]=Report(Problem.CERTIFICATE,now(),key) }
    }
    @Synchronized fun hostBlocked(host:String?):Boolean {
        val at=hosts[host?.lowercase() ?: return false] ?: return false
        return now()-at in 0L until Problem.CERTIFICATE.ttl
    }
    private fun current(key:Route):Report? {
        val report=routes[key] ?: return null
        return report.takeIf { now()-it.at in 0L until (it.problem?.ttl ?: 1_800_000L) }
    }
    @Synchronized fun blocked(key:Route):Problem? {
        val problem=current(Route(key.source,"",""))?.problem ?: current(key)?.problem
        // A different signed address on a healthy host may still work on the same tier.
        return problem?.takeUnless { it==Problem.CERTIFICATE || it==Problem.INVALID }
    }
    @Synchronized fun summary(source:String,platform:String):String {
        current(Route(source,"",""))?.problem?.let {return it.label}
        val results=routes.keys.filter { it.source==source && it.platform==platform }
            .mapNotNull { k -> current(k)?.let { k to it } }
        val last=results.maxByOrNull { it.second.at } ?:run {
            val recent=observations.filterKeys { it.source==source && it.platform==platform }.maxByOrNull { it.value.at }
            return recent?.let { it.key.tier+" · "+it.value.detail() } ?: "仅声明，待验证"
        }
        val bad=results.filter { it.second.problem!=null }.maxByOrNull { it.second.at }
        val good=results.filter { it.second.problem==null }.maxByOrNull { it.second.at }
        return listOfNotNull(bad?.let {
            listOf(it.first.tier,it.second.problem!!.label).filter(String::isNotBlank).joinToString(" ")
        },good?.let { if(it.first.tier.isBlank()) "已起播" else "已起播 · "+it.first.tier })
            .joinToString(" / ").ifBlank { last.second.problem?.label ?: "待验证" }
    }
    companion object {
        val live=SourceHealth { android.os.SystemClock.elapsedRealtime() }
        fun resolutionError(status:Int?, reason:String):String = when(status) {
            403,429 -> "HTTP $status · $reason"
            else -> reason
        }
        fun classify(message:String):Problem?=when {
            message.startsWith("HTTP 403 · ") -> Problem.FORBIDDEN
            listOf("授权校验失败","密钥无效","密钥错误","余额不足","配额耗尽").any(message::contains) -> Problem.KEY
            listOf("HTTP 429","已限流").any(message::contains) -> Problem.LIMIT
            "接口维护中" in message -> Problem.MAINTENANCE
            message=="单个音源响应超时" || message=="音源响应超时" || message=="音源解析超时" -> Problem.TIMEOUT
            else -> null
        }
        fun certificateHost(error:Throwable, fallback:String?):String? {
            val cause=generateSequence(error){it.cause}.take(10).filterIsInstance<SSLPeerUnverifiedException>().firstOrNull() ?:return null
            return Regex("Hostname ([a-zA-Z0-9.-]+) not verified").find(cause.message.orEmpty())?.groupValues?.get(1) ?:fallback
        }
    }
}

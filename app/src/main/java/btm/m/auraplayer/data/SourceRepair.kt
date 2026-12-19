package btm.m.auraplayer.data

/** Additional LX metadata is restricted to a validated broker call. */
internal object SourceRepair {
    private val version=Regex("""[0-9]{1,4}(?:\.[0-9]{1,4}){1,3}""")
    private val tag=Regex("""(?:[a-f0-9]{2}){1,256}""")
    val fields=listOf("ver","source-ver","tag","x-client-software")
    fun metadata(kind:String, input:Map<String,String>):Map<String,String> = buildMap {
        if(kind!="洛雪")return@buildMap
        if(input["x-client-software"]=="lx")put("x-client-software","lx")
        val client=input["ver"].orEmpty()
        val script=input["source-ver"].orEmpty()
        if(version.matches(client) && version.matches(script)){
            put("ver",client)
            put("source-ver",script)
            input["tag"]?.takeIf { tag.matches(it) }?.let { put("tag",it) }
        }
    }
    const val DNS="音频域名解析失败，请检查网络或更新音源"
    fun message(reason:String):String?=when(reason){
        "source_http_auth" -> "音源使用明文 HTTP，授权请求头未发送。请使用作者的 HTTPS 授权版本"
        "source_http" -> "此音源使用明文 HTTP。请优先使用 HTTPS，或在音源详情确认风险后开启「允许 HTTP 接口」"
        "source_http_method" -> "明文 HTTP 接口仅允许无授权的 GET 请求"
        "requires_header" -> "脚本使用了不支持的请求头，已拦截。请更新音源"
        "source_config" -> "音源要求专属授权请求头，当前未发送。请使用已适配的授权音源"
        else -> null
    }
    // These exact script builds use one fixed origin across their advertised tiers.
    // A replacement file gets a new digest and is evaluated independently.
    private const val staticAudio="4a81129240ecae3ebf6b42f28c73e2d37bbcb6fccac9a73a401d90cdd36bee5f"
    private const val cardHttp="cc5150108b833a2e1d92a0d43cca7667e571055043c51bcfca1348cca610c681"
    private val legacyHttp=setOf("4f677c4c655ffe353116db8921fd8b14aa06bb6c94787f317863ec33a637e2c4",
        "dfbba18d9e949a9fcfc74e4ca8a8be64ae7105524110314ed29159372307ce3f")
    fun supportsHttp(source:FusionScript.Source) =
        !source.wanTemplate && !source.needsKey && source.key!=cardHttp &&
            (source.adapterKind=="洛雪" || source.adapterKind=="MusicFree")

    // Recheck at the native boundary. A script can manipulate its own JS queue.
    private val publicHeaders=setOf("user-agent","accept","accept-language")
    private val publicParams=setOf("id","mid","songid","songmid","hash","source","platform","quality",
        "level","br","bitrate","type","format","page","limit","name","title","artist","keyword","search","q","t","time","timestamp","v")
    fun httpAllowed(source:FusionScript.Source,url:okhttp3.HttpUrl,method:String,
                    headers:Map<String,String>,body:String):Boolean {
        if(!source.httpConsent || !source.ready || !supportsHttp(source) || method!="GET" || body.isNotEmpty())return false
        if(url.scheme!="http" || url.port!=80 || !FusionScript.validHost(url.host) ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment!=null)return false
        if(url.queryParameterNames.any { it.lowercase() !in publicParams })return false
        val accepted=metadata(source.adapterKind,headers)
        return headers.all { (k,v) -> (k in publicHeaders || accepted[k]==v) &&
            v.length in 1..1024 && v.all { it.code in 32..126 } }
    }
    fun advisory(key:String,consent:Boolean=false):String?=when(key){
        staticAudio -> "该版本的酷我、QQ 和网易云共用一个音频域名，建议用当前歌曲验证"
        cardHttp -> "此版本使用 HTTP 并要求授权，需作者提供兼容的 HTTPS 版本"
        in legacyHttp -> if(consent) "HTTP 接口已开启，歌曲信息可能被查看或篡改" else message("source_http")
        else -> null
    }
    fun fixedFailure(key:String,reason:String)=when(key){
        staticAudio -> reason==DNS
        cardHttp -> reason==message("source_http_auth")
        in legacyHttp -> reason==message("source_http")
        else -> false
    }
    fun alternatives(rows:List<FusionScript.Source>,failed:String,done:Set<String>)=
        rows.asSequence().filter { it.ready && it.key!=failed && it.key !in done }
            .distinctBy { it.key }.take(3).toList()
}

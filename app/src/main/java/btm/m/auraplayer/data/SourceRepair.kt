package btm.m.auraplayer.data

/** Additional LX metadata is restricted to a validated broker call. */
internal object SourceRepair {
    private val version=Regex("""[0-9]{1,4}(?:\.[0-9]{1,4}){1,3}""")
    private val tag=Regex("""(?:[a-f0-9]{2}){1,256}""")
    private val headerName=Regex("""[a-z0-9!#$%&'*+.^_|~-]+""")
    private val methods=setOf("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS","PROPFIND","REPORT","MKCOL")
    private val transportHeaders=setOf("host","content-length","connection","transfer-encoding",
        "accept-encoding","upgrade","proxy-connection","te","trailer","keep-alive")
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
        "source_http_auth" -> "该地址无法通过明文 HTTP 发送授权请求头，请使用 HTTPS 接口"
        "source_http" -> "当前接口需要 HTTPS 地址"
        "source_http_method" -> "明文 HTTP 请求方法或请求体超出限制"
        "requires_header" -> "脚本请求头不符合当前接口要求"
        "source_config" -> "音源缺少所需的授权配置"
        "request_policy" -> "脚本要求不支持的请求方法或非法请求头，已拦截"
        else -> null
    }
    // These exact script builds use one fixed origin across their advertised tiers.
    // A replacement file gets a new digest and is evaluated independently.
    private const val staticAudio="4a81129240ecae3ebf6b42f28c73e2d37bbcb6fccac9a73a401d90cdd36bee5f"
    private const val cardHttp="cc5150108b833a2e1d92a0d43cca7667e571055043c51bcfca1348cca610c681"
    private val legacyHttp=setOf("4f677c4c655ffe353116db8921fd8b14aa06bb6c94787f317863ec33a637e2c4",
        "dfbba18d9e949a9fcfc74e4ca8a8be64ae7105524110314ed29159372307ce3f")
    // Keep the key-bound template on its authenticated HTTPS endpoint.
    // Other scripts use their declared requests after import confirmation.
    fun supportsHttp(source:FusionScript.Source) =
        !source.wanTemplate && !source.needsKey && source.adapterKind in setOf("洛雪","MusicFree","洛雪候选")
    fun supportsHeaders(source:FusionScript.Source) =
        !source.wanTemplate && !source.needsKey && source.adapterKind in setOf("洛雪","MusicFree","洛雪候选")
    val publicHeaders=setOf("range","if-range","user-agent","accept","accept-language","content-type","referer","origin",
        "x-requested-with","x-client","x-token","x-license")
    fun publicHeader(name:String)=name.lowercase() in publicHeaders
    fun isTransportHeader(name:String)=name.lowercase() in transportHeaders
    fun validHeaderName(name:String)=headerName.matches(name.lowercase())
    fun validHeaderValue(value:String)=value.all { it.code in 32..126 || it == '\t' }
    fun methodAllowed(method:String)=method.uppercase() in methods
    fun httpAllowed(source:FusionScript.Source,url:okhttp3.HttpUrl,method:String,
                    headers:Map<String,String>,body:String):Boolean {
        if(!source.httpConsent || !source.ready || !supportsHttp(source))return false
        val verb=method.trim().uppercase()
        if(!methodAllowed(verb) || body.toByteArray(Charsets.UTF_8).size>65536)return false
        if((verb=="GET" || verb=="HEAD") && body.isNotEmpty())return false
        if(url.scheme!="http" || url.port !in 1..65535 || url.host.isBlank() ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment!=null)return false
        val normalized=headers.entries.associate { it.key.lowercase() to it.value }
        val accepted=metadata(source.adapterKind,normalized)
        return normalized.all { (k,v) ->
            if(!validHeaderName(k) || transportHeaders.contains(k))return@all false
            val allowed=if(source.headerConsent && supportsHeaders(source))true else (k in publicHeaders || accepted[k]==v)
            allowed && validHeaderValue(v)
        }
    }
    fun advisory(key:String,consent:Boolean=false):String?=when(key){
        staticAudio -> "该版本的酷我、QQ 和网易云共用一个音频域名，建议用当前歌曲验证"
        cardHttp -> "此版本使用 HTTP 并要求授权"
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

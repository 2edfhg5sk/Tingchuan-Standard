// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import java.io.*
import java.util.zip.ZipInputStream
import org.json.*
import btm.m.auraplayer.playback.*

internal object WorkshopBundle {
    const val MAX=8*1024*1024
    fun read(input:InputStream,limit:Int=MAX):ByteArray {
        val out=ByteArrayOutputStream()
        val buffer=ByteArray(16384)
        while(true){
            val n=input.read(buffer)
            if(n<0)break
            require(out.size()+n<=limit){"插件或资源超过大小限制"}
            out.write(buffer,0,n)
        }
        return out.toByteArray()
    }
    private val allowed=Regex("""plugin[.]json|widget/background[.]png|textures/(player|mini|rear|pause|play|next|previous|settings)[.]png|panel/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+[.](?:html|css|js|png|jpg|webp|woff2)""")
    fun unpack(bytes:ByteArray,checkImage:(ByteArray,Boolean)->Long):Pair<String,Set<String>>{
        require(bytes.size<=MAX)
        val paths=mutableSetOf<String>()
        var json:String?=null
        var budget=2*MAX
        var pixels=12000000L
        if(bytes.size>=2 && bytes[0]==80.toByte() && bytes[1]==75.toByte()){
            ZipInputStream(bytes.inputStream()).use { zip->
                var count=0
                while(true){
                    val e=zip.nextEntry?:break
                    val path=e.name
                    require(++count<=96 && path.length<=160)
                    if(e.isDirectory){
                        require(path.matches(Regex("([a-zA-Z0-9_-]+/)+")) && zip.read()==-1)
                        continue
                    }
                    require(allowed.matches(path) && paths.add(path)){"资源路径不支持或重复"}
                    val data=read(zip,minOf(budget,if(path=="plugin.json") WORKSHOP_MAX_MANIFEST_BYTES else MAX/2))
                    budget-=data.size
                    if(path=="plugin.json")json=data.decodeToString(throwOnInvalidSequence=true)
                    if(path.substringAfterLast('.') in listOf("png","jpg","webp")){
                        pixels-=checkImage(data,path.startsWith("widget/"))
                        require(pixels>=0)
                    }
                }
            }
        }else json=bytes.decodeToString(throwOnInvalidSequence=true)
        val raw=requireNotNull(json){"缺少 plugin.json"}.removePrefix("\uFEFF")
        paths.remove("plugin.json")
        val root=JSONObject(raw)
        val mod=root.optJSONObject("payload")?.has("modVersion")==true
        if(mod || paths.any{!it.startsWith("widget/")}){
            require(root.getString("category")=="THEME" && mod)
            require("panel/index.html" in paths || paths.any{it.startsWith("textures/")}){"缺少面板或材质"}
        }
        require("widget/background.png" !in paths || root.getString("category")=="WIDGET")
        return raw to paths
    }
    fun validateWidget(w:JSONObject){
        for(key in listOf("background","foreground","accent"))if(w.has(key))require(w.getString(key).matches(Regex("#[0-9a-fA-F]{6}")))
        for(key in listOf("showArtwork","showProgress"))if(w.has(key))require(w.get(key) is Boolean)
        require(w.optString("subtitle","ARTIST") in listOf("ARTIST","UP_NEXT","QUALITY"))
        if(w.has("actions")){
            val a=w.getJSONArray("actions")
            require(a.length() in 1..3)
            val keys=List(a.length()){a.getString(it)}
            require(keys.distinct()==keys && keys.all{it in listOf("PREVIOUS","PLAY_PAUSE","NEXT","FAVORITE")})
        }
    }
    private fun number(o:JSONObject,k:String,range:IntRange):Int {
        val n=o.get(k)
        require(n is Int && n in range)
        return n
    }
    fun validateTheme(p:JSONObject){
        if(p.has("modVersion")) number(p,"modVersion",1..1)
        if(!p.has("scenes"))return
        val rules=p.getJSONArray("scenes")
        require(rules.length() in 1..16)
        repeat(rules.length()){i->
            val r=rules.getJSONObject(i)
            val w=if(r.has("when"))r.getJSONObject("when") else JSONObject()
            for(k in w.keys())when(k){
                "source"->require(w.getString(k) in listOf("LOCAL","CLOUD","WORKSHOP"))
                "artist"->require(w.getString(k).length in 1..80)
                "minSeconds"->number(w,k,1..86400)
                "landscape","dark"->require(w.get(k) is Boolean)
                else->error("不支持的场景条件 $k")
            }
            val a=if(r.has("appearance"))r.getJSONObject("appearance") else JSONObject()
            for(k in a.keys())when(k){
                "playerTheme"->PlayerTheme.valueOf(a.getString(k))
                "playerColorTheme"->PlayerColorTheme.valueOf(a.getString(k))
                "coverTheme"->CoverTheme.valueOf(a.getString(k))
                "coverAnimation"->CoverAnimation.valueOf(a.getString(k))
                "glowProgressStyle"->GlowProgressStyle.valueOf(a.getString(k))
                "materialBackground"->MaterialPlayerBackground.valueOf(a.getString(k))
                "showVolume","showAudioInfo","immersiveLyrics"->require(a.get(k) is Boolean)
                else->error("不支持的场景外观 $k")
            }
            val actions=if(r.has("shortcuts"))r.getJSONArray("shortcuts") else JSONArray()
            require(actions.length()<=4 && a.length()+actions.length()>0)
            repeat(actions.length()){j->
                val item=actions.getJSONObject(j)
                when(val k=item.keys().asSequence().single()){
                    "seekSeconds"->require(number(item,k,-120..120)!=0)
                    "speedPercent"->number(item,k,50..200)
                    "sleepMinutes"->number(item,k,1..120)
                    else->error("不支持的快捷操作 $k")
                }
            }
        }
    }
    fun match(rules:JSONArray?,source:String,artist:String,ms:Long,landscape:Boolean,dark:Boolean):JSONObject?{
        if(rules==null)return null
        for(i in 0 until rules.length()){
            val r=rules.getJSONObject(i)
            val w=r.optJSONObject("when")?:return r
            if(w.optString("source",source)==source && artist.contains(w.optString("artist"),true) &&
                (!w.has("minSeconds") || ms>=w.getInt("minSeconds")*1000L) &&
                w.optBoolean("landscape",landscape)==landscape && w.optBoolean("dark",dark)==dark)return r
        }
        return null
    }
}

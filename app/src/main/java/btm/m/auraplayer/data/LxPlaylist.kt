package btm.m.auraplayer.data

import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** LX Music mobile listAction.ts and Backup/actions.ts, legacy flat rows and v2 meta. */
internal object LxPlaylist {
    data class Collection(val name:String,val songs:List<Song>)
    data class Preview(val lists:List<Collection>,val skipped:Int,val duplicates:Int)
    private const val LIMIT = 32*1024*1024

    fun read(input:InputStream):Preview {
        val raw=input.buffered()
        raw.mark(2)
        val gzip=raw.read()==31 && raw.read()==139
        raw.reset()
        val bytes=(if(gzip) GZIPInputStream(raw) else raw).use { it.readNBytes(LIMIT+1) }
        require(bytes.size<=LIMIT) { "解压后的歌单超过 32 MiB" }
        val root=JSONTokener(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")).nextValue()
        val data=if(root is JSONObject) root.opt("playList") ?: root.opt("defaultList") ?: root.opt("data") ?: root else root
        val groups=when {
            data is JSONObject -> JSONArray().put(data)
            data is JSONArray && data.optJSONObject(0)?.has("source")==true && !data.getJSONObject(0).has("list") ->
                JSONArray().put(JSONObject().put("list",data))
            data is JSONArray -> data
            else -> error("未找到洛雪歌单")
        }
        var skipped=0
        var duplicates=0
        val lists=buildList {
            for(i in 0 until groups.length()){
                val group=groups.optJSONObject(i) ?: continue
                val rows=group.optJSONArray("list") ?: continue
                val tracks=linkedMapOf<String,Song>()
                for(j in 0 until rows.length()){
                    val track=rows.optJSONObject(j)?.let(::song)
                    if(track==null) skipped++
                    else if(tracks.putIfAbsent(track.key,track)!=null) duplicates++
                }
                val name=group.field("name").take(100).ifBlank {
                    when(group.field("id")){"love"->"洛雪 · 我喜欢";"default"->"洛雪 · 默认列表";else->"洛雪歌单 ${i+1}"}
                }
                if(tracks.isNotEmpty()) add(Collection(name,tracks.values.toList()))
            }
        }
        require(lists.isNotEmpty()) { "没有可导入的曲目，已跳过 $skipped 条" }
        return Preview(lists,skipped,duplicates)
    }

    private fun JSONObject.field(key:String)=if(isNull(key)) "" else optString(key,"").trim()
    private fun song(row:JSONObject):Song? {
        val meta=row.optJSONObject("meta") ?: JSONObject()
        val source=row.field("source").lowercase()
        val title=row.field("name").ifBlank { row.field("title") }.take(300)
        if(title.isBlank()) return null
        val mid=meta.field("songId").ifBlank { row.field("songmid") }.ifBlank { row.field("id").removePrefix(source+"_") }
        val number=mid.removePrefix("MUSIC_").toLongOrNull()?.takeIf{it>0}
        val provider:String
        val uri:String
        val id:Long
        when(source){
            "wy" -> { provider="netease"; id=number ?: return null; uri="aura://netease/$id" }
            "tx" -> {
                if(!mid.matches(Regex("[a-zA-Z0-9]{3,64}")))return null
                provider=PROVIDER_QQ
                id=meta.field("id").ifBlank{row.field("songId")}.toLongOrNull()?.takeIf{it>0} ?: return null
                uri="aura://qqmusic/$mid"
            }
            "kg" -> {
                val hash=meta.field("hash").ifBlank { row.field("hash") }
                if(!hash.matches(Regex("[a-fA-F0-9]{32}")))return null
                provider=KG;id=number ?: return null;uri="aura://catalog/$KG/$id/${hash.lowercase()}"
            }
            "kw","qs" -> { provider=if(source=="kw") KW else QS;id=number ?: return null;uri="aura://catalog/$provider/$id" }
            else -> return null
        }
        val interval=row.field("interval").split(':')
        val seconds=if(interval.size in 2..3 && interval.all{(it.toIntOrNull() ?: -1) in 0..999})
            interval.fold(0L){v,n->v*60+n.toInt()} else 0L
        val albumId=meta.field("albumId").ifBlank { row.field("albumId") }.take(100)
        val art=meta.field("picUrl").ifBlank { row.field("img") }.takeIf {
            it.length<=2048 && runCatching { val parsed=java.net.URI(it);parsed.scheme=="https" &&
                parsed.userInfo==null && parsed.host?.let(FusionScript::publicHost)==true }.getOrDefault(false)
        }.orEmpty()
        return Song(id,title,row.field("singer").take(300),meta.field("albumName").ifBlank {row.field("albumName")}.take(300),
            albumId=albumId.toLongOrNull() ?: 0, duration=seconds*1000,uri=uri,artwork=art,cloud=true,provider=provider,albumRemoteId=albumId)
    }
}

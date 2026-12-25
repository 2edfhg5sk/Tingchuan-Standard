package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject

/** Decode only addresses returned for this recording by the provider. */
internal object OfficialStreams {
    private fun address(value:String):String? {
        val raw = value.trim()
        val https = when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http://") -> "https://"+raw.removePrefix("http://")
            else -> raw
        }
        return CatalogClient.safeHttps(https)?.takeIf { it.fragment==null && FusionScript.publicHost(it.host) }?.toString()
    }

    fun qq(data:JSONObject, mid:String):String? {
        if (CatalogClient.blocked(data)) return null
        val rows=data.optJSONArray("midurlinfo") ?: data.optJSONArray("midUrlInfo") ?: return null
        val servers=data.optJSONArray("sip")
        val base=(0 until (servers?.length() ?: 0)).firstNotNullOfOrNull {
            address(servers?.optString(it).orEmpty())
        } ?: "https://isure.stream.qqmusic.qq.com/"
        for (i in 0 until rows.length()) {
            val row=rows.optJSONObject(i) ?: continue
            if (CatalogClient.blocked(row) || row.optInt("result",0)!=0) continue
            if (listOf("songmid","songMid","song_mid").any { key -> row.optString(key).let { it.isNotBlank() && it!="null" && it!=mid } }) continue
            val path=row.optString("purl").ifBlank { row.optString("pUrl") }.trim()
            if (path.isEmpty() || path=="null" || path.contains("preview",true) ||
                path.substringBefore('?').substringAfterLast('/').startsWith("L400",true)) continue
            val url=if (path.startsWith("//") || path.contains("://")) address(path)
                else address(base.trimEnd('/') + "/" + path.trimStart('/'))
            if(url!=null)return url
        }
        return null
    }

    fun kugou(body:JSONObject,hash:String):String? {
        val inner=body.optJSONObject("data") ?: body
        for (row in listOf(body,inner)) {
            if (CatalogClient.blocked(row) || row.optInt("status",1)==0) return null
            if (row.optString("hash").let { it.isNotBlank() && !it.equals(hash,true) }) return null
        }
        fun read(v:Any?,depth:Int):String? {
            if(depth>5)return null
            return when(v) {
                is String -> address(v)
                is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { read(v.opt(it),depth+1) }
                is JSONObject -> if(CatalogClient.blocked(v) || v.optString("hash").let { it.isNotBlank() && !it.equals(hash,true) }) null
                    else listOf("url","play_url","playUrl","backupUrl","backup_url","backupUrls","urls").firstNotNullOfOrNull { read(v.opt(it),depth+1) }
                else -> null
            }
        }
        return read(inner,0) ?: read(body,0) ?: read(body.optJSONArray("data"),0)
    }
}

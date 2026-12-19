package btm.m.auraplayer.data

internal object LocalArtistCredit {
    // Trust structured credits. MediaStore may expose a single combined string instead.
    private val separator=Regex("""(?i)\s*(?:[/／;；、，&＆|]|,\s+|\s+(?:feat\.?|ft\.?|featuring|×|x)\s+)\s*""")
    private val band=Regex("""(?i)\b(?:AC/DC|A/DA|R&B|Simon & Garfunkel|Guns N' Roses|Earth, Wind & Fire|M&M|H&E|CHAGE & ASKA)\b""")
    fun names(song:Song):List<String>{
        val defined=song.artists.map{it.name.trim()}.filter{it.isNotEmpty()}
        if(defined.size>1)return defined.distinctBy{it.lowercase()}
        val raw=defined.singleOrNull() ?: song.artist.trim()
        val protected=band.findAll(raw).map{it.range}.toList()
        val parts=mutableListOf<String>()
        var last=0
        for(m in separator.findAll(raw)) {
            if(protected.any{r->m.range.any{it in r}})continue
            parts.add(raw.substring(last,m.range.first).trim())
            last=m.range.last+1
        }
        parts.add(raw.substring(last).trim())
        return parts.filter{it.isNotBlank()}.distinctBy{it.lowercase()}.ifEmpty{listOf(raw)}
    }
    fun index(songs:List<Song>):Map<String,List<Song>> {
        val map=linkedMapOf<String,MutableList<Song>>()
        for(song in songs)for(name in names(song)){
            map.getOrPut(key(song,name)){mutableListOf()}.add(song)
        }
        return map
    }
    private fun key(song:Song,name:String)="credit:"+song.volume+":"+name.lowercase().ifBlank{song.key}
    fun groups(ranked:List<Song>,index:Map<String,List<Song>>):List<MusicCollection>{
        val result=linkedMapOf<String,MusicCollection>()
        for(song in ranked)for(name in names(song)){
            val id=key(song,name)
            result.getOrPut(id){
                val artwork=song.artists.firstOrNull{it.name.equals(name,true)}?.artwork.orEmpty().ifBlank{song.artwork}
                MusicCollection(id,name,"",index.getValue(id),artwork)
            }
        }
        return result.values.toList()
    }
}

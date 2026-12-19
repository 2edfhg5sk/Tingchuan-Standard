package btm.m.auraplayer.tags

import btm.m.auraplayer.data.Recording
import btm.m.auraplayer.data.Song
import kotlinx.coroutines.*

internal object CompleteTags {
    fun match(song:Song, rows:List<OnlineTagCandidate>):OnlineTagCandidate? {
        if(Recording.canonical(song.artist) in setOf("","unknown","未知","未知艺术家","未知歌手") || Recording.canonical(song.title).isEmpty()) return null
        return rows.distinctBy { it.source to it.id }.singleOrNull {
            (song.album.isBlank() || Recording.canonical(song.album)==Recording.canonical(it.album)) &&
                Recording.same(song,song.copy(title=it.title,artist=it.artist,album=it.album,duration=it.durationMs))
        }
    }
    fun fill(doc:AudioTagDocument,candidate:OnlineTagCandidate):AudioTagDocument =
        candidate.availableFields().fold(doc) { result,field ->
            val value=candidate.fieldValue(field).trim()
            if(result[field].isBlank() && field.accepts(value)) result.edited(field,value) else result
        }
    private suspend fun <T> attempt(block:suspend ()->T):T? = try { withTimeoutOrNull(6000){block()} }
        catch(e:CancellationException){throw e} catch(_:Exception){null}
    internal fun lookupTarget(song:Song,title:String,artist:String,album:String):Song {
        val tagArtist=artist.ifBlank { song.artist }
        val file=song.fileName.substringBeforeLast('.').ifBlank { song.title }
        val split=file.split(" - ")
        if(Recording.canonical(tagArtist) in setOf("","unknown","未知","未知艺术家","未知歌手") &&
            split.size==2 && split.none { it.isBlank() } && (title.isBlank() || title==file || title==split.last()))
            return song.copy(title=split.last().trim(),artist=split.first().trim(),album=album)
        return song.copy(title=title.ifBlank { song.title },artist=tagArtist,album=album)
    }
    suspend fun fetch(song:Song,doc:AudioTagDocument):AudioTagDocument? {
        val target=lookupTarget(song,doc[AudioTagField.TITLE],doc[AudioTagField.ARTIST],doc[AudioTagField.ALBUM])
        if(target.duration<=0 || target.artist.isBlank() || target.title.isBlank())return null
        for(source in listOf(OnlineMetadataSource.NETEASE,OnlineMetadataSource.QQ_MUSIC,OnlineMetadataSource.APPLE_MUSIC)) {
            val rows=attempt { OnlineTagMetadataClient.search(source,"${target.title} ${target.artist}") } ?: continue
            val hit=match(target,rows) ?: continue
            val detail=attempt { OnlineTagMetadataClient.enrichDetails(hit) } ?: hit
            val candidate=match(target,listOf(detail)) ?: hit
            val filled=fill(doc,candidate)
            val cover=doc.cover ?: candidate.bestCoverUrl.takeIf { it.startsWith("https://") }?.let {
                attempt { OnlineTagMetadataClient.downloadCover(it,candidate.coverUrl) }
            }
            val next=filled.copy(cover=cover)
            if(next!=doc)return next
        }
        return null
    }
}

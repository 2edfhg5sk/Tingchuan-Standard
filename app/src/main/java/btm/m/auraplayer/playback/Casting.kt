// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import androidx.compose.runtime.mutableStateOf
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.AppEvent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class CastState(val device:String="",val paused:Boolean=false,val busy:Boolean=false,
                              val message:String="",val position:Long=0)

/** A queue is selected once. Each item has a fresh relay restricted to that renderer. */
internal class Casting(private val player: Player, private val factory:DataSource.Factory,
                       private val scope:CoroutineScope, private val context:android.content.Context, private val sleepBoundary:()->Boolean = { false }) {
    val state=mutableStateOf(CastState())
    private var operation:Job?=null
    private var monitor:Job?=null
    private var relay:TrackRelay?=null
    private var remote:Renderer?=null
    private var transport:MediaItem?=null
    private var slot=-1
    private val wire=Mutex()
    private var revision=0
    private var awaitingTrack=false
    val selected get()=state.value.device.isNotEmpty()
    internal val wantsTrack get()=library.value==null && selected && (!state.value.paused || awaitingTrack)
    private fun sameItem():Boolean {
        val current=player.currentMediaItem ?: return false
        return slot==player.currentMediaItemIndex && current.mediaId==transport?.mediaId &&
            current.localConfiguration?.uri==transport?.localConfiguration?.uri
    }
    val library=mutableStateOf<SongLibrary?>(null)
    fun openLibrary(picture:Boolean) {
        if(selected || state.value.busy)return
        val item=player.currentMediaItem
        val track=item?.let{track(it)}
        if(item==null || track==null || player.playbackState!=Player.STATE_READY) {
            state.value=CastState(message="请先播放一首支持的歌曲")
            return
        }
        val length=player.duration
        transport=item
        slot=player.currentMediaItemIndex
        state.value=CastState(busy=true,message=if(picture)"正在生成播放器画面，请保持听川在前台" else "正在开启本曲共享")
        player.pause()
        operation=scope.launch {
            var pending:java.io.File?=null
            var opening:SongLibrary?=null
            try {
                val media=if(picture)renderMovie(track,item,length){pending=it} else track
                val server=withContext(Dispatchers.IO) {
                    SongLibrary(context,media,scope).also{opening=it}
                }
                movie=pending
                pending=null
                library.value=server
                opening=null
                state.value=CastState("听川 · 本曲",paused=true)
                monitor=scope.launch {
                    delay(3600000)
                    if(library.value===server)stop()
                }
            } catch(e:CancellationException) {throw e}
              catch(_:Exception) {
                release()
                state.value=CastState(message="共享失败，请检查局域网或关闭电视歌词画面重试")
            } finally {opening?.close();pending?.delete()}
        }
    }
    fun allowPeer(ip:java.net.InetAddress) {
        val server=library.value ?: return
        scope.launch {
            try {server.approve(ip)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){if(library.value===server)state.value=state.value.copy(message="请重新允许设备")}
        }
    }
    // Capture indices on the player thread. Never send adjacent media URIs to a receiver.
    private fun adjacent(): List<MediaItem?> {
        if (player.mediaItemCount <= 1) return emptyList()
        return listOf(player.previousMediaItemIndex, player.nextMediaItemIndex).map { index ->
            if (index in 0 until player.mediaItemCount && index != player.currentMediaItemIndex)
                player.getMediaItemAt(index) else null
        }
    }

    private suspend fun neighbors(items:List<MediaItem?>) = items.map { item ->
        item?.let {
            val art = withTimeoutOrNull(1200L) { screenCover(context,it) }
            CastNeighbor(it.mediaMetadata.title?.toString().orEmpty().take(120),art)
        }
    }

    var videoDisplay:ScreenSize?=null
    private suspend fun renderMovie(track:CastTrack,item:MediaItem,length:Long,display:ScreenSize?=null,save:(java.io.File)->Unit):CastTrack {
        val items=if(castLook(context).movieTheme==CoverTheme.SQUARE) emptyList() else adjacent()
        val cover=screenCover(context,item)
        val nearby=withContext(Dispatchers.IO) { neighbors(items) }
        if(lineKey!=item.mediaId || lines.isEmpty())delay(650)
        val captions=if(lineKey==item.mediaId)lines else emptyList()
        return withTimeoutOrNull(300000) {
            withContext(Dispatchers.IO) {
                val view=videoDisplay ?: display
                val size=videoSize(view?.width ?: 0,view?.height ?: 0)
                LyricMovie.make(context,track,item.mediaMetadata.artist?.toString().orEmpty(),
                    length,captions,cover,nearby,size,save)
            }
        } ?: error("video timeout")
    }

    private var screen:ScreenCast?=null
    private var artwork:Job?=null
    private var lineKey:String?=null
    private var lines=emptyList<btm.m.auraplayer.lyrics.LyricLine>()
    private var webSeek=-1L
    private var webRevision=0
    private var lastLook:CastLook?=null
    private var webStyle:org.json.JSONObject?=null
    private var webStyleRevision=0
    private var webLyrics=false
    private var webForeground=false
    private var video=false
    private var movie:java.io.File?=null
    val screenAddress get()=screen?.address.orEmpty()
    fun supplyLines(key:String?, rows:List<btm.m.auraplayer.lyrics.LyricLine>) {
        val next=rows.filter{it.text.isNotBlank()}.sortedBy{it.start}
        if (lineKey==key && lines==next) return
        lineKey=key
        lines=next
        screen?.let { s -> s.song?.takeIf { it.audio.key==key }?.let { s.song=it.copy(rows=lines) } }
    }
    private fun webSong(server:ScreenCast) {
        val item=player.currentMediaItem ?: return stop()
        artwork?.cancel()
        operation?.cancel()
        server.song=null
        val paused=state.value.paused && !player.playWhenReady
        transport=item
        slot=player.currentMediaItemIndex
        state.value=CastState("浏览器播放页",paused,true,"正在准备歌曲")
        player.pause()
        operation=scope.launch {
            if(player.playbackState==Player.STATE_IDLE)player.prepare()
            val ready=withTimeoutOrNull(25000L){
                while(player.playbackState!=Player.STATE_READY && player.playerError==null)delay(100)
                player.playbackState==Player.STATE_READY
            }
            val music=if(ready==true)track(item) else null
            if(music==null) {
                release()
                state.value=CastState(message="歌曲不可用，请先在手机上播放再试")
                return@launch
            }
            val id=java.util.UUID.randomUUID().toString()
            server.song=ScreenSong(id,music,item.mediaMetadata.artist?.toString().orEmpty(),player.duration.coerceAtLeast(0),
                if(lineKey==item.mediaId)lines else emptyList(),null)
            webSeek=player.currentPosition.coerceAtLeast(0)
            webRevision++
            state.value=CastState("浏览器播放页",paused,position=webSeek)
            val items=adjacent()
            artwork=scope.launch(Dispatchers.IO) {
                val bytes=runCatching {
                    val b=screenCover(context,item) ?: return@runCatching null
                    java.io.ByteArrayOutputStream().use { out ->
                        b.compress(android.graphics.Bitmap.CompressFormat.JPEG,86,out)
                        out.toByteArray()
                    }
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    server.song?.takeIf { it.id==id }?.let { server.song=it.copy(cover=bytes) }
                }
                val sideArt=neighbors(items).map { neighbor ->
                    neighbor?.let { n ->
                        n.title to n.cover?.let { bitmap ->
                            java.io.ByteArrayOutputStream().use { out ->
                                bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,78,out)
                                out.toByteArray()
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    server.song?.takeIf { it.id==id }?.let { server.song=it.copy(nearby=sideArt) }
                }
            }
        }
    }
    fun openScreen() {
        if(selected || state.value.busy)return
        if(player.currentMediaItem==null || player.playbackState!=Player.STATE_READY || track(player.currentMediaItem!!)==null){
            state.value=CastState(message="请先播放一首支持的歌曲")
            return
        }
        val server=try { ScreenCast(context,scope,::webCommand) } catch(_:Exception) {
            state.value=CastState(message="请连接局域网并允许访问后重试")
            return
        }
        screen=server
        webSong(server)
        monitor=scope.launch {
            while(screen===server) {
                delay(3000)
                if(android.os.SystemClock.elapsedRealtime()-server.lastSeen>120000){
                    release()
                    state.value=CastState(message="播放页已超时，临时地址已关闭")
                    return@launch
                }
            }
        }
    }
    private fun webCommand(op:String,id:String,ms:Long):org.json.JSONObject? {
        val server=screen ?: return null
        val s=server.song
        if(s!=null && s.id==id && !state.value.busy) {
            val now=state.value
            when(op){
                "tick" -> if(webSeek<0) state.value=now.copy(position=ms)
                "pause","play" -> { webRevision++;state.value=now.copy(paused=op=="pause",position=ms) }
                "seek" -> seek(ms)
                "next" -> if(player.hasNextMediaItem())player.seekToNextMediaItem()
                "prev" -> if(player.hasPreviousMediaItem())player.seekToPreviousMediaItem() else seek(0)
                "stop" -> scope.launch { delay(350); if(screen===server)stop() }
                "end" -> when {
                    sleepBoundary() -> stop()
                    player.repeatMode==Player.REPEAT_MODE_ONE -> webSong(server)
                    player.hasNextMediaItem() -> {
                        player.seekToNextMediaItem()
                        if (sameItem() && server.song===s)webSong(server)
                    }
                    else -> stop()
                }
            }
        }
        val response=org.json.JSONObject().put("closed",screen!==server || op=="stop")
            .put("revision",webRevision).put("seek",webSeek).put("paused",state.value.paused).put("busy",state.value.busy)
        val appearance = castLook(context,lastLook)
        if (lastLook !== appearance || webLyrics!=PlayerFrames.lyricPage || webForeground!=PlayerFrames.foreground) {
            lastLook=appearance
            webLyrics=PlayerFrames.lyricPage
            webForeground=PlayerFrames.foreground
            webStyle=appearance.json()
            webStyleRevision++
        }
        response.put("styleVersion",webStyleRevision).put("appearance",webStyle)
        webSeek=-1
        return response
    }
    private fun clearMovie() {
        movie?.delete()
        movie=null
    }

    fun clearError() {
        if (!state.value.busy && remote==null && screen==null) state.value=CastState()
    }
    private fun track(item:MediaItem):CastTrack? {
        val uri=item.localConfiguration?.uri ?: return null
        if (uri.scheme !in listOf("content","file","aura","scriptmedia","https")) return null
        val group=player.currentTracks.groups.firstOrNull { it.type==androidx.media3.common.C.TRACK_TYPE_AUDIO && it.isSelected }
        val mime=group?.let { g -> (0 until g.length).firstOrNull(g::isTrackSelected)?.let(g::getTrackFormat) }?.sampleMimeType
        val content=when(mime) {
            "audio/mpeg","audio/flac","audio/wav","audio/ogg"->mime
            "audio/mp4a-latm","audio/mp4"->"audio/mp4"
            "audio/vorbis","audio/opus"->"audio/ogg"
            else->return null
        }
        return CastTrack(item.mediaId,item.mediaMetadata.title?.toString().orEmpty(),uri,content,factory)
    }
    fun start(target:Renderer,withPicture:Boolean=false) {
        if (state.value.busy || selected || remote!=null) return
        video=withPicture
        if (player.currentMediaItem==null || player.playbackState!=Player.STATE_READY) {
            state.value=CastState(message="请先播放歌曲，再选择投放设备")
            return
        }
        handoff(target,initial=true)
    }
    private suspend fun <T> command(block:()->T):T = wire.withLock {
        withContext(Dispatchers.IO) { block() }
    }
    private fun handoff(target:Renderer,initial:Boolean=false) {
        val item=player.currentMediaItem ?: return stop()
        val paused=!initial && !awaitingTrack && state.value.paused && !player.playWhenReady
        awaitingTrack=false
        operation?.cancel()
        monitor?.cancel()
        revision++
        relay?.close()
        relay=null
        clearMovie()
        transport=item
        slot=player.currentMediaItemIndex
        if (!initial) player.pause()
        state.value=if(initial) CastState(busy=true,message="正在连接 "+target.name)
            else CastState(target.name,paused,true,"正在切歌")
        operation=scope.launch {
            var opening:TrackRelay?=null
            var pending:java.io.File?=null
            try {
                if (!initial) {
                    command { runCatching { Dlna.command(target,"Stop") } }
                    if (player.playbackState==Player.STATE_IDLE) player.prepare()
                }
                val ready=withTimeoutOrNull(25000L) {
                    while(player.playbackState!=Player.STATE_READY && player.playerError==null) delay(100)
                    player.playbackState==Player.STATE_READY
                }
                if (!sameItem()) return@launch
                val track=if(ready==true) track(item) else null
                if (track==null) {
                    if (!initial) {
                        awaitingTrack=true
                        state.value=CastState(target.name,paused=true,message="本曲不可用，请重试或切歌")
                    } else {
                        release()
                        state.value=CastState(message="当前歌曲未就绪或格式不支持，请重新投放")
                    }
                    return@launch
                }
                val length=player.duration
                val media=if(video) {
                    state.value=state.value.copy(message="正在生成播放器画面，请保持听川在前台")
                    renderMovie(track,item,length,target.display){pending=it}
                } else track
                val bridge=withContext(Dispatchers.IO) {
                    TrackRelay(target,media,scope).also { opening=it }
                }
                movie=pending
                pending=null
                opening=null
                relay=bridge
                command { Dlna.command(target,"SetAVTransportURI",bridge.url,media.title,media.mime) }
                if (!paused) command { Dlna.command(target,"Play") }
                remote=target
                if (!sameItem()) { stop(); return@launch }
                player.pause()
                AppJournal.record(if(initial) AppEvent.CAST_START else AppEvent.CAST_NEXT)
                state.value=CastState(target.name,paused)
                monitor=scope.launch { follow(target,bridge) }
            } catch(e:CancellationException){ throw e }
              catch(_:Exception){
                release()
                AppJournal.record(AppEvent.CAST_FAILED)
                state.value=CastState(message=if(video)"画面生成或投放失败，请关闭电视歌词画面后重试音频" else "连接失败，请确认设备支持该音频格式且允许投放")
            } finally { opening?.close(); pending?.delete() }
        }
    }
    private suspend fun follow(target:Renderer, bridge:TrackRelay) {
        var lastPlaying=-1L
        var errors=0
        val start=android.os.SystemClock.elapsedRealtime()
        while (relay===bridge) {
            delay(1500)
            if (state.value.busy) continue
            val currentRevision=revision
            val info=try {
                command { Dlna.status(target) }
            } catch(e:CancellationException){throw e}
              catch(_:Exception){null}
            if (currentRevision!=revision || state.value.busy) continue
            if (info==null) {
                if (++errors>=3) {
                    state.value=state.value.copy(message="无法读取设备进度，可手动切歌")
                    if (android.os.SystemClock.elapsedRealtime()-start >
                        (player.duration.takeIf{it>0} ?: 1800000L)+300000L) { stop();return }
                    delay(3500)
                }
                continue
            }
            errors=0
            if (info.uri.isNotBlank() && info.uri!=bridge.url) {
                release()
                state.value=CastState(message="接收端已切换内容")
                return
            }
            val now=state.value
            val position=info.position.takeIf { it>=0 } ?: now.position
            when (info.status) {
                "PLAYING" -> {
                    lastPlaying=position
                    state.value=now.copy(paused=false,position=position,message="")
                }
                "PAUSED_PLAYBACK" -> state.value=now.copy(paused=true,position=position,message="")
                "STOPPED","NO_MEDIA_PRESENT" -> {
                    if (now.paused) continue
                    if (lastPlaying<0 && android.os.SystemClock.elapsedRealtime()-start<7500) continue
                    val length=info.duration.takeIf { it>0 } ?: player.duration
                    if (!finishedRemotely(length,lastPlaying,position) || sleepBoundary()) {
                        stop()
                        return
                    }
                    when {
                        player.repeatMode==Player.REPEAT_MODE_ONE -> handoff(target)
                        player.hasNextMediaItem() -> {
                            val oldSlot=slot
                            player.seekToNextMediaItem()
                            // A single-item loop has no transition to trigger onPlayerEvent.
                            if (slot==oldSlot && sameItem() && relay===bridge) handoff(target)
                        }
                        else -> stop()
                    }
                    return
                }
            }
        }
    }
    fun toggle()=control(null)
    fun seek(ms:Long)=control(ms.coerceAtLeast(0))
    private fun control(ms:Long?) {
        if(library.value!=null){
            if(ms==null) {stop();player.play()}
            return
        }
        if(screen!=null) {
            val now=state.value
            if(now.busy)return
            webRevision++
            if(ms!=null)webSeek=ms
            state.value=if(ms!=null)now.copy(position=ms) else now.copy(paused=!now.paused)
            return
        }
        val target=remote ?: return
        val now=state.value
        if(now.busy)return
        if (awaitingTrack) {
            if (ms==null) handoff(target)
            return
        }
        revision++
        state.value=now.copy(busy=true)
        operation=scope.launch {
            try {
                command {
                    if(ms!=null) Dlna.command(target,"Seek",ms.toString())
                    else Dlna.command(target,if(now.paused) "Play" else "Pause")
                }
                state.value=if(ms!=null) now.copy(position=ms,message="") else now.copy(paused=!now.paused,message="")
            } catch(e:CancellationException){throw e}
              catch(_:Exception){state.value=now.copy(message=if(ms!=null) "设备不支持定位" else "设备未响应，请重试")}
        }
    }
    fun onPlayerEvent(){
        if (transport==null) return
        if(library.value!=null) {
            if(!sameItem() || player.playWhenReady)stop()
            return
        }
        screen?.let {
            if(!sameItem()) webSong(it)
            else if(player.playWhenReady) {
                player.pause()
                if(state.value.paused)toggle()
            }
            return
        }
        val target=remote
        if (!sameItem()) {
            if (target==null || player.currentMediaItem==null) stop() else handoff(target)
        } else if (target!=null && player.playWhenReady) {
            player.pause()
            if (state.value.paused && !state.value.busy) toggle()
        }
    }
    fun stop(){
        if(state.value.busy && transport==null)return
        val target=remote
        release()
        if(target!=null){
            AppJournal.record(AppEvent.CAST_STOP)
            state.value=CastState(busy=true,message="正在结束投放")
            operation=scope.launch {
                val ok=command { runCatching { Dlna.command(target,"Stop") }.isSuccess }
                state.value=CastState(message=if(ok) "" else "本机已断开，请检查接收端是否已停止")
            }
        }
    }
    fun release(){
        revision++
        awaitingTrack=false
        operation?.cancel()
        monitor?.cancel()
        relay?.close()
        relay=null
        artwork?.cancel()
        library.value?.close()
        library.value=null
        screen?.close()
        screen=null
        lastLook=null
        webStyle=null
        clearMovie()
        remote=null
        transport=null
        state.value=CastState()
    }
}

internal fun finishedRemotely(length:Long,lastPlaying:Long,position:Long):Boolean {
    if(length<=0 || lastPlaying<0) return false
    return maxOf(lastPlaying,position)>=length-minOf(3500L,length/5)
}

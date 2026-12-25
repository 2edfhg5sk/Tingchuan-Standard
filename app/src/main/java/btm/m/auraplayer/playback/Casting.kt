// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import btm.m.auraplayer.data.QueueAction

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
    private var priorRelay:TrackRelay?=null
    private var priorMovie:java.io.File?=null
    private var retireTask:Job?=null
    private var needsStop=false
    private var seekUnsupported=false
    private var lanMissingSince=0L
    private fun retire() {
        retireTask?.cancel()
        retireTask=null
        priorRelay?.close()
        priorRelay=null
        priorMovie?.delete()
        priorMovie=null
    }
    private var remote:Renderer?=null
    private var transport:MediaItem?=null
    private var slot=-1
    private val wire=Mutex()
    private var revision=0
    private var awaitingTrack=false
    internal var clock by mutableStateOf<DlnaClock?>(null)
        private set
    internal val remoteActive get() = (remote != null || screen != null) && clock != null
    internal var onClockChanged: (Boolean) -> Unit = {}
    internal var onSelection: (Int,QueueAction)->Unit = {_,_->}
    internal var preferInput:(MediaItem)->Boolean = { false }
    internal var chooseInput:suspend (MediaItem)->MediaItem? = { null }

    private suspend fun routeChangedItem(item:MediaItem,generation:Int):Boolean {
        if(!preferInput(item))return false
        // Stop only the phone's pending read. The receiver keeps its previous relay.
        player.stop()
        yield()
        if(generation!=revision || !sameItem())return true
        val chosen=try { chooseInput(item) }
            catch(e:CancellationException){throw e} catch(_:Exception){null}
        currentCoroutineContext().ensureActive()
        if(generation!=revision || !sameItem())return true
        if(chosen==null)return false
        AppJournal.activity("CAST_ROUTE","rev=$generation slot=$slot")
        player.replaceMediaItem(slot,chosen)
        // A different URI schedules a new handoff through onPlayerEvent.
        return true
    }
    private fun advance(action:QueueAction) {
        val index=if(action.backward)player.previousMediaItemIndex else player.nextMediaItemIndex
        if(index !in 0 until player.mediaItemCount)return
        onSelection(index,action)
        if(action.backward)player.seekToPreviousMediaItem() else player.seekToNextMediaItem()
    }
    private fun nowMs() = android.os.SystemClock.elapsedRealtime()

    private fun updateClock(next: DlnaClock?, force: Boolean = false) {
        val changed = force || clock?.playing != next?.playing || clock?.preparing != next?.preparing
        clock = next
        if (changed && remote != null && !video) CastNetworkService.updateDlnaPlayback(next?.playing == true, relay?.local)
        onClockChanged(changed)
    }

    fun recheckLink() { relay?.requestPoll() }

    private fun validNetwork(target:Renderer):Boolean {
        val selected=target.lan ?:return true
        val current=runCatching { castLan(context) }.getOrNull()
        if (CastAccess.localGranted(context) && current==selected) {
            lanMissingSince=0L
            return true
        }
        if (current==null && CastAccess.localGranted(context)) {
            val now=nowMs()
            if (lanMissingSince==0L)lanMissingSince=now
            if (now-lanMissingSince<15000L) {
                state.value=state.value.copy(message="等待原网络恢复")
                return false
            }
        }
        val allowed=CastAccess.localGranted(context)
        AppJournal.activity("DLNA_END","network_changed available=${current!=null} permitted=$allowed")
        // Never send a command or the relay URL to the same private IP on another network.
        release()
        state.value=CastState(message=if (allowed) "局域网已更换或断开，请重新搜索" else "局域网权限已关闭，请重新授权")
        return false
    }

    internal fun setRemotePlaying(play: Boolean, source: String = "session"): Job? = sessionCommand {
        AppJournal.activity(if(screen!=null)"CAST_WEB" else "DLNA_CONTROL", "from=$source play=$play paused=${state.value.paused}")
        if (awaitingTrack || state.value.paused == play) {
            if (!awaitingTrack || play) control(null)
        }
    }
    internal fun sessionSeek(ms: Long): Job? = sessionCommand { AppJournal.activity(if(screen!=null)"CAST_WEB" else "DLNA_CONTROL", "from=session seekMs=$ms"); seek(ms) }

    private fun sessionCommand(action: () -> Unit): Job? {
        val target = remote ?: screen ?: return null
        val key = transport
        return scope.launch {
            if (state.value.busy) operation?.join()
            if ((remote ?: screen) !== target || key !== transport || state.value.busy) return@launch
            action()
            operation?.join()
        }
    }
    val selected get()=state.value.device.isNotEmpty()
    internal val receiverProduct get()=remote?.product.takeIf { selected }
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
        if (!beginSharing(if(picture) "library_video" else "library")) return
        transport=item
        slot=player.currentMediaItemIndex
        state.value=CastState(busy=true,message=if(picture)"正在生成播放器画面，请保持听川在前台" else "正在开启本曲共享")
        player.pause()
        operation=scope.launch {
            var pending:java.io.File?=null
            var opening:SongLibrary?=null
            try {
                val media=prepareMedia(track,item,length,null,picture){pending=it}
                val server=withContext(Dispatchers.IO) {
                    SongLibrary(context,media,scope).also{opening=it}
                }
                movie=pending
                pending=null
                library.value=server
                AppJournal.activity("CAST_LIBRARY","ready video=$picture")
                opening=null
                state.value=CastState("听川 · 本曲",paused=true)
                monitor=scope.launch {
                    val window=CastActivityWindow(nowMs())
                    while(library.value===server){
                        delay(3000)
                        if(library.value===server && window.expired(nowMs(),server.lastSeen,server.allowed.value.isNotEmpty(),server.playbackRemaining(nowMs(),length))){
                            AppJournal.activity("CAST_LIBRARY","idleMs=${nowMs()-server.lastSeen}")
                            stop()
                            break
                        }
                    }
                }
            } catch(e:CancellationException) {throw e}
              catch(e:Exception) {
                AppJournal.activity("CAST_ERROR","library=${dlnaFailure(e)}")
                release()
                state.value=CastState(message=(e as? CastConversionError)?.hint ?: "共享失败，请检查局域网或关闭电视歌词画面重试")
            } finally {opening?.close();pending?.delete()}
        }
    }
    fun allowPeer(ip:java.net.InetAddress) {
        val server=library.value ?: return
        scope.launch {
            try {server.approve(ip);AppJournal.activity("CAST_LIBRARY","approved=${server.allowed.value.isNotEmpty()}")}
            catch(e:CancellationException){throw e}
            catch(e:Exception){AppJournal.activity("CAST_ERROR","approval=${dlnaFailure(e)}");if(library.value===server)state.value=state.value.copy(message="请重新允许设备")}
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
        val items=if(!castLook(context).movieTheme.usesStage) emptyList() else adjacent()
        val cover=screenCover(context,item)
        val nearby=withContext(Dispatchers.IO) { neighbors(items) }
        if(lineKey!=item.mediaId || lines.isEmpty())delay(650)
        val captions=if(lineKey==item.mediaId)lines else emptyList()
        return withContext(Dispatchers.IO) {
                val view=videoDisplay ?: display
                val size=videoSize(view?.width ?: 0,view?.height ?: 0)
                LyricMovie.make(context,track,item.mediaMetadata.artist?.toString().orEmpty(),
                    length,captions,cover,nearby,size,save)
        }
    }

    private var screen:ScreenCast?=null
    private var artwork:Job?=null
    private var lineKey:String?=null
    private var lines=emptyList<btm.m.auraplayer.lyrics.LyricLine>()
    private var webSeek=-1L
    private var webRevision=0
    private var webKeep=false
    private var lastWebReport=0L
    private var lastWebTick=0L
    private var lastWebPosition=-1L
    private var lastAdvance=0L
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
    // The playlist can report READY from the preceding item during replaceMediaItem.
    // Require a selected audio format on this exact transport after the event batch settles.
    private suspend fun awaitAudio(item: MediaItem, generation: Int): CastTrack? {
        val start = nowMs()
        var errorSince = 0L
        var noTrackSince = 0L
        delay(45)
        while (generation == revision && sameItem()) {
            val failure = player.playerError
            if (failure != null) {
                if (errorSince == 0L) errorSince = nowMs()
                if (nowMs() - errorSince >= 400L) break
            } else {
                errorSince = 0L
                if (player.playbackState == Player.STATE_READY) {
                    val candidate = track(item)
                    if (candidate != null) return candidate
                    if (noTrackSince == 0L) noTrackSince = nowMs()
                    if (nowMs() - noTrackSince >= 2500L) break
                } else noTrackSince = 0L
            }
            // On a delayed wakeup, a decoder which is READY already can still be handed off.
            if (nowMs() - start >= 15_000L) break
            delay(65)
        }
        if (generation == revision && sameItem()) {
            AppJournal.activity("CAST_ERROR", "pending rev=$generation state=${player.playbackState} code=${player.playerError?.errorCode} selected=${player.currentTracks.groups.count { it.isSelected }} scheme=${item.localConfiguration?.uri?.scheme} elapsed=${nowMs()-start}")
        }
        return null
    }

    private var deliveredSlot = -1
    private var deliveredKey: String? = null
    private var preparingQuality = false
    private var interruption:CastInterruption?=null

    private fun resumePosition(item:MediaItem,replay:Boolean):Long? {
        val saved=interruption?.forItem(player.currentMediaItemIndex,item.mediaId,replay)
        if(saved==null)interruption=null
        return saved
    }
    private fun keepingPosition(item:MediaItem) =
        deliveredSlot == player.currentMediaItemIndex && item.mediaId == deliveredKey && (!awaitingTrack || !state.value.paused)

    private fun waitingForTrack(device:String, preserve:Boolean, position:Long, wasPaused:Boolean,
                                retryAt:Long?=null) {
        awaitingTrack = !preserve
        preparingQuality = false
        val paused = !preserve || wasPaused
        val at = if (preserve) position else retryAt ?: 0L
        interruption = if (!preserve && at>0L && sameItem()) transport?.let {
            CastInterruption(slot,it.mediaId,at)
        } else null
        if (!preserve) {
            deliveredKey=null
            deliveredSlot=-1
        }
        val message=when {
            preserve -> "切换失败，保留原音频"
            interruption!=null -> "播放中断，重试将从原进度继续"
            else -> "本曲暂不可用，可重试或切歌"
        }
        state.value = CastState(device, paused, false, message, at)
        updateClock(DlnaClock(at, nowMs(), !paused), true)
        AppJournal.activity("CAST_WAIT","rev=$revision keep=$preserve slot=$slot")
    }

    private fun webSong(server:ScreenCast, replay:Boolean=false) {
        val item=player.currentMediaItem ?: return
        val retryAt=resumePosition(item,replay)
        val keep = !replay && retryAt==null && server.song != null && keepingPosition(item)
        val previousClock = clock
        val paused = !replay && !awaitingTrack && state.value.paused && !player.playWhenReady
        val generation = ++revision
        artwork?.cancel()
        operation?.cancel()
        awaitingTrack = false
        preparingQuality = keep
        transport=item
        slot=player.currentMediaItemIndex
        val startAt = if(keep) previousClock?.at(nowMs()) ?: state.value.position else retryAt ?: 0L
        state.value=CastState("浏览器播放页",paused,true,if(keep)"正在切换音质" else "正在准备歌曲",startAt)
        if(clock!=null && !keep)updateClock(DlnaClock(startAt,nowMs(),!paused,preparing=true),true)
        player.pause()
        operation=scope.launch {
            if(!keep && server.song!=null && routeChangedItem(item,generation))return@launch
            if(player.playbackState==Player.STATE_IDLE && player.playerError==null)player.prepare()
            val music=awaitAudio(item,generation)
            if (screen !== server || generation != revision || !sameItem()) return@launch
            preparingQuality = false
            if(music==null) {
                waitingForTrack("浏览器播放页",keep,previousClock?.at(nowMs()) ?: startAt,paused,retryAt)
                return@launch
            }
            val id=java.util.UUID.randomUUID().toString()
            server.publish(ScreenSong(id,music,item.mediaMetadata.artist?.toString().orEmpty(),player.duration.coerceAtLeast(0),
                if(lineKey==item.mediaId)lines else emptyList(),null))
            deliveredSlot=slot
            deliveredKey=item.mediaId
            webKeep=keep
            webSeek=retryAt ?: if(keep) previousClock?.at(nowMs(),player.duration) ?: startAt
                else if(replay || server.hasPrior) 0L else player.currentPosition.coerceAtLeast(0)
            webRevision++
            state.value=CastState("浏览器播放页",paused,position=webSeek)
            lastWebReport=0L
            lastWebPosition=-1L
            lastAdvance=nowMs()
            AppJournal.activity("CAST_WEB","ready paused=$paused ms=$webSeek")
            if(clock!=null)updateClock(DlnaClock(webSeek,nowMs(),!paused,preparing=true),true)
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
        val server=try { ScreenCast(context,scope,::webCommand) } catch(e:Exception) {
            AppJournal.activity("CAST_ERROR","web_open=${dlnaFailure(e)}")
            state.value=CastState(message="请连接局域网并允许访问后重试")
            return
        }
        if (!beginSharing("web")) { server.close(); return }
        screen=server
        lastWebTick=0L
        webSong(server)
        if(screen!==server)return
        monitor=scope.launch {
            val window=CastActivityWindow(nowMs())
            var gapReported=false
            while(screen===server) {
                delay(3000)
                val silence=nowMs()-lastWebTick
                if(lastWebTick>0 && silence>=6000 && !gapReported) {
                    gapReported=true
                    AppJournal.activity("CAST_GAP","mode=web noControlMs=$silence relayIdleMs=${nowMs()-server.lastSeen}")
                } else if(silence<6000) gapReported=false
                val remaining=if(!state.value.paused && lastWebPosition>0)
                    (server.song?.duration ?: 0L)-lastWebPosition else 0L
                if(window.expired(nowMs(),server.lastSeen,lastWebTick>0,remaining)){
                    AppJournal.activity("CAST_WEB","idleMs=${nowMs()-server.lastSeen}")
                    release()
                    state.value=CastState(message="播放页已超时，临时地址已关闭")
                    return@launch
                }
            }
        }
    }
    private fun webCommand(op:String,id:String,ms:Long,ack:Int):org.json.JSONObject? {
        val server=screen ?: return null
        val time=nowMs()
        val gap=if(lastWebTick==0L)0L else time-lastWebTick
        lastWebTick=time
        if(gap>=5000L)AppJournal.activity("CAST_WEB","reconnected gapMs=$gap")
        val s=server.song
        if (ack==webRevision && id==s?.id) {
            webSeek=-1
            if(op=="tick" && !awaitingTrack && !state.value.busy)interruption=null
        }
        if (op=="stop") scope.launch { delay(350); if(screen===server)stop() }
        if(s!=null && s.id==id && !state.value.busy && (!awaitingTrack || op in listOf("play","prev","next"))) {
            val now=state.value
            if(ms!=lastWebPosition || now.paused)lastAdvance=time
            lastWebPosition=ms
            val stuck=time-lastAdvance
            if(op!="tick" || lastWebReport==0L || time-lastWebReport>=10000 || (stuck>=6000 && time-lastWebReport>=5000)) {
                AppJournal.activity(if(stuck>=6000L)"CAST_GAP" else "CAST_WEB","op=$op ms=$ms paused=${now.paused} intervalMs=$gap unchangedMs=$stuck")
                lastWebReport=time
            }
            when(op){
                "tick" -> if(webSeek<0) state.value=now.copy(position=ms)
                "pause","play" -> if(awaitingTrack && op=="play" && now.paused) {
                    retryTrack()
                } else { webRevision++;state.value=now.copy(paused=op=="pause",position=ms) }
                "seek" -> seek(ms)
                "next" -> advance(QueueAction.NEXT)
                "prev" -> if(player.hasPreviousMediaItem())advance(QueueAction.PREVIOUS) else seek(0)
                "error","reject" -> {
                    // A rejected preload can roll back. A failure on the active
                    // element has no playable fallback and must retain its own time.
                    val old = if(op=="reject")server.restorePrevious() else null
                    val same = webKeep && old != null && s.audio.key == old.audio.key
                    webRevision++
                    val retained=if(same)maxOf(now.position,ms.coerceAtMost(old.duration.takeIf { it>0 } ?:now.position))
                        else now.position
                    val retryAt=if(op=="error")castResumeAt(s.duration,ms,now.position)
                        else interruption?.forItem(slot,s.audio.key,false)
                    webSeek = if(same) retained else -1L
                    waitingForTrack("浏览器播放页",same,retained,now.paused,retryAt)
                }
                "end" -> if(sleepBoundary()) stop() else when(player.boundary()) {
                    QueueBoundary.REPLAY -> webSong(server,replay=true)
                    QueueBoundary.ADVANCE -> advance(QueueAction.CONTINUE)
                    QueueBoundary.END -> stop()
                }
            }
        }
        if(screen===server && server.song!=null && !awaitingTrack && !state.value.busy && op!="stop" && (s?.id==id || clock==null)) {
            val now=state.value
            val next=if(clock==null || webSeek>=0 || op=="seek" || op=="pause" || op=="play")
                DlnaClock(now.position,time,!now.paused)
            else clock!!.sample(now.position,time,!now.paused)
            updateClock(next,force=clock==null)
        }
        val response=org.json.JSONObject().put("closed",screen!==server || op=="stop")
            .put("sameRecording",webKeep).put("keep",preparingQuality).put("waiting",awaitingTrack && state.value.paused)
            .put("message",state.value.message)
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
        if(item.mediaId.startsWith("cloud:") && btm.m.auraplayer.data.wrongRecordingLength(
                item.mediaMetadata.durationMs ?: 0L,player.duration))return null
        if (uri.scheme !in listOf("content","file","aura","scriptmedia","https")) return null
        val group=player.currentTracks.groups.firstOrNull { it.type==androidx.media3.common.C.TRACK_TYPE_AUDIO && it.isSelected }
        val format=group?.let { g -> (0 until g.length).firstOrNull(g::isTrackSelected)?.let(g::getTrackFormat) }
        if(format==null || format.drmInitData!=null || format.cryptoType!=androidx.media3.common.C.CRYPTO_TYPE_NONE)return null
        val kind=CastFormat.identify(format.sampleMimeType,format.containerMimeType ?: item.localConfiguration?.mimeType,
            uri.lastPathSegment) ?: return null
        val detail=AudioDetails().withFormat(format)
        return CastTrack(item.mediaId,item.mediaMetadata.title?.toString().orEmpty(),uri,kind.mime,factory,player.duration,
            kind,detail.bits,detail.sampleRate,format.channelCount)
    }
    private var sink:CastCapabilities?=null
    private fun audioMode()=CastEncoding.entries.getOrNull(context.getSharedPreferences("fusion.tools",0)
        .getInt("cast.audio.encoding",0)) ?: CastEncoding.AUTO

    private suspend fun prepareMedia(track:CastTrack,item:MediaItem,length:Long,target:Renderer?,picture:Boolean,
                                     force:Boolean=false,save:(java.io.File)->Unit):CastTrack {
        val mode=if(force) CastEncoding.WAVE else audioMode()
        val receiver=if(target==null || picture || mode!=CastEncoding.AUTO) CastCapabilities() else
            sink ?: withContext(Dispatchers.IO) { Dlna.capabilities(target) }.also { sink=it }
        val wave=if(picture) track.format.appleLossless || track.format.needsWave ||
            track.mime !in setOf("audio/mp4","audio/aac","audio/mpeg","audio/flac","audio/ogg","audio/wav") else
            track.format.sendWave(mode,receiver)
        AppJournal.activity("DLNA_FORMAT","sample=${track.format.sample} mime=${track.mime} hz=${track.sampleRate} channels=${track.channels} bits=${track.depth} mode=$mode wave=$wave picture=$picture sinkCount=${receiver.audio.size} sinkAlac=${receiver.alac}")
        var temporary:java.io.File?=null
        try {
            val input=if(!wave) track else {
                state.value=state.value.copy(message="正在将 ${AudioDetails.codecFor(track.format.sample)} 转为 WAV")
                CastWave.make(context,track,picture || mode==CastEncoding.WAVE) { temporary=it }
            }
            if(picture) {
                state.value=state.value.copy(message="正在生成播放器画面，请保持听川在前台")
                return renderMovie(input,item,length,target?.display,save)
            }
            temporary?.let(save)
            temporary=null
            return input
        } finally {temporary?.delete()}
    }
    private fun beginSharing(mode:String):Boolean {
        if (CastNetworkService.open(context,mode)) return true
        state.value=CastState(message=CastNetworkService.startFailure ?: "无法启动投放服务")
        return false
    }
    fun start(target:Renderer,withPicture:Boolean=false) {
        if (state.value.busy || selected || remote!=null) return
        if (!validNetwork(target))return
        AppJournal.activity("DLNA_DEVICE",target.product.summary(target.service))
        video=withPicture
        sink=null
        if (player.currentMediaItem==null || player.playbackState!=Player.STATE_READY) {
            state.value=CastState(message="请先播放歌曲，再选择投放设备")
            return
        }
        if (!beginSharing(if(withPicture) "dlna_video" else "dlna")) return
        handoff(target,initial=true)
    }
    private suspend fun <T> command(block:()->T):T = wire.withLock {
        withContext(Dispatchers.IO) { block() }
    }
    private data class NextTrack(val index: Int, val item: MediaItem, val mode: Int)
    private data class Staged(val track: NextTrack, val bridge: TrackRelay)
    private var staged: Staged? = null
    private var stageJob: Job? = null
    private var stageCandidate: NextTrack? = null
    private var stageDisabled = false
    private var clearingNext: Job? = null
    private var continuation = DlnaContinuation()
    internal var canStageNext: () -> Boolean = { true }

    private fun nextTrack(): NextTrack? {
        if (video || remote == null || stageDisabled || !sameItem() || awaitingTrack ||
            transport?.mediaId?.startsWith("local:") != true) return null
        val mode = player.queueMode()
        val index = nextCastSlot(mode, slot, player.nextMediaItemIndex, canStageNext()) ?: return null
        if (index !in 0 until player.mediaItemCount) return null
        val item = player.getMediaItemAt(index)
        val uri = item.localConfiguration?.uri ?: return null
        if (item.mediaId != "local:$uri" || uri.scheme !in listOf("content", "file")) return null
        return NextTrack(index, item, mode)
    }

    internal fun invalidateNext(clearDevice: Boolean = true) {
        val target = remote
        val pending = staged != null || stageJob?.isActive == true
        stageJob?.cancel()
        stageJob = null
        stageCandidate = null
        staged?.bridge?.close()
        staged = null
        if (pending && clearDevice && target != null) {
            clearingNext = scope.launch {
                try { command { Dlna.command(target, "SetNextAVTransportURI") } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (target === remote) stageDisabled = true }
            }
        }
    }

    /** Stage exactly one local file. Every URL is disposable and bound to the selected speaker. */
    private fun stageNext(target: Renderer, active: TrackRelay) {
        if (stageCandidate != null || clearingNext?.isActive == true || state.value.busy || state.value.paused) return
        val next = nextTrack() ?: return
        val uri = next.item.localConfiguration?.uri ?: return
        stageCandidate = next
        stageJob = scope.launch {
            var opening: TrackRelay? = null
            fun valid() = relay === active && remote === target && next == nextTrack() && stageCandidate === next
            try {
                val bridge = withContext(Dispatchers.IO) {
                    val type = if (uri.scheme == "content") context.contentResolver.getType(uri) else null
                    val mime = localCastMime(type, uri.lastPathSegment) ?: return@withContext null
                    // A provider's M4A label cannot distinguish ALAC from AAC. Only stage
                    // containers that can be sent as-is without inspecting their audio track.
                    if (mime !in setOf("audio/mpeg","audio/flac","audio/wav","audio/ogg") ||
                        audioMode()==CastEncoding.WAVE ||
                        (audioMode()==CastEncoding.AUTO && sink?.supports("audio/wav")==true && sink?.supports(mime)==false)) return@withContext null
                    val track = CastTrack(next.item.mediaId, next.item.mediaMetadata.title?.toString().orEmpty(), uri, mime, factory,
                        next.item.mediaMetadata.durationMs ?: -1L)
                    TrackRelay(target, track, scope).also { opening = it }
                } ?: return@launch
                if (!valid()) return@launch
                command { bridge.announceNext() }
                if (!valid()) return@launch
                staged = Staged(next, bridge)
                opening = null
                AppJournal.activity("DLNA_NEXT", "ready slot=${next.index} mode=${modeName(next.mode)}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (target === remote && relay === active) {
                    stageDisabled = true
                    AppJournal.activity("DLNA_NEXT", "poll_only type=${dlnaFailure(e)} fault=${(e as? TransportRejected)?.fault ?: -1}")
                }
            } finally { opening?.close() }
        }
    }

    private fun adoptNext(target: Renderer, next: Staged, info: ReceiverStatus): Boolean {
        if (next.track != nextTrack() || staged !== next || info.status !in setOf("PLAYING", "PAUSED_PLAYBACK")) return false
        staged = null
        stageCandidate = null
        stageJob = null
        retire()
        relay?.close()
        movie?.delete()
        movie=null
        relay = next.bridge
        revision++
        continuation = DlnaContinuation()
        slot = next.track.index
        transport = next.track.item
        deliveredSlot = slot
        deliveredKey = next.track.item.mediaId
        val position = info.position.coerceAtLeast(0L)
        val playing = info.status == "PLAYING"
        state.value = CastState(target.name, paused = !playing, position = position)
        onSelection(slot, QueueAction.CONTINUE)
        player.seekTo(slot, 0L)
        if (relay !== next.bridge || !sameItem()) return true
        updateClock(DlnaClock(position, nowMs(), playing), force = true)
        AppJournal.record(AppEvent.CAST_NEXT)
        AppJournal.activity("DLNA_NEXT", "adopted slot=$slot ms=$position")
        monitor = scope.launch { follow(target, next.bridge) }
        return true
    }

    private fun handoff(target:Renderer,initial:Boolean=false,replay:Boolean=false,recovering:Boolean=false) {
        if (!validNetwork(target))return
        val item=player.currentMediaItem ?: return
        invalidateNext()
        if (!recovering) continuation = DlnaContinuation()
        val retryAt=resumePosition(item,initial || replay)
        val keep=!initial && !replay && retryAt==null && keepingPosition(item)
        val previousClock=clock
        val prior=relay
        val paused=!initial && !awaitingTrack && state.value.paused && !player.playWhenReady
        awaitingTrack=false
        operation?.cancel()
        monitor?.cancel()
        val generation=++revision
        transport=item
        slot=player.currentMediaItemIndex
        if (!initial) {
            player.pause()
            if(!keep)updateClock(DlnaClock(retryAt ?: 0L, nowMs(), !paused, preparing = true), force = true)
        }
        state.value=if(initial) CastState(busy=true,message="正在连接 "+target.name)
            else CastState(target.name,paused,true,"正在切歌")
        operation=scope.launch {
            var opening:TrackRelay?=null
            var pending:java.io.File?=null
            var receiverChanged=false
            suspend fun failedSwitch() {
                if(generation!=revision || !sameItem())return
                val oldAt=previousClock?.at(nowMs()) ?: 0L
                var kept=keep && prior!=null
                // A 701 receiver may already have stopped. If it rejected the replacement
                // or failed to play it, restore the last delivered stream before retiring it.
                if(kept && receiverChanged && prior!=null) {
                    kept=try {
                        command {
                            prior.select()
                            if(!paused)Dlna.command(target,"Play")
                            if(oldAt>=1000L)Dlna.command(target,"Seek",oldAt.toString())
                        }
                        true
                    } catch(e:CancellationException){throw e}
                      catch(_:Exception){false}
                }
                if(generation!=revision || !sameItem())return
                waitingForTrack(target.name,kept,oldAt,paused,retryAt)
                // The previous monitor was cancelled at the start of the handoff.
                if(kept && prior!=null && relay===prior)monitor=scope.launch { follow(target,prior) }
            }
            try {
                clearingNext?.join()
                if(!initial && !keep && !recovering && routeChangedItem(item,generation))return@launch
                if (!initial && player.playbackState==Player.STATE_IDLE && player.playerError==null) player.prepare()
                val track=awaitAudio(item,generation)
                if (!sameItem() || generation!=revision) return@launch
                if (track==null) {
                    if (!initial) {
                        if(!keep && prior!=null) command { runCatching { Dlna.command(target,"Pause") } }
                        failedSwitch()
                    } else {
                        release()
                        state.value=CastState(message="当前歌曲未就绪或格式不支持，请重新投放")
                    }
                    return@launch
                }
                val length=player.duration
                suspend fun deliver(media:CastTrack):TrackRelay {
                    val bridge=withContext(Dispatchers.IO) { TrackRelay(target,media,scope).also {opening=it} }
                    if (!sameItem() || generation!=revision) throw CancellationException("stale handoff")
                    command {
                        if(!initial && needsStop) {
                            Dlna.command(target,"Stop")
                            receiverChanged=true
                        }
                        try {bridge.select()} catch(denied:TransportRejected) {
                            if(initial || needsStop || denied.fault!=701)throw denied
                            Dlna.command(target,"Stop")
                            receiverChanged=true
                            bridge.select()
                            needsStop=true
                        }
                        receiverChanged=true
                    }
                    if (!sameItem() || generation!=revision) throw CancellationException("stale command")
                    if(!paused)command { Dlna.command(target,"Play") }
                    return bridge
                }
                val media=prepareMedia(track,item,length,target,video){pending=it}
                val bridge=try { deliver(media) } catch(e:TransportRejected) {
                    if(e.fault!=714 || video || audioMode()!=CastEncoding.AUTO ||
                        !needsCompatibleRetry(media.mime,media.depth,media.sampleRate,media.channels) ||
                        !sameItem() || generation!=revision)throw e
                    opening?.close()
                    opening=null
                    // The rejected temporary file is ours. Never touch the original recording.
                    pending?.delete()
                    pending=null
                    AppJournal.activity("DLNA_FORMAT","retry=714 mode=wav previous=${media.mime} hz=${media.sampleRate} bits=${media.depth}")
                    deliver(prepareMedia(track,item,length,target,false,true){pending=it})
                }
                val seekAt=retryAt ?: if(keep) previousClock?.at(nowMs(),length) ?: 0L else 0L
                val resumed = seekAt>=1000L && !seekUnsupported && seekAfterPlay(target,bridge,seekAt,generation)
                if (!sameItem() || generation!=revision) return@launch
                if (recovering && seekAt>=1000L && !resumed) {
                    // Do not silently restart a song from the beginning after a failed automatic seek.
                    command {
                        val live=runCatching { Dlna.status(target) }.getOrNull()
                        if (live?.uri==bridge.url && live.status=="PLAYING") runCatching { Dlna.command(target,"Stop") }
                    }
                    if (generation!=revision || !sameItem())return@launch
                    waitingForTrack(target.name,false,0L,true,if(seekUnsupported)null else seekAt)
                    state.value=state.value.copy(message=if(seekUnsupported) "音箱不支持定位，点播放从头开始" else "定位失败，点播放可重试")
                    return@launch
                }
                retire()
                priorRelay=prior
                priorMovie=movie
                if(prior!=null)retireTask=scope.launch { delay(15000L); if(priorRelay===prior) retire() }
                movie=pending
                pending=null
                opening=null
                relay=bridge
                interruption=null
                remote=target
                deliveredKey=item.mediaId
                deliveredSlot=slot
                player.pause()
                AppJournal.record(if(initial) AppEvent.CAST_START else AppEvent.CAST_NEXT)
                val position=if(resumed) seekAt else 0L
                state.value=CastState(target.name,paused,message=if(seekAt>=1000L && !resumed)"设备未接受定位" else "",position=position)
                updateClock(DlnaClock(position, nowMs(), !paused), force = true)
                monitor=scope.launch { follow(target,bridge) }
            } catch(e:CancellationException){ throw e }
              catch(e:Exception){
                if(generation!=revision || !sameItem()) return@launch
                if (e.lanDenied()) CastAccess.sawAccessDenial()
                AppJournal.activity("DLNA_ERROR", "handoff initial=$initial video=$video type=${dlnaFailure(e)}")
                if (!initial) {
                    failedSwitch()
                    if(e is CastConversionError || e is TransportRejected && e.fault==714)
                        state.value=state.value.copy(message=(e as? CastConversionError)?.hint ?: DlnaCompatibility.message(e))
                    return@launch
                }
                release()
                AppJournal.record(AppEvent.CAST_FAILED)
                state.value=CastState(message=(e as? CastConversionError)?.hint ?: if(video && e !is TransportRejected)"画面生成或投放失败，请关闭电视歌词画面后重试音频" else DlnaCompatibility.message(e))
            } finally { opening?.close(); pending?.delete() }
        }
    }
    private suspend fun seekAfterPlay(target:Renderer, bridge:TrackRelay, at:Long, generation:Int):Boolean {
        for(attempt in 0..1) {
            if(generation!=revision || !sameItem())return false
            try {
                return command {
                    if(attempt>0) {
                        val info=Dlna.status(target)
                        if(info.uri!=bridge.url || info.status !in setOf("PLAYING","PAUSED_PLAYBACK"))return@command false
                    }
                    Dlna.command(target,"Seek",at.toString())
                    true
                }
            } catch (e:CancellationException) { throw e }
            catch (e:Exception) {
                if (DlnaCompatibility.unavailableSeek(e))seekUnsupported=(e as TransportRejected).fault!=711
                if (attempt!=0 || (e as? TransportRejected)?.fault!=701)return false
                delay(550)
            }
        }
        return false
    }
    private suspend fun follow(target:Renderer, bridge:TrackRelay) {
        var lastPlaying=-1L
        var errors=0
        val start=android.os.SystemClock.elapsedRealtime()
        val window=CastActivityWindow(start)
        var activity=start
        var lastReport = start - 30000L
        var previousStatus = ""
        var lastPoll = start
        var previousSample = -1L
        var unchangedSince = start
        var reportNext = false
        var lastRevision = revision
        var pendingEnd = 0L
        var nextDelay = 1500L
        while (relay===bridge) {
            bridge.waitForPoll(nextDelay)
            if (relay !== bridge) return
            nextDelay = 1500L
            if (state.value.busy) continue
            if (!validNetwork(target))continue
            if (CastNetworkService.linkState=="blocked") {
                if (nowMs()-maxOf(activity,bridge.lastSeen)>120000L) {
                    release()
                    state.value=CastState(message="后台联网持续受限，请检查息屏保护后重连")
                    return
                }
                state.value=state.value.copy(message="系统限制了后台联网，请检查息屏保护")
                nextDelay=4000L
                continue
            }
            val currentRevision=revision
            val pollStarted = nowMs()
            val info=try {
                command { Dlna.status(target) }
            } catch(e:CancellationException){throw e}
              catch(e:Exception){
                if (e.lanDenied()) CastAccess.sawAccessDenial()
                null
            }
            if (currentRevision!=revision || state.value.busy || relay!==bridge) continue
            val clock=android.os.SystemClock.elapsedRealtime()
            val gap = clock - lastPoll
            lastPoll = clock
            val observed = info?.position ?: -1L
            val predicted = this.clock?.at(clock) ?: -1L
            continuation.gap(clock, gap)
            if (gap > 6000L) {
                AppJournal.activity("DLNA_GAP", "intervalMs=$gap queryMs=${clock-pollStarted} staged=${staged != null}")
                if (info == null || observed < 0L) nextDelay = 200L
            }
            if (observed != previousSample || info?.status != "PLAYING") unchangedSince = clock
            val stuck = clock - unchangedSince
            val drift = if (observed >= 0 && predicted >= 0) observed - predicted else 0L
            if (currentRevision != lastRevision) {
                reportNext = true
                lastRevision = currentRevision
                continuation.reset()
                pendingEnd = 0L
                unchangedSince = clock
            }
            if (reportNext || (info?.status ?: "unavailable") != previousStatus ||
                clock - lastReport >= 15000L || ((kotlin.math.abs(drift) > 2000L || stuck >= 6000L) && clock-lastReport >= 4500L)) {
                previousStatus = info?.status ?: "unavailable"
                reportNext = false
                run {
                    val status = previousStatus.takeIf { it in setOf("PLAYING","PAUSED_PLAYBACK","STOPPED","NO_MEDIA_PRESENT","TRANSITIONING","unavailable") } ?: "other"
                    AppJournal.activity("DLNA_POLL", "state=$status ms=$observed predictedMs=$predicted driftMs=$drift durationMs=${info?.duration} intervalMs=$gap queryMs=${clock-pollStarted} relayIdleMs=${clock-bridge.lastSeen} awake=${CastNetworkService.awake}")
                    if (stuck >= 6000L || (info != null && observed < 0))
                        AppJournal.activity("DLNA_GAP", "positionMs=$observed unchangedMs=$stuck")
                    lastReport = clock
                }
            }
            previousSample = observed
            if(info?.status=="PLAYING")activity=clock
            val remaining=if(info==null && !state.value.paused && lastPlaying>=0)player.duration-lastPlaying else 0L
            if(window.expired(clock,maxOf(activity,bridge.lastSeen),lastPlaying>=0,remaining) &&
                (info==null || state.value.paused || info.status=="PAUSED_PLAYBACK")){
                AppJournal.activity("DLNA_END", "idle")
                stop();return
            }
            if (info==null) {
                if (++errors <= 2) nextDelay = minOf(nextDelay, 450L * errors)
                else {
                    state.value=state.value.copy(message="无法读取设备进度，可手动切歌")
                    delay(3500)
                }
                continue
            }
            errors=0
            val prepared = staged
            if (prepared != null && info.uri == prepared.bridge.url) {
                if (adoptNext(target, prepared, info)) return
                // The renderer can expose the next URI while still reporting the old STOPPED state.
                if (pendingEnd == 0L) pendingEnd = clock
                if (clock - pendingEnd < 3000L) { nextDelay = 350L; continue }
                // A recognized URL belongs to this cast even on a speaker stuck in TRANSITIONING.
                // Recheck the sleep boundary and current queue before a single ordinary handoff.
                if (state.value.paused) continue
                if (sleepBoundary()) { stop(); return }
                stageDisabled = true
                when (player.boundary()) {
                    QueueBoundary.REPLAY -> handoff(target, replay = true)
                    QueueBoundary.ADVANCE -> advance(QueueAction.CONTINUE)
                    QueueBoundary.END -> stop()
                }
                return
            }
            if (info.uri.isNotBlank() && info.uri!=bridge.url) {
                if (info.uri==priorRelay?.url && clock-start < 6500L) continue
                release()
                AppJournal.activity("DLNA_END", "receiver_changed")
                state.value=CastState(message="接收端已切换内容")
                return
            }
            val now=state.value
            val position=info.position.takeIf { it>=0 } ?: now.position
            when (info.status) {
                "PLAYING" -> {
                    if (info.uri==bridge.url || position>0) retire()
                    pendingEnd = 0L
                    if (continuation.recover(clock, info.status, info.uri == bridge.url,
                            !video && !seekUnsupported && !now.paused && !awaitingTrack && sameItem() && canStageNext() &&
                                deliveredKey!=null && transport?.localConfiguration?.uri?.let { uri ->
                                    btm.m.auraplayer.data.RoutePolicy.get(context).allowsAudio(uri.scheme,uri.host)
                                }==true,
                            stuck, observed, info.duration.takeIf { it>0 } ?: player.duration,
                            clock - bridge.lastSeen, bridge.health.disconnectedFor(clock))) {
                        interruption = CastInterruption(slot, checkNotNull(deliveredKey), observed)
                        AppJournal.activity("DLNA_RECOVER", "stalledMs=$stuck resumeMs=$observed")
                        handoff(target, recovering = true)
                        return
                    }
                    if (observed>=0L) lastPlaying=position
                    state.value=now.copy(paused=false,position=position,message=if(observed<0L) "接收端未报告进度" else "")
                    updateClock(this.clock?.sample(info.position, clock, true) ?: DlnaClock(position, clock, true))
                    if (info.uri == bridge.url && observed >= 0L) stageNext(target, bridge)
                    if (!video && observed >= 0L) nextDelay = minOf(nextDelay, DlnaTransfer.pollDelay(
                        observed, info.duration.takeIf { it > 0 } ?: player.duration, staged != null, !now.paused))
                }
                "PAUSED_PLAYBACK" -> {
                    continuation.reset()
                    pendingEnd = 0L
                    state.value=now.copy(paused=true,position=position,message="")
                    updateClock(this.clock?.sample(info.position, clock, false) ?: DlnaClock(position, clock, false))
                }
                "STOPPED","NO_MEDIA_PRESENT" -> {
                    if (now.paused) continue
                    if (lastPlaying<0 && android.os.SystemClock.elapsedRealtime()-start<7500) continue
                    val length=info.duration.takeIf { it>0 } ?: player.duration
                    val complete = finishedRemotely(length,lastPlaying,observed)
                    if (prepared != null || !complete) {
                        if (pendingEnd == 0L) pendingEnd = clock
                        if (clock - pendingEnd < 1_200L) { nextDelay = 450L; continue }
                    }
                    AppJournal.activity("DLNA_END", "complete=$complete last=$lastPlaying duration=$length staged=${prepared!=null}")
                    if (!complete) {
                        invalidateNext()
                        waitingForTrack(target.name,false,0L,true,castResumeAt(length,position,lastPlaying))
                        return
                    }
                    if (sleepBoundary()) {
                        stop()
                        return
                    }
                    when (player.boundary()) {
                        QueueBoundary.REPLAY -> handoff(target,replay=true)
                        QueueBoundary.ADVANCE -> advance(QueueAction.CONTINUE)
                        QueueBoundary.END -> stop()
                    }
                    return
                }
            }
        }
    }
    private fun retryTrack() {
        if (player.currentMediaItem == null) return
        onSelection(player.currentMediaItemIndex,QueueAction.RETRY)
        if (player.playerError != null || player.playbackState==Player.STATE_IDLE) player.prepare()
        screen?.let { webSong(it) } ?: remote?.let { handoff(it) }
    }
    fun toggle()=control(null)
    fun seek(ms:Long)=control(ms.coerceAtLeast(0))
    private fun control(ms:Long?) {
        if(library.value!=null){
            if(ms==null) {stop();player.play()}
            return
        }
        if (awaitingTrack && state.value.paused && ms==null) { retryTrack(); return }
        if(screen!=null) {
            val now=state.value
            if(now.busy)return
            webRevision++
            if(ms!=null)webSeek=ms
            state.value=if(ms!=null)now.copy(position=ms) else now.copy(paused=!now.paused)
            AppJournal.activity("CAST_WEB","phone paused=${state.value.paused} seekMs=${ms?:-1}")
            updateClock(DlnaClock(state.value.position,nowMs(),!state.value.paused),true)
            return
        }
        val target=remote ?: return
        val now=state.value
        if(now.busy || !validNetwork(target))return
        if (awaitingTrack) {
            if (ms==null) handoff(target)
            return
        }
        revision++
        AppJournal.activity("DLNA_SEND", "action=${if (ms != null) "Seek" else if (now.paused) "Play" else "Pause"} ms=${ms ?: -1}")
        state.value=now.copy(busy=true)
        operation=scope.launch {
            try {
                command {
                    if(ms!=null) Dlna.command(target,"Seek",ms.toString())
                    else Dlna.command(target,if(now.paused) "Play" else "Pause")
                }
                val time = nowMs()
                val at = ms ?: clock?.at(time, player.duration) ?: now.position
                val playing = if (ms == null) now.paused else !now.paused
                state.value=now.copy(paused=!playing, position=at, message="")
                updateClock(DlnaClock(at,time,playing), force=true)
                AppJournal.activity("DLNA_ACK", "playing=$playing ms=$at seek=${ms!=null}")
            } catch(e:CancellationException){throw e}
              catch (e: Exception) {
                // Some renderers reject Pause (701) when playback already ended during a sleep gap.
                // Confirm the state and respect the pause instead of advancing or starting a replay.
                if (ms == null && !now.paused && e is TransportRejected && e.fault in setOf(401,701)) {
                    val observed = try { command { Dlna.status(target) } }
                        catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
                    if (observed != null && remote === target && sameItem() &&
                        (observed.uri.isEmpty() || observed.uri == relay?.url)) {
                        if (observed.status in setOf("STOPPED", "NO_MEDIA_PRESENT")) {
                            monitor?.cancel()
                            invalidateNext()
                            val length = observed.duration.takeIf { it > 0 } ?: player.duration
                            val at = if (finishedRemotely(length, now.position, observed.position)) null
                                else castResumeAt(length, observed.position, now.position)
                            waitingForTrack(target.name, false, 0L, true, at)
                            state.value = state.value.copy(message = if (at == null) "接收端已播完，点播放可重播" else "已暂停，点播放可继续")
                            AppJournal.activity("DLNA_ACK", "paused=true already_stopped=true")
                            return@launch
                        }
                        if (observed.status == "PAUSED_PLAYBACK") {
                            val at = observed.position.takeIf { it >= 0L } ?: now.position
                            state.value = now.copy(paused = true, position = at, message = "")
                            updateClock(DlnaClock(at, nowMs(), false), force = true)
                            return@launch
                        }
                        if (e.fault==401 && observed.status=="PLAYING" && observed.uri==relay?.url) {
                            val stopped=try {command { Dlna.command(target,"Stop") }; true }
                                catch(cancel:CancellationException){throw cancel} catch(_:Exception){false}
                            if (stopped && remote===target && sameItem()) {
                                monitor?.cancel()
                                invalidateNext()
                                val at=castResumeAt(observed.duration,observed.position,now.position)
                                waitingForTrack(target.name,false,0L,true,at)
                                state.value=state.value.copy(message="音箱不支持暂停，已停止，点播放可恢复")
                                AppJournal.activity("DLNA_ACK","pause_by_stop=true resumeMs=${at ?: -1}")
                                return@launch
                            }
                        }
                    }
                }
                AppJournal.activity("DLNA_ERROR", "control failed seek=${ms!=null} type=${dlnaFailure(e)}")
                state.value = now.copy(message = DlnaCompatibility.message(e))
            }
        }
    }
    fun onPlayerEvent(){
        if (transport==null) return
        if (player.currentMediaItem == null) {
            if (player.mediaItemCount == 0) stop()
            return
        }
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
        if (target != null && stageCandidate != null && stageCandidate != nextTrack()) invalidateNext()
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
        val resumeAt = if ((target != null && !video || screen!=null) && sameItem() && !state.value.busy)
            clock?.at(nowMs(), player.duration) else null
        val hadNext = staged != null || stageJob?.isActive == true
        release()
        if (resumeAt != null && resumeAt > 0 && (player.duration <= 0 || resumeAt < player.duration - 1000L))
                player.seekTo(resumeAt)
        if(target!=null && (target.lan==null || target.lan==runCatching { castLan(context) }.getOrNull()) && CastAccess.localGranted(context)){
            AppJournal.record(AppEvent.CAST_STOP)
            state.value=CastState(busy=true,message="正在结束投放")
            operation=scope.launch {
                val ok=command {
                    val stopped = runCatching { Dlna.command(target,"Stop") }.isSuccess
                    if (hadNext) runCatching { Dlna.command(target,"SetNextAVTransportURI") }
                    stopped
                }
                state.value=CastState(message=if(ok) "" else "本机已断开，请检查接收端是否已停止")
            }
        }
    }
    fun release(){
        invalidateNext(clearDevice = false)
        clearingNext?.cancel()
        clearingNext = null
        stageDisabled = false
        sink=null
        CastNetworkService.close()
        retire()
        needsStop=false
        lanMissingSince=0L
        seekUnsupported=false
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
        webSeek=-1L
        webKeep=false
        lastLook=null
        webStyle=null
        clearMovie()
        remote=null
        transport=null
        deliveredSlot=-1
        deliveredKey=null
        interruption=null
        preparingQuality=false
        state.value=CastState()
        if (clock != null) updateClock(null)
    }
}

/** A retry belongs to one queue occurrence, even if two rows share a media ID. */
internal data class CastInterruption(val index:Int,val mediaId:String,val ms:Long) {
    fun forItem(slot:Int,key:String,replay:Boolean)=ms.takeIf { !replay && slot==index && mediaId==key }
}

internal fun castResumeAt(duration:Long, reported:Long, previous:Long):Long? {
    // Several receivers report zero on an unexpected STOPPED. Prefer the last
    // real sample there, but honor a newer non-zero seek backwards.
    fun valid(ms:Long)=ms>0L && (duration<=0L || ms<duration)
    return reported.takeIf(::valid) ?: previous.takeIf(::valid)
}

internal fun finishedRemotely(length:Long,lastPlaying:Long,position:Long):Boolean {
    if(length<=0 || lastPlaying<0) return false
    return maxOf(lastPlaying,position)>=length-minOf(3500L,length/5)
}

internal fun castIdle(now:Long,lastActivity:Long)=now-lastActivity>=120_000L

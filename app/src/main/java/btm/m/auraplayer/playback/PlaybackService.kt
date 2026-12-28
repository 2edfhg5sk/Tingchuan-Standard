package btm.m.auraplayer.playback

import btm.m.auraplayer.data.QueueAction
import btm.m.auraplayer.data.RoutePolicy

import btm.m.auraplayer.data.AppEvent
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.MediaOpenTrace
import btm.m.auraplayer.data.previewAudio
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import androidx.media3.common.Player
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.MainActivity
import btm.m.auraplayer.R
import btm.m.auraplayer.auramix.AuraMixManager
import btm.m.auraplayer.data.LocalAudioArtwork
import btm.m.auraplayer.data.PROVIDER_QQ
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.data.decodeSongArtists
import btm.m.auraplayer.ui.tr
import btm.m.auraplayer.widget.WidgetActionReceiver
import btm.m.auraplayer.widget.WidgetPlaybackSnapshot
import btm.m.auraplayer.widget.WidgetPlaybackState
import btm.m.auraplayer.widget.WidgetUpdateCoordinator
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import okhttp3.OkHttpClient
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest

@UnstableApi
class PlaybackService : MediaLibraryService() {
    companion object {
        @Volatile
        internal var activeInstance: PlaybackService? = null
            private set
        private const val WIDGET_FALLBACK_CHANNEL_ID = "aura.widget.fallback"
        private const val WIDGET_FALLBACK_NOTIFICATION_ID = 9001
        private const val ACTION_TOGGLE_FLOATING_LYRICS = "btm.m.auraplayer.ACTION_TOGGLE_FLOATING_LYRICS"
        private val SAVE_LOCAL = SessionCommand("fusion.SAVE_LOCAL", android.os.Bundle.EMPTY)
        private val FLOATING_LYRICS_COMMAND = SessionCommand(ACTION_TOGGLE_FLOATING_LYRICS, android.os.Bundle.EMPTY)
        // vivo OriginOS 原子随身听浏览树固定 parentId。
        internal const val ATOM_ROOT_ID = "vivomusicmix_root"
        internal const val ATOM_CURRENT_LIST = "vivomusicmix_current_list"
        internal const val ATOM_FAVORITE_LIST = "vivomusicmix_favorite_list"
        internal const val ATOM_LOCAL_LIST = "vivomusicmix_local_list"
        private const val VIVO_SUPPORT_ACTION = "com.vivo.musicwidgetmix.support.service"
        private const val VIVO_ATOM_PACKAGE = "com.vivo.musicwidgetmix"
        private const val LEGACY_BROWSE_ACTION = "android.media.browse.MediaBrowserService"
    }

    private var session: MediaLibrarySession? = null
    private var recordedMediaId:String?=null
    private var sessionLyricsPlayer: SessionLyricsPlayer? = null
    private var artworkLoader: AuraMediaBitmapLoader? = null
    private var sessionLyricsJob: kotlinx.coroutines.Job? = null
    private var sessionLyricsGeneration = 0L
    private var bluetoothLyrics: BluetoothLyrics? = null
    private var viewer:ScreenCast?=null
    private var viewerJob:kotlinx.coroutines.Job?=null
    internal val lyricAddress=androidx.compose.runtime.mutableStateOf("")
    internal val lyricStatus=androidx.compose.runtime.mutableStateOf("")
    internal fun closeLyricViewer() {
        CastNetworkService.close("lyrics","viewer_closed")
        val old=viewer
        viewer=null
        viewerJob?.cancel()
        viewerJob=null
        lyricAddress.value=""
        lyricStatus.value=""
        if(old!=null) {
            runCatching {old.close()}
            AppJournal.record(AppEvent.BT_WEB_CLOSE)
        }
    }
    internal fun openLyricViewer() {
        if(viewerJob!=null || !playbackPreferences.bluetoothLyricsEnabled)return
        lyricStatus.value="正在生成临时地址…"
        if (!CastNetworkService.open(this,"lyrics","lyrics")) {
            lyricStatus.value=CastNetworkService.startFailure ?: "无法启动歌词网页"
            return
        }
        viewerJob=serviceScope.launch {
            kotlinx.coroutines.yield()
            var candidate:ScreenCast?=null
            var read=false
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    candidate=ScreenCast(applicationContext,serviceScope,{_,_,_,_->null}) {
                        if(viewer==null || viewer!==candidate) null
                        else bluetoothLyrics?.frame()?.also {
                            if(!read) {
                                read=true
                                lyricStatus.value="已收到设备的歌词请求"
                                AppJournal.record(AppEvent.BT_WEB_READ)
                            }
                        }
                    }
                }
                val server=checkNotNull(candidate)
                viewer=server
                lyricAddress.value=server.address
                lyricStatus.value="在电脑或电视浏览器输入下方完整地址"
                AppJournal.record(AppEvent.BT_WEB_OPEN)
                val window=CastActivityWindow(android.os.SystemClock.elapsedRealtime())
                while(true) {
                    kotlinx.coroutines.delay(2000L)
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(!playbackPreferences.bluetoothLyricsEnabled || window.expired(now,server.lastSeen,read)) {
                        AppJournal.activity("CAST_LYRICS","enabled=${playbackPreferences.bluetoothLyricsEnabled} idleMs=${now-server.lastSeen}")
                        break
                    }
                    if(read && now-server.lastSeen>7000L) {
                        AppJournal.activity("CAST_GAP","mode=lyrics idleMs=${now-server.lastSeen}")
                        read=false
                        lyricStatus.value="等待设备重新连接"
                    }
                }
            } catch(e:kotlinx.coroutines.CancellationException) { throw e }
              catch(e:Exception) {
                AppJournal.activity("CAST_ERROR","lyrics=${dlnaFailure(e)}")
                lyricStatus.value="无法开启，请检查 Wi-Fi 与局域网权限"
                AppJournal.record(AppEvent.BT_WEB_FAILED)
            } finally {
                runCatching { candidate?.close() }
                if(viewerJob===coroutineContext[kotlinx.coroutines.Job]) {
                    CastNetworkService.close("lyrics","viewer_done")
                    if(viewer!=null)AppJournal.record(AppEvent.BT_WEB_CLOSE)
                    viewer=null
                    viewerJob=null
                    lyricAddress.value=""
                    if(candidate!=null)lyricStatus.value="歌词页已关闭"
                }
            }
        }
    }
    private var lastFavoriteSnapshot: List<Song>? = null
    private val favoritesListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "favorites" || key == null || key.startsWith("workshopSong.")) syncMediaButtonPreferences(force = true)
    }
    private var lastAppliedLyricsButtonActive: Boolean? = null
    private var playerInstance: ExoPlayer? = null
    private val publicStreams = btm.m.auraplayer.data.PublicStreamWindow { android.os.SystemClock.elapsedRealtime() }
    private val scriptHeads=NextSlot<ScriptHead>()
    @Volatile private var nextScriptFactory:androidx.media3.datasource.DataSource.Factory?=null
    // Ownership moves to the player only on an exact, single-use local transport token.
    // Give separation its own reader. It must not consume a preloaded next-track head.
    internal fun newSeparationSource(): androidx.media3.datasource.DataSource {
        val cloud = nextWarmSource ?: error("播放服务尚未就绪")
        val scripts = nextScriptFactory ?: error("音源服务尚未就绪")
        return ScriptRoutingSource(cloud.createDataSource(), scripts.createDataSource(), NextSlot())
    }

    internal suspend fun primeNextInput(uri:Uri) {
        if(uri.scheme!="scriptmedia" || uri.fragment?.startsWith("input-")!=true ||
            btm.m.auraplayer.data.NetworkTrafficPolicy.isMetered(this)) return
        val factory=nextScriptFactory ?: return
        val ticket=scriptHeads.begin()
        val head=ScriptHead(factory.createDataSource())
        var published=false
        try {
            val count=kotlinx.coroutines.withTimeoutOrNull(2800L) {
                kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                    MediaOpenTrace.open("prime", uri.mediaAttempt(), 0L) {
                        head.prime(androidx.media3.datasource.DataSpec.Builder().setUri(uri).build()).toLong()
                    }.toInt()
                }
            } ?: return
            if(count<=0 || nextScriptFactory!==factory || btm.m.auraplayer.data.NetworkTrafficPolicy.isMetered(this))return
            if (ReplayCache.binding(uri)!=null) {
                // Closing commits the bounded prefix now, releasing the HTTP connection.
                // A long current song can outlive the in-memory head's 15 second lifetime.
                AppJournal.activity("AUDIO_CACHE","preload source=true bytes=$count")
                return
            }
            if(count<16384 && count.toLong()!=head.total)return
            kotlinx.coroutines.withContext(Dispatchers.IO) { published=scriptHeads.offer(ticket,uri.toString(),head) }
            if(published)serviceScope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(15000)
                scriptHeads.expire(head)
            }
        } catch(e:kotlinx.coroutines.CancellationException){ throw e }
          catch(_:Exception){ /* speculative miss: normal isolated playback is still available */ }
        finally {
            if(!published)kotlinx.coroutines.withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                runCatching { head.close() }
            }
        }
    }

    private var gapFill:kotlinx.coroutines.Job?=null
    private var inputWakeMode = C.WAKE_MODE_LOCAL

    internal fun refreshNextPlatform() {
        val player = playerInstance ?: return
        val slot = player.nextMediaItemIndex
        val next = if (slot in 0 until player.mediaItemCount && slot != player.currentMediaItemIndex &&
            player.repeatMode != androidx.media3.common.Player.REPEAT_MODE_ONE) player.getMediaItemAt(slot) else null
        // Keep Wi-Fi awake for streams and their queued handoff. Known on-device files
        // only need the CPU wake lock. Unknown document providers can be network-backed.
        fun local(item: MediaItem?): Boolean {
            if (item == null) return true
            val uri = item.localConfiguration?.uri ?: return false
            return localWakeOnly(uri.scheme, uri.authority)
        }
        val mode = if (local(player.currentMediaItem) && local(next)) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
        if (mode != inputWakeMode) {
            player.setWakeMode(mode)
            inputWakeMode = mode
        }
    }

    // The renderer can open a replacement before the timeline listener has fired. Make
    // the decision against the actual playlist on the application thread, never a cached URI.
    // Only the interruptible Media3 loader waits. No worker may fall through to a platform
    // request once its period has been replaced, even when the same song appears twice.
    private fun beforePlatformOpen(uri: Uri) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return
        val ready = java.util.concurrent.CountDownLatch(1)
        var allow = false
        val decision = serviceScope.launch {
            val player = playerInstance ?: return@launch
            val inputs = serviceInputs ?: return@launch
            val slot = player.nextMediaItemIndex
            fun queued(): MediaItem? = if (slot in 0 until player.mediaItemCount &&
                    slot != player.currentMediaItemIndex && player.nextMediaItemIndex == slot &&
                    player.repeatMode != Player.REPEAT_MODE_ONE) player.getMediaItemAt(slot) else null
            val current = player.currentMediaItem
            val candidate = queued()
            // Current items have already passed source selection. An explicit platform
            // fallback is allowed to load, including a resume after a range request.
            if (current?.localConfiguration?.uri == uri || casting?.remoteActive == true) {
                allow = true
                return@launch
            }
            if (candidate?.localConfiguration?.uri != uri) {
                allow = candidate?.mediaMetadata?.extras?.getString("restartUri") != uri.toString() &&
                    current?.mediaMetadata?.extras?.getString("restartUri") != uri.toString()
                return@launch
            }
            val model = owner()
            if (!(model?.prefersQueuedInput(candidate) ?: inputs.prefers(candidate))) {
                allow = true
                return@launch
            }
            btm.m.auraplayer.data.MusicSourceLog.resolve("route queued wait slot=" + slot)
            model?.awaitQueueWarmup()
            // Deliver any replacement posted by the MediaController before rechecking.
            kotlinx.coroutines.yield()
            if (player.currentMediaItem != current || queued() != candidate) return@launch
            val staged = inputs.stage(uri)
            allow = !staged && queued() == candidate && player.currentMediaItem == current
            btm.m.auraplayer.data.MusicSourceLog.resolve("route queued slot=$slot staged=$staged platform=$allow")
        }
        decision.invokeOnCompletion { ready.countDown() }
        try {
            if (!ready.await(18, java.util.concurrent.TimeUnit.SECONDS))
                throw java.net.SocketTimeoutException("Queue decision timeout")
            if (!allow || Thread.currentThread().isInterrupted)
                throw java.io.InterruptedIOException("Queue period replaced")
        } catch (_: InterruptedException) {
            throw java.io.InterruptedIOException("Queue period cancelled")
        } finally {
            decision.cancel()
        }
    }

    @Volatile private var nextWarmSource: androidx.media3.datasource.DataSource.Factory? = null
    @Volatile private var upgradeSource: androidx.media3.datasource.DataSource.Factory? = null
    internal fun newUpgradeSource()=checkNotNull(upgradeSource).createDataSource()

    /** Off main thread. Same authorisation, resolver and cache as the player, at most one short prefix. */
    internal fun warmNextTrack(song: btm.m.auraplayer.data.Song): Int {
        val uri=Uri.parse(song.uri)
        val app=application as AuraApplication
        val provider=btm.m.auraplayer.data.MixRank.source(song)
        if (!RoutePolicy.get(app).allowsPlatform || !song.cloud || song.vip || uri.scheme!="aura" || uri.host !in setOf("netease","qqmusic","catalog") ||
            provider !in app.settings.value.activePlatforms || app.settings.value.cloudDisabled ||
            btm.m.auraplayer.data.NetworkTrafficPolicy.isMetered(this)) return 0
        val source=nextWarmSource?.createDataSource() ?: return 0
        val budget=if(provider=="qishui") 192*1024 else 128*1024
        try {
            var left=budget
            source.open(androidx.media3.datasource.DataSpec.Builder().setUri(uri)
                .setKey(btm.m.auraplayer.data.AudioPrefixDuration.key(song.key,song.duration)).build())
            val buffer=ByteArray(16384)
            while (left>0 && !Thread.currentThread().isInterrupted) {
                val read=source.read(buffer,0,minOf(left,buffer.size))
                if (read<=0) break
                left-=read
            }
            return budget-left
        } catch (e: Exception) {
            publicStreams.invalidate(provider, uri.lastPathSegment)
            throw e
        } finally { source.close() }
    }
    internal var casting: Casting? = null
        private set

    // The controller may still expose the previous track's Format during a same-id replacement.
    internal fun currentTransport(id: String, index: Int): MediaItem? = playerInstance
        ?.takeIf { it.applicationLooper == android.os.Looper.myLooper() && it.currentMediaItemIndex == index }
        ?.currentMediaItem?.takeIf { it.mediaId == id }

    internal fun readyDuration(id: String, index: Int, transport: Long?): Long? {
        val item = currentTransport(id, index) ?: return null
        val extras = item.mediaMetadata.extras
        if (extras?.takeIf { it.containsKey("transportId") }?.getLong("transportId") != transport) return null
        return playerInstance?.takeIf { it.playerError == null && it.playbackState == androidx.media3.common.Player.STATE_READY }
            ?.duration?.takeIf { it > 0L }
    }

    internal fun readyInput(id: String, index: Int, token: Long): androidx.media3.common.Format? {
        val item = currentTransport(id, index) ?: return null
        if (item.mediaMetadata.extras?.getLong("transportId") != token) return null
        val engine = playerInstance ?: return null
        if (engine.playerError != null || engine.playbackState != androidx.media3.common.Player.STATE_READY) return null
        val audio = engine.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
        return (0 until audio.length).firstOrNull(audio::isTrackSelected)?.let(audio::getTrackFormat)
    }

    internal fun catalogError(id: String, index: Int, timestamp: Long): Throwable? {
        currentTransport(id, index) ?: return null
        return playerInstance?.playerError?.takeIf { it.timestampMs == timestamp }
    }

    // Session transport can strip the original exception class. Only inspect the matching live error.
    internal fun stalledState(id: String, index: Int, timestamp: Long): Int? {
        val engine = playerInstance ?: return null
        val event = engine.playerError ?: return null
        if (event.timestampMs != timestamp || engine.currentMediaItemIndex != index ||
            engine.currentMediaItem?.mediaId != id) return null
        return generateSequence<Throwable>(event) { it.cause }.take(8)
            .filterIsInstance<androidx.media3.common.util.StuckPlayerException>().firstOrNull()?.stuckType
    }

    // Edit on the same main looper as the engine so the snapshot check and both ranges are atomic
    // with respect to incoming controller commands. Keep each item's original playback configuration.
    internal fun editQueue(expected: List<String>, current: Int, removeAt: Int?): QueueUndo? =
        playerInstance?.takeIf { it.applicationLooper == android.os.Looper.myLooper() }
            ?.editQueue(expected, current, removeAt)

    internal fun restoreQueue(undo: QueueUndo): Boolean = playerInstance
        ?.takeIf { it.applicationLooper == android.os.Looper.myLooper() }?.let(undo::restore) == true

    private var transportInstance: btm.m.auraplayer.audio.FadingPlayer? = null
    private var usbAudioSink: btm.m.auraplayer.audio.usb.UsbExclusiveAudioSink? = null
    private var usbReceiver: BroadcastReceiver? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private val serviceScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    private val state by lazy { getSharedPreferences("aura.playback.queue", MODE_PRIVATE) }
    private var lastCastSave=0L
    private var bluetoothProtected=false
    private fun protectBluetooth(player:androidx.media3.common.Player) {
        val routed=player.playWhenReady && player.playbackState in listOf(androidx.media3.common.Player.STATE_READY,androidx.media3.common.Player.STATE_BUFFERING) &&
            getSystemService(AudioManager::class.java)?.let { bluetoothMediaRoute(it) }==true
        if (bluetoothProtected==routed) return
        bluetoothProtected=routed
        val cfg = (application as AuraApplication).hyperIslandLyrics.state.value
        AppJournal.activity("CAST_OUTPUT", "active=$routed btLyrics=${playbackPreferences.bluetoothLyricsEnabled} " +
            "stableTitle=${playbackPreferences.stableBluetoothTitle(cfg)} island=${cfg.enabled} lyricon=${cfg.lyricon.enabled}")
        if(routed) CastNetworkService.open(this,"bluetooth","output")
        else CastNetworkService.close("output","route_or_playback_ended")
    }
    private val activeProgress = kotlinx.coroutines.flow.MutableStateFlow(false)
    private var deadlineJob: kotlinx.coroutines.Job? = null
    private val deadlineListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "sleepDeadline" || key == null) scheduleDeadline()
    }
    private fun scheduleDeadline() {
        deadlineJob?.cancel()
        val deadline = playbackPreferences.sleepDeadline
        if (deadline > 0L) casting?.invalidateNext()
        if (deadline <= 0L) return
        deadlineJob = serviceScope.launch {
            kotlinx.coroutines.delay((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            if (deadline == playbackPreferences.sleepDeadline) {
                casting?.stop()
                transportInstance?.pause()
                playbackPreferences.sleepDeadline = 0L
            }
        }
    }
    private val playbackPreferences by lazy { PlaybackPreferences(this) }
    private var sleepTimer: PlaybackSleepTimer? = null
    internal val sleepTimerEnd: SleepTimerEnd? get() = sleepTimer?.end
    private var auraMix: AuraMixManager? = null
    private var neteaseScrobble: NeteaseScrobbleTracker? = null
    private var platformScrobble: PlatformScrobbleTracker? = null
    private var listeningProfile: ListeningProfileTracker? = null
    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        val app = application as AuraApplication
        val platformClient = btm.m.auraplayer.data.playbackHttp(this).newBuilder().addInterceptor { chain ->
            val request = chain.request()
            chain.proceed(request).also { MediaOpenTrace.capture(request, it) }
        }.build()
        val http = OkHttpDataSource.Factory(MediaOpenTrace.calls(platformClient))
        val catalogSource = catalogPlaybackSource(app, http, publicStreams)
        val cloudSource = androidx.media3.datasource.DataSource.Factory {
            PlatformAudioSource(app, http, catalogSource)
        }
        val scriptClient=btm.m.auraplayer.data.FusionScript.audioClient.newBuilder().callTimeout(0,java.util.concurrent.TimeUnit.SECONDS).build()
        val scriptHttp=ResolvingDataSource.Factory(OkHttpDataSource.Factory(MediaOpenTrace.calls(scriptClient))) { spec ->
            val fragment=spec.uri.fragment.orEmpty()
            val initialHttp=fragment.contains(";h=1")
            val redirectHttp=fragment.contains(";c=1")
            val uri=spec.uri.buildUpon().scheme(if(initialHttp) "http" else "https").fragment(null).build()
            val allowed=if(initialHttp) btm.m.auraplayer.data.FusionScript.httpMediaAllowed(uri.toString())
                else btm.m.auraplayer.data.FusionScript.httpsAllowed(uri.toString())
            if(!allowed) throw java.io.IOException("INVALID_SOURCE")
            val routeKey=spec.uri.fragment.orEmpty().substringBefore(';')
            val headers = btm.m.auraplayer.data.FusionScript.headersForRoute(routeKey).toMutableMap()
            if(redirectHttp) headers[btm.m.auraplayer.data.FusionScript.CLEAR_HTTP_HEADER]="1"
            spec.buildUpon().setUri(uri).setHttpRequestHeaders(headers).build()
        }
        val scriptSource=androidx.media3.datasource.DataSource.Factory { ReplayDataSource(app,scriptHttp) }
        val source = DefaultDataSource.Factory(this, androidx.media3.datasource.DataSource.Factory {
            ScriptRoutingSource(cloudSource.createDataSource(),scriptSource.createDataSource(),scriptHeads, ::beforePlatformOpen)
        })
        val mediaSourceFactory = DefaultMediaSourceFactory(source, AuraExtractorsFactory())
            .setLoadErrorHandlingPolicy(object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(
                    loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
                ): Long {
                    // Reopening a missing catalogue entry cannot produce a playable URL.
                    // Bound Soda retries; let other transient errors use the default policy.
                    val spec=loadErrorInfo.loadEventInfo.dataSpec.uri
                    if (loadErrorInfo.exception.noSourceAudio()) return androidx.media3.common.C.TIME_UNSET
                    if (spec.scheme=="aura" && spec.host=="catalog")
                        publicStreams.invalidate(spec.pathSegments.firstOrNull().orEmpty(), spec.lastPathSegment)
                    if (spec.scheme=="aura" && spec.host=="catalog" && spec.pathSegments.firstOrNull()=="qishui") {
                        spec.lastPathSegment?.let(btm.m.auraplayer.data.CatalogClient::forgetPublicTrack)
                        if (loadErrorInfo.errorCount >= 2) return androidx.media3.common.C.TIME_UNSET
                    }
                    val causes=generateSequence<Throwable>(loadErrorInfo.exception){it.cause}.take(10).toList()
                    if(loadErrorInfo.exception.insufficientQuality() || causes.any { it is javax.net.ssl.SSLPeerUnverifiedException ||
                        it is java.io.FileNotFoundException || it.message=="AUDIO_HOST_CERTIFICATE" } ||
                        loadErrorInfo.exception.previewAudio() != null || btm.m.auraplayer.data.definitiveMiss(loadErrorInfo.exception))
                        return androidx.media3.common.C.TIME_UNSET
                    return super.getRetryDelayMsFor(loadErrorInfo)
                }
            })
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 30_000, 1_500, 3_000)
            .setBackBuffer(0, false)
            .build()
        val renderersFactory = btm.m.auraplayer.audio.EffectsRenderersFactory(
            context = this,
            store = app.effects,
            auraSing = app.auraSing,
            onUsbSinkCreated = { usbAudioSink = it },
        )
        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setWakeMode(inputWakeMode)
            .build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), !app.effects.state.value.alwaysPlay)
            setHandleAudioBecomingNoisy(true)
            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
            setPlaybackSpeed(PlaybackPreferences(this@PlaybackService).speed)
        }
        restoreState(player)
        val savedOrder=if (state.getBoolean("shuffle",false) && state.getInt("count",0)==player.mediaItemCount)
            state.getString(QueueShuffle.KEY,null) else null
        player.setShuffleOrder(QueueShuffle.create(player.mediaItemCount,savedOrder))
        app.effects.notifyTrackChanged(trackKey(player.currentMediaItem))
        notifyAuraSingTrack(app, player)
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioSessionIdChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioSessionId: Int) {
                app.effects.audioSessionId = audioSessionId
            }
        })
        player.repeatMode = state.getInt("repeatMode", androidx.media3.common.Player.REPEAT_MODE_ALL)
            .coerceIn(androidx.media3.common.Player.REPEAT_MODE_OFF, androidx.media3.common.Player.REPEAT_MODE_ALL)
        player.shuffleModeEnabled = state.getBoolean("shuffle", false)
        sleepTimer = PlaybackSleepTimer(player) {
            auraMix?.boundaryChanged()
            casting?.invalidateNext()
        }
        auraMix = AuraMixManager(this, player, mediaSourceFactory, app.effects, app.auraMix, serviceScope)
        val scrobbleTracker = NeteaseScrobbleTracker(app).also {
            neteaseScrobble = it
            it.syncInitial(player)
        }
        val platformTracker = PlatformScrobbleTracker(app).also {
            platformScrobble = it
            it.syncInitial(player)
        }
        val profileTracker = ListeningProfileTracker(app).also {
            listeningProfile = it
            it.syncInitial(player)
        }
        val trace=PlaybackTrace()
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: androidx.media3.common.Player.PositionInfo,
                newPosition: androidx.media3.common.Player.PositionInfo,
                reason: Int,
            ) {
                val old=oldPosition.mediaItem
                val next=newPosition.mediaItem
                val automatic=reason==androidx.media3.common.Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                if(old!=null && (automatic || old.mediaId!=next?.mediaId)) {
                    app.history.rememberPosition(old.mediaId,oldPosition.positionMs,old.mediaMetadata.durationMs?:0L,automatic)
                    if(!automatic && next!=null && newPosition.positionMs==0L && reason==androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) {
                        val point=app.history.resume(next.mediaId,next.mediaMetadata.durationMs?:0L)
                        if(point>0L) android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if(playerInstance===player && player.currentMediaItem?.mediaId==next.mediaId && player.currentMediaItemIndex==newPosition.mediaItemIndex && player.currentPosition<1000L) player.seekTo(point)
                        }
                    }
                }
                if (automatic) {
                    scrobbleTracker.onAutoTransition(player)
                    platformTracker.onAutoTransition(player)
                    profileTracker.onAutoTransition(player)
                } else {
                    app.auraSing.notifyPositionDiscontinuity(newPosition.positionMs.coerceAtLeast(0L))
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?,reason:Int) {
                gapFill?.cancel()
                trace.transition(reason)
                serviceInputs?.transition(reason==Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
            }
            override fun onTimelineChanged(timeline:androidx.media3.common.Timeline,reason:Int) {
                if(reason==Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    shuffleOrderChanged=true
                    serviceInputs?.changed()
                }
            }
            override fun onIsPlayingChanged(isPlaying:Boolean) { serviceInputs?.progress() }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                serviceScope.launch {
                    kotlinx.coroutines.yield()
                    if (player.playerError !== error || playerInstance !== player) return@launch
                    if (owner() == null && casting?.remoteActive != true && serviceInputs?.recover() == true) return@launch
                    finishWidgetStart()
                }
            }
            override fun onEvents(player: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) {
                trace.record(player,events,casting?.remoteActive==true)
                if (player.playbackState == Player.STATE_READY && player.playerError == null &&
                    events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_IS_LOADING_CHANGED,Player.EVENT_POSITION_DISCONTINUITY)) {
                    val current=player.currentMediaItem
                    val uri=current?.localConfiguration?.uri
                    val group=player.currentTracks.groups.firstOrNull { it.type==C.TRACK_TYPE_AUDIO && it.isSelected }
                    val format=group?.let { g -> (0 until g.length).firstOrNull(g::isTrackSelected)?.let(g::getTrackFormat) }
                    if (current!=null && uri!=null && format!=null && format.drmInitData==null && format.cryptoType==C.CRYPTO_TYPE_NONE) {
                        val expected=btm.m.auraplayer.data.AudioPrefixDuration.expected(current.localConfiguration?.customCacheKey)
                            .takeIf { it>0 } ?: current.mediaMetadata.durationMs ?: 0L
                        val confirm=ReplayCache.confirmation(uri,expected,player.duration,
                            AudioDetails().withFormat(format))
                        if (confirm!=null) {
                            val atEnd=!player.isLoading && player.duration>0 && player.bufferedPosition>=player.duration-800L
                            val saved=serviceScope.launch(Dispatchers.IO) { confirm(app) }
                            if(atEnd && gapFill?.isActive!=true)gapFill=serviceScope.launch {
                                saved.join()
                                delay(350L)
                                if(playerInstance!==player || player.currentMediaItem?.localConfiguration?.uri!=uri ||
                                    player.playerError!=null || player.playbackState!=Player.STATE_READY)return@launch
                                try {
                                    kotlinx.coroutines.withTimeoutOrNull(30000L) {
                                        kotlinx.coroutines.runInterruptible(Dispatchers.IO) { ReplayCache.completeGaps(app,uri) }
                                    }
                                } catch(e:kotlinx.coroutines.CancellationException){throw e}
                                  catch(e:Exception){ AppJournal.activity("AUDIO_CACHE","seek incomplete=${e.javaClass.simpleName}") }
                            }
                        }
                    }
                }
                if (events.containsAny(
                        androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION,
                        androidx.media3.common.Player.EVENT_TIMELINE_CHANGED,
                        androidx.media3.common.Player.EVENT_REPEAT_MODE_CHANGED,
                        androidx.media3.common.Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) refreshNextPlatform()
                if(events.contains(androidx.media3.common.Player.EVENT_PLAYBACK_STATE_CHANGED))
                    AppJournal.record(AppEvent.PLAYBACK_STATE,number=player.playbackState)
                if(events.contains(androidx.media3.common.Player.EVENT_IS_PLAYING_CHANGED))
                    AppJournal.record(AppEvent.PLAYBACK_ACTIVE,number=if(player.isPlaying)1 else 0)
                if(events.contains(androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY))
                    AppJournal.record(AppEvent.PLAYBACK_POSITION,number=player.currentPosition.toInt())
                if(events.contains(androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION))
                    AppJournal.record(AppEvent.PLAYBACK_ITEM,number=player.currentMediaItemIndex)
                if (events.contains(androidx.media3.common.Player.EVENT_IS_PLAYING_CHANGED)) {
                    val route=getSystemService(AudioManager::class.java)?.let { bluetoothMediaRoute(it) }
                    AppJournal.activity("CAST_OUTPUT","bluetooth=$route local=${player.isPlaying}")
                }
                casting?.onPlayerEvent()
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_AUDIO_ATTRIBUTES_CHANGED)) protectBluetooth(player)
                if (events.contains(androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                    recordedMediaId=null
                    syncMediaButtonPreferences(force = true)
                    app.effects.notifyTrackChanged(trackKey(player.currentMediaItem))
                    notifyAuraSingTrack(app, player)
                    scrobbleTracker.onMediaItemTransition(player)
                    platformTracker.onMediaItemTransition(player)
                    profileTracker.onMediaItemTransition(player)
                    updateSessionLyrics(player)
                } else if (events.containsAny(
                        androidx.media3.common.Player.EVENT_IS_PLAYING_CHANGED,
                        androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY,
                        androidx.media3.common.Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                    )) {
                    refreshBluetoothLyrics()
                }
                if (events.containsAny(
                        androidx.media3.common.Player.EVENT_PLAYBACK_STATE_CHANGED,
                        androidx.media3.common.Player.EVENT_IS_PLAYING_CHANGED,
                    )) {
                    activeProgress.value = player.isPlaying
                    scrobbleTracker.onPlaybackStateChanged(player)
                    platformTracker.onPlaybackStateChanged(player)
                    profileTracker.onPlaybackStateChanged(player)
                }
                if(player.playbackState==androidx.media3.common.Player.STATE_ENDED && events.contains(androidx.media3.common.Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                    player.currentMediaItem?.let { app.history.rememberPosition(it.mediaId,0L,0L,true) }
                }
                if (player.isPlaying) player.currentMediaItem?.let { item ->
                    if(item.mediaId!=recordedMediaId) {
                        recordedMediaId=item.mediaId
                        app.history.rememberPlayed(mediaItemToSong(item))
                    }
                }
                // Volume ramps must not serialize the entire queue on every animation frame.
                if (events.containsAny(
                        androidx.media3.common.Player.EVENT_TIMELINE_CHANGED,
                        androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION,
                        androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY,
                        androidx.media3.common.Player.EVENT_PLAYBACK_STATE_CHANGED,
                        androidx.media3.common.Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        androidx.media3.common.Player.EVENT_MEDIA_METADATA_CHANGED,
                        androidx.media3.common.Player.EVENT_REPEAT_MODE_CHANGED,
                        androidx.media3.common.Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    )) {
                    saveState(player, events.contains(androidx.media3.common.Player.EVENT_TIMELINE_CHANGED))
                    WidgetUpdateCoordinator.requestUpdate(this@PlaybackService)
                    app.cutoutRingController.notifyPlaybackChanged()
                    app.floatingLyricsController.notifyPlaybackChanged()
                    app.hyperIslandLyricsController.notifyPlaybackChanged()
                    if (events.containsAny(
                            androidx.media3.common.Player.EVENT_TIMELINE_CHANGED,
                            androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION,
                            androidx.media3.common.Player.EVENT_MEDIA_METADATA_CHANGED,
                        )) scheduleArtworkRefresh()
                }
            }
        })
        val activity = sessionEntrance()
        val transport = btm.m.auraplayer.audio.FadingPlayer(player, app.effects, serviceScope)
        playerInstance = player
        getSharedPreferences("aura.library", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(favoritesListener)
        transportInstance = transport
        val bitmapLoader = AuraMediaBitmapLoader(this, DataSourceBitmapLoader(this)).also { artworkLoader=it }
        val initialLyricsActive = app.floatingLyricsController.isEffectivelyActive()
        lastAppliedLyricsButtonActive = initialLyricsActive
        val sessionCallback = object : MediaLibrarySession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): MediaSession.ConnectionResult {
                // Limit library browsing, queue writes and account changes to our app or trusted media controls.
                val sessionCommands = (if (isTrustedMediaController(controller))
                    MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                    else MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS)
                    .buildUpon()
                    .add(FLOATING_LYRICS_COMMAND)
                    .apply { if (isTrustedMediaController(controller)) add(SAVE_LOCAL) }
                    .build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCommands)
                    .build()
            }

            // Platform media controls may submit an absolute rating instead of our toggle action.
            override fun onSetRating(session:MediaSession, controller:MediaSession.ControllerInfo,
                rating:androidx.media3.common.Rating):ListenableFuture<SessionResult> =
                onSetRating(session,controller,session.player.currentMediaItem?.mediaId.orEmpty(),rating)

            override fun onSetRating(session:MediaSession, controller:MediaSession.ControllerInfo,
                mediaId:String,rating:androidx.media3.common.Rating):ListenableFuture<SessionResult> {
                val item=session.player.currentMediaItem
                val target=when(rating) {
                    is androidx.media3.common.HeartRating -> rating.isRated && rating.isHeart
                    is androidx.media3.common.ThumbRating -> rating.isRated && rating.isThumbsUp
                    else -> null
                }
                // Legacy controllers may omit the media id. Only trusted callers may rate the current track.
                if(!rating.isRated || !isTrustedMediaController(controller) || item==null || target==null || (mediaId.isNotBlank() && mediaId!=item.mediaId))
                    return Futures.immediateFuture(SessionResult(androidx.media3.session.SessionError.ERROR_NOT_SUPPORTED))
                val song=mediaItemToSong(item)
                // Publish the requested heart state right away instead of waiting for the provider
                // round-trip or the async preference listener: the system media control (atom island)
                // must flip immediately and never keep showing the previous value.
                sessionLyricsPlayer?.publishFavorite(item.mediaId, target, force = true)
                app.history.requestFavorite(song,target)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: android.os.Bundle,
            ): ListenableFuture<SessionResult> {
                if (customCommand.customAction == SAVE_LOCAL.customAction && isTrustedMediaController(controller)) {
                    handleWidgetAction(Intent(WidgetActionReceiver.ACTION_TOGGLE_FAVORITE))
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                if (customCommand.customAction == ACTION_TOGGLE_FLOATING_LYRICS) {
                    app.floatingLyricsController.toggleFromMediaControl()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                return super.onCustomCommand(session, controller, customCommand, args)
            }

            // ── 原子随身听浏览树（vivo 三个固定 parentId） ──
            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                controller: MediaSession.ControllerInfo,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<MediaItem>> =
                Futures.immediateFuture(LibraryResult.ofItem(rootLibraryItem(), params))

            override fun onGetItem(
                session: MediaLibrarySession,
                controller: MediaSession.ControllerInfo,
                mediaId: String,
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val item = when (mediaId) {
                    ATOM_ROOT_ID -> rootLibraryItem()
                    ATOM_CURRENT_LIST -> folderItem(mediaId, "当前播放")
                    ATOM_FAVORITE_LIST -> folderItem(mediaId, "喜欢")
                    ATOM_LOCAL_LIST -> folderItem(mediaId, "本地音乐")
                    else -> atomResolveSong(mediaId)?.let { atomMediaItem(it) }
                }
                return Futures.immediateFuture(
                    if (item != null) LibraryResult.ofItem(item, null)
                    else LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE)
                )
            }

            override fun onGetChildren(
                session: MediaLibrarySession,
                controller: MediaSession.ControllerInfo,
                parentId: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                val paged = when (parentId) {
                    ATOM_ROOT_ID -> atomPage(listOf(
                        folderItem(ATOM_CURRENT_LIST, "当前播放"),
                        folderItem(ATOM_FAVORITE_LIST, "喜欢"),
                        folderItem(ATOM_LOCAL_LIST, "本地音乐"),
                    ), page, pageSize)
                    ATOM_CURRENT_LIST -> atomPage(atomCurrentSongs(),page,pageSize).map(::atomMediaItem)
                    ATOM_FAVORITE_LIST -> atomPage(atomFavoriteSongs(),page,pageSize).map(::atomMediaItem)
                    ATOM_LOCAL_LIST -> atomPage(atomLocalSongs(),page,pageSize).map(::atomMediaItem)
                    else -> emptyList()
                }
                return Futures.immediateFuture(
                    LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
                )
            }

            override fun onSubscribe(
                session: MediaLibrarySession,
                controller: MediaSession.ControllerInfo,
                parentId: String,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<Void>> {
                val count = when (parentId) {
                    ATOM_CURRENT_LIST -> atomCurrentSongs().size
                    ATOM_FAVORITE_LIST -> atomFavoriteSongs().size
                    ATOM_LOCAL_LIST -> atomLocalSongs().size
                    else -> 0
                }
                runCatching { session.notifyChildrenChanged(controller, parentId, count, params) }
                return Futures.immediateFuture(LibraryResult.ofVoid(params))
            }

            override fun onUnsubscribe(
                session: MediaLibrarySession,
                controller: MediaSession.ControllerInfo,
                parentId: String,
            ): ListenableFuture<LibraryResult<Void>> =
                Futures.immediateFuture(LibraryResult.ofVoid())

            // 列表点歌：legacy onPlayFromMediaId 只给 mediaId，必须在此还原完整 MediaItem
            override fun onAddMediaItems(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: List<MediaItem>,
            ): ListenableFuture<List<MediaItem>> {
                if (!isTrustedMediaController(controller))
                    return Futures.immediateFuture(emptyList<MediaItem>())
                val resolved = mediaItems.mapNotNull { item ->
                    if (controller.packageName == packageName && item.localConfiguration != null) item else resolveLibraryMediaItem(item.mediaId)
                }
                return Futures.immediateFuture(resolved)
            }
        }
        serviceInputs = ServiceInputs(app,player,transport,serviceScope,::mediaItemToSong,
            { owner()==null && casting?.selected!=true && playerInstance===player },::newSeparationSource,::finishWidgetStart)
        refreshNextPlatform()
        val sessionPlayer = SessionLyricsPlayer(transport).also { controls ->
            controls.localPlay = ::mediaPlay
            controls.localSeek = ::mediaSeek
            controls.deferPrepare = {
                externalCommand() && (serviceInputs?.requested == true ||
                    player.currentMediaItem?.let { serviceInputs?.prefers(it) } == true)
            }
        }
        sessionLyricsPlayer = sessionPlayer
        session = MediaLibrarySession.Builder(this, sessionPlayer, sessionCallback)
            // The default three-second heartbeat also republishes an unchanged framework
            // PlaybackState to external lyric observers. On HyperOS let them advance the
            // timestamped position locally. Seeks, speed and real state changes still dispatch.
            .setPeriodicPositionUpdateEnabled(!btm.m.auraplayer.data.DeviceProfile.isHyperOs)
            .setSessionActivity(activity)
            .setBitmapLoader(bitmapLoader)
            // 只设 mediaButtonPreferences：media3 内部会派生含预定义自定义命令的 customLayout，
            // 额外调用 setCustomLayout(裸按钮) 会覆盖派生布局，导致 legacy 通道丢失收藏按钮。
            .setMediaButtonPreferences(buildMediaButtonPreferences(initialLyricsActive))
            .build()
        syncMediaButtonPreferences(force=true)
        nextScriptFactory = androidx.media3.datasource.DataSource.Factory {
            ReplayDataSource(app,scriptHttp,publish=false)
        }
        // Both the next-song prefetch and the separator use this reader. Neither owns the
        // current player's quality or preview status, even when a queue repeats the same song.
        nextWarmSource = androidx.media3.datasource.DataSource.Factory {
            PlatformAudioSource(app, http, catalogSource, publishPlayback = false)
        }
        upgradeSource = androidx.media3.datasource.DataSource.Factory {
            PlatformAudioSource(app,http,catalogSource,publishPlayback=false,requireFullStream=true)
        }
        casting = Casting(player,source,serviceScope,applicationContext) {
            val boundary = sleepTimer?.end != null && player.pauseAtEndOfMediaItems
            if (boundary) sleepTimer?.cancel()
            boundary
        }
        casting?.canStageNext = { !player.pauseAtEndOfMediaItems && playbackPreferences.sleepDeadline <= 0L }
        casting?.onSelection = { index, action -> owner()?.castSelection(index,action) }
        casting?.preferInput = { serviceInputs?.prefers(it)==true }
        casting?.chooseInput = { serviceInputs?.castItem(it) }
        sessionPlayer.dlna = casting
        casting?.onClockChanged = { changed ->
            sessionPlayer.refreshCast()
            val now=android.os.SystemClock.elapsedRealtime()
            val cast=casting
            if(cast!=null && cast.remoteActive && cast.clock?.preparing==false && !cast.state.value.busy &&
                (changed || now-lastCastSave>=5000L) && player.currentMediaItemIndex==state.getInt("index",-1)) {
                val position=cast.state.value.position.coerceAtLeast(0)
                state.edit().putLong("position",position).putBoolean("playing",false).apply()
                lastCastSave=now
            }
            if (changed) {
                AppJournal.activity(if(casting?.screenAddress.isNullOrEmpty())"DLNA_SESSION" else "CAST_SESSION", "remote=${casting?.clock?.playing} local=${player.isPlaying} session=${sessionPlayer.isPlaying} island=${currentFloatingLyricsPlayback()?.isPlaying} lyricon=${app.lyriconProviderController.connection.value.name}")
                app.cutoutRingController.notifyPlaybackChanged()
                app.floatingLyricsController.notifyPlaybackChanged()
                app.hyperIslandLyricsController.notifyPlaybackChanged()
                WidgetUpdateCoordinator.requestUpdate(this)
            }
        }
        val audioManager = getSystemService(AudioManager::class.java)
        bluetoothLyrics = audioManager?.let { manager ->
            BluetoothLyrics(
                player, sessionPlayer, { bluetoothMediaRoute(manager) }, serviceScope,
                isEnabled = { playbackPreferences.bluetoothLyricsEnabled },
                isTitleStable = { playbackPreferences.stableBluetoothTitle(app.hyperIslandLyrics.state.value) },
                isUsbExclusiveActive = { app.effects.isUsbExclusiveActive },
            )
        }
        serviceScope.launch {
            var stable = playbackPreferences.stableBluetoothTitle(app.hyperIslandLyrics.state.value)
            app.hyperIslandLyrics.state.collect { config ->
                val next = playbackPreferences.stableBluetoothTitle(config)
                if (next != stable) {
                    stable = next
                    bluetoothLyrics?.refresh()
                }
            }
        }
        updateSessionLyrics(player)
        app.floatingLyricsController.notifyPlaybackChanged()
        app.hyperIslandLyricsController.notifyPlaybackChanged()
        WidgetUpdateCoordinator.requestUpdate(this)
        getSharedPreferences("aura.playback", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(deadlineListener)
        scheduleDeadline()
        activeProgress.value = player.isPlaying
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        if (app.effects.usbExclusiveEnabled) {
                            val usbDev = btm.m.auraplayer.audio.usb.UsbAudioDevice.getInstance(this@PlaybackService)
                            val audioDev = usbDev.findUsbAudioDevice()
                            if (audioDev != null && !usbDev.hasPermission(audioDev)) {
                                AppJournal.activity("PERMISSION", "USB_AUDIO request source=service_attach")
                                usbDev.requestPermission(audioDev) {
                                    AppJournal.activity("PERMISSION", "USB_AUDIO callback source=service_attach")
                                    usbAudioSink?.onUsbAttached() ?: app.effects.refreshUsbStatus()
                                }
                            } else {
                                usbAudioSink?.onUsbAttached() ?: app.effects.refreshUsbStatus()
                            }
                        }
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        val detached = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        usbAudioSink?.onUsbDetached(detached) ?: app.effects.refreshUsbStatus()
                    }
                }
            }
        }
        usbReceiver = receiver
        registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            Context.RECEIVER_EXPORTED,
        )
        val deviceCb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                AppJournal.activity("CAST_OUTPUT","added=${addedDevices.map { it.type }} bluetooth=${audioManager?.let { bluetoothMediaRoute(it) }}")
                protectBluetooth(player)
                val hasUsb = addedDevices.any {
                    it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                if (hasUsb && app.effects.usbExclusiveEnabled) {
                    val usbDev = btm.m.auraplayer.audio.usb.UsbAudioDevice.getInstance(this@PlaybackService)
                    val audioDev = usbDev.findUsbAudioDevice()
                    if (audioDev != null && !usbDev.hasPermission(audioDev)) {
                        AppJournal.activity("PERMISSION", "USB_AUDIO request source=service_device")
                        usbDev.requestPermission(audioDev) {
                            AppJournal.activity("PERMISSION", "USB_AUDIO callback source=service_device")
                            usbAudioSink?.onUsbAttached() ?: app.effects.refreshUsbStatus()
                        }
                    } else {
                        usbAudioSink?.onUsbAttached() ?: app.effects.refreshUsbStatus()
                    }
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                AppJournal.activity("CAST_OUTPUT","removed=${removedDevices.map { it.type }} bluetooth=${audioManager?.let { bluetoothMediaRoute(it) }}")
                protectBluetooth(player)
                val hasUsb = removedDevices.any {
                    it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                if (hasUsb && btm.m.auraplayer.audio.usb.UsbAudioDevice.getInstance(this@PlaybackService).findUsbAudioDevice() == null) {
                    // Only treat as physical removal when UsbManager also reports no USB audio device.
                    usbAudioSink?.onUsbDetached(null) ?: app.effects.refreshUsbStatus()
                }
            }
        }
        audioDeviceCallback = deviceCb
        audioManager?.registerAudioDeviceCallback(deviceCb, android.os.Handler(android.os.Looper.getMainLooper()))
        serviceScope.launch {
            var previousAlways = app.effects.state.value.alwaysPlay
            var previousUsbExclusive = app.effects.state.value.usbExclusive
            var previousUsbBufferMs = app.effects.state.value.usbBufferMs
            var previousUsbLockFixed = app.effects.state.value.usbLockFixedFormat
            var previousUsbVolume = app.effects.state.value.usbVolume
            app.effects.state.collect { settings ->
                if (settings.alwaysPlay != previousAlways) {
                    previousAlways = settings.alwaysPlay
                    player.setAudioAttributes(player.audioAttributes, !settings.alwaysPlay)
                }
                if (settings.usbExclusive != previousUsbExclusive) {
                    previousUsbExclusive = settings.usbExclusive
                    usbAudioSink?.onExclusiveToggled(settings.usbExclusive)
                }
                if (settings.usbBufferMs != previousUsbBufferMs || settings.usbLockFixedFormat != previousUsbLockFixed) {
                    previousUsbBufferMs = settings.usbBufferMs
                    previousUsbLockFixed = settings.usbLockFixedFormat
                    usbAudioSink?.onUsbTuningChanged()
                }
                if (settings.usbVolume != previousUsbVolume) {
                    previousUsbVolume = settings.usbVolume
                    usbAudioSink?.onUsbVolumeChanged(settings.usbVolume)
                }
            }
        }
        serviceScope.launch {
            app.visualChanges.collect { visible ->
                if (!visible) artworkRefreshJob?.cancel()
                else if (player.currentMediaItem != null) scheduleArtworkRefresh()
            }
        }
        serviceScope.launch {
            activeProgress.collectLatest { playing ->
                if (!playing) return@collectLatest
                var lastCheckpoint = android.os.SystemClock.elapsedRealtime()
                var lastWidget = lastCheckpoint
                while (player.isPlaying) {
                    // Trackers use elapsed time and receive pause/seek/transition events.
                    // Coalesce their watchdog with the position checkpoint off screen.
                    kotlinx.coroutines.delay(if (app.visualForeground) 500L else 5000L)
                    if (!player.isPlaying) break
                    scrobbleTracker.onTick(player)
                    platformTracker.onTick(player)
                    profileTracker.onTick(player)
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastCheckpoint >= 10_000L) {
                        val interval=now-lastCheckpoint
                        lastCheckpoint = now
                        protectBluetooth(player)
                        if(bluetoothProtected || interval>16000L) AppJournal.activity(if(interval>16000L)"CAST_GAP" else "CAST_OUTPUT",
                            "mode=local bluetooth=$bluetoothProtected ms=${player.currentPosition} intervalMs=$interval playing=${player.isPlaying}")
                        state.edit().putLong("position", player.currentPosition.coerceAtLeast(0L)).apply()
                    }
                    if (now - lastWidget >= 15_000L) {
                        lastWidget = now
                        if (app.desktopWidget.current.showProgress && app.desktopWidget.current.periodicProgressRefresh &&
                            WidgetUpdateCoordinator.hasActiveWidgets(this@PlaybackService)) {
                            WidgetUpdateCoordinator.requestUpdate(this@PlaybackService)
                        }
                    }
                }
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        val action = intent?.action
        if (action in WidgetActionReceiver.SUPPORTED_ACTIONS) {
            if ((playerInstance?.mediaItemCount ?: 0) <= 0) {
                ensureFallbackForegroundAndStop()
            } else {
                // The first script can legitimately take longer than the Android foreground deadline.
                val bootstrap = !isPlaybackOngoing && playerInstance?.playWhenReady != true
                if (bootstrap) beginWidgetStart()
                handleWidgetAction(intent, forcePlayOnColdStart = true)
                if (bootstrap && serviceInputs?.requested != true && playerInstance?.playWhenReady != true &&
                    owner() == null) finishWidgetStart()
            }
        }
        return result
    }

    // Leave SystemUI in charge of notification taps. A lock-screen session entry is an
    // explicit, immutable intent to a private, playback-only activity in a separate task.
    private fun sessionEntrance(): PendingIntent {
        val special = (application as AuraApplication).surfaceSettings.screen.value.enabled
        val target = if (special) Intent(this, btm.m.auraplayer.LockScreenPlayerActivity::class.java)
            else Intent(this, MainActivity::class.java)
        return PendingIntent.getActivity(this, if (special) 65 else 1, target
            .setAction(MainActivity.ACTION_MEDIA_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    internal fun refreshSessionEntrance() { session?.setSessionActivity(sessionEntrance()) }

    internal fun surfaceMode():Int = playerInstance?.queueMode() ?: LIST_LOOP
    internal fun surfaceDevice():String = casting?.takeIf { it.remoteActive }?.state?.value?.device.orEmpty()
    internal fun surfaceAlive():Boolean = visiblePlayer()?.let {
        it.currentMediaItem != null && (casting?.remoteActive == true || it.playbackState != Player.STATE_ENDED &&
            (it.playbackState != Player.STATE_IDLE || it.playWhenReady))
    } == true

    /** A drag may have started on a different queue item. Never seek its replacement. */
    internal fun surfaceSeek(key:String, fraction:Float) {
        val p=visiblePlayer() ?: return
        val at=btm.m.auraplayer.ui.SurfacePolicy.seek(p.duration, fraction, p.currentMediaItem?.mediaId, key) ?: return
        val remote=casting?.takeIf { it.remoteActive }
        if (remote == null && !p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return
        (application as AuraApplication).floatingLyricsController.surfaces.seekSent(key,at)
        if (remote != null) remote.sessionSeek(at) else p.seekTo(at)
    }

    private fun visiblePlayer(): androidx.media3.common.Player? =
        if (casting?.remoteActive == true) sessionLyricsPlayer else playerInstance

    internal fun currentWidgetSnapshot(): WidgetPlaybackSnapshot? {
        val player = visiblePlayer() ?: return null
        val playRequested = casting?.clock?.playing ?: transportInstance?.isPlayRequested ?: player.playWhenReady
        return WidgetPlaybackState.fromLivePlayer(this, player, playRequested)
    }

    internal fun currentCutoutRingPlayback(): btm.m.auraplayer.ui.CutoutRingPlaybackSnapshot? {
        val player = visiblePlayer() ?: return null
        val item = player.currentMediaItem ?: return null
        val playRequested = casting?.clock?.playing ?: transportInstance?.isPlayRequested ?: player.playWhenReady
        return btm.m.auraplayer.ui.CutoutRingPlaybackSnapshot(
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.takeIf { it > 0L } ?: 0L,
            isPlaying = player.isPlaying || (playRequested && player.playbackState == androidx.media3.common.Player.STATE_BUFFERING),
            playbackSpeed = player.playbackParameters.speed,
            artworkUri = item.mediaMetadata.artworkUri?.toString(),
        )
    }

    internal fun currentFloatingLyricsPlayback(): btm.m.auraplayer.ui.FloatingLyricsPlaybackSnapshot? {
        val player = visiblePlayer() ?: return null
        val item = player.currentMediaItem ?: return null
        val playRequested = casting?.clock?.playing ?: transportInstance?.isPlayRequested ?: player.playWhenReady
        return btm.m.auraplayer.ui.FloatingLyricsPlaybackSnapshot(
            song = mediaItemToSong(item),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.takeIf { it > 0L } ?: 0L,
            isPlaying = player.isPlaying || (playRequested && player.playbackState == androidx.media3.common.Player.STATE_BUFFERING),
            playbackSpeed = player.playbackParameters.speed,
        )
    }

    internal fun syncMediaButtonPreferences(force: Boolean = false) {
        val activeSession = session ?: return
        val app = application as? AuraApplication ?: return
        val active = app.floatingLyricsController.isEffectivelyActive()
        if (!force && lastAppliedLyricsButtonActive == active) return
        lastAppliedLyricsButtonActive = active
        serviceScope.launch {
            runCatching {
                val item=playerInstance?.currentMediaItem
                sessionLyricsPlayer?.publishFavorite(item?.mediaId,item!=null && app.history.mediaFavorite(mediaItemToSong(item)), force)
                val buttons=buildMediaButtonPreferences(active)
                // 只调 setMediaButtonPreferences（内部派生带预定义自定义命令的 customLayout）；
                // 再调 setCustomLayout(裸 40010 按钮) 会让 legacy PlaybackState 失去收藏按钮。
                activeSession.setMediaButtonPreferences(buttons)
                val snapshot = atomFavoriteSongs()
                if (snapshot != lastFavoriteSnapshot) {
                    lastFavoriteSnapshot = snapshot
                    val favoriteCount = snapshot.size
                    activeSession.notifyChildrenChanged(ATOM_FAVORITE_LIST, favoriteCount, null)
                }
            }
        }
    }

    private fun buildMediaButtonPreferences(lyricsActive: Boolean): List<CommandButton> {
        val saved = playerInstance?.currentMediaItem?.let { item ->
            (application as AuraApplication).history.mediaFavorite(mediaItemToSong(item))
        } == true
        val iconRes = if (lyricsActive) R.drawable.ic_media_lyrics_on else R.drawable.ic_media_lyrics_off
        val label = if (lyricsActive) {
            tr("floating_lyrics_action_turn_off", "关闭悬浮歌词")
        } else {
            tr("floating_lyrics_action_turn_on", "开启悬浮歌词")
        }
        return listOf(
            CommandButton.Builder(if(saved) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                .setCustomIconResId(if(saved) R.drawable.ic_sonora_favorite_on else R.drawable.ic_sonora_favorite_off)
                .setDisplayName(if (saved) "取消收藏" else "收藏")
                // 40010 必须携带 Rating 参数（media3 1.9.0 的 canExecuteAction 约束），否则按钮会被过滤掉。
                .setSessionCommand(
                    SessionCommand(SessionCommand.COMMAND_CODE_SESSION_SET_RATING),
                    HeartRating(!saved),
                )
                .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .build(),
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(iconRes)
                .setDisplayName(label)
                .setSessionCommand(FLOATING_LYRICS_COMMAND)
                .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .build(),
        )
    }

    private fun mediaItemToSong(item: MediaItem): Song {
        val md = item.mediaMetadata
        val cloud = item.mediaId.startsWith("cloud:")
        val isQq = item.mediaId.startsWith("cloud:qq:")
        val itemUri = item.localConfiguration?.uri
        val cleanUri = when {
            !cloud -> item.mediaId.removePrefix("local:")
            btm.m.auraplayer.data.catalogUriFromKey(item.mediaId) != null -> md.extras?.getString("catalogUri") ?: btm.m.auraplayer.data.catalogUriFromKey(item.mediaId)!!
            md.extras?.getString("restartUri")?.startsWith("aura://")==true -> md.extras!!.getString("restartUri")!!.substringBefore('?')
            itemUri != null && itemUri.scheme == "aura" -> itemUri.buildUpon().clearQuery().build().toString()
            isQq -> md.extras?.getString("restartUri")?.substringBefore('?')?.takeIf { it.startsWith("aura://qqmusic/") }
                ?: "aura://qqmusic/${item.mediaId.removePrefix("cloud:qq:")}"
            else -> "aura://netease/${item.mediaId.removePrefix("cloud:")}"
        }
        val numericId = item.mediaId.removePrefix("cloud:qq:").removePrefix("cloud:").toLongOrNull()
            ?: item.mediaId.hashCode().toLong()
        return Song(
            id = md.extras?.getLong("catalogId", numericId) ?: numericId,
            vip = md.extras?.getBoolean("catalogVip") == true,
            title = md.title?.toString().orEmpty(),
            artist = md.artist?.toString().orEmpty(),
            album = md.albumTitle?.toString().orEmpty(),
            albumId = md.extras?.getLong("albumId") ?: 0L,
            artistId = md.extras?.getLong("artistId") ?: 0L,
            duration = md.durationMs ?: 0L,
            uri = cleanUri,
            artwork = md.artworkUri?.toString().orEmpty(),
            cloud = cloud,
            artists = decodeSongArtists(md.extras?.getString("artists")),
            provider = if (isQq) PROVIDER_QQ else md.extras?.getString("provider") ?: cleanUri.substringAfter("aura://catalog/", "").substringBefore('/'),
            albumRemoteId = md.extras?.getString("albumRemoteId").orEmpty(),
        )
    }

    private var serviceInputs: ServiceInputs? = null

    private fun selectLocal(index: Int, force: Boolean, at: Long = 0L, action:QueueAction=QueueAction.PICK): Boolean {
        val player = playerInstance ?: return false
        if (index !in 0 until player.mediaItemCount || casting?.remoteActive == true) return false
        val play = force || player.playWhenReady || serviceInputs?.requested == true
        if (owner()?.serviceSelect(index, play, at, action) == true) {
            serviceInputs?.cancel()
            return true
        }
        return serviceInputs?.select(index, at, play, action) == true
    }

    private fun playLocal(force: Boolean): Boolean {
        val player = playerInstance ?: return false
        val transport = transportInstance ?: return false
        if (casting?.remoteActive == true || player.currentMediaItem == null) return false
        if (serviceInputs?.requested == true) {
            if (!force) { serviceInputs?.cancel(); transport.pause(); finishWidgetStart() }
            return true
        }
        if (owner()?.serviceToggle(force) == true) return true
        when {
            !force && transport.isPlayRequested -> transport.pause()
            player.playbackState == Player.STATE_ENDED -> return selectLocal(player.replayIndex(), true)
            player.playbackState == Player.STATE_IDLE || player.playerError != null ->
                return selectLocal(player.currentMediaItemIndex, true, player.currentPosition, QueueAction.RETRY)
            else -> transport.play()
        }
        return true
    }

    private fun previousLocal(force: Boolean, native: Boolean): Boolean {
        val player = playerInstance ?: return false
        val index = player.previousMediaItemIndex
        return if (index >= 0 && (!native || player.currentPosition <= player.maxSeekToPreviousPosition))
            selectLocal(index, force, action=QueueAction.PREVIOUS)
        else {
            player.seekTo(0L)
            if (force) playLocal(true)
            true
        }
    }

    private fun externalCommand(): Boolean {
        if (casting?.remoteActive == true) return false
        val request = session?.controllerForCurrentRequest
        // Commands issued by the app's own controller have already passed through the queue owner.
        return if (request != null) request.packageName != packageName ||
            session?.isMediaNotificationController(request) == true else owner() == null
    }

    private fun mediaSeek(index: Int, at: Long, command: Int): Boolean {
        val player = playerInstance ?: return false
        if(casting?.remoteActive==true && index!=player.currentMediaItemIndex) {
            when(command) {
                Player.COMMAND_SEEK_TO_NEXT,Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                    owner()?.castSelection(index,QueueAction.NEXT)
                Player.COMMAND_SEEK_TO_PREVIOUS,Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                    owner()?.castSelection(index,QueueAction.PREVIOUS)
            }
        }
        if (!externalCommand()) return false
        return when (command) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                selectLocal(player.nextMediaItemIndex, false, action=QueueAction.NEXT)
            Player.COMMAND_SEEK_TO_PREVIOUS -> previousLocal(false,
                (application as AuraApplication).effects.state.value.nativePreviousBehavior)
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> selectLocal(player.previousMediaItemIndex, false, action=QueueAction.PREVIOUS)
            Player.COMMAND_SEEK_TO_MEDIA_ITEM -> index != player.currentMediaItemIndex &&
                selectLocal(index, false, at.coerceAtLeast(0L))
            else -> false
        }
    }

    private fun mediaPlay(play: Boolean): Boolean {
        if (!externalCommand()) return false
        if (!play) {
            if (serviceInputs?.requested == true) {
                serviceInputs?.cancel()
                transportInstance?.pause()
                finishWidgetStart()
                return true
            }
            return owner()?.cancelPendingServicePlay() == true
        }
        val player = playerInstance ?: return false
        return (serviceInputs?.requested == true || player.playbackState == Player.STATE_IDLE ||
            player.playbackState == Player.STATE_ENDED || player.playerError != null) && playLocal(true)
    }

    internal fun handleWidgetAction(intent: Intent?, forcePlayOnColdStart: Boolean = false) {
        val player = playerInstance ?: return
        val transport = transportInstance ?: return
        when (intent?.action) {
            WidgetActionReceiver.ACTION_PLAY_PAUSE -> {
                casting?.takeIf { it.remoteActive }?.let {
                    it.setRemotePlaying(forcePlayOnColdStart || it.state.value.paused, "widget_or_island")
                    return
                }
                playLocal(forcePlayOnColdStart)
            }
            WidgetActionReceiver.ACTION_NEXT -> {
                if (casting?.remoteActive == true) {
                    owner()?.castSelection(player.nextMediaItemIndex,QueueAction.NEXT)
                    transport.seekToNextMediaItem()
                }
                else selectLocal(player.nextMediaItemIndex, forcePlayOnColdStart, action=QueueAction.NEXT)
            }
            WidgetActionReceiver.ACTION_PREV -> {
                if (casting?.remoteActive == true) {
                    owner()?.castSelection(player.previousMediaItemIndex,QueueAction.PREVIOUS)
                    transport.seekToPreviousMediaItem()
                }
                else previousLocal(forcePlayOnColdStart, (application as AuraApplication).effects.state.value.nativePreviousBehavior)
            }
            WidgetActionReceiver.ACTION_PLAY_QUEUE_INDEX -> {
                val index = intent.getIntExtra(WidgetActionReceiver.EXTRA_QUEUE_INDEX, -1)
                if (index in 0 until player.mediaItemCount) {
                    if (casting?.remoteActive == true) {
                        owner()?.castSelection(index,QueueAction.PICK)
                        player.seekToDefaultPosition(index)
                        player.prepare()
                        transport.play()
                    } else selectLocal(index, true)
                }
            }
            WidgetActionReceiver.ACTION_TOGGLE_FAVORITE -> {
                val item = player.currentMediaItem
                if (item != null) {
                    val app = application as? AuraApplication
                    if (app != null) {
                        val song = mediaItemToSong(item)
                        val target = !app.history.mediaFavorite(song)
                        sessionLyricsPlayer?.publishFavorite(item.mediaId, target, force = true)
                        app.history.requestFavorite(song, target)
                        syncMediaButtonPreferences(force = true)
                    }
                }
            }
            WidgetActionReceiver.ACTION_CYCLE_PLAYBACK_MODE -> {
                player.applyQueueMode(nextQueueMode(player.queueMode()))
                saveState(player)
            }
        }
        WidgetUpdateCoordinator.requestUpdate(this)
    }

    private var widgetStart = false
    private fun ensureFallbackForegroundAndStop() {
        beginWidgetStart()
        finishWidgetStart()
        stopSelf()
    }
    private fun finishWidgetStart() {
        if (!widgetStart) return
        widgetStart = false
        stopForeground(STOP_FOREGROUND_REMOVE)
    }
    private fun beginWidgetStart() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(WIDGET_FALLBACK_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    WIDGET_FALLBACK_CHANNEL_ID,
                    "听川 Playback",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, WIDGET_FALLBACK_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sonora_status)
            .setContentTitle("听川")
            .setSilent(true)
            .build()
        startForeground(WIDGET_FALLBACK_NOTIFICATION_ID, notification)
        widgetStart = true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /**
     * Our own controllers and vendor system media surfaces (vivo 原子随身听) may browse the atom
     * library and submit favorite/list actions. The vivo controller is not trusted by Media3, so
     * an explicit package allow-list is required for its heart and queue commands to work.
     */
    private fun isTrustedMediaController(controller: MediaSession.ControllerInfo): Boolean =
        controller.isTrusted || controller.packageName == packageName || controller.packageName == VIVO_ATOM_PACKAGE

    // vivo 原子组件用合作 action 绑定时，等价于 legacy 媒体浏览绑定（MediaBrowserService → MediaLibraryServiceLegacyStub）。
    override fun onBind(intent: Intent?): android.os.IBinder? {
        if (intent?.action == VIVO_SUPPORT_ACTION) {
            return super.onBind(Intent(LEGACY_BROWSE_ACTION))
        }
        return super.onBind(intent)
    }

    // ── 原子随身听 browse 树取数与条目构造 ──
    private fun owner(): btm.m.auraplayer.AuraViewModel? =
        (application as? AuraApplication)?.history?.mediaOwner?.get()

    private fun atomFavoriteSongs(): List<Song> = runCatching { owner()?.atomFavoriteSongs() }.getOrNull().orEmpty()

    private fun atomLocalSongs(): List<Song> = runCatching { owner()?.atomLocalSongs() }.getOrNull().orEmpty()

    private fun atomCurrentSongs(): List<Song> {
        val player = playerInstance
        if (player != null && player.mediaItemCount > 0) {
            return (0 until player.mediaItemCount).map { mediaItemToSong(player.getMediaItemAt(it)) }
        }
        return runCatching { owner()?.atomCurrentSongs() }.getOrNull().orEmpty()
    }

    private fun atomResolveSong(mediaId: String): Song? =
        runCatching { owner()?.atomResolveSong(mediaId) }.getOrNull()

    private fun atomMediaItem(song: Song): MediaItem =
        runCatching { owner()?.atomMediaItem(song) }.getOrNull()
            ?: MediaItem.Builder().setMediaId(song.key).setUri(song.uri)
                .setMediaMetadata(MediaMetadata.Builder()
                    .setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
                    .setDurationMs(song.duration)
                    .setArtworkUri(song.artwork.takeIf { it.isNotBlank() }?.let(Uri::parse))
                    .setIsBrowsable(false).setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build())
                .build()

    private fun rootLibraryItem(): MediaItem = folderItem(ATOM_ROOT_ID, "Choravia")

    private fun folderItem(id: String, title: String): MediaItem =
        MediaItem.Builder().setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true).setIsPlayable(false)
                .build())
            .build()

    private fun resolveLibraryMediaItem(mediaId: String): MediaItem? {
        val player = playerInstance
        if (player != null) {
            for (i in 0 until player.mediaItemCount) {
                val it = player.getMediaItemAt(i)
                if (it.mediaId == mediaId && it.localConfiguration != null) return it
            }
        }
        val song = atomResolveSong(mediaId) ?: return null
        return atomMediaItem(song)
    }

    internal fun setSleepTimerEnd(target: SleepTimerEnd?) {
        if (target == null) {
            sleepTimer?.cancel()
        } else if (sleepTimer?.start(target) == true) {
            playbackPreferences.sleepDeadline = 0L
        }
    }

    private var lastCastForeground: Boolean? = null
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (startInForegroundRequired && widgetStart) {
            // The normal Media3 foreground notification supersedes the bootstrap ID.
            widgetStart = false
            super.onUpdateNotification(session, true)
            getSystemService(NotificationManager::class.java)?.cancel(WIDGET_FALLBACK_NOTIFICATION_ID)
        } else super.onUpdateNotification(session, startInForegroundRequired)
        if (casting?.remoteActive != true) {
            lastCastForeground = null
        } else if (lastCastForeground != startInForegroundRequired) {
            lastCastForeground = startInForegroundRequired
            AppJournal.activity(if(casting?.screenAddress.isNullOrEmpty())"DLNA_SERVICE" else "CAST_MEDIA", "foregroundRequired=$startInForegroundRequired ongoing=$isPlaybackOngoing")
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (rootIntent?.component?.className == btm.m.auraplayer.LockScreenPlayerActivity::class.java.name) return
        (application as AuraApplication).hyperIslandLyricsController.onMainTaskRemoved()
        session?.player?.let(::saveState)
        val current = session?.player
        val network = CastNetworkService.active || casting?.remoteActive == true
        if (network) {
            AppJournal.activity("CAST_TASK", "removed network=true")
        }
        if (!keepPlaybackAfterRemoval(network, current?.isPlaying == true,
                current?.playWhenReady == true || serviceInputs?.requested == true || transportInstance?.isPlayRequested == true,
                current?.playbackState == androidx.media3.common.Player.STATE_ENDED, current?.playerError != null)) {
            neteaseScrobble?.flushOnStop()
            platformScrobble?.flushOnStop()
            listeningProfile?.flushOnStop()
            // Media3 keeps a paused service foreground for ten minutes. End only the idle session,
            // leave the persisted queue intact and remove its notification even while a browser binds.
            pauseAllPlayersAndStopSelf()
            finishWidgetStart()
            stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java)?.let { nm ->
                nm.cancel(androidx.media3.session.DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
                nm.cancel(WIDGET_FALLBACK_NOTIFICATION_ID)
            }
        }
    }
    override fun onDestroy() {
        serviceInputs?.cancel()
        serviceInputs = null
        finishWidgetStart()
        getSharedPreferences("aura.playback", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(deadlineListener)
        deadlineJob?.cancel()
        getSharedPreferences("aura.library", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(favoritesListener)
        sessionLyricsJob?.cancel()
        sessionLyricsJob = null
        artworkLoader=null
        bluetoothProtected=false
        CastNetworkService.close("output","playback_destroy")
        casting?.onClockChanged = {}
        if (CastNetworkService.active) AppJournal.activity("CAST_CLOSE", "reason=playback_service_destroy")
        sessionLyricsPlayer?.dlna = null
        sessionLyricsPlayer = null
        closeLyricViewer()
        bluetoothLyrics = null
        neteaseScrobble?.flushOnStop()
        neteaseScrobble = null
        platformScrobble?.flushOnStop()
        platformScrobble = null
        listeningProfile?.flushOnStop()
        listeningProfile = null
        if (activeInstance === this) {
            activeInstance = null
            btm.m.auraplayer.data.FusionScript.releasePlaybackHeaders()
            (application as AuraApplication).auraSing.onPlaybackStopped()
        }
        usbReceiver?.let { runCatching { unregisterReceiver(it) } }
        usbReceiver = null
        audioDeviceCallback?.let { cb ->
            runCatching { getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(cb) }
        }
        audioDeviceCallback = null
        nextScriptFactory = null
        CoroutineScope(Dispatchers.IO).launch { scriptHeads.shutdown() }
        nextWarmSource = null
        upgradeSource = null
        casting?.release()
        casting=null
        serviceScope.cancel()
        ReplayCache.closeReaders()
        auraMix?.close(); auraMix = null
        (application as AuraApplication).effects.audioSessionId = 0
        playerInstance = null
        transportInstance = null
        session?.run { saveState(player); player.release(); release() }
        session = null
        sleepTimer = null
        lastAppliedLyricsButtonActive = null
        (application as AuraApplication).cutoutRingController.notifyPlaybackChanged()
        (application as AuraApplication).floatingLyricsController.notifyPlaybackChanged()
        (application as AuraApplication).hyperIslandLyricsController.onPlaybackStopped()
        WidgetUpdateCoordinator.requestUpdate(this)
        super.onDestroy()
    }

    private fun trackKey(item: MediaItem?): String =
        item?.let { it.mediaId.ifBlank { it.localConfiguration?.uri?.toString().orEmpty() } }.orEmpty()

    /** Resolves the active song's timed lyrics and publishes them through the platform session. */
    private fun updateSessionLyrics(player: androidx.media3.common.Player) {
        val item = player.currentMediaItem
        val mediaId = item?.mediaId?.takeIf(String::isNotBlank)
        sessionLyricsJob?.cancel()
        val generation = ++sessionLyricsGeneration
        casting?.supplyLines(mediaId,emptyList())
        bluetoothLyrics?.setLines(emptyList())
        sessionLyricsPlayer?.publishColorOsLyrics(mediaId, null)
        if (item == null || mediaId == null) return
        val song = mediaItemToSong(item)
        val app = application as? AuraApplication ?: return
        sessionLyricsJob = serviceScope.launch {
            runCatching {
                app.lyricsRepository.resolveLyrics(song).collect { resolved ->
                    if (generation != sessionLyricsGeneration || player.currentMediaItem?.mediaId != mediaId) return@collect
                    val lines = resolved.select(playbackPreferences.translationSource)
                    sessionLyricsPlayer?.publishColorOsLyrics(mediaId, ColorOsLyrics.payload(song, lines))
                    casting?.supplyLines(mediaId,lines)
                    bluetoothLyrics?.setLines(resolved.primaryLines)
                }
            }.onFailure {
                if (generation == sessionLyricsGeneration) {
                    if(it !is kotlinx.coroutines.CancellationException)AppJournal.record(AppEvent.BT_LOAD_FAILED)
                    sessionLyricsPlayer?.publishColorOsLyrics(mediaId, null)
                }
            }
        }
    }

    internal fun showLyricVersion(song: btm.m.auraplayer.data.Song, lines: List<btm.m.auraplayer.lyrics.LyricLine>) {
        if (playerInstance?.currentMediaItem?.mediaId != song.key) return
        sessionLyricsGeneration++
        sessionLyricsJob?.cancel()
        sessionLyricsPlayer?.publishColorOsLyrics(song.key, ColorOsLyrics.payload(song, lines))
        casting?.supplyLines(song.key, lines)
        bluetoothLyrics?.setLines(lines)
    }

    internal fun refreshBluetoothLyrics() {
        if(!playbackPreferences.bluetoothLyricsEnabled)closeLyricViewer()
        bluetoothLyrics?.refresh()
    }

    internal fun supplyBluetoothLyrics(key: String, rows: List<btm.m.auraplayer.lyrics.LyricLine>) {
        if (playbackPreferences.bluetoothLyricsEnabled && rows.isNotEmpty() &&
            playerInstance?.currentMediaItem?.mediaId == key) bluetoothLyrics?.setLines(rows)
    }

    private fun notifyAuraSingTrack(app: AuraApplication, player: androidx.media3.common.Player) {
        val item = player.currentMediaItem
        val key = trackKey(item)
        val uri = item?.localConfiguration?.uri?.toString().orEmpty()
        val md = item?.mediaMetadata
        app.auraSing.notifyTrackChanged(
            songKey = key,
            uriString = uri,
            title = md?.title?.toString().orEmpty(),
            artist = md?.artist?.toString().orEmpty(),
            album = md?.albumTitle?.toString().orEmpty(),
            positionMs = player.currentPosition.coerceAtLeast(0L),
        )
    }

    private fun restoreState(player: androidx.media3.exoplayer.ExoPlayer) {
        val count = state.getInt("count", 0)
        if (count <= 0) return
        val items = buildList<MediaItem> {
            repeat(count) { index ->
                val raw = state.getString("item.$index", null) ?: return@repeat
                runCatching {
                    val item = JSONObject(raw)
                    val uri = item.optString("uri").takeIf(String::isNotBlank) ?: return@runCatching
                    add(MediaItem.Builder().setMediaId(item.optString("id"))
                        .setCustomCacheKey(btm.m.auraplayer.data.AudioPrefixDuration.key(item.optString("id"),item.optLong("duration",0L)))
                        .setUri(uri)
                        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                            .setUserRating(androidx.media3.common.HeartRating(restoredFavorite(uri, item)))
                            .setOverallRating(androidx.media3.common.HeartRating(restoredFavorite(uri, item)))
                            .setTitle(item.optString("title"))
                            .setArtist(item.optString("artist"))
                            .setAlbumTitle(item.optString("album"))
                            .setExtras(android.os.Bundle().apply {
                                putLong("albumId", item.optLong("albumId")); putLong("artistId", item.optLong("artistId"))
                                putLong("sourceId", item.optLong("sourceId"))
                                putBoolean("catalogVip", item.optBoolean("catalogVip"))
                                if (uri.startsWith("aura://catalog/")) {
                                    putString("catalogUri", uri)
                                    if (item.has("catalogId")) putLong("catalogId", item.optLong("catalogId"))
                                }
                                putString("artists", item.optString("artists", "[]"))
                                item.optString("provider").takeIf(String::isNotEmpty)?.let { putString("provider", it) }
                                item.optString("albumRemoteId").takeIf(String::isNotEmpty)?.let { putString("albumRemoteId", it) }
                            })
                            .setDurationMs(item.optLong("duration", 0L))
                            .setArtworkUri(item.optString("artwork").takeIf(String::isNotBlank)?.let(Uri::parse))
                            .build())
                        .build())
                }
            }
        }
        if (items.isEmpty()) return
        val index = state.getInt("index", 0).coerceIn(items.indices)
        val position = state.getLong("position", 0L).coerceAtLeast(0L)
        player.setMediaItems(items, index, position)
        // Avoid eagerly buffering cloud streams on cold start until the user explicitly resumes playback.
        val restoredScheme = items[index].localConfiguration?.uri?.scheme
        if (!restoredScheme.equals("aura", ignoreCase = true)) {
            player.prepare()
        }
        // Never resume auto-play on cold relaunch after exiting while playing; keep restored track and progress.
        player.playWhenReady = false
    }

    private val savedQueue = QueueSnapshot<MediaItem>()
    private var shuffleOrderChanged = true

    /**
     * The favorite key of a persisted queue entry: keep the stored media id so the system heart
     * stays in sync with local + merged favorites after a cold start.
     */
    private fun restoredFavoriteKey(uri: String, item: JSONObject): String =
        item.optString("id").ifBlank { uri }

    /** Mirrors AuraViewModel.isFavorite for the persisted queue: local history + merged cloud likes. */
    private fun restoredFavorite(uri: String, item: JSONObject): Boolean {
        val id = restoredFavoriteKey(uri, item)
        val history = (application as AuraApplication).history
        if (history.isSaved(id)) return true
        history.mediaOwner?.get()?.let { owner ->
            owner.atomResolveSong(id)?.let { return owner.isFavorite(it) }
        }
        return restoredCloudLiked(id, item.optString("provider"))
    }

    private fun restoredCloudLiked(mediaId: String, provider: String): Boolean {
        val app = application as AuraApplication
        val model = app.history.mediaOwner?.get() ?: return false
        if (!model.cloudEnabled) return false
        val source = provider.ifBlank { mediaId.substringAfter("cloud:", "").substringBefore(':') }
        return when (source) {
            "qq" -> model.qqHasSession() && model.qqCloudLiked(mediaId)
            "kg" -> model.kugouCloudLiked(mediaId)
            else -> false
        }
    }

    private fun saveState(player: androidx.media3.common.Player, timelineChanged: Boolean = true) {
        val count = player.mediaItemCount
        val previousCount = state.getInt("count", 0)
        val editor = state.edit().putInt("count", count)
            .putInt("index", if (player.playbackState == androidx.media3.common.Player.STATE_ENDED) player.replayIndex() else player.currentMediaItemIndex)
            .putLong("position", queueResumePosition(player.playbackState == androidx.media3.common.Player.STATE_ENDED, player.currentPosition,
                casting?.takeIf { it.remoteActive && !it.state.value.busy && it.clock?.preparing == false }?.state?.value?.position))
            .putBoolean("playing", player.playWhenReady && player.playbackState != androidx.media3.common.Player.STATE_ENDED)
            .putInt("repeatMode", sleepTimer?.repeatModeToSave ?: player.repeatMode)
            .putBoolean("shuffle", player.shuffleModeEnabled)
        if (player.shuffleModeEnabled) {
            if (shuffleOrderChanged || previousCount!=count || !state.getBoolean("shuffle",false)) {
                editor.putString(QueueShuffle.KEY,QueueShuffle.encode(player.currentTimeline))
                shuffleOrderChanged=false
            }
            // Widget refreshes can happen without a service. Persist two positions, not copies of songs.
            val next=player.nextMediaItemIndex
            val second=if(next in 0 until count && next!=player.currentMediaItemIndex)
                player.currentTimeline.getNextWindowIndex(next,if(player.repeatMode==Player.REPEAT_MODE_OFF)
                    Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL,true) else -1
            editor.putInt("shuffle.next",next).putInt("shuffle.second",second)
        } else if(state.getBoolean("shuffle",false)) {
            editor.remove(QueueShuffle.KEY).remove("shuffle.next").remove("shuffle.second")
        }
        for (index in count until previousCount) editor.remove("item.$index")
        savedQueue.update(count, timelineChanged, player::getMediaItemAt) { index, item ->
            val md = item.mediaMetadata
            val rawUri = md.extras?.getString("restartUri")?.let(Uri::parse) ?: item.localConfiguration?.uri
            val savedUri = if (rawUri != null && rawUri.scheme == "aura" &&
                (rawUri.host == "netease" || rawUri.host == "qqmusic") && rawUri.getQueryParameter("manual") != null
            ) {
                val q = rawUri.getQueryParameter("quality")
                rawUri.buildUpon().clearQuery().apply {
                    if (!q.isNullOrBlank()) appendQueryParameter("quality", q)
                }.build().toString()
            } else {
                rawUri?.toString().orEmpty()
            }
            editor.putString("item.$index", JSONObject().apply {
                put("id", item.mediaId)
                put("uri", savedUri)
                if (savedUri.startsWith("aura://catalog/")) {
                    md.extras?.let { put("catalogId", it.getLong("catalogId")); put("catalogVip", it.getBoolean("catalogVip")) }
                }
                put("title", md.title?.toString().orEmpty())
                put("artist", md.artist?.toString().orEmpty())
                put("album", md.albumTitle?.toString().orEmpty())
                put("albumId", md.extras?.getLong("albumId") ?: 0L)
                put("artistId", md.extras?.getLong("artistId") ?: 0L)
                put("sourceId", md.extras?.getLong("sourceId") ?: 0L)
                put("artists", md.extras?.getString("artists") ?: "[]")
                md.extras?.getString("provider")?.let { put("provider", it) }
                md.extras?.getString("albumRemoteId")?.let { put("albumRemoteId", it) }
                put("duration", md.durationMs ?: 0L)
                put("artwork", md.artworkUri?.toString().orEmpty())
            }.toString())
        }
        editor.apply()
    }

    private var artworkRefreshJob: kotlinx.coroutines.Job? = null

    private fun scheduleArtworkRefresh() {
        artworkRefreshJob?.cancel()
        if (!(application as AuraApplication).visualForeground) return
        artworkRefreshJob = serviceScope.launch {
            for (pause in listOf(300L,900L,1600L)) {
                delay(pause)
                if (!(application as AuraApplication).visualForeground) return@launch
                val uri=playerInstance?.currentMediaItem?.mediaMetadata?.artworkUri ?: return@launch
                artworkLoader?.let { loader ->
                    val bytes=loader.sessionThumbnails.get(uri.toString())
                    if(bytes!=null) {
                        sessionLyricsPlayer?.publishArtwork(uri.toString(),bytes)
                        return@launch
                    }
                    loader.loadBitmap(uri)
                }
            }
        }
    }

    private inner class AuraMediaBitmapLoader(
        private val context: android.content.Context,
        private val fallback: DataSourceBitmapLoader,
    ) : BitmapLoader {
        val sessionThumbnails=android.util.LruCache<String,ByteArray>(8)
        private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(8) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = 1
        }
        private val pending = java.util.concurrent.ConcurrentHashMap<String, ListenableFuture<android.graphics.Bitmap>>()
        private val failures = java.util.concurrent.ConcurrentHashMap<String, Int>()

        override fun supportsMimeType(mimeType: String): Boolean = fallback.supportsMimeType(mimeType)

        override fun decodeBitmap(data: ByteArray): ListenableFuture<android.graphics.Bitmap> =
            fallback.decodeBitmap(data)

        override fun loadBitmap(uri: Uri): ListenableFuture<android.graphics.Bitmap> {
            val raw = uri.toString()
            cache.get(raw)?.let { return Futures.immediateFuture(it) }
            val fresh = SettableFuture.create<android.graphics.Bitmap>()
            val future: SettableFuture<android.graphics.Bitmap> = synchronized(pending) {
                val existing = pending[raw]
                if (existing != null) {
                    @Suppress("UNCHECKED_CAST")
                    existing as SettableFuture<android.graphics.Bitmap>
                } else {
                    pending[raw] = fresh
                    fresh
                }
            }
            if (future !== fresh) return Futures.nonCancellationPropagating(future)
            serviceScope.launch(Dispatchers.IO) {
                val bitmap = runCatching { loadResilient(uri) }.getOrNull()
                if (bitmap!=null) cache.put(raw,bitmap)
                synchronized(pending) { if (pending[raw] === future) pending.remove(raw) }
                if (bitmap != null) {
                    failures.remove(raw)
                    future.set(bitmap)
                    val compact = runCatching {
                        val ratio = minOf(1f,384f/maxOf(bitmap.width,bitmap.height))
                        val thumb=android.graphics.Bitmap.createScaledBitmap(bitmap,(bitmap.width*ratio).toInt().coerceAtLeast(1),
                            (bitmap.height*ratio).toInt().coerceAtLeast(1),true)
                        java.io.ByteArrayOutputStream().use { out ->
                            if(thumb.compress(android.graphics.Bitmap.CompressFormat.JPEG,84,out) && out.size()<=160*1024) out.toByteArray() else null
                        }
                    }.getOrNull()
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        if(compact!=null) { sessionThumbnails.put(raw,compact); sessionLyricsPlayer?.publishArtwork(raw,compact) }
                        else sessionLyricsPlayer?.notifyArtworkChanged()
                    }
                } else {
                    future.setException(java.io.IOException("ARTWORK_UNAVAILABLE"))
                    val count = failures.getOrDefault(raw, 0) + 1
                    failures[raw] = count
                    // Do not leave a failed artwork permanently cached by the notification provider.
                    if (count <= 4 && (application as AuraApplication).visualForeground) {
                        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                            serviceScope.launch {
                                delay(if (count == 1) 900L else 2000L)
                                if ((application as AuraApplication).visualForeground &&
                                    playerInstance?.currentMediaItem?.mediaMetadata?.artworkUri?.toString() == raw &&
                                    cache.get(raw)==null && pending[raw]==null && failures[raw]==count) {
                                    loadBitmap(uri)
                                }
                            }
                        }
                    }
                }
            }
            return Futures.nonCancellationPropagating(future)
        }

        private suspend fun loadResilient(uri: Uri): android.graphics.Bitmap? {
            val raw = uri.toString()
            val scheme = uri.scheme?.lowercase()
            val target = if (scheme == LocalAudioArtwork.SCHEME) 1024 else 640
            val candidates = LinkedHashSet<String>()
            candidates += raw
            when {
                scheme == LocalAudioArtwork.SCHEME -> {
                    LocalAudioArtwork.parse(raw)?.albumArtUri?.takeIf { it.isNotBlank() }?.let { candidates += it }
                    runCatching { LocalAudioArtwork.cachedBytes(raw)?.let { decodeBytes(it, target) } }.getOrNull()?.let { return it }
                }
                scheme == "kuwo-cover" || scheme == "kuwo-chart" -> {
                    runCatching { btm.m.auraplayer.data.KuwoClient.resolveImage(raw) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }?.let { candidates += it }
                }
                scheme == "http" || scheme == "https" -> {
                    val resized = runCatching { btm.m.auraplayer.data.CloudImageUrl.resizeForTarget(raw, target) }.getOrNull()
                    if (!resized.isNullOrBlank()) candidates += resized
                    if (raw.startsWith("http://")) candidates += "https://" + raw.removePrefix("http://")
                    if (raw.startsWith("https://")) candidates += "http://" + raw.removePrefix("https://")
                }
            }
            val loader = runCatching { SingletonImageLoader.get(context) }.getOrNull()
            repeat(2) { attempt ->
                for (candidate in candidates) {
                    if (attempt > 0) delay(220L * attempt)
                    val viaCoil = loader?.let { imageLoader ->
                        runCatching {
                            kotlinx.coroutines.withTimeoutOrNull(if (attempt == 0) 4500L else 6500L) {
                                val result = imageLoader.execute(
                                    ImageRequest.Builder(context)
                                        .data(candidate)
                                        .size(target)
                                        .allowHardware(false)
                                        .build(),
                                ) as? SuccessResult
                                result?.image?.toBitmap()
                            }
                        }.getOrNull()
                    }
                    if (viaCoil != null) return viaCoil
                }
            }
            // Direct HTTP fetch bypasses Coil/network fetcher edge cases and redirects.
            for (candidate in candidates) {
                if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
                    directHttp(candidate, target)?.let { return it }
                }
            }
            if (scheme == LocalAudioArtwork.SCHEME) {
                localEmbedded(raw, target)?.let { return it }
            }
            for (candidate in candidates) {
                val parsed = runCatching { Uri.parse(candidate) }.getOrNull() ?: continue
                val viaFallback = runCatching {
                    val f = fallback.loadBitmap(parsed)
                    try { f.get(5000L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    finally { if (!f.isDone) runCatching { f.cancel(true) } }
                }.getOrNull()
                if (viaFallback != null) return viaFallback
            }
            return null
        }

        private fun directHttp(url: String, target: Int): android.graphics.Bitmap? = runCatching {
            val client = btm.m.auraplayer.data.CloudHttpClient.media.newBuilder()
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(9, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val request = okhttp3.Request.Builder().url(url)
                .header("Accept", "image/avif,image/webp,image/png,image/jpeg,image/*;q=0.8")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android) AuraPlayer Artwork")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                if (body.contentLength() > 12L * 1024L * 1024L) return@use null
                val source = body.source()
                if (source.request(12L * 1024L * 1024L + 1L)) return@use null
                decodeBytes(source.readByteArray(), target)
            }
        }.getOrNull()

        private fun localEmbedded(raw: String, target: Int): android.graphics.Bitmap? {
            val parsed = LocalAudioArtwork.parse(raw) ?: return null
            return LocalAudioArtwork.embedded(context,raw,parsed.songUri)?.let { decodeBytes(it,target) }
        }

        private fun decodeBytes(bytes: ByteArray, target: Int): android.graphics.Bitmap? {
            if (bytes.isEmpty()) return null
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth > 0 && bounds.outHeight > 0 &&
                maxOf(bounds.outWidth, bounds.outHeight) / sample > target * 2) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
    }
}

@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.*
import androidx.core.app.NotificationCompat
import btm.m.auraplayer.R
import btm.m.auraplayer.data.AppJournal

/** A LAN server can outlive the UI even when the local decoder is deliberately paused. */
class CastNetworkService : Service() {
    companion object {
        internal const val CHANNEL = "cast_network"
        private const val ID = 9024
        private var live: CastNetworkService? = null
        // Access only on the main thread. The lyric viewer can coexist with another session.
        private val modes = linkedMapOf<String,String>()
        @Volatile private var dlnaPlaying = false
        private var dlnaLocal: java.net.InetAddress? = null
        internal fun updateDlnaPlayback(playing: Boolean, local: java.net.InetAddress?) {
            if (modes["player"] != "dlna" || (dlnaPlaying == playing && dlnaLocal == local)) return
            dlnaPlaying = playing
            dlnaLocal = local
            live?.takeUnless { it.stopping }?.promote()
        }
        internal val active get() = modes.isNotEmpty()
        internal val awake get() = live?.lock?.isHeld == true
        internal val linkState get() = live?.link?.status ?: "off"
        internal var startFailure: String? = null
            private set
        internal fun open(context: Context, mode: String, slot: String = "player"): Boolean {
            startFailure = null
            if (mode != "bluetooth" && !CastAccess.localGranted(context)) {
                startFailure = "请在应用权限中允许听川访问局域网，再重新投放"
                AppJournal.activity("CAST_ERROR", "local_permission mode=$mode")
                return false
            }
            modes[slot] = mode
            AppJournal.activity("CAST_OPEN", "mode=$mode")
            val current = live
            if (current != null && !current.stopping) current.promote()
            else runCatching {
                context.startForegroundService(Intent(context, CastNetworkService::class.java))
            }.onFailure {
                modes.remove(slot)
                startFailure = "系统未允许启动前台服务，请回到听川并解除后台限制后重试"
                AppJournal.activity("CAST_ERROR", "start mode=$mode type=${it.javaClass.simpleName}")
            }
            return modes[slot] == mode && startFailure == null
        }

        internal fun close(slot: String = "player", reason: String = "stop") {
            val mode = modes.remove(slot) ?: return
            if (slot == "player") { dlnaPlaying = false; dlnaLocal = null }
            AppJournal.activity("CAST_CLOSE", "mode=$mode reason=$reason")
            val current = live ?: return
            if (active) current.promote() else current.finishServing()
        }
    }

    private val worker = HandlerThread("CastPower").apply { start() }
    private val timer = Handler(worker.looper)
    private val main = Handler(Looper.getMainLooper())
    private val link by lazy { DlnaNetworkGuard(this, main, ::recheckRenderer) }
    @Volatile private var wakeGranted: Boolean? = null
    private fun recheckRenderer() {
        if (!stopping && dlnaPlaying) PlaybackService.activeInstance?.casting?.recheckLink()
    }
    @Volatile private var pendingBeat = 0L
    @Volatile private var mainDelay = 0L
    @Volatile private var mediaForeground = false
    private val ping = Runnable {
        mainDelay = (SystemClock.elapsedRealtime() - pendingBeat).coerceAtLeast(0)
        pendingBeat = 0L
    }
    @Volatile private var label = ""
    private var lastUptime=0L
    private var screenOffAt=0L
    private fun markMode(value:String) {
        label=value
        runCatching { getSystemService(ActivityManager::class.java)?.setProcessStateSummary(
            if(value.isEmpty()) null else "tc3:$value:$screenOffAt".toByteArray()) }
    }
    @Volatile
    private var lock: PowerManager.WakeLock? = null
    private var renewAt = 0L
    private var lastTick = 0L
    @Volatile private var stopping = false
    @Volatile private var foreground = false
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            AppJournal.activity("CAST_BIND","connected=true")
        }
        override fun onServiceDisconnected(name: ComponentName) {
            AppJournal.activity("CAST_ERROR","playback_disconnected")
        }
        override fun onNullBinding(name: ComponentName) {
            AppJournal.activity("CAST_ERROR","playback_null_binding")
        }
    }

    // Runs exclusively on CastPower. In particular, network and power manager
    // calls must never hold the monitor required by stop or a screen broadcast.
    private var expectedInterval = 10000L
    private fun record(event: String) {
        if (stopping || label.isEmpty()) return
        val started = SystemClock.elapsedRealtime()
        val power = getSystemService(PowerManager::class.java)
        val network = getSystemService(ConnectivityManager::class.java)
        val restricted = getSystemService(ActivityManager::class.java)?.isBackgroundRestricted
        val lan = if(label=="bluetooth") null else runCatching { screenNetwork(this); true }.getOrDefault(false)
        val now = SystemClock.elapsedRealtime()
        val gap = if (lastTick == 0L) 0L else now - lastTick
        val up=SystemClock.uptimeMillis()
        val slept=if(lastUptime==0L)0L else (gap-(up-lastUptime)).coerceAtLeast(0)
        val requested = pendingBeat
        val lag = if (requested == 0L) mainDelay else (now - requested).coerceAtLeast(0)
        lastUptime=up
        lastTick = now
        if (stopping || label.isEmpty()) return
        AppJournal.activity(if(gap>expectedInterval+6000L || lag>6000L) "CAST_GAP" else "CAST_POWER",
            "event=$event mode=$label intervalMs=$gap sleepMs=$slept mainDelayMs=$lag mediaFg=$mediaForeground fg=$foreground awake=$awake screen=${power?.isInteractive} " +
            "idle=${power?.isDeviceIdleMode} saver=${power?.isPowerSaveMode} exempt=${power?.isIgnoringBatteryOptimizations(packageName)} " +
            "restricted=$restricted networkLimit=${network?.restrictBackgroundStatus} lan=$lan checkMs=${SystemClock.elapsedRealtime()-started} " +
            "wifi=${link.status} wakeEnabled=$wakeGranted")
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (active && !stopping) {
                when(intent.action) {
                    Intent.ACTION_SCREEN_OFF -> screenOffAt=System.currentTimeMillis()
                    Intent.ACTION_SCREEN_ON -> screenOffAt=0L
                }
                markMode(label)
                if (dlnaPlaying) {
                    recheckRenderer()
                    if (intent.action == Intent.ACTION_SCREEN_OFF || intent.action == Intent.ACTION_SCREEN_ON) {
                        timer.removeCallbacks(pulse)
                        timer.post(pulse)
                    }
                }
                val event = intent.action.orEmpty().substringAfterLast('.')
                timer.post { observe(event) }
            }
        }
    }
    private fun observe(event: String) {
        runCatching { record(event) }
            .onFailure { AppJournal.activity("CAST_ERROR", "diagnostic=" + it.javaClass.simpleName) }
    }

    private val pulse = object : Runnable {
        override fun run() {
            synchronized(this@CastNetworkService) {
                if (label.isEmpty() || stopping) return
                val now = SystemClock.elapsedRealtime()
                if (now >= renewAt || !awake) runCatching {
                    val partial = lock ?: getSystemService(PowerManager::class.java)!!
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tingchuan:Cast")
                        .apply {
                            setReferenceCounted(false)
                            val current = this
                            runCatching {
                                setStateListener(mainExecutor) { enabled ->
                                    if (lock === current && !stopping) {
                                        val wasDisabled = wakeGranted == false
                                        wakeGranted = enabled
                                        if (dlnaPlaying) AppJournal.activity("DLNA_LINK", "wakeEnabled=$enabled")
                                        if (wasDisabled && enabled) recheckRenderer()
                                    }
                                }
                            }
                        }.also { lock = it }
                    partial.acquire(180_000L)
                    renewAt = now + 90_000L
                }.onFailure { AppJournal.activity("CAST_ERROR","wake=" + it.javaClass.simpleName) }
            }
            observe("heartbeat")
            synchronized(this@CastNetworkService) {
                if (stopping || label.isEmpty()) return
                if (pendingBeat == 0L) {
                    pendingBeat = SystemClock.elapsedRealtime()
                    main.post(ping)
                }
                // Explicit casts keep the same wake lifetime. Diagnostics may sleep
                // longer in the background, independent of the renderer and its clock.
                expectedInterval = if (dlnaPlaying || (application as btm.m.auraplayer.AuraApplication).visualForeground) 10000L else 30000L
                timer.removeCallbacks(this)
                timer.postDelayed(this, expectedInterval)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        live = this
        registerReceiver(powerReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }, Context.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopping = false
        live = this
        promote()
        if (!active || !foreground) {
            finishServing()
            return START_NOT_STICKY
        }
        if (!bound) bound = runCatching {
            bindService(Intent(this, PlaybackService::class.java).setAction("androidx.media3.session.MediaLibraryService"),
                connection, BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) AppJournal.activity("CAST_ERROR","bind_failed")
        timer.removeCallbacks(pulse)
        timer.post(pulse)
        return START_NOT_STICKY
    }

    private fun promote() {
        markMode(modes.values.joinToString("+"))
        runCatching {
            val notifications = getSystemService(NotificationManager::class.java)!!
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投放与蓝牙播放", NotificationManager.IMPORTANCE_LOW))
            val message = modes.values.joinToString(" · ") {
                when (it) {
                    "bluetooth" -> "蓝牙音频播放"
                    "web" -> "浏览器播放页"
                    "lyrics" -> "蓝牙歌词网页"
                    "library", "library_video" -> "本曲共享"
                    "dlna_video" -> "DLNA 电视画面"
                    else -> "DLNA 投放"
                }
            }
            val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_sonora_status)
                .setContentTitle("听川 · 播放设备").setContentText(message)
                .setSilent(true).setOngoing(true).setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            packageManager.getLaunchIntentForPackage(packageName)?.let {
                builder.setContentIntent(PendingIntent.getActivity(this, ID, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            val notification = builder.build()
            val connected = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val streaming = modes["player"] == "dlna" && dlnaPlaying
            mediaForeground = false
            if (streaming) try {
                startForeground(ID, notification, connected or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                mediaForeground = true
            } catch (e: RuntimeException) {
                AppJournal.activity("CAST_SERVICE", "connected_only=${e.javaClass.simpleName}")
                startForeground(ID, notification, connected)
            } else startForeground(ID, notification, connected)
            foreground = true
        }.onFailure {
            if (!foreground) {
                startFailure = "投放前台服务启动失败，请在听川内重新连接并检查后台权限"
                modes.clear()
                dlnaPlaying = false
                dlnaLocal = null
                main.post {
                    if (!active) {
                        PlaybackService.activeInstance?.casting?.stop()
                        PlaybackService.activeInstance?.closeLyricViewer()
                    }
                }
            }
            AppJournal.activity("CAST_ERROR","foreground=${it.javaClass.simpleName}")
        }
        link.update(dlnaLocal.takeIf { foreground && dlnaPlaying && modes["player"] == "dlna" })
    }

    @Synchronized private fun releaseResources() {
        markMode("")
        timer.removeCallbacksAndMessages(null)
        main.removeCallbacks(ping)
        pendingBeat = 0L
        mainDelay = 0L
        mediaForeground = false
        link.close()
        wakeGranted = null
        if (bound) runCatching { unbindService(connection) }
        bound = false
        lock?.let { if(it.isHeld) it.release() }
        renewAt = 0L
        lock = null
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    private fun finishServing() {
        stopping = true
        releaseResources()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AppJournal.activity("CAST_TASK","removed mode=$label fg=$foreground")
    }
    override fun onDestroy() {
        stopping = true
        unregisterReceiver(powerReceiver)
        releaseResources()
        worker.quitSafely()
        if (live === this) live = null
        AppJournal.activity("CAST_SERVICE","destroy pending=${modes.size}")
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}

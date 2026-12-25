// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.LockScreenPlayerActivity
import btm.m.auraplayer.MainActivity
import btm.m.auraplayer.data.*
import btm.m.auraplayer.lyrics.LyricLine
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.widget.WidgetActionReceiver
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class SurfaceFrame(
    val clock:FloatingLyricsPlaybackSnapshot,
    val song:Song,
    val lines:List<LyricLine>,
    val index:Int,
    val accent:Int,
    val theme:Int,
    val cover:Bitmap?,
    val face:Typeface?,
    val device:String,
    val mode:Int,
    val favorite:Boolean,
    val quality:String,
    val reduced:Boolean,
    val pausedFor:Long=0,
) {
    val active get()=lines.getOrNull(index)
    val next get()=lines.getOrNull(index+1)?.text.orEmpty()
    val byline get()=listOf(song.title,song.artist).filter { it.isNotBlank() }.joinToString(" · ")
    fun position(now:Long):Long {
        val p=clock.positionMs+if(clock.isPlaying) ((now-clock.capturedElapsedMs).coerceIn(0,700)*clock.playbackSpeed).toLong() else 0L
        return p.coerceIn(0,clock.durationMs.takeIf { it>0 } ?: Long.MAX_VALUE)
    }
}

/** Extra presentations subscribe to the same clock, current song and resolved lyrics as the desktop overlay. */
internal class PlayerSurfaces(private val app:AuraApplication,private val scope:CoroutineScope) {
    private val store=app.surfaceSettings
    private val keyguard=app.getSystemService(KeyguardManager::class.java)
    private val power=app.getSystemService(PowerManager::class.java)
    private val handler=Handler(Looper.getMainLooper())
    private val now=MutableStateFlow<SurfaceFrame?>(null)
    val frames=now.asStateFlow()
    private var window:CapsuleWindow?=null
    private var seeking:SurfaceSeekHold?=null
    fun seekSent(key:String,position:Long) {
        seeking=SurfaceSeekHold(key,position,SystemClock.elapsedRealtime())
    }
    private var panelVisible=false
    private var leftPanelAt=-10000L
    private var locked=keyguard?.isKeyguardLocked==true
    private var lastKeyCheck=0L
    private var lastMeta=-5000L
    private var lastKey:String?=null
    private var liked=false
    private var quality=""
    private var fontKey:String?=null
    private var font:Typeface?=null
    private var fontJob:Job?=null
    private var lockOwner:LockScreenPlayerActivity?=null
    private var preview=0
    val lockShowing get()=lockOwner!=null
    val hasOptions get()=store.capsule.value.enabled || store.screen.value.enabled || lockShowing
    val wantsFrames get()=lockShowing || (allowCapsule && !locked &&
        (departing || preview==0 && !(panelVisible && store.capsule.value.hideInApp)))
    val allowCapsule get()=allowed && store.capsule.value.enabled
    private var allowed=false
    fun permissions(canDraw:Boolean) { allowed=canDraw }
    private var launchSource:CapsuleOrigin?=null
    private var launchUntil=0L
    val departing get()=launchUntil>SystemClock.elapsedRealtime()
    private var systemPageUntil=0L
    fun systemPage() { systemPageUntil=SystemClock.elapsedRealtime()+1700L;launchUntil=0L }
    fun leavingMain(intentional:Boolean,origin:CapsuleOrigin?,activity:MainActivity) {
        leaveWasUser=true
        val t=SystemClock.elapsedRealtime()
        val cfg=store.capsule.value
        launchSource?.page?.release();launchSource=null
        launchUntil=0L
        if(!intentional || t<systemPageUntil || !allowed || !cfg.collapseOnExit || lockShowing || calls ||
            !CapsuleMotion.exitAllowed(cfg,panelVisible,interactive,guard,playing,app.lowPower,
                android.animation.ValueAnimator.areAnimatorsEnabled()))return
        launchUntil=t+cfg.foldDuration
        // Read only this activity's own surface, and only when the screen option is enabled.
        val page=if(cfg.foldPage) CapsuleDeparture.request(activity,!store.screen.value.privateMode) else null
        val source=(origin ?: CapsuleOrigin(0f,0f,0f)).copy(page=page,carry=cfg.foldCover,requestedAt=t)
        launchSource=source
        if(page!=null)scope.launch {
            delay(cfg.foldDuration.toLong())
            if(launchSource===source) { page.release();launchSource=null }
        }
        // Hand the first buffer to the compositor during the user-leave hint, before onPause completes.
        if(window?.waitingForExit==true) app.floatingLyricsController.renderDeparture()
    }
    fun invalidateLayout() { window?.invalidateGeometry(); lastKeyCheck=0 }
    fun invalidateMeta() { lastMeta=-5000L }
    fun panel(paused:Boolean,activity:MainActivity) {
        if(paused) {
            panelVisible=false
            lastPause=SystemClock.elapsedRealtime()
            leftPanelAt=if(activity.playerPanelVisible) SystemClock.elapsedRealtime() else -10000L
        } else {
            panelVisible=true
            if(interactive && !guard)previewSlept=false
            leaveWasUser=false
            launchUntil=0L;systemPageUntil=0L
            launchSource?.page?.release();launchSource=null
            window?.abortEntry()
            leftPanelAt=-10000L
            locked=keyguard?.isKeyguardLocked==true
            lastKeyCheck=SystemClock.elapsedRealtime()
        }
    }
    fun previewing(active:Boolean) {
        preview=(preview+if(active) 1 else -1).coerceAtLeast(0)
        reconcile()
    }
    fun showing(activity:LockScreenPlayerActivity,visible:Boolean) {
        if(visible) {
            lockOwner=activity
            previewOwner=activity.preview
            invalidateMeta()
        } else if(lockOwner===activity) {
            lockOwner=null
            previewOwner=false
            invalidateMeta()
            lastKeyCheck=0
        }
        if(!lockShowing) now.value=null
        reconcile()
    }
    fun resumeScreen(activity:LockScreenPlayerActivity) {
        if(lockOwner===activity)reconcile()
    }
    private fun reconcile() { app.floatingLyricsController.recheckSurfaces() }
    private val calls get()=app.getSystemService(AudioManager::class.java)?.let { it.mode!=AudioManager.MODE_NORMAL }==true
    private val playing get()=PlaybackService.activeInstance?.currentFloatingLyricsPlayback()?.isPlaying==true
    private val guard get()=keyguard?.isKeyguardLocked==true
    private val interactive get()=power?.isInteractive==true
    var panelOpen=false
    private var leaveWasUser=false
    private var lastPause=-10000L
    private val wake=LockCycle()
    private val notice=LockEntryNotice(app)
    private var offered=false
    private var visibleOnCycle=-1L
    private var requestedAt=0L
    private var lastGuard=false
    private var previewOwner=false
    // Some phones stop the preview Activity before delivering ACTION_SCREEN_OFF.
    private var previewSlept=false
    fun previewStoppedOnSleep() { previewSlept=true }
    fun changedEntry() {
        wake.reset()
        cancelNotice()
    }
    private fun cancelNotice() {
        if(offered) { notice.cancel();offered=false }
    }
    fun onscreen(action:String?) {
        when(action) {
            Intent.ACTION_SCREEN_OFF -> {
                launchUntil=0L
                launchSource?.page?.release();launchSource=null
                cancelNotice()
                val t=SystemClock.elapsedRealtime()
                val wasFront=panelVisible || (!leaveWasUser && t-lastPause in 0..950L)
                val inPlayer=(panelVisible && panelOpen) || (!leaveWasUser && t-leftPanelAt in 0..950L)
                val entry=store.screen.value.entry
                val lockedOverlay=!wasFront && entry==LockEntry.AUTO && !interactive && guard &&
                    FloatingLyricsBrandAdapter.canDrawOverlays(app)
                val existing=lockShowing
                val prepare=wake.sleep(entry,inPlayer,wasFront,playing,calls,existing,previewOwner || previewSlept,lockedOverlay)
                val cycle=wake.id
                lockOwner?.screenOff()
                locked=true
                window?.hide()
                now.value=null
                // Prepare only the secure task. Do not light the display or animate while it is off.
                if(prepare && !interactive) requestPage(cycle,true)
                else if(!prepare && !existing && entry==LockEntry.AUTO && wake.current(cycle,entry) && !interactive) {
                    // On some ROMs SCREEN_OFF precedes Keyguard. Only prepare after it actually locks.
                    for(ms in longArrayOf(70L,280L,790L))handler.postDelayed({
                        if(wake.current(cycle,entry) && !wake.waiting && !wake.prepared &&
                            wake.prepareAfterLock(cycle,store.screen.value.entry,guard,interactive,
                                FloatingLyricsBrandAdapter.canDrawOverlays(app),playing,calls,lockShowing)) {
                            requestPage(cycle,true)
                        }
                    },ms)
                }
            }
            Intent.ACTION_SCREEN_ON -> {
                previewSlept=false
                locked=guard
                lastKeyCheck=0
                val token=wake.id
                val pending=wake.wake()
                if(pending) { requestedAt=SystemClock.elapsedRealtime(); lastGuard=false }
                lockOwner?.screenOn()
                if(locked && allowCapsule) {
                    handler.postDelayed({
                        if(wake.id==token && locked && allowCapsule && interactive) {
                            lastKeyCheck=0
                            reconcile()
                        }
                    },1050L)
                }
                if(pending) {
                    // Start immediately when Keyguard is ready. A later poll may claim only an unused start.
                    checkWake(token)
                    for(delay in longArrayOf(48,140,410,830)) handler.postDelayed({ checkWake(token) },delay)
                    handler.postDelayed({ finishWake(token) },2150L)
                }
            }
            Intent.ACTION_USER_PRESENT -> {
                previewSlept=false
                if(wake.waiting) store.report(LockResult.UNLOCKED)
                wake.reset()
                cancelNotice()
                locked=false
                lastKeyCheck=SystemClock.elapsedRealtime()
                lockOwner?.userPresent()
            }
        }
    }
    fun receiveWake(token:Long,preparing:Boolean)=wake.receive(token,store.screen.value.entry,preparing) &&
        playing && !calls && (if(preparing)!interactive || guard else interactive && guard)
    private fun requestPage(token:Long,preparing:Boolean) {
        val stage=if(preparing)LockScreenPlayerActivity.PREPARE else LockScreenPlayerActivity.WAKE
        val access=LockAccess.read(app)
        AppJournal.activity("LOCK_PLAYER","request cycle=$token prepare=$preparing mode=${store.screen.value.entry} locked=$guard overlay=${access.overlay} notifications=${access.canNotify} restricted=${access.restricted}")
        runCatching {
            app.startActivity(Intent(app,LockScreenPlayerActivity::class.java).setAction(stage)
                .putExtra(LockScreenPlayerActivity.CYCLE,token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }.onFailure { AppJournal.activity("LOCK_PLAYER","start_error=${it.javaClass.simpleName} cycle=$token") }
    }
    private fun checkWake(token:Long) {
        val entry=store.screen.value.entry
        if(!wake.current(token,entry) || !interactive) return
        val kg=guard
        lastGuard=lastGuard || kg
        if(wake.tryStart(token,entry,kg,playing,true,calls,lockShowing)) requestPage(token,false)
    }
    private fun finishWake(token:Long) {
        val cfg=store.screen.value
        if(!wake.current(token,cfg.entry) || !wake.finish(token)) return
        val result=when {
            !interactive || !playing || calls -> LockResult.INACTIVE
            !guard -> if(lastGuard) LockResult.UNLOCKED else LockResult.NO_GUARD
            cfg.notice && notice.offer() -> LockResult.NOTICE.also { offered=true }
            else -> LockResult.UNCONFIRMED
        }
        store.report(result)
        AppJournal.activity("LOCK_PLAYER","wake_result=$result cycle=$token locked=$guard window=$lockShowing")
    }
    fun confirmVisible(owner:LockScreenPlayerActivity,auto:Boolean) {
        if(lockOwner!==owner || !guard || !interactive || previewOwner || visibleOnCycle==wake.id) return
        visibleOnCycle=wake.id
        val elapsed=if(wake.waiting) SystemClock.elapsedRealtime()-requestedAt else -1L
        val confirmed=wake.finish(wake.id)
        cancelNotice()
        if(auto) store.report(LockResult.VISIBLE)
        else if(confirmed) store.report(LockResult.MANUAL)
        AppJournal.activity("LOCK_PLAYER","visible locked=true auto=$auto cycle=${wake.id} elapsedMs=$elapsed")
    }
    fun dismiss(owner:LockScreenPlayerActivity) {
        if(lockOwner!==owner || previewOwner || !guard) return
        if(wake.finish(wake.id)) store.report(LockResult.DISMISSED)
        cancelNotice()
    }
    fun hide(warm:Boolean=false) {
        if(warm && panelVisible && allowCapsule && !locked && !lockShowing && !app.lowPower &&
            store.capsule.value.let { it.hideInApp && it.collapseOnExit }) {
            val host=window ?: CapsuleWindow(app).also { window=it }
            if(!host.waitingForExit) host.hide()
            host.prepare(store.capsule.value)
        } else window?.hide()
        now.value=null
        if(!hasOptions) window=null
    }
    fun visibleAllowed(at:Long):Boolean {
        if(at-lastKeyCheck>=900L || lastKeyCheck==0L) {
            lastKeyCheck=at
            locked=keyguard?.isKeyguardLocked==true
        }
        return !locked && !lockShowing
    }
    private fun loadFont(id:String) {
        if(fontKey==id) return
        fontKey=id; font=null; fontJob?.cancel()
        if(id.isNotBlank()) fontJob=scope.launch {
            val value=withContext(Dispatchers.IO) { runCatching { PersonalFonts.load(app,id) }.getOrNull() }
            if(fontKey==id) font=value
        }
    }
    /** Return true only for an actually attached, visible capsule. */
    fun render(s:FloatingLyricsPlaybackSnapshot?,lines:List<LyricLine>,accent:Int,theme:Int,art:Bitmap?,
               inApp:Boolean,wide:Boolean,hideForEditor:Boolean,pausedFor:Long,at:Long):Boolean {
        val cfg=store.capsule.value
        val service=PlaybackService.activeInstance
        val song=s?.song
        if(service==null || song==null || !service.surfaceAlive()) { hide();return false }
        val leaving=departing && s.isPlaying && !app.lowPower && cfg.collapseOnExit
        val pill=allowed && (preview==0 || leaving) && !hideForEditor && visibleAllowed(at) &&
            SurfacePolicy.showCapsule(cfg,inApp && !leaving,wide,false,true,s.isPlaying,pausedFor,true)
        if(!pill) window?.hide()
        if(!pill && !lockShowing) { now.value=null;return false }
        val changed=song.key!=lastKey
        val lock=store.screen.value
        val showQuality=(pill && cfg.quality) || (lockShowing && !lock.privateMode && lock.audioInfo)
        if(changed || at-lastMeta>=850L) {
            lastKey=song.key;lastMeta=at
            liked=(pill || !lock.privateMode && lock.favorite) && app.history.mediaFavorite(song)
            quality=if(showQuality) qualityFor(app,song) else ""
        }
        loadFont(if(lockShowing || cfg.useLyricFont) app.settings.value.lyricFace else "")
        val pending=seeking?.position(song.key,s.positionMs,s.durationMs,at)
        if(pending==null)seeking=null
        val clock=if(pending==null)s else s.copy(positionMs=pending,capturedElapsedMs=at)
        val f=SurfaceFrame(clock,song,lines,SurfacePolicy.index(lines,clock.positionMs),accent,theme,art,font,
            service.surfaceDevice(),service.surfaceMode(),liked,quality,app.lowPower,pausedFor)
        if(lockShowing) now.value=f
        if(!pill) return false
        val host=window ?: CapsuleWindow(app).also { window=it }
        val entry=launchSource.takeIf { leaving }
        if(entry==null)launchSource?.page?.release()
        launchSource=null
        return host.show(f,cfg,entry)
    }
}

internal fun qualityFor(app:AuraApplication,song:Song):String {
    val owner=app.history.mediaOwner?.get()?.takeIf { it.current?.key==song.key } ?: return ""
    if(!song.cloud) return owner.localAudioDetails?.let { SourceQuality.badge(it,null) }.orEmpty()
    return if(owner.measuredInput==null) "" else btm.m.auraplayer.ui.player.playingBadge(owner,song.isQq)
}

internal fun surfaceCommand(app:AuraApplication,key:String,action:String) {
    val service=PlaybackService.activeInstance ?: return
    if(service.currentFloatingLyricsPlayback()?.song?.key!=key) return
    service.handleWidgetAction(Intent(action))
    if(action==WidgetActionReceiver.ACTION_TOGGLE_FAVORITE) app.floatingLyricsController.surfaces.invalidateMeta()
    app.floatingLyricsController.notifyPlaybackChanged()
}

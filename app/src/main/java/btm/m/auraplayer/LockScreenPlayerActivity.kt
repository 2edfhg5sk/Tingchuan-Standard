// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer

import android.app.KeyguardManager
import android.animation.ValueAnimator
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.LockEntry
import btm.m.auraplayer.data.LockLayout
import btm.m.auraplayer.playback.PlaybackService
import btm.m.auraplayer.ui.SurfacePolicy
import btm.m.auraplayer.ui.SurfaceFrame
import btm.m.auraplayer.ui.player.LockPlayerScreen
import btm.m.auraplayer.ui.player.LockPlayerTransition
import btm.m.auraplayer.ui.player.LocalLockTransition
import btm.m.auraplayer.ui.player.demoSurfaceFrame
import kotlinx.coroutines.delay

/** An isolated task without a navigation graph, account or library. Never dismisses the system keyguard. */
class LockScreenPlayerActivity:ComponentActivity() {
    companion object {
        internal const val PREPARE="btm.m.auraplayer.LOCK_PLAYER_PREPARE"
        internal const val CYCLE="wake_cycle"
        internal const val WAKE="btm.m.auraplayer.LOCK_PLAYER_WAKE"
        internal const val PREVIEW="btm.m.auraplayer.LOCK_PLAYER_PREVIEW"
        internal const val OPEN="btm.m.auraplayer.LOCK_PLAYER_OPEN"
    }
    private val app get()=application as AuraApplication
    private val surfaces get()=app.floatingLyricsController.surfaces
    private val locked get()=getSystemService(KeyguardManager::class.java)?.isKeyguardLocked==true
    internal var preview=false
        private set
    private var drawn=false
    private var resumed=false
    private var acknowledged=false
    private val automatic get()=intent?.action==PREPARE || intent?.action==WAKE
    private fun confirmVisible() {
        if(acknowledged || !drawn || !resumed || resting || isFinishing || isDestroyed || !hasWindowFocus() || !interactive) return
        if(openedLocked && !locked) { exitPage();return }
        if(!preview && locked) {
            surfaces.confirmVisible(this,automatic)
            openedLocked=true
        } else AppJournal.activity("LOCK_PLAYER","visible preview=$preview locked=false")
        acknowledged=true
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus && ready) confirmVisible()
    }
    private fun closeByUser() { surfaces.dismiss(this);exitPage() }
    private var openedLocked=false
    private var ready=false
    private var started=false
    private var resting by mutableStateOf(false)
    private var preparedFrame by mutableStateOf<SurfaceFrame?>(null)
    private fun prepareFrame() {
        // Build the same layout on a secured window before wake. No keep-awake flag, timer or screenshot.
        preparedFrame=if(resting && !preview && locked && !isFinishing)
            app.floatingLyricsController.lockSnapshot() else null
    }
    private var wakePass by mutableIntStateOf(0)
    private val interactive get()=getSystemService(PowerManager::class.java)?.isInteractive==true
    private fun exitPage() {
        if(isFinishing || isDestroyed) return
        if(preview) finish() else finishAndRemoveTask()
    }
    internal fun userPresent() { if(openedLocked) exitPage() }
    internal fun screenOff() {
        if(resting || isFinishing) return
        if(preview)surfaces.previewStoppedOnSleep()
        // Stop the progress clock and scene on sleep. Keep the layout for the next wake.
        resting=true
        wakePass++
        drawn=false
        acknowledged=false
        if(preview || !app.surfaceSettings.screen.value.enabled ||
            PlaybackService.activeInstance?.currentFloatingLyricsPlayback()?.isPlaying!=true) {
            exitPage()
            return
        }
        openedLocked=true
        prepareFrame()
    }
    internal fun screenOn() {
        if(!resting || isFinishing || !interactive) return
        val audio=getSystemService(AudioManager::class.java)
        if(!SurfacePolicy.canResumePage(locked,app.surfaceSettings.screen.value.enabled,
            PlaybackService.activeInstance?.currentFloatingLyricsPlayback()?.isPlaying==true,
            audio!=null && audio.mode!=AudioManager.MODE_NORMAL)) {
            exitPage()
            return
        }
        // onResume can run before the screen-on broadcast. Publish the live song in this turn.
        if(started) surfaces.resumeScreen(this)
        // Re-read playback before reusing the view tree. The queue can change while the display is off.
        if(preparedFrame!=null) preparedFrame=app.floatingLyricsController.lockSnapshot()
        resting=false
    }
    private fun route(i:Intent?):Boolean {
        val requested=i?.action ?: return false
        val guard=locked
        val config=app.surfaceSettings.screen.value
        if(requested==MainActivity.ACTION_MEDIA_PLAYER && !guard) {
            // Unlocked notification taps keep the existing "open from notification" preference.
            startActivity(Intent(this,MainActivity::class.java).setAction(MainActivity.ACTION_MEDIA_PLAYER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            return false
        }
        if(requested==PREVIEW)return !guard && interactive
        if(requested==WAKE || requested==PREPARE) return surfaces.receiveWake(
            i.getLongExtra(CYCLE,-1L),requested==PREPARE)
        if(!config.enabled || requested !in listOf(MainActivity.ACTION_MEDIA_PLAYER,OPEN))return false
        return requested!=OPEN || !guard
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        preview=intent?.action==PREVIEW
        setShowWhenLocked(!preview)
        if(!preview) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if(!route(intent)) { exitPage();return }
        openedLocked=locked || automatic
        resting=!interactive
        prepareFrame()
        ready=true
        enableEdgeToEdge()
        window.insetsController?.setSystemBarsAppearance(0,android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        window.isNavigationBarContrastEnforced=false
        setContent {
            val asleep=resting
            if(asleep && preparedFrame==null) return@setContent
            val cfg by app.surfaceSettings.screen.collectAsStateWithLifecycle()
            LaunchedEffect(cfg.showClock,preview) {
                val bars=WindowCompat.getInsetsController(window,window.decorView)
                bars.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if(cfg.showClock && !preview) bars.hide(WindowInsetsCompat.Type.statusBars())
                else bars.show(WindowInsetsCompat.Type.statusBars())
            }
            val live by surfaces.frames.collectAsStateWithLifecycle()
            val config by app.nowPlaying.state.collectAsStateWithLifecycle()
            // A stopped lifecycle collector may still contain the pre-sleep value for its first pass.
            val f=when {
                asleep -> preparedFrame
                preparedFrame!=null -> surfaces.frames.value ?: preparedFrame
                live!=null -> live
                preview -> remember { demoSurfaceFrame() }
                else -> null
            }
            if(!asleep && preparedFrame!=null && live!=null && live===surfaces.frames.value) {
                SideEffect { preparedFrame=null }
            }
            val animated=!asleep && !app.lowPower && !cfg.privateMode && cfg.layout!=LockLayout.QUIET && ValueAnimator.areAnimatorsEnabled()
            val transition=remember(wakePass,animated) { LockPlayerTransition(animated) }
            val requestClose:()->Unit={
                if(!animated || f==null) closeByUser() else transition.closing=true
            }
            BackHandler(enabled=!asleep,onBack=requestClose)
            LaunchedEffect(transition,transition.closing) {
                if(transition.closing) {
                    transition.disappear()
                    if(!resting && !isFinishing)closeByUser()
                }
            }
            LaunchedEffect(cfg.enabled,live==null,preview,asleep) {
                if(!preview && !cfg.enabled) exitPage()
                else if(!asleep && !preview && live==null) {
                    delay(1250)
                    if(!resting && interactive && surfaces.frames.value==null) exitPage()
                }
            }
            LaunchedEffect(live?.clock?.isPlaying,cfg.pausedSeconds,preview,asleep) {
                if(!asleep && !preview && live?.clock?.isPlaying==false && cfg.pausedSeconds>0) {
                    delay(cfg.pausedSeconds*1000L)
                    if(surfaces.frames.value?.clock?.isPlaying==false) exitPage()
                }
            }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                if(f!=null && (preview || cfg.enabled)) {
                    val pass=wakePass
                    CompositionLocalProvider(LocalLockTransition provides transition) {
                        Box(Modifier.fillMaxSize().then(transition.page).drawWithContent {
                            drawContent()
                            if(!asleep && !drawn && !resting && pass==wakePass && (preview || surfaces.frames.value!=null)) {
                                drawn=true
                                window.decorView.post { if(pass==wakePass)confirmVisible() }
                            }
                        }) {
                            LockPlayerScreen(app,f,cfg,config,preview,requestClose,asleep)
                        }
                    }
                    LaunchedEffect(transition) {
                        if(!transition.closing)transition.appear()
                    }
                }
            }
        }
        AppJournal.activity("LOCK_PLAYER","created preview=$preview locked=$locked resting=$resting auto=$automatic")
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        // A delayed automatic intent must not dismiss a valid manually opened page.
        if(!route(intent)) { if(intent.action!=WAKE && intent.action!=PREPARE) exitPage();return }
        val wasPreview=preview
        setIntent(intent);preview=intent.action==PREVIEW
        openedLocked=locked || automatic
        resting=!interactive
        prepareFrame()
        acknowledged=false
        if(wasPreview!=preview) recreate() else confirmVisible()
    }
    override fun onStart() {
        super.onStart()
        if(!ready || isFinishing)return
        screenOn()
        if(isFinishing)return
        started=true
        surfaces.showing(this,true)
    }
    override fun onResume() {
        super.onResume()
        if(!ready || isFinishing) return
        screenOn()
        resumed=true
        AppJournal.activity("LOCK_PLAYER","resumed locked=$locked preview=$preview interactive=$interactive")
        if(openedLocked && interactive && !locked) exitPage() else confirmVisible()
    }
    override fun onPause() {
        if(preview && !interactive)surfaces.previewStoppedOnSleep()
        resumed=false
        super.onPause()
    }
    override fun onStop() {
        if(started) {
            // onStop can precede SCREEN_OFF on vendor builds.
            if(!interactive && !isChangingConfigurations) screenOff()
            started=false
            surfaces.showing(this,false)
        }
        super.onStop()
        if(!resting && !preview && !isChangingConfigurations && !isFinishing) exitPage()
    }
}

package btm.m.auraplayer

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import btm.m.auraplayer.ui.Recovery
import kotlinx.coroutines.launch
import android.content.Intent
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import btm.m.auraplayer.ui.AuraRoot
import btm.m.auraplayer.ui.shouldStartIntro
import btm.m.auraplayer.ui.ProvideAuraHaptics
import btm.m.auraplayer.ui.ProvideHdrHighlights

class MainActivity : ComponentActivity() {
    companion object {
        internal const val ACTION_CAPSULE_PLAYER = "btm.m.auraplayer.CAPSULE_PLAYER"
        internal const val ACTION_LYRIC_VERSIONS = "btm.m.auraplayer.LYRIC_VERSIONS"
        const val ACTION_MEDIA_PLAYER = "btm.m.auraplayer.OPEN_PLAYER"
        const val ACTION_FLOATING_LYRICS_SETTINGS = "btm.m.auraplayer.OPEN_FLOATING_LYRICS_SETTINGS"
    }
    internal var playerPanelVisible = false
    internal var capsulePage = false
    internal var forcePlayerRequest by mutableIntStateOf(0); private set
    internal var lyricVersionsRequest by mutableIntStateOf(0); private set
    var mediaPlayerRequest by mutableIntStateOf(0); private set
    var floatingLyricsSettingsRequest by mutableIntStateOf(0); private set
    private val model by viewModels<AuraViewModel>()
    override fun onStart() {
        super.onStart()
        btm.m.auraplayer.data.AppJournal.record(btm.m.auraplayer.data.AppEvent.SCREEN_START)
    }
    private var launchingUi=false
    private var artwork: java.lang.ref.WeakReference<androidx.compose.ui.layout.LayoutCoordinates>?=null
    internal fun trackPlayerArtwork(position:androidx.compose.ui.layout.LayoutCoordinates) {
        artwork=java.lang.ref.WeakReference(position)
    }
    private fun coverOrigin():btm.m.auraplayer.ui.CapsuleOrigin? {
        val box=artwork?.get()?.takeIf { it.isAttached } ?: return null
        return runCatching {
            val w=box.size.width.toFloat()
            val h=box.size.height.toFloat()
            val middle=box.localToScreen(androidx.compose.ui.geometry.Offset(w*.5f,h*.5f))
            val edge=box.localToScreen(androidx.compose.ui.geometry.Offset(w,h*.5f))
            val side=2f*(edge-middle).getDistance()
            btm.m.auraplayer.ui.CapsuleOrigin(middle.x,middle.y,side).takeIf {
                it.x.isFinite() && it.y.isFinite() && it.side.isFinite() && it.side>0f
            }
        }.getOrNull()
    }
    override fun startActivityForResult(intent:Intent,requestCode:Int,options:Bundle?) {
        // Do not decorate an app-initiated settings page, document picker, login or permission dialog.
        launchingUi=true
        try { super.startActivityForResult(intent,requestCode,options) }
        catch(error:RuntimeException) { launchingUi=false;throw error }
    }
    override fun onResume() {
        super.onResume()
        launchingUi=false
    }
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val controller=(application as AuraApplication).floatingLyricsController
        controller.surfaces.leavingMain(!launchingUi && !isChangingConfigurations && !isInMultiWindowMode,
            coverOrigin(),this)
    }
    override fun onStop() {
        btm.m.auraplayer.data.AppJournal.record(btm.m.auraplayer.data.AppEvent.SCREEN_STOP)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { btm.m.auraplayer.data.AppJournal.flushForExport() }
        super.onStop()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        mediaPlayerRequest = savedInstanceState?.getInt("mediaPlayerRequest", 0) ?: 0
        floatingLyricsSettingsRequest = savedInstanceState?.getInt("floatingLyricsSettingsRequest", 0) ?: 0
        if (savedInstanceState == null) acceptMediaIntent(intent)
        val playIntro = shouldStartIntro(
            seen = getSharedPreferences("oobe", MODE_PRIVATE).getBoolean("sceneSeen", false),
            enabled = (application as AuraApplication).settings.value.introEnabled,
            restored = savedInstanceState != null,
            launcher = intent.action == null || intent.action == Intent.ACTION_MAIN,
            motionEnabled = android.animation.ValueAnimator.areAnimatorsEnabled(),
        )
        // The first Compose frame already draws the same vector. Avoid a second system zoom.
        if (playIntro) splashScreen.setOnExitAnimationListener { it.remove() }
        // The recovery lookup runs off the main thread. Don't display an empty activity in between.
        val decor = window.decorView
        var ready = false
        decor.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!ready) return false
                decor.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
        lifecycleScope.launch {
            val stamp=Recovery.previous(this@MainActivity)
            if(isFinishing || isDestroyed)return@launch
            ready = true
            if(stamp==null)openPlayerUi(playIntro) else {
                mediaPlayerRequest=0
                floatingLyricsSettingsRequest=0
                Recovery.show(this@MainActivity,stamp) { openPlayerUi(false) }
            }
        }
    }
    private fun openPlayerUi(playIntro: Boolean){
        setContent {
            val settings = model.settings.value
            ProvideHdrHighlights(
                window,
                requested = settings.hdrHighlights,
                coverArt = settings.hdrCoverArt,
                controlPeakGain = settings.hdrControlPeakGain,
            ) {
                ProvideAuraHaptics { AuraRoot(model, playIntro) }
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptMediaIntent(intent)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("mediaPlayerRequest", mediaPlayerRequest)
        outState.putInt("floatingLyricsSettingsRequest", floatingLyricsSettingsRequest)
        super.onSaveInstanceState(outState)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val effects = (application as? AuraApplication)?.effects
        if (effects != null && effects.isUsbExclusiveActive) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    effects.stepUsbVolume(increase = true, showHud = true)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    effects.stepUsbVolume(increase = false, showHud = true)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val effects = (application as? AuraApplication)?.effects
        if (effects != null && effects.isUsbExclusiveActive &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
    private fun acceptMediaIntent(intent: Intent?) {
        EntryGuard.opened(this,intent)
        when (intent?.action) {
            ACTION_LYRIC_VERSIONS -> lyricVersionsRequest++
            ACTION_MEDIA_PLAYER -> mediaPlayerRequest++
            ACTION_CAPSULE_PLAYER -> forcePlayerRequest++
            ACTION_FLOATING_LYRICS_SETTINGS -> floatingLyricsSettingsRequest++
        }
    }
}

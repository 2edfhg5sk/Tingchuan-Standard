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
import btm.m.auraplayer.ui.ProvideAuraHaptics
import btm.m.auraplayer.ui.ProvideHdrHighlights

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_MEDIA_PLAYER = "btm.m.auraplayer.OPEN_PLAYER"
        const val ACTION_FLOATING_LYRICS_SETTINGS = "btm.m.auraplayer.OPEN_FLOATING_LYRICS_SETTINGS"
    }
    var mediaPlayerRequest by mutableIntStateOf(0); private set
    var floatingLyricsSettingsRequest by mutableIntStateOf(0); private set
    private val model by viewModels<AuraViewModel>()
    override fun onStart() {
        super.onStart()
        btm.m.auraplayer.data.AppJournal.record(btm.m.auraplayer.data.AppEvent.SCREEN_START)
    }
    override fun onStop() {
        btm.m.auraplayer.data.AppJournal.record(btm.m.auraplayer.data.AppEvent.SCREEN_STOP)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { btm.m.auraplayer.data.AppJournal.checkpoint() }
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
        lifecycleScope.launch {
            val stamp=Recovery.previous(this@MainActivity)
            if(isFinishing || isDestroyed)return@launch
            if(stamp==null)openPlayerUi() else {
                mediaPlayerRequest=0
                floatingLyricsSettingsRequest=0
                Recovery.show(this@MainActivity,stamp,::openPlayerUi)
            }
        }
    }
    private fun openPlayerUi(){
        setContent {
            val settings = model.settings.value
            ProvideHdrHighlights(
                window,
                requested = settings.hdrHighlights,
                coverArt = settings.hdrCoverArt,
                controlPeakGain = settings.hdrControlPeakGain,
            ) {
                ProvideAuraHaptics { AuraRoot(model) }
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
        when (intent?.action) {
            ACTION_MEDIA_PLAYER -> mediaPlayerRequest++
            ACTION_FLOATING_LYRICS_SETTINGS -> floatingLyricsSettingsRequest++
        }
    }
}

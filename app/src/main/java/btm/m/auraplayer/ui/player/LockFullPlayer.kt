// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.R
import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.spatialcover.SpatialCoverResolveState
import btm.m.auraplayer.ui.*
import btm.m.auraplayer.widget.WidgetActionReceiver
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop

/** A projection of the existing FullPlayer. Keyguard owns the task, commands stay bound to one track. */
internal class LockedPlayback(
    val app:AuraApplication,val config:ScreenPlayerConfig,val frame:SurfaceFrame,val effects:LockEffects,
    val preview:Boolean,val words:Boolean,val canQuality:Boolean,val quality:()->Unit,val toggle:()->Unit,val close:()->Unit,
) {
    val canSeek get()=!preview && config.seek && frame.clock.durationMs>0
    fun seek(fraction:Float) {
        if(canSeek && fraction.isFinite()) PlaybackService.activeInstance?.surfaceSeek(frame.song.key,fraction.coerceIn(0f,1f))
    }
    private fun send(action:String,allowed:Boolean=true) {
        if(!preview && allowed) surfaceCommand(app,frame.song.key,action)
    }
    fun previous()=send(WidgetActionReceiver.ACTION_PREV,config.changeTrack)
    fun play()=send(WidgetActionReceiver.ACTION_PLAY_PAUSE)
    fun next()=send(WidgetActionReceiver.ACTION_NEXT,config.changeTrack)
    fun favorite()=send(WidgetActionReceiver.ACTION_TOGGLE_FAVORITE,config.favorite && !config.privateMode)
    fun mode()=send(WidgetActionReceiver.ACTION_CYCLE_PLAYBACK_MODE,config.changeMode)
}
internal val LocalLockedPlayback=compositionLocalOf<LockedPlayback?> { null }

@Composable internal fun LockedActions(lock:LockedPlayback,ink:Color,size:Dp,icon:Dp,
    arrangement:Arrangement.Horizontal,modifier:Modifier) {
    val cfg=lock.config
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=arrangement) {
        if(cfg.changeMode) {
            val (image,label)=when(lock.frame.mode) {
                SHUFFLE -> R.drawable.ic_player_shuffle to "随机播放"
                TRACK_LOOP -> R.drawable.ic_player_repeat_one to "单曲循环"
                SEQUENTIAL -> R.drawable.ic_player_sequential to "顺序播放"
                else -> R.drawable.ic_player_repeat to "列表循环"
            }
            PlayerButton(image,"$label，切换播放模式",ink,icon,size,lock::mode,!lock.preview)
        }
        if(cfg.favorite)PlayerButton(if(lock.frame.favorite)R.drawable.ic_player_favorite_on else R.drawable.ic_player_favorite,
            if(lock.frame.favorite)"取消收藏" else "收藏",if(lock.frame.favorite)Color(0xffff7b99) else ink,icon,size,lock::favorite,!lock.preview)
        if(lock.frame.device.isNotBlank()) BasicText(lock.frame.device,Modifier.widthIn(max=74.dp),
            style=TextStyle(color=ink.copy(.78f),fontSize=11.sp),maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}

@Composable internal fun LockedQuality(lock:LockedPlayback,ink:Color,modifier:Modifier) {
    val text=lock.frame.quality.takeIf { lock.config.audioInfo }.orEmpty().ifBlank { if(lock.canQuality)"音质" else "" }
    if(text.isNotBlank()) BasicText(text+(if(lock.canQuality)" ›" else ""),modifier.widthIn(max=122.dp).clip(CircleShape)
        .clickable(enabled=lock.canQuality,onClickLabel="切换音质",onClick=lock.quality).padding(horizontal=8.dp,vertical=4.dp),
        style=TextStyle(color=ink,fontSize=11.sp),maxLines=1,overflow=TextOverflow.Ellipsis)
}

@Composable internal fun LockFullPlayer(model:AuraViewModel,lock:LockedPlayback,dark:Boolean,duration:Int,
    swipe:Modifier,header:@Composable (Boolean)->Unit) {
    val app=lock.app
    val f=lock.frame
    val fx=lock.effects
    val pref=app.settings.value
    val config=fx.player
    val progress by animateFloatAsState(if(lock.words)1f else 0f,tween(duration),label="锁屏正在播放")
    // A separate, non-editing studio reads saved layout choices, never an editor open behind the keyguard.
    val studio=remember(app) { LayoutStudio(app) }
    val quiet=fx.reduced || !lock.config.motion
    ProvideAuraAppTheme(pref,coverArtwork=f.song.artwork) {
        CompositionLocalProvider(LocalLockedPlayback provides lock,LocalStudio provides studio,LocalLyricFace provides f.face,
            LocalLowPower provides quiet,LocalAdvancedMaterialEnabled provides (!pref.disableAdvancedMaterial && !fx.reduced)) {
            val style=LocalAuraColorStyle.current
            val seed=rememberPlayerArtworkColorSeed(f.song.artwork,style.isOklab)
            val palette=remember(seed) { monetCorePalettes(seed) }
            val ambient=remember(style,seed,dark){ if(style.isOklab)OklabThemeEngine.generatePlayerAmbient(seed,dark,style.palette) else null }
            val material=if(config.theme==PlayerTheme.MATERIAL)rememberPlayerExpressiveColors(seed,dark,style.isOklab,style.palette) else null
            val one=if(config.theme==PlayerTheme.ONE)rememberPlayerOneUiColors(seed,dark,style.isOklab,style.palette) else null
            val ink=material?.activeInk ?: one?.text ?: ambient?.activeInk ?: if(dark)Color.White else Color(palette.neutral.tone(10))
            val secondary=material?.secondaryInk ?: one?.subText ?: ambient?.secondaryInk ?: ink.copy(.79f)
            val base=resolvePlayerBaseColor(config.theme,config.materialBackground,palette,dark,material,one,ambient?.surface)
            val color=PlayerSurfaceStyle(dark,ink,secondary,ambient?.glowAccent)
            val surface=rememberLayerBackdrop()
            val backdrop=rememberKyantBackdropFromMiuix(surface)
            val weather=if(config.weatherSettings.enabled) rememberPlayerWeather(config.weatherSettings,fx.moving,dark,base) else null
            val expanded=remember { mutableFloatStateOf(1f) }
            val tilt=remember { mutableStateOf(Offset.Zero) }
            Box(Modifier.fillMaxSize().then(swipe)) {
                Box(Modifier.fillMaxSize().layerBackdrop(surface)) {
                    if(lock.config.tone==LockTone.FOLLOW && !fx.reduced) {
                        PlayerThemeBackground(f.song.artwork,palette,config,progress,animate=fx.moving,
                            playing=f.clock.isPlaying,weatherScene=weather,showListeningScene=fx.scene,runListeningScene=fx.moving && fx.scene,
                            expressive=material,oneUi=one,modifier=Modifier.fillMaxSize().background(base),isDark=dark,
                            useOklab=style.isOklab,oklabPaletteIndex=style.palette,seed=seed)
                        modImage("player",Modifier.fillMaxSize())
                    } else AmbientBackground(app,f.song.artwork,f.accent,lock.config,fx,dark,f.clock.isPlaying)
                }
                CompositionLocalProvider(LocalPlayerSurfaceStyle provides color,LocalControlRain provides weather.takeUnless { lock.words }) {
                    FullPlayer(model,progress,expanded,weather,config,!quiet,true,tilt,null,
                        miniColor=ink,miniSwipe=0f,miniWidth=344.dp,miniHeight=64.dp,miniControlClearance=110.dp,
                        onExpand={},swipeEnabled=false,onSwipeStart={},onSwipeDelta={},onSwipeRelease={},onSwipeCancel={},
                        onClose=lock.close,onLyrics=lock.toggle,queueOpen=false,lyricsOpen=lock.words,queueBlend=0f,backdrop=backdrop,
                        menuTint=ambient?.menuTint ?: base,coverPalette=palette,onLyricMenuExpanded={},miuixBackdrop=surface,
                        onMore={},spatialCoverRequested=false,spatialCoverState=SpatialCoverResolveState.Idle,
                        onToggleSpatialCover={},onQueue={},openSharePage={_,_,_->},expressive=material,oneUi=one)
                }
                BoxWithConstraints(Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal=18.dp)) {
                    header(maxWidth>=346.dp)
                }
            }
        }
    }
}

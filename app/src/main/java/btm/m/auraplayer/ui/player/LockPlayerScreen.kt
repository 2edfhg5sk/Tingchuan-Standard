// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.ui.player

import android.animation.ValueAnimator
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.R
import btm.m.auraplayer.data.*
import btm.m.auraplayer.lyrics.LyricLine
import btm.m.auraplayer.playback.*
import btm.m.auraplayer.ui.*
import btm.m.auraplayer.widget.WidgetActionReceiver
import coil3.compose.AsyncImage
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun demoSurfaceFrame(long:Boolean=false):SurfaceFrame {
    val song=Song(0L,"山间来信","听川","",duration=216000,uri="")
    val words=if(long)"沿着河岸走过很长的路，抬头刚好遇见星光" else "晚风掠过安静的河面"
    val n=words.length
    val lines=listOf(LyricLine("暮色停在屋檐",null,73000,86000,false,null,null,null),
        LyricLine(words,"The river at dusk",86000,96000,false,
            IntArray(n){86000+it*10000/n},IntArray(n){86000+(it+1)*10000/n},IntArray(n){it+1}),
        LyricLine("远处亮起一盏灯",null,96000,102000,false,null,null,null))
    val clock=FloatingLyricsPlaybackSnapshot(song,91300L,216000L,false,1f)
    return SurfaceFrame(clock,song,lines,1,0xff84dcd9.toInt(),0xff96adff.toInt(),null,null,"",LIST_LOOP,false,"",false)
}

@Composable private fun LockText(text:String,ink:Color,sp:Float,modifier:Modifier=Modifier,
    weight:FontWeight=FontWeight.Normal,center:Boolean=true,lines:Int=1) {
    BasicText(text,modifier,style=TextStyle(color=ink,fontSize=sp.sp,fontWeight=weight,
        textAlign=if(center) TextAlign.Center else TextAlign.Start),maxLines=lines,overflow=TextOverflow.Ellipsis)
}

@Composable internal fun AmbientBackground(app:AuraApplication,uri:String,seed:Int,c:ScreenPlayerConfig,
    fx:LockEffects,dark:Boolean,playing:Boolean) {
    val reduced=fx.reduced
    val motion=fx.moving
    val night=c.privateMode || c.layout==LockLayout.QUIET || c.tone==LockTone.NIGHT
    if(night) return
    val base=if(c.tone==LockTone.CUSTOM) c.custom else seed
    val top=mixInk(base,android.graphics.Color.BLACK,if(c.tone==LockTone.CUSTOM).18f else .48f)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(top),Color(mixInk(base,0xff06070d.toInt(),.9f))))))
    if(c.tone==LockTone.FOLLOW && c.revealArt) {
        val pref=app.settings.value
        val style=AuraColorStyle(mode=pref.colorExtractionMode,palette=pref.palette)
        CompositionLocalProvider(LocalLowPower provides reduced,
            LocalAdvancedMaterialEnabled provides (!pref.disableAdvancedMaterial && !reduced),
            LocalAuraColorStyle provides style) {
            val render=fx.player
            val lyricProgress by animateFloatAsState(if(fx.lyrics)1f else 0f,
                animationSpec=tween(if(motion)380 else 0),label="lock-lyrics")
            val palette=rememberPlayerMonetPalette(uri)
            val expressive=if(render.theme==PlayerTheme.MATERIAL) rememberPlayerExpressiveColors(seed,dark,style.isOklab,style.palette) else null
            val one=if(render.theme==PlayerTheme.ONE) rememberPlayerOneUiColors(seed,dark,style.isOklab,style.palette) else null
            PlayerThemeBackground(artwork=uri,palette=palette,config=render,compactProgress=lyricProgress,animate=motion,
                expressive=expressive,oneUi=one,isDark=dark,useOklab=style.isOklab,oklabPaletteIndex=style.palette,
                seed=seed,modifier=Modifier.fillMaxSize(),playing=playing,showListeningScene=fx.scene,runListeningScene=motion && fx.scene)
            modImage("player",Modifier.fillMaxSize())
        }
    } else if(c.tone==LockTone.BLUR && c.revealArt && uri.isNotBlank() && !reduced) {
        AsyncImage(model=uri,contentDescription=null,modifier=Modifier.fillMaxSize()
            .graphicsLayer { scaleX=1.16f;scaleY=1.16f;alpha=.68f }.blur(c.blur.dp),contentScale=ContentScale.Crop)
    }
    val veil=if(dark)Color.Black else Color.White
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(veil.copy(alpha=.31f),veil.copy(alpha=if(fx.lyrics).24f else .08f),veil.copy(alpha=.39f),veil.copy(alpha=.63f)))))
}

@Composable private fun LockImage(url:String) {
    val context=LocalContext.current
    val blend=LocalLockTransition.current?.animated==true
    val request=remember(url,context,blend) {
        val cached=findCachedArtworkMemoryEntry(SingletonImageLoader.get(context),url)
        ImageRequest.Builder(context).data(url).apply {
            if(cached!=null) placeholderMemoryCacheKey(cached.key)
            if(blend) crossfade(LOCK_IMAGE_BLEND_MS)
        }.build()
    }
    AsyncImage(model=request,contentDescription="专辑封面",contentScale=ContentScale.Crop,
        modifier=Modifier.fillMaxSize())
}

@Composable internal fun LockArt(uri:String,seed:Int,shape:LockCover,side:Dp,motion:Boolean) {
    val round=shape==LockCover.RECORD
    val print=shape==LockCover.PRINT
    val frame=if(round) CircleShape else RoundedCornerShape(if(print)side*.026f else side*.09f)
    Crossfade(uri,animationSpec=tween(if(motion)210 else 0),label="lock-cover") { url ->
        Box(Modifier.size(side).shadow(if(side>72.dp)18.dp else 3.dp,frame).clip(frame)
            .background(if(print)Color(0xfff3f0e9) else Color(mixInk(seed,0xff12141c.toInt(),.62f)))
            .then(if(print)Modifier.padding(start=side*.05f,end=side*.05f,top=side*.05f,bottom=side*.13f) else Modifier),
            contentAlignment=Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w=size.minDimension
                drawRect(Brush.linearGradient(listOf(Color(mixInk(seed,0xff172232.toInt(),.38f)),Color(0xff152533))))
                for(i in 1..8)drawCircle(Color.White.copy(alpha=.085f),w*i*.083f,
                    style=androidx.compose.ui.graphics.drawscope.Stroke(width=w*.0035f))
                drawCircle(Color(seed).copy(alpha=.62f),w*.226f)
                drawCircle(Color(0xff233245),w*.048f)
            }
            if(url.isNotBlank()) LockImage(url)
            if(round) Box(Modifier.fillMaxSize().border(side*.037f,Color.Black.copy(alpha=.41f),CircleShape))
            if(round) Box(Modifier.size(side*.09f).clip(CircleShape).background(Color(0xff12131a)).border(1.dp,Color.White.copy(.52f),CircleShape))
        }
    }
}

@Composable private fun LockArtwork(uri:String,seed:Int,shape:LockCover,side:Dp,fx:LockEffects,
    ink:Color,progress:Float,rotate:Boolean) {
    val theme=fx.player.coverTheme
    val framed=shape==LockCover.FOLLOW && theme.framed && side>76.dp && !fx.reduced
    val turning=shape==LockCover.RECORD && rotate && !fx.reduced && side>76.dp
    val spin=rememberTurn(turning && fx.moving,26f)
    Box(Modifier.size(side),contentAlignment=Alignment.Center) {
        if(!fx.reduced && side>76.dp) {
            val halo=remember(seed) { Brush.radialGradient(listOf(Color(seed).copy(.38f), Color(seed).copy(.14f),Color.Transparent)) }
            Box(Modifier.fillMaxSize().graphicsLayer { scaleX=1.45f;scaleY=1.45f }.background(halo))
        }
        if(framed) {
            FramedArtwork(theme,Modifier.fillMaxSize(),side*.076f,1f,fx.moving,Color(seed),ink,
                previous=null,next=null,progress={ progress }) { art,radius ->
                Box(art.clip(RoundedCornerShape(radius)).background(Color(mixInk(seed,0xff12141c.toInt(),.62f)))) {
                    if(uri.isBlank()) LockArt(uri,seed,LockCover.SQUARE,side,false)
                    else Crossfade(uri,animationSpec=tween(if(fx.moving)210 else 0),label="lock-framed") { url ->
                        LockImage(url)
                    }
                }
            }
        } else Box(Modifier.graphicsLayer { if(turning) rotationZ=360f*spin.value }) {
            LockArt(uri,seed,shape,side,fx.moving)
        }
    }
}

@Composable private fun ClockLabel(large:Boolean,ink:Color,asleep:Boolean) {
    val context=LocalContext.current
    val fmt=remember(context) { DateFormat.getTimeFormat(context) }
    val calendar=remember { SimpleDateFormat("M月d日  EEEE",Locale.getDefault()) }
    var time by remember(asleep) { mutableLongStateOf(System.currentTimeMillis()) }
    if(!asleep)LaunchedEffect(Unit) { while(true) { time=System.currentTimeMillis(); delay(60015L-time%60000) } }
    val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale
    Column(verticalArrangement=Arrangement.Center) {
        LockText(fmt.format(Date(time)),ink,if(large)26f/scale.coerceIn(1f,1.7f) else 18f/scale.coerceIn(1f,1.7f),weight=FontWeight.Medium)
        if(large) LockText(calendar.format(Date(time)),ink.copy(.76f),12f/scale.coerceIn(1f,1.7f))
    }
}

@Composable private fun TransportButton(icon:Int,label:String,ink:Color,enabled:Boolean,primary:Boolean=false,
    tight:Boolean=false,action:()->Unit) {
    val side=if(primary && !tight)66.dp else if(tight)43.dp else 48.dp
    Box(Modifier.size(side).clip(CircleShape).background(if(primary)ink else Color.Transparent)
        .clickable(enabled=enabled,onClickLabel=label,onClick=action),contentAlignment=Alignment.Center) {
        Image(painterResource(icon),label,Modifier.size(if(primary && !tight)27.dp else 21.dp),
            colorFilter=ColorFilter.tint(if(primary) if(ink==Color.White)Color(0xff131721) else Color.White else ink))
    }
}

@Composable internal fun LockTimeline(f:SurfaceFrame,fx:LockEffects,active:Color,ink:Color,seekable:Boolean,tight:Boolean) {
    var pending by remember(f.song.key,fx.glow,seekable) { mutableStateOf<Long?>(null) }
    Column(Modifier.fillMaxWidth()) {
        val bar=Modifier.fillMaxWidth().height(if(tight)34.dp else 44.dp)
        val duration=f.clock.durationMs
        val key=f.song.key
        if(fx.glow!=GlowProgressStyle.OFF && duration>0L) key(key) {
            val pos=(pending ?: f.clock.positionMs).toFloat()/duration
            GlowProgressSlider(style=fx.glow,value=pos,playing=fx.moving && pending==null,label="播放进度",
                accentColor=active,trackColor=ink.copy(.28f),isLightSurface=ink!=Color.White,
                waveform=null,active=fx.moving,modifier=bar.padding(horizontal=7.dp),enabled=seekable,
                onChange={ next -> pending=SurfacePolicy.seek(duration,next,key,key) },
                onFinished={
                    val target=pending
                    pending=null
                    if(seekable && target!=null) PlaybackService.activeInstance?.surfaceSeek(key,target.toFloat()/duration)
                })
        } else AndroidView(factory={ SurfaceTimeline(it) },modifier=bar,
            update={ it.onScrub={ v -> pending=v };it.update(f,active.toArgb(),fx.water,seekable) })
        if(!tight) Row(Modifier.fillMaxWidth().padding(horizontal=7.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            LockText(SurfacePolicy.time(pending ?: f.clock.positionMs),ink.copy(.73f),12f)
            LockText(if(f.clock.durationMs>0) SurfacePolicy.time(f.clock.durationMs) else "–:––",ink.copy(.73f),12f)
        }
    }
}

@Composable internal fun LockLyricsBlock(f:SurfaceFrame,c:ScreenPlayerConfig,ink:Color,accent:Color,full:Boolean,
    appearance:NowPlayingConfig,modifier:Modifier) {
    val base=if(full)24f else 18f
    val size=if(c.textSize>0)c.textSize.toFloat() else base*(1+appearance.mainLyricScalePercent/100f).coerceIn(.78f,1.45f)
    if(c.revealWords && f.lines.isNotEmpty()) {
        AndroidView(factory={ LockLyrics(it) },modifier=modifier,update={
            it.bind(f,c,ink.toArgb(),accent.toArgb(),size,full)
        })
    } else Box(modifier,contentAlignment=Alignment.Center) {
        if(!c.privateMode && !c.revealTitle && f.lines.isEmpty()) LockText("听川",ink.copy(.6f),16f)
    }
}

@Composable private fun LockMeta(f:SurfaceFrame,c:ScreenPlayerConfig,ink:Color,tight:Boolean,canQuality:Boolean,pageTap:Modifier,onQuality:()->Unit) {
    val extra=buildList {
        if(c.revealTitle && f.song.artist.isNotBlank())add(f.song.artist)
        if(!c.privateMode && f.device.isNotBlank())add(f.device)
    }.joinToString("  ·  ")
    Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.fillMaxWidth()) {
        LockText(if(c.revealTitle)f.song.title.ifBlank { "听川" } else "听川",ink,if(tight)18f else 23f,
            Modifier.fillMaxWidth().then(if(!c.revealArt)pageTap else Modifier),FontWeight.SemiBold)
        if(extra.isNotBlank() || canQuality || c.audioInfo && f.quality.isNotBlank() && !c.privateMode) {
            Row(Modifier.fillMaxWidth().heightIn(min=if(canQuality)42.dp else 26.dp),
                horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                if(extra.isNotBlank()) LockText(extra,ink.copy(.72f),13f,Modifier.weight(1f,false))
                if(!c.privateMode && (canQuality || c.audioInfo && f.quality.isNotBlank())) {
                    val quality=if(c.audioInfo)f.quality.ifBlank { "音质" } else "音质"
                    val action=if(canQuality)Modifier.clip(CircleShape).clickable(onClickLabel="切换音质",onClick=onQuality)
                        .padding(horizontal=10.dp,vertical=11.dp) else Modifier.padding(start=8.dp)
                    LockText(quality+(if(canQuality)" ›" else ""),ink.copy(.85f),11.5f,action.widthIn(max=139.dp),FontWeight.Medium)
                }
            }
        }
    }
}

@Composable private fun PrivateIdentity(side:Dp,ink:Color) {
    if(side>42.dp) {
        Box(Modifier.size(side),contentAlignment=Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val r=size.minDimension*.5f
                val hint=Color(0xff9ee8de)
                drawCircle(Brush.radialGradient(listOf(hint.copy(.20f),hint.copy(.055f),Color.Transparent),radius=r),r)
                for(i in 0..4) drawCircle(hint.copy(.22f-i*.038f),r*(.45f+i*.123f),
                    style=androidx.compose.ui.graphics.drawscope.Stroke(.7.dp.toPx()))
            }
            Image(painterResource(R.drawable.ic_sonora_mono),null,Modifier.size(side*.46f),colorFilter=ColorFilter.tint(ink))
        }
        Spacer(Modifier.height(10.dp))
    }
    LockText("听川",ink,21f,weight=FontWeight.SemiBold)
    LockText("隐私模式",ink.copy(.68f),13f,Modifier.padding(top=5.dp))
}

@Composable private fun LockControls(app:AuraApplication,f:SurfaceFrame,c:ScreenPlayerConfig,ink:Color,tight:Boolean,
    preview:Boolean) {
    fun send(action:String) { if(!preview)surfaceCommand(app,f.song.key,action) }
    val hasRight=c.favorite && !c.privateMode
    val extras=c.changeMode || hasRight
    Row(Modifier.fillMaxWidth().height(if(tight)48.dp else 76.dp),horizontalArrangement=Arrangement.SpaceEvenly,
        verticalAlignment=Alignment.CenterVertically) {
        if(c.changeMode) {
            val (icon,title)=when(f.mode) {
                SHUFFLE -> R.drawable.ic_player_shuffle to "随机播放"
                TRACK_LOOP -> R.drawable.ic_player_repeat_one to "单曲循环"
                SEQUENTIAL -> R.drawable.ic_player_sequential to "顺序播放"
                else -> R.drawable.ic_player_repeat to "列表循环"
            }
            TransportButton(icon,"$title，切换播放模式",ink.copy(.82f),!preview) { send(WidgetActionReceiver.ACTION_CYCLE_PLAYBACK_MODE) }
        } else if(extras) Spacer(Modifier.width(48.dp))
        if(c.changeTrack) TransportButton(R.drawable.ic_player_previous,"上一首",ink,!preview) { send(WidgetActionReceiver.ACTION_PREV) }
        TransportButton(if(f.clock.isPlaying) R.drawable.ic_player_pause else R.drawable.ic_player_play,
            if(f.clock.isPlaying)"暂停" else "播放",ink,!preview,true,tight) { send(WidgetActionReceiver.ACTION_PLAY_PAUSE) }
        if(c.changeTrack) TransportButton(R.drawable.ic_player_next,"下一首",ink,!preview) { send(WidgetActionReceiver.ACTION_NEXT) }
        if(c.favorite && !c.privateMode) {
            TransportButton(if(f.favorite)R.drawable.ic_player_favorite_on else R.drawable.ic_player_favorite,
                if(f.favorite)"取消收藏" else "收藏",if(f.favorite)Color(0xffff7b99) else ink.copy(.84f),!preview) {
                send(WidgetActionReceiver.ACTION_TOGGLE_FAVORITE)
            }
        } else if(extras) Spacer(Modifier.width(48.dp))
    }
}

@Composable private fun LockedQualityChoices(app:AuraApplication,key:String,close:()->Unit) {
    val model=app.history.mediaOwner?.get()?.takeIf { it.current?.key==key }
    val choices=model?.playbackLevels.orEmpty()
    val context=LocalContext.current
    androidx.activity.compose.BackHandler(onBack=close)
    Box(Modifier.fillMaxSize().background(Color.Black.copy(.72f)).clickable(onClick=close).safeDrawingPadding(),
        contentAlignment=Alignment.BottomCenter) {
        Column(Modifier.widthIn(max=460.dp).fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(26.dp))
            .background(Color(0xff191b22)).verticalScroll(rememberScrollState()).padding(16.dp)) {
            LockText("播放音质",Color.White,18f,Modifier.fillMaxWidth().padding(12.dp),FontWeight.SemiBold)
            if(choices.isEmpty()) LockText("请解锁后在播放器中选择音质",Color.White.copy(.7f),14f,Modifier.fillMaxWidth())
            for(choice in choices) {
                val label=if(choice.require24Bit)"24 位无损" else qualityName(choice.quality,model?.current?.isQq==true)
                LockText(label+if(choice.sourceOption)" · 音源可尝试" else "",Color.White,16f,
                    Modifier.fillMaxWidth().clickable {
                        val service=PlaybackService.activeInstance
                        val options=app.surfaceSettings.screen.value
                        if(options.enabled && options.allowQuality && !options.privateMode && model!=null && model.current?.key==key &&
                            service?.currentFloatingLyricsPlayback()?.song?.key==key && choice in model.playbackLevels) {
                            model.selectQuality(choice.quality,choice.require24Bit,choice.sourceOption)
                            if(model.qualityPrompt!=null) android.widget.Toast.makeText(context,"请解锁后在播放器确认音源",android.widget.Toast.LENGTH_SHORT).show()
                        }
                        close()
                    }.padding(vertical=14.dp))
            }
            LockText("返回",Color(0xffa8dad8),15f,Modifier.fillMaxWidth().clickable(onClick=close).padding(vertical=15.dp))
        }
    }
}

@Composable internal fun LockPlayerScreen(app:AuraApplication,f:SurfaceFrame,settings:ScreenPlayerConfig,
    player:NowPlayingConfig,preview:Boolean,exit:()->Unit,asleep:Boolean=false) {
    var lyrics by remember(settings.layout,settings.canSwitchPage) { mutableStateOf(settings.layout==LockLayout.LYRICS) }
    var quality by remember(f.song.key) { mutableStateOf(false) }
    val c=remember(settings,asleep) { if(asleep)settings.atRest() else settings }
    val full=c.canSwitchPage && lyrics
    val quiet=c.layout==LockLayout.QUIET || c.privateMode
    val eco=f.reduced || !ValueAnimator.areAnimatorsEnabled()
    val fx=remember(c,player,eco,f.clock.isPlaying,full) { LockEffects.resolve(c,player,eco,f.clock.isPlaying,full) }
    val dark=quiet || !c.revealArt || c.tone!=LockTone.FOLLOW || fx.lyrics || player.resolveDarkTheme(isSystemInDarkTheme())
    val ink=if(dark) Color.White else Color(0xff171920)
    val seed=if(c.revealArt)f.accent else 0xff78c7c5.toInt()
    val accent=if(dark) Color(mixInk(seed,android.graphics.Color.WHITE,.6f)) else Color(mixInk(seed,android.graphics.Color.BLACK,.68f))
    val shape=c.shape
    val progress=(f.clock.positionMs.toFloat()/f.clock.durationMs.coerceAtLeast(1L)).coerceIn(0f,1f)
    val canQuality=c.allowQuality && f.song.cloud && !c.privateMode && !preview
    val switch={ if(c.canSwitchPage) lyrics=!lyrics }
    val cover=f.song.artwork.takeIf { c.revealArt }.orEmpty()
    val owner=if(c.mirrorPlayer) app.history.mediaOwner?.get()?.takeIf { it.current?.key==f.song.key } else null
    // A swipe only returns to Keyguard. System authentication always stays with the OS.
    var pull by remember { mutableFloatStateOf(0f) }
    val transition=LocalLockTransition.current
    val onDismiss by rememberUpdatedState(exit)
    val swipe=Modifier.pointerInput(f.song.key,preview,quality,transition) {
        if(preview || quality) return@pointerInput
        val threshold=minOf(90.dp.toPx(),size.height*.165f)
        try {
            detectVerticalDragGestures(
                onDragStart={ pull=0f },
                onDragCancel={ pull=0f },
                onDragEnd={
                    if(pull>=threshold) onDismiss() else pull=0f
                },
                onVerticalDrag={ change,dy ->
                    pull=(pull-dy).coerceIn(0f,threshold*1.5f)
                    if(pull>0f)change.consume()
                },
            )
        } finally { if(transition?.closing!=true)pull=0f }
    }.graphicsLayer {
        if(!eco && pull>0f) {
            translationY=-pull*.38f
            alpha=1f-(pull/420.dp.toPx()).coerceAtMost(.32f)
        }
    }
    val duration=if(eco)0 else 410
    // The artwork is the page control. Do not put a click handler on a lyric row or on the whole page.
    val pageTap=if(c.canSwitchPage) Modifier.clickable(onClickLabel=if(full)"返回大封面" else "查看滚动歌词",onClick=switch) else Modifier
    @Composable fun Artwork(side:Dp,thumbnail:Boolean=false,modifier:Modifier=Modifier) {
        Box(modifier.size(side).then(transition?.cover ?: Modifier).then(pageTap),contentAlignment=Alignment.Center) {
            if(thumbnail || quiet) LockArt(cover,seed,shape,side,false)
            else LockArtwork(cover,seed,shape,side,fx,ink,progress,c.rotateRecord)
        }
    }
    @Composable fun Header(compact:Boolean,wide:Boolean,withThumb:Boolean=false) {
        Row(Modifier.fillMaxWidth().height(if(compact)44.dp else 60.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(if(wide)10.dp else 5.dp)) {
            if(withThumb) Artwork(40.dp,true)
            Box(Modifier.weight(1f)) {
                when {
                    preview -> LockText(if(wide)"听川  /  效果预览" else "预览",ink.copy(.85f),14f)
                    c.showClock -> ClockLabel(wide && !compact,ink,asleep)
                    else -> LockText("听川",ink.copy(.78f),14f)
                }
            }
            LockText(if(preview)"完成" else if(wide && !compact)"上滑收起" else "收起",ink,14f,
                Modifier.clip(CircleShape).background(ink.copy(.1f)).clickable(onClickLabel="关闭锁屏播放器",onClick=exit)
                    .padding(horizontal=15.dp,vertical=12.dp))
        }
    }
    if(owner!=null) {
        val lock=LockedPlayback(app,c,f,fx,preview,full,canQuality,{quality=true},switch,exit)
        LockFullPlayer(owner,lock,dark,duration,swipe) { wide -> Header(true,wide) }
    } else {
        AmbientBackground(app,cover,seed,c,fx,dark,f.clock.isPlaying)
        BoxWithConstraints(Modifier.fillMaxSize().then(swipe).safeDrawingPadding(),contentAlignment=Alignment.Center) {
            val roomHeight=maxHeight
            val landscape=maxWidth>maxHeight*1.16f
            val pad=if(maxWidth<340.dp)12.dp else 24.dp
            val small=maxHeight<515.dp || maxWidth<300.dp || landscape
            val short=maxHeight<321.dp
            val panelWidth=minOf(maxWidth-pad*2,if(landscape)790.dp else 494.dp).coerceAtLeast(1.dp)
            Column(Modifier.width(panelWidth).fillMaxHeight().padding(vertical=if(small)0.dp else 14.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                val headerArt=c.canSwitchPage && c.revealArt && roomHeight<340.dp
                Header(small,panelWidth>=346.dp,headerArt)
                if(c.privateMode) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
                        PrivateIdentity(minOf(panelWidth*.65f,roomHeight*.34f,(roomHeight-281.dp).coerceAtLeast(0.dp),195.dp),ink)
                    }
                } else BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val body=if((asleep || fx.reduced) && !f.reduced) f.copy(reduced=true) else f
                    val bodyHeight=maxHeight
                    val left=minOf(panelWidth*.38f,bodyHeight*.93f,310.dp)
                    val visible=c.revealArt && !headerArt && bodyHeight>=80.dp
                    val split=landscape && panelWidth>=430.dp && !quiet && visible && left>=68.dp
                    val side=when {
                        !visible -> 0.dp
                        split -> left
                        quiet -> 65.dp
                        else -> minOf(panelWidth*.88f,bodyHeight*.64f,344.dp,(bodyHeight-133.dp).coerceAtLeast(48.dp))
                    }
                    val thumb=if(visible)minOf(if(small)40.dp else 48.dp,side) else 0.dp
                    val top=if(split)(bodyHeight-side)*.5f else ((bodyHeight-side-129.dp)*.225f).coerceIn(0.dp,64.dp)
                    val slide=animateFloatAsState(if(full)1f else 0f,tween(duration),label="锁屏封面移动")
                    Crossfade(full,Modifier.fillMaxSize(),tween(duration),label="锁屏歌词与封面") { words ->
                        Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(pad)) {
                            if(split && !words) Spacer(Modifier.width(left))
                            Column(Modifier.weight(1f).fillMaxHeight(),horizontalAlignment=Alignment.CenterHorizontally) {
                                when {
                                    words -> {
                                        if(visible)Spacer(Modifier.height(thumb+if(small)4.dp else 12.dp))
                                        if(bodyHeight>112.dp || !c.revealArt) LockMeta(f,c,ink,true,canQuality,pageTap) { quality=true }
                                        Spacer(Modifier.height(6.dp))
                                    }
                                    else -> {
                                        if(!split && visible)Spacer(Modifier.height(top+side+if(small)10.dp else 23.dp))
                                        else Spacer(Modifier.weight(.36f))
                                        LockMeta(f,c,ink,small,canQuality,pageTap) { quality=true }
                                    }
                                }
                                val lyricsBox=Modifier.fillMaxWidth().weight(1f).graphicsLayer {
                                    val offset=if(words)1f-slide.value else -slide.value
                                    translationY=offset*16.dp.toPx()
                                    alpha=if(words)CapsuleMotion.step(slide.value,.38f,.94f) else 1f-CapsuleMotion.step(slide.value,0f,.63f)
                                }
                                if(words && f.lines.isEmpty())Box(lyricsBox,contentAlignment=Alignment.Center) {
                                    LockText("暂无歌词",ink.copy(.65f),18f)
                                } else LockLyricsBlock(body,c,ink,accent,words,player,lyricsBox)
                            }
                        }
                    }
                    // One artwork, one decode and one hit area for both pages. It follows the same
                    // path in reverse when tapped again, including in the two-column layout.
                    if(visible) Artwork(side,modifier=Modifier.size(side).graphicsLayer {
                        val t=slide.value
                        val cur=side+(thumb-side)*t
                        transformOrigin=TransformOrigin(0f,0f)
                        scaleX=cur/side;scaleY=scaleX
                        translationX=if(split)((panelWidth-thumb)*.5f*t).toPx() else ((panelWidth-cur)*.5f).toPx()
                        translationY=(top*(1f-t)).toPx()
                    })
                }
                LockTimeline(f,if(asleep)fx.copy(water=false) else fx,accent,ink,c.seek && !preview,short)
                Spacer(Modifier.height(if(small)2.dp else 10.dp))
                LockControls(app,f,c,ink,small || panelWidth<290.dp,preview)
                if(!small) Spacer(Modifier.height(12.dp))
            }
        }
    }
    if(quality && canQuality) LockedQualityChoices(app,f.song.key) { quality=false }
}

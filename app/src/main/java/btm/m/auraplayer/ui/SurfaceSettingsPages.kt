// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.LockScreenPlayerActivity
import btm.m.auraplayer.data.*
import btm.m.auraplayer.playback.PlaybackService
import btm.m.auraplayer.ui.player.demoSurfaceFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable private fun RangeOption(title:String,n:Int,from:Int,to:Int,base:Int,unit:String="",zero:String="",change:(Int)->Unit) {
    SliderPreference(title,n.toFloat(),from.toFloat()..to.toFloat(),
        if(n==0 && zero.isNotEmpty()) zero else "$n$unit",defaultValue=base.toFloat().coerceIn(from.toFloat(),to.toFloat())) {
        val next=it.roundToInt().coerceIn(from,to)
        if(n!=next)change(next)
    }
}
@Composable private fun <T:Enum<T>> SelectOption(title:String,options:List<T>,value:T,name:(T)->String,change:(T)->Unit) {
    GlassDropdownPreference(title,options.map(name),options.indexOf(value).coerceAtLeast(0),backdrop=LocalToolbarBackdrop.current) { change(options[it]) }
}
@Composable private fun ActionOption(title:String,value:PillAction,action:(PillAction)->Unit) {
    SelectOption(title,PillAction.entries,value,{it.title},action)
}
@Composable private fun CapsuleSample(app:AuraApplication,c:CapsuleConfig) {
    var long by rememberSaveable { mutableStateOf(false) }
    val type=app.settings.value.lyricFace
    val face by produceState<android.graphics.Typeface?>(null,type,c.useLyricFont) {
        value=if(c.useLyricFont)withContext(Dispatchers.IO) { runCatching { PersonalFonts.load(app,type) }.getOrNull() } else null
    }
    val f=remember(long,face,c.quality) { demoSurfaceFrame(long).copy(face=face,quality=if(c.quality)"示例 · 无损" else "") }
    val density=LocalDensity.current
    val w=with(density){ 340.dp.roundToPx() };val h=with(density){ 110.dp.roundToPx() }
    Box(Modifier.fillMaxWidth().height(146.dp).clip(RoundedCornerShape(26.dp)).background(Brush.linearGradient(listOf(
        Color(0xff203749),Color(0xff4e808a),Color(0xffbc9e84))))
        .clickable(onClickLabel="切换歌词长短"){long=!long},contentAlignment=Alignment.Center) {
        AndroidView(factory={ CapsuleView(it) },modifier=Modifier.fillMaxWidth().height(110.dp),update={ v ->
            v.bind(f,c,v.width.takeIf { it>0 } ?: w,h)
        })
        BasicText("轻触切换长短句",Modifier.align(Alignment.BottomCenter).padding(bottom=10.dp),
            style=TextStyle(fontSize=11.sp,color=Color.White.copy(.88f)))
    }
}

@Composable internal fun CapsuleSettingsPage(page:String,padding:PaddingValues,open:(String)->Unit) {
    val context=LocalContext.current
    val app=context.applicationContext as AuraApplication
    val store=app.surfaceSettings
    val c by store.capsule.collectAsState()
    val slots by store.savedSlots.collectAsState()
    var granted by remember { mutableStateOf(FloatingLyricsBrandAdapter.canDrawOverlays(context)) }
    var pending by rememberSaveable { mutableStateOf(false) }
    var permission by remember { mutableStateOf(false) }
    var saveSlot by remember { mutableIntStateOf(0) }
    var inkPreview by remember { mutableStateOf<Int?>(null) }
    var materialPreview by remember { mutableStateOf<Int?>(null) }
    val controller=app.floatingLyricsController
    LifecycleResumeEffect(Unit) {
        granted=FloatingLyricsBrandAdapter.canDrawOverlays(context)
        if(pending && granted)controller.selectFloating(FloatingMode.CAPSULE,true)
        pending=false
        controller.surfaces.previewing(true)
        onPauseOrDispose { controller.surfaces.previewing(false) }
    }
    LazyColumn(pageContentModifier(),contentPadding=padding,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item("sample") { CapsuleSample(app,c.copy(surface=materialPreview ?: c.surface,customInk=inkPreview ?: c.customInk)) }
        when(page) {
            "lyric_capsule" -> {
                item { Group("灵动歌词胶囊") {
                    SwitchPreference("开启胶囊",when {
                        !granted -> "跨应用显示需要悬浮窗权限，关闭不影响系统灵动岛"
                        c.locked -> "位置已锁定，轻点展开，长按解锁"
                        c.hideInApp -> "播放时离开听川显示。单击${c.tap.title}，双击${c.doubleTap.title}"
                        else -> "播放期间显示，使用系统灵动岛时也可开启"
                    },c.enabled && granted) { on ->
                        if(on && !granted)permission=true else controller.selectFloating(FloatingMode.CAPSULE,on)
                    }
                    if(c.enabled && !granted) Preference("取消启用","已失去悬浮窗权限，关闭后授权也不会自动出现") {store.update { it.copy(enabled=false) }}
                    SwitchPreference("歌曲封面回缩","回到桌面时，当前歌曲的封面沿弧线回到胶囊。单独开启时不读取界面画面。",c.foldCover) { v ->
                        store.update { it.withExit(cover=v) }
                    }
                    SwitchPreference("界面回缩","适用于听川各页面，仅在内存中短暂使用当前页缩略图。登录、受保护页面及隐私模式使用纯色轮廓。",c.foldPage) { v ->
                        store.update { it.withExit(page=v) }
                    }
                    if(c.collapseOnExit) {
                        RangeOption("回缩时长",c.foldDuration,FOLD_MIN_MS,FOLD_MAX_MS,FOLD_DEFAULT_MS," ms") { v -> store.update { it.copy(foldDuration=v) } }
                        PermissionNote("退出时收进胶囊",(if(c.foldCover && c.foldPage)"界面先缩为歌曲封面，再落入胶囊。" else "")+
                            "播放时生效。省电或关闭系统动画时直接显示胶囊。桌面的退出动画由系统控制。")
                    }
                    Preference("悬浮歌词","经典悬浮歌词和灵动胶囊共用一个开关，切换样式保留各自设置") { open("floating_lyrics") }
                    SelectOption("样式",PillStyle.entries,c.style,{it.title}) { v -> store.update { it.styled(v) } }
                    SwitchPreference("锁定防误触","锁定位置和滑动手势。轻点胶囊仍可展开控制，长按胶囊解锁。",c.locked,c.enabled && granted) { v -> store.update { it.copy(locked=v) } }
                } }
                item { Group("外观") {
                    Preference("尺寸与位置","自适应宽度、屏幕边距、横竖屏独立位置") { open("capsule_geometry") }
                    Preference("背景与材质","取色、磨砂、阴影与轮廓") { open("capsule_surface") }
                    Preference("歌词与文字","字号、逐字高亮、翻译与音译") { open("capsule_words") }
                    Preference("封面与播放信息","唱片、时间、水纹进度、音质") { open("capsule_art") }
                    Preference("过渡与动效","动态背景、光效、弹性、换句和转速") { open("capsule_motion") }
                } }
                item { Group("使用方式") {
                    Preference("手势操作","单击、双击、长按与左右滑动") { open("capsule_actions") }
                    Preference("显示规则","暂停、横屏与听川内的显示方式") { open("capsule_visibility") }
                    Preference("我的预设","保存或恢复个人配置") { open("capsule_presets") }
                } }
            }
            "capsule_geometry" -> {
                item { Group("胶囊大小") {
                    SwitchPreference("根据整句宽度伸缩","长句跟随演唱进度移动",c.adaptive) { v->store.update { it.copy(adaptive=v) } }
                    RangeOption("基础高度",c.height,32,64,40," dp") {v->store.update { it.copy(height=v) }}
                    if(c.adaptive)RangeOption("最小宽度",c.minWidth,20,c.maxWidth,32,"%") {v->store.update { it.copy(minWidth=v) }}
                    RangeOption(if(c.adaptive)"最大宽度" else "显示宽度",c.maxWidth,52,96,87,"%") {v->store.update { it.copy(maxWidth=v) }}
                } }
                item { Group("安全区内定位") {
                    RangeOption("水平偏移",c.horizontal,-100,100,0,"%","居中") {v->store.update { it.copy(horizontal=v) }}
                    RangeOption("竖屏顶部间距",c.top,0,160,7," dp") {v->store.update { it.copy(top=v,portraitPos=-1) }}
                    RangeOption("横屏顶部间距",c.landscapeTop,0,160,5," dp") {v->store.update { it.copy(landscapeTop=v,landscapePos=-1) }}
                    SwitchPreference("允许拖动位置","慢拖调整高度，快速上滑进入迷你状态",c.drag) { v->store.update { it.copy(drag=v) } }
                    Preference("恢复默认位置",if(c.portraitPos>=0 || c.landscapePos>=0)"已记住拖动位置，调整间距即可恢复顶部定位" else "避开挖孔和状态栏，顶部居中") {
                        store.update { it.copy(top=7,landscapeTop=5,horizontal=0,portraitPos=-1,landscapePos=-1) }
                    }
                } }
            }
            "capsule_surface" -> item { Group("材质参数") {
                ThemeSeedColorPreference("背景颜色",materialPreview ?: c.surface,{materialPreview=it},{materialPreview=null}) {v->
                    materialPreview=null;store.update { it.copy(surface=v) }
                }
                SwitchPreference("混入封面色",checked=c.tinted) { v->store.update { it.copy(tinted=v) } }
                RangeOption("背景不透明度",c.opacity,30,100,79,"%") {v->store.update { it.copy(opacity=v) }}
                RangeOption("背景模糊",c.blur,0,48,17," dp","关闭") {v->store.update { it.copy(blur=v) }}
                RangeOption("边缘描线",c.edge,0,60,11,"%") {v->store.update { it.copy(edge=v) }}
                RangeOption("顶部高光",c.glare,0,40,9,"%") {v->store.update { it.copy(glare=v) }}
                RangeOption("阴影强度",c.shadow,0,60,16,"%") {v->store.update { it.copy(shadow=v) }}
                Preference("磨砂兼容性","系统不支持窗口模糊或处于省电模式时保留半透明背景。实际模糊请在桌面查看。",enabled=false){}
            } }
            "capsule_words" -> {
                item { Group("内容") {
                    SelectOption("主要内容",PillText.entries,c.text,{it.title}) {v->store.update { it.copy(text=v) }}
                    SwitchPreference("双行显示",checked=c.second || c.text==PillText.BOTH,enabled=c.text!=PillText.BOTH) {v->store.update { it.copy(second=v) }}
                    if(c.second && c.text==PillText.LYRIC)SelectOption("第二行",PillSub.entries,c.sub,{it.title}) {v->store.update { it.copy(sub=v) }}
                    SwitchPreference("逐字高亮","仅在歌词带有逐字时间时启用",c.sweep) {v->store.update { it.copy(sweep=v) }}
                } }
                item { Group("文字") {
                    RangeOption("字号",c.size,11,24,14," sp") {v->store.update { it.copy(size=v) }}
                    RangeOption("字间距",c.letterSpace,0,12,2,"%") {v->store.update { it.copy(letterSpace=v) }}
                    SwitchPreference("跟随听川歌词字体",checked=c.useLyricFont) {v->store.update { it.copy(useLyricFont=v) }}
                    SwitchPreference("加粗",checked=c.bold) {v->store.update { it.copy(bold=v) }}
                    SelectOption("高亮颜色",PillColor.entries,c.color,{it.title}) {v->store.update { it.copy(color=v) }}
                    if(c.color==PillColor.CUSTOM)ThemeSeedColorPreference("自定义高亮",inkPreview ?: c.customInk,{inkPreview=it},{inkPreview=null}) {v->
                        inkPreview=null;store.update { it.copy(customInk=v) }
                    }
                } }
            }
            "capsule_art" -> {
                item { Group("专辑封面") {
                    SwitchPreference("显示专辑封面",checked=c.cover) {v->store.update { it.copy(cover=v) }}
                    if(c.cover) {
                        SwitchPreference("圆形唱片",checked=c.round) {v->store.update { it.copy(round=v) }}
                        RangeOption("封面尺寸上限",c.coverSize,20,54,30," dp") {v->store.update { it.copy(coverSize=v) }}
                        SwitchPreference("封面进度环",checked=c.ring) {v->store.update { it.copy(ring=v) }}
                    }
                } }
                item { Group("播放信息") {
                    SwitchPreference("竖向播放时间",checked=c.time) {v->store.update { it.copy(time=v) }}
                    SwitchPreference("竖向进度条",checked=c.progress) {v->store.update { it.copy(progress=v) }}
                    SwitchPreference("听川水纹","沿歌词下方显示进度，省电时简化为细线",c.ripple) {v->store.update { it.copy(ripple=v) }}
                    SwitchPreference("实际音质","有可确认的音质且副行空闲时显示，投放时优先显示设备",c.quality) {v->store.update { it.copy(quality=v) }}
                } }
            }
            "capsule_motion" -> {
                item { Group("过渡与动效") {
                SelectOption("换句动画",PillMotion.entries,c.motion,{it.title}) {v->store.update {
                    if(v==PillMotion.NONE)it.copy(motion=v,foldPage=false,foldCover=false) else it.copy(motion=v)
                }}
                if(c.motion!=PillMotion.NONE) {
                    RangeOption("过渡时长",c.transition,100,600,300," ms") {v->store.update { it.copy(transition=v) }}
                    RangeOption("伸缩弹性",c.spring,0,40,12,"%") {v->store.update { it.copy(spring=v) }}
                    if(c.cover && c.round)RangeOption("唱片每圈用时",c.secondsPerTurn,0,60,28," 秒","不旋转") {v->store.update { it.copy(secondsPerTurn=v) }}
                }
                } }
                item { Group("胶囊光效") {
                    SelectOption("动态背景",PillAmbience.entries,c.ambience,{it.title}) {v->store.update { it.copy(ambience=v) }}
                    SelectOption("内部光效",PillLight.entries,c.light,{it.title}) {v->store.update { it.copy(light=v) }}
                    if(c.ambience!=PillAmbience.NONE || c.light!=PillLight.NONE) {
                        RangeOption("光效强度",c.lightStrength,0,100,55,"%") {v->store.update { it.copy(lightStrength=v) }}
                        RangeOption("流动速度",c.lightSpeed,25,200,100,"%") {v->store.update { it.copy(lightSpeed=v) }}
                        PermissionNote("亮屏耗电",if(c.motion==PillMotion.NONE)"即时切换模式只显示静态效果。开启换句动画后可预览流动。"
                            else "光效随封面取色。亮屏播放时会增加耗电，暂停时静止，熄屏或省电时停止刷新。")
                    }
                } }
            }
            "capsule_actions" -> item { Group("手势映射") {
                PermissionNote("点外部收起","展开后，轻触胶囊外部会收起控制面板，点击仍会传给下方应用。")
                ActionOption("单击",c.tap){v->store.update { it.copy(tap=v) }}
                ActionOption("双击胶囊",c.doubleTap){v->store.update { it.copy(doubleTap=v) }}
                ActionOption("长按",c.longPress){v->store.update { it.copy(longPress=v) }}
                ActionOption("向左滑",c.left){v->store.update { it.copy(left=v) }}
                ActionOption("向右滑",c.right){v->store.update { it.copy(right=v) }}
                ActionOption("点击封面",c.coverTap){v->store.update { it.copy(coverTap=v) }}
                Preference("恢复默认手势","快速上滑可以收起或还原胶囊") {
                    val d=CapsuleConfig()
                    store.update { it.copy(tap=d.tap,doubleTap=d.doubleTap,longPress=d.longPress,left=d.left,right=d.right,coverTap=d.coverTap) }
                }
            } }
            "capsule_visibility" -> item { Group("播放时显示") {
                SwitchPreference("听川内隐藏","关闭后同时停用歌曲封面回缩和界面回缩",c.hideInApp) {v->store.update {
                    it.copy(hideInApp=v,foldCover=v && it.foldCover,foldPage=v && it.foldPage)
                }}
                SwitchPreference("横屏时隐藏",checked=c.hideLandscape) {v->store.update { it.copy(hideLandscape=v) }}
                SwitchPreference("间奏自动收起","有时间轴时，前奏和长间奏显示迷你唱片",c.autoMini) {v->store.update { it.copy(autoMini=v) }}
                RangeOption("暂停后隐藏",c.pauseSeconds,0,60,4," 秒","保留显示") {v->store.update { it.copy(pauseSeconds=v) }}
                Preference("自动显示与机型权限","悬浮窗、后台运行与通知设置") {open("lock_access")}
                Preference("悬浮窗权限",if(granted)"已允许" else "前往系统设置授权"){ FloatingLyricsBrandAdapter.openOverlayPermissionSettings(context) }
            } }
            "capsule_presets" -> {
                for(i in 1..3) item { Group("个人预设 $i") {
                    Preference(if(slots[i-1])"覆盖当前预设" else "保存到这里","保存样式、位置、手势与显示规则") { saveSlot=i }
                    if(slots[i-1]) Preference("使用预设 $i","保留当前开关与防误触状态") { store.restore(i) }
                } }
                item { Group("默认配置") { Preference("恢复全部默认设置","保留开启状态和已保存的个人预设") { saveSlot=-1 } } }
            }
        }
    }
    AuraConfirmationDialog(show=permission,title="允许显示灵动歌词胶囊？",
        summary="需要允许听川显示在其他应用上层。胶囊随播放状态显示，不需要通知读取或无障碍权限。",
        confirmLabel="前往设置",onDismissRequest={ permission=false }) {
        permission=false;pending=true
        if(!FloatingLyricsBrandAdapter.openOverlayPermissionSettings(context)) {
            pending=false; Toast.makeText(context,"请在系统设置中为听川开启悬浮窗权限",Toast.LENGTH_LONG).show()
        }
    }
    AuraConfirmationDialog(show=saveSlot!=0,title=if(saveSlot<0)"恢复默认配置？" else "保存到个人预设 $saveSlot？",
        summary=if(saveSlot<0)"保留已保存的预设与当前开关。" else "此位置原有的设置将被替换。",
        confirmLabel=if(saveSlot<0)"恢复" else "保存",onDismissRequest={ saveSlot=0 }) {
        if(saveSlot<0) store.update { SurfaceCodec.initialCapsule().copy(enabled=it.enabled,locked=it.locked) } else store.save(saveSlot)
        saveSlot=0
    }
}

@Composable private fun LockSample(c:ScreenPlayerConfig,preview:()->Unit) {
    val base=when {
        c.privateMode || c.layout==LockLayout.QUIET || c.tone==LockTone.NIGHT -> Color.Black
        c.tone==LockTone.CUSTOM -> Color(mixInk(c.custom,0xff0c1220.toInt(),.36f))
        else -> Color(0xff39596a)
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
        .background(Brush.linearGradient(listOf(base,Color(0xff11141a)))).clickable(onClickLabel="预览锁屏播放器",onClick=preview)
        .padding(horizontal=22.dp,vertical=20.dp),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        if(c.revealArt && c.layout!=LockLayout.LYRICS)
            btm.m.auraplayer.ui.player.LockArt("",0xff84dcd9.toInt(),c.shape,if(c.layout==LockLayout.ART)64.dp else 38.dp,false)
        if(c.revealTitle) BasicText("山间来信   ·   听川",style=TextStyle(fontSize=14.sp,color=Color.White.copy(.84f)))
        if(c.revealWords) BasicText("晚风掠过安静的河面",style=TextStyle(fontSize=if(c.textSize>0)c.textSize.sp else 18.sp,
            color=Color.White,fontWeight=FontWeight.Medium))
        if(c.privateMode) BasicText("听川  ·  隐私模式",style=TextStyle(fontSize=18.sp,color=Color.White))
        BasicText("轻触查看全屏效果",style=TextStyle(fontSize=12.sp,color=Color.White.copy(.7f)))
    }
}

@Composable private fun LockLayoutChoice(c:ScreenPlayerConfig,apply:(LockLayout)->Unit) {
    SelectOption("布局",LockLayout.entries,c.layout,{it.title}){v->if(v!=c.layout) apply(v)}
    when(c.layout) {
        LockLayout.ART -> PermissionNote("沉浸播放器","突出专辑封面和当前一句歌词，轻点封面展开滚动歌词。")
        LockLayout.LYRICS -> PermissionNote("歌词沉浸","轻点小封面返回大封面，轻点歌词不会换页。")
        LockLayout.FULL -> PermissionNote("完整正在播放 · 较高耗电",if(!c.mirrorPlayer)
            "已按隐私设置精简页面。关闭隐私模式并允许显示歌名和封面后可使用完整布局。"
            else "播放中沿用播放器布局、封面、歌词、场景和进度效果。选择时开启动态效果，亮屏时耗电与发热会增加，可在锁屏外观中关闭。熄屏停止绘制。仅保留播放操作，不显示队列、菜单和分享。播放器不可用时显示简化页面。")
        LockLayout.QUIET -> PermissionNote("极简省电","黑色背景，保留基本播放信息和控制。")
    }
}

@Composable internal fun LockPlayerSettingsPage(page:String,padding:PaddingValues,open:(String)->Unit) {
    val context=LocalContext.current
    val app=context.applicationContext as AuraApplication
    val store=app.surfaceSettings
    val c by store.screen.collectAsState()
    val result by store.lockResult.collectAsState()
    var access by remember { mutableStateOf(LockAccess.read(context)) }
    LifecycleResumeEffect(Unit) {
        access=LockAccess.read(context)
        onPauseOrDispose { }
    }
    var previewColor by remember { mutableStateOf<Int?>(null) }
    val preview={ context.startActivity(Intent(context,LockScreenPlayerActivity::class.java).setAction(LockScreenPlayerActivity.PREVIEW)) }
    LazyColumn(pageContentModifier(),contentPadding=padding,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item("sample"){ LockSample(c.copy(custom=previewColor ?: c.custom),preview) }
        when(page) {
            "lock_player" -> {
                item { Group("锁屏播放器") {
                    SwitchPreference("启用锁屏播放器","开启后默认在播放时自动尝试，保留系统安全锁，不点亮屏幕",c.enabled) {v->
                        store.updateScreen { it.copy(entry=if(v)LockEntry.AUTO else LockEntry.OFF) }
                    }
                    if(c.enabled) {
                        SelectOption("显示方式",LockEntry.entries.drop(1),c.entry,{it.title}) {v->store.updateScreen { it.copy(entry=v) }}
                        if(c.entry==LockEntry.AUTO || c.entry==LockEntry.PLAYER) {
                            Preference("自动显示与机型权限",access.recommendation(c.notice,result) ?: if(result==LockResult.NONE) "检查悬浮窗、锁屏通知、后台弹出和机型设置" else result.explanation()) { open("lock_access") }
                        }
                        Preference("打开专属播放器",when(c.entry) {
                            LockEntry.AUTO -> "播放时亮屏尝试显示，受系统限制时可轻触媒体卡片进入"
                            LockEntry.PLAYER -> "正在播放界面锁屏后尝试恢复，系统也可能要求先解锁"
                            else -> "也可点击系统锁屏媒体卡片进入，部分系统会先要求解锁"
                        }) {
                            if(PlaybackService.activeInstance?.surfaceAlive()==true)
                                context.startActivity(Intent(context,LockScreenPlayerActivity::class.java).setAction(LockScreenPlayerActivity.OPEN))
                            else Toast.makeText(context,"请先播放歌曲，或轻触上方预览",Toast.LENGTH_SHORT).show()
                        }
                    }
                    LockLayoutChoice(c) { v->store.updateScreen { it.withLayout(v) } }
                } }
                item { Group("自定义") {
                    Preference("锁屏外观","主题、封面、歌词与动态效果") { open("lock_looks") }
                    Preference("操作与隐私",if(c.privateMode)"隐私模式已开启" else "控制权限、信息显示与暂停后收起") { open("lock_privacy") }
                    if(!c.enabled || c.entry==LockEntry.MANUAL) Preference("自动显示与机型权限","查看权限、通知入口与上次检查结果") { open("lock_access") }
                    PermissionNote("显示说明","自动显示受手机系统限制。也可先手动打开专属播放器再锁屏，或轻触系统媒体卡片。")
                } }
            }
            "lock_looks" -> {
                item { Group("背景与封面") {
                    LockLayoutChoice(c) { v->store.updateScreen { it.withLayout(v) } }
                    if(c.layout!=LockLayout.QUIET) {
                        SelectOption("背景",LockTone.entries,c.tone,{it.title}) {v->store.updateScreen { it.copy(tone=v) }}
                        if(c.tone==LockTone.CUSTOM)ThemeSeedColorPreference("自定义色调",previewColor ?: c.custom,{previewColor=it},{previewColor=null}) {v->
                            previewColor=null;store.updateScreen { it.copy(custom=v) }
                        }
                        if(c.tone==LockTone.BLUR)RangeOption("虚化程度",c.blur,0,60,32," dp") {v->store.updateScreen { it.copy(blur=v) }}
                        SwitchPreference("动态效果 · 较高耗电","亮屏播放时启用。场景、粒子、旋转和辉光叠加会增加耗电与发热，熄屏暂停，省电时简化。",c.motion) {v->store.updateScreen { it.copy(motion=v) }}
                        if(c.tone==LockTone.FOLLOW) {
                            SwitchPreference("听歌场景","沿用正在播放设置中的场景和动态插画",c.showScenes) {v->store.updateScreen { it.copy(showScenes=v) }}
                            SwitchPreference("歌词主题","沿用歌词页背景。轻点封面切换页面，隐藏封面时可点歌名切换。",c.lyricBackdrop) {v->store.updateScreen { it.copy(lyricBackdrop=v) }}
                            if(c.motion) SwitchPreference("天气与粒子","沿用播放器选择，实时天气按本地时段呈现，不额外联网",c.showWeather) {v->store.updateScreen { it.copy(showWeather=v) }}
                        }
                    }
                    if(!c.mirrorPlayer) SelectOption("封面形状",LockCover.entries,c.shape,{it.title}) {v->store.updateScreen { it.copy(shape=v) }}
                    if(!c.mirrorPlayer && c.motion && c.shape==LockCover.RECORD && c.layout!=LockLayout.QUIET) SwitchPreference("旋转唱片","暂停播放时停转",c.rotateRecord) {v->store.updateScreen { it.copy(rotateRecord=v) }}
                    SelectOption("进度样式",LockProgress.entries,c.progressStyle,{it.title}) {v->store.updateScreen { it.copy(progressStyle=v,ripple=v!=LockProgress.LINE) }}
                    if(c.progressStyle==LockProgress.FOLLOW) PermissionNote("跟随正在播放","开启动态效果后沿用播放器辉光进度。未选辉光时使用水纹，隐私或省电时用细线。")
                    SwitchPreference("显示时钟",checked=c.showClock) {v->store.updateScreen { it.copy(showClock=v) }}
                } }
                item { Group("歌词") {
                    SwitchPreference("跟随播放器字号",checked=c.textSize==0) {v->store.updateScreen { it.copy(textSize=if(v)0 else 20) }}
                    if(c.textSize!=0)RangeOption("歌词字号",c.textSize,14,32,20," sp") {v->store.updateScreen { it.copy(textSize=v) }}
                    SwitchPreference("逐字高亮",checked=c.sweep) {v->store.updateScreen { it.copy(sweep=v) }}
                    SwitchPreference("显示翻译或音译",checked=c.translation) {v->store.updateScreen { it.copy(translation=v) }}
                } }
            }
            "lock_privacy" -> {
                item { Group("信息显示") {
                    SwitchPreference("隐私模式","专属页面隐藏歌曲信息、歌词、封面和设备名。系统卡片请在手机通知设置中管理。",c.privateMode){v->store.updateScreen { it.copy(privateMode=v) }}
                    if(!c.privateMode) {
                        SwitchPreference("歌名与歌手",checked=c.showTitle) {v->store.updateScreen { it.copy(showTitle=v) }}
                        SwitchPreference("专辑封面与取色",checked=c.showCover) {v->store.updateScreen { it.copy(showCover=v) }}
                        SwitchPreference("歌词",checked=c.showLyrics) {v->store.updateScreen { it.copy(showLyrics=v) }}
                        SwitchPreference("音质信息",checked=c.audioInfo) {v->store.updateScreen { it.copy(audioInfo=v) }}
                    }
                } }
                item { Group("允许的操作") {
                    SwitchPreference("切换歌曲",checked=c.changeTrack) {v->store.updateScreen { it.copy(changeTrack=v) }}
                    SwitchPreference("调整进度",checked=c.seek) {v->store.updateScreen { it.copy(seek=v) }}
                    SwitchPreference("切换播放模式",checked=c.changeMode) {v->store.updateScreen { it.copy(changeMode=v) }}
                    if(!c.privateMode) {
                        SwitchPreference("收藏与取消收藏","会更改当前歌曲的收藏状态",c.favorite) {v->store.updateScreen { it.copy(favorite=v) }}
                        SwitchPreference("切换音质","只提供当前曲目已有的音质选项，需要额外授权的操作请解锁后完成",c.allowQuality) {v->store.updateScreen { it.copy(allowQuality=v) }}
                    }
                    RangeOption("暂停后收起",c.pausedSeconds,0,120,20," 秒","不自动收起") {v->store.updateScreen { it.copy(pausedSeconds=v) }}
                } }
            }
        }
    }
}

@Composable internal fun PermissionNote(title:String,summary:String) {
    val scheme=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        top.yukonga.miuix.kmp.basic.Text(title,fontSize=15.sp,fontWeight=FontWeight.Medium)
        top.yukonga.miuix.kmp.basic.Text(summary,color=scheme.onSurfaceVariantSummary,fontSize=13.sp)
    }
}

@Composable internal fun LockPermissionsPage(padding:PaddingValues) {
    val context=LocalContext.current
    val app=context.applicationContext as AuraApplication
    val store=app.surfaceSettings
    val cfg by store.screen.collectAsState()
    val status by store.lockResult.collectAsState()
    val brand=remember { FloatingLyricsBrandAdapter.detectBrand() }
    var guideBrand by rememberSaveable { mutableStateOf(brand) }
    val guide=remember(guideBrand) { LockGuide.forPhone(guideBrand) }
    var access by remember { mutableStateOf(LockAccess.read(context)) }
    fun refresh() { access=LockAccess.read(context) }
    fun open(result:Boolean) {
        if(!result) Toast.makeText(context,"请在手机设置中搜索听川，打开应用信息",Toast.LENGTH_LONG).show()
    }
    val askNotifications=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh()
        if(!it)Toast.makeText(context,"已保留当前设置，仍可使用系统媒体控制",Toast.LENGTH_SHORT).show()
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(cfg.notice,cfg.entry,access.notifications) {
        if(cfg.notice && access.notifications && (cfg.entry==LockEntry.AUTO || cfg.entry==LockEntry.PLAYER)) {
            LockEntryNotice(app).ensureChannel()
            refresh()
        }
    }
    LazyColumn(pageContentModifier(),contentPadding=padding,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item { Group("亮屏检查") {
            PermissionNote("上次自动显示",status.explanation())
            PermissionNote("如何验证",when(cfg.entry) {
                LockEntry.OFF,LockEntry.MANUAL -> "当前为「${cfg.entry.title}」。请在锁屏播放器中选择「智能自动显示」，播放时熄屏，再亮屏并暂不解锁。"
                LockEntry.PLAYER -> "当前为「播放器锁屏继承」。请停留在正在播放界面，播放时先熄屏，再亮屏并暂不解锁。"
                LockEntry.AUTO -> "播放时先熄屏，再亮屏并暂不解锁。预览、手动打开不会计为自动成功。"
            })
            Preference("重新检查","从系统设置返回也会自动检查。厂商专有开关需手动核对。") {
                refresh()
                Toast.makeText(context,"已更新系统可读取的状态",Toast.LENGTH_SHORT).show()
            }
        } }
        item { Group("本机 · "+FloatingLyricsBrandAdapter.brandDisplayName(brand)) {
            SelectOption("机型说明",FloatingLyricsBrand.entries,guideBrand,{FloatingLyricsBrandAdapter.brandDisplayName(it)}) { guideBrand=it }
            if(guideBrand!=brand) PermissionNote("正在查看其他机型的说明","权限状态和系统设置入口仍对应本机。")
            Preference("后台弹出与锁屏显示 · 手动核对",guide.permission) {
                open(FloatingLyricsBrandAdapter.openBrandPermissionsSettings(context))
            }
            Preference("悬浮窗 · "+if(access.overlay)"已允许" else "未允许",
                "胶囊和悬浮歌词需要此权限，也有助于自动显示。手动播放页可单独使用。") {
                open(FloatingLyricsBrandAdapter.openOverlayPermissionSettings(context))
            }
            Preference("锁屏通知 · 手动核对",guide.card) { open(FloatingLyricsBrandAdapter.notifications(context,false)) }
            Preference("当前安装版的应用信息","如有多个同名应用，请核对包名后授权。\n${context.packageName}") {
                open(FloatingLyricsBrandAdapter.details(context))
            }
        } }
        item { Group("自动显示未确认时") {
            SwitchPreference("临时静音入口","锁屏仍在时提示轻触打开，不含曲目信息。解锁或超时后移除。",cfg.notice) { v -> store.updateScreen { it.copy(notice=v) } }
            if(cfg.notice) {
                val state=when {
                    !access.notifications -> "通知未允许"
                    !access.channel -> "入口通知类别已关"
                    !access.lockAllowed -> "类别不在锁屏显示"
                    else -> "通知已允许"
                }
                Preference("入口通知 · $state","普通通知用于临时入口。系统媒体卡片单独管理，通知获准后仍需检查锁屏通知。") {
                    if(!access.notifications) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else open(FloatingLyricsBrandAdapter.notifications(context,true))
                }
                if(!access.notifications) Preference("打开通知设置","系统未弹出请求时，可从这里手动开启") {
                    open(FloatingLyricsBrandAdapter.notifications(context,false))
                }
            }
        } }
        item { Group("播放也会中断时") {
            val state=when {
                access.restricted -> "系统限制后台运行"
                access.exempt -> "系统电池优化已豁免"
                else -> "按系统电池策略运行"
            }
            Preference(state,guide.battery) { open(FloatingLyricsBrandAdapter.openBatteryOptimizationSettings(context)) }
            PermissionNote("按需设置","放宽后台限制可能增加耗电。自动显示受限时，可在播放中手动打开专属播放器再锁屏，或点按系统媒体卡片。")
        } }
    }
}

internal fun LockResult.explanation()=when(this) {
    LockResult.NONE -> "还没有完成一次亮屏检查"
    LockResult.VISIBLE -> "锁定时已绘制播放内容，且窗口获得了焦点"
    LockResult.UNCONFIRMED -> "没有收到锁定窗口的显示回执。请检查后台弹出、锁屏显示和临时通知。"
    LockResult.NOTICE -> "未确认自动显示，已提交通知入口。能否显示取决于锁屏通知设置。"
    LockResult.MANUAL -> "自动检查期间已手动进入，未确认自动显示"
    LockResult.DISMISSED -> "用户已收起播放页"
    LockResult.UNLOCKED -> "确认显示前已解锁，可能是快速解锁"
    LockResult.NO_GUARD -> "没有检测到系统锁屏，请检查锁定延时或快速解锁"
    LockResult.INACTIVE -> "检查时已熄屏、暂停或进入通话"
}


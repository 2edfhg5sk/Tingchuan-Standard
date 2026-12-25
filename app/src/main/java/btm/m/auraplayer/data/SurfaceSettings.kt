// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

internal enum class PillStyle(val title:String) {
    CLASSIC("灵动经典"), RIVER("听川水纹"), GLASS("雾面玻璃"), RECORD("流光唱片"), MINIMAL("极简纯净"), DOUBLE("双行沉浸")
}
internal enum class PillColor(val title:String) { WHITE("月白"), COVER("跟随封面"), THEME("跟随主题"), CUSTOM("自定义") }
internal enum class PillText(val title:String) { LYRIC("同步歌词"), TITLE("歌曲信息"), BOTH("歌词与歌名") }
internal enum class PillSub(val title:String) { AUTO("翻译优先"), ROMA("音译优先"), NEXT("下一句"), ARTIST("歌手与歌名") }
internal enum class PillAmbience(val title:String) { NONE("纯色"), AURORA("极光"), TIDE("潮汐"), STARS("星野") }
internal enum class PillLight(val title:String) { NONE("关闭"), BREATHE("呼吸光晕"), SHEEN("掠影扫光"), COMET("彗尾描边") }
internal enum class PillMotion(val title:String) { SLIDE("上移淡入"), FADE("柔和淡入"), NONE("即时切换") }
internal enum class PillAction(val title:String) {
    EXPAND("展开或收起"), PLAY("播放或暂停"), NEXT("下一首"), PREVIOUS("上一首"), LIKE("收藏或取消"),
    PLAYER("打开播放器"), MINI("迷你模式"), MORE("快捷菜单"), LOCK("锁定防误触"), NONE("无操作")
}
internal enum class LockEntry(val title:String) {
    OFF("关闭"), MANUAL("手动进入"), PLAYER("播放器锁屏继承"), AUTO("智能自动显示")
}
internal enum class LockProgress(val title:String) { FOLLOW("跟随正在播放"), RIVER("听川水纹"), LINE("简洁细线") }
internal enum class FloatingMode(val title:String) { CAPSULE("灵动歌词胶囊"), DESKTOP("经典悬浮歌词") }
internal enum class LockResult { NONE, VISIBLE, UNCONFIRMED, NOTICE, MANUAL, DISMISSED, UNLOCKED, NO_GUARD, INACTIVE }
internal enum class LockLayout(val title:String) {
    ART("沉浸播放器"), LYRICS("歌词沉浸"), FULL("完整正在播放"), QUIET("极简省电")
}
internal enum class LockTone(val title:String) { FOLLOW("跟随播放器"), BLUR("封面虚化"), COLOR("封面取色"), NIGHT("纯黑"), CUSTOM("自定义色调") }
internal enum class LockCover(val title:String) { FOLLOW("跟随播放器"), SQUARE("圆角封面"), RECORD("唱片"), PRINT("相纸") }

internal const val FOLD_MIN_MS=180
internal const val FOLD_DEFAULT_MS=320
internal const val FOLD_MAX_MS=1200

internal data class CapsuleConfig(
    val enabled:Boolean=false,
    val locked:Boolean=false,
    val style:PillStyle=PillStyle.CLASSIC,
    val text:PillText=PillText.LYRIC,
    val color:PillColor=PillColor.WHITE,
    val customInk:Int=0xffa6e4ff.toInt(),
    val surface:Int=0xff171821.toInt(),
    val tinted:Boolean=false,
    val opacity:Int=79,
    val blur:Int=17,
    val edge:Int=11,
    val shadow:Int=16,
    val glare:Int=9,
    val height:Int=40,
    val minWidth:Int=32,
    val maxWidth:Int=87,
    val adaptive:Boolean=true,
    val top:Int=7,
    val landscapeTop:Int=5,
    val horizontal:Int=0,
    val portraitPos:Int=-1,
    val landscapePos:Int=-1,
    val size:Int=14,
    val bold:Boolean=false,
    val letterSpace:Int=2,
    val useLyricFont:Boolean=true,
    val sweep:Boolean=true,
    val second:Boolean=false,
    val sub:PillSub=PillSub.AUTO,
    val cover:Boolean=true,
    val round:Boolean=true,
    val coverSize:Int=30,
    val secondsPerTurn:Int=28,
    val ring:Boolean=false,
    val time:Boolean=true,
    val progress:Boolean=true,
    val ripple:Boolean=false,
    val quality:Boolean=false,
    val ambience:PillAmbience=PillAmbience.NONE,
    val light:PillLight=PillLight.NONE,
    val lightStrength:Int=55,
    val lightSpeed:Int=100,
    val motion:PillMotion=PillMotion.SLIDE,
    val transition:Int=300,
    val spring:Int=12,
    val tap:PillAction=PillAction.EXPAND,
    val doubleTap:PillAction=PillAction.PLAYER,
    val longPress:PillAction=PillAction.MORE,
    val left:PillAction=PillAction.NEXT,
    val right:PillAction=PillAction.PREVIOUS,
    val coverTap:PillAction=PillAction.PLAYER,
    val drag:Boolean=true,
    val hideInApp:Boolean=true,
    val hideLandscape:Boolean=false,
    val pauseSeconds:Int=4,
    val coexist:Boolean=false,
    val autoMini:Boolean=true,
    val foldCover:Boolean=false,
    val foldPage:Boolean=false,
    val foldDuration:Int=FOLD_DEFAULT_MS,
) {
    val collapseOnExit get()=foldCover || foldPage
    fun withExit(cover:Boolean=foldCover,page:Boolean=foldPage):CapsuleConfig {
        val on=cover || page
        return copy(foldCover=cover,foldPage=page,hideInApp=hideInApp || on,
            motion=if(on && motion==PillMotion.NONE)PillMotion.SLIDE else motion)
    }
    val hasLighting get()=lightStrength>0 && (light!=PillLight.NONE || ambience!=PillAmbience.NONE)
    fun safe(): CapsuleConfig {
        val maximum=maxWidth.coerceIn(52,96)
        return copy(locked=enabled && locked, customInk=customInk or -0x1000000, surface=surface or -0x1000000,
            opacity=opacity.coerceIn(30,100), blur=blur.coerceIn(0,48), edge=edge.coerceIn(0,60),
            shadow=shadow.coerceIn(0,60), glare=glare.coerceIn(0,40), height=height.coerceIn(32,64),
            minWidth=minWidth.coerceIn(20,maximum), maxWidth=maximum, top=top.coerceIn(0,160),
            landscapeTop=landscapeTop.coerceIn(0,160), horizontal=horizontal.coerceIn(-100,100),
            portraitPos=portraitPos.coerceIn(-1,1000), landscapePos=landscapePos.coerceIn(-1,1000),
            size=size.coerceIn(11,24), letterSpace=letterSpace.coerceIn(0,12), coverSize=coverSize.coerceIn(20,54),
            secondsPerTurn=secondsPerTurn.coerceIn(0,60), transition=transition.coerceIn(100,600),
            lightStrength=lightStrength.coerceIn(0,100),lightSpeed=lightSpeed.coerceIn(25,200),
            foldDuration=foldDuration.coerceIn(FOLD_MIN_MS,FOLD_MAX_MS),spring=spring.coerceIn(0,40),pauseSeconds=pauseSeconds.coerceIn(0,60))
    }
    fun styled(next:PillStyle):CapsuleConfig {
        val standard=CapsuleConfig(style=next)
        val look=when(next) {
            PillStyle.CLASSIC -> standard
            PillStyle.RIVER -> standard.copy(ambience=PillAmbience.AURORA,light=PillLight.COMET,surface=0xff0c1c25.toInt(),tinted=true,opacity=94,blur=23,edge=14,
                ring=true,secondsPerTurn=0,height=46,color=PillColor.COVER,time=false,progress=false,ripple=true)
            PillStyle.GLASS -> standard.copy(ambience=PillAmbience.TIDE,light=PillLight.SHEEN,surface=0xff192a37.toInt(),opacity=58,blur=32,glare=19,edge=24,
                color=PillColor.COVER,round=false,secondsPerTurn=0,time=false,ring=true,progress=false)
            PillStyle.RECORD -> standard.copy(light=PillLight.BREATHE,tinted=true,ring=true,secondsPerTurn=17,coverSize=36,height=46,
                color=PillColor.COVER,time=false,progress=false,edge=16)
            PillStyle.MINIMAL -> standard.copy(cover=false,progress=false,time=false,edge=0,glare=0,
                opacity=72,blur=0,height=34,minWidth=22,secondsPerTurn=0,shadow=6)
            PillStyle.DOUBLE -> standard.copy(ambience=PillAmbience.STARS,light=PillLight.BREATHE,second=true,height=56,coverSize=42,minWidth=54,round=false,
                secondsPerTurn=0,time=false,color=PillColor.COVER,opacity=86)
        }
        return look.copy(enabled=enabled,locked=locked,top=top,landscapeTop=landscapeTop,horizontal=horizontal,
            portraitPos=portraitPos,landscapePos=landscapePos,tap=tap,doubleTap=doubleTap,longPress=longPress,
            left=left,right=right,coverTap=coverTap,drag=drag,hideInApp=hideInApp,hideLandscape=hideLandscape,
            pauseSeconds=pauseSeconds,coexist=coexist,autoMini=autoMini,
            foldCover=foldCover,foldPage=foldPage,foldDuration=foldDuration)
    }
}

internal data class ScreenPlayerConfig(
    val entry:LockEntry=LockEntry.OFF,
    val layout:LockLayout=LockLayout.ART,
    val tone:LockTone=LockTone.FOLLOW,
    val custom:Int=0xff294050.toInt(),
    val shape:LockCover=LockCover.FOLLOW,
    val blur:Int=32,
    val textSize:Int=0,
    val showClock:Boolean=true,
    val showCover:Boolean=true,
    val showTitle:Boolean=true,
    val showLyrics:Boolean=true,
    val translation:Boolean=true,
    val sweep:Boolean=true,
    val audioInfo:Boolean=true,
    val privateMode:Boolean=false,
    val seek:Boolean=true,
    val changeTrack:Boolean=true,
    val favorite:Boolean=false,
    val changeMode:Boolean=true,
    val allowQuality:Boolean=false,
    val motion:Boolean=false,
    val ripple:Boolean=true,
    val progressStyle:LockProgress=LockProgress.FOLLOW,
    val showScenes:Boolean=true,
    val showWeather:Boolean=true,
    val lyricBackdrop:Boolean=true,
    val rotateRecord:Boolean=true,
    val notice:Boolean=true,
    val pausedSeconds:Int=20,
) {
    val enabled get()=entry!=LockEntry.OFF
    val revealArt get()=!privateMode && showCover
    val revealWords get()=!privateMode && showLyrics
    val revealTitle get()=!privateMode && showTitle
    val mirrorPlayer get()=layout==LockLayout.FULL && revealTitle && revealArt
    val canSwitchPage get()=layout!=LockLayout.QUIET && revealWords
    fun atRest()=copy(motion=false,rotateRecord=false,sweep=false,ripple=false,seek=false)
    fun withLayout(value:LockLayout):ScreenPlayerConfig = when(value) {
        LockLayout.FULL -> copy(layout=value,motion=true,tone=LockTone.FOLLOW,progressStyle=LockProgress.FOLLOW,
            showScenes=true,showWeather=true,lyricBackdrop=true)
        else -> copy(layout=value)
    }
    fun safe()=copy(custom=custom or -0x1000000,blur=blur.coerceIn(0,60),
        textSize=if(textSize==0)0 else textSize.coerceIn(14,32),pausedSeconds=pausedSeconds.coerceIn(0,120))
}

// Stable field names for optimized builds. Presets cannot turn permissions on.
internal object SurfaceCodec {
    private fun parse(s:String?)=runCatching { JSONObject(s.orEmpty()) }.getOrNull() ?: JSONObject()
    private inline fun <reified T:Enum<T>> JSONObject.pick(key:String, fallback:T):T =
        enumValues<T>().firstOrNull { it.name==optString(key) } ?: fallback
    fun encode(c:CapsuleConfig)=JSONObject().apply {
        put("enabled",c.enabled)
        put("locked",c.locked)
        put("style",c.style.name)
        put("text",c.text.name)
        put("color",c.color.name)
        put("customInk",c.customInk)
        put("surface",c.surface)
        put("tinted",c.tinted)
        put("opacity",c.opacity)
        put("blur",c.blur)
        put("edge",c.edge)
        put("shadow",c.shadow)
        put("glare",c.glare)
        put("height",c.height)
        put("minWidth",c.minWidth)
        put("maxWidth",c.maxWidth)
        put("adaptive",c.adaptive)
        put("top",c.top)
        put("landscapeTop",c.landscapeTop)
        put("horizontal",c.horizontal)
        put("portraitPos",c.portraitPos)
        put("landscapePos",c.landscapePos)
        put("size",c.size)
        put("bold",c.bold)
        put("letterSpace",c.letterSpace)
        put("useLyricFont",c.useLyricFont)
        put("sweep",c.sweep)
        put("second",c.second)
        put("sub",c.sub.name)
        put("cover",c.cover)
        put("round",c.round)
        put("coverSize",c.coverSize)
        put("secondsPerTurn",c.secondsPerTurn)
        put("ring",c.ring)
        put("time",c.time)
        put("progress",c.progress)
        put("ripple",c.ripple)
        put("quality",c.quality)
        put("ambience",c.ambience.name)
        put("light",c.light.name)
        put("lightStrength",c.lightStrength)
        put("lightSpeed",c.lightSpeed)
        put("motion",c.motion.name)
        put("transition",c.transition)
        put("spring",c.spring)
        put("tap",c.tap.name)
        put("doubleTap",c.doubleTap.name)
        put("longPress",c.longPress.name)
        put("left",c.left.name)
        put("right",c.right.name)
        put("coverTap",c.coverTap.name)
        put("drag",c.drag)
        put("hideInApp",c.hideInApp)
        put("hideLandscape",c.hideLandscape)
        put("pauseSeconds",c.pauseSeconds)
        put("coexist",c.coexist)
        put("autoMini",c.autoMini)
        put("foldCover",c.foldCover)
        put("foldPage",c.foldPage)
        put("foldDuration",c.foldDuration)
        put("foldTiming",2)
        put("gestures",2)
    }.toString()
    fun initialCapsule()=CapsuleConfig().styled(PillStyle.RIVER)
    fun pill(raw:String?):CapsuleConfig {
        val o=parse(raw)
        val d=if(o.has("style")) CapsuleConfig().styled(o.pick("style",PillStyle.CLASSIC)) else initialCapsule()
        // The original opt-in combined a page transfer and an artwork fallback. Only migrate
        // the legacy flag when neither of the new independent switches has been saved.
        val legacy=!o.has("foldCover") && !o.has("foldPage") && o.optBoolean("collapseOnExit",false)
        // Preserve custom timings. Only migrate the previous fastest setting and factory default.
        val savedMs=o.optInt("foldDuration",d.foldDuration)
        val foldMs=if(o.optInt("foldTiming",1)>=2) savedMs else when(savedMs) {
            400 -> 240
            720 -> FOLD_DEFAULT_MS
            else -> savedMs
        }
        return CapsuleConfig(
            enabled=o.optBoolean("enabled",d.enabled),
            locked=o.optBoolean("locked",d.locked),
            style=o.pick("style",d.style),
            text=o.pick("text",d.text),
            color=o.pick("color",d.color),
            customInk=o.optInt("customInk",d.customInk),
            surface=o.optInt("surface",d.surface),
            tinted=o.optBoolean("tinted",d.tinted),
            opacity=o.optInt("opacity",d.opacity),
            blur=o.optInt("blur",d.blur),
            edge=o.optInt("edge",d.edge),
            shadow=o.optInt("shadow",d.shadow),
            glare=o.optInt("glare",d.glare),
            height=o.optInt("height",d.height),
            minWidth=o.optInt("minWidth",d.minWidth),
            maxWidth=o.optInt("maxWidth",d.maxWidth),
            adaptive=o.optBoolean("adaptive",d.adaptive),
            top=o.optInt("top",d.top),
            landscapeTop=o.optInt("landscapeTop",d.landscapeTop),
            horizontal=o.optInt("horizontal",d.horizontal),
            portraitPos=o.optInt("portraitPos",d.portraitPos),
            landscapePos=o.optInt("landscapePos",d.landscapePos),
            size=o.optInt("size",d.size),
            bold=o.optBoolean("bold",d.bold),
            letterSpace=o.optInt("letterSpace",d.letterSpace),
            useLyricFont=o.optBoolean("useLyricFont",d.useLyricFont),
            sweep=o.optBoolean("sweep",d.sweep),
            second=o.optBoolean("second",d.second),
            sub=o.pick("sub",d.sub),
            cover=o.optBoolean("cover",d.cover),
            round=o.optBoolean("round",d.round),
            coverSize=o.optInt("coverSize",d.coverSize),
            secondsPerTurn=o.optInt("secondsPerTurn",d.secondsPerTurn),
            ring=o.optBoolean("ring",d.ring),
            time=o.optBoolean("time",d.time),
            progress=o.optBoolean("progress",d.progress),
            ripple=o.optBoolean("ripple",d.ripple),
            quality=o.optBoolean("quality",d.quality),
            ambience=o.pick("ambience",d.ambience),
            light=o.pick("light",d.light),
            lightStrength=o.optInt("lightStrength",d.lightStrength),
            lightSpeed=o.optInt("lightSpeed",d.lightSpeed),
            motion=o.pick("motion",d.motion),
            transition=o.optInt("transition",d.transition),
            spring=o.optInt("spring",d.spring),
            tap=o.pick("tap",d.tap),
            // Before v2, PLAY was persisted even if the user never opened the gesture page.
            doubleTap=if(o.optInt("gestures",1)<2 && o.optString("doubleTap")=="PLAY")
                PillAction.PLAYER else o.pick("doubleTap",d.doubleTap),
            longPress=o.pick("longPress",d.longPress),
            left=o.pick("left",d.left),
            right=o.pick("right",d.right),
            coverTap=o.pick("coverTap",d.coverTap),
            drag=o.optBoolean("drag",d.drag),
            hideInApp=o.optBoolean("hideInApp",d.hideInApp),
            hideLandscape=o.optBoolean("hideLandscape",d.hideLandscape),
            pauseSeconds=o.optInt("pauseSeconds",d.pauseSeconds),
            coexist=o.optBoolean("coexist",d.coexist),
            autoMini=o.optBoolean("autoMini",d.autoMini),
            foldCover=o.optBoolean("foldCover",legacy),foldPage=o.optBoolean("foldPage",legacy),
            foldDuration=foldMs,
        ).safe()
    }
    fun encode(c:ScreenPlayerConfig)=JSONObject().apply {
        put("entry",c.entry.name)
        put("layout",c.layout.name)
        put("tone",c.tone.name)
        put("custom",c.custom)
        put("shape",c.shape.name)
        put("blur",c.blur)
        put("textSize",c.textSize)
        put("showClock",c.showClock)
        put("showCover",c.showCover)
        put("showTitle",c.showTitle)
        put("showLyrics",c.showLyrics)
        put("translation",c.translation)
        put("sweep",c.sweep)
        put("audioInfo",c.audioInfo)
        put("privateMode",c.privateMode)
        put("seek",c.seek)
        put("changeTrack",c.changeTrack)
        put("favorite",c.favorite)
        put("changeMode",c.changeMode)
        put("allowQuality",c.allowQuality)
        put("motion",c.motion)
        put("ripple",c.ripple)
        put("progressStyle",c.progressStyle.name)
        put("showScenes",c.showScenes)
        put("showWeather",c.showWeather)
        put("lyricBackdrop",c.lyricBackdrop)
        put("rotateRecord",c.rotateRecord)
        put("notice",c.notice)
        put("pausedSeconds",c.pausedSeconds)
    }.toString()
    fun screen(raw:String?):ScreenPlayerConfig {
        val o=parse(raw)
        val d=ScreenPlayerConfig()
        return ScreenPlayerConfig(
            entry=o.pick("entry",d.entry),
            layout=o.pick("layout",d.layout),
            tone=o.pick("tone",d.tone),
            custom=o.optInt("custom",d.custom),
            shape=o.pick("shape",d.shape),
            blur=o.optInt("blur",d.blur),
            textSize=o.optInt("textSize",d.textSize),
            showClock=o.optBoolean("showClock",d.showClock),
            showCover=o.optBoolean("showCover",d.showCover),
            showTitle=o.optBoolean("showTitle",d.showTitle),
            showLyrics=o.optBoolean("showLyrics",d.showLyrics),
            translation=o.optBoolean("translation",d.translation),
            sweep=o.optBoolean("sweep",d.sweep),
            audioInfo=o.optBoolean("audioInfo",d.audioInfo),
            privateMode=o.optBoolean("privateMode",d.privateMode),
            seek=o.optBoolean("seek",d.seek),
            changeTrack=o.optBoolean("changeTrack",d.changeTrack),
            favorite=o.optBoolean("favorite",d.favorite),
            changeMode=o.optBoolean("changeMode",d.changeMode),
            allowQuality=o.optBoolean("allowQuality",d.allowQuality),
            motion=o.optBoolean("motion",d.motion),
            ripple=o.optBoolean("ripple",d.ripple),
            progressStyle=o.pick("progressStyle",if(o.has("ripple") && !o.optBoolean("ripple",true)) LockProgress.LINE else d.progressStyle),
            showScenes=o.optBoolean("showScenes",d.showScenes),
            showWeather=o.optBoolean("showWeather",d.showWeather),
            lyricBackdrop=o.optBoolean("lyricBackdrop",d.lyricBackdrop),
            rotateRecord=o.optBoolean("rotateRecord",d.rotateRecord),
            notice=o.optBoolean("notice",d.notice),
            pausedSeconds=o.optInt("pausedSeconds",d.pausedSeconds),
        ).safe()
    }
}

internal class SurfaceSettings(context:Context) {
    private val prefs=context.getSharedPreferences("player.surfaces",Context.MODE_PRIVATE)
    private val pill=MutableStateFlow(SurfaceCodec.pill(prefs.getString("pill",null)))
    private val screenState:MutableStateFlow<ScreenPlayerConfig> = MutableStateFlow(SurfaceCodec.screen(prefs.getString("screen",null)))
    val capsule=pill.asStateFlow()
    val screen:kotlinx.coroutines.flow.StateFlow<ScreenPlayerConfig> = screenState.asStateFlow()
    private val preferred=MutableStateFlow(FloatingMode.entries.firstOrNull { it.name==prefs.getString("styleMode",null) }
        ?: if(pill.value.enabled) FloatingMode.CAPSULE else FloatingMode.DESKTOP)
    val floatingMode=preferred.asStateFlow()
    fun prefer(mode:FloatingMode) {
        preferred.value=mode
        prefs.edit().putString("styleMode",mode.name).apply()
    }
    private val reports=MutableStateFlow(LockResult.entries.firstOrNull { it.name==prefs.getString("lockResult",null) }
        ?: LockResult.NONE)
    val lockResult=reports.asStateFlow()
    fun report(value:LockResult) {
        if(reports.value==value) return
        reports.value=value
        prefs.edit().putString("lockResult",value.name).apply()
    }
    private val saved=MutableStateFlow((1..3).map { prefs.contains("look.$it") })
    val savedSlots=saved.asStateFlow()
    fun update(change:(CapsuleConfig)->CapsuleConfig) {
        val next=change(pill.value).safe()
        if (pill.value==next) return
        pill.value=next
        prefs.edit().putString("pill",SurfaceCodec.encode(next)).apply()
    }
    fun updateScreen(change:(ScreenPlayerConfig)->ScreenPlayerConfig) {
        val next=change(screenState.value).safe()
        if (screenState.value==next) return
        screenState.value=next
        prefs.edit().putString("screen",SurfaceCodec.encode(next)).apply()
    }
    fun save(slot:Int) {
        if (slot !in 1..3) return
        prefs.edit().putString("look.$slot",SurfaceCodec.encode(pill.value.copy(enabled=false,locked=false))).apply()
        saved.value=(1..3).map { prefs.contains("look.$it") }
    }
    fun restore(slot:Int) {
        val raw=prefs.getString("look.$slot",null) ?: return
        update { cur -> SurfaceCodec.pill(raw).copy(enabled=cur.enabled,locked=cur.locked) }
    }
}

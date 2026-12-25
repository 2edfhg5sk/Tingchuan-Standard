// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Context
import android.graphics.Typeface
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*
import java.io.File
import top.yukonga.miuix.kmp.basic.Text

internal val LocalInterfaceFace = staticCompositionLocalOf<FontFamily?> { null }
internal val LocalLyricFace = staticCompositionLocalOf<Typeface?> { null }

internal object PersonalFonts {
    val builtins = listOf("", "ZCOOLXiaoWei", "MaShanZheng", "ZCOOLKuaiLe")
    private val custom = Regex("[a-f0-9]{32}\\.font")
    private val cache = android.util.LruCache<String, Typeface>(5)
    fun appFile(context: Context, key: String) =
        if (custom.matches(key)) File(context.noBackupFilesDir,key) else null

    fun load(context: Context, key: String): Typeface? {
        if (key.isBlank()) return null
        cache.get(key)?.let { return it }
        return runCatching {
            if (key in builtins) Typeface.createFromAsset(context.assets,"faces/$key.ttf")
            else appFile(context,key)?.let { Typeface.Builder(it).build() }
        }.getOrNull()?.also { cache.put(key,it) }
    }

    fun importFace(context: Context, uri: android.net.Uri): String {
        require(uri.scheme == "content")
        val id = java.util.UUID.randomUUID().toString().replace("-","") + ".font"
        val file = checkNotNull(appFile(context,id))
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                file.outputStream().use { HomeMotion.copyLimited(input,it,32*1024*1024) }
            }
            val magic = file.inputStream().buffered().use { java.io.DataInputStream(it).readInt() }
            require(magic in setOf(0x00010000,0x4f54544f,0x74746366,0x74727565))
            checkNotNull(load(context,id))
            return id
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }
}

@Composable
internal fun personalFace(id: String): Typeface? {
    val context = LocalContext.current.applicationContext
    return key(id) {
        produceState<Typeface?>(null,id) {
            if (id.isNotEmpty()) value = withContext(Dispatchers.IO) { PersonalFonts.load(context,id) }
        }.value
    }
}

@Composable
internal fun FontChoices(model: AuraViewModel) {
    val a = model.settings.value
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lyrics by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var pending by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val lyric = pending
            busy = true
            scope.launch {
                try {
                    val id = withContext(Dispatchers.IO) { PersonalFonts.importFace(context,uri) }
                    val old = if (lyric) model.settings.value.lyricFile else model.settings.value.uiFile
                    model.updateSettings { if (lyric) it.copy(lyricFile=id,lyricFace=id) else it.copy(uiFile=id,uiFace=id) }
                    withContext(Dispatchers.IO) { PersonalFonts.appFile(context,old)?.delete() }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    Toast.makeText(context,"无法读取字体，请选择 32 MB 以内的 TTF、OTF 或 TTC",Toast.LENGTH_LONG).show()
                } finally { busy = false }
            }
        }
    }
    GlassDropdownPreference("应用范围",listOf("应用界面","播放器歌词"),if(lyrics) 1 else 0,backdrop=LocalToolbarBackdrop.current){lyrics=it==1}
    val imported = if (lyrics) a.lyricFile else a.uiFile
    val current = if (lyrics) a.lyricFace else a.uiFace
    val ids = PersonalFonts.builtins + listOfNotNull(imported.takeIf { it.isNotBlank() })
    val names = listOf(if(lyrics) "跟随歌词主题" else "系统默认","小薇体 · 听川修订版","马善政毛笔","站酷快乐体") + if(imported.isBlank()) emptyList() else listOf("我的字体")
    GlassDropdownPreference("字体",names,ids.indexOf(current).coerceAtLeast(0),backdrop=LocalToolbarBackdrop.current){ i ->
        model.updateSettings { if(lyrics) it.copy(lyricFace=ids[i]) else it.copy(uiFace=ids[i]) }
    }
    val face = personalFace(current)
    Text(if(lyrics) "晚风吹过，歌声落在耳边" else "听川 · 我的音乐  01:28",
        modifier=Modifier.padding(horizontal=20.dp,vertical=12.dp),color=top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurface,
        style=androidx.compose.ui.text.TextStyle(fontFamily=face?.let { FontFamily(it) } ?: FontFamily.Default,fontSize=21.sp))
    Preference(if(busy)"正在检查字体…" else if(imported.isBlank())"导入字体" else "替换导入的字体","TTF、OTF 或 TTC，最大 32 MB",!busy) {
        pending = lyrics
        try { picker.launch(arrayOf("*/*")) } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context,"未找到文件选择器",Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun GlobalChoices(model: AuraViewModel) {
    val value = model.settings.value
    val ready = !model.importingMotion
    val choose = LocalWallpaperPicker.current ?: rememberMotionPicker(model)
    Preference(if(value.globalMotion.isEmpty()) "选择全局背景" else "更换全局背景",
        "仅用于首页、云端、本地、搜索和设置首页。单页背景优先。支持图片、动图和 MP4，最大 64 MB。", ready) { choose(HomeMotion.GLOBAL) }
    if (value.globalMotion.isNotEmpty()) {
        SliderPreference("背景可见度",value.motionStrength.toFloat(),10f..100f,"${value.motionStrength}%",defaultValue=30f) { strength ->
            model.updateSettings { it.copy(motionStrength=strength.toInt().coerceIn(10,100)) }
        }
        Preference("恢复默认背景","保留各页面单独设置的背景",ready) { model.clearMotion(HomeMotion.GLOBAL) }
    }
}

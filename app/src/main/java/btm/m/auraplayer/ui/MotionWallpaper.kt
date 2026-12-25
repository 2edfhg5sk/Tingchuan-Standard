// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import coil3.compose.AsyncImage
import java.io.File
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LocalWallpaperPicker = staticCompositionLocalOf<((Int) -> Unit)?> { null }

// Register outside the scrolling preference cards, including when a card has been relocated.
@Composable
internal fun rememberMotionPicker(model: AuraViewModel): (Int) -> Unit {
    val context = LocalContext.current
    var pendingSlot by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(-1) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val slot = pendingSlot
        pendingSlot = -1
        if (uri != null && (slot in HomeMotion.pageSlots || slot == HomeMotion.GLOBAL)) {
            model.chooseHomeMotion(uri, slot)
        }
    }
    return remember(context, model, picker) {
        { slot ->
            if (!model.importingMotion && pendingSlot == -1) {
                pendingSlot = slot
                try {
                    picker.launch(arrayOf("image/*", "video/mp4"))
                } catch (_: android.content.ActivityNotFoundException) {
                    pendingSlot = -1
                    Toast.makeText(context, "未找到系统文件选择器", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
internal fun MotionPreferences(model: AuraViewModel, choose: (Int) -> Unit) {
    val value = model.settings.value
    val hasFile = HomeMotion.valid(value.motionKey)
    val ready = !model.importingMotion
    var index by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    val slot = HomeMotion.pageSlots.getOrNull(index) ?: 0
    GlassDropdownPreference("应用页面", listOf("首页", "云端", "本地", "搜索", "设置"), index,
        enabled = ready, backdrop = LocalToolbarBackdrop.current) { index = it }
    if (slot != 0) {
        val exists = HomeMotion.valid(value.motionAt(slot))
        key(slot, exists, ready) {
            Preference(if (!ready) "正在检查背景…" else if (exists) "更换背景" else "选择背景",
                "静态图片、GIF、WebP 或 MP4，最大 64 MB", ready) { choose(slot) }
            if (exists) {
                PageOpacity(model, slot)
                Preference("恢复默认背景", if (value.globalMotion.isNotEmpty()) "恢复跟随全局背景" else "恢复系统默认背景", ready) {
                    model.clearMotion(slot)
                }
            }
        }
        return
    }
    SettingRows("home.motion") {
        field("picker",if (!ready) "正在检查背景…" else if (hasFile) "更换首页背景" else "首页背景") { rowTitle ->
            Preference(rowTitle,
                "支持图片、动图和 MP4，最大 64 MB。动图和视频静音循环。", ready) { choose(0) }
        }
        if (hasFile) field("enabled","启用背景") { rowTitle ->
            SwitchPreference(rowTitle, "图片直接显示，省电模式下动图和视频显示静帧", value.motionEnabled, ready) { on ->
                model.updateSettings { it.copy(motionEnabled = on) }
            }
        }
        if (hasFile && value.motionEnabled) field("height","背景高度") { rowTitle ->
            EditableSliderPreference(
                title = rowTitle,
                value = value.motionHeightPercent.toFloat(),
                valueText = "${value.motionHeightPercent}%",
                valueRange = 20f..100f,
                steps = 79,
                defaultValue = 100f,
                enabled = ready,
                onValueChange = { next ->
                    model.updateSettings { it.copy(motionHeightPercent = next.roundToInt().coerceIn(20, 100)) }
                },
                onValueChangeFinished = {},
            )
        }
        if (hasFile && value.motionEnabled) field("opacity","背景可见度") { rowTitle ->
            PageOpacity(model,0)
        }
        if (hasFile) field("remove","移除背景") { rowTitle ->
            Preference(rowTitle, "恢复跟随全局设置，保留手机原文件", ready) { model.removeHomeMotion() }
        }
    }
}

@Composable
internal fun MotionWallpaper(fileKey: String, strength: Int, heightPercent: Int, visible: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val source = remember(context,fileKey) { HomeMotion.file(context,fileKey) } ?: return
    val owner = LocalLifecycleOwner.current
    val screen = (context.applicationContext as? btm.m.auraplayer.AuraApplication)?.displayPower
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val poster = remember(source) { File(source.path + ".jpg").takeIf { it.isFile } ?: source }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val surface = MiuixTheme.colorScheme.surface
    Box(modifier.clipToBounds().background(surface)) {
        val fraction = heightPercent.coerceIn(20, 100) / 100f
        Box(Modifier.fillMaxWidth().fillMaxHeight(fraction).clipToBounds()) {
            key(fileKey) {
                AsyncImage(model = poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
                if (visible && resumed && screen?.interactive != false && screen?.saver != true && !LocalLowPower.current && source.extension !in setOf("jpg","png")) {
                    if (source.extension == "mp4") {
                        BannerExoMotionVideo(source.path, BannerMotionPlayMode.LOOP, true, modifier = Modifier.matchParentSize())
                    } else {
                        BannerAnimatedRasterLayer(source.path, BannerMotionPlayMode.LOOP, true, modifier = Modifier.matchParentSize())
                    }
                }
            }
            // Keep the toolbar legible; fade into the same surface used below the wallpaper.
            val opacity = HomeMotion.opacity(strength)
            val scrim = remember(surface, opacity, fraction) {
                Brush.verticalGradient(
                    0f to surface.copy(alpha = 1f - opacity),
                    .22f to surface.copy(alpha = 1f - opacity),
                    .68f to surface.copy(alpha = 1f - opacity),
                    1f to surface.copy(alpha = if (fraction < 1f) 1f else 1f - opacity),
                )
            }
            Box(Modifier.matchParentSize().background(scrim))
        }
    }
}

@Composable private fun PageOpacity(model:AuraViewModel, slot:Int) {
    val n=model.settings.value.pageOpacity(slot)
    SliderPreference("背景可见度",n.toFloat(),10f..100f,"$n%",defaultValue=30f) { next ->
        model.updateSettings { it.withPageOpacity(slot, next.roundToInt()) }
    }
}

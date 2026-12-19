// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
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

@Composable
internal fun rememberMotionPicker(model: AuraViewModel): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.chooseHomeMotion(uri)
    }
    return {
        try {
            picker.launch(arrayOf("video/mp4","image/gif","image/webp"))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context,"未找到系统文件选择器",Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun MotionPreferences(model: AuraViewModel, choose: () -> Unit) {
    val value = model.settings.value
    val hasFile = HomeMotion.valid(value.motionKey)
    val ready = !model.importingMotion
    SettingRows("home.motion") {
        field("picker",if (!ready) "正在检查动态背景…" else if (hasFile) "更换首页动态背景" else "首页动态背景") { rowTitle ->
            SettingsHighlightItem("home_motion") {
                Preference(rowTitle,
                    "从本机选择 MP4、GIF 或动态 WebP，最大 64 MB。自动裁切、静音循环，仅保存在本机。", ready, onClick = choose)
            }
        }
        if (hasFile) field("enabled","启用动态背景") { rowTitle ->
            SwitchPreference(rowTitle, "适用于所有首页，省电模式下显示静态画面", value.motionEnabled, ready) { on ->
                model.updateSettings { it.copy(motionEnabled = on) }
            }
        }
        if (hasFile && value.motionEnabled) field("height","动态背景高度") { rowTitle ->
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
            SliderPreference(rowTitle, value.motionStrength.toFloat(), 10f..55f,
                "${value.motionStrength}%", enabled = ready, defaultValue = 30f) { next ->
                model.updateSettings { it.copy(motionStrength = next.roundToInt().coerceIn(10,55)) }
            }
        }
        if (hasFile) field("remove","移除动态背景") { rowTitle ->
            Preference(rowTitle, "恢复原有首页背景，不影响手机中的原文件", ready) { model.removeHomeMotion() }
        }
    }
}

@Composable
internal fun MotionWallpaper(fileKey: String, strength: Int, heightPercent: Int, visible: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val source = remember(context,fileKey) { HomeMotion.file(context,fileKey) } ?: return
    val owner = LocalLifecycleOwner.current
    val power = remember(context) { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    var resumed by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var saver by remember(power) { mutableStateOf(power.isPowerSaveMode) }
    val poster = remember(source) { File(source.path + ".jpg") }
    DisposableEffect(context, owner) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { saver = power.isPowerSaveMode }
        }
        val observer = LifecycleEventObserver { _, _ ->
            resumed = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (resumed) saver = power.isPowerSaveMode
        }
        context.registerReceiver(receiver, android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    val surface = MiuixTheme.colorScheme.surface
    Box(modifier.clipToBounds().background(surface)) {
        val fraction = heightPercent.coerceIn(20, 100) / 100f
        Box(Modifier.fillMaxWidth().fillMaxHeight(fraction).clipToBounds()) {
            AsyncImage(model = poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
            if (visible && resumed && !saver) key(fileKey) {
                if (source.extension == "mp4") {
                    BannerExoMotionVideo(source.path, BannerMotionPlayMode.LOOP, true, modifier = Modifier.matchParentSize())
                } else {
                    BannerAnimatedRasterLayer(source.path, BannerMotionPlayMode.LOOP, true, modifier = Modifier.matchParentSize())
                }
            }
            // Keep the toolbar legible; fade into the same surface used below the wallpaper.
            val opacity = HomeMotion.opacity(strength)
            val scrim = remember(surface, opacity, fraction) {
                val dark = surface.luminance() < .5f
                Brush.verticalGradient(
                    0f to surface.copy(alpha = 1f - opacity * if (dark) .55f else .65f),
                    .22f to surface.copy(alpha = 1f - opacity),
                    .68f to surface.copy(alpha = 1f - opacity),
                    1f to surface.copy(alpha = if (fraction < 1f) 1f else 1f - opacity * .45f),
                )
            }
            Box(Modifier.matchParentSize().background(scrim))
        }
    }
}

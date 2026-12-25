// SPDX-License-Identifier: AGPL-3.0-or-later
// Based on the HyperChanger about layout.
package btm.m.auraplayer.ui

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.R
import btm.m.auraplayer.data.DeviceProfile
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Year

@Composable
private fun aboutCardColors(): CardColors {
    val surfaceContainer = MiuixTheme.colorScheme.surfaceContainer
    if (!LocalAdvancedMaterialEnabled.current) {
        return CardDefaults.defaultColors(color = surfaceContainer)
    }
    return CardDefaults.defaultColors(
        color = surfaceContainer.copy(alpha = if (MiuixTheme.colorScheme.surface.luminance() < .5f) .60f else .65f),
    )
}

@Composable
private fun DeviceInfoItem(title: String, summary: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MiuixTheme.textStyles.body1)
        Text(summary, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun EditionAuthorPortrait(motion: Boolean) {
    val angle = if (motion && android.animation.ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "authorRing").animateFloat(
            initialValue = 0f, targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(12500, easing = LinearEasing)),
            label = "authorLight",
        )
    } else null
    Box(Modifier.padding(end = 12.dp).size(56.dp), contentAlignment = Alignment.Center) {
        // Rotate just the rim. The supplied portrait stays upright and the rest of the list stays still.
        Spacer(Modifier.matchParentSize().graphicsLayer { rotationZ = angle?.value ?: 0f }.drawWithCache {
            val ring = Brush.sweepGradient(listOf(Color(0xFF87CABC), Color(0xFFDBECBF),
                Color(0xFFF7BC75), Color(0xFFFFF3CD), Color(0xFFCCACED), Color(0xFF84BCE8), Color(0xFF87CABC)))
            val radius = size.minDimension * .461f
            val middle = Offset(size.width * .5f, size.height * .5f)
            val stroke = Stroke(2.dp.toPx())
            val glow = Brush.radialGradient(listOf(Color(0x005DE2DA), Color(0x498BD0DF), Color.Transparent),
                center = middle, radius = size.minDimension / 2f)
            val point = middle + Offset(.7071f * radius, -.7071f * radius)
            onDrawBehind {
                drawCircle(glow)
                drawCircle(ring, radius, style = stroke)
                drawCircle(Color(0x76FFF4CB), 3.4.dp.toPx(), point)
                drawCircle(Color.White, 1.9.dp.toPx(), point)
            }
        })
        Image(painterResource(R.drawable.tingchuan_edition_author), contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.size(46.dp).clip(CircleShape))
    }
}

@Composable
fun AboutPage(
    model: AuraViewModel,
    padding: PaddingValues,
    open: (String) -> Unit,
    onEnterOobe: () -> Unit = {},
) {
    val context = LocalContext.current
    val unavailable = tr("not_detected", "未检测到")
    val marketName = DeviceProfile.marketName.ifBlank { unavailable }
    var taps by remember { mutableIntStateOf(0) }
    var confetti by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { AboutAdvancedMaterialHeader(model, {}, { taps++; if (taps >= 5) { taps = 0; confetti++ } }) }
            item {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, colors = aboutCardColors()) {
                    Preference("本版作者", "酷安 UID 26802284", startAction = { EditionAuthorPortrait(!model.app.lowPower) }) {
                        openUrl(context, "https://www.coolapk.com/u/26802284")
                    }
                    Preference("重看使用引导", "平台组合与个性化推荐") { onEnterOobe() }
                    Preference("版本与上游动态", "听川 与 AuraPlayer 独立发布") { open("software_update") }
                }
            }
            item {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, colors = aboutCardColors()) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        DeviceInfoItem(marketName, tr("device_model", "设备型号"))
                        DeviceInfoItem("${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})", tr("android_version", "Android 版本"))
                        DeviceInfoItem("Android 13+", "最低系统版本")
                    }
                }
            }
            item {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, colors = aboutCardColors()) {
                    Preference("原作者 · btm_m", "coldp.github.io/OfficialSite") { openUrl(context, "https://coldp.github.io/OfficialSite") }
                    Preference("原版项目 · AuraPlayer", "btm_m / ColdP · 界面、播放核心与媒体库") { openUrl(context, "https://github.com/ColdP/AuraPlayer") }
                    Preference("开源许可", "AGPL-3.0-or-later") { open("license") }
                }
            }
            item {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, colors = aboutCardColors()) {
                    Preference(tr("user_agreement", "用户协议")) { open("agreement") }
                    Preference(tr("disclaimer", "免责声明")) { open("disclaimer") }
                    Preference(tr("privacy", "隐私政策")) { open("privacy") }
                    Preference(tr("rights_reporting", "知识产权与侵权反馈")) { open("copyright") }
                    Preference(tr("open_source", "开源代码声明")) { open("opensource") }
                }
            }
            item { Text("如有侵权，请在酷安联系本版作者核实并整改。\n酷安 UID 26802284 · ${Year.now().value}", style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = .8f),
                modifier = Modifier.padding(horizontal = 12.dp)) }
        }
        if (confetti > 0) CompletionConfetti(confetti, Modifier.fillMaxSize(), pieceCount = 200, restingCountRange = 3..7, durationMillis = 7000)
    }
}

@Composable
private fun AboutAdvancedMaterialHeader(model: AuraViewModel, onLogoClick: () -> Unit, onVersionClick: () -> Unit) {
    val density = LocalDensity.current
    val dark = model.settings.value.launcherIconMode.usesDarkIcon(androidx.compose.foundation.isSystemInDarkTheme(), model.settings.value.theme)
    val versionColor = MiuixTheme.colorScheme.onSurface.copy(alpha = .78f).toArgb()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        val width = (maxWidth - 18.dp).coerceAtMost(380.dp)
        val logoSize = width * (.94f / 3.91f) * 2.78f * .8f * .95f
        val textWidth = width * (2.97f / 3.91f) * .9f
        val textHeight = textWidth * (105f / 623f)
        val headerHeight = (logoSize + textHeight + 90.dp).coerceAtLeast(250.dp)
        AndroidView(factory = { HyperCeilerBrandView(it) }, update = { view ->
            view.configure(with(density) { logoSize.roundToPx() }, with(density) { textWidth.roundToPx() },
                "${BuildConfig.VERSION_NAME}-${BuildConfig.BUILD_DATE}", versionColor, dark, onLogoClick, onVersionClick)
        }, modifier = Modifier.fillMaxWidth().height(headerHeight))
    }
}

fun legalTitle(page: String): String = when (page) {
    "license" -> tr("license", "LICENSE")
    "agreement" -> tr("user_agreement", "用户协议")
    "copyright" -> tr("rights_reporting", "知识产权与侵权反馈")
    "privacy" -> tr("privacy", "隐私政策")
    "disclaimer" -> tr("disclaimer", "免责声明")
    else -> tr("open_source", "开源代码声明")
}

@Composable
fun LegalPage(page: String, padding: PaddingValues) {
    val context = LocalContext.current
    val lang = when (I18n.language) {
        "en" -> "en"
        "ja" -> "ja"
        else -> "zh"
    }
    if (page in setOf("agreement", "disclaimer", "privacy", "copyright")) {
        val assetName = when (page) {
            "agreement" -> "user_agreement.txt"
            "copyright" -> "copyright.txt"
            "disclaimer" -> "disclaimer.txt"
            else -> "privacy.txt"
        }
        val content = remember(assetName, lang) {
            runCatching {
                context.assets.open("legal/$lang/$assetName").bufferedReader().use { it.readText() }
            }.getOrElse {
                context.assets.open("legal/zh/$assetName").bufferedReader().use { it.readText() }
            }
        }
        LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            legalDocumentItems(content)
            if (page == "copyright") item {
                Preference("GitHub Issues", "2edfhg5sk/Tingchuan-Standard") {
                    openUrl(context, "https://github.com/2edfhg5sk/Tingchuan-Standard/issues/new")
                }
            }
        }
        return
    }
    val text = when (page) {
        "license" -> remember { context.assets.open("licenses/AGPL-3.0-or-later.txt").bufferedReader().use { it.readText() } }
        else -> remember { context.assets.open("NOTICE").bufferedReader().use { it.readText() } + "\n\n" +
            context.assets.open("licenses/HyperMusicCover-NOTICE.txt").bufferedReader().use { it.readText() } }
    }
    LazyColumn(pageContentModifier(), contentPadding = padding) {
        item { LegalReadingCard { Text(text, style = MiuixTheme.textStyles.body2) } }
    }
}

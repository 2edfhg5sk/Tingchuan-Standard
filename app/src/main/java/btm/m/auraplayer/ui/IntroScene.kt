// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.colorResource
import androidx.compose.foundation.Image
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.MainActivity
import btm.m.auraplayer.data.Appearance
import btm.m.auraplayer.data.BannerMotionPlayMode
import btm.m.auraplayer.data.HomeMotion
import btm.m.auraplayer.data.IntroTiming
import btm.m.auraplayer.data.introTime
import btm.m.auraplayer.data.withIntroTime
import btm.m.auraplayer.R
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val LocalPreviewIntro = compositionLocalOf<((Appearance) -> Unit)?> { null }
private val LocalIntro = compositionLocalOf<IntroRun?> { null }
private val LocalPreviewDestination = compositionLocalOf<IntroRun?> { null }

/** Only the running scene holds geometry. A rotation or a media deep link never replays it. */
private class IntroRun(context: Context, a: Appearance, val preview: Boolean) {
    val file = if (a.introStyle == IntroTiming.CUSTOM) HomeMotion.file(context, a.introMotion)?.takeIf {
        it.extension in setOf("mp4", "gif", "webp") && it.isFile && it.length() > 0
    } else null
    val style = a.introStyle.takeIf { id -> IntroTiming.builtins.any { it.first == id } } ?: 0
    val durationMs = a.introTime(if (file == null) style else IntroTiming.CUSTOM)
    val tone = a.openingTone()
    var ready by mutableStateOf(file == null)
    val clock = mutableFloatStateOf(0f)
    var destination by mutableStateOf<Rect?>(null)
    val anchors = IntroAnchors()
}

internal class IntroAnchors {
    var bar by mutableStateOf<Rect?>(null)
    var search by mutableStateOf<Rect?>(null)
    var welcomeIcon by mutableStateOf<Rect?>(null)
    var origin by mutableStateOf(Offset.Zero)
}

@Composable
internal fun Modifier.introNavigation(barWidth: Dp, gap: Dp): Modifier {
    val targets = LocalIntro.current?.anchors ?: return this
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = androidx.compose.ui.platform.LocalDensity.current
    return onGloballyPositioned {
        val search = it.boundsInRoot()
        targets.search = search
        with(density) {
            val x = if (rtl) search.right + gap.toPx() else search.left - gap.toPx() - barWidth.toPx()
            targets.bar = Rect(x, search.top, x + barWidth.toPx(), search.bottom)
        }
    }
}

@Composable
internal fun Modifier.introIcon(): Modifier {
    val scene = LocalIntro.current ?: LocalPreviewDestination.current ?: return this
    val targets = scene.anchors
    return onGloballyPositioned {
        val bounds = it.boundsInRoot()
        targets.welcomeIcon = bounds.takeIf { rect -> !rect.isEmpty && rect.height >= it.size.height * .95f }
    }.graphicsLayer {
        alpha = IntroMotion.smooth(scene.clock.value, .911f, .954f)
    }
}

@Composable
internal fun IntroHost(
    settings: Appearance,
    prefs: SharedPreferences,
    start: Boolean,
    welcome: Boolean,
    content: @Composable (Modifier) -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? MainActivity
    InstallNextOpening(settings)
    var active by remember { mutableStateOf(if (start) IntroRun(context, settings, false) else null) }
    val preview = remember(context) { { a: Appearance -> active = IntroRun(context, a, true) } }
    val run = active
    val native = run?.takeIf { it.file == null }
    val dock = native?.takeUnless { it.preview }
    val arrival = if (run == null) Modifier else Modifier.clearAndSetSemantics { }.then(
        if (native == null) Modifier else Modifier.drawWithContent {
            // Keep layout coordinates stable while the real content rises into place.
            val dy = 18.dp.toPx() * (1f - IntroMotion.rise(native.clock.value))
            translate(top = dy) { this@drawWithContent.drawContent() }
        },
    )
    CompositionLocalProvider(LocalPreviewIntro provides preview, LocalIntro provides dock,
        LocalPreviewDestination provides native?.takeIf { it.preview }) {
        Box(Modifier.fillMaxSize()) {
            content(arrival)
            if (run != null) key(run) {
                val close = remember(run) { { if (active === run) active = null } }
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
                LaunchedEffect(activity?.mediaPlayerRequest, activity?.floatingLyricsSettingsRequest) {
                    if (!run.preview && activity != null &&
                        (activity.mediaPlayerRequest != 0 || activity.floatingLyricsSettingsRequest != 0)) close()
                }
                LaunchedEffect(run) {
                    if (!run.preview && !prefs.getBoolean("sceneSeen", false)) {
                        prefs.edit().putBoolean("sceneSeen", true).apply()
                    }
                }
                LaunchedEffect(run, run.ready) {
                    if (!run.ready) {
                        // A file that cannot present a first frame must not hold up the app.
                        delay(1800L)
                        if (!run.ready) close()
                        return@LaunchedEffect
                    }
                    // Duration is wall time from the first visible frame, independent of the
                    // animator scale. A skipped frame must not extend a short imported clip.
                    val origin = withFrameNanos { it }
                    do {
                        val elapsed = withFrameNanos { it } - origin
                        run.clock.floatValue = IntroMotion.clock(elapsed, run.durationMs)
                    } while (run.clock.floatValue < 1f)
                    close()
                }
                BackHandler(onBack = close)
                Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null,
                    onClickLabel = "跳过动画", onClick = close)) {
                    val file = run.file
                    if (file == null) {
                        val frame = remember(run) { { run.clock.value } }
                        IntroArtwork(run.style, frame, run.anchors, run.tone, run.preview)
                        IntroWordmark(run, welcome && !run.preview)
                    } else {
                        Box(Modifier.matchParentSize().graphicsLayer {
                            alpha = IntroMotion.customOpacity(run.clock.value, run.durationMs)
                        }.background(colorResource(R.color.intro_window)), contentAlignment = Alignment.Center) {
                            Image(painterResource(OpeningMarks.get(0).vector(run.tone ?: isSystemInDarkTheme())),
                                null, Modifier.size(288.dp), alpha = if (run.ready) 0f else 1f)
                            val first = remember(run) { { run.ready = true } }
                            if (file.extension == "mp4") {
                                BannerExoMotionVideo(file.path, BannerMotionPlayMode.LOOP, true,
                                    modifier = Modifier.matchParentSize(), onFirstFrame = first, onFinished = close)
                            } else {
                                BannerAnimatedRasterLayer(file.path, BannerMotionPlayMode.LOOP, true,
                                    modifier = Modifier.matchParentSize(), onFirstFrame = first, onFinished = close)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The welcome text is the measuring view. Its twin in the overlay owns the pixels until arrival. */
@Composable
internal fun Modifier.introHeading(): Modifier {
    val run = LocalIntro.current ?: return this
    DisposableEffect(run) { onDispose { run.destination = null } }
    return onGloballyPositioned { run.destination = it.boundsInRoot() }.drawWithContent { }
}

/** Miuix accepts only a String for the expanded title. Measure the same type in the bar's inset box. */
@Composable
internal fun BoxScope.IntroHomeAnchor(enabled: Boolean) {
    if (!enabled || LocalIntro.current == null) return
    Text("听川", fontSize = MiuixTheme.textStyles.title1.fontSize, fontWeight = FontWeight.Normal,
        modifier = Modifier.align(Alignment.BottomStart)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .padding(start = TopAppBarDefaults.TitlePadding, bottom = TopAppBarDefaults.LargeTitleBottomPadding)
            .clearAndSetSemantics { }.introHeading())
}

@Composable
internal fun Modifier.introBar(enabled: Boolean): Modifier {
    if (!enabled) return this
    val run = LocalIntro.current ?: return this
    // Leave the controls, title measurement, status-bar padding and scroll behavior untouched.
    return drawWithContent {
        val hidden = (run.destination?.height ?: 0f) + TopAppBarDefaults.LargeTitleBottomPadding.roundToPx()
        clipRect(bottom = (size.height - hidden).coerceAtLeast(0f)) { this@drawWithContent.drawContent() }
    }
}

@Composable
private fun BoxScope.IntroWordmark(run: IntroRun, welcome: Boolean) {
    val scheme = MiuixTheme.colorScheme
    var center by remember { mutableStateOf(Offset.Zero) }
    var radius by remember { mutableFloatStateOf(0f) }
    var landscape by remember { mutableStateOf(false) }
    Box(Modifier.matchParentSize().onGloballyPositioned {
        center = it.boundsInRoot().center
        radius = minOf(it.size.width, it.size.height).toFloat()
        landscape = it.size.width > it.size.height
    }.clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        val titleSize = if (welcome) 39.sp else MiuixTheme.textStyles.title1.fontSize
        val ink = if (welcome && run.style == IntroTiming.INK) {
            if (scheme.surface.luminance() < .4f) Color(0xfff9f3df) else Color(0xff173d3e)
        } else scheme.onSurface
        val wideRecord = landscape && run.style == 1
        Text("听川", color = ink, fontSize = titleSize,
            fontWeight = if (welcome) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.graphicsLayer {
                val t = run.clock.value
                val target = run.destination
                val travel = if (welcome) IntroMotion.smooth(t, .678f, .944f) else IntroMotion.travel(t)
                val ascend = if (welcome) travel else IntroMotion.ascend(t)
                val enter = IntroMotion.settle(t, .215f, .535f)
                val offset = target?.center?.minus(center) ?: Offset(0f, -radius * .16f)
                val hero = (radius * .25f).coerceIn(80.dp.toPx(), 144.dp.toPx()) / size.width.coerceAtLeast(1f)
                val startScale = hero.coerceIn(.8f, 2.3f) * (1.14f - .14f * enter)
                scaleX = startScale + (1f - startScale) * travel
                scaleY = scaleX
                translationX = offset.x * travel
                val lift = if (wideRecord) .203f else if (run.style == 1) .161f else .145f
                translationY = radius * (-lift + .041f * (1f - enter)) * (1f - ascend) + offset.y * ascend
                alpha = if (welcome) IntroMotion.welcomeHero(t)
                    else IntroMotion.title(t) * if (target == null) IntroMotion.undocked(t) else 1f
            },
        )
        // Give the returning disc or sun a clear route to the welcome icon. Its caption
        // rises with the real heading so the final swap uses the same colour and position.
        if (welcome) Text("听川", color=scheme.primary, fontSize=titleSize, fontWeight=FontWeight.Bold,
            modifier = Modifier.graphicsLayer {
                val t = run.clock.floatValue
                val pos = run.destination?.center?.minus(center)
                val exposed = IntroMotion.welcomeLabel(t)
                alpha = if (pos == null) 0f else exposed
                translationX = pos?.x ?: 0f
                translationY = (pos?.y ?: 0f) + 18.dp.toPx() * (1f-IntroMotion.rise(t)) + 5.dp.toPx()*(1f-exposed)
            })
        Text("TINGCHUAN", color = scheme.onSurface.copy(alpha = .76f),
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp,
            letterSpacing = 3.sp, maxLines = 1,
            modifier = Modifier.graphicsLayer {
                val t = run.clock.value
                alpha = IntroMotion.caption(t)
                translationY = radius * ((if (wideRecord) -.087f else -.032f) + .024f * (1f - IntroMotion.settle(t, .29f, .58f)) -
                    .04f * IntroMotion.fold(t))
            },
        )
    }
}

@Composable
internal fun IntroChoices(model: AuraViewModel) {
    val a = model.settings.value
    val context = LocalContext.current
    val preview = LocalPreviewIntro.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.chooseHomeMotion(uri, 5)
    }
    SwitchPreference("每次启动时播放", "首次打开后默认关闭", a.introEnabled) { on ->
        model.updateSettings { it.copy(introEnabled = on) }
    }
    val choices = IntroTiming.choices(a.introMotion.isNotBlank())
    val style = choices.firstOrNull { it.first == a.introStyle }?.first ?: 0
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < .4f
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((id, name) in IntroTiming.builtins) {
            val selected = style == id
            Column(Modifier.weight(1f)
                .background(if (selected) scheme.primary.copy(alpha = .10f) else Color.Transparent, RoundedCornerShape(15.dp))
                .selectable(selected, role = Role.RadioButton) {
                    if (!selected) model.updateSettings { it.copy(introStyle = id) }
                }.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                OpeningEmblem(id, dark, Modifier.size(44.dp).then(if (selected) Modifier.introIcon() else Modifier))
                Spacer(Modifier.height(5.dp))
                Text(name, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) scheme.primary else scheme.onSurface,
                    fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (a.introMotion.isNotBlank()) Preference("我的动画", if (style == IntroTiming.CUSTOM) "正在使用" else "使用已导入的动画") {
        model.updateSettings { it.copy(introStyle = IntroTiming.CUSTOM) }
    }
    if (style != IntroTiming.CUSTOM) {
        val hint = when {
            !a.introEnabled -> "开启每次播放后生效"
            a.introMatchIcon -> "关闭后恢复手选图标"
            else -> "仅在使用内置动画时同步"
        }
        SwitchPreference("桌面图标跟随开场", hint, a.introMatchIcon) { on ->
            model.updateSettings { it.copy(introMatchIcon = on) }
        }
    }
    val saved = a.introTime(style)
    key(style) {
        var draft by remember(saved) { mutableIntStateOf(saved) }
        EditableSliderPreference(
            title = "入场时长（0.5–30 秒）",
            value = draft / 1000f,
            valueText = IntroTiming.display(draft),
            valueRange = (IntroTiming.MIN_MS / 1000f)..(IntroTiming.MAX_MS / 1000f),
            steps = 0,
            centerValue = 4f,
            defaultValue = IntroTiming.defaultMs(style) / 1000f,
            onValueChange = { draft = IntroTiming.fromSeconds(it) },
            onValueChangeFinished = {
                if (draft != saved) model.updateSettings { it.withIntroTime(style, draft) }
            },
        )
    }
    Preference("预览动画") { preview?.invoke(a) }
    Preference(if (a.introMotion.isBlank()) "导入动画" else "替换动画",
        "MP4、动态 GIF 或 WebP，最大 64 MB。静音播放，短片循环至设定时长。", !model.importingMotion) {
        try { picker.launch(arrayOf("video/mp4", "image/gif", "image/webp")) }
        catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(context, "未找到文件选择器", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    if (a.introMotion.isNotBlank()) Preference("移除自定义动画", enabled = !model.importingMotion) { model.clearMotion(5) }
}

@Composable
internal fun OpeningEmblem(style: Int, dark: Boolean, modifier: Modifier) {
    Box(modifier) {
        Image(painterResource(OpeningMarks.get(style).vector(dark)), null,
            Modifier.matchParentSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f })
    }
}

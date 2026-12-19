// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Matrix
import android.net.Uri
import android.view.TextureView
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.MusicSearchHit
import btm.m.auraplayer.data.MusicVideo
import btm.m.auraplayer.data.MvHitRef
import btm.m.auraplayer.data.MvQuality
import btm.m.auraplayer.data.MvResolver
import btm.m.auraplayer.data.MvResult
import btm.m.auraplayer.data.MvSessionSnapshot
import btm.m.auraplayer.data.NetworkTrafficPolicy
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.data.mvHitToken
import btm.m.auraplayer.data.nextLowerMvQuality
import btm.m.auraplayer.data.parseMvHitToken
import btm.m.auraplayer.data.pickMvQuality
import btm.m.auraplayer.playback.MvPlaybackState
import btm.m.auraplayer.playback.MvPlayerController
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.FullScreen
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

internal fun mvRoute(song: Song): String = "mv:" + Uri.encode(song.key)

/** Route for an MV search hit (provider + mvId + display metadata), parsed back without a [Song]. */
internal fun mvHitRoute(hit: MusicSearchHit): String = "mv:" + mvHitToken(
    MvHitRef(
        provider = hit.mvProvider.ifBlank { hit.origin.ifBlank { "netease" } },
        mvId = hit.mvId,
        title = hit.title,
        artist = hit.subtitle,
        cover = hit.artwork,
        durationMs = hit.mvDurationMs,
    )
)

private fun mvFormatTime(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSeconds = ms / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
}

/** Maps the "auto/high/low" preference or an explicitly chosen resolution label to a rendition. */
private fun mvPickFor(video: MusicVideo, preferred: String, explicitLabel: String?): MvQuality? {
    if (explicitLabel != null) {
        video.qualities.firstOrNull { it.label == explicitLabel }?.let { return it }
    }
    val heights = video.qualities.map { it.height }.filter { it > 0 }.distinct().sortedDescending()
    val target = when (preferred) {
        "high" -> heights.firstOrNull()?.toString()
        "low" -> heights.lastOrNull()?.toString()
        else -> null
    }
    return if (target == null) video.qualities.firstOrNull()
    else pickMvQuality(video.qualities, target)
}

@Composable
fun MvPlayerPage(key: String, model: AuraViewModel, back: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as AuraApplication
    // Hit tokens are already percent-encoded field by field; legacy song routes are a single Uri.encode(song.key).
    val decodedKey = remember(key) { runCatching { Uri.decode(key) }.getOrDefault(key) }
    val hitTarget = remember(key) { parseMvHitToken(key) }
    val song = remember(decodedKey, model.current, model.queue) { if (hitTarget == null) model.findSongForMv(decodedKey) else null }
    val settings = model.settings.value
    val defaultQuality = settings.mvDefaultQuality
    val wifiOnly = settings.mvWifiOnly
    val autoLandscape = settings.mvAutoLandscape
    val metered = remember(context) { NetworkTrafficPolicy.isMetered(context) }
    var bypassWifiOnly by remember { mutableStateOf(false) }
    val blockedByNetwork = wifiOnly && metered && !bypassWifiOnly
    // Snapshot kept by the ViewModel survives the activity recreation caused by rotation.
    val restored = remember(key) { model.cachedMvSession(decodedKey) }
    var loadNonce by remember(key) { mutableIntStateOf(0) }
    var result by remember(key, song?.key) {
        mutableStateOf<MvResult?>(restored?.video?.let { MvResult.Ready(it) })
    }
    var loading by remember(key, song?.key) { mutableStateOf(false) }
    var selectedQuality by remember(key, song?.key) { mutableStateOf(restored?.selectedQuality) }
    var qualityMenuOpen by remember(key) { mutableStateOf(false) }
    var positionMs by remember(key) { mutableLongStateOf(restored?.positionMs ?: 0L) }
    var bufferedMs by remember(key) { mutableLongStateOf(0L) }
    var lastPlayIntent by remember(key) { mutableStateOf(restored?.wasPlaying ?: true) }
    var prepareNonce by remember(key) { mutableIntStateOf(0) }
    var preparedSignature by remember(key) { mutableStateOf<String?>(null) }
    var lastPreparedVideoId by remember(key) { mutableStateOf<String?>(null) }
    var triedFallbackFrom by remember(key, song?.key) { mutableStateOf<String?>(null) }
    var showChrome by remember(key) { mutableStateOf(true) }
    val controller = remember { MvPlayerController(context) }
    val state by controller.state.collectAsState()
    val activity = context as? Activity
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val wide = isLandscape

    // Pause the music queue while an MV plays; it is never resumed automatically.
    LaunchedEffect(Unit) { model.pausePlayback() }

    // Keep the MV route/cache across activity recreation (rotation); clear on real exit.
    DisposableEffect(decodedKey) {
        model.setPendingMvRoute("mv:$key")
        onDispose {
            val leaving = activity?.isChangingConfigurations != true
            if (leaving) {
                model.setPendingMvRoute(null)
                model.clearMvSession(decodedKey)
                model.mvAutoLandscapeSuppressed = false
            }
        }
    }

    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    // Keep the screen awake while the MV page is visible.
    DisposableEffect(activity) {
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    // Leaving the MV page must undo forced landscape and the immersive bars.
    DisposableEffect(decodedKey) {
        onDispose {
            val act = activity ?: return@onDispose
            if (!act.isChangingConfigurations) {
                model.consumeMvOrientation()?.let { restore ->
                    runCatching { act.requestedOrientation = restore }
                }
            }
        }
    }

    // Immersive edge-to-edge while the video is in landscape; restore system bars afterwards.
    DisposableEffect(wide, activity) {
        val act = activity ?: return@DisposableEffect onDispose {}
        val window = act.window
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        if (wide) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (act.isChangingConfigurations != true) {
                insets.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Auto-landscape only on first entry; a manual return to portrait must stick across rotation.
    LaunchedEffect(decodedKey, autoLandscape, isLandscape) {
        val act = activity ?: return@LaunchedEffect
        if (autoLandscape && !isLandscape && !model.mvAutoLandscapeSuppressed) {
            runCatching {
                if (act.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                    model.rememberMvOrientation(act.requestedOrientation)
                    act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }
        }
    }

    // Auto-hide the overlay controls after a few seconds of landscape playback.
    LaunchedEffect(wide, state.isPlaying, showChrome) {
        if (!wide) {
            showChrome = true
            return@LaunchedEffect
        }
        if (showChrome && state.isPlaying) {
            kotlinx.coroutines.delay(3_500L)
            if (state.isPlaying) showChrome = false
        }
    }

    // Resolve only when there is no restored result; retries force a fresh (unexpired) URL.
    LaunchedEffect(decodedKey, loadNonce, blockedByNetwork) {
        if (blockedByNetwork) return@LaunchedEffect
        val target = hitTarget
        if (song == null && target == null) {
            result = MvResult.Unsupported
            loading = false
            return@LaunchedEffect
        }
        if (loadNonce == 0 && result is MvResult.Ready) return@LaunchedEffect
        loading = true
        val resolved = try {
            if (target != null) {
                MvResolver.resolveById(
                    app, target.provider, target.mvId, target.title, target.artist, target.cover, target.durationMs, defaultQuality,
                )
            } else {
                MvResolver.resolve(app, song!!, defaultQuality)
            }
        } finally {
            loading = false
        }
        result = resolved
        if (loadNonce > 0) prepareNonce++
    }

    val video = (result as? MvResult.Ready)?.video

    LaunchedEffect(video, selectedQuality, defaultQuality, prepareNonce) {
        val current = video ?: return@LaunchedEffect
        val quality = mvPickFor(current, defaultQuality, selectedQuality) ?: return@LaunchedEffect
        val signature = "${current.provider}:${current.id}:${quality.url}#$prepareNonce"
        if (preparedSignature == signature) return@LaunchedEffect
        val sameVideo = lastPreparedVideoId == current.id
        val startPosition = when {
            sameVideo && preparedSignature != null -> positionMs.coerceAtLeast(0L)
            restored != null && restored.video.id == current.id && restored.video.provider == current.provider ->
                restored.positionMs.coerceAtLeast(0L)
            else -> 0L
        }
        preparedSignature = signature
        lastPreparedVideoId = current.id
        controller.prepare(
            quality.url,
            current.provider,
            playWhenReady = lastPlayIntent,
            startPositionMs = startPosition,
        )
        model.saveMvSession(
            MvSessionSnapshot(
                routeKey = decodedKey,
                video = current,
                selectedQuality = selectedQuality,
                positionMs = startPosition,
                wasPlaying = lastPlayIntent,
            ),
        )
    }

    // Remember whether playback should resume after an error/rotation/quality switch.
    LaunchedEffect(state.playWhenReady, state.ready, state.isPlaying, state.ended) {
        if (preparedSignature == null) return@LaunchedEffect
        lastPlayIntent = when {
            state.ended -> false
            state.ready -> state.isPlaying
            else -> state.playWhenReady
        }
    }

    // On a playback error, drop to the next lower rendition once per URL before surfacing the error.
    LaunchedEffect(state.error, video) {
        if (state.error == null) return@LaunchedEffect
        val current = video ?: return@LaunchedEffect
        val active = mvPickFor(current, defaultQuality, selectedQuality) ?: return@LaunchedEffect
        if (triedFallbackFrom == active.url) return@LaunchedEffect
        val fallback = nextLowerMvQuality(current, active.url) ?: return@LaunchedEffect
        triedFallbackFrom = active.url
        selectedQuality = fallback.label
    }

    LaunchedEffect(video, selectedQuality) {
        val current = video ?: return@LaunchedEffect
        while (true) {
            val reported = controller.positionMs()
            // Keep the last known position if the engine resets it while reporting an error.
            if (controller.state.value.error == null || reported > 0L) positionMs = reported
            bufferedMs = controller.bufferedMs()
            if (preparedSignature != null) {
                model.saveMvSession(
                    MvSessionSnapshot(
                        routeKey = decodedKey,
                        video = current,
                        selectedQuality = selectedQuality,
                        positionMs = positionMs,
                        wasPlaying = lastPlayIntent,
                    ),
                )
            }
            kotlinx.coroutines.delay(if (controller.state.value.isPlaying) 250L else 500L)
        }
    }

    val activeQuality = video?.let { mvPickFor(it, defaultQuality, selectedQuality)?.label }.orEmpty()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            song == null && hitTarget == null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = tr("mv_unsupported_title", "该歌曲暂不支持 MV"),
                    summary = tr("mv_unsupported_summary", "仅支持 QQ 音乐、网易云音乐、酷我、波点与酷狗概念版的在线歌曲"),
                    action = tr("back", "返回"),
                    onAction = back,
                )
            }
            blockedByNetwork -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = tr("mv_wifi_only_title", "当前使用移动网络"),
                    summary = tr("mv_wifi_only_summary", "已开启仅 Wi-Fi 播 MV，可在设置 → 播放与声音 → MV 播放中关闭"),
                    action = tr("mv_load_anyway", "仍然加载"),
                    onAction = { bypassWifiOnly = true },
                )
            }
            loading || (video == null && result == null) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    InfiniteProgressIndicator(color = MiuixTheme.colorScheme.primary, size = 40.dp)
                    Text(
                        tr("mv_loading", "正在获取 MV…"),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MiuixTheme.textStyles.body2,
                    )
                }
            }
            result is MvResult.Failed -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = tr("mv_error_title", "MV 加载失败"),
                    summary = tr("mv_error_summary", "请检查网络或稍后重试"),
                    action = tr("mv_retry", "重试"),
                    onAction = {
                        triedFallbackFrom = null
                        loadNonce++
                    },
                )
            }
            video == null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = tr("mv_no_mv_title", "暂无 MV"),
                    summary = tr("mv_no_mv_summary", "该歌曲在当前平台没有可用的 MV"),
                    action = tr("back", "返回"),
                    onAction = back,
                )
            }
            else -> MvStage(
                video = video,
                song = song,
                fallbackTitle = hitTarget?.title.orEmpty(),
                fallbackArtist = hitTarget?.artist.orEmpty(),
                controller = controller,
                state = state,
                wide = wide,
                showChrome = showChrome,
                onShowChrome = { showChrome = true },
                positionMs = positionMs,
                durationMs = state.durationMs.takeIf { it > 0L } ?: video.durationMs,
                bufferedMs = bufferedMs,
                activeQuality = activeQuality,
                qualityMenuOpen = qualityMenuOpen,
                onQualityMenuOpenChange = { qualityMenuOpen = it },
                onPickQuality = { label ->
                    triedFallbackFrom = null
                    selectedQuality = label
                    qualityMenuOpen = false
                },
                onTogglePlay = {
                    if (state.error == null) controller.toggle()
                },
                onRetry = {
                    triedFallbackFrom = null
                    loadNonce++
                },
                onSeek = { fraction ->
                    val total = state.durationMs.takeIf { it > 0L } ?: video.durationMs
                    val target = (fraction * total).toLong()
                    controller.seekTo(target)
                    positionMs = target.coerceAtLeast(0L)
                },
                onToggleLandscape = {
                    activity?.let { act ->
                        runCatching {
                            if (isLandscape) {
                                // Manual return to portrait: restore the pre-MV orientation and stop
                                // auto-landscape from forcing landscape again after rotation.
                                model.mvAutoLandscapeSuppressed = true
                                val restore = model.consumeMvOrientation()
                                act.requestedOrientation = restore ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                            } else {
                                model.rememberMvOrientation(act.requestedOrientation)
                                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }
                        }
                    }
                },
                onBack = back,
            )
        }
    }
}

@Composable
private fun MvStage(
    video: MusicVideo,
    song: Song?,
    fallbackTitle: String,
    fallbackArtist: String,
    controller: MvPlayerController,
    state: MvPlaybackState,
    wide: Boolean,
    showChrome: Boolean,
    onShowChrome: () -> Unit,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    activeQuality: String,
    qualityMenuOpen: Boolean,
    onQualityMenuOpenChange: (Boolean) -> Unit,
    onPickQuality: (String) -> Unit,
    onTogglePlay: () -> Unit,
    onRetry: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleLandscape: () -> Unit,
    onBack: () -> Unit,
) {
    val hasError = state.error != null
    val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val buffered = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MvVideoSurface(
                controller = controller,
                state = state,
                wide = wide,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(wide, hasError, showChrome) {
                        detectTapGestures(onTap = {
                            when {
                                hasError -> Unit
                                wide && !showChrome -> onShowChrome()
                                else -> onTogglePlay()
                            }
                        })
                    },
            )
            if (state.isLoading && !hasError) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    InfiniteProgressIndicator(
                        color = Color.White,
                        size = if (state.ready) 28.dp else 36.dp,
                    )
                }
            }
            if (hasError) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            tr("mv_playback_error", "MV 播放出错"),
                            color = Color.White,
                            style = MiuixTheme.textStyles.title4,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            tr("mv_playback_error_summary", "可能是链接已过期或网络不稳定，请重试"),
                            color = Color.White.copy(alpha = 0.78f),
                            style = MiuixTheme.textStyles.body2,
                            textAlign = TextAlign.Center,
                        )
                        GlassDialogButton(onClick = onRetry, colors = ButtonDefaults.buttonColorsPrimary()) {
                            Text(tr("mv_retry", "重试"))
                        }
                    }
                }
            }
            if (state.ended && !hasError) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    GlassDialogButton(onClick = onTogglePlay, colors = ButtonDefaults.buttonColorsPrimary()) {
                        Text(tr("mv_play_again", "重播"), color = Color.White)
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = !wide || showChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            MvControls(
                video = video,
                song = song,
                fallbackTitle = fallbackTitle,
                fallbackArtist = fallbackArtist,
                wide = wide,
                state = state,
                positionMs = positionMs,
                durationMs = durationMs,
                progress = progress,
                buffered = buffered,
                activeQuality = activeQuality,
                qualityMenuOpen = qualityMenuOpen,
                onQualityMenuOpenChange = onQualityMenuOpenChange,
                onPickQuality = onPickQuality,
                onTogglePlay = onTogglePlay,
                onSeek = onSeek,
                onToggleLandscape = onToggleLandscape,
                onBack = onBack,
            )
        }
    }
}

@Composable
private fun MvVideoSurface(
    controller: MvPlayerController,
    state: MvPlaybackState,
    wide: Boolean,
    modifier: Modifier = Modifier,
    onViewReady: (TextureView) -> Unit = {},
    onViewReleased: (TextureView) -> Unit = {},
) {
    var videoWidth by remember { mutableIntStateOf(0) }
    var videoHeight by remember { mutableIntStateOf(0) }
    val currentWide by rememberUpdatedState(wide)

    // Portrait: fit the whole frame inside the tall surface (letterboxed, nothing cropped).
    // Landscape: fill the screen with the usual center-crop.
    fun applyTransform(view: TextureView?) {
        if (view == null || videoWidth <= 0 || videoHeight <= 0 || view.width <= 0 || view.height <= 0) return
        val viewW = view.width.toFloat()
        val viewH = view.height.toFloat()
        val fill = if (currentWide) maxOf(viewW / videoWidth.toFloat(), viewH / videoHeight.toFloat())
        else minOf(viewW / videoWidth.toFloat(), viewH / videoHeight.toFloat())
        val matrix = Matrix().apply {
            setScale((videoWidth * fill) / viewW, (videoHeight * fill) / viewH, viewW * 0.5f, viewH * 0.5f)
        }
        view.setTransform(matrix)
    }

    LaunchedEffect(state.videoWidth, state.videoHeight) {
        videoWidth = state.videoWidth
        videoHeight = state.videoHeight
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = true
                addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    applyTransform(v as TextureView)
                }
                addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: android.view.View) {
                        val view = v as TextureView
                        controller.attachTextureView(view)
                        onViewReady(view)
                    }

                    override fun onViewDetachedFromWindow(v: android.view.View) {
                        val view = v as TextureView
                        controller.attachTextureView(null)
                        onViewReleased(view)
                    }
                })
            }
        },
        update = { view -> applyTransform(view) },
    )
}

@Composable
private fun MvControls(
    video: MusicVideo,
    song: Song?,
    fallbackTitle: String,
    fallbackArtist: String,
    wide: Boolean,
    state: MvPlaybackState,
    positionMs: Long,
    durationMs: Long,
    progress: Float,
    buffered: Float,
    activeQuality: String,
    qualityMenuOpen: Boolean,
    onQualityMenuOpenChange: (Boolean) -> Unit,
    onPickQuality: (String) -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onToggleLandscape: () -> Unit,
    onBack: () -> Unit,
) {
    val foreground = Color.White
    val muted = Color.White.copy(alpha = 0.72f)
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val shownFraction = dragFraction ?: progress
    val shownPosition = if (dragFraction != null && durationMs > 0L) {
        (dragFraction!! * durationMs).toLong()
    } else {
        positionMs
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.0f), Color.Black.copy(alpha = 0.82f))))
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(MiuixIcons.Symbol.ChevronBackward.toImageVector(), tr("back", "返回"), Modifier.size(22.dp), tint = foreground)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    video.title.ifBlank { song?.title ?: fallbackTitle },
                    color = foreground,
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = video.artist.ifBlank { song?.artist ?: fallbackArtist }
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        color = muted,
                        style = MiuixTheme.textStyles.body2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (video.qualities.isNotEmpty()) {
                MvQualityButton(
                    label = activeQuality.ifBlank { video.qualities.first().label },
                    expanded = qualityMenuOpen,
                    onExpandedChange = onQualityMenuOpenChange,
                    qualities = video.qualities,
                    activeLabel = activeQuality,
                    onPick = onPickQuality,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(mvFormatTime(shownPosition), color = foreground, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.22f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(buffered.coerceIn(0f, 1f))
                            .height(4.dp)
                            .background(Color.White.copy(alpha = 0.42f)),
                    )
                }
                Slider(
                    value = shownFraction.coerceIn(0f, 1f),
                    onValueChange = { dragFraction = it.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = durationMs > 0L,
                    valueRange = 0f..1f,
                    onValueChangeFinished = {
                        dragFraction?.let(onSeek)
                        dragFraction = null
                    },
                )
            }
            Text(mvFormatTime(durationMs), color = foreground, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val ended = state.ended && state.error == null
            val showPause = !ended && (state.isPlaying || (state.isLoading && state.playWhenReady))
            IconButton(onClick = onTogglePlay, modifier = Modifier.size(46.dp)) {
                val icon: ImageVector = when {
                    ended -> MiuixIcons.Symbol.Refresh.toImageVector()
                    showPause -> MiuixIcons.Symbol.Pause.toImageVector()
                    else -> MiuixIcons.Symbol.Play.toImageVector()
                }
                Icon(
                    icon,
                    when {
                        ended -> tr("mv_play_again", "重播")
                        showPause -> tr("mv_pause", "暂停")
                        else -> tr("mv_play", "播放")
                    },
                    Modifier.size(26.dp),
                    tint = foreground,
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onToggleLandscape, modifier = Modifier.size(40.dp)) {
                Icon(
                    MiuixIcons.Symbol.FullScreen.toImageVector(),
                    tr("mv_fullscreen", "横屏全屏"),
                    Modifier.size(22.dp),
                    tint = foreground,
                )
            }
        }
    }
}

@Composable
private fun MvQualityButton(
    label: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    qualities: List<MvQuality>,
    activeLabel: String,
    onPick: (String) -> Unit,
) {
    Box {
        GlassDialogButton(
            onClick = { onExpandedChange(!expanded) },
            colors = ButtonDefaults.buttonColorsPrimary(),
        ) {
            Text(label, color = Color.White, fontSize = 12.sp)
        }
        if (expanded) {
            GlassDropdownPopup(
                entries = listOf(
                    DropdownEntry(
                        items = qualities.map { quality ->
                            DropdownItem(
                                text = quality.label,
                                selected = quality.label == activeLabel,
                                onClick = { onPick(quality.label) },
                            )
                        },
                    ),
                ),
                show = true,
                onDismiss = { onExpandedChange(false) },
                dropdownColors = glassDropdownColors(),
                backdrop = LocalToolbarBackdrop.current,
                alignment = PopupPositionProvider.Align.End,
                useAnchorVerticalPosition = true,
            )
        }
    }
}

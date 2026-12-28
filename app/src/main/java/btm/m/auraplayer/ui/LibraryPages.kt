package btm.m.auraplayer.ui

import btm.m.auraplayer.data.renamedLocalPlaylist

import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.theme.MochiTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.R
import btm.m.auraplayer.data.*
import btm.m.auraplayer.ui.navigation.InteractiveHighlight
import btm.m.auraplayer.ui.player.findCachedArtworkMemoryEntry
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.itos.coui.search.CouiSearchBarDefaults
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedCornerStyle
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.SelectAll
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import btm.m.auraplayer.ui.navigation.appleMusicTabIcon
import btm.m.auraplayer.ui.player.LocalSongActions
import btm.m.auraplayer.ui.player.SongActionRequest
import java.util.Calendar
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun AuraTabIcon(index: Int, color: Color) {
    androidx.compose.foundation.Image(auraTabImageVector(index), null, Modifier.size(24.dp), colorFilter = ColorFilter.tint(color))
}

internal fun auraTabImageVector(index: Int) = when (index) {
    0 -> appleMusicTabIcon(0)
    1 -> appleMusicTabIcon(1)
    else -> appleMusicTabIcon(3)
}

// Slightly tighter than the mini player's 13.dp artwork corners.
internal val ListArtworkCornerRadius = 11.dp
internal val LocalFastScrolling = compositionLocalOf { false }

@Composable
fun Artwork(
    uri: String,
    modifier: Modifier = Modifier,
    circular: Boolean = false,
    cornerRadius: Dp = 16.dp,
    adaptIrregular: Boolean = !circular,
    shape: Shape? = null,
    useMemoryPlaceholderScan: Boolean = true,
    useLocalThumbnail: Boolean = false,
) {
    val context = LocalContext.current
    val fastScrolling = LocalFastScrolling.current
    val adapt = adaptIrregular && !circular && LocalAdaptIrregularCovers.current && uri.isNotBlank() && !fastScrolling
    val thumbnail = useLocalThumbnail && uri.startsWith("${LocalAudioArtwork.SCHEME}://")
    val cachedBitmap = remember(uri, context, thumbnail, fastScrolling) {
        if (thumbnail) LocalArtworkThumbnail(uri).cachedBitmap(SingletonImageLoader.get(context)) else null
    }
    val cachedRatio = rememberCoverAspectRatio(uri, enabled = adapt && !thumbnail)
    var measuredRatio by remember(uri, adapt) { mutableStateOf<Float?>(null) }
    val aspectRatio = cachedBitmap?.let { normalizeCoverAspectRatio(it.width.toFloat(), it.height.toFloat()) }
        ?: measuredRatio ?: cachedRatio
    val request = remember(uri, context, fastScrolling, useMemoryPlaceholderScan, thumbnail, cachedBitmap) {
        if (uri.isBlank() || fastScrolling || cachedBitmap != null) null
        else if (thumbnail) LocalArtworkThumbnail(uri).request(context)
        else {
            val placeholderKey = if (useMemoryPlaceholderScan) {
                findCachedArtworkMemoryEntry(SingletonImageLoader.get(context), uri)?.key
            } else {
                null
            }
            ImageRequest.Builder(context)
                .data(uri)
                .apply { if (placeholderKey != null) placeholderMemoryCacheKey(placeholderKey) }
                .build()
        }
    }
    val effectiveShape = shape ?: if (circular) CircleShape else RoundedCornerShape(cornerRadius)
    val cardModifier = (if (adapt) Modifier.fitCoverAspectRatio(aspectRatio) else Modifier.fillMaxSize())
        .clip(effectiveShape)
        .background(Brush.linearGradient(listOf(MiuixTheme.colorScheme.primaryContainer, MiuixTheme.colorScheme.surfaceContainer)))
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(cardModifier, contentAlignment = Alignment.Center) {
            if (cachedBitmap != null) {
                Image(
                    bitmap = remember(cachedBitmap) { cachedBitmap.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                if (circular) Text("♫", fontSize = 28.sp, color = MiuixTheme.colorScheme.primary.copy(alpha = .7f))
                else RecordSleeve(uri, Modifier.fillMaxSize())
                if (request != null) AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onSuccess = { state ->
                        if (adapt) {
                            recordCoverAspectRatio(
                                uri,
                                state.result.image.width.toFloat(),
                                state.result.image.height.toFloat(),
                            )?.let { measuredRatio = it }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private fun Song.displayDuration() = if (duration <= 0L && isCatalog) "—" else durationText(duration)
private fun durationText(ms: Long): String = "${ms / 60000}:${(ms / 1000 % 60).toString().padStart(2, '0')}"

internal fun Song.shouldShowVipBadge(settings: btm.m.auraplayer.data.Appearance): Boolean =
    cloud && vip && when (provider) {
        btm.m.auraplayer.data.PROVIDER_QQ -> settings.qqShowVipBadge
        in btm.m.auraplayer.data.catalogSources -> provider in settings.catalogVipBadges
        else -> settings.neteaseShowVipBadge
    }

@Composable
internal fun SongVipBadge(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Image(
        painter = painterResource(R.drawable.ic_vip_badge),
        contentDescription = "VIP",
        modifier = modifier.width(26.dp).height(13.5.dp),
        colorFilter = ColorFilter.tint(tint),
    )
}

/**
 * 列表行「MV」小徽标。底色取所在卡片（SeamlessCard 记录的真实底色）与卡片底色的混合：
 * 白色卡片上呈浅灰胶囊，深色卡片上呈半透明浅色胶囊；文字随之自动取高对比度前景色。
 */
@Composable
internal fun MvBadge(
    model: AuraViewModel,
    song: Song?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (song == null) return
    if (!model.mvBadge(song)) return
    val scheme = MiuixTheme.colorScheme
    val cardColor = LocalSeamlessCard.current?.color ?: scheme.surfaceContainer
    val dark = cardColor.luminance() < 0.5f
    val container = if (dark) Color.White.copy(alpha = 0.20f) else scheme.primary.copy(alpha = 0.12f)
    val tint = if (dark) Color.White.copy(alpha = 0.92f) else scheme.primary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(container)
            .padding(horizontal = if (compact) 4.dp else 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "MV",
            color = tint,
            fontSize = if (compact) 8.5.sp else 9.5.sp,
            lineHeight = if (compact) 10.5.sp else 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/** 面向不持有 [Song] 对象的列表行（如 MV 搜索结果）：只按探测结果渲染。 */
@Composable
internal fun MvBadgeState(
    show: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (!show) return
    val scheme = MiuixTheme.colorScheme
    val cardColor = LocalSeamlessCard.current?.color ?: scheme.surfaceContainer
    val dark = cardColor.luminance() < 0.5f
    val container = if (dark) Color.White.copy(alpha = 0.20f) else scheme.primary.copy(alpha = 0.12f)
    val tint = if (dark) Color.White.copy(alpha = 0.92f) else scheme.primary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(container)
            .padding(horizontal = if (compact) 4.dp else 5.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "MV",
            color = tint,
            fontSize = if (compact) 8.5.sp else 9.5.sp,
            lineHeight = if (compact) 10.5.sp else 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    model: AuraViewModel,
    onClick: () -> Unit,
    onLongAction: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    showDragHandle: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    dragHandleModifier: Modifier = Modifier,
    outerVerticalPadding: Dp = 2.dp,
    useLocalThumbnail: Boolean = false,
    originLabel: String = "",
    historyEntry: Boolean = false,
) {
    val layout = LocalAuraLayout.current
    val artworkSize = if (layout.tablet) 48.dp else 44.dp
    val openActions = LocalSongActions.current
    val backdrop = LocalToolbarBackdrop.current
    val haptics = LocalHapticFeedback.current
    val isCurrent = model.current?.key == song.key
    val showVip = song.shouldShowVipBadge(model.settings.value)
    val rowInteractionModifier = if (onLongPress != null && !selectionMode) {
        Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongPress()
            },
        )
    } else {
        Modifier.clickable(onClick = onClick)
    }

    @Composable
    fun RowArtwork() {
        Artwork(
            song.artwork,
            Modifier.size(artworkSize),
            cornerRadius = ListArtworkCornerRadius,
            useMemoryPlaceholderScan = false,
            useLocalThumbnail = useLocalThumbnail,
        )
    }

    @Composable
    fun SelectionLeading() {
        AnimatedVisibility(
            visible = selectionMode,
            enter = expandHorizontally(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.Start) +
                fadeIn(tween(200)) +
                scaleIn(tween(240), initialScale = 0.78f),
            exit = shrinkHorizontally(tween(220, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Start) +
                fadeOut(tween(160)) +
                scaleOut(tween(220), targetScale = 0.78f),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AuraCheckbox(
                    checked = selected,
                    onCheckedChange = onClick,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(10.dp))
            }
        }
    }

    @Composable
    fun TrailingActions(buttonSize: Dp, iconSize: Dp, moreTint: Color, dragTint: Color) {
        AnimatedVisibility(
            visible = !selectionMode,
            enter = expandHorizontally(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.End) +
                fadeIn(tween(200)) +
                scaleIn(tween(240), initialScale = 0.8f),
            exit = shrinkHorizontally(tween(200, easing = FastOutSlowInEasing), shrinkTowards = Alignment.End) +
                fadeOut(tween(160)) +
                scaleOut(tween(200), targetScale = 0.8f),
        ) {
            IconButton(onClick = { openActions(SongActionRequest(song, backdrop, onLongAction, historyEntry)) }, modifier = Modifier.size(buttonSize)) {
                Image(AuraMoreHorizontalIcon, tr("more", "更多"), Modifier.size(iconSize), colorFilter = ColorFilter.tint(moreTint))
            }
        }
        if (showDragHandle) {
            AnimatedVisibility(
                visible = selectionMode,
                enter = expandHorizontally(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.End) +
                    fadeIn(tween(200)) +
                    scaleIn(tween(240), initialScale = 0.8f),
                exit = shrinkHorizontally(tween(200, easing = FastOutSlowInEasing), shrinkTowards = Alignment.End) +
                    fadeOut(tween(160)) +
                    scaleOut(tween(200), targetScale = 0.8f),
            ) {
                Box(
                    modifier = Modifier
                        .size(buttonSize)
                        .clip(CircleShape)
                        .then(dragHandleModifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        imageVector = AuraDragHandleIcon,
                        contentDescription = tr("drag_to_reorder", "拖动排序"),
                        modifier = Modifier.size(20.dp),
                        colorFilter = ColorFilter.tint(dragTint),
                    )
                }
            }
        }
    }

    when (LocalAppUiStyle.current) {
        AppUiStyle.ONE -> {
            val palette = rememberActiveOneUiPalette()
            val targetBg = when {
                selectionMode && selected -> Color(palette.chip).copy(alpha = 0.86f)
                isCurrent -> Color(palette.chip).copy(alpha = 0.72f)
                else -> Color.Transparent
            }
            val rowBg by animateColorAsState(targetBg, tween(180), label = "oneRowBg")
            val titleColor = if (isCurrent) Color(palette.accentDeep) else Color(palette.text)
            val subColor = Color(palette.subText)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = outerVerticalPadding)
                    .clip(RoundedCornerShape(16.dp))
                    .background(rowBg)
                    .then(rowInteractionModifier)
                    .padding(vertical = 7.dp, horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectionLeading()
                RowArtwork()
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        song.title.ifBlank { tr("unknown_title", "未命名歌曲") },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 15.5.sp,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        color = titleColor,
                    )
                    Row(
                        modifier = Modifier.padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (showVip) SongVipBadge(Color(palette.accentDeep))
                        MvBadge(model, song)
                        Text(
                            listOf(originLabel, song.artist, song.album).filter(String::isNotBlank).distinct().joinToString(" · "),
                            fontSize = 13.sp,
                            color = subColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(song.displayDuration(), fontSize = 12.sp, color = subColor)
                    TrailingActions(
                        buttonSize = 40.dp,
                        iconSize = 20.dp,
                        moreTint = if (isCurrent) Color(palette.accentDeep) else subColor,
                        dragTint = subColor,
                    )
                }
            }
            return
        }
        AppUiStyle.MATERIAL -> {
            val scheme = rememberActiveExpressiveScheme()
            val targetBg = when {
                selectionMode && selected -> scheme.primaryContainer.copy(alpha = 0.52f)
                isCurrent -> scheme.secondaryContainer
                else -> Color.Transparent
            }
            val rowBg by animateColorAsState(targetBg, tween(180), label = "materialRowBg")
            val titleColor = if (isCurrent) scheme.onSecondaryContainer else scheme.onSurface
            val subColor = if (isCurrent) scheme.onSecondaryContainer.copy(alpha = 0.78f) else scheme.onSurfaceVariant
            val vipTint = if (isCurrent) scheme.onSecondaryContainer else scheme.primary
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = outerVerticalPadding)
                    .clip(RoundedCornerShape(18.dp))
                    .background(rowBg)
                    .then(rowInteractionModifier)
                    .padding(vertical = 6.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SelectionLeading()
                RowArtwork()
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        song.title.ifBlank { tr("unknown_title", "未命名歌曲") },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 15.5.sp,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        color = titleColor,
                    )
                    Row(
                        modifier = Modifier.padding(top = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (showVip) SongVipBadge(vipTint)
                        MvBadge(model, song)
                        Text(
                            listOf(originLabel, song.artist, song.album).filter(String::isNotBlank).distinct().joinToString(" · "),
                            fontSize = 13.sp,
                            color = subColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(song.displayDuration(), fontSize = 12.sp, color = subColor)
                    TrailingActions(
                        buttonSize = 40.dp,
                        iconSize = 20.dp,
                        moreTint = if (isCurrent) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                        dragTint = scheme.onSurfaceVariant,
                    )
                }
            }
            return
        }
        AppUiStyle.HYPER -> Unit
    }
    val hyperTargetBg = if (selectionMode && selected) {
        MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.38f)
    } else {
        Color.Transparent
    }
    val hyperRowBg by animateColorAsState(hyperTargetBg, tween(180), label = "hyperRowBg")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = outerVerticalPadding)
            .clip(RoundedCornerShape(12.dp))
            .background(hyperRowBg)
            .then(rowInteractionModifier)
            .padding(vertical = 5.5.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectionLeading()
        RowArtwork()
        Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
            Text(song.title.ifBlank { tr("unknown_title", "未命名歌曲") }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                color = if (isCurrent) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface)
            Row(
                modifier = Modifier.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (showVip) SongVipBadge(MiuixTheme.colorScheme.primary)
                MvBadge(model, song)
                Text(listOf(originLabel, song.artist, song.album).filter(String::isNotBlank).distinct().joinToString(" · "), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(song.displayDuration(), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            TrailingActions(
                buttonSize = 44.dp,
                iconSize = 22.dp,
                moreTint = MiuixTheme.colorScheme.primary,
                dragTint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
fun SectionTitle(title: String) { Text(title, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.Bold) }

private fun LazyListScope.songRows(
    tracks: List<Song>,
    model: AuraViewModel,
    columns: Int,
    horizontalPadding: Dp = 0.dp,
    onRemove: ((Song) -> Unit)? = null,
    historyEntry: Boolean = false,
    onPlay: ((Int) -> Unit)? = null,
    selectionMode: Boolean = false,
    selectedKeys: Set<String> = emptySet(),
    onToggleSelect: ((Song) -> Unit)? = null,
    onLongPress: ((Song) -> Unit)? = null,
    useLocalThumbnails: Boolean = false,
    cloudKeys: Set<String>? = null,
    localKeys: Set<String> = emptySet(),
    savedDetails: Map<String,String> = emptyMap(),
) {
    val rowCount = (tracks.size + columns - 1) / columns
    items(rowCount, key = { tracks[it * columns].key }, contentType = { "song_row" }) { rowIndex ->
        val start = rowIndex * columns
        val end = (start + columns).coerceAtMost(tracks.size)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            for (index in start until end) {
                val song = tracks[index]
                Box(Modifier.weight(1f)) {
                    SongRow(
                        song = song,
                        model = model,
                        onClick = {
                            if (selectionMode && onToggleSelect != null) onToggleSelect(song)
                            else onPlay?.invoke(index) ?: model.play(tracks, index)
                        },
                        onLongAction = onRemove?.let { { it(song) } },
                        historyEntry = historyEntry,
                        selectionMode = selectionMode,
                        selected = song.key in selectedKeys,
                        showDragHandle = false,
                        onLongPress = onLongPress?.let { { it(song) } },
                        useLocalThumbnail = useLocalThumbnails,
                        originLabel = savedDetails[song.uri] ?: playlistOrigin(song,cloudKeys,localKeys),
                    )
                }
            }
            repeat(columns - (end - start)) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun PermissionCard(onClick: () -> Unit) {
    SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(18.dp)) {
        Text(tr("permission_title", "导入本地音乐"), fontWeight = FontWeight.Bold)
        Text(tr("permission_summary", "授权读取音频后，歌曲、专辑和艺术家会自动出现在这里"), style = MiuixTheme.textStyles.body2,
            modifier = Modifier.padding(vertical = 10.dp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        GlassDialogButton(onClick, colors = ButtonDefaults.buttonColorsPrimary()) { Text(tr("grant_audio", "授权读取音乐")) }
    }
}

@Composable
fun SongsPage(
    model: AuraViewModel,
    padding: PaddingValues,
    requestPermission: () -> Unit,
    locateKey: String? = null,
    onLocated: () -> Unit = {},
    selectionMode: Boolean = false,
    selectedKeys: Set<String> = emptySet(),
    onEnterSelection: (Song) -> Unit = {},
    onToggleSelect: (Song) -> Unit = {},
    onOpenSecondary: (Int) -> Unit = {},
) {
    val songs = model.sortedSongs
    val columns = LocalAuraLayout.current.listColumns
    val listState = rememberLazyListState()
    val pullToRefreshState = rememberPullToRefreshState()
    var isRefreshing by remember { mutableStateOf(false) }
    var isFastScrolling by remember { mutableStateOf(false) }
    val effectivePadding = if (selectionMode) {
        PaddingValues(
            start = padding.calculateStartPadding(androidx.compose.ui.platform.LocalLayoutDirection.current),
            top = padding.calculateTopPadding(),
            end = padding.calculateEndPadding(androidx.compose.ui.platform.LocalLayoutDirection.current),
            bottom = padding.calculateBottomPadding() + 72.dp,
        )
    } else {
        padding
    }

    LaunchedEffect(isRefreshing) {
        if (!isRefreshing) return@LaunchedEffect
        val start = System.currentTimeMillis()
        try {
            model.refreshLibrary()
            snapshotFlow { model.scanning }.first { !it }
        } finally {
            isRefreshing = false
        }
    }

    val context = LocalContext.current
    val categoryMask = model.settings.value.libraryMask
    val localStudio=rememberStudio()
    val categoryIds=localStudio.ordered("local.categories",(0..3).filter{categoryMask and (1 shl it)!=0}.map{it.toString()})
        .filter{localStudio.editing || !localStudio.hidden("local.categories",it)}
    val headerCount = (if(localStudio.hasDesk("local")) 1 else 0) + (if(selectionMode || (!localStudio.editing && localStudio.hidden("local","downloads"))) 0 else 1) + (if (categoryIds.isNotEmpty() && (localStudio.editing || !localStudio.hidden("local","song_categories"))) 1 else 0) + (if (model.hasPermission) 0 else 1)
    // Only consume a return request on the visible local tab, once the scan and
    // list measurement have settled. A later track change must not move the list.
    LaunchedEffect(locateKey, songs, columns, headerCount, selectionMode, model.scanning, model.current?.key) {
        val key = locateKey ?: return@LaunchedEffect
        if (selectionMode || model.scanning || localStudio.editing) return@LaunchedEffect
        if (model.current?.key != key || isFastScrolling || listState.isScrollInProgress) {
            onLocated()
            return@LaunchedEffect
        }
        val index = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            songs.indexOfFirst { it.key == key }
        }
        if (index >= 0) {
            val row = headerCount + index / columns.coerceAtLeast(1)
            val layout = snapshotFlow { listState.layoutInfo }.first { it.totalItemsCount > 0 && it.viewportEndOffset > 0 }
            val space = (layout.viewportEndOffset - layout.afterContentPadding).coerceAtLeast(0)
            if (!listState.isScrollInProgress) listState.scrollToItem(row, -space / 3)
        }
        onLocated()
    }
    var firstViewportReady by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Use the smallest song cover to cover the viewport across all row styles.
        val viewportRows = (maxHeight / 44.dp).toInt().coerceIn(1, 40) + 1
        val prefetchRows = 6
        LaunchedEffect(songs, columns, headerCount, viewportRows, context) {
            if (songs.isEmpty()) return@LaunchedEffect
            fun songsInRows(startRow: Int, endRow: Int): List<Song> {
                val start = ((startRow - headerCount).coerceAtLeast(0) * columns).coerceAtMost(songs.size)
                val end = ((endRow - headerCount).coerceAtLeast(0) * columns).coerceAtMost(songs.size)
                return songs.subList(start, end)
            }

            if (!firstViewportReady) {
                val firstRow = listState.firstVisibleItemIndex
                LocalArtworkThumbnail.prefetchCached(
                    context,
                    songsInRows(firstRow, firstRow + viewportRows + prefetchRows),
                )
                firstViewportReady = true
            }

            var lastStart = listState.firstVisibleItemIndex
            snapshotFlow {
                val items = listState.layoutInfo.visibleItemsInfo
                items.firstOrNull()?.index?.let { it..items.last().index }
            }.collectLatest { visible ->
                if (visible == null) return@collectLatest
                val before = songsInRows(visible.first - prefetchRows, visible.first)
                val afterStart = visible.last + 1
                val after = songsInRows(afterStart, afterStart + prefetchRows)
                val upcoming = if (visible.first < lastStart) before + after else after + before
                lastStart = visible.first
                LocalArtworkThumbnail.prefetchCached(context, upcoming)
            }
        }
        // Draw rows immediately. Thumbnail prefetch must never gate the first frame.

        CompositionLocalProvider(LocalFastScrolling provides isFastScrolling) {
            PullToRefresh(
                isRefreshing = isRefreshing,
                onRefresh = { isRefreshing = true },
                modifier = Modifier.fillMaxSize(),
                pullToRefreshState = pullToRefreshState,
                contentPadding = effectivePadding,
                topAppBarScrollBehavior = LocalPageScroll.current,
                color = MiuixTheme.colorScheme.primary,
                refreshTexts = listOf(
                    tr("pull_to_refresh", "下拉刷新"),
                    tr("release_to_refresh", "松开刷新"),
                    tr("refreshing", "正在刷新…"),
                    tr("refresh_completed", "刷新完成"),
                ),
            ) {
                val layoutStudio0=rememberStudio()
                StudioColumn(pageContentModifier(), state = listState, contentPadding = effectivePadding) {
                    studioList(layoutStudio0,"local"){
        if (categoryIds.isNotEmpty()) item("song_categories", contentType = "song_categories") {
            val bookmarkCount = remember(model.lyricBookmarks.revision) { model.lyricBookmarks.count() }
            val categoryDefaults = listOf(
                tr("albums", "专辑") to 0,
                tr("artists", "艺术家") to 1,
                tr("playback_lists", "播放列表") to 2,
                tr("lyric_bookmarks", "歌词收藏夹") to 3,
            ).filter { categoryMask and (1 shl it.second) != 0 }
            val categoryItems=categoryIds.mapNotNull{id -> categoryDefaults.firstOrNull{it.second.toString()==id}}
            if (!localStudio.editing && LocalAppUiStyle.current == AppUiStyle.ONE) {
                val palette = rememberActiveOneUiPalette()
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    categoryItems.chunked(2).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEach { (label, target) ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(Color(palette.card))
                                        .clickable { onOpenSecondary(target) }
                                        .padding(horizontal = 10.dp, vertical = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        color = Color(palette.accentDeep),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (!localStudio.editing && LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
                val scheme = rememberActiveExpressiveScheme()
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    categoryItems.chunked(2).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEach { (label, target) ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(scheme.secondaryContainer)
                                        .clickable { onOpenSecondary(target) }
                                        .padding(horizontal = 10.dp, vertical = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        color = scheme.onSecondaryContainer,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                    Column {
                        categoryItems.forEach { (label,target) ->
                            androidx.compose.runtime.key(target) {
                                StudioFrame(localStudio,StudioTarget("local.categories",target.toString(),label,categoryIds)){
                                    Preference(label,summary=bookmarkCount.takeIf { target==3 && it>0 }?.let { tr("lyric_bookmarks_count_badge","%d 条").format(it) },
                                        onClick={onOpenSecondary(target)})
                                }
                            }
                        }
                    }
                }
            }
        }
        if(!selectionMode) item("downloads") {
            val manage=LocalDownloads.current
            SeamlessCard(Modifier.fillMaxWidth().padding(top = if (categoryMask != 0) 12.dp else 0.dp, bottom = 12.dp),
                cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                Column {
                    Preference("下载管理", if (model.fileJobs.isNotEmpty()) "${model.fileJobs.size} 项进行中" else "已下载 ${model.downloadedSongs.size} 首", onClick = manage)
                    TagBatchControls(model)
                }
            }
        }
        if (!model.hasPermission) item { PermissionCard(requestPermission) }
        else if (model.songs.isEmpty()) item { EmptyState(tr("no_songs", "没有找到歌曲"), tr("check_filters", "请检查音乐权限、文件夹与筛选设置"), tr("rescan", "重新扫描"), { model.refreshLibrary() }) }
                songRows(
                    tracks = songs,
                    model = model,
                    columns = columns,
                    selectionMode = selectionMode,
                    selectedKeys = selectedKeys,
                    onToggleSelect = onToggleSelect,
                    onLongPress = onEnterSelection,
                    useLocalThumbnails = true,
                )
                    }
                }
            }
        }
        LocalSongsFastScroller(
            listState = listState,
            songs = songs,
            sortOrder = model.songSort.order,
            columns = columns,
            headerCount = headerCount,
            currentPlayingKey = model.current?.key,
            contentPadding = effectivePadding,
            onDraggingChange = { isFastScrolling = it },
        )
    }
}

@Composable
internal fun DownloadedMusicPage(model: AuraViewModel, padding: PaddingValues, selection: DeviceSongSelection,
                                 songs: List<Song>, query: String, onQuery: (String) -> Unit,
                                 byTitle: Boolean, toggleOrder: () -> Unit) {
    val all = model.downloadedSongs
    var expanded by rememberSaveable { mutableStateOf(false) }
    val columns = LocalAuraLayout.current.listColumns
    val state = rememberLazyListState()
    LaunchedEffect(model) { model.refreshDownloadedSongs() }
    LaunchedEffect(query, byTitle) { if (state.firstVisibleItemIndex > 0) state.scrollToItem(0) }
    val layoutStudio1=rememberStudio()
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    val listPadding = if (!selection.active) padding else PaddingValues(
        start = padding.calculateStartPadding(direction), top = padding.calculateTopPadding(),
        end = padding.calculateEndPadding(direction), bottom = padding.calculateBottomPadding() + 76.dp,
    )
    StudioColumn(pageContentModifier(), state = state, contentPadding = listPadding) {
        studioList(layoutStudio1,"downloads"){
        item("transfers") { Column { TransferPanel(model) } }
        item("downloadOrder") {
            val count = if (query.isBlank()) "${all.size}" else "${songs.size}/${all.size}"
            val order = if (byTitle) "歌名排序" else "最近下载优先"
            SeamlessCard(Modifier.fillMaxWidth().padding(vertical = 10.dp), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                Preference("已下载 · $count 首", if (all.size <= 1) "本机已保存的音乐" else "$order · 点击切换排序", all.size > 1) {
                    toggleOrder()
                }
            }
        }
        if (all.isNotEmpty() || query.isNotEmpty()) item("downloadSearch") {
            // Inline search is part of the layer captured for the toolbar. Sampling it here
            // creates a RenderNode cycle, including on the expanded cancel button.
            CompositionLocalProvider(LocalToolbarBackdrop provides null) {
                PlaylistHeaderSearchBar(query, expanded, onQuery, { expanded = it }, { expanded = false },
                    placeholder = "搜索已下载的歌曲、歌手、专辑或文件名")
            }
        }
        if (all.isEmpty() && model.fileTransfers.isEmpty() && !model.downloadBusy) {
            item { EmptyState("暂无已下载的音乐", "平台、音源和自定义地址下载完成后会出现在这里") }
        } else if (all.isNotEmpty() && songs.isEmpty()) {
            item { EmptyState("没有匹配的下载", "请更换关键词或清空搜索") }
        }
        songRows(songs, model, columns, savedDetails = model.savedAudioDetails,
            selectionMode = selection.active, selectedKeys = selection.keys,
            onToggleSelect = selection::toggle, onLongPress = selection::startWith)
        }
    }
}

@Composable
fun CollectionTile(title: String, subtitle: String, art: String, modifier: Modifier = Modifier, circular: Boolean = false, foreground: Color = MiuixTheme.colorScheme.onSurface, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(2.dp)) {
        Artwork(art, Modifier.fillMaxWidth().aspectRatio(1f), circular)
        Text(title, color = foreground, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
        Text(subtitle, style = MiuixTheme.textStyles.body2, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = foreground.copy(alpha = .66f), modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
fun AlbumsArtistsPage(model: AuraViewModel, padding: PaddingValues, tab: Int) {
    val collections = remember(model.songs, tab) {
        if (tab == 0) model.songs.groupBy { HomeLibrary.albumKey(it) }.map { (key, tracks) ->
            MusicCollection(key, tracks.first().album, tracks.first().artist, tracks.sortedBy { it.track }, tracks.first().artwork)
        }.sortedBy { it.title }
        else model.songs.groupBy { HomeLibrary.artistKey(it) }.map { (key, tracks) ->
            MusicCollection(key, tracks.first().artist, "${tracks.size} ${tr("song_count", "首歌曲")}", tracks, tracks.first().artwork)
        }.sortedBy { it.title }
    }
    val layout = LocalAuraLayout.current
    LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (collections.isEmpty()) item { EmptyState(tr("no_collections", "暂无内容"), tr("library_content_hint", "本地音乐会自动归类到这里")) }
        items(collections.chunked(layout.gridColumns)) { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(if (layout.tablet) 12.dp else 14.dp)) {
                pair.forEach { collection -> CollectionTile(collection.title, collection.subtitle, collection.artwork, Modifier.weight(1f), tab == 1) { model.openCollection(collection) } }
                repeat(layout.gridColumns - pair.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

internal fun filterPlaylistSongs(songs: List<Song>, query: String): List<Song> {
    val terms = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (terms.isEmpty()) return songs
    return songs.filter { song ->
        terms.all { term ->
            song.title.contains(term, ignoreCase = true) ||
                song.artist.contains(term, ignoreCase = true) ||
                song.album.contains(term, ignoreCase = true) ||
                song.albumArtist.contains(term, ignoreCase = true)
        }
    }
}

internal fun shouldAutoLoadRemainingPlaylistTracks(
    searchActive: Boolean,
    hasMore: Boolean,
    loading: Boolean,
    failed: Boolean,
    accountRequiredMissing: Boolean = false,
): Boolean = searchActive && hasMore && !loading && !failed && !accountRequiredMissing

@Composable
internal fun PlaylistHeaderSearchBar(
    query: String,
    expanded: Boolean,
    onQueryChange: (String) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    onSearch: () -> Unit,
    placeholder: String = tr("playlist_search_hint", "搜索歌单内歌曲、歌手或专辑"),
) {
    if (LocalAppUiStyle.current == AppUiStyle.ONE) {
        val palette = rememberActiveOneUiPalette()
        val focusManager = LocalFocusManager.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LocalAuraLayout.current.pageMargin)
                .padding(top = 4.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(Color(palette.cardAlt), CircleShape)
                    .clickable { if (!expanded) onExpandedChange(true) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    MiuixIcons.Symbol.Search.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = Color(palette.subText),
                )
                Spacer(Modifier.width(12.dp))
                BasicTextField(
                    value = query,
                    onValueChange = {
                        if (!expanded) onExpandedChange(true)
                        onQueryChange(it)
                    },
                    singleLine = true,
                    textStyle = MiuixTheme.textStyles.body1.copy(color = Color(palette.text)),
                    cursorBrush = SolidColor(Color(palette.accentDeep)),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        focusManager.clearFocus()
                        onSearch()
                    }),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    placeholder,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MiuixTheme.textStyles.body1,
                                    color = Color(palette.subText),
                                )
                            }
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(32.dp)) {
                        Icon(MiuixIcons.Symbol.Close1.toImageVector(), tr("clear", "清空"), Modifier.size(18.dp), tint = Color(palette.subText))
                    }
                }
            }
            if (expanded || query.isNotEmpty()) {
                OneUiButton(
                    onClick = {
                        focusManager.clearFocus()
                        onQueryChange("")
                        onExpandedChange(false)
                    },
                ) {
                    Text(tr("cancel", "取消"), fontSize = 13.5.sp)
                }
            }
        }
        return
    }
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        val scheme = rememberActiveExpressiveScheme()
        val focusManager = LocalFocusManager.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LocalAuraLayout.current.pageMargin)
                .padding(top = 4.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(scheme.surfaceContainerHigh, CircleShape)
                    .clickable { if (!expanded) onExpandedChange(true) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    MiuixIcons.Symbol.Search.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                BasicTextField(
                    value = query,
                    onValueChange = {
                        if (!expanded) onExpandedChange(true)
                        onQueryChange(it)
                    },
                    singleLine = true,
                    textStyle = MiuixTheme.textStyles.body1.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        focusManager.clearFocus()
                        onSearch()
                    }),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    placeholder,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MiuixTheme.textStyles.body1,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(32.dp)) {
                        Icon(MiuixIcons.Symbol.Close1.toImageVector(), tr("clear", "清空"), Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
                    }
                }
            }
            if (expanded || query.isNotEmpty()) {
                MaterialExpressiveButton(
                    onClick = {
                        focusManager.clearFocus()
                        onQueryChange("")
                        onExpandedChange(false)
                    },
                ) {
                    Text(tr("cancel", "取消"), fontSize = 13.5.sp)
                }
            }
        }
        return
    }
    val scheme = MiuixTheme.colorScheme
    val shape = remember { Capsule(RoundedCornerStyle.Continuous) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val animationScope = rememberCoroutineScope()
    val highlight = remember(animationScope) {
        InteractiveHighlight(animationScope) { size, offset ->
            Offset(offset.x.coerceIn(0f, size.width), offset.y.coerceIn(0f, size.height))
        }
    }
    val searchActive = expanded || query.isNotEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 8.dp)
            .height(CouiSearchBarDefaults.height)
            .padding(horizontal = CouiSearchBarDefaults.horizontalMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(CouiSearchBarDefaults.surfaceHeight)
                .clip(shape)
                .headerSearchSurface(shape)
                .then(highlight.gestureModifier)
                .then(highlight.modifier)
                .clickable(interactionSource = null, indication = null) {
                    if (!expanded) onExpandedChange(true)
                    focusRequester.requestFocus()
                    keyboard?.show()
                }
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MiuixIcons.Symbol.Search.toImageVector(),
                contentDescription = null,
                modifier = Modifier.size(CouiSearchBarDefaults.iconSize),
                tint = scheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = query,
                onValueChange = {
                    if (!expanded) onExpandedChange(true)
                    onQueryChange(it)
                },
                singleLine = true,
                textStyle = MiuixTheme.textStyles.body1.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    onSearch()
                }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = placeholder,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MiuixTheme.textStyles.body1,
                                color = scheme.onSurfaceVariantSummary,
                            )
                        }
                        inner()
                    }
                },
            )
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = MiuixIcons.Symbol.Close1.toImageVector(),
                        contentDescription = tr("clear", "清空"),
                        modifier = Modifier.size(18.dp),
                        tint = scheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                Spacer(Modifier.width(8.dp))
            }
        }
        AnimatedVisibility(
            visible = searchActive,
            enter = fadeIn(tween(220)) + expandHorizontally(expandFrom = Alignment.End),
            exit = fadeOut(tween(180)) + shrinkHorizontally(shrinkTowards = Alignment.End),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(CouiSearchBarDefaults.cancelGap))
                Box(
                    modifier = Modifier
                        .height(CouiSearchBarDefaults.surfaceHeight)
                        .clip(shape)
                        .headerSearchSurface(shape)
                        .clickable {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            onQueryChange("")
                            onExpandedChange(false)
                        }
                        .padding(horizontal = CouiSearchBarDefaults.cancelPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tr("cancel", "取消"),
                        color = scheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun Modifier.headerSearchSurface(shape: Capsule): Modifier {
    val backdrop = LocalToolbarBackdrop.current
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < .5f
    val colorStyle = LocalAppInterfaceStyle.current == AppInterfaceStyle.COLOR
    val advancedMaterial = LocalAdvancedMaterialEnabled.current
    val surfaceTint = when {
        LocalAuraColorStyle.current.isDynamicEnabled || usesHyperGlass() ->
            lerp(scheme.surfaceContainer, scheme.primaryContainer, if (dark) .22f else .16f)
        dark -> Color(0xFF242424)
        else -> Color(0xFFF5F5F5)
    }
    if (backdrop == null || !advancedMaterial || !isRuntimeShaderSupported()) {
        return background(surfaceTint.copy(alpha = if (advancedMaterial) .92f else 1f), shape)
    }
    val tintAlpha = when {
        usesMochiGlass() -> if (colorStyle) .32f else .26f
        colorStyle -> .62f
        else -> .58f
    }
    val collapsed = LocalToolbarCollapsed.current
    return drawAppGlassBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            materialBlur((if (colorStyle) 14.dp else 4.dp).toPx(), it)
            materialLens(
                10.dp.toPx(),
                (if (colorStyle) 0.dp else 24.dp).toPx(),
                it,
                depthEffect = true,
                chromaticAberration = !colorStyle,
            )
        },
        highlight = { Highlight.Default.copy(alpha = if (colorStyle) .82f else .65f) },
        shadow = {
            Shadow.Default.copy(
                radius = 10.dp,
                color = if (dark) Color.Black else Color.Gray,
                alpha = .14f + collapsed() * .18f,
            )
        },
        onDrawSurface = { drawRect(surfaceTint.copy(alpha = it.alpha(tintAlpha))) },
    )
}

@Composable
internal fun Modifier.searchHeaderSurface(shape: Shape): Modifier {
    val backdrop = LocalToolbarBackdrop.current
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < .5f
    val advancedMaterial = LocalAdvancedMaterialEnabled.current
    val surfaceTint = if (dark) Color(0xFF1B1B1D) else Color.White
    if (backdrop == null || !advancedMaterial || !isRuntimeShaderSupported()) {
        return background(surfaceTint.copy(alpha = if (advancedMaterial) .94f else 1f), shape)
    }
    val tintAlpha = if (dark) .72f else .80f
    return drawAppGlassBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            materialBlur(18.dp.toPx(), it)
            materialLens(8.dp.toPx(), 18.dp.toPx(), it, depthEffect = true, chromaticAberration = false)
        },
        highlight = { Highlight.Default.copy(alpha = .70f) },
        shadow = { Shadow.Default.copy(radius = 8.dp, color = Color.Black, alpha = .08f) },
        onDrawSurface = { drawRect(surfaceTint.copy(alpha = it.alpha(tintAlpha))) },
    )
}

internal fun resolvePlaylistCoverUri(
    model: AuraViewModel,
    collection: MusicCollection,
    cloud: CloudPlaylistContent?,
): String {
    if (collection.artwork.isNotBlank()) return collection.artwork
    val localPlaylist = model.history.playlists().find { "playlist:${it.id}" == collection.key }
    val tracks = if (localPlaylist != null) {
        model.localPlaylistTracks(localPlaylist)
    } else {
        cloud?.songs ?: collection.songs
    }
    return tracks.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
}

@Composable
private fun BlurredPlaylistCoverBackdrop(
    coverUri: String,
    bannerTheme: HomeBannerTheme,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val surface = MiuixTheme.colorScheme.surface
    val dark = surface.luminance() < 0.5f
    val advancedMaterial = LocalAdvancedMaterialEnabled.current
    if (coverUri.isBlank()) {
        Box(
            modifier.background(
                Brush.linearGradient(
                    listOf(
                        MiuixTheme.colorScheme.primaryContainer,
                        MiuixTheme.colorScheme.tertiaryContainer,
                        MiuixTheme.colorScheme.surfaceContainerHigh,
                    ),
                ),
            ),
        )
        return
    }
    val request = remember(coverUri, context) {
        val placeholderKey = findCachedArtworkMemoryEntry(SingletonImageLoader.get(context), coverUri)?.key
        ImageRequest.Builder(context)
            .data(coverUri)
            .size(384)
            .precision(Precision.INEXACT)
            .apply { if (placeholderKey != null) placeholderMemoryCacheKey(placeholderKey) }
            .build()
    }
    Box(modifier.clipToBounds().background(bannerTheme.surfaceColor)) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    scaleX = 1.16f
                    scaleY = 1.16f
                }
                .then(if (advancedMaterial) Modifier.blur(24.dp) else Modifier),
        )
        val scrimAlpha = when {
            !advancedMaterial -> if (dark) 0.62f else 0.68f
            dark -> 0.22f
            else -> 0.26f
        }
        Box(Modifier.matchParentSize().background(bannerTheme.surfaceColor.copy(alpha = scrimAlpha)))
    }
}

/**
 * Covers the strip that PullToRefresh opens above the playlist hero while the user pulls down.
 *
 * It lives *under* PullToRefresh so the refresh indicator stays on top, and it paints exactly one
 * copy of the artwork: the same blurred cover, bottom-aligned with the hero and scaled up so its
 * top edge reaches the window top. `PlaylistHeroHeader` hides its own backdrop as soon as this
 * layer is active, so the two never end up drawn together at different scales.
 */
@Composable
private fun PlaylistHeroStretchBackdrop(
    coverUri: String,
    bannerTheme: HomeBannerTheme,
    pageTopWindow: State<Float>,
    heroTopWindow: State<Float>,
    heroHeightPx: State<Float>,
    modifier: Modifier = Modifier,
) {
    val heroHeight = heroHeightPx.value
    if (heroHeight <= 0f) return
    val heroHeightDp = with(LocalDensity.current) { heroHeight.toDp() }

    Box(
        modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                val gap = (heroTopWindow.value - pageTopWindow.value).coerceAtLeast(0f)
                val height = (gap + heroHeight).roundToInt()
                    .coerceIn(0, constraints.maxHeight)
                if (height == 0) {
                    layout(constraints.maxWidth, 0) {}
                } else {
                    val placeable = measurable.measure(
                        Constraints.fixed(constraints.maxWidth, height),
                    )
                    layout(constraints.maxWidth, height) { placeable.place(0, 0) }
                }
            }
            .clipToBounds(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(heroHeightDp)
                .graphicsLayer {
                    val gap = heroTopWindow.value - pageTopWindow.value
                    if (gap > 0.5f && size.height > 0f) {
                        alpha = 1f
                        val scale = (size.height + gap) / size.height
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0.5f, 1f)
                        translationY = gap
                    } else {
                        alpha = 0f
                    }
                },
        ) {
            ImmersiveBannerSurfaceBackdrop(
                bannerTheme = bannerTheme,
                backgroundStyle = HomeBackgroundStyle.COLOR,
                modifier = Modifier.matchParentSize(),
            ) {
                BlurredPlaylistCoverBackdrop(
                    coverUri = coverUri,
                    bannerTheme = bannerTheme,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

@Composable
private fun PlaylistHeroHeader(
    title: String,
    coverUri: String,
    metaText: String,
    bannerTheme: HomeBannerTheme,
    immersiveTopPadding: Dp,
    pageMargin: Dp,
    playEnabled: Boolean,
    pageTopWindow: State<Float>,
    heroTopWindow: State<Float>,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
) {
    val layout = LocalAuraLayout.current
    val coverSize = if (layout.tablet) 132.dp else 116.dp
    val adaptiveTextColors = rememberAdaptiveBannerTextColors(
        bannerUri = coverUri,
        bannerStyle = LocalBannerStyle.IMMERSIVE,
        styleConfig = LocalBannerStyleConfig(backgroundStyle = HomeBackgroundStyle.COLOR),
        bannerTheme = bannerTheme,
    )
    val titleColor = if (bannerTheme.isCustom) adaptiveTextColors.titleColor else MiuixTheme.colorScheme.onSurface
    val subtitleColor = if (bannerTheme.isCustom) adaptiveTextColors.subtitleColor else MiuixTheme.colorScheme.onSurfaceVariantSummary
    val playAccent = if (bannerTheme.isCustom) bannerTheme.accent else MiuixTheme.colorScheme.primary
    val playOnAccent = if (bannerTheme.isCustom) bannerTheme.onAccent else MiuixTheme.colorScheme.onPrimary
    val shuffleBg = titleColor.copy(alpha = 0.14f)
    val topPad = immersiveTopPadding + 10.dp

    Box(Modifier.fillMaxWidth()) {
        // While PullToRefresh pulls down, PlaylistHeroStretchBackdrop paints the artwork from the
        // page top down to the hero's bottom edge. As soon as that layer takes over, step aside
        // completely: keeping both copies on screen shows the same cover at two different scales,
        // which reads as a doubled, misaligned image right at the seam.
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer {
                    val gap = heroTopWindow.value - pageTopWindow.value
                    alpha = if (gap > 0.5f) 0f else 1f
                },
        ) {
            ImmersiveBannerSurfaceBackdrop(
                bannerTheme = bannerTheme,
                backgroundStyle = HomeBackgroundStyle.COLOR,
                modifier = Modifier.fillMaxSize(),
            ) {
                BlurredPlaylistCoverBackdrop(
                    coverUri = coverUri,
                    bannerTheme = bannerTheme,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topPad, start = pageMargin, end = pageMargin, bottom = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val coverModifier = if (LocalAdaptIrregularCovers.current && coverUri.isNotBlank()) {
                Modifier.width(coverSize).heightIn(max = coverSize)
            } else {
                Modifier.size(coverSize)
            }
            Artwork(coverUri, coverModifier, cornerRadius = 16.dp)
            Spacer(Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.title3,
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = metaText,
                    style = MiuixTheme.textStyles.body2,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .height(42.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .alpha(if (playEnabled) 1f else 0.45f)
                            .clickable(enabled = playEnabled, onClick = onPlay)
                            .background(playAccent)
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(R.drawable.ic_player_play),
                                contentDescription = tr("play", "播放"),
                                modifier = Modifier.size(18.dp),
                                colorFilter = ColorFilter.tint(playOnAccent),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = tr("play", "播放"),
                                color = playOnAccent,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .alpha(if (playEnabled) 1f else 0.45f)
                            .clickable(enabled = playEnabled, onClick = onShuffle)
                            .background(shuffleBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_player_shuffle),
                            contentDescription = tr("shuffle", "随机播放"),
                            modifier = Modifier.size(20.dp),
                            colorFilter = ColorFilter.tint(titleColor),
                        )
                    }
                }
            }
        }
    }
}

internal class MixedLibraryView(val scope: TrackScope, val remote: Set<String>, val device: Set<String>,
    val summary: String, val change: (TrackScope) -> Unit, val refresh: () -> Unit,
    val tools: @Composable () -> Unit)

@Composable
internal fun PlaylistLocateButton(model: AuraViewModel, target: MutableState<String?>) {
    val locating = target.value != null
    val focus = LocalFocusManager.current
    val label = if (locating) "取消定位" else tr("queue_locate", "定位当前歌曲")
    val ink = MiuixTheme.colorScheme.primary
    Box(Modifier.size(44.dp).clip(CircleShape).background(ink.copy(alpha = .10f))
        .clickable(onClickLabel = label) {
            focus.clearFocus()
            target.value = if (locating) null else model.current?.key
            if (!locating && target.value == null)
                android.widget.Toast.makeText(model.app, "当前没有正在播放的歌曲", android.widget.Toast.LENGTH_SHORT).show()
        }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        if (locating) Text("取消", fontSize = 12.sp, color = ink, maxLines = 1)
        else Canvas(Modifier.size(22.dp)) {
            val width = 1.8.dp.toPx()
            val r = size.minDimension * .34f
            drawCircle(ink, r, style = Stroke(width))
            drawCircle(ink, r * .38f)
            for (v in listOf(Offset(1f,0f),Offset(-1f,0f),Offset(0f,1f),Offset(0f,-1f))) {
                drawLine(ink, center + v * r, center + v * (r * 1.36f), width)
            }
        }
    }
}

@Composable
internal fun CollectionPage(
    extraActions: (@Composable () -> Unit)? = null,
    mixed: MixedLibraryView? = null,
    model: AuraViewModel,
    padding: PaddingValues,
    collection: MusicCollection,
    cloud: CloudPlaylistContent?,
    searchQuery: String = "",
    searchExpanded: Boolean = false,
    immersiveTopPadding: Dp = 0.dp,
    bannerTheme: HomeBannerTheme? = null,
    addToPlaylist: Boolean = false,
    onDismissAddToPlaylist: () -> Unit = {},
    sortOrder: SongSort = SongSort.DEFAULT,
    selectionMode: Boolean = false,
    selectedKeys: Set<String> = emptySet(),
    onEnterSelection: (Song) -> Unit = {},
    onToggleSelect: (Song) -> Unit = {},
    onResetSortToDefault: () -> Unit = {},
    standalone: Boolean = true,
    recommendationDestination: CollectionDestination? = null,
    clearSearchForLocate: (() -> Unit)? = null,
    playingTarget: MutableState<String?>? = null,
) {
    val revision = model.history.revision
    val isHistory = btm.m.auraplayer.data.isPlayHistory(collection.key)
    var deletingHistory by remember(collection.key) { mutableStateOf(emptyList<Song>()) }
    if (isHistory) AuraConfirmationDialog(
        show = deletingHistory.isNotEmpty(),
        title = if (deletingHistory.size == 1) "删除这条播放记录？" else "删除这 ${deletingHistory.size} 条播放记录？",
        summary = btm.m.auraplayer.data.HISTORY_DELETE_NOTICE,
        confirmLabel = "删除记录", destructive = true,
        onDismissRequest = { deletingHistory = emptyList() },
    ) {
        model.removePlayHistory(deletingHistory)
        deletingHistory = emptyList()
    }
    val localPlaylist = remember(collection.key, revision) { model.history.playlists().find { "playlist:${it.id}" == collection.key } }
    val workshopState by model.app.workshop.state.collectAsState()
    val visibleByKey = remember(model.songs) { model.songs.associateBy { it.key } }
    val accountList = cloud?.let { model.playlistRef(it) }
    val rawTracks = remember(accountList, accountList?.let { model.isLikes(it) }, collection.key, localPlaylist, revision, model.songs, cloud?.songs, cloud?.trackScope, collection.songs, visibleByKey, workshopState.installed, model.interests.marks) {
        if (collection.key == "favorites") model.deviceFavorites()
        else if (localPlaylist != null) {
            model.localPlaylistTracks(localPlaylist)
        } else {
            (cloud?.let(model::visiblePlaylist) ?: collection.songs.filter { it.cloud || it.workshopPluginId != null || it.key in visibleByKey }).distinctBy { it.key }
        }
    }
    val tracks = remember(rawTracks, sortOrder) { sortOrder.applyToPlaylist(rawTracks) }
    val filtering = searchQuery.isNotBlank()
    val searchActive = filtering || searchExpanded
    LaunchedEffect(cloud, cloud?.trackScope, searchActive, cloud?.songs?.size, cloud?.loading, cloud?.hasMore, cloud?.failed, model.account != null) {
        if (cloud != null && cloud.trackScope != TrackScope.DEVICE && shouldAutoLoadRemainingPlaylistTracks(
                searchActive = searchActive && cloud.platformPage !is PlatformPage.Feed && (cloud.platformPage !is PlatformPage.Discover || filtering),
                hasMore = cloud.hasMore,
                loading = cloud.loading,
                failed = cloud.failed,
                accountRequiredMissing = cloud.source == "playlist" && cloud.playlist.provider != PROVIDER_QQ && model.account == null,
            )
        ) {
            model.loadMoreCloudSongsFor(cloud)
        }
    }
    val filteredTracks = remember(tracks, searchQuery) { filterPlaylistSongs(tracks, searchQuery) }
    val isLocalUserPlaylist = localPlaylist != null
    val isOwnedCloudPlaylist = accountList != null && cloud?.trackScope == TrackScope.ALL &&
        model.playlistTargets().any { it.ref == accountList }
    val canReorder = !filtering && sortOrder == SongSort.DEFAULT && (isLocalUserPlaylist || isOwnedCloudPlaylist)

    val coverUri = remember(collection.artwork, rawTracks, accountList, cloud?.trackScope , mixed != null) {
        if (accountList != null || mixed != null)
            pickerCover(if (rawTracks.isEmpty() && cloud?.loading != true) "" else collection.artwork,rawTracks)
        else collection.artwork.ifBlank { pickerCover("",rawTracks) }
    }
    val resolvedTheme = bannerTheme ?: rememberHomeBannerTheme(coverUri)
    val listeningRank = cloud?.source == "rank"
    val rankByKey = remember(tracks, listeningRank) {
        if (listeningRank) tracks.mapIndexed { index, song -> song.key to (index + 1) }.toMap() else emptyMap()
    }
    val layout = LocalAuraLayout.current
    val pageMargin = layout.pageMargin
    val columns = layout.listColumns
    val listState = rememberLazyListState()
    val locateTarget = playingTarget ?: remember(collection.key, cloud) { mutableStateOf<String?>(null) }
    var locateKey by locateTarget
    LaunchedEffect(searchQuery) { if (locateKey == null) listState.scrollToItem(0) }
    val activeTopPadding = if (immersiveTopPadding > 0.dp) immersiveTopPadding else padding.calculateTopPadding()
    val countText = if (filtering) "${filteredTracks.size} / ${cloud?.total ?: tracks.size} ${tr("song_count", "首歌曲")}"
        else "${cloud?.total ?: tracks.size} ${tr("song_count", "首歌曲")}"
    val durationText = if(cloud?.hasMore==true && !filtering) "已加载 ${tracks.size} 首"
        else formatAlbumTotalDuration(if (filtering) filteredTracks else tracks)
    val boundary = cloud?.continuationAt ?: -1
    val continuation = if (boundary >= 0 && !filtering) "原选曲 $boundary 首，后续为波点猜你想听" else null
    val cloudKeys = mixed?.remote ?: remember(accountList, cloud?.songs) {
        if (accountList == null || cloud == null) null else cloud.songs.mapTo(hashSetOf()) { it.key }
    }
    val localKeys = mixed?.device ?: remember(accountList, revision, model.songs, rawTracks) {
        accountList?.let { ref -> model.localRows(ref).mapTo(hashSetOf()) { it.key } }.orEmpty()
    }
    val library = cloud != null && (cloud.source == "playlist" || cloud.platformPage is PlatformPage.Library)
    val metaText = mixed?.summary ?: if (library && cloud != null) {
        val size = cloud.playlistSize()
        val added = (rawTracks.size - cloud.songs.size).coerceAtLeast(0)
        listOfNotNull(if (filtering) "匹配 ${filteredTracks.size} 首" else null,
            if (accountList == null) size.label(added) else scopeSummary(cloud.trackScope,
                size.cardCount(cloud.playlist.count), cloud.songs.size, rawTracks.size), durationText.takeIf { size.complete && !filtering && rawTracks.isNotEmpty() }).joinToString(" · ")
    } else if (cloud?.platformPage is PlatformPage.Feed && !filtering && cloud.hasMore)
        listOfNotNull(durationText, continuation).joinToString(" · ")
    else listOfNotNull(countText, durationText, continuation).joinToString(" · ")

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var orderedTracks by remember(collection.key) { mutableStateOf(filteredTracks) }
    var draggingKey by remember(collection.key) { mutableStateOf<String?>(null) }
    var dragSource by remember(collection.key) { mutableStateOf<String?>(null) }
    var draggingOffsetY by remember(collection.key) { mutableFloatStateOf(0f) }
    var settlingKey by remember(collection.key) { mutableStateOf<String?>(null) }
    val settlingOffset = remember(collection.key) { Animatable(0f) }

    LaunchedEffect(filteredTracks) {
        if (draggingKey == null && settlingKey != null && orderedTracks != filteredTracks) {
            settlingKey = null
            orderedTracks = filteredTracks
        }
    }
    LaunchedEffect(selectionMode, canReorder) {
        if (!selectionMode || !canReorder) {
            draggingKey = null
            dragSource = null
            draggingOffsetY = 0f
            settlingKey = null
            settlingOffset.snapTo(0f)
        }
    }

    val currentTracks by rememberUpdatedState(orderedTracks)
    val currentFilteredTracks by rememberUpdatedState(filteredTracks)
    val currentLocalPlaylist by rememberUpdatedState(localPlaylist)
    val currentCloud by rememberUpdatedState(cloud)
    val currentSortOrder by rememberUpdatedState(sortOrder)

    var containerWindowPos by remember { mutableStateOf(Offset.Zero) }
    var activeSlotWindowPos by remember { mutableStateOf(Offset.Zero) }
    var activeSlotWidthPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(draggingKey) {
        val key = draggingKey ?: return@LaunchedEffect
        val topEdgePx = with(density) { 120.dp.toPx() }
        val bottomEdgePx = with(density) { 120.dp.toPx() }
        val maxStepPx = with(density) { 14.dp.toPx() }
        while (draggingKey == key) {
            val viewportHeight = listState.layoutInfo.viewportSize.height.toFloat()
            if (viewportHeight > 0f && activeSlotWidthPx > 0) {
                val relTop = activeSlotWindowPos.y - containerWindowPos.y + draggingOffsetY
                val relBottom = relTop + with(density) { 64.dp.toPx() }
                val scrollDelta = when {
                    relTop < topEdgePx -> -((topEdgePx - relTop) / topEdgePx).coerceIn(0f, 1f) * maxStepPx
                    relBottom > viewportHeight - bottomEdgePx -> ((relBottom - (viewportHeight - bottomEdgePx)) / bottomEdgePx).coerceIn(0f, 1f) * maxStepPx
                    else -> 0f
                }
                if (abs(scrollDelta) > 0.5f) {
                    val consumed = listState.scrollBy(scrollDelta)
                    if (abs(consumed) > 0.5f) {
                        draggingOffsetY += consumed
                    }
                }
            }
            delay(16)
        }
    }

    var dragBaseline by remember(collection.key) { mutableStateOf<List<Song>?>(null) }
    fun startDrag(key: String) {
        if (!canReorder || !selectionMode) return
        settlingKey = null
        dragBaseline = currentFilteredTracks
        orderedTracks = currentFilteredTracks
        scope.launch { settlingOffset.snapTo(0f) }
        draggingKey = key
        draggingOffsetY = 0f
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun updateDrag(key: String, deltaY: Float) {
        if (draggingKey != key) return
        draggingOffsetY += deltaY
        val activeTracks = currentTracks
        val currentIndex = activeTracks.indexOfFirst { it.key == key }
        if (currentIndex < 0) return

        val visibleItems = listState.layoutInfo.visibleItemsInfo
        val draggedInfo = visibleItems.firstOrNull { it.key == key } ?: return
        val draggedCenterY = draggedInfo.offset + draggingOffsetY + draggedInfo.size / 2f

        if (draggingOffsetY > 0f && currentIndex < activeTracks.lastIndex) {
            val nextSong = activeTracks[currentIndex + 1]
            val nextInfo = visibleItems.firstOrNull { it.key == nextSong.key }
            if (nextInfo != null && nextInfo.index == draggedInfo.index + 1 &&
                draggedCenterY > nextInfo.offset + nextInfo.size / 2f
            ) {
                orderedTracks = activeTracks.toMutableList().apply {
                    add(currentIndex + 1, removeAt(currentIndex))
                }
                draggingOffsetY -= nextInfo.size
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                return
            }
        }

        if (draggingOffsetY < 0f && currentIndex > 0) {
            val prevSong = activeTracks[currentIndex - 1]
            val prevInfo = visibleItems.firstOrNull { it.key == prevSong.key }
            if (prevInfo != null && prevInfo.index == draggedInfo.index - 1 &&
                draggedCenterY < prevInfo.offset + prevInfo.size / 2f
            ) {
                orderedTracks = activeTracks.toMutableList().apply {
                    add(currentIndex - 1, removeAt(currentIndex))
                }
                draggingOffsetY += prevInfo.size
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    fun finishDrag(key: String, cancelled: Boolean = false) {
        if (draggingKey != key) return
        val settledFrom = draggingOffsetY
        val finalOrder = currentTracks
        draggingKey = null
        draggingOffsetY = 0f
        val original = dragBaseline
        dragBaseline = null
        if (cancelled || original != currentFilteredTracks || currentSortOrder != SongSort.DEFAULT) {
            orderedTracks = currentFilteredTracks
            return
        }
        if (finalOrder != currentFilteredTracks) {
            val local = currentLocalPlaylist
            val activeCloud = currentCloud
            if (local != null) {
                model.reorderLocalPlaylist(local.id, finalOrder.map { it.key })
            } else if (activeCloud != null && isOwnedCloudPlaylist) {
                model.orderOnDevice(activeCloud, finalOrder)
            }
        }
        if (abs(settledFrom) > 0.5f) {
            settlingKey = key
            scope.launch {
                settlingOffset.snapTo(settledFrom)
                settlingOffset.animateTo(0f, spring(dampingRatio = 0.86f, stiffness = 420f))
                if (settlingKey == key) settlingKey = null
            }
        }
    }

    val surfaceBg = MiuixTheme.colorScheme.surface
    val cardContainerColor = MiuixTheme.colorScheme.surfaceContainerHigh
    val dark = surfaceBg.luminance() < 0.5f
    val bottomExtra = if (selectionMode) 76.dp else 0.dp
    val isDraggingOrSettling = canReorder && (draggingKey != null || settlingKey != null)
    val displayTracks = if (isDraggingOrSettling) orderedTracks else filteredTracks
    val uploadProgress = model.neteaseCloudUploadProgress.takeIf { cloud?.source == NETEASE_CLOUD_DRIVE_SOURCE }
    val rowColumns = if (listeningRank || (canReorder && selectionMode)) 1 else columns
    val leadingItems = 1 + listOf(extraActions != null, isHistory && displayTracks.isNotEmpty() && !selectionMode,
        mixed != null, cloud != null && accountList != null, uploadProgress != null).count { it }
    fun locateNotice(message: String) = android.widget.Toast.makeText(model.app, message, android.widget.Toast.LENGTH_SHORT).show()
    LaunchedEffect(locateKey, searchQuery, displayTracks, cloud?.loading, cloud?.hasMore, cloud?.failed,
        cloud?.offset, leadingItems, rowColumns, model.current?.key, selectionMode) {
        val key = locateKey ?: return@LaunchedEffect
        if (selectionMode || model.current?.key != key) {
            locateKey = null
            return@LaunchedEffect
        }
        val row = playlistPlayingRow(displayTracks, key, rowColumns, leadingItems)
        if (row != null) {
            withFrameNanos { }
            val viewport = listState.layoutInfo
            val space = (viewport.viewportEndOffset - viewport.afterContentPadding).coerceAtLeast(0)
            try { listState.scrollToItem(row, -space / 3) }
            finally { if (locateKey == key) locateKey = null }
        } else if (filtering && clearSearchForLocate != null) {
            clearSearchForLocate()
        } else if (cloud?.loading == true) {
            // The next state change resumes this request, including the final page.
        } else if (cloud != null && cloud.hasMore && !cloud.failed && cloud.trackScope != TrackScope.DEVICE &&
            cloud.platformPage !is PlatformPage.Feed && cloud.platformPage !is PlatformPage.Discover && model.cloudEnabled) {
            model.loadMoreCloudSongsFor(cloud)
            if (!cloud.loading && cloud.job?.isActive != true && cloud.songs.none { it.key == key }) {
                locateKey = null
                locateNotice("暂时无法继续加载歌单")
            }
        } else {
            locateKey = null
            locateNotice(when {
                cloud?.failed == true -> "歌单加载失败，请重试"
                cloud?.hasMore == true -> "已加载的歌曲中没有当前歌曲"
                else -> "当前歌曲不在此列表中"
            })
        }
    }
    var batchOpen by remember(collection.key) { mutableStateOf(false) }
    var batchMounted by remember(collection.key) { mutableStateOf(false) }
    if (batchMounted) BatchDownloadQualitySheet(model, displayTracks, batchOpen,
        dismiss = { batchOpen = false }, onDismissFinished = { if (!batchOpen) batchMounted = false },
        scopeLabel = "当前歌单")
    val pullToRefreshState = rememberPullToRefreshState()
    var isRefreshing by remember(collection.key) { mutableStateOf(false) }
    // Window-space anchors for the pull-to-refresh stretch effect. Written during layout and
    // read inside PlaylistHeroStretchBackdrop / the hero's graphicsLayer only, so pulling never
    // recomposes this page.
    val pageTopWindow = remember { mutableFloatStateOf(0f) }
    val heroTopWindow = remember { mutableFloatStateOf(0f) }
    val heroHeightPx = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isRefreshing) {
        if (!isRefreshing) return@LaunchedEffect
        val start = System.currentTimeMillis()
        try {
            when {
                mixed != null -> mixed.refresh()
                recommendationDestination != null -> {
                    if (model.refreshRecommendationPage(recommendationDestination)) listState.scrollToItem(0)
                }
                cloud != null -> {
                    model.refreshCloudSongs()
                    snapshotFlow { model.cloudCollection?.loading == true }.first { !it }
                }
                collection.key == "cloud:daily" -> {
                    model.refreshCloudDailyCollectionNow()
                }
                else -> {
                    model.refreshLibrary()
                    snapshotFlow { model.scanning }.first { !it }
                }
            }
        } finally {
            isRefreshing = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { pageTopWindow.floatValue = it.positionInWindow().y },
    ) {
    PlaylistHeroStretchBackdrop(
        coverUri = coverUri,
        bannerTheme = resolvedTheme,
        pageTopWindow = pageTopWindow,
        heroTopWindow = heroTopWindow,
        heroHeightPx = heroHeightPx,
    )
    PullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = { if (draggingKey == null) isRefreshing = true },
        modifier = Modifier.fillMaxSize(),
        pullToRefreshState = pullToRefreshState,
        contentPadding = PaddingValues(top = activeTopPadding, bottom = padding.calculateBottomPadding()),
        topAppBarScrollBehavior = LocalPageScroll.current,
        color = MiuixTheme.colorScheme.primary,
        refreshTexts = listOf(
            tr("pull_to_refresh", "下拉刷新"),
            tr("release_to_refresh", "松开刷新"),
            tr("refreshing", "正在刷新…"),
            tr("refresh_completed", "刷新完成"),
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned {
                    if (selectionMode && canReorder) containerWindowPos = it.positionInWindow()
                },
        ) {
        LazyColumn(
            pageContentModifier().let { if (searchActive) it.imePadding() else it },
            state = listState,
            contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + bottomExtra),
            userScrollEnabled = draggingKey == null,
        ) {
            item("playlist_hero") {
                Box(
                    Modifier.onGloballyPositioned { coords ->
                        heroTopWindow.floatValue = coords.positionInWindow().y
                        heroHeightPx.floatValue = coords.size.height.toFloat()
                    },
                ) {
                PlaylistHeroHeader(
                    title = collection.title,
                    coverUri = coverUri,
                    metaText = metaText,
                    bannerTheme = resolvedTheme,
                    immersiveTopPadding = activeTopPadding,
                    pageMargin = pageMargin,
                    playEnabled = displayTracks.isNotEmpty(),
                    pageTopWindow = pageTopWindow,
                    heroTopWindow = heroTopWindow,
                    onPlay = { model.playCollection(displayTracks, content = if (filtering) null else cloud) },
                    onShuffle = { model.playCollection(displayTracks, content = if (filtering) null else cloud, shuffle = true) },
                )
                if (standalone) Row(Modifier.align(Alignment.TopEnd).padding(top = activeTopPadding + 6.dp, end = pageMargin),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlaylistLocateButton(model, locateTarget)
                    MochiToolbarMenu(actions = buildList {
                        add(ToolbarMenuItem("批量管理", MiuixIcons.Symbol.SelectAll.toImageVector()) {
                            model.openBatchManagement(collection.copy(songs = displayTracks))
                        })
                        if (displayTracks.any { it.cloud }) add(ToolbarMenuItem("批量下载", MiuixIcons.Symbol.Download.toImageVector()) {
                            batchMounted = true
                            batchOpen = true
                        })
                    })
                }
                }
            }
            if (extraActions != null) item("collection_tools") { extraActions() }
            if (isHistory && displayTracks.isNotEmpty() && !selectionMode) item("remove_visible_history") {
                Box(Modifier.padding(horizontal = pageMargin)) {
                    Preference(if (filtering) "删除筛选出的播放记录" else "清空本页播放记录",
                        "共 ${displayTracks.size} 条 · 单条记录可点歌曲右侧的更多菜单删除") {
                        deletingHistory = displayTracks.toList()
                    }
                }
            }
            if (mixed != null) item("mixed_scope") {
                PlaylistScope(mixed.scope, theme = resolvedTheme, change = mixed.change)
                mixed.tools()
            }
            if (cloud != null && accountList != null) item("cloud_scope") {
                PlaylistScope(cloud.trackScope, !selectionMode && !isDraggingOrSettling, resolvedTheme) {
                    cloud.trackScope = it
                    scope.launch { listState.scrollToItem(0) }
                }
                val excluded = model.mutedLikes(accountList)
                if (cloud.trackScope == TrackScope.CLOUD && excluded.isNotEmpty()) {
                    val restore = cloud.songs.filter { it.key in excluded }
                    if (restore.isNotEmpty()) Preference("恢复已移除的歌曲 · ${restore.size} 首", "恢复当前已加载歌曲到合并视图，不修改云端") {
                        model.restoreOverlay(accountList, restore)
                    }
                }
                if (cloud.trackScope == TrackScope.ALL && model.history.localOrder(accountList).isNotEmpty()) {
                    Preference("恢复默认顺序", "仅清除本机排序") { model.history.setLocalOrder(accountList, emptyList()) }
                }
            }
            if (uploadProgress != null) item("cloud_upload_progress") {
                Text(
                    tr("netease_cloud_upload_progress", "正在上传第 %1\$d 首，共 %2\$d 首")
                        .format(uploadProgress.first, uploadProgress.second),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = pageMargin, vertical = 12.dp),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (displayTracks.isEmpty() && uploadProgress == null && (cloud == null || cloud.trackScope == TrackScope.DEVICE || !cloud.loading && !cloud.failed && !cloud.hasMore)) item {
                Box(Modifier.padding(horizontal = pageMargin)) { EmptyState(tr("no_songs", "没有找到歌曲")) }
            }
            if (listeningRank) {
                itemsIndexed(displayTracks, key = { _, song -> "rank-${song.key}" }) { index, song ->
                    val rank = rankByKey[song.key] ?: (index + 1)
                    Box(Modifier.padding(horizontal = pageMargin)) {
                        RankSongRow(
                            rank = rank,
                            song = song,
                            model = model,
                            selectionMode = selectionMode,
                            selected = song.key in selectedKeys,
                            onClick = {
                                if (selectionMode) onToggleSelect(song)
                                else model.playCollection(displayTracks, index, if (filtering) null else cloud)
                            },
                            onLongPress = { if (standalone) model.openBatchManagement(collection.copy(songs = displayTracks), song) else onEnterSelection(song) },
                        )
                    }
                }
            } else if (canReorder && (selectionMode || columns == 1)) {
                itemsIndexed(displayTracks, key = { _, song -> song.key }) { index, song ->
                    val isDragging = draggingKey == song.key
                    val isSettling = settlingKey == song.key
                    val isFloating = isDragging || isSettling
                    val placementModifier = if (isDragging) {
                        Modifier
                    } else {
                        Modifier.animateItem(
                            fadeInSpec = tween(220),
                            fadeOutSpec = tween(200),
                            placementSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        )
                    }
                    var rowCoords by remember(song.key) { mutableStateOf<LayoutCoordinates?>(null) }
                    var handleCoords by remember(song.key) { mutableStateOf<LayoutCoordinates?>(null) }
                    var lastRowWindowY by remember(song.key) { mutableFloatStateOf(0f) }
                    var lastHandleWindowY by remember(song.key) { mutableFloatStateOf(0f) }
                    val dragEnabled = selectionMode && canReorder
                    val slotPositionedModifier = if (dragEnabled) {
                        Modifier.onGloballyPositioned {
                            rowCoords = it
                            if (isDragging) {
                                val pos = it.positionInWindow()
                                if (pos != activeSlotWindowPos) activeSlotWindowPos = pos
                                if (it.size.width != activeSlotWidthPx) activeSlotWidthPx = it.size.width
                            }
                        }
                    } else {
                        Modifier
                    }
                    val rowDragModifier = if (dragEnabled) {
                        Modifier.pointerInput(song.key, selectionMode, canReorder) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { startOffset ->
                                    if (draggingKey != null) return@detectDragGesturesAfterLongPress
                                    val coords = rowCoords
                                    if (coords != null && coords.isAttached) {
                                        activeSlotWindowPos = coords.positionInWindow()
                                        activeSlotWidthPx = coords.size.width
                                        lastRowWindowY = coords.localToWindow(startOffset).y
                                    } else {
                                        lastRowWindowY = startOffset.y
                                    }
                                    dragSource = "row"
                                    startDrag(song.key)
                                },
                                onDrag = { change, dragAmount ->
                                    if (dragSource != "row") return@detectDragGesturesAfterLongPress
                                    change.consume()
                                    val coords = rowCoords
                                    val deltaY = if (coords != null && coords.isAttached) {
                                        val windowY = coords.localToWindow(change.position).y
                                        val d = windowY - lastRowWindowY
                                        lastRowWindowY = windowY
                                        d
                                    } else {
                                        dragAmount.y
                                    }
                                    updateDrag(song.key, deltaY)
                                },
                                onDragEnd = {
                                    if (dragSource == "row") {
                                        dragSource = null
                                        finishDrag(song.key)
                                    }
                                },
                                onDragCancel = {
                                    if (dragSource == "row") {
                                        dragSource = null
                                        finishDrag(song.key, cancelled = true)
                                    }
                                },
                            )
                        }
                    } else {
                        Modifier
                    }
                    val handleDragModifier = if (dragEnabled) {
                        Modifier
                            .onGloballyPositioned { handleCoords = it }
                            .pointerInput(song.key, selectionMode, canReorder) {
                                detectDragGestures(
                                    onDragStart = { startOffset ->
                                        if (draggingKey != null) return@detectDragGestures
                                        val slotCoords = rowCoords
                                        if (slotCoords != null && slotCoords.isAttached) {
                                            activeSlotWindowPos = slotCoords.positionInWindow()
                                            activeSlotWidthPx = slotCoords.size.width
                                        }
                                        val coords = handleCoords
                                        lastHandleWindowY = if (coords != null && coords.isAttached) {
                                            coords.localToWindow(startOffset).y
                                        } else {
                                            startOffset.y
                                        }
                                        dragSource = "handle"
                                        startDrag(song.key)
                                    },
                                    onDrag = { change, dragAmount ->
                                        if (dragSource != "handle") return@detectDragGestures
                                        change.consume()
                                        val coords = handleCoords
                                        val deltaY = if (coords != null && coords.isAttached) {
                                            val windowY = coords.localToWindow(change.position).y
                                            val d = windowY - lastHandleWindowY
                                            lastHandleWindowY = windowY
                                            d
                                        } else {
                                            dragAmount.y
                                        }
                                        updateDrag(song.key, deltaY)
                                    },
                                    onDragEnd = {
                                        if (dragSource == "handle") {
                                            dragSource = null
                                            finishDrag(song.key)
                                        }
                                    },
                                    onDragCancel = {
                                        if (dragSource == "handle") {
                                            dragSource = null
                                            finishDrag(song.key, cancelled = true)
                                        }
                                    },
                                )
                            }
                    } else {
                        Modifier
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = pageMargin)
                            .then(placementModifier)
                            .graphicsLayer { alpha = if (isFloating) 0f else 1f }
                            .then(slotPositionedModifier),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(rowDragModifier),
                        ) {
                        SongRow(
                            song = song,
                            model = model,
                            onClick = {
                                if (selectionMode) onToggleSelect(song)
                                else model.playCollection(displayTracks, index, if (filtering) null else cloud)
                            },
                            onLongAction = localPlaylist?.let { playlist ->
                                {
                                    model.removeSongsFromLocalPlaylist(playlist.id, setOf(song.key))
                                }
                            },
                            selectionMode = selectionMode,
                            selected = song.key in selectedKeys,
                            showDragHandle = true,
                            onLongPress = { if (standalone) model.openBatchManagement(collection.copy(songs = displayTracks), song) else onEnterSelection(song) },
                            dragHandleModifier = handleDragModifier,
                            originLabel = playlistOrigin(song,cloudKeys,localKeys),
                        )
                        }
                    }
                }
            } else {
                songRows(
                    tracks = displayTracks,
                    cloudKeys = cloudKeys, localKeys = localKeys,
                    model = model,
                    columns = columns,
                    horizontalPadding = pageMargin,
                    historyEntry = isHistory,
                    onRemove = if (isHistory) { song -> deletingHistory = listOf(song) } else localPlaylist?.let { playlist ->
                        { song ->
                            model.removeSongsFromLocalPlaylist(playlist.id, setOf(song.key))
                        }
                    },
                    onPlay = { model.playCollection(displayTracks, it, if (filtering) null else cloud) },
                    selectionMode = selectionMode,
                    selectedKeys = selectedKeys,
                    onToggleSelect = onToggleSelect,
                    onLongPress = { if (standalone) model.openBatchManagement(collection.copy(songs = displayTracks), it) else onEnterSelection(it) },
                )
            }
            if (cloud != null && cloud.platformPage is PlatformPage.Feed && !filtering && !cloud.hasMore && !cloud.loading) {
                item("radio_retry") {
                    Box(Modifier.padding(horizontal = pageMargin)) {
                        Preference("暂时没有新歌，点击重新获取") {
                            cloud.hasMore = true
                            model.loadMoreCloudSongsFor(cloud)
                        }
                    }
                }
            }
            if (cloud != null && cloud.trackScope != TrackScope.DEVICE && (!filtering || cloud.platformPage !is PlatformPage.Feed) && (cloud.hasMore || cloud.loading || cloud.failed)) item("cloud_song_paging") {
                val detail = if (searchActive && cloud.total > 0) "(${cloud.songs.size}/${cloud.total})" else ""
                Box(Modifier.padding(horizontal = pageMargin)) {
                    CloudPagingFooter(cloud.loading, cloud.failed, detail) { model.loadMoreCloudSongsFor(cloud) }
                }
            }
        }

        val activeKey = draggingKey ?: settlingKey
        val activeSong = activeKey?.let { key -> displayTracks.firstOrNull { it.key == key } }
        if (activeSong != null && activeSlotWidthPx > 0) {
            val isDragging = draggingKey == activeSong.key
            val dragScale by animateFloatAsState(
                targetValue = if (isDragging) 1.025f else 1f,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = 460f),
                label = "playlist_floating_scale",
            )
            val dragElevation by animateDpAsState(
                targetValue = if (isDragging) 12.dp else 0.dp,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
                label = "playlist_floating_elevation",
            )
            val slotWidthDp = with(density) { activeSlotWidthPx.toDp() }
            val rowCorner = when (LocalAppUiStyle.current) {
                AppUiStyle.ONE -> 16.dp
                AppUiStyle.MATERIAL -> 18.dp
                AppUiStyle.HYPER -> 12.dp
            }
            val rowShape = RoundedCornerShape(rowCorner)
            val floatingTint = cardContainerColor.copy(alpha = if (dark) 0.94f else 0.96f)
            Box(
                modifier = Modifier
                    .offset {
                        val activeOffsetY = if (draggingKey == activeSong.key) draggingOffsetY else settlingOffset.value
                        IntOffset(
                            (activeSlotWindowPos.x - containerWindowPos.x).roundToInt(),
                            (activeSlotWindowPos.y - containerWindowPos.y + activeOffsetY).roundToInt(),
                        )
                    }
                    .width(slotWidthDp)
                    .zIndex(10f)
                    .graphicsLayer {
                        scaleX = dragScale
                        scaleY = dragScale
                        shape = rowShape
                        clip = true
                        shadowElevation = dragElevation.toPx()
                    }
                    .clip(rowShape)
                    .background(floatingTint, rowShape)
                    .border(0.75.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.14f else 0.08f), rowShape),
            ) {
                SongRow(
                    song = activeSong,
                    model = model,
                    onClick = {},
                    selectionMode = true,
                    selected = activeSong.key in selectedKeys,
                    showDragHandle = true,
                    outerVerticalPadding = 0.dp,
                )
            }
        }
        }
    }
    }
    if (addToPlaylist && localPlaylist != null) PlaylistSongPicker(model, localPlaylist, onDismissAddToPlaylist)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RankSongRow(
    rank: Int,
    song: Song,
    model: AuraViewModel,
    selectionMode: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
) {
    val openActions = LocalSongActions.current
    val backdrop = LocalToolbarBackdrop.current
    val haptics = LocalHapticFeedback.current
    val rowBg by animateColorAsState(
        targetValue = if (selectionMode && selected) MiuixTheme.colorScheme.primaryContainer.copy(alpha = 0.38f) else Color.Transparent,
        animationSpec = tween(180),
        label = "rankRowBg",
    )
    val interactionModifier = if (onLongPress != null) {
        Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = {
                if (!selectionMode) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                }
            },
        )
    } else {
        Modifier.clickable(onClick = onClick)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(rowBg)
            .then(interactionModifier)
            .padding(vertical = 5.5.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = selectionMode,
            enter = expandHorizontally(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.Start) +
                fadeIn(tween(200)) +
                scaleIn(tween(240), initialScale = 0.78f),
            exit = shrinkHorizontally(tween(220, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Start) +
                fadeOut(tween(160)) +
                scaleOut(tween(220), targetScale = 0.78f),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AuraCheckbox(
                    checked = selected,
                    onCheckedChange = onClick,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(10.dp))
            }
        }
        Text(rank.toString(), Modifier.width(30.dp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontWeight = FontWeight.Bold)
        Artwork(song.artwork, Modifier.size(44.dp), cornerRadius = ListArtworkCornerRadius)
        Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
            Text(song.title.ifBlank { tr("unknown_title", "未命名歌曲") }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp,
                fontWeight = if (model.current?.key == song.key) FontWeight.Bold else FontWeight.Medium)
            Row(
                modifier = Modifier.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (song.shouldShowVipBadge(model.settings.value)) SongVipBadge(MiuixTheme.colorScheme.primary)
                Text(listOf(song.artist, song.album).filter(String::isNotBlank).distinct().joinToString(" · "), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text("${song.playCount} ${tr("play_count", "次")}", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        AnimatedVisibility(
            visible = !selectionMode,
            enter = expandHorizontally(tween(240, easing = FastOutSlowInEasing), expandFrom = Alignment.End) +
                fadeIn(tween(200)) +
                scaleIn(tween(240), initialScale = 0.8f),
            exit = shrinkHorizontally(tween(200, easing = FastOutSlowInEasing), shrinkTowards = Alignment.End) +
                fadeOut(tween(160)) +
                scaleOut(tween(200), targetScale = 0.8f),
        ) {
            IconButton(onClick = { openActions(SongActionRequest(song, backdrop)) }, modifier = Modifier.size(44.dp)) {
                Image(AuraMoreHorizontalIcon, tr("more", "更多"), Modifier.size(22.dp), colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.primary))
            }
        }
    }
}

@Composable
fun LocalPlaylistsPage(model: AuraViewModel, padding: PaddingValues) {
    val revision = model.history.revision
    val pins = remember(revision) { model.history.pins() }
    val playlists = remember(revision) { model.history.playlists() }
    val ordered = remember(playlists, pins) { playlists.sortedByDescending { "local:${it.id}" in pins } }
    val workshopState by model.app.workshop.state.collectAsState()
    var creating by rememberSaveable { mutableStateOf(false) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var cloudCreate by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<LocalPlaylist?>(null) }
    var deletion by remember { mutableStateOf<LocalPlaylist?>(null) }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var provider by rememberSaveable { mutableStateOf<String?>(null) }
    val active = if (model.cloudEnabled) nativeSources.filter { it in model.settings.value.activePlatforms } else emptyList()
    val scope = if (active.isEmpty()) 1 else filter
    val selected = provider?.takeIf { it in active && scope == 2 }
    val allTargets = if (scope == 1) emptyList() else model.playlistTargets(includeHidden = true)
    val (hidden, targets) = allTargets.partition { model.history.playlistHidden(it.ref) }
    var restoring by remember { mutableStateOf(false) }
    val remote = remember(targets, active, selected, pins) { playlistShelf(targets, active, selected, pins) }
    Column(pageContentModifier().padding(padding)) {
        if (active.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                // Inline tabs are part of the layer recorded for the toolbar, not a separate overlay.
                CompositionLocalProvider(LocalToolbarBackdrop provides null) {
                    SoftGlassHeaderTabs(listOf("全部", "仅本机", "仅云端"), scope) { filter = it }
                }
            }
            if (scope == 2) {
                val choices = listOf<String?>(null) + active
                GlassIconDropdownMenu(DropdownEntry(choices.map { id ->
                    DropdownItem(id?.let { sourceLabel(it) } ?: "全部平台", onClick = { provider = id })
                }), LocalToolbarBackdrop.current, trigger = { toggle, enabled ->
                    Text((selected?.let { sourceLabel(it) } ?: "全部平台") + "  ▾", Modifier.clickable(enabled = enabled, onClick = toggle).padding(horizontal = 18.dp, vertical = 10.dp), fontWeight = FontWeight.SemiBold)
                })
            }
        }
        val state = rememberLazyListState()
        LaunchedEffect(scope, selected) { state.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (scope != 2) {
            items(ordered, key = { "local:" + it.id }) { playlist ->
                val pin = "local:${playlist.id}"
                val tracks = remember(playlist, model.songs, workshopState.installed) { model.localPlaylistTracks(playlist) }
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                    Row(Modifier.fillMaxWidth().clickable { model.openCollection(MusicCollection("playlist:${playlist.id}", playlist.name, "", tracks)) }
                        .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(tracks.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty(), Modifier.size(50.dp), cornerRadius = ListArtworkCornerRadius)
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text((if (pin in pins) "置顶 · " else "") + playlist.name, fontWeight = FontWeight.SemiBold)
                            Text("本机 · ${tracks.size} ${tr("song_count", "首歌曲")}", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        GlassIconDropdownMenu(DropdownEntry(listOf(
                            DropdownItem(if (pin in pins) "取消置顶" else "置顶", onClick = { model.history.flipPin(pin) }),
                            DropdownItem(tr("rename_playlist", "重命名歌单"), onClick = {
                                name = playlist.name
                                renameId = playlist.id
                            }),
                            DropdownItem(tr("add_songs", "添加歌曲"), onClick = { editing = playlist }),
                            DropdownItem(tr("delete", "删除"), onClick = { deletion = playlist }),
                        )), LocalToolbarBackdrop.current) { Text("···", fontSize = 24.sp) }
                    }
                }
            }
            item("create_playlist") {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                    Preference(tr("new_playlist", "新建歌单")) { creating = true; name = "" }
                    for (platform in model.cloudPlaylistCreatePlatforms()) {
                        Preference(cloudPlaylistCreateTitle(platform), cloudPlaylistCreateHint(platform)) {
                            cloudCreate = platform; name = ""
                        }
                    }
                }
            }
        }
        if (scope != 1) {
            val deleted = hidden.filter { it.ref.platform in active && (selected == null || selected == it.ref.platform) }
            if (deleted.isNotEmpty()) item("restoreSection") {
                SwitchPreference("本机已移除 · ${deleted.size}", "查看或恢复云端歌单", restoring) { restoring = it }
            }
            if (restoring) items(deleted, key = { "hidden:" + it.ref.storageKey }) { row ->
                Preference(row.name, sourceLabel(row.ref.platform) + " · 点按恢复") { model.history.hidePlaylist(row.ref, false) }
            }
            items(remote, key = { it.ref.storageKey }) { target ->
                val ref = target.ref
                val id = ref.platform
                val pin = cloudPinKey(id, ref.owner, ref.remote)
                val pinned = pin in pins
                val label = "云端 · " + sourceLabel(id)
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp) {
                    Row(Modifier.fillMaxWidth().clickable {
                        if (model.playlistRef(id, ref.remote) != ref) return@clickable
                        if (id in catalogSources) {
                            model.catalogAccount(id).profile?.lists?.firstOrNull { it.key == ref.remote }?.let {
                                model.openPlatformPlaylist(id, ref.owner, it, it.cover)
                            }
                        } else {
                            val rows = if (id == PROVIDER_QQ) model.qqPlaylists else model.cloudPlaylists
                            rows.firstOrNull { model.playlistRef(it) == ref }?.let { model.openCloudPlaylist(it) }
                        }
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(model.shelf(ref,target.count,target.artwork).art, Modifier.size(50.dp), cornerRadius = ListArtworkCornerRadius)
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text((if (pinned) "置顶 · " else "") + target.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(label + " · " + model.playlistSummary(ref, target.count), style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        CloudPlaylistMenu(model, ref, pin, pinned, target.name)
                    }
                }
            }
            if ("netease" in active && (selected == null || selected == "netease") && model.account != null &&
                (model.cloudPlaylistsHasMore || model.cloudPlaylistsFailed || model.cloudPlaylistsLoading)) {
                item("moreCloud") { Preference(if (model.cloudPlaylistsLoading) "正在加载网易云歌单…" else "加载更多网易云歌单", enabled = !model.cloudPlaylistsLoading) { model.loadMoreCloudPlaylists() } }
            }
            if (remote.isEmpty() && deleted.isEmpty() && scope == 2) {
                item("emptyCloud") { Text("暂无已读取的云端歌单，请在云端确认账号或刷新歌单。", Modifier.padding(18.dp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary) }
            }
        }
        }
    }
    val rename = renameId
    val duplicate = rename != null && playlists.any { it.id != rename && it.name.trim().equals(name.trim(), ignoreCase = true) }
    fun closeEditor() {
        creating = false
        renameId = null
    }
    val creatingCloud = cloudCreate
    AuraInputSheet(
        show = creating || rename != null || creatingCloud != null,
        title = when {
            rename != null -> tr("rename_playlist", "重命名歌单")
            creatingCloud != null -> cloudPlaylistCreateTitle(creatingCloud)
            else -> tr("new_playlist", "新建歌单")
        },
        summary = when {
            creatingCloud != null -> cloudPlaylistCreateHint(creatingCloud)
            duplicate -> tr("playlist_duplicate_name", "已有同名歌单，请换一个名称")
            else -> null
        },
        onDismissRequest = { closeEditor(); cloudCreate = null },
        onConfirm = {
            val latest = model.history.playlists()
            val cloudPlatform = creatingCloud
            when {
                rename != null -> latest.renamedLocalPlaylist(rename, name)?.let { model.history.savePlaylists(it) }
                cloudPlatform != null -> if (name.isNotBlank()) model.createCloudPlaylistForPlatform(cloudPlatform, name.trim())
                creating && name.isNotBlank() ->
                    model.history.savePlaylists(latest + LocalPlaylist(UUID.randomUUID().toString(), name.trim(), emptyList()))
            }
            closeEditor()
            cloudCreate = null
        },
        confirmEnabled = name.isNotBlank() && name.none { it.isISOControl() } &&
            (rename == null || playlists.any { it.id == rename && it.name != name.trim() }),
        confirmLabel = if (rename != null) tr("save", "保存") else tr("create", "创建"),
    ) {
        MochiFormField(name, { name = it }, label = tr("playlist_name", "歌单名称"), singleLine = true)
    }
    AuraConfirmationDialog(
        show = deletion != null,
        title = tr("delete_playlist", "删除歌单？"),
        summary = tr("delete_playlist_summary", "只会删除歌单，不会删除音乐文件"),
        confirmLabel = tr("delete", "删除"),
        destructive = true,
        onDismissRequest = { deletion = null },
    ) {
        model.history.savePlaylists(model.history.playlists().filterNot { it.id == deletion?.id })
        deletion = null
    }
    editing?.let { PlaylistSongPicker(model, it) { editing = null } }
}

@Composable
internal fun CloudPagingFooter(loading: Boolean, failed: Boolean, load: () -> Unit) =
    CloudPagingFooter(loading, failed, "", load)

@Composable
internal fun CloudPagingFooter(
    loading: Boolean,
    failed: Boolean,
    detail: String,
    load: () -> Unit,
) {
    if (!loading && !failed) LaunchedEffect(Unit) { load() }
    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
        val loadingText = if (detail.isBlank()) tr("loading", "正在加载…") else "${tr("loading", "正在加载…")} $detail"
        if (failed) {
            GlassDialogButton(load) { Text(tr("cloud_load_retry", "加载失败，点击重试")) }
        } else {
            Text(loadingText, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

@Composable
private fun PlaylistSongPicker(model: AuraViewModel, playlist: LocalPlaylist, dismiss: () -> Unit) {
    var selected by remember(playlist.id) { mutableStateOf(playlist.songKeys.toSet()) }
    var query by rememberSaveable(playlist.id) { mutableStateOf("") }
    val songs = model.songs
    val filtered = remember(songs, query) { filterPlaylistSongs(songs, query) }
    val save = {
        model.history.savePlaylists(model.history.playlists().map {
            if (it.id == playlist.id) {
                val retained = it.songKeys.filter { key -> key in selected }
                val added = selected - retained.toSet()
                it.copy(songKeys = retained + added)
            } else it
        })
        dismiss()
    }
    AuraMochiSheet(show = true, onDismissRequest = dismiss, initiallyExpanded = true) {
        AuraMochiSheetHeader(
            title = tr("add_songs", "添加歌曲"),
            onClose = dismiss,
            onConfirm = save,
            confirmLabel = tr("save", "保存"),
        )
        MochiTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = tr("playlist_picker_search_hint", "搜索歌曲、歌手或专辑"),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        )
        MochiText(
            tr("playlist_picker_selected_count", "已选 %d 首").format(selected.size),
            style = MochiTheme.textStyles.bodyMedium,
            color = MochiTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp).withSheetBottomInset(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (filtered.isEmpty()) {
                item {
                    MochiText(
                        tr("no_songs", "暂无歌曲"),
                        color = MochiTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            items(filtered, key = { it.key }) { song ->
                val checked = song.key in selected
                AuraSheetListCard(animateHeight = false) {
                    MochiSheetListRow(
                        title = song.title.ifBlank { tr("unknown_title", "未命名歌曲") },
                        subtitle = song.artist.takeIf(String::isNotBlank),
                        checked = checked,
                        leading = { Artwork(song.artwork, Modifier.size(36.dp), cornerRadius = ListArtworkCornerRadius) },
                        leadingSize = 36.dp,
                        onClick = { selected = if (checked) selected - song.key else selected + song.key },
                    )
                }
            }
        }
    }
}

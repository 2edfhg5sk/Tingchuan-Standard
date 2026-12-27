// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.HEARTBEAT_PLAYBACK_MODE
import btm.m.auraplayer.ROAMING_PLAYBACK_MODE
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.data.uniqueQueueIndices
import btm.m.auraplayer.playback.QueueUndo
import btm.m.auraplayer.ui.AuraActionSheet
import btm.m.auraplayer.ui.AuraConfirmationDialog
import btm.m.auraplayer.ui.PlaylistNameSheet
import btm.m.auraplayer.ui.tr
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.toImageVector

@Composable
internal fun QueueToolbar(
    model: AuraViewModel,
    visible: List<Song>,
    query: TextFieldState?,
    matches: Int,
    onQuery: (TextFieldState?) -> Unit,
    onLocate: () -> Unit,
    undo: QueueUndo?,
    onEdit: (QueueUndo?) -> Unit,
    enabled: Boolean,
    ink: Color,
    expressive: PlayerExpressiveColors?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var tools by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var snapshot by remember { mutableStateOf(emptyList<Song>(), referentialEqualityPolicy()) }
    var selected by remember { mutableStateOf(-1) }
    var candidates by remember { mutableStateOf(emptyList<Song>()) }
    val duplicates = remember(snapshot, selected) {
        snapshot.size - uniqueQueueIndices(snapshot.map(Song::key), selected).size
    }
    val dynamic = model.playbackMode == ROAMING_PLAYBACK_MODE || model.playbackMode == HEARTBEAT_PLAYBACK_MODE
    fun message(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun changed() = model.playbackHint(tr("queue_changed", "队列已变化，请重新操作"))
    fun closeSearch() { focus.clearFocus(); onQuery(null) }
    BackHandler(enabled = query != null) { closeSearch() }
    Row(modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        if (query == null) {
            Row(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).clickable(enabled = enabled) { onQuery(TextFieldState()) }
                .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(MiuixIcons.Symbol.Search.toImageVector(), tr("queue_search", "搜索队列"),
                    Modifier.size(19.dp), colorFilter = ColorFilter.tint(ink))
                Spacer(Modifier.width(6.dp))
                Text(tr("category_search_title", "搜索"), fontSize = 14.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (undo != null) {
                QueueAction(tr("queue_undo", "撤销"), ink, enabled, highlight = true) {
                    if (!model.undoQueueEdit(undo)) changed()
                    onEdit(null)
                }
            }
            if (!dynamic && model.canRefreshRecommendations && undo == null) {
                QueueAction(if (model.refreshingRecommendations) "加载中" else "换一批", ink,
                    enabled && !model.refreshingRecommendations, description = "刷新当前推荐队列") {
                    model.refreshRecommendations()
                }
            }
            QueueAction("${model.queueIndex + 1} / ${visible.size}", ink, enabled && model.queueIndex in visible.indices,
                description = tr("queue_locate", "定位当前歌曲"), highlight = true, onClick = onLocate)
            QueueAction(tr("queue_organize", "整理"), ink, enabled && visible.isNotEmpty()) {
                snapshot = visible
                selected = model.queueIndex
                candidates = model.queuePlaylistCandidates(snapshot)
                tools = true
            }
        } else {
            val request = remember { FocusRequester() }
            LaunchedEffect(Unit) { request.requestFocus() }
            val hint = tr("queue_hint", "歌名、歌手、专辑或 #序号")
            Row(Modifier.weight(1f).height(38.dp).background(ink.copy(alpha = .10f), CircleShape)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(state = query, inputTransformation = InputTransformation.maxLength(100),
                    modifier = Modifier.weight(1f).focusRequester(request).semantics { contentDescription = hint },
                    textStyle = TextStyle(color = ink, fontSize = 14.sp), lineLimits = TextFieldLineLimits.SingleLine,
                    cursorBrush = SolidColor(ink), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    onKeyboardAction = { focus.clearFocus() },
                    decorator = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.text.isEmpty()) Text(hint, color = ink.copy(alpha = .68f), fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            inner()
                        }
                    })
                Text("$matches", Modifier.padding(start = 6.dp), color = ink.copy(alpha = .8f), fontSize = 13.sp)
            }
            QueueAction(tr("cancel", "取消"), ink, true) { closeSearch() }
        }
    }
    AuraActionSheet(show = tools, onDismissRequest = { tools = false }, initiallyExpanded = false,
        title = tr("queue_tools", "整理播放队列"), contentPadding = PaddingValues(vertical = 14.dp),
        spaceShortContent = false, containerColor = expressive?.surfaceContainerLow ?: Color.Unspecified) {
        SheetActionCard(expressive) {
            SheetActionRow(MiuixIcons.Symbol.Add.toImageVector(), tr("queue_save", "存为本地歌单"),
                summary = tr("queue_save_preview", "可保存 %d 首 · 同一曲目只保留一次").format(candidates.size),
                enabled = candidates.isNotEmpty(), expressive = expressive) {
                name = ""
                tools = false
                naming = true
            }
            SheetActionRow(MiuixIcons.Symbol.Delete.toImageVector(), tr("queue_dedupe", "移除重复歌曲"),
                summary = when {
                    dynamic -> tr("queue_dynamic", "漫游和心动模式保留原顺序")
                    duplicates == 0 -> tr("queue_unique", "没有重复歌曲")
                    else -> tr("queue_duplicate_count", "发现 %d 首重复 · 保留当前播放").format(duplicates)
                }, enabled = duplicates > 0 && !dynamic, expressive = expressive) {
                tools = false
                confirm = true
            }
        }
    }
    AuraConfirmationDialog(show = confirm, title = tr("queue_remove_n", "移除 %d 首重复歌曲？").format(duplicates),
        summary = tr("queue_remove_detail", "只整理已加载的队列。保留正在播放的这一次，同名的其他版本和原歌单不受影响。"),
        confirmLabel = tr("queue_confirm", "移除重复项"), onDismissRequest = { confirm = false }, destructive = true) {
        confirm = false
        val result = model.editQueue(snapshot, selected, null)
        if (result == null) changed() else {
            onEdit(result)
            model.playbackHint(tr("queue_removed_n", "已移除 %d 首，可撤销").format(result.removed))
        }
    }
    PlaylistNameSheet(naming, name, { name = it.take(80) }, { naming = false }) {
        naming = false
        // The dialog names the captured selection, even if a cloud page arrived while typing.
        val valid = model.queuePlaylistCandidates(candidates)
        if (valid.isEmpty()) changed() else {
            model.createLocalPlaylistWithSongs(name, valid)
            message(tr("queue_saved_n", "已存入本地歌单，共 %d 首").format(valid.size))
        }
    }
}

@Composable
private fun QueueAction(label: String, ink: Color, enabled: Boolean, description: String? = null,
                        highlight: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.height(44.dp).widthIn(min = 44.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick)
        .semantics { if (description != null) contentDescription = description }, contentAlignment = Alignment.Center) {
        Text(label, Modifier.background(if (highlight) ink.copy(alpha = .11f) else Color.Transparent, CircleShape)
            .padding(horizontal = 9.dp, vertical = 5.dp), fontWeight = FontWeight.Medium,
            color = ink.copy(alpha = if (enabled) .94f else .48f), fontSize = 13.sp, maxLines = 1)
    }
}

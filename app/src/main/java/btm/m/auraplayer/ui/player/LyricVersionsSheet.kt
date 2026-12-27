// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import btm.m.auraplayer.lyrics.*
import btm.m.auraplayer.ui.*
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.Text
import ui.feice.mochi.theme.MochiTheme

private fun stamp(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
private fun Song.sourceLabel() = CommentsClient.providerLabel(MixRank.source(this))
private fun Song.versionLabel() = listOf(sourceLabel(), artist, title).filter { it.isNotBlank() }.joinToString(" · ")

@Composable
internal fun LyricVersionsSheet(model: AuraViewModel) {
    val key = model.lyricPickerKey
    val song = model.current
    AuraMochiSheet(show = key != null && song?.key == key, onDismissRequest = model::closeLyricVersions,
        expandedOnly = true, extendContentBehindNavigationBar = false) {
        if (song != null) key(song.key) { VersionPicker(model, song) }
    }
}

@Composable
private fun ColumnScope.VersionPicker(model: AuraViewModel, song: Song) {
    val scope = rememberCoroutineScope()
    val ink = MochiTheme.colorScheme.onSurface
    val dim = MochiTheme.colorScheme.onSurfaceVariant
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf((song.title + " " + song.artist).trim().take(100)) }
    var request by remember { mutableStateOf(query to 0) }
    var matches by remember { mutableStateOf(emptyList<Song>()) }
    var target by remember { mutableStateOf<Song?>(null) }
    var searchStatus by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<LyricChoice?>(null) }
    var looking by remember { mutableStateOf(false) }
    var suggestion by remember { mutableStateOf<Pair<Song, LyricChoice>?>(null) }
    var lookupNote by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var pinned by remember { mutableStateOf<LyricChoice?>(null) }
    val resultsState = rememberLazyListState()
    val settings = model.settings.value
    val allowed = if (settings.cloudDisabled) emptySet() else nativeSources.intersect(settings.activePlatforms.toSet())
    val inspected = remember(allowed) { mutableStateMapOf<String, String>() }
    val ready = remember(allowed) { mutableMapOf<String, LyricChoice>() }
    var filter by remember(allowed) { mutableStateOf<String?>(null) }
    LaunchedEffect(song.key) { pinned = model.app.lyricsRepository.choice(song.key) }
    fun search() {
        focus.clearFocus()
        request = query.trim() to request.second + 1
    }
    fun open(row: Song?) {
        focus.clearFocus()
        target = row
        preview = row?.let { ready[it.key] }
        note = if (row != null && preview == null) "正在获取歌词…" else ""
        suggestion = null
        lookupNote = ""
        looking = false
    }
    fun back() = open(null)
    suspend fun fetch(row: Song): LyricChoice? {
        ready[row.key]?.let { return it }
        val result = withTimeoutOrNull(8500L) {
            runInterruptible(Dispatchers.IO) { RecordingLyrics.version(model.app, row) }
        } ?: return null
        currentCoroutineContext().ensureActive()
        val plain = result.plainLines.isNotEmpty()
        inspected[row.key] = when {
            plain -> "纯文本"
            result.primaryLines.any { it.hasWordTiming() } -> "逐字"
            result.primaryLines.isNotEmpty() -> "逐行"
            else -> "暂无歌词"
        }
        if (!result.readable) return null
        val label = row.versionLabel() + if (plain) " · 纯文本" else ""
        return LyricChoice(label, result).also {
            if (ready.size >= 12) ready.remove(ready.keys.first())
            ready[row.key] = it
        }
    }
    fun save(choice: LyricChoice?) {
        if (saving) return
        saving = true
        scope.launch {
            try { model.chooseLyrics(song, choice) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { note = "未能保存，请重试" }
            finally { saving = false }
        }
    }
    LaunchedEffect(request, allowed, filter) {
        matches = emptyList()
        if (allowed.isEmpty() || request.first.isBlank()) {
            searchStatus = if (allowed.isEmpty()) "请先启用在线音乐平台" else "请输入歌名或歌手"
            return@LaunchedEffect
        }
        searchStatus = "正在搜索歌词版本…"
        val batch = try {
            val targets = filter?.let { setOf(it) } ?: allowed
            FusionSearch.find(model,request.first,targets = targets).ifEmpty {
                if (request.second == 0 && request.first != song.title && song.title.isNotBlank())
                    FusionSearch.find(model, song.title, targets = targets) else emptyList()
            }.map { it.second }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        ensureActive()
        matches = batch.filter { it.cloud && MixRank.source(it) in allowed }.distinctBy { it.key }
            .sortedByDescending { RecordingLyrics.score(song, it) ?: -1 }
        searchStatus = if (matches.isEmpty()) "未找到版本，试试只搜索歌名" else "找到 "+matches.size+" 个录音版本，点选查看歌词"
        resultsState.scrollToItem(0)
    }
    LaunchedEffect(target, retry, allowed) {
        val row = target ?: return@LaunchedEffect
        if (MixRank.source(row) !in allowed) { back(); return@LaunchedEffect }
        suggestion = null
        lookupNote = ""
        looking = false
        preview = null
        note = "正在获取歌词…"
        if (row.key !in ready) inspected.remove(row.key)
        val result = try { fetch(row) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        ensureActive()
        preview = result
        note = when {
            result != null -> ""
            inspected[row.key] == "暂无歌词" -> "这个版本暂时没有可显示的歌词"
            else -> "歌词获取未完成，请检查网络后重试"
        }
        looking = result == null
    }
    LaunchedEffect(target, looking, allowed) {
        val row = target ?: return@LaunchedEffect
        if (!looking || MixRank.source(row) !in allowed) return@LaunchedEffect
        lookupNote = "正在其他版本中查找同步歌词…"
        val found = try {
            withTimeoutOrNull(10500L) {
                var candidates = RecordingLyrics.rank(row, matches, allowed)
                if (candidates.isEmpty() && row.title.isNotBlank()) {
                    val more = FusionSearch.find(model, row.title, targets = allowed).map { it.second }
                    candidates = RecordingLyrics.rank(row, matches + more, allowed)
                }
                for (candidate in candidates.take(4)) {
                    val alternative = try { withTimeoutOrNull(2600L) { fetch(candidate) } }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    if (alternative != null && alternative.lyrics.primaryLines.isNotEmpty())
                        return@withTimeoutOrNull candidate to alternative
                }
                null
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        ensureActive()
        suggestion = found
        lookupNote = if (found == null) "未找到匹配的同步版，可返回修改歌名或歌手" else ""
        looking = false
    }
    val row = target
    val choice = preview
    BackHandler(row != null) { if (!saving) back() }
    AuraMochiSheetHeader(title = if (row == null) "歌词版本" else "预览歌词",
        onClose = model::closeLyricVersions, closeEnabled = !saving,
        onBack = if (row == null) null else ({ back() }),
        onConfirm = if (row == null) null else ({ if (choice != null) save(choice) }),
        confirmLabel = if (saving) "保存中" else "使用", confirmEnabled = choice != null && !saving)
    if (row == null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(22.dp)).background(ink.copy(alpha = .07f)), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(value = query, onValueChange = { query = it.take(100) }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }),
                textStyle = TextStyle(color = ink, fontSize = 16.sp), cursorBrush = SolidColor(ink),
                modifier = Modifier.weight(1f).semantics { contentDescription = "搜索歌名或歌手" }.padding(14.dp),
                decorationBox = { field -> Box { if (query.isEmpty()) Text("歌名或歌手", color = dim); field() } })
            if (query.isNotEmpty()) Text("×", color = dim, fontSize = 20.sp, modifier = Modifier.semantics { contentDescription = "清空搜索" }.clickable { query = "" }.padding(12.dp))
            Text("搜索", fontWeight = FontWeight.Bold, color = ink, modifier = Modifier.clickable { search() }.padding(14.dp))
        }
        if (allowed.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf<String?>(null) + allowed).forEach { id ->
                val active = filter == id
                Text(id?.let { CommentsClient.providerLabel(it) } ?: "全部平台", fontSize = 13.sp,
                    color = if (active) MochiTheme.colorScheme.surfaceVariant else ink,
                    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (active) ink else ink.copy(alpha = .07f))
                        .clickable { filter = id; search() }.padding(horizontal = 14.dp, vertical = 10.dp))
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).imePadding(), state = resultsState, contentPadding = PaddingValues(18.dp, 4.dp, 18.dp, 28.dp)) {
            item {
                AuraSheetListCard {
                    MochiSheetListRow(title = "自动匹配", subtitle = pinned?.let { "当前使用 "+it.label } ?: "按歌曲信息选择歌词",
                        checked = pinned == null, enabled = !saving, onClick = { if (pinned != null) save(null) })
                }
                Text(note.ifBlank { searchStatus }, color = dim, fontSize = 13.sp, modifier = Modifier.padding(10.dp, 14.dp))
                if (matches.isEmpty() && searchStatus.startsWith("未找到")) MochiSheetListRow("重新搜索", onClick = { search() })
            }
            items(matches, key = { it.key }) { candidate ->
                val detail = listOf(inspected[candidate.key].orEmpty(),candidate.sourceLabel(),candidate.artist,candidate.album,
                    if (candidate.duration > 0) stamp(candidate.duration) else "").filter { it.isNotBlank() }.joinToString(" · ")
                MochiSheetListRow(title = candidate.title, subtitle = detail, chevron = true,
                    enabled = !saving, onClick = { open(candidate) })
            }
        }
    } else {
        val lines = choice?.lyrics?.primaryLines.orEmpty()
        val plain = choice?.lyrics?.plainLines.orEmpty()
        val info = buildList {
            add(row.sourceLabel())
            if (row.duration > 0) add(stamp(row.duration))
            if (plain.isNotEmpty()) add("纯文本 · " + plain.size + " 行")
            if (lines.isNotEmpty()) {
                add(if (lines.any { it.hasWordTiming() }) "逐字" else "逐行")
                if (lines.any { !it.translation.isNullOrBlank() }) add("有翻译")
                if (lines.any { !it.roma.isNullOrBlank() }) add("有发音")
            }
        }.joinToString(" · ")
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
            Text(row.title+" · "+row.artist, color = ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2)
            Text(info, color = dim, fontSize = 13.sp)
            if (plain.isNotEmpty()) Text("无时间轴，使用后可手动滚动阅读", color = dim, fontSize = 13.sp)
            else if (row.duration > 0 && song.duration > 0 && kotlin.math.abs(row.duration - song.duration) > 4000)
                Text("与当前歌曲时长不同，歌词可能不同步", color = dim, fontSize = 13.sp)
            if (note.isNotEmpty()) Text(note, color = dim, modifier = Modifier.padding(vertical = 12.dp))
        }
        val scroll = rememberLazyListState()
        LaunchedEffect(row.key) { scroll.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll, contentPadding = PaddingValues(24.dp, 10.dp, 24.dp, 32.dp)) {
            item {
                if (lookupNote.isNotEmpty()) Text(lookupNote, color = dim, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                val next = suggestion
                if (next != null) AuraSheetListCard {
                    MochiSheetListRow("预览同步版", subtitle = next.second.label, chevron = true,
                        enabled = !saving, onClick = { open(next.first) })
                }
                if (!looking && next == null && plain.isNotEmpty()) AuraSheetListCard {
                    MochiSheetListRow("查找同步版", chevron = true, enabled = !saving, onClick = { looking = true })
                }
                if (choice == null && !note.startsWith("正在")) AuraSheetListCard {
                    MochiSheetListRow("重新获取", onClick = { open(row); retry++ })
                    MochiSheetListRow("返回搜索结果", chevron = true, onClick = { back() })
                }
            }
            items(plain) { line ->
                Text(line, color = ink, fontWeight = FontWeight.Medium, fontSize = 17.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp))
            }
            items(lines) { line ->
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
                    Text(stamp(line.start.toLong()), color = dim, fontSize = 12.sp, modifier = Modifier.width(52.dp))
                    Column(Modifier.weight(1f)) {
                        Text(line.text, color = ink, fontWeight = FontWeight.Medium, fontSize = 17.sp)
                        line.translation?.takeIf(String::isNotBlank)?.let { Text(it, color = dim, fontSize = 14.sp) }
                        line.roma?.takeIf(String::isNotBlank)?.let { Text(it, color = dim, fontSize = 13.sp) }
                    }
                }
            }
        }
    }
}

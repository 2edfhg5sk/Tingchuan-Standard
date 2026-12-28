// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.Activity
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.unit.Dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.download.MusicDownloads
import org.json.JSONObject

/** A selection belongs to a single screen. Local song keys include the full URI. */
internal class DeviceSongSelection {
    var active by mutableStateOf(false)
        private set
    var keys by mutableStateOf<Set<String>>(emptySet())
        private set
    var pickerOpen by mutableStateOf(false)
    var pickerMounted by mutableStateOf(false)
    var hide by mutableStateOf<List<Song>>(emptyList())
    var trash by mutableStateOf<List<Song>>(emptyList())
    var awaitingSystem by mutableStateOf(false)

    fun start() { active = true }
    fun startWith(song: Song) { active = true; keys = setOf(song.key) }
    fun toggle(song: Song) { keys = if (song.key in keys) keys - song.key else keys + song.key }
    fun toggleAll(rows: List<Song>) {
        val all = rows.mapTo(linkedSetOf(), Song::key)
        keys = if (keys.containsAll(all)) emptySet() else all
    }
    fun resetKeys() { keys = emptySet() }
    fun close() {
        if (awaitingSystem) return
        active = false
        resetKeys()
        pickerOpen = false
        hide = emptyList()
        trash = emptyList()
    }
    fun removed(uris: Set<String>) {
        keys = keys - trash.filter { it.uri in uris }.map(Song::key).toSet()
        trash = emptyList()
        if (keys.isEmpty()) close()
    }
}

@Composable
private fun DeviceSongSelection.selected(rows: List<Song>): List<Song> = remember(rows, keys) {
    if (keys.isEmpty()) emptyList() else rows.filter { it.key in keys }
}

@Composable
internal fun DeviceSongToolbar(model: AuraViewModel, state: DeviceSongSelection, rows: List<Song>,
                               bottom: Dp, allowHide: Boolean = false) {
    val tracks = state.selected(rows)
    SongMultiSelectFloatingToolbar(
        visible = state.active, hasTracks = rows.isNotEmpty(), selectedCount = tracks.size,
        showDownload = false, downloadEnabled = false, showDelete = true,
        busy = state.awaitingSystem, bottomPadding = bottom,
        onSelectAll = { state.toggleAll(rows) }, onDownload = {},
        onHide = if (allowHide) ({ state.hide = tracks }) else null,
        onDelete = { state.trash = tracks },
        onAddToQueue = {
            if (model.enqueueAll(tracks)) {
                model.playbackHint(tr("added_to_queue_count", "已添加 %d 首歌曲到播放队列").format(tracks.size))
                state.close()
            }
        },
        onAddToPlaylist = { state.pickerMounted = true; state.pickerOpen = true },
        onUpload = if (model.showLocalCloudUpload) ({
            if (model.uploadLocalSongsToNetease(tracks)) state.close()
        }) else null,
        uploadEnabled = tracks.isNotEmpty() && model.neteaseCloudUploadProgress == null,
        onClose = state::close,
    )
}

// Android 16 limits a trash request to 2,000 items. Keep the remainder selected for the next request.
private const val TRASH_LIMIT = 2000
private fun Song.mediaUri(): Uri? {
    if (cloud) return null
    val item = Uri.parse(uri)
    return item.takeIf { it.scheme == "content" && it.authority == MediaStore.AUTHORITY &&
        it.pathSegments.size == 4 && it.pathSegments[1] == "audio" && it.pathSegments[2] == "media" &&
        it.lastPathSegment?.toLongOrNull() != null }
}

/** Never remove a download record until Android has accepted the corresponding trash request. */
internal fun AuraViewModel.deviceFilesTrashed(uris: Set<String>) {
    val prefs = MusicDownloads.completedPreferences(app)
    val edit = prefs.edit()
    prefs.all.forEach { (key, value) ->
        val uri = runCatching { JSONObject(value.toString()).optString("uri") }.getOrNull()
        if (uri != null && uri in uris) edit.remove(key)
    }
    edit.apply()
    removeDeviceAudioFromLists(uris)
    refreshDownloadedSongs()
    refreshLibrary()
}

@Composable
internal fun DeviceSongDialogs(model: AuraViewModel, state: DeviceSongSelection, rows: List<Song>) {
    val tracks = state.selected(rows)
    if (state.pickerMounted) {
        BatchPlaylistPickerSheet(model = model, songs = tracks, show = state.pickerOpen,
            dismiss = { state.pickerOpen = false },
            onDismissFinished = { if (!state.pickerOpen) state.pickerMounted = false },
            onCompleted = state::close)
    }
    val hidden = state.hide
    BatchDeleteConfirmDialog(
        show = hidden.isNotEmpty(), title = "在本地隐藏 "+hidden.size+" 首歌曲？",
        summary = "保留音频文件，可在「设置 → 音频 → 扫描 → 已屏蔽的歌曲」中恢复显示。",
        confirmLabel = "隐藏", onDismiss = { state.hide = emptyList() },
        onConfirm = { model.blockSongs(hidden); state.close() },
    )
    // Freeze the selection before showing the dialog. A concurrent download must never join it.
    val snapshot = state.trash
    val eligible = remember(snapshot) { snapshot.mapNotNull { it.mediaUri() }.distinct() }
    val request = remember(eligible) { eligible.take(TRASH_LIMIT) }
    fun notice(text: String) = Toast.makeText(model.app, text, Toast.LENGTH_LONG).show()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        state.awaitingSystem = false
        if (result.resultCode == Activity.RESULT_OK && request.isNotEmpty()) {
            val moved = request.mapTo(hashSetOf()) { it.toString() }
            model.deviceFilesTrashed(moved)
            state.removed(moved)
            notice("已将 "+moved.size+" 首歌曲移到系统回收站")
        } else {
            state.trash = emptyList()
            if (result.data?.hasExtra(ActivityResultContracts.StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) == true)
                notice("无法打开系统回收站，请稍后重试")
        }
    }
    BatchDeleteConfirmDialog(
        show = snapshot.isNotEmpty() && !state.awaitingSystem,
        title = if (request.isEmpty()) "无法移到系统回收站" else "将选中的 "+request.size+" 首歌曲移到回收站？",
        summary = buildString {
            if (request.isNotEmpty()) append("音频文件将移到系统回收站，并从本地音乐库和下载记录中移除。")
            if (eligible.size < snapshot.size) append("其中有 "+(snapshot.size - eligible.size)+" 首不支持系统回收站，将保留原文件。")
            if (eligible.size > TRASH_LIMIT) append("本次仅处理前 2000 首，其余歌曲保留勾选，可再次操作。")
        },
        confirmLabel = if (request.isEmpty()) "好的" else "移入",
        onDismiss = { if (!state.awaitingSystem) state.trash = emptyList() },
        onConfirm = {
            if (request.isEmpty()) state.trash = emptyList()
            else if (!state.awaitingSystem) try {
                val intent = MediaStore.createTrashRequest(model.app.contentResolver, request, true)
                state.awaitingSystem = true
                launcher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
            } catch (_: Exception) {
                state.awaitingSystem = false
                state.trash = emptyList()
                notice("系统无法处理这批文件，请减少勾选数量或检查文件权限")
            }
        },
    )
}

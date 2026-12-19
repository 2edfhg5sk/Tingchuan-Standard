// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.tags.PlaybackTags

@Composable
internal fun TagPlatforms(model: AuraViewModel) {
    val active = model.settings.value.activePlatforms
    val selected = model.tagPlatforms
    val busy = model.tagBatchRunning
    if (active.isNotEmpty()) GlassMultiSelectDropdownPreference(
        "标签匹配平台", active.map(::sourceLabel), active.indices.filter { active[it] in selected }.toSet(),
        selected.joinToString("、",transform=::sourceLabel).ifBlank { "请选择平台" },
        enabled = !busy, requireSelection = true
    ) { i -> active.getOrNull(i)?.let(model::toggleTagPlatform) }
}

@Composable
internal fun TagBatchControls(model: AuraViewModel) {
    if (model.tagRecovering) return
    if (model.tagRecoveryNeeded) {
        Preference("核对上次中断的写入",model.tagBatchStatus.ifBlank {
            "仅检查文件摘要，不会写入或覆盖音频。请确认文件仍存在且可读取。"
        },onClick=model::recoverTags)
        return
    }
    val busy = model.tagBatchRunning
    val enabled=model.tagFillEnabled && model.cloudEnabled
    if (enabled || busy) {
        Preference(when {
                busy -> "停止处理歌曲信息"
                model.tagReviews.isNotEmpty() -> "继续核对标签 · " + model.tagReviews.size + " 首"
                else -> "一键补全歌曲信息与封面"
            },
            model.tagBatchStatus.ifBlank { "先授权，仅填空白信息和缺失封面。完成后核对较低匹配项，支持撤回本次补入。请先备份，写入当前歌曲时会暂停播放。" },
            onClick = model::runTagBatch)
        TagPlatforms(model)
    } else if (model.tagBatchStatus.isNotBlank()) {
        Preference("上次处理结果",model.tagBatchStatus,false) {}
    }
    if (!busy && model.tagUndoCount>0) {
        Preference("一键撤回上次补全 · " + model.tagUndoCount + " 首",
            "含高置信度和已确认的歌曲。仅恢复未再编辑的文件；下一批首次写入会替换本次撤回记录。",onClick=model::undoAllTags)
    }
}

@Composable
internal fun TagReviewHost(model:AuraViewModel) {
    if (!model.tagFillEnabled || !model.cloudEnabled || model.tagBatchRunning || !model.tagReviewOpen) return
    val pending=model.tagReviews
    val review=pending.firstOrNull() ?: return
    val editor=btm.m.auraplayer.ui.player.LocalOpenTagEditor.current
    val added=review.changed
    val song=review.song
    val details=listOf(song.fileName.ifBlank { song.title },song.artist,(song.duration/1000).toString()+" 秒")
    key(review) {
        WindowDialog(show=true,title="核对标签 · 余 " + pending.size + " 首",
            summary=details.filter { it.isNotBlank() }.joinToString(" · ")+"\n"+review.reason,
            onDismissRequest={ model.tagReviewOpen=false }) {
            Column(Modifier.fillMaxWidth().heightIn(max=300.dp).verticalScroll(rememberScrollState())) {
                for ((index,row) in review.choices.withIndex()) {
                    val info=listOf(row.album,row.source.fallbackLabel,(row.durationMs/1000).toString()+" 秒",row.year)
                    val prefix=if (added && index==0) "已填 · " else ""
                    val available = (added && index==0) || row.source in PlaybackTags.sources(model.tagPlatforms)
                    Preference(prefix+row.title+" · "+row.artist,info.filter { it.isNotBlank() }.joinToString(" · ")+
                        if (available) "" else " · 平台已停用", available) {
                        if (added && index==0) model.acceptReview(review) else model.confirmTags(review,row)
                    }
                }
                if (pending.size > 1) {
                    Preference("先看下一首","把本首移到队尾，不确认也不放弃") { model.deferTagReview(review) }
                }
                if (pending.any { it.changed })
                    Preference("一键确认全部补写","保留未匹配或写入失败的项目，仍可整批撤回",onClick=model::acceptAllTags)
                if (model.tagUndoCount>0)
                    Preference("一键撤回全部 · " + model.tagUndoCount + " 首","包括本批已确认及无需核对的歌曲",onClick=model::undoAllTags)
                if (added) Preference("撤回这首的自动补全","恢复本次补入的字段与封面，保留原始内容") { model.undoAutoTags(review) }
                Preference("打开标签编辑器") { model.tagReviewOpen=false;editor(song) }
                Preference(if (added) "确认保留" else "已核对，保留原标签") { model.acceptReview(review) }
                Preference("稍后核对") { model.tagReviewOpen=false }
            }
        }
    }
}

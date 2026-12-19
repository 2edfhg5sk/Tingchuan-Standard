// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import btm.m.auraplayer.data.queuePatches
import btm.m.auraplayer.data.uniqueQueueIndices

/** Held only while the queue is open. No playback URLs are serialized for undo. */
internal class QueueUndo(
    private val original: List<MediaItem>,
    private val kept: List<Int>,
) {
    val remaining = kept.map { original[it].mediaId }
    val removed = original.size - kept.size

    fun restore(player: Player): Boolean {
        // A new playlist could reuse the same IDs. Require the very same surviving instances.
        if (player.mediaItemCount != kept.size || player.currentMediaItemIndex !in kept.indices ||
            kept.indices.any { player.getMediaItemAt(it) !== original[kept[it]] }) return false
        player.patchQueue(original, kept, original.indices.toList(), kept[player.currentMediaItemIndex])
        return true
    }
}

private fun Player.patchQueue(items: List<MediaItem>, source: List<Int>, target: List<Int>, anchor: Int) {
    for (edit in queuePatches(source, target, anchor)) {
        val add = edit.insert.map(items::get)
        when {
            add.isEmpty() -> removeMediaItems(edit.from, edit.until)
            edit.from == edit.until -> addMediaItems(edit.from, add)
            else -> replaceMediaItems(edit.from, edit.until, add)
        }
    }
}

/** Runs on the service's application looper. Validate the full snapshot immediately before mutations. */
internal fun Player.editQueue(expected: List<String>, current: Int, removeAt: Int?): QueueUndo? {
    if (mediaItemCount != expected.size || current !in expected.indices || currentMediaItemIndex != current ||
        expected.size < 2 || (removeAt != null && removeAt !in expected.indices)) return null
    val items = List(mediaItemCount, ::getMediaItemAt)
    if (items.indices.any { items[it].mediaId != expected[it] }) return null
    val kept = if (removeAt != null) items.indices.filterNot { it == removeAt }
        else uniqueQueueIndices(expected, current)
    if (kept.size == items.size) return null
    if (removeAt != null) removeMediaItem(removeAt)
    else patchQueue(items, items.indices.toList(), kept, current)
    return QueueUndo(items, kept)
}

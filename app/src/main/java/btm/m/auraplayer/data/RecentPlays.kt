// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Only these routes represent a play history. A user playlist with the same title is unrelated. */
internal fun isPlayHistory(key: String): Boolean = key == "recent" || key == "mix:recent" ||
    key == "mix:batch:最近播放" || key.startsWith("cloud:recent:") ||
    (key.startsWith("timeline:") && key.endsWith(":true"))

internal fun mergeRecentPlays(local: List<Song>, remote: List<Song>, hidden: Set<String>): List<Song> =
    (local + remote.filterNot { it.key in hidden }).distinctBy(Song::key)

internal fun retainedRecentKeys(previous: List<String>, remove: Set<String>) = previous.filterNot(remove::contains)

internal const val HISTORY_DELETE_NOTICE = "只删除听川在本机显示的播放记录，保留音频文件、收藏、播放次数和平台账号记录。再次播放后会重新出现。"

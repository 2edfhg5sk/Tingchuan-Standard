// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.BD
import btm.m.auraplayer.data.KG
import btm.m.auraplayer.data.KG_APP
import btm.m.auraplayer.data.KW
import btm.m.auraplayer.data.PROVIDER_QQ
import btm.m.auraplayer.data.QS

internal fun cloudPlaylistPlatformName(platform: String): String = when (platform) {
    "netease" -> "网易云音乐"
    PROVIDER_QQ -> "QQ 音乐"
    KG -> "酷狗概念版"
    KG_APP -> "酷狗音乐"
    QS -> "汽水音乐"
    BD -> "波点音乐"
    KW -> "酷我音乐"
    else -> platform
}

internal fun cloudPlaylistCreateTitle(platform: String): String = when (platform) {
    "netease" -> tr("netease_cloud_playlist_new", "新建网易云云端歌单")
    PROVIDER_QQ -> tr("qq_cloud_playlist_new", "新建 QQ 音乐云端歌单")
    else -> "新建${cloudPlaylistPlatformName(platform)}云端歌单"
}

internal fun cloudPlaylistCreateHint(platform: String): String = when (platform) {
    "netease" -> tr("netease_cloud_playlist_new_hint", "写入网易云音乐账号的自建歌单")
    PROVIDER_QQ -> tr("qq_cloud_playlist_hint", "写入账号自建歌单；「我喜欢」不支持从本应用写入")
    KG -> "写入酷狗概念版账号的自建歌单（支持新建/改名/删除/加删歌）"
    KG_APP -> "写入酷狗音乐账号的自建歌单（支持新建/改名/删除/加删歌）"
    QS -> "写入汽水音乐账号的自建歌单（PC 通道，支持新建/改名/删除/加删歌）"
    BD -> "写入波点音乐账号的自建歌单（支持新建/改名/删除/加删歌）"
    KW -> "写入酷我音乐账号的自建歌单（支持新建/改名/删除/加删歌）"
    else -> "写入账号自建歌单"
}

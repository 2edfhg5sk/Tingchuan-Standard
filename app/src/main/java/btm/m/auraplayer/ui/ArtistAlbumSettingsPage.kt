package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraApplication

@Composable
fun ArtistAlbumSettingsPage(padding: PaddingValues) {
    val context = LocalContext.current
    val store = (context.applicationContext as AuraApplication).nowPlaying
    val state by store.state.collectAsState()
    val screenEditor=rememberStudio()
    SettingsSections(screenEditor,"settings.ArtistAlbum",padding) {
        item("artists") {
            Group(tr("artists", "艺术家")) {
                SettingRows("ArtistAlbumSettingsPage.artists") {
                    field("artist_apple_music_artwork", tr("artist_apple_music_artwork", "从 Apple Music 获取艺术家图片")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("artist_apple_music_artwork_summary", "在歌手详情页自动获取高清歌手肖像封面"),
                            checked = state.appleMusicArtistArtwork,
                        ) { value -> store.update { it.copy(appleMusicArtistArtwork = value) } }
                    }
                    field("artist_animated_cover", tr("artist_animated_cover", "动态艺术家图片")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("artist_animated_cover_summary", "获取到动态肖像视频时在歌手页顶部循环播放"),
                            checked = state.artistAnimatedCover,
                        ) { value -> store.update { it.copy(artistAnimatedCover = value) } }
                    }
                    field("artist_wordmark_logo", tr("artist_wordmark_logo", "歌手艺术字")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("artist_wordmark_logo_summary", "在歌手详情页显示 Apple Music 定制艺术字标志"),
                            checked = state.artistWordmarkLogo,
                        ) { value -> store.update { it.copy(artistWordmarkLogo = value) } }
                    }
                }
            }
        }
        item("albums") {
            Group(tr("albums", "专辑")) {
                SettingRows("ArtistAlbumSettingsPage.albums") {
                    field("player_album_animated_cover", tr("player_album_animated_cover", "专辑页面显示动态封面")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("player_album_animated_cover_summary", "获取到动态封面时强制使用沉浸式全高封面"),
                            checked = state.albumAnimatedCover,
                        ) { value -> store.update { it.copy(albumAnimatedCover = value) } }
                    }
                    field("album_apple_music_record_label", tr("album_apple_music_record_label", "从 Apple Music 获取唱片公司信息")) { rowTitle ->
                        SwitchPreference(
                            title = rowTitle,
                            summary = tr("album_apple_music_record_label_summary", "在专辑页面自动获取并显示 Apple Music 唱片公司与版权信息"),
                            checked = state.appleMusicAlbumRecordLabel,
                        ) { value -> store.update { it.copy(appleMusicAlbumRecordLabel = value) } }
                    }
                }
            }
        }
    }
}

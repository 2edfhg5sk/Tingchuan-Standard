@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.CloudHttpClient
import btm.m.auraplayer.data.Song

/**
 * Isolated lightweight ExoPlayer for previewing bookmarked lyric snippets
 * without mutating the main PlaybackService queue or current track.
 */
internal class LyricSnippetPlayer(
    context: Context,
    private val onError: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private var player: ExoPlayer? = null

    var activeBookmarkId by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                isPlaying = false
                if (playbackState == Player.STATE_ENDED) {
                    activeBookmarkId = null
                }
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
        }

        override fun onPlayerError(error: PlaybackException) {
            activeBookmarkId = null
            isPlaying = false
            onError()
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val app = appContext as AuraApplication
        val http = OkHttpDataSource.Factory(CloudHttpClient.media)
        val catalog = catalogPlaybackSource(app, http)
        val cloudSource = androidx.media3.datasource.DataSource.Factory {
            PlatformAudioSource(app, http, catalog, snippet = true)
        }
        val dataSource = DefaultDataSource.Factory(appContext, cloudSource)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSource, AuraExtractorsFactory())
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        return ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { created ->
                created.addListener(listener)
                player = created
            }
    }

    fun toggleSnippet(
        bookmarkId: String,
        song: Song,
        startMs: Long,
        endMs: Long,
        onBeforePlay: () -> Unit,
    ) {
        if (activeBookmarkId == bookmarkId && (isPlaying || player?.playbackState == Player.STATE_BUFFERING)) {
            stop()
            return
        }
        if (song.uri.isBlank()) {
            onError()
            return
        }
        onBeforePlay()
        val clipStart = startMs.coerceAtLeast(0L)
        val rawEnd = if (endMs > clipStart + 400L) endMs + 350L else clipStart + 6_000L
        val clipEnd = if (song.duration > 0L) rawEnd.coerceAtMost(song.duration) else rawEnd
        val safeEnd = if (clipEnd > clipStart + 250L) clipEnd else C.TIME_END_OF_SOURCE

        val exo = ensurePlayer()
        val mediaItem = MediaItem.Builder()
            .setUri(song.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clipStart)
                    .setEndPositionMs(safeEnd)
                    .build(),
            )
            .build()
        activeBookmarkId = bookmarkId
        exo.stop()
        exo.setMediaItem(mediaItem)
        exo.prepare()
        exo.play()
    }

    fun stop() {
        player?.stop()
        player?.clearMediaItems()
        activeBookmarkId = null
        isPlaying = false
    }

    fun release() {
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
        activeBookmarkId = null
        isPlaying = false
    }
}

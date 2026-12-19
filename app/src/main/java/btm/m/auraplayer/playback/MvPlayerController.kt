// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import btm.m.auraplayer.data.CloudHttpClient
import btm.m.auraplayer.data.mvPlaybackHeaders
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class MvPlaybackState(
    val ready: Boolean = false,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val ended: Boolean = false,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val error: String? = null,
    val playWhenReady: Boolean = false,
)

/**
 * Single ExoPlayer instance dedicated to MV video playback. It is independent from the music
 * PlaybackService so opening an MV never rewrites the audio queue, scrobble state or lyrics.
 * Platform anti-leech headers (Referer/User-Agent) are injected through OkHttpDataSource;
 * no account cookies are ever attached to video CDN requests.
 */
@OptIn(UnstableApi::class)
internal class MvPlayerController(context: Context) {
    private val appContext = context.applicationContext
    private var player: ExoPlayer? = null
    private var preparedProvider: String? = null
    // The surface view attaches before the MV URL resolves, so keep it here and bind every new player.
    private var textureView: TextureView? = null
    private val mutable = MutableStateFlow(MvPlaybackState())
    val state: StateFlow<MvPlaybackState> = mutable.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val current = player ?: return
            mutable.value = mutable.value.copy(
                ready = playbackState == Player.STATE_READY,
                isLoading = playbackState == Player.STATE_BUFFERING,
                ended = playbackState == Player.STATE_ENDED,
                durationMs = current.duration.takeIf { it > 0L } ?: mutable.value.durationMs,
                bufferedMs = current.bufferedPosition.coerceAtLeast(0L),
                error = if (playbackState == Player.STATE_ENDED) null else mutable.value.error,
            )
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutable.value = mutable.value.copy(isPlaying = isPlaying)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            mutable.value = mutable.value.copy(playWhenReady = playWhenReady)
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            mutable.value = mutable.value.copy(isLoading = isLoading)
        }

        override fun onPlayerError(error: PlaybackException) {
            mutable.value = mutable.value.copy(
                error = error.errorCodeName ?: "PLAYBACK_ERROR",
                isPlaying = false,
                isLoading = false,
                ready = false,
            )
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            mutable.value = mutable.value.copy(
                videoWidth = videoSize.width,
                videoHeight = videoSize.height,
            )
        }
    }

    private fun newPlayer(provider: String): ExoPlayer {
        val headers = mvPlaybackHeaders(provider)
        val dataSourceFactory = OkHttpDataSource.Factory(CloudHttpClient.media)
            .setDefaultRequestProperties(headers)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        return ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
                addListener(listener)
            }
    }

    /**
     * Starts loading [url] with platform headers for [provider]. Replaces the current stream and
     * resumes from [startPositionMs]. Reuses the existing ExoPlayer/surface for a quality switch of
     * the same provider so the video view does not flicker or lose its surface.
     */
    fun prepare(
        url: String,
        provider: String,
        playWhenReady: Boolean = true,
        startPositionMs: Long = 0L,
    ) {
        if (url.isBlank()) {
            releasePlayer()
            mutable.value = MvPlaybackState(error = "EMPTY_URL")
            return
        }
        val startPosition = startPositionMs.coerceAtLeast(0L)
        val existing = player
        val engine = if (existing != null && preparedProvider == provider) {
            existing
        } else {
            releasePlayer()
            newPlayer(provider).also { created ->
                player = created
                preparedProvider = provider
                // Reuse the already attached TextureView; otherwise the new player has no video surface.
                textureView?.let { created.setVideoTextureView(it) }
            }
        }
        mutable.value = MvPlaybackState(
            isLoading = true,
            durationMs = mutable.value.durationMs,
            playWhenReady = playWhenReady,
        )
        engine.setMediaItem(MediaItem.fromUri(url), startPosition)
        engine.prepare()
        engine.playWhenReady = playWhenReady
    }

    fun play() {
        player?.playWhenReady = true
    }

    fun pause() {
        player?.playWhenReady = false
    }

    fun toggle() {
        val current = player ?: return
        if (current.playbackState == Player.STATE_ENDED) {
            current.seekTo(0L)
            current.playWhenReady = true
        } else {
            current.playWhenReady = !current.playWhenReady
        }
    }

    fun seekTo(positionMs: Long) {
        val current = player ?: return
        val target = positionMs.coerceIn(0L, current.duration.coerceAtLeast(0L))
        current.seekTo(target)
    }

    fun attachTextureView(view: TextureView?) {
        textureView = view
        player?.setVideoTextureView(view)
    }

    fun positionMs(): Long = player?.currentPosition?.coerceAtLeast(0L) ?: 0L

    fun durationMs(): Long = player?.duration?.takeIf { it > 0L } ?: mutable.value.durationMs

    fun bufferedMs(): Long = player?.bufferedPosition?.coerceAtLeast(0L) ?: 0L

    private fun releasePlayer() {
        val current = player ?: return
        player = null
        preparedProvider = null
        runCatching { current.removeListener(listener) }
        runCatching { current.setVideoTextureView(null) }
        runCatching { current.release() }
        mutable.value = MvPlaybackState()
    }

    fun release() {
        releasePlayer()
        textureView = null
    }
}

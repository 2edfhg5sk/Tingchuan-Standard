// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.media.MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION
import android.media.MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE
import android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE
import android.media.MediaMetadata.METADATA_KEY_TITLE
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import btm.m.auraplayer.data.DeviceProfile
import btm.m.auraplayer.data.AppJournal
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.json.JSONObject

@UnstableApi
internal class SessionLyricsPlayer(player: Player) : ForwardingSimpleBasePlayer(player) {
    private val stabilizeIsland = DeviceProfile.isHyperOs
    private val seekContinuity = SessionSeekContinuity()
    private val seekHandler = Handler(player.applicationLooper)
    private val expireSeek = Runnable { invalidateState() }

    private fun sessionState(raw: State): State {
        if (!stabilizeIsland) return raw
        val now = SystemClock.uptimeMillis()
        val previousDeadline = seekContinuity.expiresAt
        val allowed = raw.playWhenReady && raw.playerError == null && !raw.timeline.isEmpty &&
            raw.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            raw.currentAdGroupIndex < 0 && dlna?.remoteActive != true && dlna?.clock == null
        val seek = raw.hasPositionDiscontinuity && raw.positionDiscontinuityReason == Player.DISCONTINUITY_REASON_SEEK
        val hold = seekContinuity.hold(now, getPlayer().currentMediaItem?.mediaId, raw.currentMediaItemIndex,
            allowed, raw.playbackState == Player.STATE_READY, raw.playbackState == Player.STATE_BUFFERING, seek)
        if (previousDeadline != seekContinuity.expiresAt) {
            seekHandler.removeCallbacks(expireSeek)
            if (hold) seekHandler.postAtTime(expireSeek, seekContinuity.expiresAt)
            AppJournal.activity("ISLAND_SEEK", "hold=$hold raw=${raw.playbackState} shuffle=${raw.shuffleModeEnabled} expired=${previousDeadline > 0 && now >= previousDeadline}")
        }
        // Retain the new position and its discontinuity for lyric consumers, including seeks to zero.
        return if (hold) raw.buildUpon().setPlaybackState(Player.STATE_READY).build() else raw
    }

    override fun handleRelease(): com.google.common.util.concurrent.ListenableFuture<*> {
        seekHandler.removeCallbacks(expireSeek)
        seekContinuity.clear()
        return super.handleRelease()
    }

    private data class PublishedLyrics(val mediaId: String, val text: String)

    private var colorOsLyrics: PublishedLyrics? = null
    private var bluetoothLyric: PublishedLyrics? = null
    private var refreshingColorOsExtras = false
    private var favorite:Pair<String,Boolean>?=null
    fun publishFavorite(mediaId:String?, saved:Boolean, force:Boolean=false) {
        val next=mediaId?.let { it to saved }
        // Legacy controllers (vivo atom island) read rating from the framework metadata published
        // by invalidateState() -> onMediaMetadataChanged(). A cache hit with a stale system-side
        // heart must still republish, so force can bypass the equality shortcut.
        if(force || next!=favorite) { favorite=next;invalidateState() }
    }

    fun publishColorOsLyrics(mediaId: String?, lyricInfo: String?) {
        val next = if (mediaId != null && lyricInfo != null) PublishedLyrics(mediaId, lyricInfo) else null
        if (colorOsLyrics == next) return
        colorOsLyrics = next
        // Media3 compares the presence of extras, while ColorOS uses the contents.
        refreshingColorOsExtras = true
        invalidateState()
        refreshingColorOsExtras = false
        invalidateState()
    }

    fun publishBluetoothLyric(mediaId: String?, line: String?) {
        val next = if (mediaId != null && line != null) PublishedLyrics(mediaId, line) else null
        if (bluetoothLyric == next) return
        bluetoothLyric = next
        invalidateState()
    }

    /** Re-publish session metadata so notification providers refresh asynchronously loaded artwork. */
    private var artworkKey: String? = null
    private var artworkBytes: ByteArray? = null

    fun publishArtwork(key:String, bytes:ByteArray) {
        if (getPlayer().currentMediaItem?.mediaMetadata?.artworkUri?.toString()!=key) return
        artworkKey=key
        artworkBytes=bytes
        invalidateState()
    }

    fun notifyArtworkChanged() {
        invalidateState()
    }

    internal var dlna: Casting? = null
    internal var localPlay: ((Boolean) -> Boolean)? = null
    internal var localSeek: ((Int, Long, Int) -> Boolean)? = null
    internal var deferPrepare: (() -> Boolean)? = null

    override fun handlePrepare(): com.google.common.util.concurrent.ListenableFuture<*> =
        if (deferPrepare?.invoke() == true) completion(null) else super.handlePrepare()

    fun refreshCast() = invalidateState()

    private fun completion(job: kotlinx.coroutines.Job?): com.google.common.util.concurrent.ListenableFuture<*> {
        val future = com.google.common.util.concurrent.SettableFuture.create<Void>()
        if (job == null) future.set(null) else job.invokeOnCompletion { future.set(null) }
        return future
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): com.google.common.util.concurrent.ListenableFuture<*> {
        if (localPlay?.invoke(playWhenReady) == true) return completion(null)
        val cast = dlna?.takeIf { it.remoteActive } ?: return super.handleSetPlayWhenReady(playWhenReady)
        return completion(cast.setRemotePlaying(playWhenReady))
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): com.google.common.util.concurrent.ListenableFuture<*> {
        val cast = dlna?.takeIf { it.remoteActive }
        if (cast != null && mediaItemIndex == getPlayer().currentMediaItemIndex && positionMs >= 0 &&
            seekCommand in listOf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_TO_MEDIA_ITEM)) {
            return completion(cast.sessionSeek(positionMs))
        }
        if (localSeek?.invoke(mediaItemIndex, positionMs, seekCommand) == true) return completion(null)
        return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
    }

    override fun getState(): State {
        val local = sessionState(super.getState())
        val clock = dlna?.clock
        val state = if (clock == null || local.playerError != null || local.timeline.isEmpty) local else {
            val duration = getPlayer().duration
            val position = PositionSupplier { clock.at(android.os.SystemClock.elapsedRealtime(), duration) }
            local.buildUpon()
                .setPlayWhenReady(clock.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(if (clock.preparing) Player.STATE_BUFFERING else Player.STATE_READY)
                .setPlaybackParameters(androidx.media3.common.PlaybackParameters.DEFAULT)
                .setContentPositionMs(position)
                .setContentBufferedPositionMs(position)
                .setTotalBufferedDurationMs(PositionSupplier.ZERO)
                .build()
        }
        val mediaId = getPlayer().currentMediaItem?.mediaId ?: return state
        val colorOs = colorOsLyrics?.takeIf { it.mediaId == mediaId }?.text
        val line = bluetoothLyric?.takeIf { it.mediaId == mediaId }?.text
        val saved = favorite?.takeIf { it.first == mediaId }?.second

        val base = state.currentMetadata
        val metadata = base.buildUpon()
        val uri=getPlayer().currentMediaItem?.mediaMetadata?.artworkUri
        if (uri!=null && uri.toString()==artworkKey && artworkBytes!=null)
            metadata.setArtworkData(artworkBytes,androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        if (saved != null) {
            val heart = androidx.media3.common.HeartRating(saved)
            metadata.setUserRating(heart)
            // OriginOS 原子随身听/系统媒体控件读取 framework RATING（overallRating 映射），
            // 只写 userRating 会表现为收藏态恒为未收藏、无法取消收藏。
            metadata.setOverallRating(heart)
        }
        // ColorOS 依赖 extras 的“有无”触发刷新；该瞬时状态不带能力位，随后恢复的最终状态会补齐。
        val refreshingColorOs = refreshingColorOsExtras && line == null
        val extras = when {
            refreshingColorOs -> null
            colorOs != null && !refreshingColorOsExtras -> ColorOsLyrics.extras(
                base.extras,
                colorOs,
                JSONObject(colorOs).optString("lyric"),
            )
            else -> base.extras
        }
        if (line != null) {
            // Receivers differ in whether they read the track or display title.
            // Change session metadata only. The queued MediaItem keeps the real title.
            val platformExtras = (extras?.let(::Bundle) ?: Bundle()).apply {
                putCharSequence(METADATA_KEY_TITLE, line)
                putCharSequence(METADATA_KEY_DISPLAY_TITLE, line)
                putCharSequence(METADATA_KEY_DISPLAY_SUBTITLE, base.subtitle ?: base.artist)
                putCharSequence(METADATA_KEY_DISPLAY_DESCRIPTION, base.description ?: base.albumTitle)
            }
            metadata.setTitle(line)
            metadata.setDisplayTitle(if (refreshingColorOsExtras) null else line)
            metadata.setExtras(platformExtras)
        } else {
            metadata.setExtras(extras)
        }
        if (!refreshingColorOs) {
            // 能力位必须随每次 metadata 发布（含无歌词 / 无收藏 / 首曲），否则原子岛 ❤️ 与列表入口置灰。
            val b = metadata.build().extras?.let(::Bundle) ?: Bundle()
            b.putLong(VIVO_SUPPORT_EVENT, ColorOsLyrics.supportEvents(b.getLong(VIVO_SUPPORT_EVENT, 0L)))
            if (saved != null) {
                b.putParcelable(
                    android.media.MediaMetadata.METADATA_KEY_USER_RATING,
                    android.media.Rating.newHeartRating(saved),
                )
                b.putParcelable(
                    android.media.MediaMetadata.METADATA_KEY_RATING,
                    android.media.Rating.newHeartRating(saved),
                )
            }
            metadata.setExtras(b)
        }
        return state.buildUpon().setPlaylist(state.timeline, state.currentTracks, metadata.build()).build()
    }
}

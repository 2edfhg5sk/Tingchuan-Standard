// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.AppJournal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Tracks actual listening time of NetEase tracks inside [PlaybackService], persists local
 * Aura Player listening records for the combined listening report, and submits official
 * NetEase scrobble telemetry (NCBL v3 / weblog) so plays count toward official history and
 * annual reports.
 */
internal class NeteaseScrobbleTracker(
    private val app: AuraApplication,
) {
    private data class ActiveTrack(
        val songId: Long,
        val sourceId: Long,
        val title: String,
        val artist: String,
        val album: String,
        val albumId: Long,
        val artistId: Long,
        val artwork: String,
        var durationMs: Long,
        val userId: Long,
        var accumulatedPlayMs: Long = 0L,
        var playingSinceElapsedMs: Long = 0L,
        var reported: Boolean = false,
    )

    companion object {
        private const val TAG = "NeteaseScrobble"

        internal fun isQualifiedListen(playedSec: Int, totalSec: Int, completed: Boolean): Boolean {
            // 历史播放即时回传：开始播放约 1 秒即上报，不再设置 30 秒阈值。
            return playedSec >= 1
        }
    }

    private val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var active: ActiveTrack? = null

    fun syncInitial(player: Player) {
        active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
        if (player.isPlaying) updatePlayingState(player)
    }

    fun onAutoTransition(player: Player) {
        flushCurrent(completed = true)
        active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
        updatePlayingState(player)
    }

    fun onMediaItemTransition(player: Player) {
        val nextId = parseNeteaseSongId(player.currentMediaItem)
        val current = active
        if (current != null && current.songId == nextId && !current.reported) {
            updatePlayingState(player)
            return
        }
        flushCurrent(completed = false)
        active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
        updatePlayingState(player)
    }

    fun onPlaybackStateChanged(player: Player) {
        if (player.playbackState == Player.STATE_ENDED) {
            flushCurrent(completed = true)
        } else {
            updatePlayingState(player)
        }
    }

    fun onTick(player: Player) {
        val current = active
        val itemId = parseNeteaseSongId(player.currentMediaItem)
        if (current == null && itemId != null) {
            active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
            updatePlayingState(player)
            return
        }
        if (current != null && current.songId != itemId) {
            flushCurrent(completed = false)
            active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
            updatePlayingState(player)
            return
        }
        updatePlayingState(player)
    }

    fun flushOnStop() {
        flushCurrent(completed = false)
    }

    private fun updatePlayingState(player: Player) {
        val session = active ?: return
        if (player.duration > 0L && session.durationMs <= 0L) {
            session.durationMs = player.duration
        }
        val now = SystemClock.elapsedRealtime()
        if (player.isPlaying) {
            if (session.playingSinceElapsedMs == 0L) {
                session.playingSinceElapsedMs = now
            }
            // NetEase history is reported as soon as playback starts (about 1s), not after a
            // listening threshold and not only at transition/finish.
            if (!session.reported) {
                val rawPlayedSec = ((session.accumulatedPlayMs +
                    (now - session.playingSinceElapsedMs).coerceAtLeast(0L)) / 1000L).toInt()
                val totalSec = (session.durationMs / 1000L).toInt().coerceAtLeast(0)
                val playedSec = if (totalSec > 0) rawPlayedSec.coerceAtMost(totalSec) else rawPlayedSec
                if (isQualifiedListen(playedSec, totalSec, false)) flushCurrent(completed = false)
            }
        } else if (session.playingSinceElapsedMs > 0L) {
            session.accumulatedPlayMs += (now - session.playingSinceElapsedMs).coerceAtLeast(0L)
            session.playingSinceElapsedMs = 0L
        }
    }

    private fun flushCurrent(completed: Boolean) {
        val session = active ?: return
        if (session.reported) return
        val now = SystemClock.elapsedRealtime()
        if (session.playingSinceElapsedMs > 0L) {
            session.accumulatedPlayMs += (now - session.playingSinceElapsedMs).coerceAtLeast(0L)
            session.playingSinceElapsedMs = 0L
        }
        val rawPlayedSec = (session.accumulatedPlayMs / 1000L).toInt()
        val totalSec = (session.durationMs / 1000L).toInt().coerceAtLeast(0)
        val playedSec = if (totalSec > 0) rawPlayedSec.coerceAtMost(totalSec) else rawPlayedSec
        if (!isQualifiedListen(playedSec, totalSec, completed)) return

        session.reported = true
        val effectiveTotalSec = totalSec.coerceAtLeast(playedSec)
        val recordId = app.neteaseListenStore.record(
            userId = session.userId,
            songId = session.songId,
            title = session.title,
            artist = session.artist,
            album = session.album,
            albumId = session.albumId,
            artistId = session.artistId,
            artwork = session.artwork,
            durationSec = effectiveTotalSec,
            playedSec = playedSec,
            timestampMs = System.currentTimeMillis(),
            synced = false,
        )

        if (app.settings.value.cloudDisabled || !app.settings.value.neteaseScrobbleEnabled || app.cookie.isBlank()) {
            return
        }

        val stream = PlaybackStreams.records[session.songId]
        val bitrateKbps = stream?.bitrate?.let { if (it > 1000) it / 1000 else it }?.takeIf { it > 0 } ?: 320
        val level = stream?.level?.takeIf { it.isNotBlank() } ?: "exhigh"
        val effectiveSourceId = when {
            session.sourceId > 0L -> session.sourceId
            session.albumId > 0L -> session.albumId
            else -> session.songId
        }

        AppJournal.activity("NETEASE_SCROBBLE", "${session.songId} | ${playedSec}s | ${session.title.take(60)}")
        reportScope.launch {
            val ok = runCatching {
                app.api.scrobble(
                    songId = session.songId,
                    sourceId = effectiveSourceId,
                    playedSec = playedSec,
                    totalSec = effectiveTotalSec,
                    title = session.title,
                    artist = session.artist,
                    bitrateKbps = bitrateKbps,
                    level = level,
                    completed = completed,
                )
            }.onFailure { err ->
                Log.w(TAG, "NetEase scrobble failed" + " " + btm.m.auraplayer.data.DiagnosticPrivacy.scrub(err.stackTraceToString()))
            }.getOrDefault(false)
            if (ok) {
                app.neteaseListenStore.markSynced(recordId)
                AppJournal.activity("NETEASE_SCROBBLE_DONE", "${session.songId} | ok")
            } else {
                AppJournal.activity("NETEASE_SCROBBLE_FAILED", "${session.songId} | failed")
            }
        }
    }

    private fun extractTrack(item: MediaItem?, playerDurationMs: Long, isPlaying: Boolean): ActiveTrack? {
        val songId = parseNeteaseSongId(item) ?: return null
        val md = item?.mediaMetadata ?: return null
        val extras = md.extras
        val durationMs = (md.durationMs ?: 0L).takeIf { it > 0L } ?: playerDurationMs.coerceAtLeast(0L)
        val userId = app.activeStoredAccount()?.userId ?: 0L
        return ActiveTrack(
            songId = songId,
            sourceId = extras?.getLong("sourceId") ?: 0L,
            title = md.title?.toString().orEmpty(),
            artist = md.artist?.toString().orEmpty(),
            album = md.albumTitle?.toString().orEmpty(),
            albumId = extras?.getLong("albumId") ?: 0L,
            artistId = extras?.getLong("artistId") ?: 0L,
            artwork = md.artworkUri?.toString().orEmpty(),
            durationMs = durationMs,
            userId = userId,
            playingSinceElapsedMs = if (isPlaying) SystemClock.elapsedRealtime() else 0L,
        )
    }

    private fun parseNeteaseSongId(item: MediaItem?): Long? {
        val md = item?.mediaMetadata
        val extras = md?.extras
        // Matched/rescued streams replace localConfiguration.uri; the original NetEase URI stays in extras.
        val candidates = listOfNotNull(
            extras?.getString("restartUri"),
            extras?.getString("catalogUri"),
            item?.localConfiguration?.uri?.toString(),
        )
        for (raw in candidates) {
            val uri = runCatching { android.net.Uri.parse(raw) }.getOrNull() ?: continue
            if (uri.scheme == "aura" && uri.host == "netease") {
                uri.lastPathSegment?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
            }
        }
        // Legacy NetEase cloud media ids are `cloud:<songId>`; catalog/QQ ids carry an extra provider segment.
        val mediaId = item?.mediaId.orEmpty()
        if (mediaId.startsWith("cloud:")) {
            val tail = mediaId.removePrefix("cloud:")
            if (tail.isNotEmpty() && tail.all(Char::isDigit)) return tail.toLongOrNull()?.takeIf { it > 0L }
        }
        return null
    }
}

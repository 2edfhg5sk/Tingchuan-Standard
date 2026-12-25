// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.BD
import btm.m.auraplayer.data.BodianClient
import btm.m.auraplayer.data.CatalogClient
import btm.m.auraplayer.data.KG
import btm.m.auraplayer.data.KG_APP
import btm.m.auraplayer.data.KW
import btm.m.auraplayer.data.KuwoClient
import btm.m.auraplayer.data.QS
import btm.m.auraplayer.data.QqSession
import btm.m.auraplayer.data.SodaClient
import btm.m.auraplayer.data.catalogVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * 非网易云平台的播放记录回传（酷我 / 波点 / 酷狗概念版 / QQ 音乐 / 汽水音乐）。
 *
 * 与 [NeteaseScrobbleTracker] 相同的挂接位置；所有平台的历史播放改为即时回传（开播约 1 秒即上报，
 * 不再设置 30 秒阈值，也不要求播完或达到短歌收听比例）。
 * 仅在对应平台的「播放记录回传」开关开启、云端未关闭且存在登录态时尝试上报；所有网络请求在
 * 独立 IO 协程中串行执行，失败只记日志，不阻塞播放、不修改登录态、不弹窗。
 * 每首歌最多上报一次；同一曲目短时间内重复触发会被冷却去重（例如单曲循环）。
 */
internal class PlatformScrobbleTracker(
    private val app: AuraApplication,
) {
    internal enum class Kind(val wire: String) {
        QISHUI("qishui"), BODIAN("bodian"), QQ("qq"), KUGOU("kugou"), KUWO("kuwo")
    }

    /** 曲目标识解析结果（[parseTrackSpec] 的输出，纯函数便于单测）。 */
    internal data class TrackSpec(
        val kind: Kind,
        val rawId: String,
        val numericId: Long,
        val hash: String,
        val mid: String,
        val albumId: Long,
        val regularKugou: Boolean = false,
    )

    private enum class Reason(val wire: String) {
        FINISHED("finished"), PAUSE("pause"), NEXT("next"), CHANGE_QUEUE("change_queue"),
        THRESHOLD("threshold")
    }

    private data class Track(
        val kind: Kind,
        val regularKugou: Boolean,
        val key: String,
        val rawId: String,
        val numericId: Long,
        val hash: String,
        val mid: String,
        val albumId: Long,
        val title: String,
        val artist: String,
        var durationMs: Long,
        val startedAtMs: Long = System.currentTimeMillis(),
        var accumulatedPlayMs: Long = 0L,
        var playingSinceElapsedMs: Long = 0L,
        var reported: Boolean = false,
        var startReported: Boolean = false,
    )

    companion object {
        private const val TAG = "PlatformScrobble"
        private const val COOLDOWN_MS = 30_000L
        private val HASH_PATTERN = Regex("[0-9a-fA-F]{32}")

        /**
         * 从 mediaId / provider / 原始 URI / extras 解析曲目标识（纯函数）。
         * 返回 null 表示不是可回传的云曲目。
         */
        internal fun parseTrackSpec(
            key: String,
            provider: String,
            rawUri: String,
            keyAlbumId: Long = 0L,
            albumRemoteId: String? = null,
        ): TrackSpec? {
            if (!key.startsWith("cloud:")) return null
            val url = rawUri.substringBefore('?')
            val regularKugou = key.startsWith("cloud:kugou_music:") || provider == KG_APP
            val kind = when {
                key.startsWith("cloud:kugou:") || key.startsWith("cloud:kugou_music:") || provider == KG || provider == KG_APP -> Kind.KUGOU
                key.startsWith("cloud:qishui:") || provider == QS -> Kind.QISHUI
                key.startsWith("cloud:bodian:") || provider == BD -> Kind.BODIAN
                key.startsWith("cloud:kuwo:") || provider == KW -> Kind.KUWO
                key.startsWith("cloud:qq:") || provider == "qq" -> Kind.QQ
                else -> return null
            }
            var rawId = ""
            var hash = ""
            var mid = ""
            var numericId = 0L
            var albumId = keyAlbumId
            when (kind) {
                Kind.KUGOU -> {
                    // aura://catalog/kugou/<mixSongId>/<hash>（普通酷狗为 kugou_music）
                    val prefix = if (regularKugou) "aura://catalog/kugou_music/" else "aura://catalog/kugou/"
                    val keyPrefix = if (regularKugou) "cloud:kugou_music:" else "cloud:kugou:"
                    val rest = url.removePrefix(prefix)
                    val parts = rest.split('/')
                    numericId = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                    hash = (parts.getOrNull(1).orEmpty().takeIf { HASH_PATTERN.matches(it) }
                        ?: key.removePrefix(keyPrefix)).lowercase()
                    if (hash.isBlank()) hash = key.removePrefix(keyPrefix).lowercase()
                    rawId = hash
                    if (albumId <= 0L) albumId = albumRemoteId?.toLongOrNull() ?: 0L
                }
                Kind.QISHUI, Kind.BODIAN, Kind.KUWO -> {
                    val prefix = when (kind) {
                        Kind.QISHUI -> "aura://catalog/qishui/"
                        Kind.BODIAN -> "aura://catalog/bodian/"
                        else -> "aura://catalog/kuwo/"
                    }
                    rawId = url.removePrefix(prefix).trim('/').substringBefore('/')
                    if (rawId.isEmpty() || rawId.contains(":")) rawId = key.substringAfterLast(':')
                    numericId = rawId.substringBefore(':').toLongOrNull() ?: 0L
                }
                Kind.QQ -> {
                    mid = url.substringAfter("aura://qqmusic/", "").trim('/').substringBefore('/')
                    if (mid.isEmpty() || mid.contains(":")) mid = key.removePrefix("cloud:qq:")
                    rawId = mid
                }
            }
            if (rawId.isBlank() && numericId <= 0L && hash.isBlank()) return null
            return TrackSpec(kind, rawId, numericId, hash, mid, albumId, regularKugou)
        }
    }

    private val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private var active: Track? = null
    private val lastReportAt = ConcurrentHashMap<String, Long>()
    private val startReportedAt = ConcurrentHashMap<String, Long>()
    private val qqNumericIds = ConcurrentHashMap<String, Long>()
    private val qqRecentAt = ConcurrentHashMap<String, Long>()

    fun syncInitial(player: Player) {
        active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
        if (player.isPlaying) updatePlayingState(player)
    }

    fun onAutoTransition(player: Player) {
        flushCurrent(Reason.FINISHED, completed = true)
        active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
        updatePlayingState(player)
    }

    fun onMediaItemTransition(player: Player) {
        val nextKey = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)?.key
        val current = active
        if (current != null && current.key == nextKey && !current.reported) {
            updatePlayingState(player)
            return
        }
        flushCurrent(Reason.NEXT, completed = false)
        active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
        updatePlayingState(player)
    }

    fun onPlaybackStateChanged(player: Player) {
        if (player.playbackState == Player.STATE_ENDED) {
            flushCurrent(Reason.FINISHED, completed = true)
        } else {
            updatePlayingState(player)
        }
    }

    fun onTick(player: Player) {
        val current = active
        val currentKey = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)?.key
        if (current == null && currentKey != null) {
            active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
            updatePlayingState(player)
            return
        }
        if (current != null && current.key != currentKey) {
            flushCurrent(Reason.NEXT, completed = false)
            active = extractTrack(player.currentMediaItem, player.duration, player.isPlaying)
            updatePlayingState(player)
            return
        }
        updatePlayingState(player)
    }

    fun flushOnStop() {
        flushCurrent(Reason.PAUSE, completed = false)
    }

    private fun updatePlayingState(player: Player) {
        val session = active ?: return
        if (player.duration > 0L && session.durationMs <= 0L) session.durationMs = player.duration
        val now = SystemClock.elapsedRealtime()
        if (player.isPlaying) {
            if (session.playingSinceElapsedMs == 0L) session.playingSinceElapsedMs = now
            // Always try the start report, including tracks started by a transition while the
            // player was already playing (extractTrack pre-fills playingSinceElapsedMs there).
            maybeReportStart(session)
            // Immediate history writeback for every platform while the track is still playing
            // (user stays on the same song / locks screen), with no 30s listening threshold.
            if (!session.reported) {
                val rawPlayedSec = ((session.accumulatedPlayMs +
                    (now - session.playingSinceElapsedMs).coerceAtLeast(0L)) / 1000L).toInt()
                val totalSec = (session.durationMs / 1000L).toInt().coerceAtLeast(0)
                val playedSec = if (totalSec > 0) rawPlayedSec.coerceAtMost(totalSec) else rawPlayedSec
                if (NeteaseScrobbleTracker.isQualifiedListen(playedSec, totalSec, false)) {
                    flushCurrent(Reason.THRESHOLD, completed = false)
                }
            }
        } else if (session.playingSinceElapsedMs > 0L) {
            session.accumulatedPlayMs += (now - session.playingSinceElapsedMs).coerceAtLeast(0L)
            session.playingSinceElapsedMs = 0L
        }
    }

    private fun settingsAllow(kind: Kind, regularKugou: Boolean = false): Boolean {
        val settings = app.settings.value
        if (settings.cloudDisabled) return false
        return when (kind) {
            Kind.QISHUI -> settings.sodaScrobbleEnabled
            Kind.BODIAN -> settings.bodianScrobbleEnabled
            Kind.QQ -> settings.qqScrobbleEnabled
            Kind.KUGOU -> if (regularKugou) settings.kugouAppScrobbleEnabled else settings.kugouScrobbleEnabled
            Kind.KUWO -> settings.kuwoScrobbleEnabled
        }
    }

    /** 开播打点（QQ：最近播放 + SDK；汽水：最近播放 + action + audio_play），每首歌只触发一次。 */
    private fun maybeReportStart(session: Track) {
        if (session.startReported) return
        session.startReported = true
        if (!settingsAllow(session.kind, session.regularKugou)) return
        if (session.kind != Kind.QQ && session.kind != Kind.QISHUI) return
        val now = System.currentTimeMillis()
        if (startReportedAt[session.key]?.let { now - it < COOLDOWN_MS } == true) return
        startReportedAt[session.key] = now
        trimMap(startReportedAt, now)
        reportScope.launch {
            gate.withLock {
                runCatching { reportStart(session) }.onFailure { Log.w(TAG, "start report failed ${session.kind}" + " " + btm.m.auraplayer.data.DiagnosticPrivacy.scrub(it.stackTraceToString())) }
            }
        }
    }

    private suspend fun reportStart(session: Track) {
        when (session.kind) {
            Kind.QQ -> {
                if (app.qqCookie.isBlank()) return
                val api = app.qq
                val songId = resolveQqNumericId(session.mid)
                if (songId <= 0L) return
                val startedAtSec = session.startedAtMs / 1000L
                val recentOk = runCatching { api.qqReportPlayRecently(songId, session.mid, startedAtSec) }.getOrDefault(false)
                if (recentOk) qqRecentAt[session.key] = System.currentTimeMillis()
                val uin = app.qq.userUin().ifBlank { QqSession(app.qqCookie).uin() }.ifBlank { "0" }
                val traceId = System.currentTimeMillis().toString() + (100000000 + Random.nextInt(900000000)).toString()
                runCatching { api.qqReportPlaySdk(songId, uin, traceId) }
            }
            Kind.QISHUI -> {
                val songId = session.rawId
                if (songId.isBlank()) return
                val deviceId = sodaDeviceId()
                val cookie = runCatching { catalogVault(app, QS).read() }.getOrDefault("")
                if (cookie.isNotBlank()) {
                    runCatching { SodaClient.reportRecentlyPlayed(cookie, deviceId, songId) }
                    runCatching { SodaClient.actionPlay(cookie, deviceId, songId) }
                }
                val events = JSONArray().put(SodaClient.sodaPlayEvent(songId))
                runCatching { SodaClient.sendSodaApplog(deviceId, sodaUserId(), true, events) }
            }
            else -> Unit
        }
    }

    private fun flushCurrent(reason: Reason, completed: Boolean) {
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
        if (!NeteaseScrobbleTracker.isQualifiedListen(playedSec, totalSec, completed)) return
        session.reported = true
        if (!settingsAllow(session.kind, session.regularKugou)) return
        val wall = System.currentTimeMillis()
        if (lastReportAt[session.key]?.let { wall - it < COOLDOWN_MS } == true) return
        lastReportAt[session.key] = wall
        trimMap(lastReportAt, wall)
        val playedMs = playedSec * 1000L
        val durationMs = if (session.durationMs > 0L) session.durationMs else playedMs
        AppJournal.activity("SCROBBLE", "${session.kind.wire} | ${reason.wire} | ${playedSec}s | ${session.title.take(60)}")
        reportScope.launch {
            gate.withLock {
                runCatching { report(session, reason, playedSec, playedMs, durationMs) }
                    .onSuccess { AppJournal.activity("SCROBBLE_DONE", "${session.kind.wire} | ok | ${session.title.take(60)}") }
                    .onFailure {
                        AppJournal.activity("SCROBBLE_FAILED", "${session.kind.wire} | ${it.javaClass.simpleName}")
                        Log.w(TAG, "report failed ${session.kind}" + " " + btm.m.auraplayer.data.DiagnosticPrivacy.scrub(it.stackTraceToString()))
                    }
            }
        }
    }

    private suspend fun report(session: Track, reason: Reason, playedSec: Int, playedMs: Long, durationMs: Long) {
        when (session.kind) {
            Kind.KUWO -> {
                val cookie = runCatching { catalogVault(app, KW).read() }.getOrDefault("")
                if (cookie.isBlank()) throw java.io.IOException("KUWO_NOT_LOGGED_IN")
                if (!KuwoClient.reportPlay(cookie, session.rawId, (durationMs / 1000L).toInt(), playedSec, session.title)) {
                    throw java.io.IOException("KUWO_REPORT_REJECTED")
                }
            }
            Kind.BODIAN -> {
                val cookie = runCatching { catalogVault(app, BD).read() }.getOrDefault("")
                if (cookie.isBlank()) return
                BodianClient.reportHistory(app, cookie, session.rawId)
            }
            Kind.QISHUI -> {
                val songId = session.rawId
                if (songId.isBlank()) return
                val events = SodaClient.sodaEndEvents(songId, reason.wire, playedMs, durationMs)
                SodaClient.sendSodaApplog(sodaDeviceId(), sodaUserId(), false, events)
            }
            Kind.QQ -> {
                if (app.qqCookie.isBlank()) return
                val api = app.qq
                val songId = resolveQqNumericId(session.mid)
                if (songId <= 0L) return
                val nowWall = System.currentTimeMillis()
                val recentOk = if (nowWall - (qqRecentAt[session.key] ?: 0L) < COOLDOWN_MS) {
                    true
                } else {
                    runCatching { api.qqReportPlayRecently(songId, session.mid, nowWall / 1000L) }.getOrDefault(false)
                        .also { if (it) qqRecentAt[session.key] = nowWall }
                }
                val uin = app.qq.userUin().ifBlank { QqSession(app.qqCookie).uin() }.ifBlank { "0" }
                runCatching {
                    api.qqReportPlayWeb(songId, playedSec.toLong(), session.startedAtMs / 1000L, uin, reportGuid())
                }
                if (!recentOk) throw java.io.IOException("QQ_RECENT_PLAY_REJECTED")
            }
            Kind.KUGOU -> {
                val provider = if (session.regularKugou) KG_APP else KG
                val cookie = runCatching { catalogVault(app, provider).read() }.getOrDefault("")
                if (cookie.isBlank()) return
                val bridge = app.concept
                if (!bridge.hasSession(cookie)) return
                var mix = session.numericId
                if (mix <= 0L && session.hash.isNotBlank()) {
                    val meta = bridge.resolveMixMeta(session.hash, session.albumId)
                    mix = meta.first
                }
                if (mix <= 0L) throw java.io.IOException("KUGOU_MIX_ID_MISSING")
                val result = bridge.reportPlay(cookie, mix, System.currentTimeMillis() / 1000L, session.regularKugou)
                if (!result.ok) throw java.io.IOException(result.message.ifBlank { "KUGOU_HISTORY_REJECTED" })
            }
        }
    }

    private suspend fun resolveQqNumericId(mid: String): Long {
        val clean = mid.trim()
        if (clean.isEmpty()) return 0L
        clean.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        qqNumericIds[clean]?.let { return it }
        val id = runCatching { app.qq.qqNumericSongId(clean) }.getOrDefault(0L)
        if (id > 0L) qqNumericIds[clean] = id
        return id
    }

    private fun sodaDeviceId(): String {
        val prefs = CatalogClient.prefs(app)
        val saved = prefs.getString("qs.devid", "").orEmpty()
        if (saved.length == 16) return saved
        val random = (1 + Random.nextInt(9)).toString() + (1..15).joinToString("") { Random.nextInt(10).toString() }
        prefs.edit().putString("qs.devid", random).apply()
        return random
    }

    private fun sodaUserId(): String = runCatching {
        app.history.mediaOwner?.get()?.sodaAccount?.profile?.id.orEmpty()
    }.getOrDefault("")

    private fun reportGuid(): String {
        val prefs = CatalogClient.prefs(app)
        val saved = prefs.getString("qq.playReportGuid", "").orEmpty()
        if (saved.length >= 16) return saved
        val bytes = ByteArray(16).also { Random.nextBytes(it) }
        val guid = bytes.joinToString("") { String.format(java.util.Locale.US, "%02x", it) }
        prefs.edit().putString("qq.playReportGuid", guid).apply()
        return guid
    }

    private fun trimMap(map: ConcurrentHashMap<String, Long>, now: Long) {
        if (map.size <= 256) return
        map.entries.removeIf { now - it.value > 30 * 60_000L }
        if (map.size > 256) map.clear()
    }

    private fun extractTrack(item: MediaItem?, playerDurationMs: Long, isPlaying: Boolean): Track? {
        if (item == null) return null
        val key = item.mediaId
        val md = item.mediaMetadata
        val extras = md.extras
        val rawUri = sequenceOf(
            extras?.getString("catalogUri"),
            extras?.getString("restartUri"),
            item.localConfiguration?.uri?.toString(),
        ).mapNotNull { it?.substringBefore('?')?.takeIf(String::isNotBlank) }.firstOrNull().orEmpty()
        val spec = parseTrackSpec(
            key = key,
            provider = extras?.getString("provider").orEmpty(),
            rawUri = rawUri,
            keyAlbumId = extras?.getLong("albumId") ?: 0L,
            albumRemoteId = extras?.getString("albumRemoteId"),
        ) ?: return null
        val durationMs = (md.durationMs ?: 0L).takeIf { it > 0L } ?: playerDurationMs.coerceAtLeast(0L)
        return Track(
            kind = spec.kind,
            regularKugou = spec.regularKugou,
            key = key,
            rawId = spec.rawId,
            numericId = spec.numericId,
            hash = spec.hash,
            mid = spec.mid,
            albumId = spec.albumId,
            title = md.title?.toString().orEmpty(),
            artist = md.artist?.toString().orEmpty(),
            durationMs = durationMs,
            playingSinceElapsedMs = if (isPlaying) SystemClock.elapsedRealtime() else 0L,
        )
    }
}

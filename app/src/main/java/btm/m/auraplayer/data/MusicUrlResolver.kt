// Ported from CyShineMusic lib/core/music_sources/music_url_resolver.dart (LocalMusicUrlResolver.useFirstAvailable).
package btm.m.auraplayer.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal class MusicUrlResolver(context: Context) {
    private val app = context.applicationContext
    private val controller = MusicSourceController.get(app)

    private suspend fun readScript(record: MusicSourceRecord): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val script = controller.store.readScript(record.id)
        if (FusionScript.isWanTemplateId(record.id)) {
            val key = SecureSession(app, "choravia.wan.v1", "choravia.wan.v1").read()
            if (key.isNotEmpty()) return@withContext FusionScript.injectWanKey(script, key)
        }
        script
    }

    /**
     * Enabled-order priority, platform support filter, nearest declared tier fallback.
     * [use] is invoked inside the same attempt; consumer failures can trigger fallback.
     */
    suspend fun useFirstAvailable(
        musicInfo: JSONObject,
        recordingKey: String,
        platform: SourcePlatform,
        quality: MusicQuality,
        budgetMs: Long,
        onlySourceId: String? = null,
        alternateTier: Boolean = false,
        exactTier: Boolean = false,
        preload: Boolean = false,
        include24: Boolean = false,
        excludedSourceIds: Set<String> = emptySet(),
        shouldFallbackOnConsumerError: ((Throwable) -> Boolean)? = null,
        onAttempt: (() -> Unit)? = null,
        use: suspend (MusicSourceRecord, ResolvedMusicUrl) -> FusionScript.PlaybackMatch,
    ): MusicSourceFallbackResult<FusionScript.PlaybackMatch> {
        val sourceState = controller.state()
        if (sourceState.enabledRecords.isEmpty()) throw MusicSourceRuntimeException("请先在设置中导入并启用音源")
        val ready = FusionScript.sources(app).filter { it.ready }.mapTo(hashSetOf()) { it.key }
        val supported = sourceState.enabledFor(platform).filter {
            it.id in ready && it.id !in excludedSourceIds && (onlySourceId == null || it.id == onlySourceId)
        }
        if (supported.isEmpty()) {
            throw MusicSourceRuntimeException(if (onlySourceId != null) "所选音源未启用或不支持${platform.label}" else "已启用的音源均不支持${platform.label}")
        }
        val failures = mutableListOf<MusicSourceAttemptFailure>()
        val cap = if (NetworkTrafficPolicy.isMetered(app)) btm.m.auraplayer.playback.PlaybackPreferences(app).cellularQuality?.ordinal else null
        val scripts = mutableMapOf<String, String>()
        val wanted = SourceQuality.codeRank(quality.code) ?: 0
        val speed = !exactTier && ListeningGoal.get(app)==ListeningGoal.SPEED
        var best: MusicSourceFallbackResult<FusionScript.PlaybackMatch>? = null
        var gap = Int.MAX_VALUE
        val attemptedSourceIds = mutableListOf<String>()
        val attemptedUrls = hashSetOf<Triple<String,String,Map<String,String>>>()
        val unavailable = hashSetOf<String>()
        val started = android.os.SystemClock.elapsedRealtime()
        var finished = false
        val completed = withTimeoutOrNull(budgetMs) {
            var refineUntil = Long.MAX_VALUE
            for ((index, source) in supported.withIndex()) {
                val remainingSources = supported.size - index
                val startSource = android.os.SystemClock.elapsedRealtime()
                val sourceLimit = startSource + sourceWindowMs(started + budgetMs - startSource, remainingSources)
                val qualityCandidates = PlaybackSelection.playbackCodes(quality, source.qualitiesFor(platform),
                    exactTier, alternateTier, cap, include24)
                for ((codeIndex, resolvedQuality) in qualityCandidates.withIndex()) {
                    val rank = SourceQuality.codeRank(resolvedQuality.code) ?: continue
                    if (kotlin.math.abs(wanted - rank) >= gap) continue
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (source.id in unavailable) continue
                    val route=SourceHealth.Route(source.id,platform.code,resolvedQuality.code)
                    if(SourceHealth.live.recentlyInvalid(route,recordingKey)) {
                        MusicSourceLog.resolve("held src=${source.id.take(12)} platform=${platform.code} tier=${resolvedQuality.code} reason=recording_sample")
                        failures.add(MusicSourceAttemptFailure(source,resolvedQuality,MusicSourceRuntimeException("刚刚返回的该版本音频不可用")))
                        continue
                    }
                    val held=SourceHealth.live.blocked(route)
                    if (held!=null) {
                        MusicSourceLog.resolve("held src=${source.id.take(12)} platform=${platform.code} tier=${resolvedQuality.code} reason=$held")
                        failures.add(MusicSourceAttemptFailure(source,resolvedQuality,MusicSourceRuntimeException(held.label)))
                        if (held==SourceHealth.Problem.KEY) break
                        continue
                    }
                    attemptedSourceIds.add(source.id)
                    var consumerStarted = false
                    var attemptMs = 0L
                    try {
                        val script = scripts.getOrPut(source.id) { readScript(source) }
                        val remaining = minOf(refineUntil,sourceLimit) - android.os.SystemClock.elapsedRealtime()
                        if (remaining <= 0L) {
                            if (best != null) return@withTimeoutOrNull best
                            failures.add(MusicSourceAttemptFailure(source, resolvedQuality, MusicSourceRuntimeException("音源响应超时")))
                            break
                        }
                        val shareLossless = exactTier && include24 && codeIndex < qualityCandidates.lastIndex
                        attemptMs = when {
                            shareLossless -> PlaybackSelection.encodingWindow(remaining,qualityCandidates.size-codeIndex)
                            supported.size > 1 -> minOf(remaining,4100L)
                            qualityCandidates.size > 1 && attemptedSourceIds.size == 1 && remaining > 3300L ->
                                minOf(remaining, (budgetMs*3/5).coerceIn(2300L,7800L))
                            else -> remaining
                        }
                        val url = withTimeoutOrNull(attemptMs) {
                            if (source.capabilitiesVersion < kMusicSourceCapabilitiesVersion) {
                                val validated = controller.ensureValidated(source)
                                if (validated.lastError != null || validated.capabilities.isEmpty()) {
                                    unavailable.add(source.id)
                                    throw MusicSourceRuntimeException(validated.lastError ?: "未取得有效平台声明")
                                }
                            }
                            onAttempt?.invoke()
                            controller.playbackFor(source.id).resolveWithSource(
                            record = source,
                            script = script,
                            musicInfo = JSONObject(musicInfo.toString()).put("requestedQuality",resolvedQuality.code),
                            sourceCode = platformCodeForSong(musicInfo, platform),
                            quality = resolvedQuality,
                            )
                        } ?: throw MusicSourceRuntimeException("单个音源响应超时")
                        if (!attemptedUrls.add(Triple(source.id,url.url,url.headers))) continue
                        consumerStarted = true
                        val value = when {
                            shareLossless -> {
                                val left = sourceLimit - android.os.SystemClock.elapsedRealtime()
                                val readMs = PlaybackSelection.encodingWindow(left,qualityCandidates.size-codeIndex)
                                withTimeoutOrNull(readMs) { use(source,url) }
                                    ?: throw MusicSourceRuntimeException("该档位音频验证超时")
                            }
                            best == null -> use(source,url)
                            else -> withTimeoutOrNull(refineUntil-android.os.SystemClock.elapsedRealtime()) { use(source,url) }
                                ?: return@withTimeoutOrNull best
                        }
                        if (cap != null && (value.measuredRank ?: value.rank) > cap) continue
                        if(exactTier && value.rank!=wanted && value.measuredRank == null) {
                            failures.add(MusicSourceAttemptFailure(source,resolvedQuality,MusicSourceRuntimeException("音源返回的音质与目标档不符")))
                            continue
                        }
                        // A switch has already checked the measured file against the requested tier.
                        val distance = if (exactTier && value.measuredRank != null) 0 else kotlin.math.abs(value.rank - wanted)
                        if (distance >= gap) continue
                        gap = distance
                        best = MusicSourceFallbackResult(source, value, attemptedSourceIds.toList())
                        if (distance > 0 && !speed) {
                            refineUntil = minOf(refineUntil, android.os.SystemClock.elapsedRealtime()+1800L)
                            MusicSourceLog.resolve("reserve source="+source.id+" target="+quality.code+" declaredRank="+value.rank)
                            continue
                        }
                        MusicSourceLog.fallback("address source=${source.name} id=${source.id} quality=${resolvedQuality.code} reported=${url.reported?.code ?: "unknown"} measured=${value.measuredRank ?: "unknown"} attempts=${failures.size + 1}")
                        return@withTimeoutOrNull best
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        if (consumerStarted && shouldFallbackOnConsumerError?.invoke(error) == false) throw error
                        if (!consumerStarted) {
                            SourceHealth.classify(error.message.orEmpty())?.let { issue ->
                                if (PlaybackSelection.penalize(issue,preload,attemptMs)) SourceHealth.live.fail(route,issue)
                                else MusicSourceLog.resolve("budget exhausted src=${source.id.take(12)} platform=${platform.code} preload=$preload budgetMs=$attemptMs")
                                if (issue != SourceHealth.Problem.MAINTENANCE &&
                                    !(exactTier && include24 && issue == SourceHealth.Problem.TIMEOUT)) unavailable.add(source.id)
                            }
                        }
                        failures.add(MusicSourceAttemptFailure(source, resolvedQuality, error))
                        MusicSourceLog.fallback("attempt failed source=${source.name} id=${source.id} quality=${resolvedQuality.code} song=${musicInfo.optString("name").take(60)} error=${error.message?.take(160)}")
                    }
                }
                if (best != null) return@withTimeoutOrNull best
            }
            finished = true
            best
        }
        val selected = completed ?: best ?: throw MusicSourceFallbackException(failures,finished)
        if (controller.state().enabledIds != sourceState.enabledIds ||
            controller.state().enabledRecords.none { it.runtimeKey == selected.source.runtimeKey } ||
            (selected.value.expiresAt > 0 && selected.value.expiresAt <= System.currentTimeMillis()))
            throw MusicSourceFallbackException(failures)
        return selected
    }

    private fun platformCodeForSong(musicInfo: JSONObject, platform: SourcePlatform): String {
        val embedded = musicInfo.optString("source", "")
        if (embedded in listOf("kw", "kg", "tx", "wy", "mg", "qs")) return embedded
        return platform.code
    }

    /** Network-free verify matching a specific source and quality list. */
    suspend fun probeCapabilities(record: MusicSourceRecord, script: String): Map<SourcePlatform, List<MusicQuality>> =
        controller.runtime.load(record, script)
}

/** Query metadata for the LX musicInfo JSON shape (flat + nested meta like CyShine toOldMusicInfoJson). */
internal object MusicSourceInput {
    fun build(song: Song, quality: MusicQuality? = null, mediaMid: String = ""): JSONObject {
        val provider = when {
            song.isQq -> "tx"
            song.netease -> "wy"
            song.provider == KG || song.provider == KG_APP -> "kg"
            song.provider == KW -> "kw"
            song.provider == QS -> "qs"
            else -> ""
        }
        val id = when {
            song.isQq || song.provider == QS -> song.uri.substringBefore('?').substringAfterLast('/').ifBlank { song.id.toString() }
            else -> song.id.toString()
        }
        val hash = if (song.provider == KG || song.provider == KG_APP) song.uri.substringBefore('?').substringAfterLast('/') else ""
        val interval = String.format(java.util.Locale.ROOT, "%02d:%02d", song.duration / 60000, song.duration / 1000 % 60)
        val numeric = if (song.isQq && song.id > 0) song.id.toString() else id
        val meta = JSONObject()
            .put("songId", numeric).put("songmid", id).put("albumName", song.album)
            .put("albumId", song.albumRemoteId.ifBlank { song.albumId.toString() })
            .put("interval", interval).put("name", song.title).put("singer", song.artist)
        if (hash.isNotEmpty()) meta.put("hash", hash)
        val input = JSONObject()
            .put("name", song.title).put("singer", song.artist).put("source", provider)
            .put("songmid", id).put("interval", interval)
            .put("albumName", song.album).put("albumId", song.albumRemoteId.ifBlank { song.albumId.toString() })
            .put("img", song.artwork)
            .put("strMediaMid", if (song.isQq) mediaMid.ifBlank { id } else "")
            .put("songId", numeric).put("albumMid", if(song.isQq) song.albumRemoteId else "").put("copyrightId", "")
            .put("lrcUrl", "").put("mrcUrl", "").put("trcUrl", "")
            .put("id", id).put("title", song.title).put("artist", song.artist)
            .put("album", song.album).put("duration", song.duration / 1000.0)
            .put("mid", id).put("songid", numeric).put("musicId", id).put("songName", song.title)
            .put("author", song.artist).put("meta", meta)
            .put("types", JSONArray()).put("_types", JSONObject()).put("typeUrl", JSONObject())
        if (song.provider == KW) input.put("rid", id).put("musicrid", "MUSIC_$id")
        if (song.isQq) {
            meta.put("albumMid", song.albumRemoteId).put("strMediaMid", mediaMid.ifBlank { id })
            input.put("media_mid",mediaMid.ifBlank { id })
        }
        if (hash.isNotEmpty()) {
            val albumAudioId = song.uri.substringBefore('?').substringBeforeLast('/').substringAfterLast('/').toLongOrNull()
            input.put("FileHash", hash).put("hash",hash).put("fileHash",hash)
            if (albumAudioId != null && albumAudioId > 0)
                input.put("album_audio_id",albumAudioId).put("mixsongid",albumAudioId)
        }
        if (quality != null) input.put("requestedQuality", quality.code)
        return input
    }
}

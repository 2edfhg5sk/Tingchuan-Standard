package btm.m.auraplayer.data

import androidx.media3.common.PlaybackException as E
import androidx.media3.common.util.StuckPlayerException as Stuck

internal class CatalogNoStream(val denied: Boolean = false) : java.io.IOException("CATALOG_NO_STREAM")

internal fun definitiveMiss(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(8).any {
        it is CatalogNoStream || (it is java.io.IOException && it.message == "UNAVAILABLE_SONG")
    }

internal fun needsCatalogAlternative(
    vip: Boolean, member: Boolean, noStream: Boolean, trial: Boolean, provider: String = ""
): Boolean = (noStream || trial) && ((vip && !member) || provider == BD || provider == QS)

internal fun Throwable.catalogFailure(): CatalogNoStream? =
    generateSequence(this) { it.cause }.take(8).filterIsInstance<CatalogNoStream>().firstOrNull()

/** Only a rejected or unreadable stream can directly count against a source. */
internal enum class PlaybackFault(val title: String, val advice: String, val canMatch: Boolean = false) {
    OUTPUT("音频输出异常", "请检查耳机、蓝牙或系统音频输出后重试。"),
    STALLED("播放进度停滞", "播放器没有继续推进，请检查音频输出或重新连接设备。"),
    TIMEOUT("播放器响应超时", "当前播放已暂停，请稍后重试。"),
    NETWORK("音频连接中断", "请检查网络连接后重试。"),
    DECODER("音频解码器不可用", "请稍后重试，或选择其他音质。"),
    ALTERNATIVES_FAILED("已找到同版歌曲，暂时无法播放", "原平台未提供播放授权，其他来源未能打开完整音频。请检查账号权限和已启用的音源后重试。"),
    CATALOG_REFUSED("平台未提供完整音频", "当前账号未获得这首歌的播放授权。可能与会员、地区或曲目版权有关，未确认具体原因。"),
    PERMISSION("暂时无法播放", "请检查当前账号的播放权限。"),
    LOCAL("无法读取本地音乐", "请检查文件是否存在以及系统的音乐访问权限。"),
    FORMAT("音频格式不可用", "请尝试其他音质或检查文件是否完整。", true),
    CATALOG("平台没有返回可播放音频", "未找到可播放的完整录音，请检查账号权限或更换音质。"),
    STREAM("音频暂时不可用", "请检查网络或音源状态，也可以尝试其他音质。", true),
    PLAYER("播放器发生异常", "请稍后重试。")
}

internal fun playbackFault(code: Int, stuck: Int?, cloud: Boolean, offline: Boolean): PlaybackFault = when {
    code in E.ERROR_CODE_AUDIO_TRACK_INIT_FAILED..E.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED -> PlaybackFault.OUTPUT
    stuck == Stuck.STUCK_PLAYING_NO_PROGRESS || stuck == Stuck.STUCK_PLAYING_NOT_ENDING -> PlaybackFault.STALLED
    code == E.ERROR_CODE_TIMEOUT || stuck != null -> PlaybackFault.TIMEOUT
    code == E.ERROR_CODE_DECODER_INIT_FAILED || code == E.ERROR_CODE_DECODER_QUERY_FAILED ||
        code == E.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> PlaybackFault.DECODER
    code in E.ERROR_CODE_DRM_UNSPECIFIED..E.ERROR_CODE_DRM_LICENSE_EXPIRED ||
        code in E.ERROR_CODE_NOT_AVAILABLE_IN_REGION..E.ERROR_CODE_AUTHENTICATION_EXPIRED ||
        code == E.ERROR_CODE_PERMISSION_DENIED -> PlaybackFault.PERMISSION
    code in E.ERROR_CODE_PARSING_CONTAINER_MALFORMED..E.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
        code in E.ERROR_CODE_DECODING_FAILED..E.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> PlaybackFault.FORMAT
    code == E.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || code == E.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlaybackFault.NETWORK
    !cloud && code in E.ERROR_CODE_IO_UNSPECIFIED..E.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> PlaybackFault.LOCAL
    code == E.ERROR_CODE_IO_NO_PERMISSION || code == E.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> PlaybackFault.PERMISSION
    code in E.ERROR_CODE_IO_UNSPECIFIED..E.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
        if (offline) PlaybackFault.NETWORK else PlaybackFault.STREAM
    else -> PlaybackFault.PLAYER
}

/** A delayed result belongs to one occurrence of one song and one error, even in duplicate queues. */
internal data class PlaybackIssue(val key: String, val index: Int, val timestamp: Long, val fault: PlaybackFault) {
    fun matches(id: String?, slot: Int, occurred: Long?) = key == id && index == slot && timestamp == occurred
}

/** One re-prepare of the same transport, never an authorization or offline retry. */
internal class ConnectionRetry {
    private var used = false
    fun reset() { used = false }
    fun take(fault: PlaybackFault, online: Boolean, requested: Boolean, automatic: Boolean): Boolean {
        if (used || fault != PlaybackFault.NETWORK || !online || !requested || !automatic) return false
        used = true
        return true
    }
}

// Network failures may warrant a different transport, but do not penalize a source.
internal fun PlaybackFault.canChangeTransport(catalogMiss: Boolean) =
    canMatch || this == PlaybackFault.NETWORK || catalogMiss

internal fun shouldMatchPlayback(fault: PlaybackFault, catalogMiss: Boolean, cloud: Boolean,
    online: Boolean, requested: Boolean, enabled: Boolean, attempted: Int): Boolean =
    cloud && online && requested && enabled && attempted < 3 && fault.canChangeTransport(catalogMiss)

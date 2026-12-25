package btm.m.auraplayer.playback

import androidx.media3.common.Player

// Values 3 and 4 belong to the cloud queues. Only Media3 repeat + shuffle are persisted.
internal const val LIST_LOOP = 0
internal const val SHUFFLE = 1
internal const val TRACK_LOOP = 2
internal const val SEQUENTIAL = 5

internal fun queueMode(repeat: Int, shuffled: Boolean): Int = when {
    repeat == Player.REPEAT_MODE_ONE -> TRACK_LOOP
    shuffled -> SHUFFLE
    repeat == Player.REPEAT_MODE_OFF -> SEQUENTIAL
    else -> LIST_LOOP
}

internal fun Player.queueMode() = queueMode(repeatMode, shuffleModeEnabled)

internal enum class QueueBoundary { REPLAY, ADVANCE, END }

/** Manual next uses Media3 navigation, which ignores repeat-one. Only natural endings use this rule. */
internal fun queueBoundary(mode:Int, current:Int, next:Int):QueueBoundary = when {
    current < 0 -> QueueBoundary.END
    mode==TRACK_LOOP -> QueueBoundary.REPLAY
    next<0 -> QueueBoundary.END
    next==current && mode!=SEQUENTIAL -> QueueBoundary.REPLAY
    next==current -> QueueBoundary.END
    else -> QueueBoundary.ADVANCE
}

internal fun Player.boundary()=queueBoundary(queueMode(),currentMediaItemIndex,nextMediaItemIndex)

internal fun modeName(mode:Int) = when(mode) {
    TRACK_LOOP -> "repeat_one"
    LIST_LOOP -> "repeat_all"
    SHUFFLE -> "shuffle"
    SEQUENTIAL -> "sequential"
    else -> "other"
}

internal fun nextQueueMode(mode: Int) = when (mode) {
    LIST_LOOP -> SHUFFLE
    SHUFFLE -> TRACK_LOOP
    TRACK_LOOP -> SEQUENTIAL
    else -> LIST_LOOP
}

internal fun Player.applyQueueMode(mode: Int) {
    shuffleModeEnabled = mode == SHUFFLE
    repeatMode = when (mode) {
        SEQUENTIAL -> Player.REPEAT_MODE_OFF
        TRACK_LOOP -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_ALL
    }
}

// A finished sequential queue will be restored at its first item. Until an active
// receiver reports a position for this item, keep the local position.
internal fun queueResumePosition(ended: Boolean, local: Long, remote: Long?): Long = when {
    ended -> 0L
    remote != null && remote >= 0L -> remote
    else -> local.coerceAtLeast(0L)
}

internal fun localWakeOnly(scheme: String?, authority: String?): Boolean =
    scheme == "file" || scheme == "android.resource" || scheme == "content" && authority == "media"

internal fun Player.replayIndex(): Int = if (queueMode() == SEQUENTIAL) 0 else currentMediaItemIndex

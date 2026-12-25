// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

/** A delayed poll alone is not evidence of an end or interruption. */
internal class DlnaContinuation {
    private var delayedAt = -1L
    private var suspicious = 0
    private var retried = false

    fun gap(now: Long, elapsed: Long) {
        if (elapsed >= 6_000L) delayedAt = now
    }

    fun reset() { delayedAt = -1L; suspicious = 0 }

    // Only a receiver still reporting the exact URL and a stalled clock can be resumed automatically.
    // STOPPED is ambiguous (the user may have stopped it on the speaker), so leave that to them.
    fun recover(now: Long, status: String, sameUri: Boolean, enabled: Boolean, unchangedMs: Long,
                position: Long, duration: Long, relayIdle: Long, disconnectedFor: Long = -1L): Boolean {
        val delayed = delayedAt >= 0 && now - delayedAt in 0..35_000L
        // On wake the renderer normally requests a byte range itself. Give it time to do so.
        val interrupted = disconnectedFor >= 4_500L
        val threshold = if (interrupted) 4_500L else 9_000L
        if (retried || !enabled || !sameUri || disconnectedFor in 0..4499L || (!interrupted && !delayed) ||
            status != "PLAYING" || unchangedMs < threshold || relayIdle < minOf(threshold,8_000L) ||
            position < 1_000L || duration <= position + 6_000L) {
            suspicious = 0
            return false
        }
        if (++suspicious < (if (interrupted) 2 else 3)) return false
        retried = true
        return true
    }
}

internal fun nextCastSlot(mode: Int, current: Int, next: Int, allow: Boolean): Int? {
    if (!allow) return null
    return when (queueBoundary(mode, current, next)) {
        QueueBoundary.END -> null
        QueueBoundary.REPLAY -> current
        QueueBoundary.ADVANCE -> next
    }
}

internal fun isWaveContainer(container: String?, fileName: String?) =
    localCastMime(container, fileName) == "audio/wav"

internal fun localCastMime(providerType: String?, fileName: String?): String? {
    val mime = providerType?.substringBefore(';')?.trim()?.lowercase()
    return when (mime) {
        "audio/mpeg", "audio/flac", "audio/mp4", "audio/wav", "audio/ogg" -> mime
        "audio/x-flac" -> "audio/flac"
        "audio/x-wav" -> "audio/wav"
        "audio/mp3" -> "audio/mpeg"
        "audio/x-m4a", "audio/m4a", "audio/alac", "audio/x-alac" -> "audio/mp4"
        "audio/adts", "audio/aac", "audio/aacp" -> "audio/aac"
        "audio/aiff", "audio/x-aiff" -> "audio/aiff"
        "audio/wma", "audio/x-ms-wma" -> "audio/x-ms-wma"
        "audio/ape", "audio/x-ape" -> "audio/x-ape"
        "audio/dsf", "audio/x-dsf" -> "audio/x-dsf"
        "audio/dff", "audio/x-dff" -> "audio/x-dff"
        "audio/wavpack", "audio/x-wavpack" -> "audio/x-wavpack"
        "audio/opus", "audio/vorbis" -> "audio/ogg"
        "application/ogg" -> "audio/ogg"
        null, "", "application/octet-stream" -> when (fileName?.substringAfterLast('.', "")?.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "ogg", "oga", "opus" -> "audio/ogg"
            "aac", "adts" -> "audio/aac"
            "aif", "aiff", "aifc" -> "audio/aiff"
            "wma" -> "audio/x-ms-wma"
            "ape" -> "audio/x-ape"
            "dsf" -> "audio/x-dsf"
            "dff" -> "audio/x-dff"
            "wv" -> "audio/x-wavpack"
            "wav" -> "audio/wav"
            else -> null
        }
        else -> null
    }
}

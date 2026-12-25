// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Use declared frame counts from the normal first read. Never open the URL twice or infer
 * duration from file length alone. The player still verifies the selected format when ready. */
internal class PreviewAudio(val expectedMs: Long, val actualMs: Long) : java.io.IOException("SHORT_AUDIO")

internal fun Throwable.previewAudio(): PreviewAudio? =
    generateSequence(this) { it.cause }.take(8).filterIsInstance<PreviewAudio>().firstOrNull()

internal class AudioPrefixDuration private constructor(private val expected: Long) {
    private val prefix = ByteArray(4096)
    private var used = 0
    private var required = 12
    private var identified = false

    /** Returns true after a decision so subsequent reads do not allocate or rescan anything. */
    fun inspect(bytes: ByteArray, offset: Int, count: Int): Boolean {
        if (count <= 0) return count < 0
        val take = minOf(count, prefix.size - used)
        bytes.copyInto(prefix, used, offset, offset + take)
        used += take
        if (used < required) return false
        if (!identified) {
            identified = true
            required = when {
                prefix[0].toInt() == -1 -> 48
                String(prefix, 0, 4, Charsets.US_ASCII) == "fLaC" -> 42
                String(prefix, 0, 3, Charsets.US_ASCII) == "ID3" -> {
                    var size = 0
                    for (i in 6..9) {
                        val digit = prefix[i].toInt()
                        if (digit < 0) return true
                        size = size * 128 + digit
                    }
                    if (size > prefix.size - 58) return true
                    size + 58
                }
                else -> return true
            }
        }
        if (used < required) return false
        val duration = AudioQuality.flacInfo(prefix)?.second ?: SourceRoute.mp3HeaderDuration(prefix) ?: return true
        if (duration in 1000L..(expected * 3 / 4) && wrongRecordingLength(expected, duration))
            throw PreviewAudio(expected, duration)
        return true
    }

    companion object {
        private const val PREFIX = "tc-duration:"
        fun key(track: String, duration: Long): String? = if (duration in 30000L..604800000L && track.startsWith("cloud:"))
            PREFIX + duration + ":" + track else null
        fun owns(key: String?) = key?.startsWith(PREFIX) == true
        fun expected(key: String?): Long = if (key!=null && owns(key)) key.substring(PREFIX.length)
            .substringBefore(':').toLongOrNull()?.takeIf { it in 30000L..604800000L } ?: 0L else 0L
        fun forRead(key: String?, position: Long): AudioPrefixDuration? {
            if (position != 0L || key == null || !owns(key) || !key.substringAfter(PREFIX).substringAfter(':', "").startsWith("cloud:")) return null
            val ms = key.substring(PREFIX.length).substringBefore(':').toLongOrNull() ?: return null
            return if (ms in 30000L..604800000L) AudioPrefixDuration(ms) else null
        }
    }
}

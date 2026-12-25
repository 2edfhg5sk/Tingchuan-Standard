package btm.m.auraplayer.data

import btm.m.auraplayer.playback.AudioDetails
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.StreamInfo

/** Source tiers are requests, never proof of the file's encoding. */
internal object SourceQuality {
    private val lx = mapOf("master" to 9, "atmos" to 7, "atmos_plus" to 6, "192k" to 1, "hires" to 4, "ape" to 3, "wav" to 3, "128k" to 0, "320k" to 2, "flac" to 3, "flac24bit" to 4)
    private val mf = mapOf("low" to -1, "standard" to 0, "high" to 2, "super" to 3)

    fun autoKey(target: StreamQuality, cap: StreamQuality?) =
        "auto:" + target.level + ":" + (cap?.level ?: "follow")

    // Keep the original preference separate from a temporary network ceiling. A response
    // belongs only to the request that was actually sent, even when the two targets coincide.
    data class Automatic(val requested: StreamQuality, val cap: StreamQuality?) {
        val target get() = if (cap != null && requested > cap) cap else requested
        val key get() = autoKey(requested, cap)
    }

    fun codeRank(code: String): Int? = lx[code.lowercase()] ?: mf[code.lowercase()]

    // Compare the returned tier with the preference, not the first tier
    // advertised by a particular script. Treat branded effects as alternatives.
    fun probeGap(target: StreamQuality, actual: Int?): Int =
        if (actual == null) 10 else kotlin.math.abs(DefaultUpgrade.goal(target) - actual)

    fun probeAlternative(target: StreamQuality, code: String?, estimate: Int?, warning: Boolean): Boolean =
        warning || estimate != null || (code != null &&
            (target > StreamQuality.HIRES || codeRank(code) != target.ordinal))

    fun tieRank(wanted: Int, rank: Int) = if (wanted == StreamQuality.HIGHER.ordinal) -rank else rank

    fun choices(target: StreamQuality, musicFree: Boolean, available: List<String>, cap: StreamQuality?): List<String> {
        val tiers = if (musicFree) mf else if (available.isEmpty()) lx.filterKeys { it in setOf("128k","320k","flac","flac24bit") } else lx
        // Branded effects have no equivalent in either source protocol. Prefer plain lossless.
        val rank = if (target <= StreamQuality.HIRES || (!musicFree && available.any { lx[it.lowercase()] == target.ordinal })) target.ordinal else StreamQuality.LOSSLESS.ordinal
        return tiers.keys.filter { code ->
            (available.isEmpty() || available.any { it.equals(code,true) }) && (cap == null || tiers.getValue(code) <= cap.ordinal)
        }.sortedWith(compareBy<String> { kotlin.math.abs(tiers.getValue(it) - rank) }
            .thenBy { tieRank(rank, tiers.getValue(it)) })
    }

    // Prefer closer tiers on otherwise similar sources, but never demote a
    // working near match below every untested source just because of the label.
    fun roundCodes(codes:List<String>, fast:Boolean, source:String, tried:Set<Pair<String,String>>):List<String> =
        codes.filterNot { (source to it) in tried }.let { if(fast) it.take(1) else it }

    fun priorityGap(target: StreamQuality, musicFree: Boolean, levels: List<String>, cap: StreamQuality?): Int {
        val first = choices(target, musicFree, levels, cap).firstOrNull() ?: return 10
        val rank = codeRank(first) ?: return 10
        return kotlin.math.abs(rank - DefaultUpgrade.goal(target)).coerceAtMost(4)
    }

    fun measured(audio: AudioDetails): StreamQuality? = when (audio.codec) {
        "PCM", "WAV", "APE" -> when {
            // 32-bit PCM can be a converted float output. It does not identify source depth.
            audio.bits !in 16..24 || audio.sampleRate<=0 -> null
            audio.bits >= 24 && audio.sampleRate > 48000 -> StreamQuality.HIRES
            else -> StreamQuality.LOSSLESS
        }
        "FLAC", "ALAC" -> if (audio.bits >= 24 && audio.sampleRate > 48000) StreamQuality.HIRES else StreamQuality.LOSSLESS
        "MP3", "AAC", "Opus", "Vorbis" -> when {
            audio.bitrate >= 300000 -> StreamQuality.HIGH
            audio.bitrate >= 160000 -> StreamQuality.HIGHER
            audio.bitrate >= 112000 -> StreamQuality.STANDARD
            else -> null
        }
        else -> null
    }

    // A selected tier or a platform label is not a measurement.
    fun decoded(info: StreamInfo?): StreamQuality? = info?.takeUnless { it.isTrial }?.let {
        measured(AudioDetails(it.codec, it.sampleRate, it.bits, it.bitrate))
    }

    fun stream(audio: AudioDetails) = StreamInfo(measured(audio)?.level.orEmpty(), audio.codec,
        audio.bitrate, audio.sampleRate, audio.bits)

    // Keep numbers attached to their units even in narrow popups or at large font scales.
    private const val space = "\u00a0"
    fun rate(value: Int): String? = value.takeIf { it > 0 }?.let {
        val kb = (it + 500L) / 1000
        if (kb > 0) "$kb$space" + "kb/s" else "$it$space" + "b/s"
    }

    fun specs(audio: AudioDetails): String = buildList {
        if (audio.codec.isNotBlank()) add(audio.codec)
        if (audio.bits > 0) add("${audio.bits}${space}bit")
        if (audio.sampleRate > 0) {
            val hz = audio.sampleRate
            val decimal = (hz % 1000).toString().padStart(3, '0').trimEnd('0')
            val khz = (hz / 1000).toString() + if (decimal.isEmpty()) "" else ".$decimal"
            add("$khz${space}kHz")
        }
        rate(audio.bitrate)?.let { add(it) }
    }.joinToString(" · ")

    fun detail(audio: AudioDetails) = specs(audio).ifBlank { "音质待确认" }

    fun badge(audio: AudioDetails, tier: String?): String =
        listOfNotNull(tier ?: audio.codec.takeIf { it.isNotBlank() }, rate(audio.bitrate)).joinToString(" · ")
}

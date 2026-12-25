// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import btm.m.auraplayer.playback.AudioDetails
import btm.m.auraplayer.playback.CloudQuality
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.StreamQuality.*

/** Playback requests and measured file tiers are deliberately distinct. */
internal object PlaybackSelection {
    fun tierMatches(request: String, offered: String): Boolean =
        AudioQuality.sameTier(request, offered) || (request == "hires" && offered == "flac24bit") ||
            (request == "flac" && (offered == "wav" || offered == "ape"))

    fun sourceTier(level: StreamQuality): MusicQuality? = when (level) {
        STANDARD -> MusicQuality.K128
        HIGHER -> MusicQuality.K192
        HIGH -> MusicQuality.K320
        LOSSLESS -> MusicQuality.FLAC
        HIRES -> MusicQuality.HIRES
        MASTER -> MusicQuality.MASTER
        DOLBY -> MusicQuality.ATMOS
        SURROUND -> MusicQuality.ATMOS_PLUS
        SPATIAL, VIVID -> null // Platform-only effects have no equivalent in the source protocol.
    }

    fun level(quality: MusicQuality): StreamQuality = when (quality) {
        MusicQuality.K128 -> STANDARD
        MusicQuality.K192 -> HIGHER
        MusicQuality.K320 -> HIGH
        MusicQuality.HIRES, MusicQuality.FLAC24BIT -> HIRES
        MusicQuality.ATMOS -> DOLBY
        MusicQuality.ATMOS_PLUS -> SURROUND
        MusicQuality.MASTER -> MASTER
        else -> LOSSLESS
    }

    fun menu(platform: List<CloudQuality>, declared: List<StreamQuality>, current: StreamQuality?,
             explicit24: Boolean = false): List<CloudQuality> {
        val known = platform.associateBy { it.quality }
        val rows = (known.keys + declared + listOfNotNull(current)).sorted().map { level ->
            known[level] ?: CloudQuality(level,AudioDetails(),sourceOption=level in declared)
        }
        return if (!explicit24) rows else
            (rows+CloudQuality(LOSSLESS,AudioDetails(),sourceOption=true,require24Bit=true)).sortedBy { it.quality }
    }

    fun confirmedPass(tier: StreamQuality, measured: Int?) = when {
        measured==null -> false
        tier==HIRES || tier==LOSSLESS -> measured>=tier.ordinal
        else -> true
    }

    fun candidates(request: MusicQuality, offered: List<MusicQuality>, exact: Boolean,
                   alternate: Boolean, cap: Int?): List<MusicQuality> {
        val wanted = level(request)
        return musicSourceQualityFallbacks(request, offered).filter { candidate ->
            val row = level(candidate)
            val same = tierMatches(request.code, candidate.code)
            (offered.isEmpty() || candidate in offered) && (cap == null || row.ordinal <= cap) &&
                (!exact || same) && (!alternate || !same) && (row <= HIRES || row == wanted)
        }.sortedBy { if (it == request) -1 else DefaultUpgrade.distance(level(it).ordinal, wanted) }
    }

    /** A source may offer lossless audio only as a 24-bit or Hi-Res option.
     * A 24-bit / 44.1 kHz FLAC can satisfy ordinary lossless, but is not Hi-Res.
     * This optional playback fallback never changes the requested encoding for downloads. */
    fun playbackCodes(request: MusicQuality, offered: List<MusicQuality>, exact: Boolean,
                      alternate: Boolean, cap: Int?, include24: Boolean): List<MusicQuality> {
        val normal = candidates(request, offered, exact, alternate, cap)
        if (!include24 || request != MusicQuality.FLAC || !exact || alternate ||
            cap != null && cap < HIRES.ordinal) return normal
        return (normal + listOf(MusicQuality.FLAC24BIT, MusicQuality.HIRES).filter { it in offered }).distinct()
    }

    /** Ordinary lossless already tests 24-bit and Hi-Res with the same measured
     * floor inside playbackCodes. Keep a separate Hi-Res pass for a Hi-Res or
     * master target, where its stricter floor actually changes acceptance. */
    fun requestPasses(target: StreamQuality, tiers: List<StreamQuality>): List<StreamQuality> =
        if (target == LOSSLESS && LOSSLESS in tiers) tiers.filterNot { it == HIRES } else tiers

    // Finish the target tier across recordings before spending time on a lower one.
    fun passes(target: StreamQuality, base: Int?, manual: Boolean, rematch: Boolean,
               goal: ListeningGoal, cap: StreamQuality?): List<StreamQuality> {
        if (sourceTier(target) == null || (cap != null && target > cap)) return emptyList()
        if (goal == ListeningGoal.EXACT || (manual && !rematch && target >= LOSSLESS)) return listOf(target)
        if (target > HIRES) {
            // A missing master/effect must not prevent automatic use of a verified lossless
            // recording listed in the manual menu. Never substitute another branded effect.
            if (manual || goal != ListeningGoal.QUALITY) return listOf(target)
            return listOf(target, HIRES, LOSSLESS).filter {
                it == target || (cap == null || it <= cap) && (base == null || it.ordinal > base)
            }
        }
        val tiers = StreamQuality.entries.filter { tier ->
            tier <= HIRES && (cap == null || tier <= cap) &&
                (base == null || DefaultUpgrade.closer(base, tier.ordinal, target, cap))
        }.sortedBy { DefaultUpgrade.distance(it.ordinal, target) }
        return if (!manual && goal == ListeningGoal.QUALITY) requestPasses(target, tiers) else tiers
    }

    /** A successful probe is still provisional. Reuse these rules on Media3's actual format. */
    fun accepts(target: StreamQuality, measured: Int?, base: Int?, manual: Boolean, rematch: Boolean,
                strict: Boolean, cap: StreamQuality?, require24Bit:Boolean=false, bits:Int=0): Boolean {
        if (cap!=null && (target>cap || (require24Bit && cap<HIRES)))return false
        if (measured == null || measured !in 0..HIRES.ordinal || (cap != null && measured > cap.ordinal)) return false
        if (require24Bit) return bits>=24 && measured>=LOSSLESS.ordinal
        if (target > HIRES) {
            // The dedicated request can return an ordinary lossy file. Do not promote it as an effect.
            return sourceTier(target) != null && measured >= LOSSLESS.ordinal && (base == null || measured > base || manual && measured==base)
        }
        if ((strict || (manual && !rematch && target >= LOSSLESS)) && measured < target.ordinal) return false
        if (base == null || base < 0 || rematch) return true
        if (target.ordinal > base && measured >= target.ordinal && measured > base) return true
        return DefaultUpgrade.closer(base, measured, target, cap)
    }

    // Do not allocate all of a multi-platform turn to the first address.
    fun window(remaining: Long, rows: Int): Long = when {
        remaining <= 0L -> 0L
        rows <= 1 -> minOf(remaining, 4800L)
        else -> minOf(remaining, (remaining / rows).coerceIn(2200L, 3800L))
    }

    // A single slow FLAC resolver must leave a usable window for a different
    // declared encoding, without multiplying the caller's deadline.
    fun encodingWindow(remaining:Long, count:Int):Long = when {
        remaining <= 0L -> 0L
        count <= 1 -> remaining
        else -> (remaining / count).coerceIn(950L, 4100L).coerceAtMost(remaining)
    }

    fun penalize(problem: SourceHealth.Problem, preload: Boolean, attemptMs: Long): Boolean =
        problem != SourceHealth.Problem.TIMEOUT || (!preload && attemptMs >= 3000L)
}

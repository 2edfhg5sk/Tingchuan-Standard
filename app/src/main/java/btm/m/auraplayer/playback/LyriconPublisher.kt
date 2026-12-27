// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import btm.m.auraplayer.data.LyriconOptions
import btm.m.auraplayer.data.Song as AuraSong
import btm.m.auraplayer.lyrics.LyricLine
import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song as LyriconSong
import io.github.proify.lyricon.provider.RemotePlayer
import java.util.UUID
import kotlin.math.abs

internal data class LyriconFrame(
    val song: AuraSong?,
    val lyrics: List<LyricLine>,
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val speed: Float,
    val at: Long,
    val options: LyriconOptions,
    val hyperLyrics: Boolean = false,
) {
    val duration get() = durationMs.takeIf { it > 0L } ?: song?.duration?.coerceAtLeast(0L) ?: 0L
    fun position(now: Long): Long {
        val advance = if (playing) ((now - at).coerceAtLeast(0) * speed).toLong() else 0L
        return options.position(positionMs + advance, duration)
    }

    // Media3 can recreate Song on each tick. The repository replaces its line list on edits.
    fun samePayload(other: LyriconFrame): Boolean = song?.key == other.song?.key &&
        song?.title == other.song?.title && song?.artist == other.song?.artist && duration == other.duration &&
        lyrics === other.lyrics && options.syllables == other.options.syllables &&
        options.translation == other.options.translation && options.roma == other.options.roma &&
        options.duet == other.options.duet

    fun payload(): LyriconSong? = song?.let { track ->
        LyriconSong(
            // A local key can contain a content URI or file path. Only send an opaque stable ID.
            id = UUID.nameUUIDFromBytes(track.key.toByteArray()).toString(),
            name = track.title, artist = track.artist, duration = duration,
            lyrics = lyrics.mapNotNull { it.toLyriconLine(options) }.sortedBy { it.begin },
        ).normalize()
    }
}

/** Only one IO coroutine owns this cursor. A fresh connection starts with a fresh cursor. */
internal class LyriconPublisher(private val player: RemotePlayer) {
    private var last: LyriconFrame? = null
    private var legacySong: LyriconSong? = null
    private var sentAt = 0L
    var lineCount = 0
        private set

    fun publish(frame: LyriconFrame, now: Long) {
        val previous = last
        if (frame.song == null) {
            if (previous == null || previous.song != null) clear()
            last = frame
            return
        }
        // The pre-1.4.69 HyperLyrics provider receives an already interpolated position.
        // Compare actual content before resetting the song, even when the list was rebuilt.
        if (frame.hyperLyrics) {
            if (previous == null || !previous.hyperLyrics || !frame.samePayload(previous)) {
                val payload = frame.payload()
                if (previous?.hyperLyrics != true || payload != legacySong) {
                    check(player.setSong(payload))
                    legacySong = payload
                    lineCount = payload?.lyrics?.size ?: 0
                }
                player.setDisplayTranslation(frame.options.translation)
                player.setDisplayRoma(frame.options.roma)
            }
            check(player.setPlaybackState(frame.playing))
            check(player.setPosition(frame.options.position(frame.positionMs, frame.duration)))
            last = frame
            return
        }
        legacySong = null
        val changed = previous == null || previous.hyperLyrics || !frame.samePayload(previous)
        val position = frame.position(now)
        val jump = !changed && (frame.options.offsetMs != previous.options.offsetMs ||
            abs(position - previous.position(now)) > if (previous.playing) 450L else 0L)
        val stateChanged = previous?.playing != frame.playing || previous.speed != frame.speed
        if (!changed && !stateChanged && !jump && (!frame.playing || now - sentAt < 200L)) return
        if (changed) {
            val payload = frame.payload()
            // The bridge reports IPC failure via false. Do not remember a failed delivery as sent.
            check(player.setSong(payload))
            lineCount = payload?.lyrics?.size ?: 0
        }
        if (jump) player.seekTo(position)
        check(player.setPosition(position))
        if (changed || stateChanged) check(player.setPlaybackState(frame.playing))
        if (changed) {
            player.setDisplayTranslation(frame.options.translation)
            player.setDisplayRoma(frame.options.roma)
        }
        last = frame
        sentAt = now
    }

    fun clear() {
        legacySong = null
        player.setPlaybackState(false)
        player.setSong(null)
        lineCount = 0
        last = null
    }
}

private fun LyricLine.toLyriconLine(options: LyriconOptions): RichLyricLine? {
    val beginMs = start.coerceAtLeast(0)
    if (text.isBlank() || end <= beginMs) return null
    val backing = backgroundLine?.takeIf { options.duet && it.text.isNotBlank() }
    return RichLyricLine(
        begin = beginMs.toLong(), end = end.toLong(),
        isAlignedRight = options.duet && isOpposite, text = text,
        words = if (options.syllables) timedWords(beginMs, end) else null,
        secondary = backing?.text,
        secondaryWords = if (options.syllables) backing?.timedWords(beginMs, end) else null,
        translation = translation.takeIf { options.translation },
        roma = roma.takeIf { options.roma },
    )
}

// Damaged syllable boundaries must never truncate the line or split a UTF-16 pair.
private fun LyricLine.timedWords(begin: Int, finish: Int): List<LyricWord>? {
    val starts = syllableStarts ?: return null
    val ends = syllableEnds ?: return null
    val offsets = characterEnds ?: return null
    if (starts.isEmpty() || starts.size != ends.size || starts.size != offsets.size) return null
    val words = ArrayList<LyricWord>(starts.size)
    var previous = 0
    var previousTime = begin
    for (i in starts.indices) {
        val limit = offsets[i]
        val from = starts[i].coerceAtLeast(begin)
        val to = ends[i].coerceAtMost(finish)
        if (limit <= previous || limit > text.length || from < previousTime || from >= to) return null
        if (limit < text.length && text[limit].isLowSurrogate() && text[limit - 1].isHighSurrogate()) return null
        val until = if (i == starts.lastIndex) text.length else limit
        words += LyricWord(begin = from.toLong(), end = to.toLong(), text = text.substring(previous, until))
        previous = limit
        previousTime = from
    }
    return words
}

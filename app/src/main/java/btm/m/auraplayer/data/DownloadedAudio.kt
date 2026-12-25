@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.data

import android.media.MediaMetadataRetriever as Metadata
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.FlacFrameReader
import androidx.media3.extractor.FlacStreamMetadata
import java.io.File
import java.io.RandomAccessFile

internal class VerifiedAudio(val extension: String, val measured: String?, val frameBoundary: Long? = null, val fileBytes: Long = 0L)

/** Explicitly called for newly written, private staging files only. Never edit existing library entries. */
internal fun verifyStagedAudio(file: File, expectedMs: Long, quality: String?, flexible: Boolean): VerifiedAudio {
    val checked = verifyDownloadedAudio(file, expectedMs, quality, flexible)
    val boundary = checked.frameBoundary ?: return checked
    RandomAccessFile(file, "rw").use { out ->
        val total = out.length()
        if (total != checked.fileBytes || boundary !in 42L until total) throw SourceFailure("音频文件在校验后发生变化")
        out.setLength(boundary)
        if (out.length() != boundary) throw SourceFailure("无法保存完整音频帧")
        MusicSourceLog.resolve("download complete FLAC frames bytes=$boundary trailingBytes=" + (total - boundary))
    }
    return VerifiedAudio(checked.extension, checked.measured)
}

/** A valid footer is part of the file. Only a small, unrecognized binary suffix after a
 * structurally parsed and CRC-checked final frame is eligible for staging cleanup. */
internal fun unknownBinarySuffix(data: ByteArray, first: Int): Boolean {
    if (first !in 0 until data.size || data.size - first > 65536) return false
    fun at(index: Int, text: String) = index >= first && index <= data.size - text.length &&
        text.indices.all { data[index + it].toInt() == text[it].code }
    if (listOf("TAG", "ID3", "APETAGEX", "LYRICSBEGIN", "fLaC", "OggS", "RIFF", "FORM", "<?xml")
            .any { at(first, it) }) return false
    if (at(data.size - 128, "TAG") || at(data.size - 32, "APETAGEX") || at(data.size - 10, "3DI") ||
        at(data.size - 9, "LYRICS200") || at(data.size - 9, "LYRICSEND")) return false
    // Err on the side of preserving unknown text, padding and possible concatenated streams.
    var binary = false
    var nonZero = false
    for (i in first until data.size) {
        val octet = data[i].toInt() and 255
        if (octet == 255 && i + 1 < data.size && (data[i + 1].toInt() and 254) == 248) return false
        if (octet != 0) nonZero = true
        if (octet in 0..8 || octet in 14..31 || octet == 255) binary = true
    }
    return binary && nonZero
}

/** Apply the same duration, frame and quality checks before publishing either kind of download. */
internal fun verifyDownloadedAudio(file: File, expectedMs: Long, quality: String?, flexible: Boolean): VerifiedAudio {
    val reader = Metadata()
    try {
        reader.setDataSource(file.path)
        fun value(key: Int) = reader.extractMetadata(key).orEmpty()
        if (value(Metadata.METADATA_KEY_HAS_AUDIO) != "yes" || value(Metadata.METADATA_KEY_HAS_VIDEO) == "yes")
            throw SourceFailure("文件不是独立音频")
        val ext = when (value(Metadata.METADATA_KEY_MIMETYPE).lowercase()) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/x-wav", "audio/wav" -> "wav"
            "audio/aac", "audio/aac-adts" -> "aac"
            else -> throw SourceFailure("无法识别音频格式")
        }
        if (ext == "m4a" && AudioQuality.hasProtectedAudio(file)) {
            MusicSourceLog.resolve("download rejected reason=protected_audio")
            throw SourceFailure("此来源返回受保护的音轨，无法独立离线播放")
        }
        val header = if (ext == "flac") file.inputStream().use { it.readNBytes(42) } else null
        val info = header?.let(AudioQuality::flacInfo)
        var boundary: Long? = null
        if (info != null && !completeFlacTail(file, header) { boundary = it }) throw SourceFailure("FLAC 末帧不完整或采样数不符")
        var duration = info?.second?.takeIf { it > 0 } ?: value(Metadata.METADATA_KEY_DURATION).toLongOrNull() ?: 0L
        val bits = info?.first ?: value(Metadata.METADATA_KEY_BITS_PER_SAMPLE).toIntOrNull() ?: 0
        val rate = (if (ext == "mp3") AudioQuality.measuredMp3Rate(file, duration, rejectBrokenTail = true) { frameMs ->
            if (kotlin.math.abs(duration - frameMs) > maxOf(120L, duration / 100)) duration = frameMs
        } else null) ?: value(Metadata.METADATA_KEY_BITRATE).toLongOrNull()?.takeIf { it > 0 }
            ?: if (ext == "mp3") AudioQuality.fallbackRate(file, duration) else 0L
        AudioQuality.fileIssue(quality, ext, rate, bits, expectedMs, duration, flexible)?.let { throw SourceFailure(it) }
        val detected = AudioQuality.measuredCode(quality, ext, rate, bits)
        MusicSourceLog.resolve("download verified requested=$quality measured=$detected ext=$ext rate=$rate bits=$bits duration=$duration bytes=" + file.length())
        return VerifiedAudio(ext, detected, boundary, file.length())
    } finally { reader.release() }
}

/** STREAMINFO stays unchanged when a transfer ends early. Check the last complete frame
 * against the declared sample count and its FLAC CRC-16, without decoding the entire file. */
internal fun completeFlacTail(file: File, header: ByteArray, extra: (Long) -> Unit = {}): Boolean {
    if (header.size < 42 || AudioQuality.flacInfo(header) == null) return false
    val meta = FlacStreamMetadata(header, 8)
    val size = file.length()
    var endOffset = size
    val bytes = RandomAccessFile(file, "r").use { input ->
        var end = input.length()
        if (end >= 128) {
            input.seek(end - 128)
            if (input.readUnsignedByte() == 84 && input.readUnsignedByte() == 65 && input.readUnsignedByte() == 71) end -= 128
        }
        val limit = if (meta.maxFrameSize > 0) meta.maxFrameSize.coerceIn(65536, 2162688) else 2162688
        endOffset = end
        val n = minOf(end, limit.toLong() + 65536L).toInt()
        input.seek(end - n)
        ByteArray(n).also(input::readFully)
    }
    val frame = ParsableByteArray(bytes)
    val first = FlacFrameReader.SampleNumberHolder()
    var candidates = 0
    for (i in bytes.size - 10 downTo 0) {
        if (bytes[i].toInt() != -1 || bytes[i + 1].toInt() and 0xfe != 0xf8) continue
        val marker = 0xff00 or (bytes[i + 1].toInt() and 0xff)
        val payload: Int
        val count = try {
            frame.setPosition(i)
            if (!FlacFrameReader.checkAndReadFrameHeader(frame, meta, marker, first)) continue
            payload = frame.position
            frame.setPosition(i + 4)
            frame.readUtf8EncodedLong()
            FlacFrameReader.readFrameBlockSizeSamplesFromKey(frame, (bytes[i + 2].toInt() and 0xf0) shr 4)
        } catch (_: RuntimeException) { continue }
        if (count <= 0 || (meta.totalSamples > 0 && first.sampleNumber + count != meta.totalSamples)) continue
        if (++candidates > 4) break
        if (validFlacChecksum(bytes, i, bytes.size)) return true
        // A trailing tag has no fixed length. Only accept it after the exact final sample.
        if (meta.totalSamples <= 0) continue
        val channelAssignment = (bytes[i + 3].toInt() and 0xf0) shr 4
        val end = flacFrameEnd(bytes, payload, count, meta.bitsPerSample, channelAssignment) ?: continue
        if (end < bytes.size && validFlacChecksum(bytes, i, end)) {
            if (endOffset == size && unknownBinarySuffix(bytes, end)) extra(endOffset - (bytes.size - end))
            return true
        }
    }
    return false
}


// FLAC CRC-16 includes the entire frame. Both checksum bytes bring the result to zero.
private fun validFlacChecksum(bytes: ByteArray, start: Int, end: Int): Boolean {
    var crc = 0
    for (index in start until end) {
        crc = crc xor ((bytes[index].toInt() and 255) shl 8)
        repeat(8) { crc = ((crc shl 1) xor if (crc and 0x8000 != 0) 0x8005 else 0) and 0xffff }
    }
    return crc == 0
}

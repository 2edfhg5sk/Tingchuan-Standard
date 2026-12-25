package btm.m.auraplayer.data

/** Locate the checksum immediately after the last subframe (RFC 9639, sections 9.2–9.3).
 * A file may contain tags after that checksum. Do not search for a matching checksum in the tags. */
internal fun flacFrameEnd(bytes: ByteArray, payload: Int, samples: Int, bits: Int, assignment: Int): Int? {
    if (payload !in 1 until bytes.size || samples !in 1..65535 || bits !in 4..32 || assignment !in 0..10) return null
    val input = FlacBits(bytes, payload)
    return try {
        val channels = if (assignment <= 7) assignment + 1 else 2
        repeat(channels) { channel ->
            val side = if (assignment == 9) channel == 0 else assignment >= 8 && channel == 1
            val depth = if (side) bits + 1 else bits
            input.subframe(samples, depth)
        }
        input.footer()
    } catch (_: IllegalArgumentException) { null }
}

private class FlacBits(private val data: ByteArray, start: Int) {
    private var pos = start * 8
    private val limit = (data.size - 2) * 8
    private fun skip(width: Int) {
        require(width >= 0 && pos <= limit - width)
        pos += width
    }
    private fun read(width: Int): Int {
        val at = pos
        skip(width)
        var value = 0
        for (i in at until pos) value = (value shl 1) or ((data[i ushr 3].toInt() ushr (7 - (i and 7))) and 1)
        return value
    }
    private fun unary(): Int {
        val start = pos
        while (pos < limit && data[pos ushr 3].toInt() == 0) skip(8 - (pos and 7))
        while (read(1) == 0) Unit
        return pos - start - 1
    }
    fun subframe(samples: Int, depth: Int) {
        require(read(1) == 0)
        val type = read(6)
        val width = depth - if (read(1) == 0) 0 else unary() + 1
        require(width > 0)
        when (type) {
            0 -> skip(width)
            1 -> skip(samples * width)
            in 8..12, in 32..63 -> {
                val order = if (type < 32) type - 8 else type - 31
                require(order < samples)
                skip(order * width)
                if (type >= 32) {
                    val precision = read(4) + 1
                    require(precision < 16)
                    skip(5 + order * precision)
                }
                val method = read(2)
                require(method <= 1)
                val riceWidth = method + 4
                val partitions = 1 shl read(4)
                require(samples % partitions == 0 && samples / partitions > order)
                repeat(partitions) { index ->
                    val n = samples / partitions - if (index == 0) order else 0
                    val parameter = read(riceWidth)
                    if (parameter == (1 shl riceWidth) - 1) skip(n * read(5))
                    else repeat(n) { unary(); skip(parameter) }
                }
            }
            else -> throw IllegalArgumentException("Invalid FLAC subframe")
        }
    }
    fun footer(): Int {
        require(read((8 - (pos and 7)) and 7) == 0)
        return (pos ushr 3) + 2
    }
}


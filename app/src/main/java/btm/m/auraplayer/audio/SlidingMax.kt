package btm.m.auraplayer.audio

/** O(1) amortized sliding-window maximum over the most recent [window] values. */
internal class SlidingMax(private val window: Int) {
    init { require(window > 0) }
    private val capacity = window + 1
    private val indices = LongArray(capacity)
    private val values = DoubleArray(capacity)
    private var head = 0
    private var count = 0
    private var next = 0L

    fun reset() {
        head = 0
        count = 0
        next = 0L
    }

    fun push(value: Double): Double {
        val cur = next++
        while (count > 0) {
            val last = (head + count - 1) % capacity
            if (values[last] <= value) count-- else break
        }
        val pos = (head + count) % capacity
        indices[pos] = cur
        values[pos] = value
        count++
        while (count > 0 && indices[head] <= cur - window) {
            head = (head + 1) % capacity
            count--
        }
        return values[head]
    }
}

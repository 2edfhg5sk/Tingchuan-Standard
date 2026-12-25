package btm.m.auraplayer.audio

import kotlin.math.*

/** RBJ cookbook filters, transposed direct form II. Independent state for every channel. */
internal class Biquad(b: EqBand, sampleRate: Int, channels: Int) {
    private val z1 = DoubleArray(channels)
    private val z2 = DoubleArray(channels)
    private val b0: Double; private val b1: Double; private val b2: Double
    private val a1: Double; private val a2: Double
    init {
        val w = 2 * PI * b.frequency.coerceAtMost(sampleRate * .45) / sampleRate
        val cs = cos(w); val alpha = sin(w) / (2 * b.q); val a = 10.0.pow(b.gainDb / 40)
        val root = 2 * sqrt(a) * alpha
        val c = when (b.type) {
            FilterType.PEAK -> doubleArrayOf(1 + alpha * a, -2 * cs, 1 - alpha * a, 1 + alpha / a, -2 * cs, 1 - alpha / a)
            FilterType.LOW_SHELF -> doubleArrayOf(a * ((a + 1) - (a - 1) * cs + root), 2 * a * ((a - 1) - (a + 1) * cs), a * ((a + 1) - (a - 1) * cs - root), (a + 1) + (a - 1) * cs + root, -2 * ((a - 1) + (a + 1) * cs), (a + 1) + (a - 1) * cs - root)
            FilterType.HIGH_SHELF -> doubleArrayOf(a * ((a + 1) + (a - 1) * cs + root), -2 * a * ((a - 1) + (a + 1) * cs), a * ((a + 1) + (a - 1) * cs - root), (a + 1) - (a - 1) * cs + root, 2 * ((a - 1) - (a + 1) * cs), (a + 1) - (a - 1) * cs - root)
        }
        b0 = c[0] / c[3]; b1 = c[1] / c[3]; b2 = c[2] / c[3]; a1 = c[4] / c[3]; a2 = c[5] / c[3]
    }
    fun process(x: Double, channel: Int): Double {
        val y = b0 * x + z1[channel]
        z1[channel] = (b1 * x - a1 * y + z2[channel]).let { if (abs(it) < 1e-24) 0.0 else it }
        z2[channel] = (b2 * x - a2 * y).let { if (abs(it) < 1e-24) 0.0 else it }
        return y
    }

    /** Squared magnitude of this exact, sample-rate-clamped filter, without changing state. */
    fun magnitudeSquared(cosW: Double, sinW: Double): Double {
        val cos2W = 2 * cosW * cosW - 1
        val sin2W = 2 * sinW * cosW
        val nr = b0 + b1 * cosW + b2 * cos2W
        val ni = b1 * sinW + b2 * sin2W
        val dr = 1 + a1 * cosW + a2 * cos2W
        val di = a1 * sinW + a2 * sin2W
        return (nr * nr + ni * ni) / max(1e-30, dr * dr + di * di)
    }

    fun responseDb(hz: Double, sampleRate: Int): Double {
        val w = 2 * PI * hz / sampleRate
        return 10 * log10(max(1e-30, magnitudeSquared(cos(w), sin(w))))
    }
}

data class HeadroomBreakdown(
    val preampDb: Double,
    val eqPeakDb: Double,
    val widthReserveDb: Double,
    val safetyMarginDb: Double,
    val totalHeadroomDb: Double,
)

/** Shared read-only response calculations matching [DspEngine] for UI visualization. */
object DspResponseMath {
    const val REFERENCE_SAMPLE_RATE = 48000

    fun logFrequencies(count: Int, minHz: Double = 20.0, maxHz: Double = 20000.0): DoubleArray {
        val n = count.coerceAtLeast(2)
        val span = ln(maxHz / minHz)
        return DoubleArray(n) { i -> minHz * exp(span * i / (n - 1)) }
    }

    fun bandResponseDb(band: EqBand, frequenciesHz: DoubleArray, sampleRate: Int = REFERENCE_SAMPLE_RATE): FloatArray {
        val filter = Biquad(band, sampleRate, 1)
        return FloatArray(frequenciesHz.size) { i -> filter.responseDb(frequenciesHz[i], sampleRate).toFloat() }
    }

    fun combinedResponseDb(bands: List<EqBand>, frequenciesHz: DoubleArray, sampleRate: Int = REFERENCE_SAMPLE_RATE): FloatArray {
        if (bands.isEmpty()) return FloatArray(frequenciesHz.size)
        val filters = bands.map { Biquad(it, sampleRate, 1) }
        return FloatArray(frequenciesHz.size) { i ->
            val w = 2 * PI * frequenciesHz[i] / sampleRate
            val cs = cos(w); val sn = sin(w)
            filters.sumOf { 10 * log10(max(1e-30, it.magnitudeSquared(cs, sn))) }.toFloat()
        }
    }

    fun estimateEqPeakDb(bands: List<EqBand>, sampleRate: Int = REFERENCE_SAMPLE_RATE): Double {
        if (bands.none { it.gainDb != 0.0 }) return 0.0
        val filters = bands.map { Biquad(it, sampleRate, 1) }
        fun responseDb(hz: Double): Double {
            val w = 2 * PI * hz / sampleRate
            val cs = cos(w); val sn = sin(w)
            return filters.sumOf { 10 * log10(max(1e-30, it.magnitudeSquared(cs, sn))) }
        }
        var peak = max(0.0, max(responseDb(0.0), responseDb(sampleRate * .5)))
        val octaves = ln(sampleRate * .5 / 10.0)
        for (i in 0..1024) peak = max(peak, responseDb(10 * exp(octaves * i / 1024)))
        for (band in bands) peak = max(peak, responseDb(band.frequency.coerceAtMost(sampleRate * .45)))
        return peak + .1
    }

    fun headroomBreakdown(config: DspConfig, channels: Int = 2, sampleRate: Int = REFERENCE_SAMPLE_RATE): HeadroomBreakdown {
        if (config.bypass) return HeadroomBreakdown(0.0, 0.0, 0.0, 0.0, 0.0)
        val eqPeakDb = estimateEqPeakDb(config.bands, sampleRate)
        val widthReserveDb = 20 * log10(max(1.0, if (channels == 2) config.width else 1.0))
        val safetyMarginDb = 1.0
        val total = config.preampDb - eqPeakDb - widthReserveDb - safetyMarginDb
        return HeadroomBreakdown(
            preampDb = config.preampDb,
            eqPeakDb = eqPeakDb,
            widthReserveDb = widthReserveDb,
            safetyMarginDb = safetyMarginDb,
            totalHeadroomDb = total,
        )
    }

    fun saturationTransfer(input: Double, saturation: Double): Double {
        if (saturation <= 0.0) return input
        val drive = 1 + 4 * saturation
        return (1 - saturation) * input + saturation * tanh(input * drive) / drive
    }

    fun compressorOutputDb(inputDb: Double, thresholdDb: Double, ratio: Double): Double {
        if (ratio <= 1.0 || inputDb <= thresholdDb) return inputDb
        val reduction = (inputDb - thresholdDb) * (1.0 - 1.0 / ratio)
        return inputDb - reduction
    }
}

/** No sample-rate conversion, delay lines or allocations in the sample loop. Stereo operations
 * only apply to actual stereo, never arbitrarily to surround channel pairs. */
class DspEngine(val config: DspConfig, private val sampleRate: Int, private val channels: Int) : AudioFrameProcessor {
    companion object {
        private const val LIMITER_CEILING = 0.89 // -1.0 dBFS sample peak leaves true-peak margin
    }

    private val filters: Array<Biquad>
    /**
     * Informational peak-budget estimate for UI/diagnostics (combined EQ peak + width + 1 dB).
     * Signal gain is no longer statically reduced by this budget: the active output look-ahead
     * limiter guards peaks dynamically so presets keep their designed loudness.
     */
    val headroomDb: Double
    private val gain: Double
    private val attack: Double
    private val release: Double
    private val limiterAttack: Double
    private val limiterRelease: Double
    private val limiterLookahead: Int
    private val limiterLine: Array<DoubleArray>
    private val limiterPos: IntArray
    private val limiterPeaks: SlidingMax
    private val crossPole: Double
    private val hasCompressor: Boolean
    private val thresholdLinear: Double
    private val compSlope: Double
    private var lowL = 0.0
    private var lowR = 0.0
    private var envelope = 0.0
    private var limiterGain = 1.0
    init {
        config.validate(); require(sampleRate in 8000..384000 && channels in 1..32)
        filters = config.bands.map { Biquad(it, sampleRate, channels) }.toTypedArray()
        // Informational peak budget estimate (combined response + width + 1 dB margin).
        val eqPeakDb = estimateEqPeakDb()
        headroomDb = if (config.bypass) 0.0 else config.preampDb - eqPeakDb -
            20 * log10(max(1.0, if (channels == 2) config.width else 1.0)) - 1.0
        // Loudness-neutral gain staging: only the user preamp applies statically; automatic
        // EQ/width headroom is handled by the transparent look-ahead limiter at the output.
        gain = 10.0.pow(config.preampDb / 20.0)
        attack = exp(-1 / (sampleRate * config.attackMs / 1000))
        release = exp(-1 / (sampleRate * config.releaseMs / 1000))
        limiterLookahead = (sampleRate * 0.003).roundToInt().coerceAtLeast(1)
        limiterAttack = exp(-1.0 / (sampleRate * 0.0008))
        limiterRelease = exp(-1.0 / (sampleRate * 0.12))
        limiterLine = Array(channels) { DoubleArray(limiterLookahead) }
        limiterPos = IntArray(channels)
        limiterPeaks = SlidingMax(limiterLookahead + 1)
        crossPole = exp(-2 * PI * 700 / sampleRate)
        hasCompressor = config.ratio > 1.0
        thresholdLinear = 10.0.pow(config.thresholdDb / 20.0)
        compSlope = 1.0 - 1.0 / config.ratio
    }

    private fun estimateEqPeakDb(): Double {
        if (config.bands.none { it.gainDb != 0.0 }) return 0.0
        fun responseDb(hz: Double): Double {
            val w = 2 * PI * hz / sampleRate
            val cs = cos(w); val sn = sin(w)
            return filters.sumOf { 10 * log10(max(1e-30, it.magnitudeSquared(cs, sn))) }
        }
        var peak = max(0.0, max(responseDb(0.0), responseDb(sampleRate * .5)))
        val octaves = ln(sampleRate * .5 / 10.0)
        for (i in 0..1024) peak = max(peak, responseDb(10 * exp(octaves * i / 1024)))
        for (band in config.bands) peak = max(peak, responseDb(band.frequency.coerceAtMost(sampleRate * .45)))
        return peak + .1
    }
    override fun processFrame(input: DoubleArray, output: DoubleArray) {
        if (config.bypass) { input.copyInto(output, endIndex = channels); return }
        for (ch in 0 until channels) {
            var x = input[ch] * gain
            for (filter in filters) x = filter.process(x, ch)
            if (config.saturation > 0) {
                val drive = 1 + 4 * config.saturation
                x = (1 - config.saturation) * x + config.saturation * tanh(x * drive) / drive
            }
            output[ch] = x
        }
        if (channels == 2) {
            val l = output[0]; val r = output[1]
            lowL = (1 - crossPole) * l + crossPole * lowL
            lowR = (1 - crossPole) * r + crossPole * lowR
            val cf = config.crossfeed
            val left = (l + cf * lowR) / (1 + cf)
            val right = (r + cf * lowL) / (1 + cf)
            val mid = (left + right) * .5
            val side = (left - right) * .5 * config.width
            output[0] = mid + side; output[1] = mid - side
        }
        var peak = 0.0
        for (ch in 0 until channels) peak = max(peak, abs(output[ch]))
        val compressorGain = if (hasCompressor) {
            val pole = if (peak > envelope) attack else release
            envelope = peak + pole * (envelope - peak)
            // Threshold is measured after user preamp/EQ, at the same level users hear.
            if (envelope > thresholdLinear) (thresholdLinear / envelope).pow(compSlope) else 1.0
        } else 1.0
        var drivenPeak = 0.0
        for (ch in 0 until channels) {
            val y = output[ch] * compressorGain
            output[ch] = y
            drivenPeak = max(drivenPeak, abs(y))
        }
        // Transparent look-ahead limiter: the peak window sees the delayed sample plus the
        // following look-ahead samples, so gain is already down before a transient exits the line.
        val windowPeak = limiterPeaks.push(drivenPeak)
        val target = if (windowPeak > LIMITER_CEILING) LIMITER_CEILING / windowPeak else 1.0
        val limiterPole = if (target < limiterGain) limiterAttack else limiterRelease
        limiterGain = target + limiterPole * (limiterGain - target)
        for (ch in 0 until channels) {
            val line = limiterLine[ch]
            val p = limiterPos[ch]
            val delayed = line[p]
            line[p] = output[ch]
            limiterPos[ch] = if (p + 1 >= limiterLookahead) 0 else p + 1
            output[ch] = (delayed * limiterGain).coerceIn(-0.98, 0.98)
        }
    }
}

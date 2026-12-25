package btm.m.auraplayer.audio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Common frame processor used by both the built-in DSP and the reference chains. */
internal interface AudioFrameProcessor {
    fun processFrame(input: DoubleArray, output: DoubleArray)
}

/**
 * Pure Kotlin node-graph engine reproducing the reference effect chains shipped in
 * [ReferencePresets]. Numeric behaviour was derived from black-box measurements;
 * no native library, third-party script or external code is bundled.
 */
internal class ReferenceDspEngine(configJson: String, sampleRate: Int, channels: Int) : AudioFrameProcessor {
    private val sampleRate = sampleRate.coerceIn(8000, 384000)
    private val channels = channels.coerceIn(1, 32)
    private val nodes: List<RefNode> = buildNodes(configJson, this.sampleRate, this.channels)

    fun reset() { nodes.forEach { it.reset() } }

    override fun processFrame(input: DoubleArray, output: DoubleArray) {
        for (ch in 0 until channels) output[ch] = if (ch < input.size && input[ch].isFinite()) input[ch] else 0.0
        for (node in nodes) node.process(output, channels)
        for (ch in 0 until channels) output[ch] = if (output[ch].isFinite()) output[ch].coerceIn(-1.0, 1.0) else 0.0
    }

    private fun buildNodes(json: String, sr: Int, ch: Int): List<RefNode> {
        val list = ArrayList<RefNode>()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return list
        val chains = root.optJSONArray("chains") ?: return list
        for (i in 0 until chains.length()) {
            val chain = chains.optJSONObject(i) ?: continue
            if (!chain.optBoolean("enable", true)) continue
            if (!allowsMode(chain)) continue
            val nodes = chain.optJSONArray("nodes") ?: continue
            for (j in 0 until nodes.length()) {
                val node = nodes.optJSONObject(j) ?: continue
                if (!node.optBoolean("enable", true)) continue
                if (!allowsMode(node)) continue
                list += buildNode(node, sr, ch) ?: continue
            }
        }
        return list
    }

    private fun allowsMode(obj: JSONObject): Boolean {
        val modes = obj.optJSONArray("modes") ?: return true
        if (modes.length() == 0) return true
        for (i in 0 until modes.length()) if (modes.optString(i) == "normal") return true
        return false
    }

    private fun buildNode(node: JSONObject, sr: Int, ch: Int): RefNode? = when (node.optString("type")) {
        "equalizer" -> buildEqualizer(node, sr, ch)
        "gain" -> GainNode(node.optDouble("gain_db", 0.0))
        "stereo_width" -> StereoWidthNode(node, ch)
        "circle_360" -> Circle360Node(
            periodSec = node.optDouble("period", 12.0),
            minDelayMs = node.optDouble("min_delay_time", 0.0),
            sampleRate = sr,
            channels = ch,
            gainDepth = node.optDouble("gain_depth", 0.5),
        )
        "fir_filter" -> FirFilterNode(node.optJSONArray("ir_freq"), ch)
        "fdn_reverb" -> FdnReverbNode(
            rt60 = node.optDouble("rt60", 0.25),
            dryMix = node.optDouble("dry2wet_ratio", 0.0),
            sampleRate = sr,
            channels = ch,
        )
        "env_acoustic" -> EnvAcousticNode(node, sr, ch)
        "drc" -> DrcNode(node, sr)
        "limiter_lookahead_sig" -> LimiterNode(node, sr, ch)
        else -> null
    }

    private fun buildEqualizer(node: JSONObject, sr: Int, ch: Int): RefNode? {
        val presets = node.optJSONArray("presets") ?: return null
        val usePreset = node.optString("use_preset", "custom")
        var params: JSONArray? = null
        for (i in 0 until presets.length()) {
            val p = presets.optJSONObject(i) ?: continue
            if (p.optString("name") == usePreset) { params = p.optJSONArray("band_params"); break }
        }
        if (params == null && presets.length() > 0) params = presets.optJSONObject(0)?.optJSONArray("band_params")
        val bands = ArrayList<RefFilterBand>()
        if (params != null) for (i in 0 until params.length()) {
            val parts = params.optString(i).split(',')
            if (parts.size < 4) continue
            val freq = parts[1].trim().toDoubleOrNull() ?: continue
            val q = parts[2].trim().toDoubleOrNull() ?: continue
            val gain = parts[3].trim().toDoubleOrNull() ?: 0.0
            bands += RefFilterBand(parts[0].trim(), freq, q, gain, sr)
        }
        if (bands.isEmpty()) return null
        return EqualizerNode(bands, ch)
    }
}

// ---------------------------------------------------------------------------

private interface RefNode {
    fun process(frame: DoubleArray, channels: Int)
    fun reset()
}

// ---------------------------------------------------------------------------
// RBJ cookbook biquad (8 filter types)
// ---------------------------------------------------------------------------

private class RefFilterBand(type: String, freq: Double, q: Double, gainDb: Double, sampleRate: Int) {
    private val b0: Double; private val b1: Double; private val b2: Double
    private val a1: Double; private val a2: Double
    private val z1: DoubleArray
    private val z2: DoubleArray

    init {
        val f = if (freq.isFinite()) freq.coerceIn(1.0, sampleRate * 0.45) else 1000.0
        val qq = if (q.isFinite() && q > 0.0) q else 0.707
        val g = if (gainDb.isFinite()) gainDb else 0.0
        val w = 2.0 * kotlin.math.PI * f / sampleRate
        val cs = cos(w)
        val sn = sin(w)
        val alpha = sn / (2.0 * qq)
        val a = 10.0.pow(g / 40.0)
        val root = 2.0 * sqrt(a) * alpha
        val c: DoubleArray = when (type.lowercase()) {
            "peaking", "peak" -> doubleArrayOf(
                1 + alpha * a, -2 * cs, 1 - alpha * a,
                1 + alpha / a, -2 * cs, 1 - alpha / a,
            )
            "lowshelf" -> doubleArrayOf(
                a * ((a + 1) - (a - 1) * cs + root),
                2 * a * ((a - 1) - (a + 1) * cs),
                a * ((a + 1) - (a - 1) * cs - root),
                (a + 1) + (a - 1) * cs + root,
                -2 * ((a - 1) + (a + 1) * cs),
                (a + 1) + (a - 1) * cs - root,
            )
            "highshelf" -> doubleArrayOf(
                a * ((a + 1) + (a - 1) * cs + root),
                -2 * a * ((a - 1) + (a + 1) * cs),
                a * ((a + 1) + (a - 1) * cs - root),
                (a + 1) - (a - 1) * cs + root,
                2 * ((a - 1) - (a + 1) * cs),
                (a + 1) - (a - 1) * cs - root,
            )
            "lowpass" -> doubleArrayOf(
                (1 - cs) * 0.5, 1 - cs, (1 - cs) * 0.5,
                1 + alpha, -2 * cs, 1 - alpha,
            )
            "highpass" -> doubleArrayOf(
                (1 + cs) * 0.5, -(1 + cs), (1 + cs) * 0.5,
                1 + alpha, -2 * cs, 1 - alpha,
            )
            "notch" -> doubleArrayOf(1.0, -2 * cs, 1.0, 1 + alpha, -2 * cs, 1 - alpha)
            "allpass" -> doubleArrayOf(1 - alpha, -2 * cs, 1 + alpha, 1 + alpha, -2 * cs, 1 - alpha)
            "bandpass" -> doubleArrayOf(alpha, 0.0, -alpha, 1 + alpha, -2 * cs, 1 - alpha)
            else -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        }
        b0 = c[0] / c[3]; b1 = c[1] / c[3]; b2 = c[2] / c[3]
        a1 = c[4] / c[3]; a2 = c[5] / c[3]
        // Allocated for the maximum channel count used by the engine; lazy growth keeps memory low.
        z1 = DoubleArray(32); z2 = DoubleArray(32)
    }

    fun reset() { z1.fill(0.0); z2.fill(0.0) }

    fun process(x: Double, ch: Int): Double {
        val y = b0 * x + z1[ch]
        z1[ch] = b1 * x - a1 * y + z2[ch]
        z2[ch] = b2 * x - a2 * y
        if (abs(z1[ch]) < 1e-30) z1[ch] = 0.0
        if (abs(z2[ch]) < 1e-30) z2[ch] = 0.0
        return y
    }
}

private class EqualizerNode(private val bands: List<RefFilterBand>, private val channels: Int) : RefNode {
    // Measured latency: one sample per additional band beyond the first.
    private val latency = (bands.size - 1).coerceAtLeast(0)
    private val delay = Array(channels) { DoubleArray(latency) }
    private val delayPos = IntArray(channels)

    override fun reset() {
        bands.forEach { it.reset() }
        delay.forEach { it.fill(0.0) }
        delayPos.fill(0)
    }

    override fun process(frame: DoubleArray, channels: Int) {
        for (ch in 0 until channels) {
            var x = frame[ch]
            for (b in bands) x = b.process(x, ch)
            if (latency > 0) {
                val line = delay[ch]
                val p = delayPos[ch]
                val out = line[p]
                line[p] = x
                delayPos[ch] = if (p + 1 >= latency) 0 else p + 1
                frame[ch] = out
            } else frame[ch] = x
        }
    }
}

// ---------------------------------------------------------------------------

private class GainNode(gainDb: Double) : RefNode {
    private val gain = 10.0.pow(if (gainDb.isFinite()) gainDb / 20.0 else 0.0)
    override fun reset() {}
    override fun process(frame: DoubleArray, channels: Int) {
        for (ch in 0 until channels) frame[ch] *= gain
    }
}

// ---------------------------------------------------------------------------
// Stereo width: optional M/S width and delayed cross mix
// ---------------------------------------------------------------------------

private class StereoWidthNode(node: JSONObject, private val channels: Int) : RefNode {
    private val msIdle: Boolean
    private val msA: Double
    private val msC: Double

    private val delayK: Double
    private val delaySamples: IntArray
    private val delayLines: Array<DoubleArray>
    private val delayPos: IntArray

    init {
        val ms = node.optJSONObject("ms_crossfeed_params")
        if (ms != null && ms.optBoolean("enable", false)) {
            msIdle = false
            val w = ms.optDouble("width", node.optDouble("width", 1.0))
            val mr = ms.optDouble("mix_ratio", node.optDouble("mix_ratio", 1.0))
            val wp = max(w, 2.0 - w)
            msA = 1.0 + mr * (3.0 - wp) / 2.0
            msC = mr * (w - 1.0) / 2.0
        } else {
            msIdle = true
            msA = 1.0; msC = 0.0
        }
        val dm = node.optJSONObject("delay_mix_params")
        if (dm != null && dm.optBoolean("enable", false) && dm.optDouble("mix_ratio", 1.0) != 1.0) {
            delayK = dm.optDouble("mix_ratio", 1.0) - 1.0
            val point = dm.optJSONArray("point")
            delaySamples = IntArray(channels) { ch ->
                val raw = if (point == null) 0 else if (ch < point.length()) point.optInt(ch, 0) else point.optInt(0, 0)
                raw.coerceIn(0, 16384)
            }
            delayLines = Array(channels) { ch -> DoubleArray(delaySamples[ch] + 1) }
            delayPos = IntArray(channels)
        } else {
            delayK = 0.0
            delaySamples = IntArray(0)
            delayLines = Array(0) { DoubleArray(0) }
            delayPos = IntArray(0)
        }
    }

    override fun reset() {
        delayLines.forEach { it.fill(0.0) }
        delayPos.fill(0)
    }

    override fun process(frame: DoubleArray, channels: Int) {
        // Delayed cross mix uses the values before this sample's update.
        if (delayK != 0.0 && channels >= 2) {
            val l = frame[0]
            val r = frame[1]
            val dL = delaySamples[0]
            val dR = delaySamples[1]
            val lineL = delayLines[0]
            val lineR = delayLines[1]
            val pL = delayPos[0]
            val pR = delayPos[1]
            val pastL = lineL[(pL - dL + lineL.size) % lineL.size]
            val pastR = lineR[(pR - dR + lineR.size) % lineR.size]
            lineL[pL] = l
            lineR[pR] = r
            delayPos[0] = if (pL + 1 >= lineL.size) 0 else pL + 1
            delayPos[1] = if (pR + 1 >= lineR.size) 0 else pR + 1
            // write new frame after computing outputs from the past values
            val newL = l - delayK * pastR
            val newR = r + delayK * pastL
            // The line update above stored the dry input; that is exactly what later taps need.
            frame[0] = newL
            frame[1] = newR
        }
        if (!msIdle) {
            if (channels >= 2) {
                val l = frame[0]; val r = frame[1]
                frame[0] = msA * l - msC * r
                frame[1] = msA * r - msC * l
            } else frame[0] *= msA
        }
    }
}

// ---------------------------------------------------------------------------
// Circle 360: rotating per-channel gain with modulated fractional delay
// ---------------------------------------------------------------------------

private class Circle360Node(periodSec: Double, minDelayMs: Double, sampleRate: Int, private val channels: Int, gainDepth: Double = 0.5) : RefNode {
    private val periodSamples = max(1.0, (if (periodSec.isFinite() && periodSec > 0.0) periodSec else 12.0) * sampleRate)
    private val maxDelaySamples = if (minDelayMs.isFinite() && minDelayMs > 0.0) minDelayMs * sampleRate / 1000.0 else 0.0
    private val depth = if (gainDepth.isFinite()) gainDepth.coerceIn(0.0, 0.95) else 0.5
    private val delaySize = ceil(maxDelaySamples).toInt().coerceAtLeast(1) + 2
    private val lines = Array(channels) { DoubleArray(delaySize) }
    private val positions = IntArray(channels)
    private var frameIndex = 0L

    companion object {
        // Measured: first sample gain is ~0.9012, i.e. 1 + 0.5 * sin(-0.199).
        private const val GAIN_PHASE = -0.199
    }

    override fun reset() {
        lines.forEach { it.fill(0.0) }
        positions.fill(0)
        frameIndex = 0L
    }

    override fun process(frame: DoubleArray, channels: Int) {
        val phi = 2.0 * kotlin.math.PI * (frameIndex.toDouble() % periodSamples) / periodSamples
        val gainL = 1.0 + depth * sin(phi + GAIN_PHASE)
        val gainR = 1.0 - depth * sin(phi - GAIN_PHASE)
        val delay = maxDelaySamples * (0.5 - 0.5 * cos(phi))
        for (ch in 0 until channels) {
            val x = frame[ch]
            val line = lines[ch]
            val pos = positions[ch]
            line[pos] = x
            val gain = when (ch) { 0 -> gainL; 1 -> gainR; else -> 1.0 }
            val read = pos - delay
            val base = floor(read).toInt()
            val frac = read - base
            var k0 = base % delaySize
            if (k0 < 0) k0 += delaySize
            var k1 = (base + 1) % delaySize
            if (k1 < 0) k1 += delaySize
            val delayed = line[k0] * (1.0 - frac) + line[k1] * frac
            positions[ch] = if (pos + 1 >= delaySize) 0 else pos + 1
            frame[ch] = gain * delayed
        }
        frameIndex++
    }
}

// ---------------------------------------------------------------------------
// FIR filter: direct convolution, latency = number of taps
// ---------------------------------------------------------------------------

private class FirFilterNode(tapsJson: JSONArray?, private val channels: Int) : RefNode {
    // Measured reference convolution: y[n] = sum_k taps[k] * x[n - 256 - k].
    private val taps: DoubleArray = if (tapsJson == null) DoubleArray(0) else DoubleArray(tapsJson.length()) { tapsJson.optDouble(it, 0.0) }
    private val lineSize = 256 + taps.size
    private val lines = Array(channels) { DoubleArray(lineSize.coerceAtLeast(1)) }
    private val positions = IntArray(channels)

    override fun reset() {
        lines.forEach { it.fill(0.0) }
        positions.fill(0)
    }

    override fun process(frame: DoubleArray, channels: Int) {
        if (taps.isEmpty()) return
        for (ch in 0 until channels) {
            val line = lines[ch]
            val p = positions[ch]
            line[p] = frame[ch]
            var acc = 0.0
            var idx = p - 256
            while (idx < 0) idx += lineSize
            for (k in taps.indices) {
                acc += taps[k] * line[idx]
                idx--
                if (idx < 0) idx += lineSize
            }
            positions[ch] = if (p + 1 >= lineSize) 0 else p + 1
            frame[ch] = acc
        }
    }
}

// ---------------------------------------------------------------------------
// 16-line FDN reverb
// ---------------------------------------------------------------------------

private class FdnReverbNode(rt60: Double, dryMix: Double, sampleRate: Int, private val channels: Int) : RefNode {
    companion object {
        private val BASE_DELAYS = intArrayOf(1499, 1619, 1669, 1733, 1783, 1831, 1879, 1931, 1973, 2017, 2099, 2129, 2213, 2267, 2333, 2383)
    }

    private val delays = IntArray(16) { i -> max(1, (BASE_DELAYS[i] * sampleRate / 48000.0).roundToInt()) }
    private val rt = if (rt60.isFinite() && rt60 > 0.0) rt60 else 0.25
    private val g0 = 10.0.pow(-3.0 * delays[0] / (rt * sampleRate))
    private val feedbackGains = DoubleArray(16) { i -> 10.0.pow(-3.0 * delays[i] / (rt * sampleRate)) }
    private val outGain = g0 / 16.0
    private val dry = if (dryMix.isFinite()) dryMix.coerceIn(0.0, 1.0) else 0.0
    private val wet = 1.0 - dry

    private val lines = Array(channels) { Array(16) { i -> DoubleArray(delays[i]) } }
    private val positions = Array(channels) { IntArray(16) }
    private val tmp = DoubleArray(16)

    override fun reset() {
        lines.forEach { ch -> ch.forEach { it.fill(0.0) } }
        positions.forEach { it.fill(0) }
    }

    override fun process(frame: DoubleArray, channels: Int) {
        for (ch in 0 until channels) {
            val lineSet = lines[ch]
            val posSet = positions[ch]
            var sum = 0.0
            for (i in 0 until 16) {
                val line = lineSet[i]
                val p = posSet[i]
                val v = line[p]
                tmp[i] = v
                sum += v
                posSet[i] = if (p + 1 >= line.size) 0 else p + 1
            }
            // Fast Walsh-Hadamard mix scaled by 1/4 (orthogonal).
            var h = 1
            while (h < 16) {
                var i = 0
                while (i < 16) {
                    for (j in i until i + h) {
                        val x = tmp[j]; val y = tmp[j + h]
                        tmp[j] = x + y; tmp[j + h] = x - y
                    }
                    i += h * 2
                }
                h *= 2
            }
            val input = frame[ch]
            for (i in 0 until 16) {
                val line = lineSet[i]
                var writePos = posSet[i] - 1
                if (writePos < 0) writePos = line.size - 1
                line[writePos] = input + feedbackGains[i] * tmp[i] * 0.25
            }
            frame[ch] = dry * input + wet * outGain * sum
        }
    }
}

// ---------------------------------------------------------------------------
// Env acoustic: multi-tap echo + FDN reverb fed from the node input
// ---------------------------------------------------------------------------

private class EnvAcousticNode(node: JSONObject, sampleRate: Int, private val channels: Int) : RefNode {
    private val echoRatio = node.optDouble("echo_ratio", 1.0)
    private val reverbRatio = node.optDouble("reverb_ratio", 0.0)

    private val tapDelays: IntArray
    private val tapAtten: DoubleArray
    private val maxDelay: Int
    private val echoLines: Array<DoubleArray>
    private val echoPos: IntArray
    private val reverb: FdnReverbNode?
    // Reused per-frame scratch buffers (no allocation inside the audio loop).
    private val sourceBuf = DoubleArray(channels)
    private val outBuf = DoubleArray(channels)
    private val revBuf = DoubleArray(channels)

    init {
        val echo = node.optJSONObject("echo")
        if (echo != null && echo.optBoolean("enable", false)) {
            val times = echo.optJSONArray("delay_times")
            val att = echo.optJSONArray("attenuation_ratio")
            val count = minOf(times?.length() ?: 0, att?.length() ?: 0, echo.optInt("delay_count", Int.MAX_VALUE))
            tapDelays = IntArray(count) { i -> max(0, (times!!.optDouble(i, 0.0).coerceAtLeast(0.0) * sampleRate / 1000.0).roundToInt()) }
            tapAtten = DoubleArray(count) { i -> att!!.optDouble(i, 0.0) }
            maxDelay = tapDelays.maxOrNull() ?: 0
            echoLines = Array(channels) { DoubleArray(maxDelay + 1) }
            echoPos = IntArray(channels)
        } else {
            tapDelays = IntArray(0); tapAtten = DoubleArray(0); maxDelay = 0
            echoLines = Array(0) { DoubleArray(0) }
            echoPos = IntArray(0)
        }
        val rev = node.optJSONObject("reverb")
        reverb = if (rev != null && rev.optBoolean("enable", false) && reverbRatio != 0.0) {
            FdnReverbNode(rev.optDouble("rt60", 0.17), rev.optDouble("dry2wet_ratio", 0.0), sampleRate, channels)
        } else null
    }

    override fun reset() {
        echoLines.forEach { it.fill(0.0) }
        echoPos.fill(0)
        reverb?.reset()
    }

    override fun process(frame: DoubleArray, channels: Int) {
        for (ch in 0 until channels) {
            sourceBuf[ch] = frame[ch]
            outBuf[ch] = 0.0
        }
        if (tapDelays.isNotEmpty()) {
            val size = maxDelay + 1
            for (ch in 0 until channels) {
                val line = echoLines[ch]
                val p = echoPos[ch]
                line[p] = sourceBuf[ch]
                var acc = 0.0
                for (t in tapDelays.indices) {
                    var idx = p - tapDelays[t]
                    if (idx < 0) idx += size
                    acc += tapAtten[t] * line[idx]
                }
                echoPos[ch] = if (p + 1 >= size) 0 else p + 1
                outBuf[ch] = echoRatio * acc
            }
        }
        if (reverb != null) {
            for (ch in 0 until channels) revBuf[ch] = sourceBuf[ch]
            reverb.process(revBuf, channels)
            for (ch in 0 until channels) outBuf[ch] += reverbRatio * revBuf[ch]
        }
        for (ch in 0 until channels) frame[ch] = outBuf[ch]
    }
}

// ---------------------------------------------------------------------------
// DRC: soft-knee compressor (attack_time / release_time in ms)
// ---------------------------------------------------------------------------

private class DrcNode(node: JSONObject, sampleRate: Int) : RefNode {
    private val thresholdDb = node.optDouble("compressor_threshold", 0.0)
    private val ratio = node.optDouble("compressor_ratio", 1.0).coerceAtLeast(1.0)
    private val kneeDb = node.optDouble("compressor_knee_width", 0.0).coerceAtLeast(0.0)
    private val makeupLin = 10.0.pow(node.optDouble("make_up_gain", 0.0) / 20.0)

    private val attackMs = node.optDouble("attack_time", 10.0).let { if (it.isFinite() && it >= 0.0) it else 10.0 }
    private val releaseMs = node.optDouble("release_time", 100.0).let { if (it.isFinite() && it >= 0.0) it else 100.0 }
    private val attackCoeff = if (attackMs <= 0.01) 0.0 else exp(-1.0 / (sampleRate * attackMs * 1.5 / 1000.0))
    private val releaseCoeff = if (releaseMs <= 0.01) 0.0 else exp(-1.0 / (sampleRate * releaseMs * 1.5 / 1000.0))

    private var gain = 1.0

    override fun reset() { gain = 1.0 }

    override fun process(frame: DoubleArray, channels: Int) {
        if (ratio <= 1.0 && makeupLin == 1.0) return
        var peak = 0.0
        for (ch in 0 until channels) peak = max(peak, abs(frame[ch]))
        val levelDb = if (peak > 1e-9) 20.0 * log10(peak) else -180.0
        val over = levelDb - thresholdDb
        val targetGainDb: Double = if (ratio <= 1.0) 0.0 else {
            val slope = 1.0 - 1.0 / ratio
            when {
                kneeDb > 0.0 && over > -kneeDb / 2.0 && over < kneeDb / 2.0 -> {
                    val x = over + kneeDb / 2.0
                    -(slope * x * x / (2.0 * kneeDb))
                }
                over > kneeDb / 2.0 -> -over * slope
                else -> 0.0
            }
        }
        val target = 10.0.pow(targetGainDb / 20.0)
        val coeff = if (target < gain) attackCoeff else releaseCoeff
        gain = target + coeff * (gain - target)
        val post = gain * makeupLin
        for (ch in 0 until channels) frame[ch] *= post
    }
}

// ---------------------------------------------------------------------------
// Look-ahead limiter
// ---------------------------------------------------------------------------

private class LimiterNode(node: JSONObject, sampleRate: Int, private val channels: Int) : RefNode {
    private val lookAhead = (node.optDouble("look_ahead_time", 0.0).coerceAtLeast(0.0) * sampleRate / 1000.0).roundToInt()
    private val ceilingDb = node.optDouble("ceiling_dB", 0.0)
    private val ceilingLin = 10.0.pow((ceilingDb - 0.3) / 20.0)
    private val inputGain = 10.0.pow(node.optDouble("input_gain_dB", 0.0) / 20.0)
    private val attackMs = node.optDouble("attack_time_ms", 0.0001).coerceAtLeast(0.0)
    private val releaseMs = node.optDouble("release_time_ms", 650.0).coerceAtLeast(0.0)
    private val attackCoeff = if (attackMs <= 0.01) 0.0 else exp(-1.0 / (sampleRate * attackMs * 4.16 / 1000.0))
    private val releaseCoeff = if (releaseMs <= 0.01) 0.0 else exp(-1.0 / (sampleRate * releaseMs / 1000.0))

    private val peaks = SlidingMax(lookAhead + 1)
    private val lineSize = lookAhead.coerceAtLeast(1)
    private val lines = Array(channels) { DoubleArray(lineSize) }
    private val linePos = IntArray(channels)
    private var gain = 1.0

    override fun reset() {
        peaks.reset()
        lines.forEach { it.fill(0.0) }; linePos.fill(0)
        gain = 1.0
    }

    override fun process(frame: DoubleArray, channels: Int) {
        var peak = 0.0
        for (ch in 0 until channels) {
            frame[ch] *= inputGain
            peak = max(peak, abs(frame[ch]))
        }
        val windowPeak = peaks.push(peak)
        val target = if (windowPeak > ceilingLin) ceilingLin / windowPeak else 1.0
        val coeff = if (target < gain) attackCoeff else releaseCoeff
        gain = target + coeff * (gain - target)
        if (lookAhead == 0) {
            for (ch in 0 until channels) frame[ch] = (frame[ch] * gain).coerceIn(-1.0, 1.0)
        } else {
            for (ch in 0 until channels) {
                val line = lines[ch]
                val p = linePos[ch]
                val out = line[p]
                line[p] = frame[ch]
                linePos[ch] = if (p + 1 >= lineSize) 0 else p + 1
                frame[ch] = (out * gain).coerceIn(-1.0, 1.0)
            }
        }
    }
}

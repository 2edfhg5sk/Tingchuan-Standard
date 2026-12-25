package btm.m.auraplayer.audio

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ReferenceDspTest {
    private fun processChain(key: String, frames: Int, rate: Int = 48000, channels: Int = 2, input: (Int, Int) -> Double): DoubleArray {
        val engine = ReferenceDspEngine(ReferencePresets.configJson(key) ?: run {
            val records = org.json.JSONArray(javaClass.getResourceAsStream("/audio/historical-dsp.json")!!.bufferedReader().use { it.readText() })
            (0 until records.length()).map { records.getJSONObject(it) }.first { it.getString("effectKey") == key }.getString("config")
        }, rate, channels)
        val src = DoubleArray(channels)
        val out = DoubleArray(channels)
        val result = DoubleArray(frames * channels)
        for (n in 0 until frames) {
            for (ch in 0 until channels) src[ch] = input(n, ch)
            engine.processFrame(src, out)
            for (ch in 0 until channels) result[n * channels + ch] = out[ch]
        }
        return result
    }

    @Test fun onlyTestPresetShips() {
        assertEquals(1, ReferencePresets.all.size)
        assertEquals(1, ReferencePresets.all.map { it.id }.toSet().size)
        for (p in ReferencePresets.all) {
            assertNotNull(p.referenceKey)
            assertNotNull(ReferencePresets.configJson(p.referenceKey!!))
            assertNotNull(ReferencePresets.tunedConfigJson(p.referenceKey!!))
            assertTrue(p.config.validate() !== null)
            val parsed = JSONObject(ReferencePresets.configJson(p.referenceKey!!))
            assertTrue(parsed.getJSONArray("chains").length() >= 1)
            assertTrue(p.name.isNotBlank())
        }
    }

    @Test fun chainLatenciesMatchMeasuredReferenceValues() {
        val expected = mapOf(
            "360_all" to 192, "bass_enhance" to 195, "voice_clean" to 195, "stereo_enhance" to 192,
            "hifi_live" to 197, "rock" to 201, "vibrant_electronic" to 448, "vinyl" to 195,
            "speaker" to 201, "headset" to 201, "headset2" to 201, "headset3" to 201,
            "intelligent" to 57, "voice_clean_v2" to 73,
        )
        for ((key, first) in expected) {
            val out = processChain(key, first + 16) { n, _ -> if (n == 0) 1.0 else 0.0 }
            val left = DoubleArray(first + 16) { out[it * 2] }
            val firstNonZero = left.indexOfFirst { it != 0.0 }
            assertEquals("$key first output index", first, firstNonZero)
        }
    }

    @Test fun referenceEngineStaysFiniteAndBoundedForEveryPresetAcrossRatesAndChannels() {
        val rates = intArrayOf(44100, 48000, 96000)
        val chans = intArrayOf(1, 2)
        for (p in ReferencePresets.all) {
            for (rate in rates) for (ch in chans) {
                val engine = ReferenceDspEngine(ReferencePresets.configJson(p.referenceKey!!)!!, rate, ch)
                val src = DoubleArray(ch); val out = DoubleArray(ch)
                var seed = 12345L
                repeat(rate / 10) {
                    for (c in 0 until ch) {
                        seed = seed * 6364136223846793005L + 1442695040888963407L
                        src[c] = ((seed ushr 33).toInt() / 1e9).coerceIn(-1.0, 1.0)
                    }
                    engine.processFrame(src, out)
                    for (c in 0 until ch) assertTrue("${p.id} $rate/$ch", out[c].isFinite() && abs(out[c]) < 20.0)
                }
            }
        }
    }

    @Test fun impulseHeadsApproximateMeasuredReferenceBehaviour() {
        val expected = mapOf(
            "bass_enhance" to doubleArrayOf(0.96786, 0.00438, 0.00419),
            "voice_clean" to doubleArrayOf(0.97058, -0.0786, -0.07343),
            "stereo_enhance" to doubleArrayOf(0.96626, 0.0, 0.0),
            "rock" to doubleArrayOf(0.97082, 0.26642, -0.1953),
            "speaker" to doubleArrayOf(0.96619, -0.02277, -0.02226),
            "headset" to doubleArrayOf(0.96606, -0.05581, -0.04032),
            "headset2" to doubleArrayOf(0.96607, -0.05219, -0.03696),
            "headset3" to doubleArrayOf(0.93917, -0.10377, -0.06951),
            "intelligent" to doubleArrayOf(1.0, -0.07335, -0.07719),
            "voice_clean_v2" to doubleArrayOf(1.0, 0.06384, 0.03961),
            "360_all" to doubleArrayOf(0.90117, 0.00124, 0.0),
        )
        for ((key, want) in expected) {
            val out = processChain(key, 9000) { n, _ -> if (n == 0) 1.0 else 0.0 }
            val first = out.indexOfFirst { it != 0.0 } / 2
            for (i in want.indices) {
                val got = out[(first + i) * 2]
                assertEquals("$key sample $i", want[i], got, 0.012 + kotlin.math.abs(want[i]) * 0.02)
            }
        }
    }

    @Test fun monoReferenceChainProducesMonoOutput() {
        val out = processChain("voice_clean", 2000, channels = 1) { n, _ -> sin(2 * PI * 1000 * n / 48000.0) * 0.25 }
        assertTrue(out.any { abs(it) > 0.01 })
    }

    @Test fun circle360ModulatesPanningAcrossChannels() {
        val frames = 150000
        val out = processChain("360_all", frames) { n, _ -> sin(2 * PI * 1000 * n / 48000.0) * 0.25 }
        fun rms(from: Int, to: Int, ch: Int): Double {
            var sum = 0.0
            for (n in from until to) { val v = out[n * 2 + ch]; sum += v * v }
            return kotlin.math.sqrt(sum / (to - from))
        }
        // Left and right are modulated in opposite directions over a 12 s period (3 s peak).
        assertTrue(rms(144000, 148800, 0) > rms(144000, 148800, 1) + 0.01)
    }

    @Test fun referenceSelectionFlowsThroughStoreAndProcessor() {
        val state = EffectsState().requestPreset("qs_voice_clean_v2", 1L)
        assertEquals("qs_voice_clean_v2", state.selected)
        val current = state.current
        assertEquals("voice_clean_v2", current.referenceKey)
        val round = EffectsStateCodec.decode(EffectsStateCodec.encode(state))
        assertEquals("qs_voice_clean_v2", round.selected)
        assertEquals("voice_clean_v2", round.current.referenceKey)

        val p = AuraAudioProcessor(
            config = { DspConfig() },
            antiClipping = { true },
            referenceKey = { "voice_clean_v2" },
        ).apply {
            configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48000, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT))
            flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        }
        val buf = java.nio.ByteBuffer.allocateDirect(4 * 2 * 800).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        repeat(800) { buf.putFloat(0.0497f); buf.putFloat(-0.0497f) }
        buf.flip()
        p.queueInput(buf)
        val outBuf = p.output
        val out = ByteArray(outBuf.remaining()).also { outBuf.get(it) }
        val fb = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var peak = 0f
        while (fb.remaining() >= 4) peak = maxOf(peak, kotlin.math.abs(fb.float))
        assertTrue("processed reference preset should not be silent", peak > 0.001f)
    }

    @Test fun referenceKeyCanTransitionBackToBuiltinDsp() {
        var key: String? = "voice_clean_v2"
        val p = AuraAudioProcessor(
            config = { BuiltInPresets.all.first().config },
            referenceKey = { key },
        ).apply {
            configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48000, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT))
            flush(androidx.media3.common.audio.AudioProcessor.StreamMetadata.DEFAULT)
        }
        fun feed(): DoubleArray {
            val buf = java.nio.ByteBuffer.allocateDirect(4 * 2 * 200).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            repeat(200) { val v = (0.05 * sin(2 * PI * 1000 * it / 48000.0)).toFloat(); buf.putFloat(v); buf.putFloat(v) }
            buf.flip(); p.queueInput(buf)
            val outBuf = p.output
            val out = ByteArray(outBuf.remaining()).also { outBuf.get(it) }
            val fb = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            return DoubleArray(out.size / 4) { fb.float.toDouble() }
        }
        val a = feed()
        key = null
        val b = feed()
        val c = feed()
        assertTrue(abs(a.max()) > 1e-4)
        assertTrue(abs(c.max()) > 1e-4)
        assertTrue(b.isNotEmpty())
    }

    @Test fun tunedReferencePresetsStayCleanLoudnessBalancedAndNeverClip() {
        val frames = 24000
        val pink = Array(2) { DoubleArray(frames) }
        val rnd = java.util.Random(12345L)
        for (c in 0 until 2) {
            var b0 = 0.0; var b1 = 0.0; var b2 = 0.0; var b3 = 0.0; var b4 = 0.0; var b5 = 0.0; var b6 = 0.0
            for (i in 0 until frames) {
                val white = rnd.nextDouble() * 2 - 1
                b0 = 0.99886 * b0 + white * 0.0555179
                b1 = 0.99332 * b1 + white * 0.0750759
                b2 = 0.96900 * b2 + white * 0.1538520
                b3 = 0.86650 * b3 + white * 0.3104856
                b4 = 0.55000 * b4 + white * 0.5329522
                b5 = -0.7616 * b5 - white * 0.0168980
                pink[c][i] = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362
                b6 = white * 0.115926
            }
            var energy = 0.0
            for (i in 0 until frames) energy += pink[c][i] * pink[c][i]
            val scale = 0.15 / kotlin.math.sqrt(energy / frames)
            for (i in 0 until frames) pink[c][i] *= scale
        }
        var inputEnergy = 0.0
        for (i in 4800 until 19200) for (c in 0 until 2) inputEnergy += pink[c][i] * pink[c][i]
        val inputRms = kotlin.math.sqrt(inputEnergy / (2.0 * (19200 - 4800)))

        // Loud (2x) playback must stay bounded and never exceed full scale.
        for (p in ReferencePresets.all) {
            val key = p.referenceKey!!
            val engine = ReferenceDspEngine(ReferencePresets.tunedConfigJson(key)!!, 48000, 2)
            val src = DoubleArray(2); val out = DoubleArray(2)
            var peak = 0.0
            for (n in 0 until frames) {
                for (c in 0 until 2) src[c] = pink[c][n] * 2.0
                engine.processFrame(src, out)
                for (c in 0 until 2) {
                    assertTrue("$key finite", out[c].isFinite())
                    peak = kotlin.math.max(peak, abs(out[c]))
                }
            }
            assertTrue("$key peak $peak exceeds safety ceiling", peak <= 0.981)
        }

        // Normal playback loudness must stay close to bypass.
        for (p in ReferencePresets.all) {
            val key = p.referenceKey!!
            val engine = ReferenceDspEngine(ReferencePresets.tunedConfigJson(key)!!, 48000, 2)
            val src = DoubleArray(2); val out = DoubleArray(2)
            var outputEnergy = 0.0
            for (n in 0 until frames) {
                src[0] = pink[0][n]; src[1] = pink[1][n]
                engine.processFrame(src, out)
                if (n >= 4800 && n < 19200) for (c in 0 until 2) outputEnergy += out[c] * out[c]
            }
            val outputRms = kotlin.math.sqrt(outputEnergy / (2.0 * (19200 - 4800)))
            val deltaDb = 20 * kotlin.math.log10(kotlin.math.max(1e-12, outputRms / inputRms))
            assertTrue("$key loudness delta $deltaDb dB", abs(deltaDb) <= 1.5)
        }
    }
}

package btm.m.auraplayer.audio

import org.json.JSONArray
import org.json.JSONObject

/**
 * Listening-oriented adaptation of the raw Qishui reference parameters.
 *
 * The raw configurations extracted from Qishui Music are tuned for that app's lossy streaming
 * sources and specific playback devices; several presets use extreme resonances, huge boosts into
 * a hard limiter, or half-wet reverb that objectively sound worse than bypass on neutral Hi-Fi
 * playback. The raw JSON stays untouched as reference data; this layer applies a conservative,
 * loudness-balanced voicing with gentler EQ / ambience and a transparent look-ahead limiter.
 */
internal object ReferenceTuning {
    private const val KEY_LIMITER = "limiter_lookahead_sig"

    private val eqBands: Map<String, List<String>> = mapOf(
        // Deep but clean sub-bass lift with a de-mud dip and a touch less treble.
        "bass_enhance" to listOf(
            "LowShelf,55,0.7,4.5",
            "Peaking,95,1.0,3.0",
            "Peaking,220,1.1,-2.0",
            "HighShelf,5000,0.7,-1.0",
        ),
        // Clearer vocals without the raw -6 dB low-mid hollowing or +5 dB limiter slam.
        "voice_clean" to listOf(
            "LowShelf,250,0.7,-2.0",
            "Peaking,550,0.8,-2.0",
            "Peaking,2800,0.9,2.2",
            "HighShelf,7000,0.7,1.0",
        ),
        // Live presence curve at half the raw depth, keeping the 4 kHz openness controlled.
        "hifi_live" to listOf(
            "LowShelf,100,2.0,0.5",
            "Peaking,400,0.7,1.0",
            "HighShelf,500,1.0,-1.25",
            "Peaking,700,0.5,-1.5",
            "Peaking,2000,0.5,-0.75",
            "Peaking,4000,0.5,2.5",
        ),
        // Rock smile curve capped around +3.5 dB instead of +10 dB high-frequency spikes.
        "rock" to listOf(
            "Peaking,31,0.7,3.0",
            "Peaking,62,0.8,2.5",
            "Peaking,125,0.9,-2.0",
            "Peaking,250,1.0,3.0",
            "Peaking,500,1.2,-1.5",
            "Peaking,1000,1.4,0.5",
            "Peaking,2000,1.5,2.0",
            "Peaking,4000,1.7,3.5",
            "Peaking,8000,1.8,3.0",
            "Peaking,16000,2.0,1.5",
        ),
        // Warm band-limited "old record" voicing without the +18 dB 1 kHz resonance.
        "vinyl" to listOf(
            "HighPass,120,0.8,0",
            "Peaking,900,1.0,2.5",
            "Peaking,2500,1.2,-1.5",
            "LowPass,4500,0.8,0",
        ),
        // Small-speaker compensation with a gentle low cut instead of -18 dB bass removal.
        "speaker" to listOf(
            "Peaking,50,0.8,-3.0",
            "Peaking,120,0.9,-2.0",
            "Peaking,2500,0.8,1.0",
            "HighShelf,7000,0.7,1.5",
        ),
        "headset" to listOf(
            "LowShelf,70,0.7,2.5",
            "Peaking,1200,1.0,-2.0",
            "Peaking,2500,1.0,1.0",
        ),
        "headset2" to listOf(
            "LowShelf,70,0.7,3.5",
            "Peaking,1200,1.1,-2.0",
            "Peaking,2500,1.1,1.2",
            "HighShelf,9000,0.7,1.0",
        ),
        "headset3" to listOf(
            "LowShelf,70,0.7,4.5",
            "Peaking,250,1.0,1.5",
            "Peaking,1500,1.0,-3.0",
            "Peaking,3000,1.1,1.5",
        ),
        // Light adaptive-style tone instead of alternating +4/-4 dB every octave.
        "intelligent" to listOf(
            "LowShelf,80,0.7,2.0",
            "Peaking,200,1.0,-1.5",
            "Peaking,900,0.9,-1.0",
            "Peaking,2600,0.9,1.8",
            "HighShelf,9000,0.7,1.0",
        ),
        "voice_clean_v2" to listOf(
            "Peaking,350,0.6,1.8",
            "Peaking,3200,0.8,1.5",
        ),
    )

    private val gainDb: Map<String, Double> = mapOf(
        "voice_clean" to 1.0,
        "stereo_enhance" to -4.5,
        "vibrant_electronic" to 1.0,
        "vinyl" to 3.0,
        "intelligent" to 0.0,
    )

    private val stereoWidth: Map<String, Pair<Double, Double>> = mapOf(
        // Mid stays near unity, side widens by ~+3 dB instead of the raw ~+8 dB.
        "stereo_enhance" to (1.6 to 1.0),
    )

    private val circle: Map<String, Triple<Double, Double, Double>> = mapOf(
        // period (s), min_delay_time (ms), gain_depth
        "360_all" to Triple(12.0, 0.1, 0.18),
    )

    private val fdn: Map<String, Pair<Double, Double>> = mapOf(
        // rt60 (s), dry2wet_ratio (dry fraction). The raw intelligent preset's reverb node is
        // disabled in Qishui and stays disabled here, keeping the smart preset dry and clear.
        "vibrant_electronic" to (0.18 to 0.72),
    )

    private val env: Map<String, EnvSpec> = mapOf(
        "hifi_live" to EnvSpec(
            echoDelayTimes = listOf(0.0, 15.0),
            echoAttenuation = listOf(0.88, 0.22),
            echoRatio = 1.0,
            reverbRatio = 0.8,
            reverbRt60 = 0.15,
            reverbDryMix = 0.0,
        ),
    )

    private val drc: Map<String, DrcSpec> = mapOf(
        "intelligent" to DrcSpec(
            thresholdDb = -6.0,
            ratio = 1.8,
            kneeDb = 4.0,
            attackMs = 20.0,
            releaseMs = 180.0,
            makeUpGainDb = 0.0,
        ),
    )

    // Small loudness trims applied at the final limiter input to compensate the EQ's average gain.
    private val trimDb: Map<String, Double> = mapOf(
        "bass_enhance" to -1.5,
        "rock" to -1.0,
        "hifi_live" to 0.5,
        "headset2" to -0.5,
        "headset3" to -1.0,
        "intelligent" to -0.5,
    )

    private data class EnvSpec(
        val echoDelayTimes: List<Double>,
        val echoAttenuation: List<Double>,
        val echoRatio: Double,
        val reverbRatio: Double,
        val reverbRt60: Double,
        val reverbDryMix: Double,
    )

    private data class DrcSpec(
        val thresholdDb: Double,
        val ratio: Double,
        val kneeDb: Double,
        val attackMs: Double,
        val releaseMs: Double,
        val makeUpGainDb: Double,
    )

    private const val TUNED_LIMITER_CEILING_DB = -0.7 // engine applies -0.3 => -1.0 dBFS sample-peak ceiling
    private const val TUNED_LIMITER_LOOKAHEAD_MS = 3.0
    private const val TUNED_LIMITER_ATTACK_MS = 0.05
    private const val TUNED_LIMITER_RELEASE_MS = 160.0
    private const val TUNED_LIMITER_KNEE_DB = 4.0

    fun apply(key: String, rawJson: String): String {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return rawJson
        val chains = root.optJSONArray("chains") ?: return rawJson
        for (i in 0 until chains.length()) {
            val chain = chains.optJSONObject(i) ?: continue
            val nodes = chain.optJSONArray("nodes") ?: continue
            for (j in 0 until nodes.length()) {
                val node = nodes.optJSONObject(j) ?: continue
                when (node.optString("type")) {
                    "equalizer" -> applyEq(key, node)
                    "gain" -> gainDb[key]?.let {
                        node.put("gain_db", it)
                        node.put("enable", true)
                    }
                    "stereo_width" -> stereoWidth[key]?.let { (width, mix) ->
                        node.put("width", width)
                        node.put("mix_ratio", mix)
                        node.optJSONObject("ms_crossfeed_params")?.apply {
                            put("enable", true)
                            put("width", width)
                            put("mix_ratio", mix)
                        }
                        node.optJSONObject("delay_mix_params")?.apply {
                            put("enable", false)
                        }
                    }
                    "circle_360" -> circle[key]?.let { (period, minDelayMs, depth) ->
                        node.put("period", period)
                        node.put("min_delay_time", minDelayMs)
                        node.put("gain_depth", depth)
                    }
                    "fdn_reverb" -> fdn[key]?.let { (rt60, dry) ->
                        node.put("rt60", rt60)
                        node.put("dry2wet_ratio", dry)
                    }
                    "env_acoustic" -> env[key]?.let { spec ->
                        node.put("echo_ratio", spec.echoRatio)
                        node.put("reverb_ratio", spec.reverbRatio)
                        node.optJSONObject("echo")?.apply {
                            put("enable", true)
                            put("delay_count", spec.echoDelayTimes.size)
                            put("delay_times", JSONArray(spec.echoDelayTimes))
                            put("attenuation_ratio", JSONArray(spec.echoAttenuation))
                        }
                        node.optJSONObject("reverb")?.apply {
                            put("enable", true)
                            put("rt60", spec.reverbRt60)
                            put("dry2wet_ratio", spec.reverbDryMix)
                        }
                    }
                    "drc" -> drc[key]?.let { spec ->
                        node.put("compressor_threshold", spec.thresholdDb)
                        node.put("compressor_ratio", spec.ratio)
                        node.put("compressor_knee_width", spec.kneeDb)
                        node.put("attack_time", spec.attackMs)
                        node.put("release_time", spec.releaseMs)
                        node.put("make_up_gain", spec.makeUpGainDb)
                    }
                    KEY_LIMITER -> {
                        node.put("ceiling_dB", TUNED_LIMITER_CEILING_DB)
                        node.put("look_ahead_time", TUNED_LIMITER_LOOKAHEAD_MS)
                        node.put("attack_time_ms", TUNED_LIMITER_ATTACK_MS)
                        node.put("release_time_ms", TUNED_LIMITER_RELEASE_MS)
                        node.put("knee_dB", TUNED_LIMITER_KNEE_DB)
                        node.put("input_gain_dB", trimDb[key] ?: 0.0)
                    }
                }
            }
        }
        return root.toString()
    }

    private fun applyEq(key: String, node: JSONObject) {
        val bands = eqBands[key] ?: return
        val presets = node.optJSONArray("presets") ?: return
        for (i in 0 until presets.length()) {
            val preset = presets.optJSONObject(i) ?: continue
            preset.put("band_params", JSONArray(bands))
        }
    }
}

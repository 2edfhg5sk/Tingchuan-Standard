package btm.m.auraplayer.audio

import org.json.JSONArray
import org.json.JSONObject

/**
 * Reference effect configurations extracted from Qishui Music 21.3.0 (data only).
 * The processing implementation is a clean-room Kotlin reproduction in [ReferenceDspEngine];
 * no third-party native library or code is bundled.
 */
object ReferencePresets {
    const val ID_PREFIX = "qs_"
    private const val RESOURCE = "/audio/reference-presets.json"

    private data class Entry(val key: String, val name: String, val json: String)

    private val entries: List<Entry> by lazy {
        val stream = ReferencePresets::class.java.getResourceAsStream(RESOURCE) ?: return@lazy emptyList()
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val array = JSONArray(text)
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val key = o.optString("effectKey").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val json = o.optString("config").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Entry(key, o.optString("name", key), json)
        }
    }

    private val configs: Map<String, String> by lazy { entries.associate { it.key to it.json } }

    /** Loudness-balanced, listening-tuned variants of the raw Qishui reference configs. */
    private val tunedConfigs: Map<String, String> by lazy {
        entries.associate { e -> e.key to ReferenceTuning.apply(e.key, e.json) }
    }

    val all: List<DspPreset> by lazy {
        entries.map { e ->
            DspPreset(
                id = ID_PREFIX + e.key,
                name = e.name,
                description = "人声清晰度与响度平衡",
                config = placeholderConfig(e.json),
                core = false,
                referenceKey = e.key,
            )
        }
    }

    /** Derived summary config (band count only) so generic UIs and codecs have valid ranges. */
    private fun placeholderConfig(json: String): DspConfig {
        val j = runCatching { JSONObject(json) }.getOrNull() ?: return DspConfig(bypass = true)
        val chains = j.optJSONArray("chains") ?: return DspConfig(bypass = true)
        for (i in 0 until chains.length()) {
            val nodes = chains.optJSONObject(i)?.optJSONArray("nodes") ?: continue
            for (k in 0 until nodes.length()) {
                val n = nodes.optJSONObject(k) ?: continue
                if (n.optString("type") != "equalizer") continue
                val presets = n.optJSONArray("presets") ?: continue
                if (presets.length() == 0) continue
                val params = presets.optJSONObject(0)?.optJSONArray("band_params") ?: continue
                val bands = ArrayList<EqBand>()
                for (b in 0 until minOf(params.length(), 8)) {
                    val parts = params.optString(b).split(',')
                    if (parts.size < 4) continue
                    val freq = parts[1].trim().toDoubleOrNull()?.coerceIn(20.0, 20000.0) ?: continue
                    val q = parts[2].trim().toDoubleOrNull()?.coerceIn(0.3, 3.0) ?: 0.7
                    val gain = parts[3].trim().toDoubleOrNull()?.coerceIn(-9.0, 6.0) ?: 0.0
                    val type = when (parts[0].trim().lowercase()) {
                        "lowshelf" -> FilterType.LOW_SHELF
                        "highshelf" -> FilterType.HIGH_SHELF
                        else -> FilterType.PEAK
                    }
                    bands += EqBand(freq, gain, q, type)
                }
                if (bands.isNotEmpty()) return DspConfig(bands = bands, preampDb = -2.0)
            }
        }
        return DspConfig(bypass = true)
    }

    /** Raw Qishui 21.3.0 reference parameters, kept for calibration tests and documentation. */
    fun configJson(key: String): String? = configs[key]

    /** Listening-tuned configuration used for playback in the app. */
    fun tunedConfigJson(key: String): String? = tunedConfigs[key]

    fun isReferenceId(id: String?): Boolean = id != null && id.startsWith(ID_PREFIX) && configs.containsKey(id.removePrefix(ID_PREFIX))

    fun summary(key: String): String = all.firstOrNull { it.referenceKey == key }?.description.orEmpty()
}

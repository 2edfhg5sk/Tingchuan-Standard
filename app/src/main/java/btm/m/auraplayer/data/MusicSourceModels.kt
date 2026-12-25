// Ported from CyShineMusic lib/core/music_sources (music_source_models.dart, music_source_metadata_parser.dart, music_source_updates.dart, music_url_resolver.dart quality helpers).
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal const val kMaxMusicSourceScriptBytes = 16 * 1024 * 1024
internal const val kMusicSourceCapabilitiesVersion = 3
internal const val kMusicSourceResolveTimeoutMs = 10500L
internal const val kMusicSourceLoadTimeoutMs = 12000L
internal const val kMusicSourceUpdateCheckIdleMs = 250L
internal const val kMusicSourceUpdateCheckTimeoutMs = 20000L

/** CyShineMusic MusicSource enum (LX platform codes). */
internal enum class SourcePlatform(val code: String, val label: String) {
    ALL("all", "全部"),
    KW("kw", "酷我"),
    KG("kg", "酷狗"),
    TX("tx", "QQ"),
    WY("wy", "网易云"),
    MG("mg", "咪咕"),
    QS("qs", "汽水"),
    AM("am", "Apple Music");

    companion object {
        fun tryFromCode(code: String): SourcePlatform? = entries.firstOrNull { it.code.equals(code.trim(),true) }
        fun fromCode(code: String): SourcePlatform = tryFromCode(code) ?: ALL
    }
}

/** CyShineMusic Quality enum (best first in [kSourceQualityRank]). */
internal enum class MusicQuality(val code: String) {
    MASTER("master"),
    ATMOS_PLUS("atmos_plus"),
    ATMOS("atmos"),
    HIRES("hires"),
    FLAC24BIT("flac24bit"),
    FLAC("flac"),
    WAV("wav"),
    APE("ape"),
    K320("320k"),
    K192("192k"),
    K128("128k");

    val isLossless: Boolean get() = this !in setOf(K320, K192, K128)

    companion object {
        fun tryFromCode(code: String): MusicQuality? = entries.firstOrNull { it.code.equals(code.trim(),true) }
    }
}

internal val kSourceQualityRank: List<MusicQuality> = listOf(
    MusicQuality.MASTER, MusicQuality.ATMOS_PLUS, MusicQuality.ATMOS, MusicQuality.HIRES,
    MusicQuality.FLAC24BIT, MusicQuality.FLAC, MusicQuality.WAV, MusicQuality.APE,
    MusicQuality.K320, MusicQuality.K192, MusicQuality.K128,
)

internal data class MusicSourceMetadata(
    val name: String,
    val description: String = "",
    val author: String = "",
    val homepage: String = "",
    val version: String = "",
)

internal object MusicSourceMetadataParser {
    fun musicFree(script: String) = "getMediaSource" in script &&
        ("module.exports" in script || "exports." in script || "require(" in script) && "lx.EVENT_NAMES" !in script

    fun pluginField(script: String, key: String): String {
        if (!musicFree(script)) return ""
        return Regex("""(?:^|[,{;\s.])["']?$key["']?\s*[:=]\s*["']([^"'\r\n]{1,1024})["']""")
            .find(script)?.groupValues?.get(1)?.trim().orEmpty()
    }

    fun parse(script: String): MusicSourceMetadata {
        if (script.toByteArray(Charsets.UTF_8).size > kMaxMusicSourceScriptBytes) {
            throw IllegalArgumentException("音源脚本不能超过 16 MiB")
        }
        val header = if (script.length > 16384) script.substring(0, 16384) else script
        fun valueFor(key: String): String {
            val pattern = Regex("(?im)^\\s*(?://+|/\\*+|\\*+|#)?\\s*@$key\\s+(.+?)\\s*(?:\\*/)?\\s*$")
            return pattern.find(header)?.groupValues?.getOrNull(1)?.trim().orEmpty().ifBlank { pluginField(script, if (key == "name") "platform" else key) }
        }
        val name = valueFor("name")
        if (name.isEmpty()) throw IllegalArgumentException("脚本头部缺少 @name")
        return MusicSourceMetadata(
            name = limit(name, 80),
            description = limit(valueFor("description"), 240),
            author = limit(valueFor("author"), 80),
            homepage = limit(valueFor("homepage"), 500),
            version = limit(valueFor("version"), 40),
        )
    }

    fun id(metadata: MusicSourceMetadata): String {
        val identity = "${metadata.name}\u0000${metadata.author}".lowercase()
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.substring(0, 24)
    }

    private fun limit(value: String, max: Int) = if (value.length <= max) value else value.substring(0, max)
}

internal data class MusicSourceRecord(
    val id: String,
    val name: String,
    val description: String,
    val author: String,
    val homepage: String,
    val version: String,
    val origin: String,
    val importedAt: Long,
    val updatedAt: Long,
    val capabilities: Map<SourcePlatform, List<MusicQuality>>,
    val capabilitiesVersion: Int = kMusicSourceCapabilitiesVersion,
    val lastError: String? = null,
) {
    /** Same as Dart record.runtimeKey: '$id:${updatedAt.microsecondsSinceEpoch}'. */
    val runtimeKey: String get() = "$id:${updatedAt * 1000L}"

    fun supports(source: SourcePlatform): Boolean = capabilities.containsKey(source)
    fun qualitiesFor(source: SourcePlatform): List<MusicQuality> = capabilities[source] ?: emptyList()

    fun copyWith(
        origin: String? = null,
        updatedAt: Long? = null,
        capabilities: Map<SourcePlatform, List<MusicQuality>>? = null,
        capabilitiesVersion: Int? = null,
        lastError: String? = null,
        clearLastError: Boolean = false,
    ) = MusicSourceRecord(
        id = id, name = name, description = description, author = author,
        homepage = homepage, version = version,
        origin = origin ?: this.origin,
        importedAt = importedAt,
        updatedAt = updatedAt ?: this.updatedAt,
        capabilities = capabilities ?: this.capabilities,
        capabilitiesVersion = capabilitiesVersion ?: this.capabilitiesVersion,
        lastError = if (clearLastError) null else lastError ?: this.lastError,
    )

    fun toJson(portableOrigin: String? = null): JSONObject {
        val result = JSONObject()
            .put("id", id).put("name", name).put("description", description)
            .put("author", author).put("homepage", homepage).put("version", version)
            .put("origin", portableOrigin ?: origin)
            .put("importedAt", importedAt).put("updatedAt", updatedAt)
            .put("capabilitiesVersion", capabilitiesVersion)
        val caps = JSONObject()
        for ((platform, qualities) in capabilities) {
            caps.put(platform.code, JSONArray(qualities.map { it.code }))
        }
        result.put("capabilities", caps)
        lastError?.let { result.put("lastError", it) }
        return result
    }

    companion object {
        fun fromJson(json: JSONObject): MusicSourceRecord {
            val capabilities = linkedMapOf<SourcePlatform, List<MusicQuality>>()
            val rawCaps = json.optJSONObject("capabilities")
            if (rawCaps != null) {
                for (key in rawCaps.keys()) {
                    val platform = SourcePlatform.tryFromCode(key) ?: continue
                    if (platform == SourcePlatform.ALL) continue
                    val array = rawCaps.optJSONArray(key) ?: continue
                    val qualities = mutableListOf<MusicQuality>()
                    for (index in 0 until array.length()) {
                        val quality = MusicQuality.tryFromCode(array.optString(index)) ?: continue
                        if (quality !in qualities) qualities.add(quality)
                    }
                    capabilities[platform] = qualities.toList()
                }
            }
            val imported = json.optLong("importedAt", 0L)
            val updated = json.optLong("updatedAt", imported)
            return MusicSourceRecord(
                id = json.optString("id", ""),
                name = json.optString("name", "").ifEmpty { "未命名音源" },
                description = json.optString("description", ""),
                author = json.optString("author", ""),
                homepage = json.optString("homepage", ""),
                version = json.optString("version", ""),
                origin = json.optString("origin", ""),
                importedAt = imported,
                updatedAt = updated,
                capabilities = capabilities.toMap(),
                capabilitiesVersion = json.optInt("capabilitiesVersion", 0),
                lastError = if (json.has("lastError") && !json.isNull("lastError")) json.optString("lastError") else null,
            )
        }

        /** Enforce the CyShine capability whitelist from lx.send('inited', {sources}). */
        private val kLxPlatformCodes = setOf("kw", "kg", "tx", "wy", "mg", "qs")

        fun parseRuntimeCapabilities(raw: JSONObject?): Map<SourcePlatform, List<MusicQuality>> {
            val result = linkedMapOf<SourcePlatform, List<MusicQuality>>()
            val sources = raw?.optJSONObject("sources") ?: return result
            for (key in sources.keys()) {
                // CyShineMusic preload only accepts music sources from its LX whitelist
                // (am has its own resolver and is not declared by third-party scripts).
                if (key !in kLxPlatformCodes) continue
                val platform = SourcePlatform.tryFromCode(key) ?: continue
                val value = sources.optJSONObject(key) ?: continue
                if (value.optString("type", "") != "music") continue
                val actions = value.optJSONArray("actions") ?: continue
                var hasMusicUrl = false
                for (index in 0 until actions.length()) {
                    if (actions.optString(index) == "musicUrl") { hasMusicUrl = true; break }
                }
                if (!hasMusicUrl) continue
                val qualities = mutableListOf<MusicQuality>()
                val rawQualities = value.optJSONArray("qualitys")
                if (rawQualities != null) {
                    for (index in 0 until rawQualities.length()) {
                        val quality = MusicQuality.tryFromCode(rawQualities.optString(index)) ?: continue
                        if (quality !in qualities) qualities.add(quality)
                    }
                }
                result[platform] = qualities.toList()
            }
            return result
        }
    }
}

internal data class MusicSourceState(
    val records: List<MusicSourceRecord> = emptyList(),
    val enabledIds: List<String> = emptyList(),
    val activatingId: String? = null,
) {
    val enabledRecords: List<MusicSourceRecord>
        get() {
            val byId = records.associateBy { it.id }
            return enabledIds.mapNotNull { byId[it] }
        }

    val primary: MusicSourceRecord? get() = enabledRecords.firstOrNull()
    fun isEnabled(id: String): Boolean = id in enabledIds
    fun priorityOf(id: String): Int? = enabledIds.indexOf(id).takeIf { it >= 0 }?.plus(1)

    fun enabledFor(platform: SourcePlatform): List<MusicSourceRecord> =
        enabledRecords.filter { it.supports(platform) }.distinctBy { it.id }

    fun copyWith(
        records: List<MusicSourceRecord>? = null,
        enabledIds: List<String>? = null,
        activatingId: String? = null,
        clearActivating: Boolean = false,
    ) = MusicSourceState(
        records = records ?: this.records,
        enabledIds = enabledIds ?: this.enabledIds,
        activatingId = if (clearActivating) null else activatingId ?: this.activatingId,
    )
}

internal data class MusicSourceUpdateNotice(
    val sourceId: String,
    val sourceKey: String,
    val log: String,
    val updateUrl: String,
) {
    fun matches(record: MusicSourceRecord): Boolean = sourceId == record.id && sourceKey == record.runtimeKey

    companion object {
        fun fromEvent(event: JSONObject?): MusicSourceUpdateNotice? {
            if (event == null) return null
            val sourceId = event.optString("sourceId", "")
            val sourceKey = event.optString("sourceKey", "")
            val rawUpdateUrl = event.optString("updateUrl", "")
            if (sourceId.isEmpty() || sourceKey.isEmpty() || rawUpdateUrl.isEmpty() || rawUpdateUrl.length > 4096) return null
            val updateUrl = rawUpdateUrl.trim()
            val parsed = runCatching { java.net.URI(updateUrl) }.getOrNull() ?: return null
            if (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrEmpty()) return null
            val log = event.optString("log", "").trim().let { if (it.length > 16384) it.substring(0, 16384) else it }
            return MusicSourceUpdateNotice(sourceId, sourceKey, log, updateUrl)
        }
    }
}

internal class MusicSourceUpdates {
    private val received = mutableSetOf<String>()
    private val known = mutableMapOf<String, MusicSourceUpdateNotice>()
    private val listeners = mutableSetOf<(List<MusicSourceUpdateNotice>) -> Unit>()
    var notices: List<MusicSourceUpdateNotice> = emptyList()
        private set

    fun addListener(listener: (List<MusicSourceUpdateNotice>) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (List<MusicSourceUpdateNotice>) -> Unit) { listeners.remove(listener) }

    @Synchronized fun receive(notice: MusicSourceUpdateNotice) {
        known[notice.sourceId] = notice
        val identity = "${notice.sourceKey}\u0000${notice.updateUrl}\u0000${notice.log}"
        if (!received.add(identity)) return
        notices = (notices + notice)
        listeners.toList().forEach { runCatching { it(notices) } }
    }

    @Synchronized fun latestFor(record: MusicSourceRecord): MusicSourceUpdateNotice? {
        val notice = known[record.id]
        return notice?.takeIf { it.matches(record) }
    }

    @Synchronized fun showAgain(notice: MusicSourceUpdateNotice) {
        notices = listOf(notice) + notices.filter { it.sourceId != notice.sourceId }
        listeners.toList().forEach { runCatching { it(notices) } }
    }

    @Synchronized fun dismiss(notice: MusicSourceUpdateNotice) {
        notices = notices.filter { it != notice }
        listeners.toList().forEach { runCatching { it(notices) } }
    }

    @Synchronized fun clear() { notices = emptyList(); known.clear() }
}

// CyShineMusic quality selection helpers (music_url_resolver.dart).
internal fun chooseMusicSourceQuality(
    requested: MusicQuality,
    sourceQualities: Iterable<MusicQuality>,
    trackQualities: Iterable<MusicQuality>,
): MusicQuality {
    val rankedSupported = rankMusicSourceQualities(sourceQualities)
    if (rankedSupported.isEmpty()) return requested
    val supported = rankedSupported.toSet()
    if (supported.contains(requested)) return requested
    val available = trackQualities.toSet()
    val candidates = rankedSupported.filter { available.isEmpty() || available.contains(it) }
    if (candidates.isEmpty()) throw IllegalStateException("歌曲与音源没有可用的共同音质")
    val requestedRank = kSourceQualityRank.indexOf(requested)
    for (quality in candidates) {
        if (kSourceQualityRank.indexOf(quality) >= requestedRank) return quality
    }
    return candidates.first()
}

/** Same nearest-tier tie break as SourceQuality.choices. Network caps apply in the resolver. */
internal fun musicSourceQualityFallbacks(
    requested: MusicQuality,
    sourceQualities: Iterable<MusicQuality>,
): List<MusicQuality> {
    val rank = SourceQuality.codeRank(requested.code) ?: return listOf(requested)
    return (listOf(requested) + sourceQualities).distinct().sortedWith(
        compareBy<MusicQuality> { kotlin.math.abs((SourceQuality.codeRank(it.code) ?: rank) - rank) }
            .thenBy { it != requested }
            .thenBy { SourceQuality.tieRank(rank, SourceQuality.codeRank(it.code) ?: rank) }
            .thenBy { if (it == MusicQuality.FLAC) 0 else 1 }
    )
}

internal fun highestMusicSourceQuality(
    sourceQualities: Iterable<MusicQuality>,
    trackQualities: Iterable<MusicQuality> = emptyList(),
): MusicQuality {
    val rankedSource = rankMusicSourceQualities(sourceQualities)
    if (rankedSource.isNotEmpty()) return rankedSource.first()
    val rankedTrack = rankMusicSourceQualities(trackQualities)
    return rankedTrack.firstOrNull() ?: MusicQuality.K128
}

internal fun rankMusicSourceQualities(qualities: Iterable<MusicQuality>): List<MusicQuality> {
    val values = qualities.toSet()
    return kSourceQualityRank.filter { values.contains(it) }
}

internal class MusicSourceRuntimeException(message: String) : Exception(message) {
    override fun toString(): String = message.orEmpty()
}

internal class MusicSourceFallbackException(val failures: List<MusicSourceAttemptFailure>, val completed:Boolean = false) : Exception() {
    override val message: String
        get() {
            if (failures.isEmpty()) return "本轮未取得播放地址"
            val last = failures.last()
            val suffix = last.quality?.let { " ${it.code}" } ?: ""
            return "本轮未取得播放地址（已尝试 ${failures.size} 次）：${last.source.name}$suffix：${last.error}"
        }
}

internal class MusicSourceFallbackCancelledException : Exception()

internal data class MusicSourceAttemptFailure(
    val source: MusicSourceRecord,
    val quality: MusicQuality?,
    val error: Throwable,
)

internal data class MusicSourceFallbackResult<T>(
    val source: MusicSourceRecord,
    val value: T,
    val attemptedSourceIds: List<String> = emptyList(),
)

internal data class ResolvedMusicUrl(
    val url: String,
    val quality: MusicQuality,
    val fileName: String = "",
    val headers: Map<String,String> = emptyMap(),
    val expiresAt: Long = 0L,
    val requested: MusicQuality = quality,
    val reported: MusicQuality? = null,
    val operation: String = "",
)

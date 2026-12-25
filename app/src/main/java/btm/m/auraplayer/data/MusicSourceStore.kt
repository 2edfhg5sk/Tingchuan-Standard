// Ported from CyShineMusic lib/core/music_sources/music_source_store.dart.
package btm.m.auraplayer.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal const val MUSIC_SOURCE_RECORDS_KEY = "music_source_records_v1"
internal const val MUSIC_SOURCE_ACTIVE_ID_KEY = "active_music_source_id_v1"
internal const val MUSIC_SOURCE_ENABLED_IDS_KEY = "enabled_music_source_ids_v2"

internal class MusicSourceStore(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("music_source", Context.MODE_PRIVATE)
    private val root = File(this.context.filesDir, "music_sources")

    fun scriptFile(id: String): File {
        require(id.isNotEmpty() && id.all { it in 'a'..'f' || it in '0'..'9' }) { "无效的音源 ID" }
        return File(root, "$id.js")
    }

    @Synchronized
    fun load(): MusicSourceState {
        MusicSourceLog.store("load start")
        val records = mutableListOf<MusicSourceRecord>()
        val raw = prefs.getString(MUSIC_SOURCE_RECORDS_KEY, null)
        if (!raw.isNullOrEmpty()) {
            try {
                records.addAll(MusicSourceStoreCodec.available(raw, { scriptFile(it).isFile }) { index, reason ->
                    MusicSourceLog.store("load skipped record index=$index reason=$reason")
                })
            } catch (error: Exception) {
                // A corrupt index must not prevent the app from starting.
                MusicSourceLog.store("load corrupt index: ${error.javaClass.simpleName}")
            }
        }
        if (records.isEmpty() && !prefs.getBoolean("legacy_migrated_v1", false)) {
            val migrated = migrateLegacy()
            if (migrated != null) {
                save(migrated)
                MusicSourceLog.store("legacy migration records=${migrated.records.size} enabled=${migrated.enabledIds.size}")
                return migrated
            }
        }
        // Also import legacy fusion.script entries when the CyShine index exists but
        // is empty, so an upgrade without restart does not silently lose sources.
        if (records.isEmpty() && prefs.getBoolean("legacy_migrated_v1", false)) {
            val legacy = context.getSharedPreferences("fusion.script", Context.MODE_PRIVATE)
            if (legacy.getString("order", null).orEmpty().isNotBlank()) {
                prefs.edit().putBoolean("legacy_migrated_v1", false).commit()
                val migrated = migrateLegacy()
                if (migrated != null) {
                    save(migrated)
                    MusicSourceLog.store("legacy re-migration records=${migrated.records.size} enabled=${migrated.enabledIds.size}")
                    return migrated
                }
                prefs.edit().putBoolean("legacy_migrated_v1", true).commit()
            }
        }
        val availableIds = records.map { it.id }.toSet()
        val enabledIds = mutableListOf<String>()
        if (!prefs.contains(MUSIC_SOURCE_ENABLED_IDS_KEY)) {
            val storedActiveId = prefs.getString(MUSIC_SOURCE_ACTIVE_ID_KEY, null)
            if (storedActiveId != null && storedActiveId in availableIds) enabledIds.add(storedActiveId)
        } else {
            val stored = prefs.getString(MUSIC_SOURCE_ENABLED_IDS_KEY, "[]")
            val array = runCatching { JSONArray(stored) }.getOrElse { JSONArray() }
            for (index in 0 until array.length()) {
                val id = array.optString(index, "")
                if (id in availableIds && id !in enabledIds) {
                    enabledIds.add(id)
                }
            }
        }
        // Loading is read-only. A broken entry must not truncate the original index,
        // and a normal cold launch must not sync an identical index to disk.
        val state = MusicSourceState(records.toList(), enabledIds.toList())
        MusicSourceLog.store("load records=${records.size} enabled=${enabledIds.size} caps=${records.joinToString(",") { r -> "${r.id}:${r.capabilities.entries.joinToString("|") { e -> e.key.code + "=" + e.value.joinToString("/") { it.code } }}" }}")
        return state
    }

    @Synchronized
    fun save(state: MusicSourceState) {
        val array = JSONArray()
        state.records.forEachIndexed { _, record -> array.put(record.toJson()) }
        val enabled = JSONArray()
        state.enabledIds.forEach { enabled.put(it) }
        val editor = prefs.edit()
            .putString(MUSIC_SOURCE_RECORDS_KEY, array.toString())
            .putString(MUSIC_SOURCE_ENABLED_IDS_KEY, enabled.toString())
        val primaryId = state.enabledIds.firstOrNull()
        if (primaryId == null) editor.remove(MUSIC_SOURCE_ACTIVE_ID_KEY) else editor.putString(MUSIC_SOURCE_ACTIVE_ID_KEY, primaryId)
        val ok = editor.commit()
        if (!ok) throw java.io.IOException("无法保存音源列表")
        MusicSourceLog.store("save records=${state.records.size} enabled=${state.enabledIds.joinToString(",")} active=${primaryId.orEmpty()} ok=$ok")
    }

    @Synchronized
    fun writeScript(id: String, script: String) {
        require(script.toByteArray(Charsets.UTF_8).size <= kMaxMusicSourceScriptBytes) { "音源脚本不能超过 16 MiB" }
        val target = scriptFile(id)
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp")
        temporary.writeText(script, Charsets.UTF_8)
        // The files share a directory. Android's rename replaces the old file atomically.
        // A failed rename must leave the old script in place.
        if (!temporary.renameTo(target)) throw java.io.IOException("无法保存音源脚本")
        MusicSourceLog.store("writeScript id=$id bytes=${target.length()}")
    }

    @Synchronized
    fun readScript(id: String): String {
        val file = scriptFile(id)
        if (!file.isFile) throw java.io.FileNotFoundException("音源脚本文件不存在")
        return file.readText(Charsets.UTF_8)
    }

    @Synchronized
    fun deleteScript(id: String) {
        val file = scriptFile(id)
        if (file.exists()) file.delete()
        MusicSourceLog.store("deleteScript id=$id")
    }

    /** Atomic directory swap matching CyShineMusic MusicSourceStore.replaceAll. */
    @Synchronized
    fun replaceAll(state: MusicSourceState, scripts: Map<String, String>) {
        MusicSourceLog.backup("replaceAll begin records=${state.records.size} scripts=${scripts.size} enabled=${state.enabledIds.joinToString(",")}")
        val suffix = System.currentTimeMillis()
        val staging = File(context.filesDir, "music_sources.sync-stage-$suffix")
        val backup = File(context.filesDir, "music_sources.sync-backup-$suffix")
        staging.mkdirs()
        var hadRoot = false
        try {
            for ((id, script) in scripts) {
                File(staging, "$id.js").writeText(script, Charsets.UTF_8)
            }
            hadRoot = root.exists()
            if (hadRoot) {
                if (backup.exists()) backup.deleteRecursively()
                if (!root.renameTo(backup)) throw java.io.IOException("无法备份原有音源目录")
            }
            try {
                if (!staging.renameTo(root)) throw java.io.IOException("无法替换音源目录")
            } catch (error: Exception) {
                if (hadRoot && backup.exists()) {
                    if (root.exists()) root.deleteRecursively()
                    backup.renameTo(root)
                }
                throw error
            }
            try {
                save(state)
            } catch (error: Exception) {
                if (root.exists()) root.deleteRecursively()
                if (hadRoot && backup.exists()) backup.renameTo(root)
                throw error
            }
            try {
                if (backup.exists()) backup.deleteRecursively()
            } catch (_: Exception) {
                // A stale backup is harmless; the active directory is already valid.
            }
            MusicSourceLog.backup("replaceAll committed records=${state.records.size}")
        } finally {
            try {
                if (staging.exists()) staging.deleteRecursively()
            } catch (_: Exception) {
                // Best-effort cleanup must not turn a committed replacement into an error.
            }
        }
    }

    /**
     * Keep previously imported FusionScript sources after the CyShine engine migration.
     * Old scripts were stored under noBackupFilesDir/sources/<sha256> with fusion.script
     * preference keys order/code.<id>/name.<id>/kind.<id>/on.<id>.
     */
    private fun migrateLegacy(): MusicSourceState? {
        val old = context.getSharedPreferences("fusion.script", Context.MODE_PRIVATE)
        val order = old.getString("order", null).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val oldDir = File(context.noBackupFilesDir, "sources")
        MusicSourceLog.store("legacy migration check entries=${order.size}")
        val records = mutableListOf<MusicSourceRecord>()
        val enabled = mutableListOf<String>()
        var preferredId: String? = null
        val preferredOld = old.getString("preferred.source", null)
        for (key in order) {
            val code = old.getString("code.$key", null)
                ?: runCatching { File(oldDir, key).takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull()
                ?: continue
            if (code.toByteArray(Charsets.UTF_8).size !in 20..kMaxMusicSourceScriptBytes) continue
            val fallbackName = old.getString("name.$key", null).orEmpty().ifBlank { "原有音源" }
            val metadata = runCatching { MusicSourceMetadataParser.parse(code) }.getOrElse {
                MusicSourceMetadata(name = fallbackName.take(80), description = "", author = "")
            }
            val id = MusicSourceMetadataParser.id(metadata)
            if (records.any { it.id == id }) continue
            val now = System.currentTimeMillis()
            val record = MusicSourceRecord(
                id = id, name = metadata.name, description = metadata.description,
                author = metadata.author, homepage = metadata.homepage, version = metadata.version,
                origin = "", importedAt = now, updatedAt = now,
                capabilities = emptyMap(),
            )
            runCatching { writeScript(id, code) }.onFailure { continue }
            records.add(record)
            if (old.getBoolean("on.$key", true)) {
                enabled.add(id)
                if (key == preferredOld) preferredId = id
            }
            MusicSourceLog.metadata("legacy migrated oldKey=$key id=$id name=${metadata.name} author=${metadata.author}")
        }
        prefs.edit().putBoolean("legacy_migrated_v1", true).commit()
        if (records.isEmpty()) return null
        if (preferredId != null && preferredId in enabled) {
            enabled.remove(preferredId)
            enabled.add(0, preferredId)
        }
        return MusicSourceState(records, enabled)
    }
}

/** Pure-Kotlin test helpers shared with unit tests. */
internal object MusicSourceStoreCodec {
    /** One missing or unreadable entry must not hide valid siblings. */
    fun available(raw: String, exists: (String) -> Boolean,
                  ignored: (Int, String) -> Unit = { _, _ -> }): List<MusicSourceRecord> {
        val values = JSONArray(raw)
        val records = linkedMapOf<String, MusicSourceRecord>()
        for (index in 0 until values.length()) {
            val row = values.optJSONObject(index)
            if (row == null) {
                ignored(index, "invalid_record")
                continue
            }
            try {
                val record = MusicSourceRecord.fromJson(row)
                val id = record.id
                when {
                    id.isBlank() || !id.all { it in 'a'..'f' || it in '0'..'9' } -> ignored(index, "invalid_id")
                    id in records -> ignored(index, "duplicate")
                    !exists(id) -> ignored(index, "missing_file")
                    else -> records[id] = record
                }
            } catch (e: Exception) {
                ignored(index, e.javaClass.simpleName)
            }
        }
        return records.values.toList()
    }

    fun recordsToJson(records: List<MusicSourceRecord>): String = JSONArray().apply { records.forEach { put(it.toJson()) } }.toString()
    fun recordsFromJson(raw: String): List<MusicSourceRecord> {
        val array = JSONArray(raw)
        val list = mutableListOf<MusicSourceRecord>()
        for (index in 0 until array.length()) {
            array.optJSONObject(index)?.let { list.add(MusicSourceRecord.fromJson(it)) }
        }
        return list
    }
}

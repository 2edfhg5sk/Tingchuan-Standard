// Ported from CyShineMusic lib/core/music_sources/music_source_controller.dart.
// Persists records/scripts with CyShine metadata parsing, validates
// capabilities through the QuickJS runtime, applies updateAlert / origin-URL updates
// with rollback, and exports/restores backups atomically.
package btm.m.auraplayer.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal class MusicSourceController private constructor(context: Context) {
    private val app = context.applicationContext
    val store = MusicSourceStore(app)
    val runtime = MusicSourceRuntime(app)
    val tester = MusicSourceRuntime(app, runtime.updates)
    val downloader by lazy { MusicSourceRuntime(app, runtime.updates) }
    // Two independent playback contexts retain hot scripts. Tests, downloads
    // and update checks never borrow either context.
    private val playbackSlots = Array(2) { MusicSourceRuntime(app, runtime.updates) }
    fun playbackFor(id: String) = playbackSlots[id.hashCode() and 1]
    private suspend fun releaseSource(id:String) {
        playbackFor(id).releaseIfLoaded(id)
        tester.releaseIfLoaded(id)
        downloader.releaseIfLoaded(id)
        runtime.releaseIfLoaded(id)
    }
    val updates = runtime.updates

    @Volatile private var state: MusicSourceState = MusicSourceState()
    @Volatile private var initialized = false
    // A state snapshot must not be applied after a concurrent edit. Reads, playback,
    // downloads and script engines remain independent of the writer queue.
    private val edits = Mutex()

    companion object {
        @Volatile private var instance: MusicSourceController? = null
        fun get(context: Context): MusicSourceController =
            instance ?: synchronized(this) {
                instance ?: MusicSourceController(context.applicationContext).also { instance = it }
            }

        /** Test-only reset. */
        internal fun resetForTests() { synchronized(this) { instance?.playbackSlots?.forEach { it.disposeSafely() }; instance?.runtime?.engine?.dispose(); instance?.tester?.engine?.dispose(); instance?.downloader?.engine?.dispose(); instance = null } }
    }

    private val downloadClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true).followSslRedirects(true)
            .dns(okhttp3.Dns.SYSTEM)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    @Synchronized
    fun state(): MusicSourceState {
        val current = instance
        val target = current ?: this
        if (target !== this) return target.state()
        if (!initialized) {
            val stored = store.load()
            state = refreshLegacyCapabilities(stored)
            initialized = true
        }
        return state
    }

    @Synchronized
    internal fun resetInMemory() {
        val stored = store.load()
        state = refreshLegacyCapabilities(stored)
        initialized = true
    }

    @Synchronized
    internal fun applyState(next: MusicSourceState, persist: Boolean = true) {
        state = next
        initialized = true
        if (persist) store.save(next)
    }


    private fun refreshLegacyCapabilities(stored: MusicSourceState): MusicSourceState {
        // Older records keep lazy validation; only mismatched capability versions refresh.
        val needsRefresh = stored.enabledRecords.any { it.capabilitiesVersion < kMusicSourceCapabilitiesVersion }
        if (!needsRefresh) return stored
        MusicSourceLog.capability("refresh legacy capabilities enabled=${stored.enabledIds.size}")
        return stored
    }

    private fun current(): MusicSourceState = state()

    private suspend fun <T> change(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        val start = android.os.SystemClock.elapsedRealtime()
        if (edits.isLocked) MusicSourceLog.store("mutation queued")
        edits.withLock {
            val wait = android.os.SystemClock.elapsedRealtime() - start
            if (wait > 0) MusicSourceLog.store("mutation started queueMs=$wait")
            block()
        }
    }

    private fun commit(next: MusicSourceState, previous: MusicSourceState) {
        state = next
        try { store.save(next) } catch (e: Exception) {
            state = previous.copyWith(clearActivating = true)
            runCatching { store.save(state) }
            throw e
        }
        if(next.enabledIds!=previous.enabledIds || next.enabledRecords.map { it.runtimeKey }!=previous.enabledRecords.map { it.runtimeKey })
            (app as? btm.m.auraplayer.AuraApplication)?.let { owner ->
                owner.mainExecutor.execute { owner.skipHistory.recent.clear() }
            }
    }

    suspend fun importScript(script: String, origin: String): MusicSourceRecord = change {
        val importStart = android.os.SystemClock.elapsedRealtime()
        val fingerprint = FusionScript.digest(script)
        MusicSourceLog.metadata("begin sha256=$fingerprint bytes=${script.toByteArray().size} channel=${if(origin.isBlank()) "local" else "network"}")
        val metadata = try {
            MusicSourceMetadataParser.parse(script)
        } catch (error: Exception) {
            MusicSourceLog.failure("metadata sha256=$fingerprint", error)
            throw MusicSourceRuntimeException(error.message ?: "音源脚本格式无效")
        }
        val id = MusicSourceMetadataParser.id(metadata)
        MusicSourceLog.metadata("parse ok id=$id name=${metadata.name} author=${metadata.author} version=${metadata.version} origin=${origin.take(160)}")
        val snapshot = current()
        val previous = snapshot.records.firstOrNull { it.id == id }
        val now = maxOf(System.currentTimeMillis(), (previous?.updatedAt ?: 0L) + 1L)
        val record = MusicSourceRecord(
            id = id, name = metadata.name, description = metadata.description,
            author = metadata.author, homepage = metadata.homepage, version = metadata.version,
            origin = MusicSourceMetadataParser.pluginField(script,"srcUrl").takeIf { it.startsWith("https://") } ?: origin, importedAt = previous?.importedAt ?: now, updatedAt = now,
            capabilities = emptyMap(), lastError = "初始化未完成，请重新启用",
        )
        // A newly saved version cannot inherit the previous script's capabilities or
        // silently remain active if validation is cancelled or the process exits.
        val previousPosition = snapshot.enabledIds.indexOf(id)
        val previousScript = if (previous == null) null else store.readScript(id)
        val records = if (previous == null) snapshot.records + record else replaceRecord(snapshot.records, record)
        val next = snapshot.copyWith(records = records, enabledIds = snapshot.enabledIds - id)
        store.writeScript(id, script)
        try {
            commit(next, snapshot)
        } catch (e: Exception) {
            if (previousScript != null) store.writeScript(id, previousScript)
            throw e
        }
        ScriptKinds.remember(app, record, script)
        if (previous != null) FusionScript.clearRoutes()
        MusicSourceLog.store("import id=$id name=${metadata.name} records=${next.records.size}")
        try { activateInternal(id, previousPosition) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { MusicSourceLog.failure("saved inactive id=$id",e) }
        val after = current()
        MusicSourceLog.store("import end id=$id saved=true enabled=${after.isEnabled(id)} sha256=$fingerprint elapsedMs=${android.os.SystemClock.elapsedRealtime()-importStart}")
        after.records.firstOrNull { it.id == id } ?: record
    }

    suspend fun activate(id: String) = change { activateInternal(id) }

    private fun needsCapabilityRefresh(record: MusicSourceRecord): Boolean =
        record.capabilities.isEmpty() || record.lastError != null || record.capabilitiesVersion < kMusicSourceCapabilitiesVersion

    /** Refresh an enabled legacy record whose capability declaration was not persisted yet. */
    suspend fun ensureValidated(record: MusicSourceRecord, onLoading: () -> Unit = {}): MusicSourceRecord {
        if (!needsCapabilityRefresh(record)) return record
        return change { refreshRecord(record, onLoading) }
    }

    private suspend fun refreshRecord(record: MusicSourceRecord, onLoading: () -> Unit): MusicSourceRecord {
        val snapshot = current()
        val latest = snapshot.records.firstOrNull { it.id == record.id } ?: return record
        if (!needsCapabilityRefresh(latest)) return latest
        return try {
            val ready = validate(latest, readEffectiveScript(latest), onLoading)
            val now = current()
            if (now.records.none { it.runtimeKey == latest.runtimeKey }) return latest
            val next = now.copyWith(records = replaceRecord(now.records, ready))
            commit(next, now)
            MusicSourceLog.capability("lazy refresh ok id=${ready.id} ${ready.capabilities.entries.joinToString(",") { it.key.code + "=" + it.value.joinToString("/") { q -> q.code } }}")
            ready
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            MusicSourceLog.capability("lazy refresh failed id=${latest.id} error=${error.message}")
            val failed = latest.copyWith(lastError = DiagnosticPrivacy.scrub(error.message ?: "初始化失败"))
            val now = current()
            if (now.records.none { it.runtimeKey == latest.runtimeKey }) return latest
            val next = now.copyWith(records = replaceRecord(now.records, failed))
            commit(next, now)
            failed
        }
    }

    private suspend fun activateInternal(id: String, previousPosition: Int = -1) {
        val snapshot = current()
        val record = snapshot.records.firstOrNull { it.id == id }
            ?: throw MusicSourceRuntimeException("音源不存在")
        val alreadyEnabled = snapshot.isEnabled(id)
        state = snapshot.copyWith(activatingId = id)
        val start = android.os.SystemClock.elapsedRealtime()
        MusicSourceLog.capability("activate start id=$id previous=$alreadyEnabled")
        try {
            val script = readEffectiveScript(record)
            val ready = validate(record, script)
            val next = snapshot.copyWith(
                records = replaceRecord(snapshot.records, ready),
                enabledIds = if (alreadyEnabled) snapshot.enabledIds else snapshot.enabledIds.toMutableList().apply {
                    add(previousPosition.takeIf { it in 0..size } ?: size, id)
                },
                clearActivating = true,
            )
            commit(next, snapshot)
            MusicSourceLog.capability("activate id=$id sources=${ready.capabilities.entries.joinToString(",") { it.key.code + "=" + it.value.joinToString("/") { q -> q.code } }}")
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            if (alreadyEnabled) state = snapshot.copyWith(clearActivating = true)
            else {
                val cancelled = record.copyWith(lastError = "初始化已取消，请重新启用")
                val inactive = snapshot.copyWith(records = replaceRecord(snapshot.records, cancelled), clearActivating = true)
                runCatching { commit(inactive, snapshot) }.onFailure { MusicSourceLog.failure("save cancelled id=$id", it) }
            }
            MusicSourceLog.capability("activation cancelled id=$id")
            throw cancel
        } catch (error: Exception) {
            runCatching { runtime.releaseIfLoaded(id) }
            val failed = record.copyWith(lastError = DiagnosticPrivacy.scrub(error.message ?: "初始化失败"))
            val next = snapshot.copyWith(
                records = replaceRecord(snapshot.records, failed),
                enabledIds = snapshot.enabledIds.filter { it != id },
                clearActivating = true,
            )
            commit(next, snapshot)
            MusicSourceLog.capability("activate failed id=$id error=${error.message}")
            throw if (error is MusicSourceRuntimeException) error else MusicSourceRuntimeException(error.message ?: "音源初始化失败")
        } finally {
            MusicSourceLog.capability("activate end id=$id enabled=" + current().isEnabled(id) + " elapsedMs=" + (android.os.SystemClock.elapsedRealtime()-start))
        }
    }

    private suspend fun validate(record: MusicSourceRecord, script: String, onLoading: () -> Unit = {}): MusicSourceRecord {
        val capabilities = tester.load(record, script, onLoading)
        if (capabilities.isEmpty()) {
            throw MusicSourceRuntimeException("音源没有声明可用的 musicUrl 能力")
        }
        return record.copyWith(
            capabilities = capabilities,
            capabilitiesVersion = kMusicSourceCapabilitiesVersion,
            clearLastError = true,
        )
    }

    /**
     * CyShineMusic scripts are read directly from the store. For the legacy Wan
     * template, inject the vault key at the exact pinned placeholder before execution.
     */
    private fun readEffectiveScript(record: MusicSourceRecord): String {
        val raw = store.readScript(record.id)
        if (FusionScript.isWanTemplateId(record.id)) {
            val key = SecureSession(app, "choravia.wan.v1", "choravia.wan.v1").read()
            if (key.isNotEmpty()) return FusionScript.injectWanKey(raw, key)
        }
        return raw
    }

    suspend fun deactivate(id: String) = change {
        val snapshot = current()
        if (!snapshot.isEnabled(id)) return@change
        releaseSource(id)
        val next = snapshot.copyWith(
            enabledIds = snapshot.enabledIds.filter { it != id },
            clearActivating = snapshot.activatingId == id,
        )
        commit(next, snapshot)
        MusicSourceLog.store("deactivate id=$id enabled=${next.enabledIds.size}")
    }

    suspend fun reorderEnabled(oldIndex: Int, newIndex: Int) {
        val ids = current().enabledIds
        val from = ids.getOrNull(oldIndex) ?: return
        val to = ids.getOrNull(newIndex) ?: return
        if (from == to) return
        change { moveEnabled(from, to) }
    }

    /** A menu or long-press can outlive the source snapshot. Validate IDs under the editing lock. */
    suspend fun reorderById(from:String,to:String,expected:List<String>):Boolean = change {
        val ids=current().enabledIds
        val shown=expected.toHashSet()
        if(from==to || from !in shown || to !in shown || ids.filter { it in shown }!=expected) return@change false
        moveEnabled(from,to)
        true
    }

    private fun moveEnabled(from: String, to: String) {
        val snapshot = current()
        val ids = snapshot.enabledIds.toMutableList()
        val destination = ids.indexOf(to)
        if (from == to || destination < 0 || !ids.remove(from)) return
        ids.add(destination, from)
        commit(snapshot.copyWith(enabledIds = ids), snapshot)
        MusicSourceLog.store("reorder from=${snapshot.enabledIds.indexOf(from)+1} to=${destination+1} count=${ids.size}")
    }

    suspend fun promoteToPrimary(id: String) = change {
        current().enabledIds.firstOrNull()?.let { moveEnabled(id, it) }
        Unit
    }

    suspend fun demotePrimary() = change {
        val ids = current().enabledIds
        if (ids.size > 1) moveEnabled(ids.first(), ids.last())
    }

    suspend fun remove(id: String) = change {
        val snapshot = current()
        if (snapshot.isEnabled(id)) releaseSource(id)
        val next = snapshot.copyWith(
            records = snapshot.records.filter { it.id != id },
            enabledIds = snapshot.enabledIds.filter { it != id },
            clearActivating = snapshot.activatingId == id,
        )
        commit(next, snapshot)
        store.deleteScript(id)
        ScriptKinds.forget(app, id)
        MusicSourceLog.store("remove id=$id records=${next.records.size} enabled=${next.enabledIds.size}")
    }

    suspend fun checkForUpdate(id: String, showAgain: Boolean = false): Boolean {
        val snapshot = current()
        val record = snapshot.records.firstOrNull { it.id == id }
            ?: throw MusicSourceRuntimeException("音源不存在")
        var notice = updates.latestFor(record)
        if (notice != null) {
            if (showAgain) updates.showAgain(notice)
            return true
        }
        val script = readEffectiveScript(record)
        var checkError: Throwable? = null
        try {
            runtime.checkForUpdates(record, script)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            checkError = error
            MusicSourceLog.update("updateAlert check failed id=$id ${error.message}")
        }
        val stillCurrent = current().records.any { it.id == id && it.runtimeKey == record.runtimeKey }
        if (!stillCurrent) return false
        notice = updates.latestFor(record)
        if (notice != null) {
            if (showAgain) updates.showAgain(notice)
            MusicSourceLog.update("updateAlert received id=$id url=${notice.updateUrl.take(160)}")
            return true
        }
        val parsedOrigin = runCatching { java.net.URI(record.origin.trim()) }.getOrNull()
        if (parsedOrigin != null && parsedOrigin.scheme in listOf("http", "https") && !parsedOrigin.host.isNullOrEmpty()) {
            val remote = downloadUpdate(record.origin)
            if (!current().records.any { it.id == id && it.runtimeKey == record.runtimeKey } || remote == script) return false
            val metadata = try { MusicSourceMetadataParser.parse(remote) } catch (error: Exception) {
                throw MusicSourceRuntimeException(error.message ?: "更新脚本格式无效")
            }
            if (MusicSourceMetadataParser.id(metadata) != record.id) {
                throw MusicSourceRuntimeException("原导入地址返回了不同的音源，请手动导入新版")
            }
            val oldVersion = record.version.ifEmpty { "未标注" }
            val newVersion = metadata.version.ifEmpty { "未标注" }
            val versionNote = if (metadata.version != record.version) "版本：$oldVersion → $newVersion"
            else "版本号未变化，但脚本内容已发生变化。"
            val originNotice = MusicSourceUpdateNotice(
                sourceId = record.id,
                sourceKey = record.runtimeKey,
                log = "从原导入 URL 检测到脚本更新。\n$versionNote\n\n作者未提供更新说明。",
                updateUrl = record.origin,
            )
            updates.receive(originNotice)
            if (showAgain) updates.showAgain(originNotice)
            MusicSourceLog.update("origin update detected id=$id version=$oldVersion->$newVersion")
            return true
        }
        checkError?.let { if (it is MusicSourceRuntimeException) throw it else throw MusicSourceRuntimeException(it.message ?: "更新检查失败") }
        return false
    }

    suspend fun checkAllForUpdates() {
        val records = current().records
        MusicSourceLog.update("checkAll start count=${records.size}")
        for (record in records) {
            try { checkForUpdate(record.id) }
            catch (e:kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                // An unreachable source must not stop checking the remaining ones.
                MusicSourceLog.update("check failed for source ${record.id}")
            }
        }
        MusicSourceLog.update("checkAll done")
    }

    private suspend fun downloadUpdate(url: String): String = withContext(Dispatchers.IO) {
        val parsed = runCatching { java.net.URI(url.trim()) }.getOrNull()
        if (parsed == null || parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrEmpty()) {
            throw MusicSourceRuntimeException("更新 URL 无效")
        }
        MusicSourceLog.update("download update url=${url.trim().take(200)}")
        val request = Request.Builder().url(url.trim())
            .header("Accept", "application/javascript, text/plain, */*")
            .build()
        try {
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw MusicSourceRuntimeException("下载更新失败（HTTP ${response.code}）")
                val body = response.body ?: throw MusicSourceRuntimeException("更新脚本为空")
                val bytes = body.byteStream().use { it.readNBytes(kMaxMusicSourceScriptBytes + 1) }
                if (bytes.size > kMaxMusicSourceScriptBytes) throw MusicSourceRuntimeException("音源脚本不能超过 16 MiB")
                if (bytes.isEmpty()) throw MusicSourceRuntimeException("更新脚本为空")
                MusicSourceLog.update("update downloaded bytes=${bytes.size}")
                return@withContext bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            }
        } catch (error: MusicSourceRuntimeException) {
            throw error
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            MusicSourceLog.update("update download failed ${error.javaClass.simpleName}: ${error.message}")
            throw MusicSourceRuntimeException("下载更新失败，请检查网络后重试")
        }
    }

    suspend fun updateScript(notice: MusicSourceUpdateNotice): Boolean {
        // Do not queue activation or reorder behind a network transfer. Recheck the
        // exact script version after the transfer, inside the same edit as the commit.
        if (current().records.none { notice.matches(it) }) throw MusicSourceRuntimeException("音源已发生变化，请使用新的更新通知")
        val script = downloadUpdate(notice.updateUrl)
        return change { installUpdate(notice, script) }
    }

    private suspend fun installUpdate(notice: MusicSourceUpdateNotice, script: String): Boolean {
        val snapshot = current()
        val record = snapshot.records.firstOrNull { it.id == notice.sourceId }
            ?: throw MusicSourceRuntimeException("音源已被删除")
        if (!notice.matches(record)) {
            throw MusicSourceRuntimeException("音源已发生变化，请使用新的更新通知")
        }
        state = snapshot.copyWith(activatingId = record.id)
        var previousScript: String? = null
        var replacing = false
        try {
            val metadata = try { MusicSourceMetadataParser.parse(script) } catch (error: Exception) {
                throw MusicSourceRuntimeException(error.message ?: "更新脚本格式无效")
            }
            if (MusicSourceMetadataParser.id(metadata) != record.id) {
                throw MusicSourceRuntimeException("更新脚本的名称或作者与当前音源不一致，请复制更新 URL 后手动导入")
            }
            previousScript = store.readScript(record.id)
            if (script == previousScript) return false
            FusionScript.clearRoutes()
            val now = maxOf(System.currentTimeMillis(), record.updatedAt + 1L)
            val candidate = MusicSourceRecord(
                id = record.id, name = metadata.name, description = metadata.description,
                author = metadata.author, homepage = metadata.homepage, version = metadata.version,
                origin = record.origin, importedAt = record.importedAt, updatedAt = now,
                capabilities = record.capabilities,
            )
            val ready = validate(candidate, script)
            val next = snapshot.copyWith(records = replaceRecord(snapshot.records, ready), clearActivating = true)
            // Only replace a usable script after the candidate has initialized.
            // Restore both the script and index if committing the update fails.
            replacing = true
            store.writeScript(record.id, script)
            store.save(next)
            state = next
            ScriptKinds.remember(app, ready, script)
            MusicSourceLog.update("update committed id=${record.id} version=${record.version}->${metadata.version}")
            return true
        } catch (error: Exception) {
            runCatching { runtime.disposeRuntime() }
            if (replacing && previousScript != null) {
                runCatching { store.writeScript(record.id, previousScript) }
                runCatching { store.save(snapshot) }
                MusicSourceLog.update("update rolled back id=${record.id} error=${error.message}")
            }
            state = snapshot
            if (error is CancellationException) throw error
            throw if (error is MusicSourceRuntimeException) error else MusicSourceRuntimeException(error.message ?: "音源更新失败")
        } finally {
            val latest = state
            if (latest.activatingId == record.id) state = latest.copyWith(clearActivating = true)
        }
    }

    suspend fun exportForSync(): JSONObject = exportSnapshot("WebDAV 同步")
    suspend fun exportForBackup(): JSONObject = exportSnapshot("配置导入")

    private suspend fun exportSnapshot(localOrigin: String): JSONObject = change {
        val current = current()
        val scripts = JSONObject()
        val records = JSONArray()
        for (record in current.records) {
            val script = store.readScript(record.id)
            scripts.put(record.id, script)
            val origin = record.origin.takeIf { raw ->
                val uri = runCatching { java.net.URI(raw.trim()) }.getOrNull()
                uri != null && uri.scheme in listOf("http", "https") && !uri.host.isNullOrEmpty()
            } ?: localOrigin
            val json = record.toJson(portableOrigin = origin)
            json.remove("lastError")
            records.put(json)
        }
        MusicSourceLog.backup("export records=${current.records.size} enabled=${current.enabledIds.size} localOrigin=$localOrigin")
        JSONObject()
            .put("records", records)
            .put("enabledIds", JSONArray(current.enabledIds))
            .put("scripts", scripts)
    }

    suspend fun applyFromSync(value: JSONObject) = applyFromBackup(value)

    suspend fun applyFromBackup(value: JSONObject) = change {
        val rawRecords = value.optJSONArray("records") ?: throw MusicSourceRuntimeException("备份音源数据不完整")
        val rawEnabledIds = value.optJSONArray("enabledIds") ?: throw MusicSourceRuntimeException("备份音源数据不完整")
        val rawScripts = value.optJSONObject("scripts") ?: throw MusicSourceRuntimeException("备份音源数据不完整")
        val scripts = linkedMapOf<String, String>()
        for (key in rawScripts.keys()) {
            val script = rawScripts.opt(key)
            if (script is String) scripts[key] = script
        }
        val parsedRecords = mutableListOf<MusicSourceRecord>()
        val ids = mutableSetOf<String>()
        try {
            for (index in 0 until rawRecords.length()) {
                val item = rawRecords.optJSONObject(index) ?: throw IllegalArgumentException()
                val record = MusicSourceRecord.fromJson(item)
                val script = scripts[record.id] ?: throw IllegalArgumentException()
                if (record.id.isEmpty() || !ids.add(record.id)) throw IllegalArgumentException()
                val metadata = MusicSourceMetadataParser.parse(script)
                if (MusicSourceMetadataParser.id(metadata) != record.id) throw IllegalArgumentException()
                parsedRecords.add(record)
            }
        } catch (error: Exception) {
            throw MusicSourceRuntimeException("备份音源脚本或索引无效")
        }
        val enabledIds = mutableListOf<String>()
        for (index in 0 until rawEnabledIds.length()) {
            val rawId = rawEnabledIds.optString(index, "")
            if (rawEnabledIds.opt(index) !is String || rawId !in ids) throw MusicSourceRuntimeException("备份启用音源列表无效")
            if (rawId !in enabledIds) enabledIds.add(rawId)
        }
        if (scripts.size != parsedRecords.size) throw MusicSourceRuntimeException("备份音源脚本数量不一致")
        val records = mutableListOf<MusicSourceRecord>()
        try {
            for (record in parsedRecords) {
                records.add(validate(record, scripts.getValue(record.id)))
            }
        } catch (error: Exception) {
            runCatching { runtime.disposeRuntime() }
            if (error is CancellationException || error is MusicSourceRuntimeException) throw error
            throw MusicSourceRuntimeException("备份音源脚本初始化失败")
        }
        val next = MusicSourceState(records.toList(), enabledIds.toList())
        runCatching { runtime.disposeRuntime() }
        store.replaceAll(next, scripts)
        FusionScript.clearRoutes()
        state = next
        for (record in next.records) ScriptKinds.remember(app, record, scripts.getValue(record.id))
        MusicSourceLog.backup("restore ok records=${records.size} enabled=${enabledIds.size}")
    }

    /** Validate every imported/restored script against the runtime before saving. */
    suspend fun validateForImport(script: String, metadata: MusicSourceMetadata): Map<SourcePlatform, List<MusicQuality>> {
        val id = MusicSourceMetadataParser.id(metadata)
        val now = System.currentTimeMillis()
        val record = MusicSourceRecord(
            id = id, name = metadata.name, description = metadata.description,
            author = metadata.author, homepage = metadata.homepage, version = metadata.version,
            origin = "", importedAt = now, updatedAt = now, capabilities = emptyMap(),
        )
        return runtime.load(record, script)
    }

    private fun replaceRecord(records: List<MusicSourceRecord>, replacement: MusicSourceRecord): List<MusicSourceRecord> =
        records.map { if (it.id == replacement.id) replacement else it }
}

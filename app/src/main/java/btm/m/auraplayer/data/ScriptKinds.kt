// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Presentation hints only. Playback capabilities still come from the script's declaration. */
internal object ScriptKinds {
    enum class Kind(val code: String) { LX("lx"), MUSIC_FREE("mf"), LYRICS("lyrics") }
    private const val PREFS = "music_source_display_v1"
    private val preparing = Mutex()

    fun classify(text: String): Kind = when {
        "getMediaSource" in text -> Kind.MUSIC_FREE
        "getLyric" in text && "EVENT_NAMES" !in text -> Kind.LYRICS
        else -> Kind.LX
    }

    fun fromCache(record: MusicSourceRecord, value: String?): Kind? {
        if (value == null || value.substringBeforeLast(':') != record.runtimeKey) return null
        return Kind.entries.firstOrNull { it.code == value.substringAfterLast(':') }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun remember(context: Context, record: MusicSourceRecord, script: String): Kind {
        val kind = classify(script)
        prefs(context).edit().putString(record.id, record.runtimeKey + ":" + kind.code).apply()
        return kind
    }
    fun forget(context: Context, id: String) { prefs(context).edit().remove(id).apply() }

    fun get(context: Context, record: MusicSourceRecord): Kind? {
        fromCache(record, prefs(context).getString(record.id, null))?.let { return it }
        if (Looper.getMainLooper() == Looper.myLooper()) return null
        val controller = MusicSourceController.get(context)
        val code = try { controller.store.readScript(record.id) } catch (_: java.io.IOException) { return null }
        if (controller.state().records.none { it.runtimeKey == record.runtimeKey }) return null
        return remember(context, record, code)
    }

    // Older indices do not carry type information. Fill the sidecar once, off the UI thread.
    // No script is evaluated here, no network or media is opened, and order is unchanged.
    suspend fun prepare(context: Context) = withContext(Dispatchers.IO) {
        preparing.withLock {
            val state = MusicSourceController.get(context).state()
            val records = state.enabledRecords + state.records.filterNot { state.isEnabled(it.id) }
            for (record in records) {
                ensureActive()
                get(context, record)
            }
        }
    }
}

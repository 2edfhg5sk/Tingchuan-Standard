// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.SharedPreferences
import org.json.JSONArray

/** Old snapshots may have multiple storage keys for the same media identity.
 * Keep the first occurrence (newest history entry) without changing the saved queue or library. */
internal fun restoreLibraryRows(keys: Iterable<String>, load: (String) -> Song?): List<Song> {
    val seen = hashSetOf<String>()
    var dropped = 0
    val rows = buildList {
        for (key in keys) {
            val song = load(key) ?: continue
            if (song.uri.isBlank() || (song.isCatalog && !validRecentKey(song.provider, song.key)) || !seen.add(song.key)) {
                dropped++
            } else add(song)
        }
    }
    if (dropped > 0) AppJournal.record(AppEvent.RESTORED_ROWS, number = dropped)
    return rows
}

internal fun decodeLocalPlaylists(raw: String?): List<LocalPlaylist> {
    val array = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
    val seen = hashSetOf<String>()
    return buildList {
        for (index in 0 until array.length()) {
            val row = array.optJSONObject(index) ?: continue
            val id = row.optString("id").takeIf { it.isNotBlank() && it != "null" } ?: continue
            val name = row.optString("name").takeIf { it.isNotBlank() && it != "null" } ?: continue
            val ids = row.optJSONArray("songs") ?: continue
            if (!seen.add(id)) continue
            val keys = (0 until ids.length()).mapNotNull { (ids.opt(it) as? String)?.takeIf(String::isNotBlank) }
            add(LocalPlaylist(id, name, keys))
        }
    }
}

/** Read-only compatibility at the settings/library boundary. Avoid rewriting a whole store
 * when one field was serialized with another type. Normal reads never copy the preference map. */
internal class LibraryPreferences(private val store: SharedPreferences) {
    private val notified = java.util.concurrent.atomic.AtomicBoolean()
    fun edit() = store.edit()
    fun contains(key: String) = store.contains(key)
    private inline fun <T> compatible(key: String, read: () -> T, legacy: (Any?) -> T): T = try {
        read()
    } catch (_: ClassCastException) {
        if (notified.compareAndSet(false, true)) AppJournal.record(AppEvent.LEGACY_PREFERENCE)
        legacy(store.all[key])
    }
    fun getBoolean(key: String, default: Boolean) = compatible(key, { store.getBoolean(key, default) }) {
        when (it) { "true", "1", 1 -> true; "false", "0", 0 -> false; else -> default }
    }
    fun getString(key: String, default: String?) = compatible(key, { store.getString(key, default) }) { default }
    fun getStringSet(key: String, default: Set<String>?): Set<String>? = compatible(key, { store.getStringSet(key, default) }) {
        val array = (it as? String)?.let { raw -> runCatching { JSONArray(raw) }.getOrNull() }
        if (array == null) default else (0 until array.length()).mapNotNull { i -> array.opt(i) as? String }.toSet()
    }
    fun getInt(key: String, default: Int) = compatible(key, { store.getInt(key, default) }) { it?.toString()?.toIntOrNull() ?: default }
    fun getLong(key: String, default: Long) = compatible(key, { store.getLong(key, default) }) { it?.toString()?.toLongOrNull() ?: default }
    fun getFloat(key: String, default: Float) = compatible(key, { store.getFloat(key, default) }) {
        it?.toString()?.toFloatOrNull() ?: default
    }.takeIf { it.isFinite() } ?: default
}

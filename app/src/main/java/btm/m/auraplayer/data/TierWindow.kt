// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Ephemeral playback hints only, never persisted or shared with downloads. */
internal class TierWindow<T> {
    data class Key(val track:String, val duration:Long, val source:String, val level:String)
    private data class Entry<T>(val time:Long, val value:T?, val ttl:Long)
    private val entries = linkedMapOf<Key,Entry<T>>()

    @Synchronized fun remember(key:Key, value:T?, now:Long, ttlMs:Long = 60000L) {
        entries.remove(key)
        entries[key]=Entry(now,value,ttlMs.coerceIn(0,60000))
        if (entries.size > 48) entries.remove(entries.keys.first())
    }
    private fun recent(key:Key, now:Long):Entry<T>? {
        val entry=entries[key] ?: return null
        val ttl=if (entry.value==null) 30000L else entry.ttl
        if (now-entry.time in 0 until ttl) return entry
        entries.remove(key)
        return null
    }
    @Synchronized fun hit(key:Key, now:Long):T? = recent(key,now)?.value
    // Only positive, short-lived playback entries from the same network class.
    @Synchronized fun anyAuto(track:String,duration:Long,source:String,cap:String,now:Long):T? {
        val keys=entries.keys.filter { it.track==track && it.duration==duration && it.source==source &&
            it.level.startsWith("auto:") && it.level.substringAfterLast(':')==cap }
        return keys.asReversed().firstNotNullOfOrNull { recent(it,now)?.value }
    }
    @Synchronized fun cooling(key:Key, now:Long):Boolean = recent(key,now)?.let { it.value==null } == true
    // A late probe must not evict a newer result for the same key.
    @Synchronized fun reject(key:Key,checked:T,now:Long) {
        if(entries[key]?.value === checked) remember(key,null,now)
    }
    @Synchronized fun discard(key: Key, checked: T) {
        if (entries[key]?.value === checked) entries.remove(key)
    }
    @Synchronized fun invalidateTrack(source:String,track:String) { entries.keys.removeAll { it.source==source && it.track==track } }
    @Synchronized fun invalidate(source:String) { entries.keys.removeAll { it.source==source } }
    @Synchronized fun clear() { entries.clear() }
}

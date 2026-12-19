// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics;

import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded provider cache. A late miss must never erase a successful retry. */
final class LyricResultCache<T> {
    private static final long MISS_NANOS = 30_000_000_000L;
    private static final class Entry<T> {
        final T value;
        final long at;
        Entry(T value, long at) { this.value = value; this.at = at; }
    }
    private final Map<String, Entry<T>> entries;
    private final T miss;
    LyricResultCache(int limit, T miss) {
        this.miss = miss;
        entries = new LinkedHashMap<String, Entry<T>>(limit + 1, .75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, LyricResultCache.Entry<T>> e) {
                return size() > limit;
            }
        };
    }

    synchronized T get(String key, boolean retry, long now) {
        Entry<T> e = entries.get(key);
        if (e == null) return null;
        if (e.value == miss && (retry || now - e.at >= MISS_NANOS)) {
            entries.remove(key);
            return null;
        }
        return e.value;
    }

    synchronized void put(String key, T value) {
        Entry<T> old = entries.get(key);
        if (value == miss && old != null && old.value != miss) return;
        entries.put(key, new Entry<>(value, System.nanoTime()));
    }
}

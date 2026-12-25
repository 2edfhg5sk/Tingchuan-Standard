// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** In-memory only. A shared URL is not an identity for script-provided request headers. */
class AudioRequestHeaders internal constructor(headers: Map<String, String>) {
    internal val values: Map<String, String> = java.util.Collections.unmodifiableMap(LinkedHashMap(headers))
    override fun toString() = "AudioRequestHeaders(size=" + values.size + ")"
}

/** Media3 may reopen the same item for a seek. Keep recently used bindings across those opens. */
internal class PlaybackHeaderBindings(private val limit: Int = 512) {
    init { require(limit > 0) }
    private val bindings = LinkedHashMap<String, AudioRequestHeaders>(16, .75f, true)

    @Synchronized fun bind(key: String, headers: AudioRequestHeaders?) {
        if (headers == null || headers.values.isEmpty()) {
            bindings.remove(key)
            return
        }
        bindings[key] = headers
        if (bindings.size > limit) bindings.remove(bindings.keys.first())
    }

    @Synchronized fun get(key: String): Map<String, String> = bindings[key]?.values.orEmpty()
    @Synchronized fun clear() = bindings.clear()
}

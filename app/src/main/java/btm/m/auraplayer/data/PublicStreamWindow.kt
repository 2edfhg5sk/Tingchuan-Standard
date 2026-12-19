package btm.m.auraplayer.data

/** Player-local handoff of the exact public CDN response. Never shared with downloads,
 * logins or previews. A fresh URL (including its query) always gets different bytes. */
internal class PublicStreamWindow(private val now: () -> Long) {
    private data class Key(val provider: String, val track: String, val level: String)
    private class Ticket(val at: Long, val url: String)
    private val entries = LinkedHashMap<Key, Ticket>()
    private var epoch = 0L

    fun resolve(provider: String, track: String, level: String, load: () -> String?): String? {
        require(provider == KW || provider == BD)
        val key = Key(provider, track, level)
        val stamp = now()
        val generation = synchronized(this) {
            entries[key]?.takeIf { stamp - it.at in 0 until 45000L }?.let { return it.url }
            epoch
        }
        // Never block a foreground open behind a speculative fetch.
        val url = load() ?: return null
        synchronized(this) {
            if (generation == epoch && now() - stamp in 0 until 45000L) {
                entries.remove(key)
                entries[key] = Ticket(stamp, url)
                if (entries.size > 3) entries.remove(entries.keys.first())
            }
        }
        return url
    }

    @Synchronized fun invalidate(provider: String, track: String?) {
        if (provider != KW && provider != BD) return
        epoch++
        entries.keys.removeAll { it.provider == provider && it.track == track }
    }
}

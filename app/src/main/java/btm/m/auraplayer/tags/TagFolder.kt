// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.tags

import android.content.Context
import android.net.Uri
import btm.m.auraplayer.data.Song
import kotlinx.coroutines.*

/** Only exact audio rows from the current scan. Never derive paths from a filename. */
internal class TagFolder(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val accepted = mutableMapOf<String, Long>()
    private var requested = emptyMap<String, Long>()
    val count get() = accepted.size
    init {
        // Release only bits originally acquired for the discontinued folder workflow.
        val old = context.getSharedPreferences("tags.directory.v1", 0)
        val owned = old.getInt("owned", 0)
        val uri = old.getString("tree", null)
        if (uri != null && owned != 0) runCatching {
            resolver.releasePersistableUriPermission(Uri.parse(uri), owned)
        }
        if (uri != null) old.edit().remove("tree").remove("owned").apply()
    }

    fun next(rows: List<Song>): List<Uri> {
        requested = rows.asSequence().filter { !it.cloud && !it.provider.startsWith("workshop:") &&
            it.duration > 0 && supported(it.uri, it.fileName) && !allows(it) }
            .distinctBy { it.uri }.take(500).associate { it.uri to it.modified }
        return requested.keys.map(Uri::parse)
    }
    fun complete(ok: Boolean) {
        if (ok) accepted.putAll(requested)
        requested = emptyMap()
    }
    fun clear() { accepted.clear(); requested = emptyMap() }
    fun allows(song: Song) = !song.cloud && accepted[song.uri] == song.modified &&
        supported(song.uri, song.fileName)
    fun forget(song: Song) { accepted.remove(song.uri) }

    suspend fun stage(song: Song, tags: AudioTagDocument, added: Map<AudioTagField,String> = emptyMap(), expected:ByteArray?=null, undoCover:Boolean=false): PreparedTagEdit? {
        if (!allows(song)) return null
        val destination = Uri.parse(song.uri)
        // The system grant can lapse while the app remains alive. Do not truncate.
        withContext(Dispatchers.IO) {
            checkNotNull(resolver.openFileDescriptor(destination,"rw")).close()
        }
        val session = LocalAudioTags.load(context,song)
        var keep = false
        try {
            if (expected!=null) check(expected.contentEquals(LocalAudioTags.fingerprint(session.originalFile))) {
                "TAG_CHANGED_AFTER_MATCH"
            }
            if (undoCover) check(expected!=null && session.original.cover!=null) { "TAG_CHANGED_AFTER_MATCH" }
            val start=if (undoCover) session.original.copy(cover=null) else session.original
            val draft = PlaybackTags.revise(start, added, tags)
            if (draft == session.original) return null
            val writable = TagEditSession(destination,session.directory,session.originalFile,session.original,session.path)
            return LocalAudioTags.prepare(writable,draft).also { keep = true }
        } finally { if (!keep) session.close() }
    }

    companion object {
        private val audio = Regex("content://media/[a-zA-Z0-9_-]+/audio/media/[1-9][0-9]*")
        fun supported(uri: String, name: String) = audio.matches(uri) &&
            name.substringAfterLast('.', "").lowercase() in setOf("mp3","flac","m4a","ogg","opus","wav")
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.tags

import android.content.SharedPreferences
import btm.m.auraplayer.data.Song
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** One writer, one pending MediaStore write. Never clear the previous batch in prepare(). */
internal class TagJournal(private val store: SharedPreferences) {
    companion object {
        const val PENDING = "write.v2"
        private const val REVIEW = "review:"
        private val media = Regex("content://media/[a-zA-Z0-9_-]+/audio/media/[1-9][0-9]*")

        internal data class Write(
            val uri: String, val before: ByteArray, val after: ByteArray,
            val receipt: String?, val review: String?, val first: Boolean
        ) {
            init {
                require(media.matches(uri) && before.size == 32 && after.size == 32)
                require(!after.contentEquals(before))
                if (receipt != null) require(TagReceipt.decode(receipt)?.second?.contentEquals(after) == true)
                require(!first || receipt != null)
                require(review == null || receipt != null)
            }
            fun encode() = JSONObject().put("uri",uri)
                .put("before",Base64.getEncoder().encodeToString(before))
                .put("after",Base64.getEncoder().encodeToString(after))
                .put("first",first).put("receipt",receipt).put("review",review).toString()

            // A third hash can be an external edit OR a partial file: never overwrite it.
            fun outcome(actual: ByteArray): Boolean = when {
                actual.contentEquals(before) -> false
                actual.contentEquals(after) -> true
                else -> error("TAG_RECOVERY_CONFLICT")
            }
        }
        fun read(raw: String): Write {
            val o = JSONObject(raw)
            return Write(o.getString("uri"),Base64.getDecoder().decode(o.getString("before")),
                Base64.getDecoder().decode(o.getString("after")),
                if (o.has("receipt")) o.getString("receipt") else null,
                if (o.has("review")) o.getString("review") else null,o.getBoolean("first"))
        }
        // Keep only review metadata. No lyrics, image bytes, signed URL queries or headers.
        fun pack(row: PlaybackTags.Review): String {
            val s = row.song
            val choices = JSONArray()
            fun art(url: String) = url.takeIf { it.length <= 1024 && '?' !in it && '#' !in it &&
                it.isNotBlank() && OnlineTagMetadataClient.catalogArtUrl(it) }.orEmpty()
            row.choices.take(8).forEach { c ->
                val values = listOf(c.source.name,c.id,c.title,c.artist,c.album,c.albumArtist,c.year,
                    c.releaseDate,c.trackNumber,c.composer,c.lyricist,art(c.coverUrl),art(c.highResCoverUrl),c.extraId)
                choices.put(JSONArray().also { a ->
                    values.forEach { a.put(it.take(1024)) }
                    a.put(c.durationMs)
                })
            }
            return JSONObject().put("id",s.id).put("file",s.fileName).put("title",s.title)
                .put("artist",s.artist).put("duration",s.duration).put("modified",s.modified)
                .put("note",row.reason).put("choices",choices).put("changed",row.changed).toString()
        }
        fun unpack(uri: String, raw: String, receipt: String?): PlaybackTags.Review {
            val o = JSONObject(raw)
            val s = Song(o.getLong("id"),o.getString("title"),o.getString("artist"),"",
                uri=uri,duration=o.getLong("duration"),modified=o.getLong("modified"),fileName=o.getString("file"))
            val choices = o.getJSONArray("choices")
            val items = List(choices.length()) { i ->
                val a = choices.getJSONArray(i)
                OnlineTagCandidate(OnlineMetadataSource.valueOf(a.getString(0)),a.getString(1),a.getString(2),
                    a.getString(3),a.getString(4),a.getString(5),a.getString(6),a.getString(7),
                    a.getString(8),a.getString(9),a.getString(10),coverUrl=a.getString(11),
                    highResCoverUrl=a.getString(12),extraId=a.getString(13),durationMs=a.getLong(14))
            }
            val change = if (o.getBoolean("changed")) requireNotNull(receipt?.let(TagReceipt::decode)) else null
            return PlaybackTags.Review(s,items,o.getString("note"),change?.first.orEmpty(),change?.second,change?.third==true)
        }
    }

    val interrupted get() = store.contains(PENDING)
    fun receipts() = store.all.mapNotNull { (uri,raw) ->
        if (media.matches(uri)) (raw as? String)?.let(TagReceipt::decode)?.let { uri to it } else null
    }.toMap()
    fun reviews(): List<PlaybackTags.Review> {
        val entries = store.all
        return entries.mapNotNull { (key,value) ->
            if (!key.startsWith(REVIEW)) return@mapNotNull null
            val uri = key.removePrefix(REVIEW)
            runCatching { unpack(uri,value as String,entries[uri] as? String) }.getOrNull()
        }.sortedBy { it.song.id }
    }
    fun dismiss(rows: List<PlaybackTags.Review>) {
        val edit = store.edit()
        rows.forEach { edit.remove(REVIEW + it.song.uri) }
        edit.apply()
    }
    fun saveIssues(rows: List<PlaybackTags.Review>) {
        val edit = store.edit()
        rows.filterNot { it.changed }.forEach { edit.putString(REVIEW + it.song.uri,pack(it)) }
        edit.apply()
    }
    private fun finish(write: Write, applied: Boolean) {
        val edit = store.edit()
        if (applied) {
            if (write.first) store.all.keys.filter(media::matches).forEach {
                edit.remove(it)
                edit.remove(REVIEW + it)
            }
            edit.putString(write.uri,write.receipt)
            edit.putString(REVIEW + write.uri,write.review)
        }
        // commit() can fail after modifying RAM. Keep the intent for a later disk retry.
        if (!edit.remove(PENDING).commit()) {
            store.edit().putString(PENDING,write.encode()).commit()
            error("TAG_JOURNAL_FAILED")
        }
    }
    suspend fun recover(fingerprint: suspend (String) -> ByteArray) {
        val write = read(store.getString(PENDING,null) ?: return)
        finish(write,write.outcome(fingerprint(write.uri)))
    }
    suspend fun publish(uri: String, before: ByteArray, after: ByteArray, receipt: String?,
                        review: PlaybackTags.Review?, first: Boolean, action: suspend () -> Unit) {
        check(!interrupted) { "TAG_RECOVERY_REQUIRED" }
        val write = Write(uri,before,after,receipt,review?.let(::pack),first)
        check(store.edit().putString(PENDING,write.encode()).commit()) { "TAG_JOURNAL_FAILED" }
        action()
        finish(write,true)
    }
}

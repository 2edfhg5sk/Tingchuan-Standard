// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.tags

import java.util.Base64
import org.json.JSONObject

/** One undo receipt per MediaStore URI. No embedded artwork, lyrics or original file data. */
internal object TagReceipt {
    fun encode(changes: Map<AudioTagField,String>, digest: ByteArray, cover:Boolean=false): String {
        require(digest.size == 32 && (changes.isNotEmpty() || cover))
        val value = JSONObject().put("sha256",Base64.getEncoder().encodeToString(digest))
        if (cover) value.put("cover",true)
        changes.forEach { (key,text) ->
            require(!key.multiline && text.isNotBlank() && key.accepts(text))
            value.put(key.name,text)
        }
        return value.toString()
    }

    fun decode(raw: String): Triple<Map<AudioTagField,String>,ByteArray,Boolean>? = runCatching {
        val value=JSONObject(raw)
        val digest=Base64.getDecoder().decode(value.getString("sha256"))
        val fields=AudioTagField.entries.filter { value.has(it.name) }.associateWith { value.getString(it.name) }
        val cover=value.optBoolean("cover",false)
        require(value.length()==fields.size+(if (cover) 2 else 1))
        encode(fields,digest,cover)
        Triple(fields,digest,cover)
    }.getOrNull()

    // A replacement can change, add or drop fields. Don't lose ownership of
    // automatic fields just because the replacement used a different value.
    fun changes(original:AudioTagDocument, previous:Map<AudioTagField,String>, next:AudioTagDocument):Map<AudioTagField,String> {
        val before = PlaybackTags.revise(original,previous,AudioTagDocument(emptyMap(),null))
        return PlaybackTags.additions(before,next)
    }
}

package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class ScriptKindsTest {
    private val record = MusicSourceRecord("af", "first", "", "", "", "", "", 0, 900, emptyMap())

    @Test fun hintsMatchOnlyTheSpecificRevisionAndKnownType() {
        val stamp = record.runtimeKey + ":mf"
        assertEquals(ScriptKinds.Kind.MUSIC_FREE, ScriptKinds.fromCache(record, stamp))
        assertNull(ScriptKinds.fromCache(record.copyWith(updatedAt = 901), stamp))
        assertNull(ScriptKinds.fromCache(record.copy(id = "bc"), stamp))
        assertNull(ScriptKinds.fromCache(record, null))
        assertNull(ScriptKinds.fromCache(record, record.runtimeKey + ":unknown"))
    }
    @Test fun preservesFormerLabelsForMediaLyricsAndLxScripts() {
        assertEquals(ScriptKinds.Kind.LX, ScriptKinds.classify("lx.EVENT_NAMES getLyric"))
        assertEquals(ScriptKinds.Kind.LYRICS, ScriptKinds.classify("module.exports.getLyric"))
        assertEquals(ScriptKinds.Kind.MUSIC_FREE, ScriptKinds.classify("exports.getLyric getMediaSource"))
        assertEquals(ScriptKinds.Kind.LX, ScriptKinds.classify("lx.send('inited')"))
    }
}

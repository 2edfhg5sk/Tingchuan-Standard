// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SourceIndexRecoveryTest {
    private fun row(id: String, name: String = id) = JSONObject().put("id", id).put("name",name)

    @Test fun badEntryDoesNotEraseGoodPluginsAfterIt() {
        val data = JSONArray().put(row("abe1")).put(row("invalid-id")).put("unexpected")
            .put(row("0")).put(row("1")).put(row("abe1", "replacement")).put(row("face"))
        val ignored = mutableListOf<String>()
        val kept = MusicSourceStoreCodec.available(data.toString(), {
            if (it == "1") throw java.io.IOException()
            it != "0"
        }) { _, reason -> ignored += reason }
        assertEquals(listOf("abe1", "face"), kept.map { it.name })
        assertEquals(listOf("invalid_id", "invalid_record", "missing_file", "IOException", "duplicate"), ignored)
        val state = MusicSourceState(kept,listOf("face", "abe1"))
        assertEquals(listOf("face", "abe1"),state.enabledRecords.map { it.name })
    }

    @Test fun brokenDocumentIsDistinctFromARealEmptyIndex() {
        assertTrue(MusicSourceStoreCodec.available("[]", { true }).isEmpty())
        assertTrue(runCatching { MusicSourceStoreCodec.available("[", { true }) }.isFailure)
    }
}

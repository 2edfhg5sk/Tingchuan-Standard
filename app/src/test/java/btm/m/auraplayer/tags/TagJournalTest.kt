// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.tags

import android.content.SharedPreferences
import btm.m.auraplayer.data.Song
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TagJournalTest {
    private val uri="content://media/external/audio/media/9"
    private val old=uri+"2"
    private val a=ByteArray(32){1}
    private val b=ByteArray(32){2}
    private val c=ByteArray(32){3}
    private val fields=mapOf(AudioTagField.ALBUM to "唱片")
    private val receipt=TagReceipt.encode(fields,b,true)
    private val song=Song(9,"歌名","歌手","",uri=uri,fileName="test.mp3")
    private val candidate=OnlineTagCandidate(OnlineMetadataSource.QQ_MUSIC,"abc","歌名","歌手","唱片",
        lyrics="not stored",coverUrl="https://example.net/image?temporary=not-stored")
    private val row=PlaybackTags.Review(song,listOf(candidate),"核对",fields,b,true)
    private val map=mutableMapOf(old to receipt)
    private var commits=0
    private var failAt=0
    private fun editor():SharedPreferences.Editor {
        val changes=mutableMapOf<String,String?>()
        return Proxy.newProxyInstance(javaClass.classLoader,arrayOf(SharedPreferences.Editor::class.java)) { editor,m,args ->
            when(m.name) {
                "putString","remove" -> { changes[args!![0] as String]=args.getOrNull(1) as String?; editor }
                "commit","apply" -> {
                    changes.forEach { (k,v) -> if (v==null) map.remove(k) else map[k]=v }
                    ++commits != failAt
                }
                else -> error(m.name)
            }
        } as SharedPreferences.Editor
    }
    private fun fresh()=TagJournal(Proxy.newProxyInstance(javaClass.classLoader,arrayOf(SharedPreferences::class.java)) { _,m,args ->
        when(m.name) {
            "getAll" -> map.toMap()
            "contains" -> map.containsKey(args!![0])
            "getString" -> map[args!![0]]
            "edit" -> editor()
            else -> error(m.name)
        }
    } as SharedPreferences)
    private suspend fun interrupt() {
        assertTrue(runCatching {
            fresh().publish(uri,a,b,receipt,row,true) { error("interruption") }
        }.isFailure)
        assertTrue(fresh().interrupted)
    }
    @Test fun newBatchRetiresOldReviewsWithoutRevivingThemOnLaterIssues()=runBlocking {
        fresh().publish(uri,a,b,receipt,row,true) {}
        fresh().publish(old,a,b,receipt,null,true) {}
        assertEquals(setOf(old),fresh().receipts().keys)
        assertFalse(map.containsKey("review:"+uri))
    }
    @Test fun failedPrepareMakesNoWrites()=runBlocking {
        failAt=1
        var touched=false
        assertTrue(runCatching { fresh().publish(uri,a,b,receipt,row,true) { touched=true } }.isFailure)
        assertFalse(touched)
        fresh().recover { a }
        assertEquals(setOf(old),fresh().receipts().keys)
    }
    @Test fun interruptedBeforeWriteKeepsPreviousBatch()=runBlocking {
        interrupt()
        fresh().recover { a }
        assertEquals(setOf(old),fresh().receipts().keys)
        assertTrue(fresh().reviews().isEmpty())
    }
    @Test fun interruptedAfterWriteRebuildsReviewWithoutSensitiveFields()=runBlocking {
        interrupt()
        fresh().recover { b }
        assertEquals(setOf(uri),fresh().receipts().keys)
        val restored=fresh().reviews().single()
        assertTrue(restored.coverAdded)
        assertArrayEquals(b,restored.fileDigest)
        assertEquals(candidate.copy(lyrics="",coverUrl=""),restored.choices.single())
        fresh().dismiss(listOf(restored))
        assertTrue(fresh().reviews().isEmpty())
        assertEquals(1,fresh().receipts().size)
    }
    @Test fun failedCommitCanBeReplayed()=runBlocking {
        failAt=2
        assertTrue(runCatching { fresh().publish(uri,a,b,receipt,row,true) {} }.isFailure)
        assertTrue(fresh().interrupted)
        fresh().recover { b }
        assertFalse(fresh().interrupted)
        assertEquals(1,fresh().reviews().size)
    }
    @Test fun externalChangesBlockReplayAndFurtherWrites()=runBlocking {
        interrupt()
        assertTrue(runCatching { fresh().recover { c } }.isFailure)
        assertTrue(runCatching { fresh().publish(uri,a,b,receipt,row,true) {} }.isFailure)
        assertTrue(fresh().interrupted)
    }
    @Test fun replacementThenInterruptedUndo()=runBlocking {
        fresh().publish(uri,a,b,receipt,row,true) {}
        val replacement=TagReceipt.encode(mapOf(AudioTagField.ALBUM to "乙"),c)
        fresh().publish(uri,b,c,replacement,null,false) {}
        assertTrue(fresh().reviews().isEmpty())
        assertArrayEquals(c,fresh().receipts().getValue(uri).second)
        runCatching { fresh().publish(uri,c,a,null,null,false) { error("interruption") } }
        fresh().recover { a }
        assertTrue(fresh().receipts().isEmpty())
    }
    @Test fun invalidTargetOrReceiptFailsBeforeWriting()=runBlocking {
        assertTrue(runCatching { fresh().publish(uri,a,c,receipt,row,true) {} }.isFailure)
        assertTrue(runCatching { fresh().publish("file:///other",a,b,receipt,row,true) {} }.isFailure)
        assertEquals(0,commits)
    }
    @Test fun unmatchedReviewsDoNotCountAsUndoable() {
        fresh().saveIssues(listOf(PlaybackTags.Review(song,reason="没有候选")))
        assertEquals("没有候选",fresh().reviews().single().reason)
        assertEquals(setOf(old),fresh().receipts().keys)
    }
}

package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class RecentPlays64Test {
    @Test fun deletionOnlyAffectsHistoryAndReplayIsVisibleEvenWhenACloudCopyWasHidden() {
        val a = Song(12,"Song","A","",uri="aura://netease/12",cloud=true)
        val b = a.copy(id=13,uri="aura://netease/13")
        val other = a.copy(provider=PROVIDER_QQ,uri="aura://qq/12")
        val removed = setOf(a.key)
        val before = listOf(a.key,b.key,other.key)
        assertEquals(listOf(b.key,other.key),retainedRecentKeys(before,removed))
        assertEquals(listOf(b,other),mergeRecentPlays(listOf(b),listOf(a,b,other),removed))
        assertEquals(listOf(a,b),mergeRecentPlays(listOf(a,b),listOf(a),removed))
        assertEquals(listOf(a),mergeRecentPlays(emptyList(),listOf(a),emptySet()))
    }
    @Test fun neverExposeHistoryDeletionOnFavoritesOrAUserPlaylist() {
        listOf("recent","mix:recent","mix:batch:最近播放","timeline:qq:true","cloud:recent:31").forEach { assertTrue(isPlayHistory(it)) }
        listOf("playlist:最近播放","favorites","timeline:qq:false","most","cloud:daily").forEach { assertFalse(isPlayHistory(it)) }
    }
}

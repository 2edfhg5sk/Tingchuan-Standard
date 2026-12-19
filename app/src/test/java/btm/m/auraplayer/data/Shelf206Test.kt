package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
class Shelf206Test {
    private fun song(n: Long) = Song(n,"Song$n","artist","album",uri="content://test/$n",artwork="art$n")
    @Test fun likesCardTracksMergedRowsNotTheCatalogue() {
        val a=song(1); val b=song(2)
        fun check(local:List<Song>,hide:Set<String> = emptySet(),order:List<String> = emptyList()) =
            shelfPreview(local,listOf(b),hide,order,1,true,"catalog")
        assertEquals(ShelfPreview(2,"art1",false),check(listOf(a)))
        assertEquals(ShelfPreview(2,"art1",false),check(listOf(a,b)))
        assertEquals(ShelfPreview(1,"art1",false),check(listOf(a),setOf(b.key)))
        assertEquals(ShelfPreview(2,"art2",false),check(listOf(a),order=listOf(b.key,a.key)))
        assertEquals(ShelfPreview(0,"",false),check(emptyList(),setOf(b.key)))
        assertEquals(ShelfPreview(1,"art2",false),check(emptyList()))
    }
    @Test fun incompletePageDoesNotInventOverlap() {
        assertEquals(ShelfPreview(2,"art1",true),shelfPreview(listOf(song(1)),listOf(song(2)),emptySet(),emptyList(),200,false,"cover"))
    }

    @Test fun matchingFirstPageCountIsNotEvidenceOfCompletion() {
        val cloud=listOf(song(1))
        assertEquals(ShelfPreview(2,"art2",true),shelfPreview(listOf(song(2)),cloud,emptySet(),emptyList(),1,false,"old"))
        assertEquals(ShelfPreview(1,"art1",true),shelfPreview(emptyList(),cloud,emptySet(),emptyList(),1,false,"old"))
        assertEquals(ShelfPreview(25,"art1",false),shelfPreview(emptyList(),cloud,emptySet(),emptyList(),25,false,"old"))
    }
}

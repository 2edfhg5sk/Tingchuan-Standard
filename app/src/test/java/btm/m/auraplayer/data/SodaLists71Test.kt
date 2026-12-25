package btm.m.auraplayer.data

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SodaLists71Test {
    private val id="7036274230471712007"
    private fun row(n:Int)=JSONObject().put("track",JSONObject().put("id",(7200303561195061287L+n).toString()).put("name","item$n"))
    @Test fun fullRankingsOnlyUseOrderedRankedTrackData() {
        val resources=JSONArray()
        val ranks=JSONArray()
        for(i in 0 until 150){
            resources.put(JSONObject().put("entity",JSONObject().put("ranked_track",row(i))))
            ranks.put(row(i))
        }
        val inner=JSONObject().put("title","热歌榜").put("type","discover_track_top_list").put("inner_block_id",id).put("resources",resources)
        val root=JSONObject().put("chartTracks",JSONArray().put(row(999))).put("blocks",JSONArray().put(
            JSONObject().put("type","discover_top_song_list").put("inner_block",JSONArray().put(inner))))
        val fromDiscovery=SodaLists.parseDiscovery(root).single()
        assertEquals(150,fromDiscovery.songs.size)
        assertEquals("item0",fromDiscovery.songs.first().title)
        val detail=JSONObject().put("chart",JSONObject().put("id",id).put("title","热歌榜").put("track_ranks",ranks.put(row(0))).put("count_tracks",150))
        assertEquals(fromDiscovery.songs,SodaLists.parseChart(detail,id)!!.songs)
        assertTrue(SodaLists.parseChart(detail,id)!!.complete)
        assertNull(SodaLists.parseChart(detail,"7060812597884869927"))
        assertTrue(SodaLists.parseDiscovery(JSONObject().put("chartTracks",ranks)).isEmpty())
    }
    @Test fun partialPreviewNeverOverwritesACompleteCachedChart() {
        val rows=(0 until 50).map { SodaClient.mediaTrack(row(it))!! }
        val previous=SodaLists.Chart(id,"热歌榜",rows,50)
        val short=previous.copy(songs=rows.take(14),total=null)
        assertFalse(short.complete)
        assertFalse(SodaLists.choose(short,null,null).complete)
        val kept=SodaLists.choose(short,short.copy(total=50),previous)
        assertTrue(kept.fromCache);assertEquals(rows,kept.songs)
        assertEquals(previous,SodaLists.choose(short,previous,null))
        assertFalse(SodaLists.choose(short,null,previous.copy(id="7060812597884869927")).fromCache)
    }
    @Test fun outerCollectionCursorSurvivesEmptyAndFilteredRows() {
        val empty=SodaClient.decodeCollectionPage(JSONObject("""{"data":{},"has_more":true,"next_cursor":"95"}"""),50)
        assertTrue(empty.hasMore);assertEquals(95,empty.nextOffset)
        val nested=JSONObject().put("data",JSONObject().put("mixed_collections",JSONArray().put(JSONObject()).put(
            JSONObject().put("album",JSONObject().put("id",id).put("title","test")))))
            .put("total",100).put("next_cursor",100)
        val last=SodaClient.decodeCollectionPage(nested,95)
        assertEquals(id,last.items.single().id);assertFalse(last.hasMore);assertEquals(100,last.total)
        val album=JSONObject().put("data",JSONObject().put("tracks",JSONArray().put(row(0)).put(row(1))))
        assertEquals(2,SodaClient.decodeAlbumTracks(album).size)
    }
    @Test fun shelfKeepsOversizedAndShortPagesAndExplicitEnd() {
        fun page(n:Int, total:Int, hasMore:Int?=null):CloudPage<Song> {
            val rows=JSONArray().apply { repeat(n) { put(JSONObject().put("id",it+1).put("name","item$it")
                .put("file_hash",(it+1).toString(16).padStart(32,'0'))) } }
            val root=JSONObject().put("data",JSONObject().put("info",rows)).put("total",total)
            if(hasMore!=null)root.put("has_more",hasMore)
            return conceptSongs(root,0,collection=true)
        }
        val all=page(50,50)
        assertEquals(50,all.items.size);assertEquals(50,all.total);assertFalse(all.hasMore)
        val early=page(12,50)
        assertTrue(early.hasMore);assertEquals(CatalogClient.SIZE,early.nextOffset)
        assertEquals("2",ConceptShelf.CHART.params(early.nextOffset,"17")["page"])
        assertFalse(page(24,90,0).hasMore);assertTrue(page(8,8,1).hasMore)
        assertFalse(page(24,90).canAdvance(0,0))
    }
    @Test fun followsSparseServiceCursorsBeyondTrackCount() {
        val cursors = mutableListOf<Int>()
        val counts = listOf(64,62,45,49,63,68,19)
        var n=0
        val list=SodaLists.collect(Song::key) { cursor ->
            cursors+=cursor
            val page=cursor/80
            val rows=JSONArray()
            repeat(counts[page]) { rows.put(row(n++)) }
            val data=JSONObject().put("playlist",JSONObject().put("count_tracks",370)).put("next_cursor",if(page==6) "508" else (cursor+80).toString()).put("media_resources",rows)
            if (page<6) data.put("has_more",true)
            SodaClient.decodePlaylistDetail(data,cursor)
        }
        assertEquals(listOf(0,80,160,240,320,400,480),cursors)
        assertEquals(370,list.size)
        assertEquals("item369",list.last().title)
    }
    @Test fun emptyFilteredAndRepeatedPagesKeepOrderAndTerminate() {
        val seen=mutableListOf<Int>()
        val list=SodaLists.collect<String>({it}) { cursor ->
            seen+=cursor
            when(cursor) {
                0 -> CloudPage(listOf("one","two"),20,true)
                20 -> CloudPage(emptyList(),40,true)
                else -> CloudPage(listOf("two","three"),40,true)
            }
        }
        assertEquals(listOf("one","two","three"),list)
        assertEquals(listOf(0,20,40),seen)
        assertTrue(SodaClient.decodePlaylistDetail(JSONObject("""{"next_cursor":"80","has_more":true}"""),60).hasMore)
    }
}

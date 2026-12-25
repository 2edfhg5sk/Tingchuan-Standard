package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
class Source56Test {
    @Test fun keepDistinctSongMediaAndAlbumIds() {
        val song = Song(123L,"Title","Artist","Album",uri="aura://qqmusic/track-mid?quality=standard",cloud=true,provider="qq",albumRemoteId="album-mid")
        val input = MusicSourceInput.build(song,MusicQuality.K320,"media-mid")
        assertEquals("track-mid",input.getString("songmid"))
        assertEquals("media-mid",input.getString("strMediaMid"))
        assertEquals("album-mid",input.getString("albumMid"))
        assertEquals("123",input.getString("songId"))
    }

    @Test fun mixedCaseAndAdditionalLevels(){
        for (q in MusicQuality.entries) assertEquals(q,MusicQuality.tryFromCode(q.code.uppercase()))
        assertEquals("FlAc",AudioQuality.equivalent("FLAC",listOf("FlAc")))
        assertEquals("192K",AudioQuality.equivalent("192k",listOf("192K")))
        assertEquals(1,SourceQuality.codeRank("192K"))
        assertEquals("192k",AudioQuality.measuredCode("320k","mp3",192000L,0))
    }
    @Test fun inputDoesNotMaskTrackId(){
        val info=MusicSourceInput.build(Song(123,"title","artist","album",uri="test",cloud=true,provider="netease"))
        assertFalse(info.has("hash"))
        assertEquals("123",info.getString("songmid"))
    }
    @Test fun pluginMetadata(){
        val m=MusicSourceMetadataParser.parse("module.exports={platform:'demo', version:'1.2', getMediaSource(){}}")
        assertEquals("demo",m.name)
        assertEquals("1.2",m.version)
    }
    @Test fun guestSearchHonorsAllTerms(){
        val track=Song(42,"晴天","歌手","专辑",uri="aura://catalog/qishui/123456789012",cloud=true,provider=QS)
        val rows=listOf(track,track.copy(title="其他歌曲"))
        assertEquals(listOf(track),CatalogClient.filterSoda(rows,"晴天 歌手"))
        assertTrue(CatalogClient.filterSoda(rows,"晴天 另一位").isEmpty())
    }
    @Test fun strategies(){
        for (policy in RoutePolicy.entries){
            assertFalse(policy.tryInput(false,true))
            assertEquals(policy!=RoutePolicy.PLATFORM,policy.tryInput(true,true))
            assertEquals(policy==RoutePolicy.SOURCE || policy==RoutePolicy.SOURCE_ONLY,policy.tryInput(true,false))
        }
    }
}

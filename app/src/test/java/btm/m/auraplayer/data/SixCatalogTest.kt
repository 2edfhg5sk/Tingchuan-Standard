package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
class SixCatalogTest {
 @Test fun disableSelected() {
    val next=Appearance(homeContent=KW,cloudSource=KW,cloudSearchSource=KW).enablePlatform(KW,false)
    assertTrue(KW !in next.mixSources && KW !in next.activePlatforms)
    assertEquals(listOf(MIX,MIX,MIX),listOf(next.homeContent,next.cloudSource,next.cloudSearchSource))
    assertTrue(KW in next.enablePlatform(KW,true).activePlatforms)
 }
 @Test fun keepOne(){assertEquals(1,nativeSources.fold(Appearance()){v,id->v.enablePlatform(id,false)}.activePlatforms.size)}
 @Test fun separateIds(){
    val songs=listOf(BD,KW).map { Song(24,"苏公堤","阿YueYue","",uri="aura://catalog/$it/24",cloud=true,provider=it) }
    assertNotEquals(songs.first().key,songs.last().key)
    songs.forEach { assertEquals(it.uri,catalogUriFromKey(it.key)) }
    assertEquals(2,mergedHits(listOf(BD,KW),songs.map { listOf(it) },SearchCategory.SONG,"苏公堤").items.size)
 }
 @Test fun fullBeforeClip(){
    val clip=Song(12,"无情画","阿YueYue","",duration=30000,uri="aura://qqmusic/a",cloud=true,provider="qq")
    val full=clip.copy(id=13,duration=210000,album="无情画",artwork="cover",uri="aura://qqmusic/b")
    assertEquals(full,mergedHits(listOf("qq"),listOf(listOf(clip,full)),SearchCategory.SONG,"无情画").items.first().song)
 }
 @Test fun malformedId(){assertNull(KuwoClient.song(JSONObject().put("MUSICRID","99999999999999999999").put("NAME","a")))}
 @Test fun imageFallback(){val song=KuwoClient.song(JSONObject().put("MUSICRID","MUSIC_1").put("NAME","a").put("hts_MVPIC","null").put("pic","//img1.kuwo.cn/cover.jpg"));assertEquals("https://img1.kuwo.cn/cover.jpg",song?.artwork)}
}

package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
class Discovery141Test {
 @Test fun durationAndRights(){val page=KuwoClient.chartPage(JSONObject("""{"musiclist":[{"id":"668801544","duration":"31","song_duration":"189","name":"sample","payInfo":{"listen_fragment":"1"}}]}"""),0);assertEquals(189000L,page.items.single().duration);assertTrue(page.items.single().vip)}
 @Test fun verifyStopsWrites()=runBlocking {var calls=0;val result=DayBenefit({_,_->calls++;JSONObject().put("error_code",60045)}).run(true,beforeWrite={true});assertEquals(Receipt.VERIFY,result);assertEquals(1,calls);var retry=0;val other=DayBenefit({path,_->if(path=="/youth/month/vip/record") JSONObject("""{"data":{"list":[]}}""") else {retry++;JSONObject().put("error_code",20028)}}).run(true,beforeWrite={true});assertEquals(Receipt.REJECTED,other);assertEquals(1,retry)}
 @Test fun publicCover(){val song=BodianClient.song(JSONObject().put("id",42).put("name","a").put("albumPic","http://img1.kuwo.cn/cover.webp"));assertEquals("https://img1.kuwo.cn/cover.webp",song?.artwork)}
}

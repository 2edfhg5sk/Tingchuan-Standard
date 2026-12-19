package btm.m.auraplayer.data
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class Badge207Test {
    private fun parse(s:String)=AccountBadges.neteaseInfo(17,JSONObject(s),1800000000000L)
    @Test fun activeAndTier() {
        assertEquals("svip",parse("""{"data":{"uid":17,"redplus":{"rights":1},"associator":{"rights":true}}}""")?.tier)
        assertEquals("vip",parse("""{"associator":{"expireTime":1900000000}}""")?.tier)
        assertEquals("music_package",parse("""{"musicPackage":{"rights":"true"}}""")?.tier)
    }
    @Test fun staleOrUnrelated() {
        assertNull(parse("""{"data":{"uid":18,"associator":{"rights":true}}}"""))
        assertNull(parse("""{"code":401,"vipType":0}"""))
        assertNull(parse("""{"redVipLevel":8}"""))
        assertEquals("inactive",parse("""{"associator":{"rights":true,"expireTime":1700000000}}""")?.tier)
    }
    @Test fun profileIsNotPermission(){
        fun profile(id:Long,type:Int)=AccountBadges.neteaseProfile(17,JSONObject().put("userId",id).put("vipType",type))
        assertNull(profile(18,10))
        assertEquals("非会员",profile(17,0)?.label)
        assertFalse(requireNotNull(profile(17,11)).active)
    }
}

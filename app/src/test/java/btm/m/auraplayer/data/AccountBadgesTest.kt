package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class AccountBadgesTest {
    private fun qq(raw:String) = AccountBadges.qq(JSONObject(raw))
    @Test fun disabledSuperDoesNotReplaceGreen() {
        val vip=qq("""{"isVip":1,"lvinfo":[{"title":"豪华绿钻","level":1},{"iconurl":"https://cdn.invalid/super_gray.png","level":9},{"title":"超级会员","status":0,"level":8}]}""")
        assertEquals("豪华绿钻 · Lv.1",AccountBadges.summary(vip))
        assertTrue(vip.active)
    }
    @Test fun titleOrIconAloneIsNotSubscription() {
        assertFalse(qq("""{"lvinfo":[{"name":"超级会员"},{"iconurl":"super.png"}]}""").active)
        assertFalse(qq("""{"isVip":0,"lvinfo":[{"name":"豪华绿钻","level":8}]}""").active)
        assertEquals("绿钻",qq("""{"isVip":1,"lvinfo":[{"iconurl":"super.png"}]}""").label)
    }
    @Test fun legacyPairedIconsAreNotSuper() {
        val icons="""[{"iconurl":"https://cdn.invalid/svip1.png"},{"iconurl":"https://cdn.invalid/sui1.png"}]"""
        assertEquals("豪华绿钻 · Lv.1",AccountBadges.summary(qq("""{"lvinfo":$icons}""")))
        assertFalse(qq("""{"isVip":0,"lvinfo":$icons}""").active)
        assertFalse(qq("""{"lvinfo":[{"iconurl":"svip1.png"}]}""").active)
        assertEquals("超级会员",qq("""{"isSuperVip":1,"lvinfo":$icons}""").label)
    }
    @Test fun distinguishFreeBenefit() {
        assertTrue(AccountWire.benefitOnly(JSONObject("""{"data":{"busi_vip":[{"is_vip":1,"is_paid_vip":0}]}}""")))
        assertFalse(AccountWire.benefitOnly(JSONObject("""{"data":{"busi_vip":[{"is_vip":1,"is_paid_vip":1}]}}""")))
        assertFalse(AccountWire.benefitOnly(JSONObject("""{"data":{"busi_vip":[{"is_vip":1}]}}""")))
    }
    @Test fun separateGrades() {
        val v=qq("""{"lvinfo":[{"name":"绿钻","level":9,"active":true},{"name":"超级会员","level":2,"active":true}]}""")
        assertEquals("超级会员 · Lv.2",AccountBadges.summary(v))
    }
    @Test fun noBadgeDoesNotMeanNotMember() {
        assertEquals("非会员",AccountBadges.summary(qq("""{"isVip":0}""")))
        assertEquals("会员状态待核实",AccountBadges.summary(qq("{}")))
        assertFalse(AccountBadges.display(CloudVipInfo("黑胶 VIP",5,"vip",false)).active)
    }
    @Test fun challengeReturnNeverWrites() = runBlocking {
        var reads=0
        val result=DayBenefit(request={ path,_ ->
            assertEquals("/youth/month/vip/record",path);reads++
            JSONObject("""{"status":1,"data":{"list":[]}}""")
        }).run(false,beforeWrite={error("must not write")})
        assertEquals(1,reads)
        assertEquals(Receipt.VERIFY,AccountWire.afterVerification(result))
        for (v in Receipt.values()) assertEquals(if(v==Receipt.RECORDED || v==Receipt.ACTIVE) v else Receipt.VERIFY, AccountWire.afterVerification(v))
    }
}

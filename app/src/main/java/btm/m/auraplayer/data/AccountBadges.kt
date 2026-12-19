// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject

internal object AccountBadges {
    fun known(active:Boolean?) = when(active) {
        true -> CloudVipInfo("VIP 有效",active=true)
        false -> CloudVipInfo("非会员",tier="inactive")
        null -> CloudVipInfo("会员状态待核实")
    }
    fun display(info:CloudVipInfo):CloudVipInfo = when {
        info.active || info.tier=="profile" -> info
        info.tier=="inactive" -> known(false)
        else -> known(null)
    }
    fun summary(info:CloudVipInfo):String = display(info).let {
        it.label + if(it.level>0) " · Lv.${it.level}" else ""
    }
    // A profile is a display hint, never a playback grant.
    fun neteaseProfile(uid:Long, profile:JSONObject?): CloudVipInfo? {
        if(uid<=0 || profile==null || profile.optLong("userId")!=uid) return null
        return when(profile.optInt("vipType",-1)){
            0 -> known(false)
            in 1..Int.MAX_VALUE -> CloudVipInfo("会员 · 账号资料",tier="profile")
            else -> null
        }
    }
    fun neteaseInfo(uid:Long, response:JSONObject, clock:Long):CloudVipInfo? {
        val data=response.optJSONObject("data") ?: response
        if(response.optInt("code",200)!=200) return null
        for(obj in listOf(response,data)) for(key in listOf("userId","uid")) {
            val owner=obj.optLong(key)
            if(uid>0L && owner>0L && uid!=owner) return null
        }
        fun millis(v:Long)=if(v in 1000000000L..9999999999L) v*1000L else v
        val now=millis(data.optLong("now")).takeIf { it>0 } ?: clock
        val level=data.optInt("redVipLevel").coerceAtLeast(0)
        var inactive=false
        for((name,label,tier) in listOf(Triple("redplus","黑胶 SVIP","svip"),Triple("associator","黑胶 VIP","vip"),Triple("musicPackage","音乐包","music_package"))){
            val product=data.optJSONObject(name) ?: continue
            val until=millis(product.optLong("expireTime",-1L))
            val rights=flag(product,"rights")
            if((until>now && rights!=false) || (rights==true && until<=0L))
                return CloudVipInfo(label,level,tier,true)
            if(rights==false || until in 1L..now) inactive=true
        }
        if(inactive || data.optInt("vipType",-1)==0) return known(false)
        return null
    }
    private val legacyGrade=Regex("svip([1-9]|1[0-9])[.]png")
    private fun flag(row:JSONObject,vararg keys:String):Boolean? {
        for(key in keys) when(row.opt(key)?.toString()?.lowercase()) {
            "1","true","active","valid" -> return true
            "0","false","inactive","expired","disabled" -> return false
        }
        return null
    }
    // A profile can list inactive, upgrade and annual badges alongside a real membership.
    // A super badge image alone is never evidence of an active super subscription.
    fun qq(creator:JSONObject):CloudVipInfo {
        val active=flag(creator,"isVip","is_vip","vip")
        val superActive=flag(creator,"isSuperVip","is_svip","isSVip")
        val levels=creator.optJSONArray("lvinfo")
        // QQ legacy profile returns svipN and suiN artwork for the green-diamond
        // grade. It is NOT the separately sold Super Member product. Only accept
        // that paired legacy response, never arbitrary urls containing "svip".
        val icons=(0 until (levels?.length() ?: 0)).mapNotNull { i ->
            val entry=levels?.optJSONObject(i) ?: return@mapNotNull null
            if(flag(entry,"isVip","is_vip","isOpen","is_open","active","isValid","status")==false) return@mapNotNull null
            entry.optString("iconurl").substringBefore('?').substringAfterLast('/').lowercase()
        }
        val legacy=icons.mapNotNull { legacyGrade.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            .singleOrNull()?.takeIf { active!=false && "sui$it.png" in icons }
        var rank=if(superActive==true) 3 else 0
        var level=0
        for(i in 0 until (levels?.length() ?: 0)) {
            val row=levels?.optJSONObject(i) ?: continue
            val icon=row.optString("iconurl").substringBefore('?').substringAfterLast('/').lowercase()
            val label=(row.optString("name")+" "+row.optString("title")).lowercase()
            val status=flag(row,"isVip","is_vip","isOpen","is_open","active","isValid","status")
            val grade=row.optInt("level",row.optInt("lv",0)).coerceIn(0,99)
            if(status==false || listOf("gray","grey","expired","disabled","_off","unopen","未开通","已过期","升级").any { it in icon || it in label }) continue
            val isSuper="超级会员" in label || "svip" in label || "super" in icon || "svip" in icon
            val green="绿钻" in label || "green" in icon || "g_vip" in icon || "lvzuan" in icon || "luxury" in icon
            val strong=status==true || (active!=false && grade>0)
            val next=when {
                isSuper && superActive!=false && (status==true || (strong && ("超级会员" in label || "svip" in label))) -> 3
                isSuper -> continue
                green && (strong || active==true) && ("豪华" in label || "luxury" in icon || "g_vip" in icon || "year" in icon) -> 2
                green && (strong || active==true) -> 1
                else -> continue
            }
            if(next>rank || next==rank && grade>level) { rank=next;level=grade }
        }
        if(rank<2 && legacy!=null) { rank=2;level=legacy }
        if(rank==0 && active!=true) return if(active==false) known(false) else CloudVipInfo()
        if(level==0) level=creator.optInt("vip_level",0).coerceIn(0,99)
        return if(rank==3) CloudVipInfo("超级会员",level,"qq_svip",true)
            else CloudVipInfo(if(rank==2) "豪华绿钻" else "绿钻",level,"qq_green",true)
    }
}

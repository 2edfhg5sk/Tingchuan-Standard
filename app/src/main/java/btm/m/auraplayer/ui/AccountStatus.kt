// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*

internal fun AuraViewModel.platformVip(id:String):CloudVipInfo? = when(id) {
    "netease" -> account?.let { AccountBadges.display(cloudVipInfo) }
    PROVIDER_QQ -> qqAccount?.let { AccountBadges.display(qqVipInfo) }
    in catalogSources -> catalogAccount(id).let { state ->
        state.profile?.let { me ->
            if (id==KG && state.benefitOnly && me.member==true) CloudVipInfo("非付费 · VIP 权益有效",active=true)
            else AccountBadges.known(if(id==KG && state.receipt==Receipt.ACTIVE) true else me.member)
        }
    }
    else -> null
}

internal fun AuraViewModel.accountStatus(id:String):String {
    platformVip(id)?.let { return AccountBadges.summary(it) }
    if (id in catalogSources) {
        val state=catalogAccount(id)
        if (state.saved) return if(state.busy) "同步中" else "账号待验证"
    }
    return "未登录"
}

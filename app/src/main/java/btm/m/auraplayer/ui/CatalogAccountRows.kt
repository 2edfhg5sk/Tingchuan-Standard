// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui
import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.launch

@Composable internal fun CatalogLoginPage(model: AuraViewModel, id: String, padding: PaddingValues, open: (String) -> Unit) {
    androidx.compose.foundation.lazy.LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        catalogSettings(model, id, open)
    }
}

@Composable internal fun LegacySodaOptions(model: AuraViewModel) {
    val store = model.app.workshop
    val state by store.state.collectAsState()
    if (state.installed.none { it.manifest.id == SODA_PLUGIN_ID }) return
    val legacy = remember(state.sourceConfigRevisions) { store.getSourceCredentials(SODA_PLUGIN_ID) }
    if (legacy.baseUrl.isNotBlank()) Preference("旧版连接已保留", "如需沿用兼容服务，请在下方重新确认地址。旧授权不会自动转移。", false) {}
    var confirm by remember { mutableStateOf(false) }
    if (legacy.cookie.isNotBlank()) Preference("移除旧版插件授权", "不会影响当前账号、服务地址或本机收藏") { confirm = true }
    AuraInputSheet(confirm, "移除旧版授权？", { confirm = false }, {
        store.saveSourceCredentials(SODA_PLUGIN_ID, legacy.copy(cookie = "", accountName = "", accountId = ""))
        confirm = false
    }, confirmLabel = "移除") {}
}

@Composable internal fun CatalogAccountRows(model:AuraViewModel,id:String, open: ((String) -> Unit)? = null) {
    if(id==KG_APP) {
        val state by model.app.workshop.state.collectAsState()
        if(!state.kugouPluginEnabled) {
            Preference("酷狗音乐", "前往工坊安装或启用酷狗音乐插件") { open?.invoke("aura_workshop") }
            return
        }
        if(id !in model.settings.value.activePlatforms) {
            Preference("启用酷狗音乐","已停用 · 保留账号") { model.updateSettings { it.enablePlatform(id,true) } }
            return
        }
    }
    val account=model.catalogAccount(id)
    val me=account.profile
    val label=sourceLabel(id)
    var login by rememberSaveable(id) { mutableStateOf(false) }
    var confirmAuto by remember(id) { mutableStateOf(false) }
    var logout by remember(id) { mutableStateOf(false) }
    val ready=model.cloudEnabled && !account.busy
    if (account.saved) {
        Preference(me?.name ?: "$label · 待验证", when {
            account.busy -> "正在同步…"
            account.message.isNotBlank() -> account.message + " · 点按刷新"
            else -> "同步账号与歌单"
        },ready,startAction={ if(!me?.avatar.isNullOrBlank()) Artwork(me?.avatar.orEmpty(),androidx.compose.ui.Modifier.padding(end=12.dp).size(44.dp),cornerRadius=22.dp) }) { account.refresh() }
        if (me!=null && (id==QS || id==KG_APP)) {
            Preference("会员权益", when(me.member) {
                true -> "${if(id==KG_APP) "酷狗" else "汽水"}会员有效" + me.expires.takeIf { it.isNotBlank() }?.let { " · 到期 $it" }.orEmpty()
                false -> "非会员"
                null -> "暂未获取会员信息"
            }, false) {}
        }
        if (me!=null && (id==BD || id==KW)) {
            Preference("会员状态", when(me.member) {
                true -> "会员有效" + me.expires.takeIf { it.isNotBlank() }?.let { " · 到期 $it" }.orEmpty()
                false -> "非会员"
                null -> "暂未获取会员信息"
            }, false) {}
        }
        if (me!=null && id==KG) {
            Preference("会员状态", when(me.member) {
                true -> "概念版会员有效" + me.expires.takeIf { it.isNotBlank() }?.let { " · 到期 $it" }.orEmpty()
                false -> "非会员"
                null -> "暂未获取会员信息"
            }, false) {}
            // 已确认领取/已有今日记录/只有畅听版/被要求验证时只做核对（不重复领取）；
            // 读不到状态（UNKNOWN）、平台暂未接受（REJECTED）、待确认（PENDING）时仍允许手动重试。
            val verifyToday = account.verify?.day == AccountWire.today().toString()
            val verifyBlocked = account.receipt == Receipt.VERIFY && verifyToday
            val confirmed = account.receipt == Receipt.ACTIVE || account.receipt == Receipt.RECORDED
            val refreshOnly = verifyBlocked || confirmed
            // 20028/30002 是「账号当前无法领取/并发等待」：不是安全验证，但可引导用户先在酷狗 App 完成一次签到再回来重试。
            val unavailable = account.receipt == Receipt.REJECTED && account.unavailableCode != 0
            val signedThisMonth = account.signedDays.count { it.startsWith(AccountWire.today().toString().take(8)) }
            val signedToday = AccountWire.today().toString() in account.signedDays
            Preference(when {
                    verifyBlocked -> "需要安全验证 · 点按重新核对"
                    account.receipt == Receipt.LISTEN -> "升级今日概念版会员"
                    confirmed -> "刷新会员状态"
                    account.receipt == Receipt.REJECTED || account.receipt == Receipt.PENDING -> "重新核对/领取今日会员"
                    else -> "领取今日会员"
                },
                when {
                    verifyBlocked -> account.receipt.text + " · 今日自动领取已暂停，完成平台验证后点按重新核对"
                    unavailable -> account.receipt.text + " · 可先在酷狗 App 完成一次签到，再回来点按重试"
                    account.receipt == Receipt.UNKNOWN -> account.receipt.text + " · 点按重试"
                    else -> account.receipt.text
                } + if (signedThisMonth > 0) " · 本月已签 $signedThisMonth 天" + if (signedToday) "（今日已签）" else "" else "", ready) {
                if (verifyBlocked) account.retryAfterVerify() else account.refresh(manualClaim=!refreshOnly)
            }
            if (verifyBlocked || unavailable) {
                val context = androidx.compose.ui.platform.LocalContext.current
                Preference("打开酷狗客户端（可选）", if (verifyBlocked) {
                    "听川不依赖酷狗客户端；如你已安装，也可打开官方客户端完成平台安全验证后回到本机重新核对。不会绕过验证。"
                } else {
                    "听川不依赖酷狗客户端；如你已安装，可打开官方客户端完成一次签到（或补全设备信息）后回到本机重新核对。不会绕过平台验证。"
                }) {
                    AppLogManager.traceMusicDetail("kg_verify_action open_official_optional"
                        + if (verifyBlocked) "" else " unavailable=${account.unavailableCode}")
                    if (!openKugouForVerify(context)) Toast.makeText(context, "未找到酷狗客户端，请在手机上完成验证后回到本机重新核对", Toast.LENGTH_LONG).show()
                }
            }
            SwitchPreference("自动领取每日会员","每天首次打开时按北京时间检查并尝试领取，仅对当前账号生效；安全验证当天暂停。",account.automatic,ready) {
                if (it) confirmAuto=true else account.changeAutomatic(false)
            }
            Preference("歌单与收藏", "登录后可同步酷狗收藏，云端歌单的可编辑范围以账号权限为准。", false) {}
        }
        Preference("重新登录", "授权成功后切换账号",ready) { login=true }
        Preference("退出登录", "移除本机授权，保留本机收藏") { logout=true }
    } else ProviderSignIn(id, ready) { login=true }
    if (login && model.cloudEnabled) CatalogSignIn(account) { login=false }
    AuraInputSheet(confirmAuto,"开启自动领取？",{confirmAuto=false},{account.changeAutomatic(true);confirmAuto=false},
        summary="开启后会立即在听川内核对今天的记录，并尝试领取/升级符合条件的免费会员；是否成功以平台记录为准。不会自动付费，也不会跳过平台验证。",confirmLabel="开启") {}
    AuraInputSheet(logout,"退出$label？",{logout=false},{account.logout();logout=false},
        summary="此设备将停止同步，已保存的本机收藏不会被移除。",confirmLabel="退出登录") {}
}

@Composable internal fun CatalogSignIn(account: CatalogAccount, close: () -> Unit) {
    if (account.id == QS) {
        SodaLoginSheet(account, close)
        return
    }
    if (account.id == KG_APP) {
        val revision = remember(account) { account.revision }
        QrLoginSheet(account, close, "酷狗音乐 App 扫码登录",
            "请用酷狗音乐扫一扫，在手机上确认授权", "酷狗音乐登录成功",
            { account.kugouCode() }, { account.verifyConcept(it,revision,regular=true) })
        return
    }
    if (account.id == KG) {
        ConceptLoginSheet(account, close)
        return
    }
    if (account.id == BD) {
        BodianLoginSheet(account, close)
        return
    }
    if (account.id == KW) {
        KuwoLoginSheet(account, close)
        return
    }
    // Guest-only platforms: the public catalogue works without an account.
    AuraActionSheet(true, close, title = "${sourceLabel(account.id)}登录",
        summary = "该平台当前仅提供免登录的公开搜索与播放。", showCloseButton = true) {}
}

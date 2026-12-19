// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.*
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*

/** 平台要求安全验证时不再强制/默认拉起酷狗客户端或官网：听川在应用内记录平台当天的验证状态并暂停自动重试，
 *  用户可在应用内点按「重新核对」立即再检查一次（平台已解除验证时自动恢复领取），也可自行选择打开官方客户端处理。
 *  不尝试绕过平台验证。 */
internal fun openKugouForVerify(context: Context): Boolean {
    val pm = context.packageManager
    val candidates = listOf("com.kugou.android", "com.kugou.android.concept", "com.kugou.android.lite", "com.kugou.android.concept.lite")
    for (pkg in candidates) {
        val launch = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() ?: continue
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(launch); true }.getOrDefault(false)
        if (opened) return true
    }
    return false
}

/** Global one-shot dialog shown whenever KuGou demands a security check (receipt == VERIFY).
 *  Mounted at the root so it appears even when the account page is not open.
 *  主操作是应用内「重新核对」，打开酷狗客户端仅作为可选入口。 */
@Composable
internal fun ConceptVerifyDialogHost(model: AuraViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val account = remember(model) { model.catalogAccount(KG) }
    val receipt = account.receipt
    val ticket = account.verify
    // 只对本次运行期间新出现的验证事件弹窗；上次已持久化的当日验证票不重复打扰，
    // 用户仍可在酷狗账号页点按「重新核对今日记录」。
    var dismissedSession by remember { mutableIntStateOf(account.verifySession) }
    val today = AccountWire.today().toString()
    val due = receipt == Receipt.VERIFY && ticket != null && ticket.day == today && account.saved
    if (!due) {
        dismissedSession = account.verifySession
        return
    }
    if (dismissedSession == account.verifySession) return
    val detail = "酷狗要求先完成平台安全验证，今日自动领取已暂停，避免反复触发验证。" +
        "\n无需打开酷狗客户端：请在手机上完成验证后回到本机，点按「重新核对」即可立即再检查一次；" +
        "平台解除验证后会恢复自动领取。验证状态仅保留到今日结束。"
    AuraConfirmationDialog(
        show = true,
        title = "需要安全验证",
        summary = detail,
        confirmLabel = "重新核对",
        cancelLabel = "稍后",
        onDismissRequest = { dismissedSession = account.verifySession },
        onConfirm = {
            dismissedSession = account.verifySession
            AppLogManager.traceMusicDetail("kg_verify_action recheck")
            account.retryAfterVerify()
        },
    )
}

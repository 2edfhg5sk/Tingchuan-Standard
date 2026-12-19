// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import btm.m.auraplayer.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.theme.MochiTheme

internal object SodaAuthorization {
    // 官方安全组件扫码登录在 WebView 内完成；导入 Cookie 始终可用。
    val ready get() = true
}

internal fun sodaAccessSummary() = "用汽水音乐官方安全组件扫码，或导入官方客户端 Cookie"

@Composable internal fun SodaLoginSheet(account: CatalogAccount, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var options by remember { mutableStateOf(true) }
    val webLogin = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val cookie = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(OfficialLoginActivity.EXTRA_COOKIE).orEmpty()
        } else ""
        if (cookie.isBlank() || account.busy) {
            loginTrace("qishui", "web_result", if (cookie.isBlank()) "empty_cookie" else "busy")
            options = true
            return@rememberLauncherForActivityResult
        }
        loginTrace("qishui", "web_result", "cookie_ok")
        scope.launch {
            try {
                account.verifySoda(KugouLoginResult(true, "已确认", cookie = cookie), account.revision)
                Toast.makeText(context, "汽水音乐登录成功", Toast.LENGTH_SHORT).show()
                close()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                loginTrace("qishui", "verify_failed", e.javaClass.simpleName)
                options = true
                Toast.makeText(context, (e as? LoginIssue)?.reason ?: loginError("验证账号", e), Toast.LENGTH_LONG).show()
            }
        }
    }
    // 汽水官网没有登录入口：主路径是 WebView 内加载官方安全组件完成扫码，备用路径是导入官方客户端 Cookie。
    AuraActionSheet(options, { close() }, title = "汽水音乐登录",
        summary = "使用汽水音乐官方安全组件扫码，会话由本机直接向官方接口换取。", showCloseButton = true) {
        Preference("安全组件扫码登录（推荐）", "用汽水音乐 App 扫码并确认，由应用内官方组件建立登录会话", !account.busy) {
            options = false
            webLogin.launch(SodaWebLoginActivity.createIntent(context))
        }
        Preference("导入 Cookie 登录", "从汽水音乐官方客户端复制 Cookie 粘贴导入", !account.busy) {
            draft = ""; error = ""; importing = true
        }
    }
    AuraInputSheet(importing, "导入汽水 Cookie", { if (!busy) importing = false }, {
        val text = draft
        if (text.isBlank() || busy) return@AuraInputSheet
        busy = true; error = ""
        scope.launch {
            try {
                account.importSodaCookie(text)
                busy = false; importing = false
                Toast.makeText(context, "汽水音乐登录成功", Toast.LENGTH_SHORT).show()
                close()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                loginTrace("qishui", "verify_failed", "import ${e.javaClass.simpleName}")
                busy = false
                error = (e as? LoginIssue)?.reason ?: loginError("验证账号", e)
            }
        }
    }, summary = "粘贴官方客户端的 Cookie（需含 sessionid），验证通过后仅保存在本机加密存储。",
        confirmEnabled = draft.isNotBlank() && !busy, confirmLabel = if (busy) "验证中…" else "导入",
        dismissEnabled = !busy) {
        MochiFormField(draft, { draft = it.take(8192); error = "" }, Modifier, label = "Cookie", maxLines = 5)
        if (error.isNotBlank()) {
            MochiText(error, color = MochiTheme.colorScheme.error, style = MochiTheme.textStyles.bodyMedium)
        }
    }
}

/** Kept for older manifests; the native passport QR login no longer uses this callback. */
class SodaCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { DouyinClient.receive(this, intent) } finally { finish() }
    }
}

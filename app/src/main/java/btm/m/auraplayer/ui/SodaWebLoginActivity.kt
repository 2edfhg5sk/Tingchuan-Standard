// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.theme.MochiTheme

/**
 * 汽水音乐安全扫码登录：
 * 在 https://api.qishui.com/passport/ 源下加载自备登录页，让页面同源加载官方 sdk-glue.js、
 * 初始化 bdms 并注册 ttwid 浏览器会话，随后自行取码、轮询；原生只负责展示二维码与承接会话。
 * 若扫码流程返回 2046 二次安全验证，页面会在同一隔离会话内加载官方验证组件（由用户本人完成短信/滑块等验证），
 * 本 Activity 只把 WebView 切为可见可交互以承载官方组件；不读取、不转发、不伪造验证内容。
 */
class SodaWebLoginActivity : ComponentActivity() {
    companion object {
        private const val LOGIN_ORIGIN = "https://api.qishui.com/passport/"
        private const val API_ORIGIN = "https://api.qishui.com"
        private const val ASSET = "soda-login.html"
        private val SESSION_KEYS = setOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard")

        fun createIntent(context: Context): Intent = Intent(context, SodaWebLoginActivity::class.java)
    }

    private var webView: WebView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var status by mutableStateOf("正在准备登录组件…")
    private var qrUrl by mutableStateOf("")
    private var failed by mutableStateOf(false)
    @Volatile private var finished = false
    private var pageHtml by mutableStateOf<String?>(null)
    private var verifyVisible by mutableStateOf(false)
    private var building = false

    /**
     * 页面与原生之间的桥：只回传状态文本、扫码地址与完成/失败信号，不接收 Cookie 或凭据。
     * 注意：页面统一用 `bridge[method](value)` 调用，所有方法都必须接收一个 String 参数；
     * JavaBridge 按参数个数匹配，少声明一个参数会被静默忽略（1.4.13 卡在「正在保存会话」即此因）。
     */
    private inner class Bridge {
        @JavascriptInterface fun onStatus(text: String?) {
            trace("bridge onStatus " + textShape(text))
            mainHandler.post { if (!finished) status = text.orEmpty().take(200) }
        }

        @JavascriptInterface fun onQr(url: String?) {
            trace("bridge onQr " + urlShape(url))
            mainHandler.post {
                if (finished) return@post
                val value = url.orEmpty()
                if (value.startsWith("https://bff-pc.qishui.com/light/invoke/scan_login", ignoreCase = true)) {
                    qrUrl = value
                    failed = false
                } else {
                    trace("bridge onQr rejected")
                }
            }
        }

        @JavascriptInterface fun onSuccess(ignored: String?) {
            trace("bridge onSuccess")
            mainHandler.post { awaitSession(0) }
        }

        /** 页面即将显示/收起官方二次安全验证组件（2046）；只传 show/hide，不含任何验证内容。 */
        @JavascriptInterface fun onVerify(mode: String?) {
            val show = mode == "show"
            trace("bridge onVerify show=" + show)
            mainHandler.post {
                if (finished) return@post
                verifyVisible = show
                if (show) {
                    failed = false
                    status = "请在当前页面完成汽水官方安全验证，完成后继续同一次登录"
                }
            }
        }

        @JavascriptInterface fun onError(message: String?) {
            trace("bridge onError " + textShape(message))
            mainHandler.post {
                if (finished) return@post
                failed = true
                qrUrl = ""
                status = message.orEmpty().ifBlank { "汽水登录失败，请重试" }.take(200)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as AuraApplication
        setContent {
            ProvideAuraAppTheme(settings = app.settings.value, previewColor = app.settings.previewColor) {
                val lightSurface = MiuixTheme.colorScheme.surface.luminance() >= 0.5f
                val lightNavigationBars = AuraSheetSystemBars.lightNavigationBars ?: lightSurface
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = lightSurface
                        isAppearanceLightNavigationBars = lightNavigationBars
                    }
                }
                if (finished) {
                    LaunchedEffect(Unit) { finish() }
                } else {
                    AuraMochiSheet(show = true, onDismissRequest = { finish() }, onDismissFinished = { finish() }, expandedOnly = true) {
                        SodaWebSheetContent()
                    }
                }
            }
        }
        buildPage()
    }

    /** 构建登录页（设备注册失败时可在“刷新”后重新构建，而不是因为 pageHtml 为空永久卡住）。 */
    private fun buildPage() {
        if (building || finished) return
        building = true
        failed = false
        qrUrl = ""
        status = "正在准备登录组件…"
        loginTrace("qishui", "web_page_build")
        lifecycleScope.launch {
            val html = withContext(Dispatchers.IO) {
                val ids = runCatching { loadOrRegisterDevice() }.getOrNull()
                val template = runCatching { assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull()
                if (ids == null || template == null) null else template
                    .replace("__DEVICE_ID__", jsString(ids.first))
                    .replace("__INSTALL_ID__", jsString(ids.second))
                    .replace("__COMPUTER_NAME__", jsString(SodaClient.cleanComputerName(SodaClient.computerName())))
            }
            building = false
            if (finished) return@launch
            if (html == null) {
                trace("page build failed")
                loginTrace("qishui", "web_page_build_failed")
                failed = true
                status = "无法获取汽水设备标识或登录组件，请检查网络后重试"
            } else {
                trace("page ready len=" + html.length)
                loginTrace("qishui", "web_page_ready", "len=${html.length}")
                pageHtml = html
            }
        }
    }

    

    @Composable
    private fun SodaWebSheetContent() {
        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .imePadding(),
        ) {
            AuraMochiSheetHeader(
                title = "汽水音乐安全扫码登录",
                onClose = { finish() },
                onConfirm = null,
                trailingActions = { MochiBarButton(text = "刷新", onClick = { reload() }) },
            )
            val bottom = LocalAuraSheetBottomInset.current + 16.dp
            Box(
                Modifier.weight(1f).fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = bottom),
                contentAlignment = Alignment.TopCenter,
            ) {
                pageHtml?.let { html ->
                    // 全屏承载 WebView：平时完全透明（alpha=0）且不接收触摸，仅用于执行官方安全组件脚本并回传二维码地址；
                    // 收到 2046 挑战时（verifyVisible）切为可见、可交互并置于最上层，由用户本人在官方验证组件中完成验证。
                    // 保持正常视口尺寸并只用 alpha 隐藏，避免小视口指纹异常与定时器节流。
                    AndroidView(
                        factory = { ctx -> createHiddenWebView(ctx, html) },
                        modifier = Modifier.matchParentSize().zIndex(if (verifyVisible) 1f else 0f),
                        update = { view ->
                            view.importantForAccessibility = if (verifyVisible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            view.alpha = if (verifyVisible) 1f else 0f
                            view.setOnTouchListener(if (verifyVisible) null else { _, _ -> true })
                        },
                        onRelease = { view ->
                            webView = null
                            view.removeJavascriptInterface("AuraSoda")
                            view.stopLoading()
                            view.destroy()
                        },
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        status,
                        style = MiuixTheme.textStyles.body1,
                        color = if (failed) MochiTheme.colorScheme.error else MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(20.dp))
                    if (qrUrl.isNotBlank() && !failed && !verifyVisible) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CatalogQrImage("", qrUrl) }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "用汽水音乐 App 扫码并在手机上确认；二维码只在本机显示，请勿转发。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(
                        "登录会话由汽水官方安全组件在本页内建立。若平台要求安全验证（2046），本页会显示官方验证组件，请按提示由本人完成验证；访问频繁或验证未通过时，请稍后点右上角「刷新」，或返回改用「导入 Cookie 登录」。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }

    private fun loadOrRegisterDevice(): Pair<String, String> {
        val prefs = CatalogClient.prefs(application)
        val savedDev = prefs.getString("qs.passport.devid", "").orEmpty()
        val savedIid = prefs.getString("qs.passport.iid", "").orEmpty()
        if (savedDev.length in 10..24 && savedIid.length in 10..24) return savedDev to savedIid
        val fresh = SodaClient.registerDevice()
        prefs.edit().putString("qs.passport.devid", fresh.deviceId).putString("qs.passport.iid", fresh.installId)
            .putString("qs.passport.cookie", fresh.cookie).apply()
        return fresh.deviceId to fresh.installId
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createHiddenWebView(context: Context, html: String): WebView {
        val view = WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // 保持可见但完全透明：不绘制页面，同时保证视口尺寸正常。
            alpha = 0f
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnTouchListener { _, _ -> true }
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
            addJavascriptInterface(Bridge(), "AuraSoda")
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    trace("console " + message.messageLevel() + " " + consoleShape(message.message()))
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    trace("page start " + urlShape(url))
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    trace("page finish " + urlShape(url))
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val target = request.url
                    val blocked = target.scheme != "https" || target.host?.lowercase() != "api.qishui.com"
                    if (blocked) trace("main frame blocked " + urlShape(target.toString()))
                    return blocked
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    trace("net error main=" + request.isForMainFrame + " code=" + error.errorCode + " " + urlShape(request.url?.toString()))
                    if (request.isForMainFrame && !finished) {
                        failed = true
                        status = "登录页加载失败，请检查网络后重试"
                    }
                }

                override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: android.webkit.WebResourceResponse?) {
                    if (errorResponse != null && errorResponse.statusCode >= 400) {
                        trace("http error " + errorResponse.statusCode + " " + urlShape(request?.url?.toString()))
                    }
                }
            }
            loadDataWithBaseURL(LOGIN_ORIGIN, html, "text/html", "utf-8", null)
        }
        webView = view
        return view
    }

    /** 诊断记录：只写结构化摘要（地址只保留主机与路径、文本不限长），不记录 Cookie 与查询串。 */
    private fun trace(detail: String) {
        runCatching { AppLogManager.traceMusicDetail("soda_web " + detail.take(320)) }
    }

    private fun urlShape(raw: String?): String {
        val text = raw.orEmpty()
        if (text.isEmpty()) return "empty"
        val uri = runCatching { java.net.URI(text) }.getOrNull() ?: return "raw:" + text.take(40)
        val host = uri.host.orEmpty().ifEmpty { "inline" }
        val path = uri.path.orEmpty().take(60)
        return "host=" + host + " path=" + path + " query=" + (uri.rawQuery != null)
    }

    private fun textShape(raw: String?): String {
        val text = raw.orEmpty()
        // 状态文案由页面固定生成，可能含错误码；只做单行化与截断，避免日志注入。
        return "len=" + text.length + " text=" + text.replace('\n', ' ').replace('\r', ' ').take(120)
    }

    private fun consoleShape(raw: String?): String =
        (raw.orEmpty()).replace('\n', ' ').replace('\r', ' ').take(160)

    private fun jsString(raw: String): String =
        raw.replace("\\", "\\\\").replace("'", "\\'").replace("\"", "\\\"").replace("<", "\\u003c")

    private fun reload() {
        trace("reload")
        if (finished) return
        val view = webView
        val html = pageHtml
        if (view == null || html == null) {
            // 首次设备注册/页面构建失败时 pageHtml 为空，之前这里直接 return 导致“刷新”无效。
            buildPage()
            return
        }
        loginTrace("qishui", "web_reload")
        failed = false
        verifyVisible = false
        qrUrl = ""
        status = "正在重新连接…"
        // 清掉本页临时 Cookie（含 passport_csrf_* 与 ttwid），再重新加载同一页面让官方组件重新取码。
        CookieManager.getInstance().removeAllCookies {
            mainHandler.post {
                if (!finished && !isFinishing && !isDestroyed) {
                    view.loadDataWithBaseURL(LOGIN_ORIGIN, html, "text/html", "utf-8", null)
                }
            }
        }
    }

    /** 轮询 CookieManager，等待 api.qishui.com 下发会话 Cookie（最多约 8 秒）。 */
    private fun awaitSession(attempt: Int) {
        if (finished || isFinishing || isDestroyed) return
        if (attempt == 0) CookieManager.getInstance().flush()
        val jar = CookieManager.getInstance()
        // 只取 api.qishui.com 的 Cookie：登录会话由护照接口在该源下发（.qishui.com 域 Cookie 也会一并返回）。
        val header = jar.getCookie(API_ORIGIN).orEmpty()
        val session = sodaWebSession(header)
        val names = session.orEmpty().split(';').map { it.trim().substringBefore('=').trim() }.toSet()
        if (attempt == 0 || attempt == 26 || attempt == 50) {
            trace("session probe attempt=" + attempt + " cookies=" + names.size + " keys=" + names.sorted().joinToString(","))
        }
        if (session != null && names.any { it in SESSION_KEYS }) {
            trace("session captured keys=" + names.filter { it in SESSION_KEYS }.sorted().joinToString(","))
            loginTrace("qishui", "web_cookie", "keys=${names.count { it in SESSION_KEYS }}")
            finished = true
            setResult(RESULT_OK, Intent().putExtra(OfficialLoginActivity.EXTRA_PROVIDER, QS)
                .putExtra(OfficialLoginActivity.EXTRA_COOKIE, session))
            finish()
            return
        }
        if (attempt < 50) {
            status = "登录已确认，正在读取会话…"
            mainHandler.postDelayed({ awaitSession(attempt + 1) }, 300)
        } else {
            trace("session missing after probe")
            loginTrace("qishui", "web_session_missing")
            failed = true
            qrUrl = ""
            status = "已确认但未读取到汽水会话，请点「刷新」重试或改用导入 Cookie"
        }
    }

    override fun onDestroy() {
        loginTrace("qishui", "web_close")
        mainHandler.removeCallbacksAndMessages(null)
        webView?.stopLoading()
        webView = null
        if (!isChangingConfigurations) CookieManager.getInstance().removeAllCookies(null)
        super.onDestroy()
    }
}

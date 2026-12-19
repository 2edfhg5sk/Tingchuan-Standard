package btm.m.auraplayer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiBarGroup
import ui.feice.mochi.basic.MochiBarGroupItem
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.icons.MochiIonicon
import ui.feice.mochi.theme.MochiTheme

/** Hosts the official login sheet and returns the provider's session to the caller. */
class OfficialLoginActivity : ComponentActivity() {
    companion object {
        const val EXTRA_CLEAR_COOKIES = "clear_cookies"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_PROVIDER = "provider"
        private const val LOGIN_URL = "https://music.163.com/login"
        private const val NETEASE_HOME = "https://music.163.com/"
        // Open only the public sign-in dialog. No input, approval, or QR handling here.
        private const val OPEN_NETEASE_DIALOG = """
            (function(){
              if(location.origin !== 'https://music.163.com' || location.pathname !== '/' || window.__musicSignInReady) return;
              window.__musicSignInReady = true;
              var tries = 0;
              function openSignIn(){
                if (document.querySelector('.m-layer,.m-layer2,[role=dialog]')) return;
                var link = document.querySelector('a.link[data-action=login]');
                if (link && link.offsetWidth && link.offsetHeight) { link.click(); return; }
                if (++tries < 24) setTimeout(openSignIn, 350);
              }
              openSignIn();
            })();
        """
        private const val QQ_LOGIN_URL = "https://y.qq.com/n/ryqq/profile"
        private const val SODA_LOGIN_URL = "https://music.douyin.com/"
        private val SODA_SITES = listOf("https://music.douyin.com", "https://api.qishui.com", "https://sso.douyin.com")
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private val DESKTOP_HEADERS = mapOf(
            "Sec-CH-UA" to "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
            "Sec-CH-UA-Mobile" to "?0",
            "Sec-CH-UA-Platform" to "\"Windows\"",
        )
        private const val FORCE_DESKTOP_JS = """
            (function() {
              try {
                var def = function(obj, prop, val) {
                  try { Object.defineProperty(obj, prop, { get: function(){ return val; }, configurable: true }); } catch(e) {}
                };
                var ua = '$DESKTOP_UA';
                def(Navigator.prototype, 'userAgent', ua);
                def(Navigator.prototype, 'appVersion', ua.replace('Mozilla/', ''));
                def(Navigator.prototype, 'platform', 'Win32');
                def(Navigator.prototype, 'maxTouchPoints', 0);
                def(Navigator.prototype, 'userAgentData', {
                  brands: [{brand:'Chromium',version:'131'},{brand:'Not_A Brand',version:'24'}],
                  mobile: false,
                  platform: 'Windows',
                  getHighEntropyValues: function(){ return Promise.resolve({platform:'Windows',mobile:false,architecture:'x86',bitness:'64'}); }
                });
                def(Screen.prototype, 'width', 1920);
                def(Screen.prototype, 'height', 1080);
                def(Screen.prototype, 'availWidth', 1920);
                def(Screen.prototype, 'availHeight', 1040);
                if ('ontouchstart' in window) { try { delete window.ontouchstart; } catch(e) {} }
                var origMM = window.matchMedia;
                if (origMM) {
                  window.matchMedia = function(q) {
                    if (/pointer\s*:\s*coarse|hover\s*:\s*none/i.test(q)) {
                      return { matches: false, media: q, onchange: null, addListener: function(){}, removeListener: function(){}, addEventListener: function(){}, removeEventListener: function(){}, dispatchEvent: function(){ return false; } };
                    }
                    return origMM.call(window, q);
                  };
                }
                if (location.hostname === 'y.qq.com' || location.hostname === 'music.163.com') {
                  var applyViewport = function() {
                    var head = document.head || document.documentElement;
                    if (!head) return;
                    var vp = document.querySelector('meta[name="viewport"]');
                    if (!vp) { vp = document.createElement('meta'); vp.name = 'viewport'; head.appendChild(vp); }
                    vp.content = 'width=1280, initial-scale=0.32, minimum-scale=0.2, maximum-scale=3.0, user-scalable=yes';
                    if (!document.getElementById('aura-force-desktop-style')) {
                      var s = document.createElement('style');
                      s.id = 'aura-force-desktop-style';
                      s.textContent = 'html,body{min-width:1280px !important;overflow-x:auto !important;}';
                      head.appendChild(s);
                    }
                  };
                  applyViewport();
                  document.addEventListener('DOMContentLoaded', applyViewport, { once: true });
                }
              } catch(e) {}
            })();
        """
        private val SESSION_COOKIE_KEYS = setOf("MUSIC_U", "__csrf", "MUSIC_A", "NMTID")

        fun createIntent(context: Context, clearCookies: Boolean, provider: String = "netease"): Intent =
            Intent(context, OfficialLoginActivity::class.java)
                .putExtra(EXTRA_CLEAR_COOKIES, clearCookies)
                .putExtra(EXTRA_PROVIDER, provider)
    }

    private var webView: WebView? = null
    private var submitted = false
    private var isSoda = false
    private val isNetease get() = !isQq && !isSoda
    private var verifying by mutableStateOf(false)
    private var syncStatus by mutableStateOf("")
    private fun verifiedSodaSession(): String? {
        val page=webView?.url ?: return null
        val origin=android.net.Uri.parse(page)
        val host=origin.host?.lowercase() ?: return null
        if(origin.scheme!="https" || origin.port !in listOf(-1,443) || origin.userInfo!=null) return null
        if(host!="music.douyin.com" && !host.endsWith(".douyin.com") && !host.endsWith(".qishui.com")) return null
        val jar=CookieManager.getInstance()
        return sodaWebSession(SODA_SITES.map { jar.getCookie(it).orEmpty() }.filter { it.isNotBlank() }.joinToString("; "))
    }
    private var lastAttempt: String? = null
    private var desktopRedirected = false
    private var restoring = false
    private var webRetries = 0
    private var isQq = false
    private val loginProvider get() = when { isQq -> "qq"; isSoda -> "qishui"; else -> "netease" }
    private fun safeHost(raw: String?): String = runCatching { java.net.URI(raw.orEmpty()).host.orEmpty() }.getOrDefault("").ifBlank { "empty" }
    private var desktopMode by mutableStateOf(true)
    private var showSheet by mutableStateOf(true)
    private var failed by mutableStateOf(false)
    private var canGoBack by mutableStateOf(false)
    private var canGoForward by mutableStateOf(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val provider = intent.getStringExtra(EXTRA_PROVIDER).orEmpty()
        isQq = provider == "qq"
        if (provider !in setOf("netease", "qq", QS)) {
            finish()
            return
        }
        isSoda = provider == QS
        restoring = savedInstanceState != null
        desktopMode = savedInstanceState?.getBoolean("desktopMode") ?: true
        val app = application as AuraApplication
        loginTrace(loginProvider, "web_open", "desktop=$desktopMode restoring=$restoring")

        setContent {
            ProvideAuraAppTheme(
                settings = app.settings.value,
                previewColor = app.settings.previewColor,
            ) {
                val lightSurface = MiuixTheme.colorScheme.surface.luminance() >= 0.5f
                val lightNavigationBars = AuraSheetSystemBars.lightNavigationBars ?: lightSurface
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = lightSurface
                        isAppearanceLightNavigationBars = lightNavigationBars
                    }
                }
                AuraMochiSheet(
                    show = showSheet,
                    onDismissRequest = { showSheet = false },
                    onDismissFinished = { finish() },
                    expandedOnly = true,
                ) {
                    LoginSheetContent()
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (showSheet) {
                    checkLoginCookie()
                    delay(1200)
                }
            }
        }
    }

    @Composable
    private fun LoginSheetContent() {
        val bottomToolbarPadding = LocalAuraSheetBottomInset.current + 12.dp
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            AuraMochiSheetHeader(
                title = when {
                    isSoda -> "汽水音乐官网登录"
                    isQq -> tr("qq_official_login", "QQ音乐官方登录")
                    else -> tr("official_login", "网易云音乐官方登录")
                },
                onClose = { showSheet = false },
                onConfirm = null,
                trailingActions = if (isSoda) ({
                    MochiBarButton(text = if (verifying) "验证中" else "同步账号", onClick = { checkLoginCookie(manual = true) })
                }) else if (isNetease && desktopMode) ({
                    MochiBarButton(text = "登录", onClick = {
                        webView?.loadUrl(LOGIN_URL, DESKTOP_HEADERS)
                    })
                }) else null,
            )
            if(isSoda && syncStatus.isNotEmpty()) Text(syncStatus,Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),
                style=MiuixTheme.textStyles.body2,color=MiuixTheme.colorScheme.onSurfaceVariantSummary)
            val mochiColors = MochiTheme.colorScheme
            val sheetSurface = mochiColors.surface
            // Never attach layerBackdrop directly to AndroidView(WebView): recording a hardware WebView
            // Vulkan/GL functor into an offscreen GraphicsLayer causes continuous webpage flickering.
            val toolbarBackdrop = rememberLayerBackdrop { drawRect(sheetSurface); drawContent() }
            val activeBackdrop = toolbarBackdrop.takeIf { LocalAdvancedMaterialEnabled.current && isRuntimeShaderSupported() }
            val barColors = MochiButtonDefaults.barColors()
            val buttonFill = if (mochiColors.isDark) {
                mochiColors.surfaceContainerHigh
            } else {
                lerp(mochiColors.surfaceContainerLowest, mochiColors.onSurface, .035f)
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.matchParentSize().layerBackdrop(toolbarBackdrop))
                AndroidView(
                    factory = ::createWebView,
                    modifier = Modifier.fillMaxSize(),
                    onReset = null,
                    onRelease = { view ->
                        webView = null
                        view.stopLoading()
                        view.destroy()
                    },
                )
                if (failed) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = tr("official_page_failed", "登录页加载失败，请检查网络后重试"),
                            style = MiuixTheme.textStyles.body2,
                            modifier = Modifier.weight(1f),
                        )
                        MochiBarButton(text = tr("retry", "重试"), onClick = {
                            failed = false
                            webView?.reload()
                        })
                    }
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = bottomToolbarPadding),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MochiBarGroup(
                        colors = barColors.copy(
                            container = Color.Transparent,
                            outline = Color.Transparent,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.toolbarSurface(activeBackdrop, buttonFill),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MochiBarGroupItem(
                                onClick = { webView?.takeIf { it.canGoBack() }?.goBack() },
                                enabled = canGoBack,
                            ) {
                                MochiIonicon(
                                    "chevron-back",
                                    size = 20.dp,
                                    contentDescription = tr("official_web_back", "上一页"),
                                    optical = false,
                                )
                            }
                            MochiBarGroupItem(
                                onClick = { webView?.takeIf { it.canGoForward() }?.goForward() },
                                enabled = canGoForward,
                            ) {
                                MochiIonicon(
                                    "chevron-forward",
                                    size = 20.dp,
                                    contentDescription = tr("official_web_forward", "下一页"),
                                    optical = false,
                                )
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MochiIconButton(
                            onClick = {
                                failed = false
                                webView?.reload()
                            },
                            size = MochiButtonDefaults.BarItemSize,
                            colors = barColors.copy(container = Color.Transparent),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(MochiButtonDefaults.BarItemSize)
                                    .toolbarSurface(activeBackdrop, buttonFill),
                                contentAlignment = Alignment.Center,
                            ) {
                                MochiIonicon(
                                    "refresh",
                                    size = 20.dp,
                                    contentDescription = tr("refresh", "刷新"),
                                    optical = false,
                                )
                            }
                        }
                        MochiIconButton(
                            onClick = { toggleDesktopMode() },
                            size = MochiButtonDefaults.BarItemSize,
                            colors = barColors.copy(container = Color.Transparent),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(MochiButtonDefaults.BarItemSize)
                                    .toolbarSurface(activeBackdrop, buttonFill),
                                contentAlignment = Alignment.Center,
                            ) {
                                MochiIonicon(
                                    if (desktopMode) "phone-portrait" else "laptop",
                                    size = 20.dp,
                                    contentDescription = if (desktopMode) {
                                        tr("official_web_switch_mobile", "切换为移动端网页")
                                    } else {
                                        tr("official_web_switch_desktop", "切换为桌面端网页")
                                    },
                                    optical = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun toggleDesktopMode() {
        val nextDesktop = !desktopMode
        desktopMode = nextDesktop
        loginTrace(loginProvider, "web_mode", "desktop=$nextDesktop")
        val view = webView ?: return
        applyViewportMode(view, nextDesktop)
        desktopRedirected = false
        val current = if (isNetease) defaultLoginUrl() else view.url.orEmpty().ifBlank { defaultLoginUrl() }
        if (nextDesktop) {
            view.loadUrl(current, DESKTOP_HEADERS)
        } else {
            view.loadUrl(current)
        }
    }

    private fun applyViewportMode(view: WebView, desktop: Boolean) {
        view.settings.userAgentString = if (desktop) DESKTOP_UA else MOBILE_UA
        view.settings.useWideViewPort = desktop
        view.settings.loadWithOverviewMode = desktop
    }

    private fun defaultLoginUrl(): String = when {
        isQq -> QQ_LOGIN_URL
        isSoda -> SODA_LOGIN_URL
        else -> if (desktopMode) NETEASE_HOME else "https://music.163.com/m/login"
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun createWebView(context: Context): WebView {
        val view = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            applyViewportMode(this, desktopMode)
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            setInitialScale(0)
            setOnTouchListener { web, event ->
                // A gesture starting in the webpage belongs to WebView (scroll, zoom, selection).
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    web.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    if (!request.isForMainFrame && url.toString() == "about:blank") return false
                    if (url.scheme != "https") {
                        val clients = authClients(view.url.orEmpty(), url.toString(), desktopMode,
                            request.hasGesture() && request.isForMainFrame)
                        for (pkg in clients) {
                            val requestIntent = Intent(Intent.ACTION_VIEW, url).setPackage(pkg).addCategory(Intent.CATEGORY_BROWSABLE)
                            if (requestIntent.resolveActivity(packageManager)?.packageName != pkg) continue
                            if (runCatching { startActivity(requestIntent) }.isSuccess) {
                            loginTrace(loginProvider, "oauth_client", "pkg=$pkg")
                            return true
                        }
                        }
                        if (clients.isNotEmpty()) notice("客户端不支持本次授权，请切换至电脑版扫码")
                        return true
                    }
                    if (url.userInfo != null || url.port !in setOf(-1,443)) return true
                    val host = url.host.orEmpty()
                    val path = url.path.orEmpty()
                    if (desktopMode && isQq && request.isForMainFrame &&
                        (host == "i.y.qq.com" || (host == "y.qq.com" && (path.startsWith("/m/") || path.startsWith("/n2/m/"))))
                    ) {
                        view.loadUrl(QQ_LOGIN_URL, DESKTOP_HEADERS)
                        return true
                    }
                    if (desktopMode && isNetease && request.isForMainFrame &&
                        ((host == "music.163.com" && (path == "/m" || path.startsWith("/m/"))) || host == "y.music.163.com")) {
                        if (!desktopRedirected) {
                            desktopRedirected = true
                            view.loadUrl(NETEASE_HOME, DESKTOP_HEADERS)
                        } else failed = true
                        return true
                    }
                    val allowed = when {
                        isSoda -> host == "douyin.com" || host.endsWith(".douyin.com") ||
                            host == "qishui.com" || host.endsWith(".qishui.com")
                        isQq -> host == "qq.com" || host.endsWith(".qq.com") || host == "open.weixin.qq.com"
                        else -> host == "music.163.com" || host.endsWith(".163.com") || host=="qq.com" || host.endsWith(".qq.com") || host=="open.weixin.qq.com"
                    }
                    return !allowed
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                    failed = false
                    loginTrace(loginProvider, "web_page", "host=${safeHost(url)}")
                    if (desktopMode && (isQq || isNetease)) view.evaluateJavascript(FORCE_DESKTOP_JS, null)
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    updateHistory(view)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) {
                        failed = true
                        loginTrace(loginProvider, "web_error", "code=${error.errorCode} host=${safeHost(request.url?.toString())}")
                        if (webRetries < 1 && !isFinishing && !isDestroyed) {
                            webRetries++
                            mainHandler.postDelayed({
                                if (showSheet && webView === view && !isFinishing && !isDestroyed) {
                                    failed = false
                                    loginTrace(loginProvider, "web_retry")
                                    view.reload()
                                }
                            }, 900)
                        }
                    }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    updateHistory(view)
                    failed = false
                    webRetries = 0
                    runCatching { CookieManager.getInstance().flush() }
                    if (desktopMode && (isQq || isNetease)) view.evaluateJavascript(FORCE_DESKTOP_JS, null)
                    if (desktopMode && isNetease) view.evaluateJavascript(OPEN_NETEASE_DIALOG, null)
                    checkLoginCookie()
                }
            }
        }
        webView = view

        val loginUrl = defaultLoginUrl()
        val clearCookies = intent.getBooleanExtra(EXTRA_CLEAR_COOKIES, false) && !isChangingConfigurations && !restoring
        fun startLoad() {
            if (desktopMode) view.loadUrl(loginUrl, DESKTOP_HEADERS) else view.loadUrl(loginUrl)
        }
        if (clearCookies) {
            CookieManager.getInstance().removeAllCookies {
                mainHandler.post {
                    if (showSheet && webView === view && !isFinishing && !isDestroyed) {
                        startLoad()
                    }
                }
            }
        } else {
            startLoad()
        }
        return view
    }

    private fun updateHistory(view: WebView) {
        canGoBack = view.canGoBack()
        canGoForward = view.canGoForward()
    }

    private fun notice(message:String) = android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()

    private fun checkLoginCookie(manual:Boolean = false) {
        if (submitted || !showSheet || verifying || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val currentUrl = webView?.url ?: return
        if (isSoda) {
            val session = verifiedSodaSession()
            if (session == null) {
                if (manual) syncStatus = "请先在此页面内完成登录，再点「同步账号」"
                return
            }
            if (!manual && session == lastAttempt) return
            if (manual) CookieManager.getInstance().flush()
            verifying = true
            lastAttempt = session
            syncStatus = "正在验证汽水音乐账号…"
            loginTrace("qishui", "verify_start", "web")
            lifecycleScope.launch {
                try {
                    val me = retryLoginRead { catalogIdentity(application as AuraApplication, QS, session) }
                    if (!showSheet || isFinishing || isDestroyed) return@launch
                    if (verifiedSodaSession() != session) {
                        lastAttempt = null
                        syncStatus = "授权有变化，请重新同步"
                        loginTrace("qishui", "verify_failed", "session_changed")
                        return@launch
                    }
                    submitted = true
                    loginTrace("qishui", "success", "uid=${me.id} web")
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_PROVIDER, QS).putExtra(EXTRA_COOKIE, session)
                        .putExtra("verified_id", me.id).putExtra("verified_name", me.name))
                    showSheet = false
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    loginTrace("qishui", "verify_failed", e.javaClass.simpleName)
                    if (showSheet) syncStatus = "汽水未接受当前登录状态，请确认页面已登录后重试。原账号未更改。"
                } finally { verifying = false }
            }
            return
        }
        if (isQq) {
            // Let the OAuth redirect finish writing the music session before returning to the app.
            val page = android.net.Uri.parse(currentUrl)
            val host = page.host.orEmpty().lowercase()
            if (host != "y.qq.com" && !host.endsWith(".y.qq.com")) return
            val cookie = QqSession.loginCookie(
                listOf("https://y.qq.com", "https://u.y.qq.com", "https://c.y.qq.com").map { origin ->
                    CookieManager.getInstance().getCookie(origin).orEmpty()
                },
            )
            if (QqSession(cookie).hasCredentials) {
                loginTrace("qq", "web_cookie", "host=$host")
                completeLogin(cookie)
            }
            return
        }
        val rawCookies = CookieManager.getInstance().getCookie("https://music.163.com").orEmpty()
            .split(';')
            .map { it.trim() }
            .filter { it.substringBefore('=') in SESSION_COOKIE_KEYS && it.substringAfter('=', "").isNotBlank() }
        val hasMusicU = rawCookies.any { it.substringBefore('=') == "MUSIC_U" }
        val cookie = (if (hasMusicU) rawCookies.filterNot { it.substringBefore('=') == "MUSIC_A" } else rawCookies)
            .joinToString("; ")
        if (hasMusicU) {
            loginTrace("netease", "web_cookie", "host=${safeHost(currentUrl)}")
            completeLogin(cookie)
        }
    }

    private fun completeLogin(cookie: String) {
        submitted = true
        runCatching { CookieManager.getInstance().flush() }
        loginTrace(loginProvider, "web_cookie_done")
        setResult(RESULT_OK, Intent().putExtra(EXTRA_COOKIE, cookie))
        showSheet = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("desktopMode", desktopMode)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        loginTrace(loginProvider, "web_close", "submitted=$submitted")
        mainHandler.removeCallbacksAndMessages(null)
        lastAttempt = null
        webView?.stopLoading()
        webView = null
        if (!isChangingConfigurations) CookieManager.getInstance().removeAllCookies(null)
        super.onDestroy()
    }
}

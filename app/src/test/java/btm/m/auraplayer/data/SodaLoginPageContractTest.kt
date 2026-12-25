// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 汽水登录页与 WebView 桥的调用契约：
 * 页面统一 `bridge[method](value)` 传一个字符串，JavaBridge 按参数个数匹配方法，
 * 因此页面调用的每个桥方法在原生侧必须声明恰好一个 String 参数（1.4.13 卡「正在保存会话」的根因）。
 */
class SodaLoginPageContractTest {

    private val html: String by lazy {
        val file = File("src/main/assets/soda-login.html")
        assertTrue("找不到 assets/soda-login.html（工作目录：${File("").absolutePath}）", file.exists())
        file.readText(Charsets.UTF_8)
    }

    private val activitySource: String by lazy {
        val file = File("src/main/java/btm/m/auraplayer/ui/SodaWebLoginActivity.kt")
        assertTrue("找不到 SodaWebLoginActivity.kt（工作目录：${File("").absolutePath}）", file.exists())
        file.readText(Charsets.UTF_8)
    }

    @Test
    fun pageCallsEveryBridgeMethodWithSingleStringArgument() {
        val called = Regex("""call\('([A-Za-z0-9_]+)'""").findAll(html).map { it.groupValues[1] }.toSortedSet()
        assertEquals(setOf("onError", "onQr", "onStatus", "onSuccess", "onVerify"), called)
        assertTrue("页面必须统一以 bridge[method](...) 调用", html.contains("bridge[method]("))
        assertEquals("页面不应直接 bridge.xxx(...) 绕过统一入口", 0, Regex("""bridge\.(on[A-Z][A-Za-z0-9_]*)\s*\(""").findAll(html).count())
    }

    @Test
    fun nativeBridgeDeclaresOneStringParameterForEveryCalledMethod() {
        val called = Regex("""call\('([A-Za-z0-9_]+)'""").findAll(html).map { it.groupValues[1] }.toSet()
        val declared = Regex("""@JavascriptInterface\s+fun\s+([A-Za-z0-9_]+)\s*\(([^)]*)\)""")
            .findAll(activitySource)
            .associate { m -> m.groupValues[1] to m.groupValues[2].trim() }
        for (method in called) {
            val params = declared[method]
            assertNotNull("原生桥缺少方法 $method", params)
            val normalized = params.orEmpty().replace("?", "")
            assertTrue("原生桥 $method 必须接收恰好一个 String 参数，实际：$params",
                Regex("""^[A-Za-z_][A-Za-z0-9_]*\s*:\s*String\s*$""").matches(normalized))
        }
    }

    @Test
    fun pageKeepsSuccessSignalGuardAndStructuredStatus() {
        assertTrue(html.contains("report('登录已确认，正在保存会话…')"))
        assertTrue(html.contains("call('onSuccess')"))
        assertTrue(html.contains("report('请用汽水音乐 App 扫码并在手机上确认')"))
        assertTrue(html.contains("https://bff-pc.qishui.com/light/invoke/scan_login"))
    }

    @Test
    fun pageHandlesOfficial2046VerificationInsideSameOriginPage() {
        // 2046 二次安全验证只在本页（api.qishui.com/passport/ 同源隔离页）内加载官方验证组件，
        // 由用户本人完成；成功后沿用原二维码/Cookie/trace/portrait 续传一次。
        assertTrue(html.contains("https://api.qishui.com"))
        assertTrue(html.contains("verificationChallenge"))
        assertTrue(html.contains("Number(item.error_code) === 2046"))
        assertTrue(html.contains("verify_center_decision_conf"))
        assertTrue(html.contains("ucWebSecondVerify"))
        assertTrue(html.contains("window.verifySDK"))
        assertTrue(html.contains("isResend"))
        assertTrue(html.contains("call('onVerify', 'show')"))
        assertTrue(html.contains("call('onVerify', 'hide')"))
        // 只允许官方 HTTPS 验证脚本域名，不把挑战内容回传宿主。
        for (host in listOf("auth.zijieapi.com", "lf-rc1.yhgfb-cn-static.com", "lf-headquarters-speed.yhgfb-cn-static.com",
            "lf-cdn-tos.bytescm.com", "lf3-cdn-tos.bytescm.com", "lf6-cdn-tos.bytescm.com", "lf-luna.qishui.com")) {
            assertTrue("缺少官方验证脚本域名 $host", html.contains(host))
        }
        // 内置 React 18.3.1 UMD 运行时（MIT），供官方验证组件使用，且不破坏页面/桥调用约定。
        assertTrue(html.contains("18.3.1"))
        assertTrue(html.contains("unmountComponentAtNode"))
    }
}

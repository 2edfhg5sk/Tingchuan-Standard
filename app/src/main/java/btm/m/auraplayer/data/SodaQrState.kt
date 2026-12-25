// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject

/** Only progress can advance. Errors are terminal, never inferred from translated UI text. */
internal enum class SodaStep(val label: String) {
    WAITING("等待扫码"), SCANNED("已扫码，请在汽水音乐 App 中确认"),
    FINISHING("手机已确认，等待平台完成授权…")
}

internal class SodaQrState(start: Long) {
    var deadline = start + 120_000L
        private set
    var step = SodaStep.WAITING
        private set

    fun advance(next: SodaStep, now: Long) {
        if (next <= step) return
        step = next
        if (next == SodaStep.FINISHING) deadline = minOf(deadline, now + 12_000L)
    }

    fun timeoutMessage() = if (step == SodaStep.FINISHING)
        "已确认但平台未完成授权，请刷新二维码" else "二维码已过期，请刷新"
}

// Check both the envelope and nested operation, following the 1.4.14 component.
internal fun sodaQrError(root: JSONObject): Int {
    val data = root.optJSONObject("data")
    val codes = listOfNotNull(data?.optInt("error_code"), root.optInt("error_code"),
        root.optInt("status_code"), data?.optInt("status_code"))
    return if (2046 in codes) 2046 else codes.firstOrNull { it != 0 } ?: 0
}

internal fun sodaQrFailure(root: JSONObject, code: Int, status: String): String? {
    val detail = root.optJSONObject("data")?.optString("description").orEmpty() +
        root.optString("description") + root.optString("message")
    return when {
        code == 2046 -> "汽水要求额外安全验证（2046），请使用安全组件扫码登录完成验证后重试"
        code == 7 && listOf("安全", "验证", "短信", "风险").any { it in detail } ->
            "为保证账号安全，请先在汽水音乐 App 完成验证（7）"
        code == 7 -> "汽水未完成授权（7），可能是访问频繁或需要验证。请在官方 App 核实后稍候重试"
        code == 2 || status in setOf("expired", "expire", "timeout") -> "二维码已过期，请刷新"
        status in setOf("cancel", "cancelled", "canceled", "rejected", "denied", "refused") ->
            "已取消授权，请刷新二维码重试"
        code != 0 -> "汽水未完成授权（错误码：$code），请稍后重试"
        root.optString("message").lowercase() in setOf("error", "failed", "fail") ->
            "汽水暂时无法完成授权，请稍后重试"
        else -> null
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import btm.m.auraplayer.BuildConfig
import btm.m.auraplayer.data.SodaAttempt
import com.bytedance.sdk.open.aweme.authorize.model.Authorization
import com.bytedance.sdk.open.aweme.common.handler.IApiEventHandler
import com.bytedance.sdk.open.aweme.common.model.BaseReq
import com.bytedance.sdk.open.aweme.common.model.BaseResp
import com.bytedance.sdk.open.douyin.DouYinOpenApiFactory
import com.bytedance.sdk.open.douyin.DouYinOpenConfig

internal object DouyinClient {
    val configured get() = BuildConfig.DOUYIN_CLIENT_KEY.isNotBlank()
    private val attempt = SodaAttempt(SystemClock::elapsedRealtime)
    private var callback: ((String?) -> Unit)? = null
    private var initialized = false
    fun cancel() { attempt.cancel(); callback = null }
    fun begin(activity: Activity, done: (String?) -> Unit) {
        if (!SodaAuthorization.ready || callback != null) return done(null)
        callback = done
        val started = runCatching {
            if (!initialized) initialized = DouYinOpenApiFactory.init(DouYinOpenConfig(BuildConfig.DOUYIN_CLIENT_KEY))
            check(initialized)
            val api = DouYinOpenApiFactory.create(activity)
            check(api.isAppInstalled && api.isAppSupportAuthorization)
            api.authorize(Authorization.Request().apply {
                scope = "user_info"
                state = attempt.start()
                isSupportLite = true
                callerLocalEntry = SodaCallbackActivity::class.java.name
            })
        }.getOrDefault(false)
        if (!started) { cancel(); done(null) }
    }
    fun receive(activity: Activity, intent: Intent) {
        if (!initialized || callback == null) return
        runCatching {
            DouYinOpenApiFactory.create(activity).handleIntent(intent, object : IApiEventHandler {
                override fun onReq(req: BaseReq?) = Unit
                override fun onErrorIntent(intent: Intent?) = Unit
                override fun onResp(resp: BaseResp?) {
                    if (resp !is Authorization.Response || !attempt.consume(resp.state)) return
                    val done = callback ?: return
                    callback = null
                    done(resp.authCode?.takeIf { resp.isSuccess && !resp.isCancel && it.isNotBlank() })
                }
            })
        }
    }
}

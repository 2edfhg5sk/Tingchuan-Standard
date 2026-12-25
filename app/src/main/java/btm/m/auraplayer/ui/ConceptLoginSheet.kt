// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import ui.feice.mochi.basic.MochiBarButton
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

// Restored from Sonora 1.1.2. Retain the foreground lifecycle and challenge expiry.
@Composable internal fun ConceptLoginSheet(account:CatalogAccount,close:()->Unit) {
    val context=androidx.compose.ui.platform.LocalContext.current
    val revision=remember(account) { account.revision }
    var attempt by remember(account) { mutableIntStateOf(1) }
    var requestId by remember { mutableIntStateOf(0) }
    var foreground by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf<LoginCode?>(null) }
    var status by remember { mutableStateOf("") }
    var expires by remember { mutableLongStateOf(0L) }
    var verifyUrl by remember { mutableStateOf("") }
    val owner = remember(account) { account.loginEpoch }
    fun reset() { code=null;attempt=0;status="";expires=0L;verifyUrl="";requestId++ }
    LifecycleResumeEffect(account) {
        foreground = true
        onPauseOrDispose {
            foreground = false
            // Stop polling while hidden. Resume the same challenge until its deadline.
        }
    }
    LaunchedEffect(account, attempt, foreground, requestId) {
        if (attempt == 0 || !foreground) return@LaunchedEffect
        var stage = "获取二维码"
        loginTrace("kugou", "qr_start")
        try {
            if (code == null) {
                status = "正在获取授权…"
                val fresh = retryLoginRead({ status = "正在重新连接…" }) { account.kugouCode() }
                ensureActive()
                check(fresh.image.isNotBlank() || fresh.url.isNotBlank())
                expires = android.os.SystemClock.elapsedRealtime() + 120000L
                code = fresh
                loginTrace("kugou", "qr_ready")
                AppLogManager.traceMusicStage("waiting")
            }
            stage = "查询扫码状态"
            val qr = checkNotNull(code)
            val generation = requestId
            status = "等待扫码"
            while (android.os.SystemClock.elapsedRealtime() < expires) {
                delay(2200)
                if (android.os.SystemClock.elapsedRealtime() >= expires) break
                val result = retryLoginRead({ status = "连接中断，正在重试…" }) {
                    if (android.os.SystemClock.elapsedRealtime() >= expires) throw LoginIssue("二维码已过期")
                    qr.poll()
                }
                ensureActive()
                if (generation != requestId || !foreground || code !== qr) return@LaunchedEffect
                if (android.os.SystemClock.elapsedRealtime()>=expires) break
                if (result.ok) {
                    stage = "验证账号"
                    status="正在验证账号…";code=null
                    if (account.loginEpoch != owner) throw LoginIssue("账号已变化，请重新扫码")
                    withTimeoutOrNull(25000L) { account.verifyConcept(result,revision); true }
                        ?: throw LoginIssue("账号验证超时，请刷新二维码")
                    loginTrace("kugou", "success")
                    Toast.makeText(context,"酷狗概念版登录成功",Toast.LENGTH_SHORT).show();close();return@LaunchedEffect
                }
                if (result.verifyUrl.isNotBlank()) verifyUrl=result.verifyUrl
                if (result.message.contains("安全验证")) {
                    loginTrace("kugou", "verify_required")
                    AppLogManager.traceMusicDetail("kg_login_verify_required")
                }
                status=when {
                    result.message.contains("安全验证") -> result.message
                    result.message.contains("已扫码") -> "已扫码，请在手机上确认"
                    result.message.contains("拒绝") -> "已取消授权"
                    result.message.contains("过期") -> "二维码已过期"
                    result.message.contains("失败") || result.message.contains("错误") -> "暂时无法验证，请重试"
                    else -> "等待扫码"
                }
                if (status !in listOf("等待扫码","已扫码，请在手机上确认")) { code=null;return@LaunchedEffect }
            }
            status="二维码已过期";code=null
        } catch (e:CancellationException) { throw e }
        catch (e:Exception) { ensureActive(); code=null;AppLogManager.traceMusicDetail("login_failed "+stage+" "+e.javaClass.simpleName);loginTrace("kugou", "failed", "stage=$stage | ${e.javaClass.simpleName}");status=loginError(stage, e) }
        catch (_:LinkageError) { loginTrace("kugou", "failed", "linkage"); code=null;status="此设备无法加载酷狗组件" }
    }
    AuraActionSheet(true,{reset();close()},title="酷狗概念版扫码登录",summary=status.ifBlank { "用酷狗概念版 App 扫码并在手机上确认" },showCloseButton=true,
        initiallyExpanded=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<480) {
        code?.let { qr ->
            Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) { CatalogQrImage(qr.image,qr.url) }
            Preference("请使用酷狗概念版 App 扫码","仅在自己的手机上确认授权，请勿转发二维码",false) {}
        }
        if (status.contains("安全验证") || verifyUrl.isNotBlank()) {
            Preference("打开酷狗概念版完成安全验证","在官方 App 中完成滑块/短信等平台验证后返回刷新二维码",foreground) {
                loginTrace("kugou", "verify_open_app")
                if (!openKugouForVerify(context)) status="未找到酷狗概念版，请安装或在官方 App 中完成验证"
            }
            if (verifyUrl.isNotBlank()) Preference("打开安全验证页面","完成平台页面显示的验证后返回刷新二维码",foreground) {
                loginTrace("kugou", "verify_open_web")
                val opened=runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(verifyUrl))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }.getOrDefault(false)
                if (!opened) status="无法打开验证页面，请打开酷狗概念版完成验证"
            }
        }
        Preference("刷新二维码",enabled=foreground && !status.startsWith("正在")) { reset();attempt=1 }
    }
}

/** 扫码登录通用流程：出码、轮询、手机确认后由应用完成会话交换与核验。 */
@Composable internal fun QrLoginSheet(
    account: CatalogAccount,
    close: () -> Unit,
    title: String,
    hint: String,
    successText: String,
    code: suspend () -> LoginCode,
    verify: suspend (KugouLoginResult) -> Unit,
    sodaBack: (() -> Unit)? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    val context=androidx.compose.ui.platform.LocalContext.current
    val owner=remember(account) { account.loginEpoch }
    var attempt by remember(account) { mutableIntStateOf(1) }
    var requestId by remember { mutableIntStateOf(0) }
    var foreground by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf<LoginCode?>(null) }
    var status by remember { mutableStateOf("") }
    var locked by remember { mutableStateOf(false) }
    var expires by remember { mutableLongStateOf(0L) }
    fun reset() { code=null;attempt=0;status="";expires=0L;requestId++ }
    LifecycleResumeEffect(account) {
        foreground = true
        onPauseOrDispose { foreground = false }
    }
    LaunchedEffect(account, attempt, requestId) {
        if (attempt == 0) return@LaunchedEffect
        // Pausing suspends new polls, not an already received one-shot confirmation.
        snapshotFlow { foreground }.first { it }
        var stage = "获取二维码"
        loginTrace(account.id, "qr_start")
        try {
            if (code == null) {
                status = "正在获取授权…"
                val fresh = retryLoginRead({ status = "正在重新连接…" }) { code() }
                ensureActive()
                check(fresh.image.isNotBlank() || fresh.url.isNotBlank())
                expires = android.os.SystemClock.elapsedRealtime() + 120000L
                code = fresh
                loginTrace(account.id, "qr_ready")
            }
            stage = "查询扫码状态"
            val qr = checkNotNull(code)
            val generation = requestId
            val progress = if (account.id == QS) SodaQrState(expires - 120000L) else null
            status = if (progress != null) hint else "等待扫码"
            while (android.os.SystemClock.elapsedRealtime() < expires) {
                snapshotFlow { foreground }.first { it }
                delay(2200)
                if (!foreground) continue
                if (android.os.SystemClock.elapsedRealtime() >= expires) break
                val result = if (progress != null) {
                    if (account.loginEpoch != owner) throw LoginIssue("账号已变化，请重新扫码")
                    withTimeoutOrNull(expires - android.os.SystemClock.elapsedRealtime()) {
                        retryLoginRead({ status = "连接中断，正在重试…" }) {
                            if (android.os.SystemClock.elapsedRealtime() >= expires) throw LoginIssue("二维码已过期")
                            qr.poll()
                        }
                    } ?: break
                } else retryLoginRead({ status = "连接中断，正在重试…" }) {
                    if (android.os.SystemClock.elapsedRealtime() >= expires) throw LoginIssue("二维码已过期")
                    qr.poll()
                }
                ensureActive()
                if (generation != requestId || code !== qr || !foreground) return@LaunchedEffect
                if (android.os.SystemClock.elapsedRealtime() >= expires) break
                if (result.ok) {
                    locked = true
                    stage = "验证账号"
                    status="正在验证账号…";code=null
                    if (account.loginEpoch!=owner) throw LoginIssue("账号已变化，请重新扫码")
                    withTimeoutOrNull(25000L) { verify(result); true }
                        ?: throw LoginIssue("账号验证超时，请刷新二维码")
                    ensureActive()
                    if (!account.saved || account.profile==null) throw LoginIssue("未能保存账号，请重新扫码")
                    AppLogManager.traceMusicDetail("qr_status "+account.id+" saved")
                    loginTrace(account.id, "success")
                    Toast.makeText(context,successText,Toast.LENGTH_SHORT).show()
                    close();return@LaunchedEffect
                }
                if (progress != null) {
                    val step = result.sodaStep ?: throw LoginIssue(result.message)
                    progress.advance(step, android.os.SystemClock.elapsedRealtime())
                    expires = progress.deadline
                    locked = progress.step == SodaStep.FINISHING
                    status = if (progress.step == SodaStep.WAITING) hint else progress.step.label
                    continue
                }
                // 仅这些状态继续轮询；其余（未取得会话、安全验证、访问太频繁等）停止并展示原因。
                val transient = result.message == "等待扫码" || result.message.contains("已扫码") ||
                    result.message.startsWith("等待扫码（") || result.message.startsWith("连接中断") || result.message.startsWith("扫码状态响应无效") || result.message == "网络错误"
                status=when {
                    result.message.contains("过期") -> "二维码已过期"
                    result.message.contains("已扫码") -> "已扫码，请在手机上确认"
                    result.message.contains("等待扫码") -> "等待扫码"
                    else -> result.message.ifBlank { "等待扫码" }
                }
                if (status == "二维码已过期" || !transient) { code=null;return@LaunchedEffect }
            }
            status=progress?.timeoutMessage() ?: "二维码已过期";code=null
        } catch (e:CancellationException) { throw e }
        catch (e:Exception) { ensureActive(); code=null;AppLogManager.traceMusicDetail("qr_status "+account.id+" "+stage+" "+e.javaClass.simpleName);loginTrace(account.id, "failed", "stage=$stage | ${e.javaClass.simpleName}");status=loginError(stage, e) }
        finally { if (attempt != 0 && code == null) locked = false }
    }
    if (sodaBack != null) {
        SodaScanSheet(status.ifBlank { hint }, if (locked) null else code,
            foreground && !locked && (code != null || (status.isNotBlank() && !status.startsWith("正在"))),
            back = { reset(); sodaBack() }, reload = { reset(); attempt = 1 })
        return
    }
    AuraActionSheet(true,{reset();close()},title=title,summary=status.ifBlank { hint },showCloseButton=true,
        initiallyExpanded=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<480) {
        code?.let { qr ->
            Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) { CatalogQrImage(qr.image,qr.url) }
            Preference(hint,"仅在自己的手机上确认授权，请勿转发二维码",false) {}
        }
        Preference("刷新二维码",enabled=foreground && !status.startsWith("正在")) { reset();attempt=1 }
        extra?.invoke()
    }
}


// Adapted from the 1.4.14 SodaWebLoginActivity layout; the result stays in the account scope.
@Composable private fun SodaScanSheet(status: String, qr: LoginCode?, refreshable: Boolean,
    back: () -> Unit, reload: () -> Unit) {
    AuraMochiSheet(show = true, onDismissRequest = back, expandedOnly = true) {
        Column(Modifier.fillMaxSize()) {
            AuraMochiSheetHeader(
                title = "汽水音乐安全扫码登录",
                onClose = { back() },
                onConfirm = null,
                trailingActions = { if (refreshable) MochiBarButton(text = "刷新", onClick = reload) },
            )
            val bottom = LocalAuraSheetBottomInset.current + 16.dp
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = bottom),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(10.dp))
                Text(status, style = MochiTheme.textStyles.bodyMedium)
                qr?.let { code ->
                    Spacer(Modifier.height(20.dp))
                    CatalogQrImage(code.image, code.url)
                    Spacer(Modifier.height(16.dp))
                    Text("二维码只在本机显示，请勿转发。", style = MochiTheme.textStyles.bodyMedium)
                }
                Spacer(Modifier.height(18.dp))
                Text("若提示安全验证，请先在汽水音乐 App 中处理。访问频繁时请稍后再点右上角「刷新」。",
                    style = MochiTheme.textStyles.bodyMedium)
            }
        }
    }
}

@Composable internal fun BodianLoginSheet(account:CatalogAccount,close:()->Unit) = QrLoginSheet(
    account, close, "波点音乐扫码登录", "用波点音乐 App 扫码并在手机上确认", "波点音乐登录成功",
    { account.bodianCode() }, { account.verifyBodian(it, account.revision) })

@Composable internal fun KuwoLoginSheet(account:CatalogAccount,close:()->Unit) = QrLoginSheet(
    account, close, "酷我音乐扫码登录", "用酷我音乐 App 扫码并在手机上确认", "酷我音乐登录成功",
    { account.kuwoCode() }, { account.verifyKuwo(it, account.revision) })

@Composable
internal fun CatalogQrImage(base64: String, url: String) {
    if (base64.isBlank() && url.isBlank()) return
    val bitmap = remember(base64, url) {
        runCatching {
            val decoded = if (base64.isNotBlank() && base64.length <= 2_000_000) runCatching {
                val bytes = android.util.Base64.decode(base64.substringAfter("base64,"), android.util.Base64.DEFAULT)
                val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
                require(bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull() else null
            decoded ?: run {
                require(url.isNotBlank())
                val matrix = QRCodeWriter().encode(
                    url, BarcodeFormat.QR_CODE, 768, 768,
                    mapOf(
                        EncodeHintType.CHARACTER_SET to "UTF-8",
                        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                        EncodeHintType.MARGIN to 4,
                    ),
                )
                val pixels = IntArray(matrix.width * matrix.height) { i ->
                    if (matrix[i % matrix.width, i / matrix.width]) android.graphics.Color.BLACK
                    else android.graphics.Color.WHITE
                }
                Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            }
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap.asImageBitmap(),
            contentDescription = tr("catalog_qr", "登录二维码"),
            modifier = Modifier.size(200.dp),
        )
    }
    else EmptyState("二维码无法显示，请刷新")
}

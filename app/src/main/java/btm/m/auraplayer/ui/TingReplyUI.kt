package btm.m.auraplayer.ui

import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.update.*
import top.yukonga.miuix.kmp.basic.Text
import kotlinx.coroutines.*

/** Shows unseen developer replies for feedback submitted by this install and allows replying in place. */
@Composable
internal fun StartupTingReplyPopups(disabled: Boolean, open: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<List<ReplyPopup>>(emptyList()) }
    var replyTo by remember { mutableStateOf<Pair<ReplyPopup, Receipt>?>(null) }
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(disabled) {
        if (disabled) return@LaunchedEffect
        delay(2600)
        try {
            val (deviceItems, localItems) = withContext(Dispatchers.IO) {
                // Query device-bound popups and local receipts in parallel so a slow device
                // endpoint can never delay the receipt-based fallback (or vice versa).
                coroutineScope {
                    val device = async { runCatching { FeedbackClient.popupReplies(ctx) }.getOrDefault(emptyList()) }
                    val local = async { runCatching { FeedbackClient.localPendingReplies(ctx) }.getOrDefault(emptyList()) }
                    device.await() to local.await()
                }
            }
            val items = (deviceItems + localItems).distinctBy { it.id }
                .sortedByDescending { it.time }.take(5)
            if (items.isNotEmpty()) {
                pending = items
                AppJournal.activity("FEEDBACK_REPLY", "popup | ${items.size} | " + items.joinToString(",") { it.id.toString() })
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* reply notifications are best-effort */ }
    }

    val current = pending.firstOrNull()
    LaunchedEffect(current?.id) {
        if (current != null) {
            FeedbackClient.markLocalRepliesSeen(ctx, listOf(current.id))
            runCatching {
                withContext(Dispatchers.IO) { FeedbackClient.markRepliesSeen(ctx, listOf(current.id)) }
            }
        }
    }
    if (current != null) {
        val ticket = FeedbackClient.history(ctx).firstOrNull { it.id == current.feedbackId }
        val summary = buildString {
            append(current.content)
            if (ticket == null) append("\n\n本机未保存这条反馈的查询回执，可打开反馈页面查看公开答疑。")
        }
        AuraConfirmationDialog(
            true,
            "开发者回复 · 反馈 #${current.feedbackId}",
            summary,
            if (ticket == null) "打开会话" else "回复",
            { pending = pending.drop(1) },
            cancelLabel = "稍后",
        ) {
            pending = pending.drop(1)
            if (ticket == null) {
                open("ting_feedback")
            } else {
                draft = ""
                error = ""
                replyTo = current to ticket
            }
        }
    }

    replyTo?.let { (popup, ticket) ->
        AuraInputSheet(
            show = true,
            title = "回复开发者 · 反馈 #${ticket.id}",
            onDismissRequest = { if (!sending) { replyTo = null; error = "" } },
            onConfirm = {
                val text = draft.trim()
                if (!sending && FeedbackClient.valid(text)) {
                    sending = true
                    error = ""
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { FeedbackClient.sendFollowup(ctx, ticket, text) }
                            replyTo = null
                            draft = ""
                            Toast.makeText(ctx, "已发送，开发者回复后会继续通知", Toast.LENGTH_SHORT).show()
                            AppJournal.activity("FEEDBACK_REPLY", "followup_sent | #${ticket.id}")
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            error = (e as? FeedbackFailure)?.hint ?: "发送失败，请检查网络后重试"
                        } finally { sending = false }
                    }
                }
            },
            summary = "5 至 2000 字 · 将在原反馈会话中继续对话，不新建反馈，不重新上传日志、联系方式或原反馈正文。",
            confirmEnabled = !sending && FeedbackClient.valid(draft.trim()),
            confirmLabel = if (sending) "发送中…" else "发送回复",
            dismissEnabled = !sending,
        ) {
            if (error.isNotBlank()) Text(error, Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            MochiFormField(
                draft,
                { draft = it.take(4000) },
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                label = "回复内容",
                enabled = !sending,
                maxLines = 5,
            )
        }
    }
}

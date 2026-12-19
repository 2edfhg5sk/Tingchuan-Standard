// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.Comment
import btm.m.auraplayer.data.CommentSort
import btm.m.auraplayer.data.CommentsClient
import btm.m.auraplayer.data.QS
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.data.isQq
import btm.m.auraplayer.data.netease
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.LikeSelected
import top.yukonga.miuix.kmp.icon.symbol.Reply
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun songCommentsRoute(song: Song): String = "song_comments:" + Uri.encode(song.key)

private data class ReplyTarget(
    val rootId: String,
    val rootUserName: String,
    val replyId: String = "",
    val replyUserName: String = "",
    val replyUserId: String = "",
    /** 酷狗楼中楼回复需要带回评论池 special_id 与被回复内容（作引用后缀）。 */
    val specialId: String = "",
    val replyContent: String = "",
) {
    val targetName: String get() = replyUserName.ifBlank { rootUserName }
}

private data class DeleteTarget(val rootId: String, val replyId: String, val summary: String)

private data class LikeOverride(val liked: Boolean, val delta: Int)

/** 楼中楼默认收起：先显示前几条内联回复，其余按需通过平台接口懒加载。 */
private const val REPLIES_PREVIEW = 3

/** 合并内联回复与懒加载得到的回复，按 id（含草稿前缀后的平台 id）去重。 */
private fun combineReplies(inline: List<Comment>, extra: List<Comment>): List<Comment> {
    if (extra.isEmpty()) return inline
    val known = inline.flatMap { listOf(it.id, CommentsClient.CommentDrafts.strip(it.id)) }.filter { it.isNotBlank() }.toMutableSet()
    val out = ArrayList<Comment>(inline.size + extra.size)
    out.addAll(inline)
    extra.forEach { row ->
        val real = CommentsClient.CommentDrafts.strip(row.id)
        val duplicate = row.id in known || (real.isNotBlank() && real in known) ||
            inline.any { CommentDraftsSafe.matches(it, row) }
        if (!duplicate) {
            out.add(row)
            if (row.id.isNotBlank()) known.add(row.id)
        }
    }
    return out
}

/** 避免在数据层之外直接引用内部对象细节的小包装。 */
private object CommentDraftsSafe {
    fun matches(draft: Comment, row: Comment): Boolean =
        CommentsClient.CommentDrafts.isDraft(draft) && CommentsClient.CommentDrafts.matches(draft, row)
}

/** 楼中楼翻页状态（按根评论 id 记录）。 */
private data class ReplyLoadState(
    val loading: Boolean = false,
    val failed: Boolean = false,
    val hasMore: Boolean = false,
    val nextPage: Int = 0,
    val cursor: String = "",
    val loaded: Int = 0,
    /** 平台接口返回的回复总数（根评论 replyCount 缺失时用于展开/更多判断）。 */
    val total: Long = 0L,
)

private class CommentActions(
    val canInteract: Boolean,
    val canLike: Boolean,
    val myUserId: String,
    val liked: (Comment) -> Boolean,
    val likeCount: (Comment) -> Long,
    val onLike: (rootId: String, replyId: String, target: Comment) -> Unit,
    val onReply: (ReplyTarget) -> Unit,
    val onDelete: (DeleteTarget) -> Unit,
    /** 是否支持楼中楼分页懒加载（网易云/酷狗/汽水）。 */
    val canPageReplies: Boolean = false,
    val repliesFor: (Comment) -> List<Comment> = { it.replies },
    val replyExpanded: (Comment) -> Boolean = { false },
    val replyLoad: (Comment) -> ReplyLoadState? = { null },
    val onToggleReplies: (Comment) -> Unit = {},
    val onLoadMoreReplies: (Comment) -> Unit = {},
) {
    fun isOwn(comment: Comment): Boolean =
        comment.own || (myUserId.isNotBlank() && comment.userId == myUserId)
}

private fun commentTimeText(comment: Comment): String {
    if (comment.timeText.isNotBlank()) return comment.timeText
    if (comment.timestamp <= 0L) return ""
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
    return fmt.format(java.util.Date(comment.timestamp))
}

private fun compactCount(value: Long): String = when {
    value >= 100_000_000L -> compactUnit(value / 100_000_000.0, "亿")
    value >= 10_000 -> compactUnit(value / 10_000.0, "万")
    else -> value.toString()
}

private fun compactUnit(value: Double, unit: String): String {
    val text = "%.1f".format(java.util.Locale.US, value)
    return (if (text.endsWith(".0")) text.dropLast(2) else text) + unit
}

private fun clampCommentText(raw: String, maxLength: Int): String {
    if (maxLength <= 0 || raw.codePointCount(0, raw.length) <= maxLength) return raw
    val end = raw.offsetByCodePoints(0, maxLength)
    return raw.substring(0, end)
}

private fun isLoginExpired(message: String): Boolean =
    message.contains("1000016") ||
        message == "QISHUI_LOGIN_REQUIRED" || message == "SODA_LOGIN_REQUIRED" ||
        message == "LOGIN_REQUIRED" || message == "NETEASE_LOGIN_REQUIRED" ||
        message == "QQ_LOGIN_REQUIRED" || message == "KUGOU_LOGIN_REQUIRED" ||
        message == "SESSION_EXPIRED"

/** 平台专属的风控/安全验证提示；不需要验证时返回空串。 */
private fun verifyHint(message: String): String = when {
    message.contains("KUGOU_VERIFY") -> tr("comments_kugou_verify", "需要在酷狗官方客户端完成安全验证后再发送")
    message.contains("QQ_COMMENT_VERIFY") -> tr("comments_qq_verify", "需要在 QQ 音乐官方客户端完成安全验证后再发送")
    else -> ""
}

@Composable
fun CommentsPage(
    key: String,
    model: AuraViewModel,
    padding: PaddingValues,
    open: (String) -> Unit = {},
) {
    val song = model.findSongForComments(Uri.decode(key))
    // Dispose in-flight UI jobs and drafts when the active account changes.
    androidx.compose.runtime.key(key, song?.let(model::commentLoggedIn), song?.let(model::commentUserId)) {
        AccountCommentsPage(key, model, padding, open)
    }
}

@Composable
private fun AccountCommentsPage(key:String, model:AuraViewModel, padding:PaddingValues, open:(String)->Unit) {
    val decodedKey = remember(key) { Uri.decode(key) }
    val song = remember(decodedKey) { model.findSongForComments(decodedKey) }
    val defaultSort = remember { model.settings.value.commentsDefaultSort }
    var sortKey by remember(decodedKey) { mutableStateOf(defaultSort) }
    val sort = if (sortKey == "latest") CommentSort.LATEST else CommentSort.HOT
    val items = remember(decodedKey, sortKey) { mutableStateListOf<Comment>() }
    var total by remember(decodedKey, sortKey) { mutableStateOf(0L) }
    var hotCount by remember(decodedKey, sortKey) { mutableStateOf(0L) }
    var notice by remember(decodedKey, sortKey) { mutableStateOf("") }
    var cursor by remember(decodedKey, sortKey) { mutableStateOf("") }
    var pageChildrenId by remember(decodedKey, sortKey) { mutableStateOf("") }
    var nextPage by remember(decodedKey, sortKey) { mutableIntStateOf(0) }
    var hasMore by remember(decodedKey, sortKey) { mutableStateOf(false) }
    var loading by remember(decodedKey, sortKey) { mutableStateOf(true) }
    var loadingMore by remember(decodedKey, sortKey) { mutableStateOf(false) }
    var failed by remember(decodedKey, sortKey) { mutableStateOf(false) }
    var loadMoreFailed by remember(decodedKey, sortKey) { mutableStateOf(false) }
    var reloadTick by remember(decodedKey, sortKey) { mutableIntStateOf(0) }
    val likeOverrides = remember(decodedKey) { mutableStateMapOf<String, LikeOverride>() }
    var draft by remember(decodedKey) { mutableStateOf("") }
    var replyTarget by remember(decodedKey) { mutableStateOf<ReplyTarget?>(null) }
    // 刚发布成功但服务端列表尚未返回的评论：先显示在顶部/回复末尾，列表返回后按 id 或
    // 「本人 + 相同内容」合并为服务端行，避免上游延迟导致自己看不到刚发的评论。
    // 本机记录持久化：退出重进评论区仍能看到自己发过的评论。
    val persisted = remember(decodedKey) { model.findSongForComments(decodedKey)?.let { model.loadCommentDraftState(it) } ?: CommentsClient.CommentDraftStore.State() }
    val pendingTop = remember(decodedKey) { mutableStateListOf<Comment>().apply { addAll(persisted.records) } }
    val pendingReplies = remember(decodedKey) { mutableStateMapOf<String, List<Comment>>().apply { putAll(persisted.replies) } }
    val deletedIds = remember(decodedKey) { mutableSetOf<String>().apply { addAll(persisted.deleted.keys) } }
    // 楼中楼展开状态与懒加载缓存：默认收起只显示前几条，展开/翻页时按需调用平台接口。
    val expandedReplies = remember(decodedKey, sortKey) { mutableStateMapOf<String, Boolean>() }
    val extraReplies = remember(decodedKey, sortKey) { mutableStateMapOf<String, List<Comment>>() }
    val replyLoads = remember(decodedKey, sortKey) { mutableStateMapOf<String, ReplyLoadState>() }
    var sending by remember(decodedKey) { mutableStateOf(false) }
    var pendingDelete by remember(decodedKey) { mutableStateOf<DeleteTarget?>(null) }
    var composerHeight by remember(decodedKey) { mutableIntStateOf(0) }
    val focusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun removeDraft(rootId: String, replyId: String) {
        val realRoot = CommentsClient.CommentDrafts.strip(rootId)
        fun same(id: String, target: String, real: String) =
            id == target || (real.isNotBlank() && CommentsClient.CommentDrafts.strip(id) == real)
        val rootKeys = listOf(rootId, realRoot).filter { it.isNotBlank() }.distinct()
        if (replyId.isBlank()) {
            val targets = rootKeys
            pendingTop.removeAll { c -> targets.any { same(c.id, it, realRoot) } }
            items.removeAll { c -> targets.any { same(c.id, it, realRoot) } }
            if (total > 0) total -= 1
            rootKeys.forEach { pendingReplies.remove(it) }
            return
        }
        val realReply = CommentsClient.CommentDrafts.strip(replyId)
        rootKeys.forEach { key ->
            pendingReplies[key]?.let { drafts ->
                val left = drafts.filterNot { same(it.id, replyId, realReply) }
                if (left.isEmpty()) pendingReplies.remove(key) else pendingReplies[key] = left
            }
        }
        val index = items.indexOfFirst { root -> rootKeys.any { same(root.id, it, realRoot) } }
        if (index >= 0) {
            val root = items[index]
            val replies = root.replies.filterNot { same(it.id, replyId, realReply) }
            if (replies.size != root.replies.size) {
                items[index] = root.copy(replies = replies, replyCount = (root.replyCount - 1).coerceAtLeast(0))
            }
        }
    }

    /**
     * 把服务端行与本机记录合并（任何排序下都生效）：
     * - 服务端已出现的行以服务端行替换本机记录，并标记 own；
     * - 服务端尚未返回的本机记录仍保留在顶部；
     * - 已删除的平台 id 从服务端结果中过滤掉，避免上游延迟返回的旧行复活。
     */
    // 合并某条根评论的完整回复视图：内联 + 懒加载 + 本机草稿，过滤已删除项。
    fun repliesOf(root: Comment): List<Comment> {
        val extra = extraReplies[root.id].orEmpty().filterNot { it.id in deletedIds }
        val combined = combineReplies(root.replies, extra)
        val drafts = pendingReplies[root.id].orEmpty()
        val draftsFiltered = drafts.filterNot { it.id in deletedIds }
        if (draftsFiltered.isEmpty()) return combined
        return CommentsClient.CommentDrafts.mergeReplies(combined, draftsFiltered).first
    }

    fun mergeServer(rows: List<Comment>): List<Comment> {
        val visible = rows.filterNot { it.id in deletedIds }
            .map { root ->
                val replies = root.replies.filterNot { it.id in deletedIds }
                if (replies.size != root.replies.size) root.copy(replies = replies) else root
            }
        val before = pendingTop.toList()
        val (merged, leftTop) = CommentsClient.CommentDrafts.merge(visible, pendingTop)
        pendingTop.clear(); pendingTop.addAll(leftTop)
        // 顶层草稿已落库时，把挂在草稿 id 下的楼中楼回复迁移到服务端 id 上。
        before.forEach { draft ->
            val replyDrafts = pendingReplies[draft.id].orEmpty()
            if (replyDrafts.isEmpty()) return@forEach
            val row = visible.firstOrNull { CommentsClient.CommentDrafts.matches(draft, it) } ?: return@forEach
            pendingReplies[row.id] = pendingReplies[row.id].orEmpty() + replyDrafts
            pendingReplies.remove(draft.id)
        }
        val leftReplies = mutableMapOf<String, List<Comment>>()
        val out = merged.map { root ->
            val drafts = pendingReplies[root.id].orEmpty().filterNot { it.id in deletedIds }
            if (drafts.isEmpty()) return@map root
            val (replies, remaining) = CommentsClient.CommentDrafts.mergeReplies(root.replies, drafts)
            if (remaining.isNotEmpty()) leftReplies[root.id] = remaining
            root.copy(replies = replies)
        }
        val next = btm.m.auraplayer.data.remainingCommentReplies(pendingReplies,merged,leftReplies)
        pendingReplies.clear(); pendingReplies.putAll(next)
        return out
    }

    suspend fun loadFirst() {
        val target = song ?: run { loading = false; failed = true; return }
        loading = true; failed = false; loadMoreFailed = false
        try {
            val page = model.loadSongComments(target, sort, page = 0, cursor = "", forceRefresh = reloadTick > 0)
            // 非「最新」排序时服务端不会把我刚发的评论排进前面：只把尚未落库的本机记录置顶显示。
            val merged = mergeServer(page.items)
            items.clear(); items.addAll(merged)
            // 平台总数与当前列表取较大值：本机草稿尚未进入平台计数时不会少显示，也不会重复加 1。
            total = maxOf(page.total, merged.size.toLong())
            hotCount = page.hotCount; notice = page.notice
            cursor = page.cursor; nextPage = page.nextOffset; hasMore = page.hasMore
            pageChildrenId = page.childrenId
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }

    LaunchedEffect(decodedKey, sortKey, reloadTick) { loadFirst() }

    if (song == null) {
        LazyColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item("comments_missing") {
                SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(16.dp)) {
                    Text(tr("comments_song_missing", "找不到这首歌的信息，评论暂不可用"), style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        }
        return
    }

    val writeProvider = CommentsClient.writeProvider(song) ?: ""
    val canPost = writeProvider.isNotEmpty()
    val canLike = CommentsClient.canLike(song)
    val loggedIn = if (canPost) model.commentLoggedIn(song) else false
    val myUserId = if (canPost) model.commentUserId(song) else ""
    val loginRoute = model.commentLoginRoute(song)
    val platformName = tr("platform_$writeProvider", CommentsClient.providerLabel(
        if (song.isQq) "qq" else if (song.netease) "netease" else song.provider
    ))
    val maxLength = if (canPost) CommentsClient.maxCommentLength(song) else 0

    fun loadMore() {
        if (loadingMore || loading || !hasMore) return
        loadingMore = true; loadMoreFailed = false
        scope.launch {
            try {
                val page = model.loadSongComments(song, sort, page = nextPage, cursor = cursor)
                val existing = items.map { it.id }.toMutableSet()
                val fresh = mergeServer(page.items).filter { it.id.isEmpty() || existing.add(it.id) }
                items.addAll(fresh)
                cursor = page.cursor.ifBlank { cursor }
                if (page.childrenId.isNotBlank()) pageChildrenId = page.childrenId
                nextPage = page.nextOffset
                hasMore = page.hasMore && fresh.isNotEmpty()
                total = maxOf(total, page.total, items.size.toLong())
                if (page.notice.isNotBlank()) notice = page.notice
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { loadMoreFailed = true }
            finally { loadingMore = false }
        }
    }

    val handleLike: (String, String, Comment) -> Unit = { rootId, replyId, target ->
        if (canLike) {
            if (!loggedIn) {
                open(loginRoute)
            } else if (target.id.isNotBlank() && !CommentsClient.CommentDrafts.isDraft(target)) {
                val baseLiked = target.liked
                val next = likeOverrides[target.id]?.liked?.let { !it } ?: !baseLiked
                val previous = likeOverrides[target.id]
                likeOverrides[target.id] = LikeOverride(next, (if (next) 1 else 0) - (if (baseLiked) 1 else 0))
                scope.launch {
                    try {
                        val ok = model.actSongComment(song, rootId, replyId, next)
                        if (!ok) throw java.io.IOException("LIKE_FAILED")
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (previous == null) likeOverrides.remove(target.id) else likeOverrides[target.id] = previous
                        val message = e.message.orEmpty()
                        if (isLoginExpired(message)) {
                            toast(tr("comments_login_expired", "%s登录已失效，请重新登录").format(platformName))
                            open(loginRoute)
                        } else {
                            toast(tr("comments_action_failed", "操作失败，请稍后重试"))
                        }
                    }
                }
            }
        }
    }

    val handleReply: (ReplyTarget) -> Unit = { target ->
        when {
            !loggedIn -> open(loginRoute)
            CommentsClient.CommentDrafts.isDraftId(target.rootId) -> toast(tr("comments_sync_wait", "评论正在同步，请稍后再回复"))
            else -> replyTarget = target
        }
    }

    val handleDelete: (DeleteTarget) -> Unit = { target ->
        if (!loggedIn) open(loginRoute) else pendingDelete = target
    }

    val canPageReplies = CommentsClient.supportsReplyPaging(song)
    val replyNeedsLogin = CommentsClient.replyPagingNeedsLogin(song)
    val replyLogProvider = song.provider.ifBlank { if (song.netease) "netease" else "qq" }

    fun replyTotalOf(root: Comment): Long = maxOf(
        root.replyCount.toLong(),
        repliesOf(root).size.toLong(),
        replyLoads[root.id]?.total ?: 0L,
    )

    fun loadRepliesPage(root: Comment, reset: Boolean) {
        val rootId = root.id
        if (rootId.isBlank() || CommentsClient.CommentDrafts.isDraftId(rootId)) return
        val visibleCount = repliesOf(root).size
        val knownTotal = replyTotalOf(root)
        val state = replyLoads[rootId] ?: ReplyLoadState(
            hasMore = canPageReplies && knownTotal > visibleCount,
            total = knownTotal,
        )
        if (state.loading) return
        if (!reset && !state.hasMore && !state.failed) return
        val pageIndex = if (reset) 0 else state.nextPage
        val cursor = if (reset) "" else state.cursor
        val previousCursor = if (reset) "" else state.cursor
        replyLoads[rootId] = state.copy(loading = true, failed = false)
        scope.launch {
            try {
                val page = model.loadSongCommentReplies(
                    song = song,
                    rootId = CommentsClient.CommentDrafts.strip(rootId),
                    rootSpecialId = root.specialId.ifBlank { pageChildrenId },
                    cursor = cursor,
                    page = pageIndex,
                )
                val before = extraReplies[rootId].orEmpty()
                val after = if (reset) page.items else combineReplies(before, page.items)
                extraReplies[rootId] = after
                AppJournal.activity("COMMENTS_REPLIES", "$replyLogProvider | root=$rootId | page=$pageIndex | items=${page.items.size} | total=${page.total} | more=${page.hasMore}")
                val grew = reset || after.size > before.size
                val nextCursor = page.cursor
                val cursorAdvanced = nextCursor.isBlank() || nextCursor != previousCursor
                val hasMore = page.hasMore && page.items.isNotEmpty() && grew && cursorAdvanced
                replyLoads[rootId] = ReplyLoadState(
                    loading = false, failed = false,
                    hasMore = hasMore,
                    nextPage = page.nextOffset.takeIf { it > 0 } ?: (pageIndex + 1),
                    cursor = nextCursor.ifBlank { state.cursor },
                    loaded = (if (reset) 0 else state.loaded) + page.items.size,
                    total = maxOf(state.total, page.total, after.size.toLong()),
                )
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                AppJournal.activity("COMMENTS_REPLIES_FAILED", "$replyLogProvider | root=$rootId | page=$pageIndex | err=${e.javaClass.simpleName} | ${e.message.orEmpty().take(100)}")
                replyLoads[rootId] = (replyLoads[rootId] ?: state).copy(loading = false, failed = true)
            }
        }
    }

    val actions = CommentActions(
        canInteract = canPost,
        canLike = canLike,
        myUserId = myUserId,
        liked = { comment -> likeOverrides[comment.id]?.liked ?: comment.liked },
        likeCount = { comment ->
            (comment.likeCount + (likeOverrides[comment.id]?.delta ?: 0)).coerceAtLeast(0L)
        },
        onLike = handleLike,
        onReply = handleReply,
        onDelete = handleDelete,
        canPageReplies = canPageReplies,
        repliesFor = { root -> repliesOf(root) },
        replyExpanded = { root -> expandedReplies[root.id] == true },
        replyLoad = { root -> replyLoads[root.id] },
        onToggleReplies = { root ->
            if (expandedReplies[root.id] == true) {
                expandedReplies[root.id] = false
            } else if (replyNeedsLogin && !loggedIn) {
                open(loginRoute)
            } else {
                expandedReplies[root.id] = true
                val visible = repliesOf(root).size
                val total = replyTotalOf(root)
                if (canPageReplies && visible < total && replyLoads[root.id] == null) loadRepliesPage(root, reset = true)
            }
        },
        onLoadMoreReplies = { root -> loadRepliesPage(root, reset = false) },
    )

    fun submit() {
        if (sending) return
        if (!loggedIn) { open(loginRoute); return }
        val clean = draft.trim()
        if (clean.isEmpty() || !canPost) return
        val target = replyTarget
        sending = true
        focusManager.clearFocus()
        keyboard?.hide()
        scope.launch {
            try {
                val created = model.sendSongComment(
                    song = song,
                    text = clean,
                    replyToCommentId = target?.rootId.orEmpty(),
                    replyToReplyId = target?.replyId.orEmpty(),
                    replyToUserId = if (target != null && target.replyId.isNotBlank()) target.replyUserId else "",
                    replyToUserName = if (target != null && target.replyId.isNotBlank()) target.replyUserName else "",
                    replyToContent = if (target != null && target.replyId.isNotBlank()) target.replyContent else "",
                    rootSpecialId = target?.specialId.orEmpty(),
                )
                draft = ""
                replyTarget = null
                toast(tr("comments_sent", "评论已发布"))
                val now = System.currentTimeMillis()
                val myName = model.commentMyName(song).ifBlank { tr("comments_me", "我") }
                val myAvatar = model.commentMyAvatar(song)
                if (target == null) {
                    // 顶层评论：先作为草稿置顶，切到「最新」或直接重载，服务端行返回后自动去重合并。
                    val comment = Comment(
                        id = CommentsClient.CommentDrafts.id(created),
                        userName = myName,
                        avatar = myAvatar,
                        content = clean,
                        timeText = tr("comments_just_now", "刚刚"),
                        timestamp = now,
                        userId = myUserId,
                        own = true,
                    )
                    pendingTop.add(comment)
                    model.rememberMyComment(song, comment)
                    if (sortKey != "latest") sortKey = "latest" else {
                        // 当前列表仍持有旧数据：先把草稿放到顶部，再重载第一页。
                        val existing = items.map { it.id }.toSet()
                        if (comment.id !in existing) items.add(0, comment)
                        total = total + 1
                        reloadTick++
                    }
                } else {
                    // 楼中楼回复：先追加到目标评论的回复末尾（服务端返回后按内容/用户去重）。
                    val reply = Comment(
                        id = CommentsClient.CommentDrafts.id(created),
                        userName = myName,
                        avatar = myAvatar,
                        content = clean,
                        timeText = tr("comments_just_now", "刚刚"),
                        timestamp = now,
                        userId = myUserId,
                        own = true,
                    )
                    val rootKey = target.rootId
                    pendingReplies[rootKey] = pendingReplies[rootKey].orEmpty() + reply
                    model.rememberMyReply(song, rootKey, reply)
                    val index = items.indexOfFirst { it.id == rootKey }
                    if (index >= 0) {
                        val root = items[index]
                        items[index] = root.copy(
                            replies = root.replies + reply,
                            replyCount = root.replyCount + 1,
                        )
                    }
                    reloadTick++
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val message = e.message.orEmpty()
                val hint = verifyHint(message)
                if (isLoginExpired(message)) {
                    toast(tr("comments_login_expired", "%s登录已失效，请重新登录").format(platformName))
                    open(loginRoute)
                } else if (hint.isNotBlank()) {
                    toast(hint)
                } else {
                    toast(tr("comments_send_failed", "发送失败，请稍后重试"))
                }
            } finally {
                sending = false
            }
        }
    }

    val subtitle = listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · ")
    val showComposer = canPost
    val imeBottom = WindowInsets.ime.getBottom(density)
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    val bottomInset = with(density) { maxOf(imeBottom, navBottom).toDp() }
    LaunchedEffect(replyTarget?.rootId, replyTarget?.replyId, loggedIn) {
        if (loggedIn && canPost && replyTarget != null) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .then(if (showComposer) Modifier.padding(bottom = bottomInset) else Modifier),
    ) {
        val pagePadding = if (showComposer) {
            val layoutDirection = LocalLayoutDirection.current
            PaddingValues(
                start = padding.calculateLeftPadding(layoutDirection),
                top = padding.calculateTopPadding(),
                end = padding.calculateRightPadding(layoutDirection),
                bottom = with(density) { composerHeight.toDp() } + 12.dp,
            )
        } else padding
        LazyColumn(
            pageContentModifier(),
            contentPadding = pagePadding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("comments_header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp, start = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Artwork(uri = song.artwork, modifier = Modifier.size(52.dp), cornerRadius = 12.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(song.title, style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle.isNotBlank()) {
                            Text(subtitle, style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    val label = CommentsClient.providerLabel(if (song.isQq) "qq" else if (song.netease) "netease" else song.provider)
                    Text(if (song.provider == btm.m.auraplayer.data.BD) "波点 · 酷我曲库评论" else label, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.primary)
                }
            }

            item("comments_sort") {
                TabRow(
                    tabs = listOf(tr("comments_sort_hot", "热门"), tr("comments_sort_latest", "最新")),
                    selectedTabIndex = if (sort == CommentSort.HOT) 0 else 1,
                    onTabSelected = { index -> sortKey = if (index == 0) "hot" else "latest" },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (loading && items.isEmpty()) {
                item("comments_loading") {
                    SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(16.dp)) {
                        Text(tr("loading", "正在加载…"), style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            } else if (failed && items.isEmpty()) {
                item("comments_error") {
                    SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(16.dp)) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassDialogButton(onClick = { reloadTick++ }) {
                                Text(tr("cloud_load_retry", "加载失败，点击重试"))
                            }
                            if (canPost) {
                                Text(
                                    text = tr("comments_relogin", "重新登录%s账号").format(platformName),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { open(loginRoute) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            } else if (items.isEmpty() && !loading) {
                item("comments_empty") {
                    SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(18.dp)) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(tr("comments_empty", "暂无评论"), style = MiuixTheme.textStyles.body1,
                                fontWeight = FontWeight.Medium)
                            Text(tr("comments_empty_summary", "这首歌还没有可显示的评论"), style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            } else {
                item("comments_summary") {
                    val summary = buildString {
                        append(tr("comments_total_label", "共 %s 条评论").format(compactCount(total)))
                        if (sort == CommentSort.HOT && hotCount > 0 && hotCount != total) {
                            append(" · ")
                            append(tr("comments_hot_label", "热评 %s 条").format(compactCount(hotCount)))
                        }
                        val hint = when (notice) {
                            "share_preview" -> tr("comments_share_preview_hint", "汽水未登录，仅显示少量热门评论")
                            "unlogged" -> tr("comments_unlogged_hint", "汽水未登录，评论暂不可用")
                            else -> ""
                        }
                        if (hint.isNotBlank()) append(" · ").append(hint)
                    }
                    Text(summary, style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 6.dp))
                }

                itemsIndexed(items, key = { index, comment -> "${sortKey}:${index}:${comment.id}" }) { _, comment ->
                    CommentCard(
                        comment = comment,
                        rootId = comment.id,
                        rootUserName = comment.userName.ifBlank { tr("comments_anonymous", "匿名用户") },
                        pageSpecialId = pageChildrenId,
                        actions = actions,
                    )
                }

                if (hasMore || loadingMore || loadMoreFailed) {
                    item("comments_footer") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                            when {
                                loadMoreFailed -> GlassDialogButton(onClick = {
                                    loadMoreFailed = false
                                    loadMore()
                                }) { Text(tr("cloud_load_retry", "加载失败，点击重试")) }
                                loadingMore -> Text(tr("loading", "正在加载…"), style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                else -> GlassDialogButton(onClick = { loadMore() }) {
                                    Text(tr("comments_load_more", "加载更多"))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showComposer) {
            CommentComposer(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { composerHeight = it.height },
                draft = draft,
                onDraftChange = { draft = clampCommentText(it, maxLength) },
                replyTarget = replyTarget,
                sending = sending,
                loggedIn = loggedIn,
                platformName = platformName,
                maxLength = maxLength,
                focusRequester = focusRequester,
                onCancelReply = { replyTarget = null },
                onLogin = { open(loginRoute) },
                onSend = { submit() },
            )
        }

        val deleteTarget = pendingDelete
        AuraConfirmationDialog(
            show = deleteTarget != null,
            title = tr("comments_delete_title", "删除这条评论？"),
            summary = deleteTarget?.summary?.takeIf { it.isNotBlank() },
            confirmLabel = tr("delete", "删除"),
            destructive = true,
            onDismissRequest = { pendingDelete = null },
            onConfirm = {
                val target = deleteTarget
                pendingDelete = null
                if (target != null) scope.launch {
                    try {
                        val realRoot = CommentsClient.CommentDrafts.strip(target.rootId)
                        val realReply = CommentsClient.CommentDrafts.strip(target.replyId)
                        if (realRoot.isBlank() || CommentsClient.CommentDrafts.isDraftId(target.replyId) && realReply.isBlank()) {
                            // 仍是仅本地占位的草稿：只从列表移除，不向平台发送无效删除请求。
                            removeDraft(target.rootId, target.replyId)
                            model.forgetMyComment(song, target.rootId, target.replyId, listOf(realRoot, realReply).filter { it.isNotBlank() })
                            toast(tr("comments_deleted", "已删除"))
                            return@launch
                        }
                        val ok = model.deleteSongComment(song, realRoot, realReply)
                        if (!ok) throw java.io.IOException("DELETE_FAILED")
                        // 平台已接受删除：先移除本机记录与当前行，并记录已删除 id 以屏蔽上游延迟返回的旧行，
                        // 否则重载后草稿会复活、看起来像没删掉。
                        if (replyTarget?.rootId == target.rootId && (target.replyId.isBlank() || replyTarget?.replyId == target.replyId)) {
                            replyTarget = null
                        }
                        removeDraft(target.rootId, target.replyId)
                        model.forgetMyComment(song, target.rootId, target.replyId, listOf(realRoot, realReply).filter { it.isNotBlank() })
                        deletedIds.addAll(listOfNotNull(realRoot.takeIf { it.isNotBlank() }, realReply.takeIf { it.isNotBlank() }, target.rootId, target.replyId))
                        toast(tr("comments_deleted", "已删除"))
                        reloadTick++
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        val message = e.message.orEmpty()
                        val hint = verifyHint(message)
                        if (isLoginExpired(message)) {
                            toast(tr("comments_login_expired", "%s登录已失效，请重新登录").format(platformName))
                            open(loginRoute)
                        } else if (hint.isNotBlank()) {
                            toast(hint)
                        } else {
                            toast(tr("comments_delete_failed", "删除失败，请稍后重试"))
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun CommentComposer(
    modifier: Modifier,
    draft: String,
    onDraftChange: (String) -> Unit,
    replyTarget: ReplyTarget?,
    sending: Boolean,
    loggedIn: Boolean,
    platformName: String,
    maxLength: Int,
    focusRequester: FocusRequester,
    onCancelReply: () -> Unit,
    onLogin: () -> Unit,
    onSend: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Column(modifier.fillMaxWidth().background(scheme.surface)) {
        HorizontalDivider(color = scheme.dividerLine.copy(alpha = 0.5f))
        if (!loggedIn) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = tr("comments_login_hint", "登录%s账号后发表评论").format(platformName),
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                GlassDialogButton(onClick = onLogin) {
                    Text(tr("comments_login_action", "去登录"))
                }
            }
            return@Column
        }
        if (replyTarget != null && replyTarget.targetName.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = tr("comments_replying_to", "回复 @%s").format(replyTarget.targetName),
                    style = MiuixTheme.textStyles.footnote2,
                    color = scheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onCancelReply, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = MiuixIcons.Symbol.Close1.toImageVector(),
                        contentDescription = tr("cancel", "取消"),
                        modifier = Modifier.size(16.dp),
                        tint = scheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val placeholder = if (replyTarget != null) {
                tr("comments_reply_hint", "回复 @%s…").format(replyTarget.targetName)
            } else {
                tr("comments_input_hint", "写下你想说的…")
            }
            val fieldModifier = Modifier
                .weight(1f)
                .then(if (replyTarget != null) Modifier.focusRequester(focusRequester) else Modifier)
            AuraTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = fieldModifier,
                label = placeholder,
                useLabelAsPlaceholder = true,
                enabled = !sending,
                singleLine = false,
                cornerRadius = 22.dp,
            )
            Spacer(Modifier.width(6.dp))
            val canSend = draft.isNotBlank() && !sending
            IconButton(onClick = onSend, enabled = canSend, modifier = Modifier.size(44.dp)) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (canSend) scheme.primary else scheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Symbol.Send.toImageVector(),
                        contentDescription = tr("send", "发送"),
                        modifier = Modifier.size(18.dp),
                        tint = if (canSend) scheme.onPrimary else scheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
        val count = draft.codePointCount(0, draft.length)
        if (count > 0 && maxLength > 0) {
            Text(
                text = "$count/$maxLength",
                style = MiuixTheme.textStyles.footnote2,
                color = if (count >= maxLength) scheme.error else scheme.onSurfaceVariantSummary,
                modifier = Modifier.align(Alignment.End).padding(end = 16.dp, bottom = 6.dp),
            )
        }
    }
}

@Composable
private fun CommentCard(
    comment: Comment,
    rootId: String,
    rootUserName: String,
    pageSpecialId: String = "",
    actions: CommentActions,
) {
    SeamlessCard(
        Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Artwork(uri = comment.avatar, modifier = Modifier.size(40.dp), circular = true)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = comment.userName.ifBlank { tr("comments_anonymous", "匿名用户") },
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (comment.hot) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = tr("comments_hot_badge", "热评"),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .padding(horizontal = 0.dp),
                        )
                    }
                }
                Text(
                    text = comment.content,
                    style = MiuixTheme.textStyles.body1,
                    modifier = Modifier.padding(top = 5.dp),
                )
                val commentImages = comment.images.ifEmpty { listOfNotNull(comment.imageUrl.takeIf { it.isNotBlank() }) }
                commentImages.forEachIndexed { index, image ->
                    AsyncImage(
                        model = image,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .padding(top = if (index == 0) 8.dp else 6.dp)
                            .heightIn(max = 180.dp)
                            .fillMaxWidth(if (commentImages.size == 1) 0.62f else 0.72f)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                }
                if (comment.repliedContent.isNotBlank() || comment.repliedUserName.isNotBlank()) {
                    Column(
                        Modifier
                            .padding(top = 8.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = "@" + comment.repliedUserName.ifBlank { tr("comments_anonymous", "匿名用户") },
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        if (comment.repliedContent.isNotBlank()) {
                            Text(
                                text = comment.repliedContent,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
                val replyList = actions.repliesFor(comment)
                val expanded = actions.replyExpanded(comment)
                val loadState = actions.replyLoad(comment)
                val replyTotal = maxOf(comment.replyCount.toLong(), replyList.size.toLong(), loadState?.total ?: 0L)
                if (replyList.isNotEmpty() || (replyTotal > 0 && actions.canPageReplies)) {
                    Column(
                        Modifier
                            .padding(top = 8.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val shown = if (expanded) replyList else replyList.take(REPLIES_PREVIEW)
                        shown.forEach { reply ->
                            ReplyItem(
                                reply = reply,
                                rootId = rootId,
                                rootUserName = rootUserName,
                                pageSpecialId = comment.specialId.ifBlank { pageSpecialId },
                                actions = actions,
                            )
                        }
                        val inlineOnly = !actions.canPageReplies
                        val shownTotal = if (inlineOnly) replyList.size.toLong() else replyTotal
                        val hasServerMore = actions.canPageReplies && replyTotal > replyList.size &&
                            (loadState == null || loadState.hasMore)
                        val inlineRemainder = replyList.size > REPLIES_PREVIEW
                        val needMore = hasServerMore && replyTotal > REPLIES_PREVIEW
                        val collapsedRemainder = !expanded && (inlineRemainder || (!inlineOnly && replyList.size < replyTotal))
                        if (needMore || collapsedRemainder || expanded) {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                when {
                                    loadState?.loading == true -> Text(
                                        text = tr("loading", "正在加载…"),
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                    loadState?.failed == true -> ReplyToggleText(
                                        text = tr("cloud_load_retry", "加载失败，点击重试"),
                                        onClick = { actions.onLoadMoreReplies(comment) },
                                    )
                                    !expanded -> ReplyToggleText(
                                        text = if (replyList.size > REPLIES_PREVIEW) {
                                            tr("comments_replies_expand", "展开剩余 %d 条回复").format(
                                                (shownTotal - REPLIES_PREVIEW).coerceAtLeast(0)
                                            )
                                        } else {
                                            tr("comments_replies_expand_all", "展开 %d 条回复").format(shownTotal)
                                        },
                                        onClick = { actions.onToggleReplies(comment) },
                                    )
                                    needMore -> ReplyToggleText(
                                        text = tr("comments_replies_more", "查看更多回复"),
                                        onClick = { actions.onLoadMoreReplies(comment) },
                                    )
                                    else -> ReplyToggleText(
                                        text = tr("comments_replies_collapse", "收起回复"),
                                        onClick = { actions.onToggleReplies(comment) },
                                    )
                                }
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val meta = buildList {
                        val time = commentTimeText(comment)
                        if (time.isNotBlank()) add(time)
                        if (comment.ipLocation.isNotBlank()) add(comment.ipLocation)
                        val replies = replyTotal
                        if (replies > 0) add(tr("comments_replies", "%d 条回复").format(replies))
                    }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (actions.canInteract) {
                        CommentActionRow(
                            liked = actions.liked(comment),
                            likeCount = actions.likeCount(comment),
                            isOwn = actions.isOwn(comment),
                            canLike = actions.canLike,
                            onLike = { actions.onLike(comment.id, "", comment) },
                            onReply = {
                                actions.onReply(
                                    ReplyTarget(
                                        rootId = comment.id,
                                        rootUserName = rootUserName,
                                        specialId = comment.specialId.ifBlank { pageSpecialId },
                                    ),
                                )
                            },
                            onDelete = {
                                actions.onDelete(DeleteTarget(comment.id, "", comment.content.take(60)))
                            },
                        )
                    } else if (comment.likeCount > 0) {
                        Text(
                            text = "♥ " + compactCount(comment.likeCount),
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplyToggleText(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote2,
        color = MiuixTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    )
}

@Composable
private fun ReplyItem(
    reply: Comment,
    rootId: String,
    rootUserName: String,
    pageSpecialId: String = "",
    actions: CommentActions,
) {
    val anonymous = tr("comments_anonymous", "匿名用户")
    val replyName = reply.userName.ifBlank { anonymous }
    Column {
        Text(
            text = replyName,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = reply.content,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val meta = buildList {
                val time = commentTimeText(reply)
                if (time.isNotBlank()) add(time)
                if (reply.ipLocation.isNotBlank()) add(reply.ipLocation)
            }.joinToString(" · ")
            Text(
                text = meta,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (actions.canInteract) {
                CommentActionRow(
                    liked = actions.liked(reply),
                    likeCount = actions.likeCount(reply),
                    isOwn = actions.isOwn(reply),
                    canLike = actions.canLike,
                    onLike = { actions.onLike(rootId, reply.id, reply) },
                    onReply = {
                        actions.onReply(
                            ReplyTarget(
                                rootId = rootId,
                                rootUserName = rootUserName,
                                replyId = reply.id,
                                replyUserName = replyName,
                                replyUserId = reply.userId,
                                specialId = reply.specialId.ifBlank { pageSpecialId },
                                replyContent = reply.content,
                            ),
                        )
                    },
                    onDelete = {
                        actions.onDelete(DeleteTarget(rootId, reply.id, reply.content.take(60)))
                    },
                )
            } else if (reply.likeCount > 0) {
                Text(
                    text = "♥ " + compactCount(reply.likeCount),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun CommentActionRow(
    liked: Boolean,
    likeCount: Long,
    isOwn: Boolean,
    canLike: Boolean,
    onLike: () -> Unit,
    onReply: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (canLike) {
            CommentActionChip(
                icon = MiuixIcons.Symbol.LikeSelected.toImageVector(),
                label = if (likeCount > 0) compactCount(likeCount) else tr("comments_like", "赞"),
                active = liked,
                contentDescription = if (liked) tr("comments_unlike", "取消赞") else tr("comments_like", "赞"),
                onClick = onLike,
            )
        } else if (likeCount > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = MiuixIcons.Symbol.LikeSelected.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = compactCount(likeCount),
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        CommentActionChip(
            icon = MiuixIcons.Symbol.Reply.toImageVector(),
            label = tr("comments_reply", "回复"),
            active = false,
            onClick = onReply,
        )
        if (isOwn) {
            CommentActionChip(
                icon = MiuixIcons.Symbol.Delete.toImageVector(),
                label = "",
                active = false,
                contentDescription = tr("delete", "删除"),
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun CommentActionChip(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    contentDescription: String? = null,
) {
    val tint = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription ?: label.ifBlank { null },
            modifier = Modifier.size(15.dp),
            tint = tint,
        )
        if (label.isNotBlank()) {
            Spacer(Modifier.width(3.dp))
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote2,
                color = tint,
            )
        }
    }
}

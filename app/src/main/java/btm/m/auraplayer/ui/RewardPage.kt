// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.*

private const val REWARD_IMAGE = "ting_reward.png"

@Composable
internal fun RewardPage(padding: PaddingValues) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("打开微信扫一扫，从相册选择赞赏码") }
    LazyColumn(pageContentModifier(), contentPadding = padding,
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            AsyncImage(
                model = "file:///android_asset/$REWARD_IMAGE",
                contentDescription = "鱼的微信赞赏码",
                contentScale = ContentScale.Fit,
                modifier = Modifier.padding(horizontal = 20.dp).widthIn(max = 390.dp)
                    .fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(18.dp)),
            )
        }
        item {
            Group("感谢你支持听川") {
                Preference(if (busy) "正在保存…" else "保存赞赏码到相册", status, !busy) {
                    if (busy) return@Preference
                    busy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { saveRewardImage(context) }
                            status = "已保存到相册，可在微信扫一扫中选择图片"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            status = "保存失败，请检查存储空间后重试"
                        } finally { busy = false }
                    }
                }
            }
        }
    }
}

private fun saveRewardImage(context: Context) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "听川赞赏码.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/听川")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    var published = false
    try {
        context.assets.open(REWARD_IMAGE).use { input ->
            checkNotNull(resolver.openOutputStream(uri)).use { output -> input.copyTo(output) }
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
        published = true
    } finally {
        if (!published) runCatching { resolver.delete(uri, null, null) }
    }
}

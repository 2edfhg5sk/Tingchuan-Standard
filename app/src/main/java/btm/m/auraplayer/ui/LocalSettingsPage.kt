package btm.m.auraplayer.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.BannerMotionPlayMode
import btm.m.auraplayer.data.HOME_BACKGROUND_BLUR_DP_RANGE
import btm.m.auraplayer.data.HomeBackgroundStyle
import btm.m.auraplayer.data.HomeBannerTarget
import btm.m.auraplayer.data.LOCAL_BANNER_HEIGHT_DP_RANGE
import btm.m.auraplayer.data.LocalBannerStyle
import btm.m.auraplayer.data.MotionPhotoInfo
import btm.m.auraplayer.data.MotionPhotoSupport
import btm.m.auraplayer.data.defaultLocalBannerHeightDp
import btm.m.auraplayer.tags.LocalAudioTags
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Music1
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt

private enum class LocalProfileTextTarget {
    USERNAME,
    SIGNATURE,
}

private class PickedProfileImage(
    val bytes: ByteArray,
    val extension: String,
    val width: Int,
    val height: Int,
)

private const val MAX_BANNER_RAW_BYTES = 48 * 1024 * 1024

private object LocalProfileImages {
    private fun directory(context: Context): File =
        File(context.filesDir, "local-profile").apply { mkdirs() }

    suspend fun pick(context: Context, uri: Uri, preserveMotion: Boolean): PickedProfileImage =
        withContext(Dispatchers.IO) {
            if (!preserveMotion) {
                val cover = LocalAudioTags.importCover(context, uri)
                val ext = if (cover.mime.contains("png", ignoreCase = true)) "png" else "jpg"
                return@withContext PickedProfileImage(cover.bytes, ext, cover.width, cover.height)
            }
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytes(MAX_BANNER_RAW_BYTES + 1) }
                ?: error("IMAGE_UNREADABLE")
            require(bytes.size <= MAX_BANNER_RAW_BYTES) { "IMAGE_TOO_LARGE" }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var width = bounds.outWidth
            var height = bounds.outHeight
            var mime = bounds.outMimeType
            if (width <= 0 || height <= 0) {
                val header = runCatching {
                    var resolvedW = 0
                    var resolvedH = 0
                    var resolvedMime = ""
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { _, info, _ ->
                        resolvedW = info.size.width
                        resolvedH = info.size.height
                        resolvedMime = info.mimeType
                    }
                    Triple(resolvedW, resolvedH, resolvedMime)
                }.getOrNull()
                if (header != null) {
                    width = header.first
                    height = header.second
                    if (header.third.isNotBlank()) mime = header.third
                }
            }
            require(width > 0 && height > 0 && width <= 20_000 && height <= 20_000) { "INVALID_IMAGE" }
            val ext = MotionPhotoSupport.inferExtensionFromBytes(bytes, mime)
            PickedProfileImage(bytes, ext, width, height)
        }

    suspend fun save(context: Context, prefix: String, image: PickedProfileImage): String = withContext(Dispatchers.IO) {
        val dir = directory(context)
        val ext = image.extension.ifBlank { "jpg" }
        val target = File(dir, "$prefix-${java.util.UUID.randomUUID()}.$ext")
        target.writeBytes(image.bytes)
        clearUnreferenced(context,prefix,target)
        Uri.fromFile(target).toString()
    }

    suspend fun clear(context: Context, prefix: String) = withContext(Dispatchers.IO) {
        clearUnreferenced(context,prefix,null)
    }

    // An independent page may still point to the snapshot it inherited from this page.
    private fun clearUnreferenced(context:Context,prefix:String,keep:File?) {
        val settings=(context.applicationContext as? btm.m.auraplayer.AuraApplication)?.settings?.value ?: return
        val referenced=HomeBannerTarget.entries.mapNotNull { page ->
            settings.bannerConfig(page).imagePath.takeIf { page.imagePrefix!=prefix && it.isNotBlank() }
                ?.let { MotionPhotoSupport.resolveLocalFile(it)?.absolutePath }
        }.toSet()
        directory(context).listFiles()?.forEach { file ->
            if (file!=keep && file.name.startsWith("$prefix-") && file.absolutePath !in referenced) file.delete()
        }
    }
}

@Composable
fun LocalSettingsPage(model: AuraViewModel, padding: PaddingValues, open: (String) -> Unit = {}) {
    val value = model.settings.value
    val listState = rememberLazyListState()
    val screenEditor=rememberStudio()
    SettingsSections(screenEditor,"settings.Local",padding,listState) {
        item(key = "local_disable_cloud") {
            SeamlessCard(
                Modifier.fillMaxWidth(),
                cornerRadius = 26.dp,
                insideMargin = PaddingValues(0.dp),
            ) {
                InlineSettingControl(InlineSettingKey.DISABLE_CLOUD, model)
            }
        }
        item(key="local_fill") {
            SettingsHighlightItem("local_fill") { Group("歌曲信息") {
                SettingRows("LocalSettingsPage.歌曲信息") {
                    field("label_72dc7a54e", "允许一键补全歌曲信息与封面") { rowTitle ->
                        SwitchPreference(rowTitle,
                            if (value.cloudDisabled) "请先启用云端。已保存的撤回记录仍可在本地页使用。"
                            else "启用后在本地页手动开始。授权后向所选平台发送歌曲名和歌手，仅补写空白字段及缺失封面。建议先备份。",
                            model.tagFillEnabled,!model.tagBatchRunning && (!value.cloudDisabled || model.tagFillEnabled),
                            onCheckedChange=model::allowTagFill)
                        if (model.tagFillEnabled && !value.cloudDisabled) TagPlatforms(model)
                    }
                }
            } }
        }
        item(key="local_scan_formats") {
            Group("本地音乐扫描") {
                SettingRows("LocalSettingsPage.local_scan_formats") {
                    field("scan_complex_formats", "扫描复杂音频格式") { rowTitle ->
                        SwitchPreference(rowTitle,
                            if (value.scanComplexFormats)
                                "已开启：额外扫描 AIFF、CAF、DSF、MKA、WMA、WV、APE 等格式，部分文件可能无法解码"
                            else "默认关闭：只扫描 MP3、FLAC、M4A、AAC、OGG、WAV 等音乐平台常用格式",
                            value.scanComplexFormats) { enabled ->
                            model.updateSettings { it.copy(scanComplexFormats = enabled) }
                        }
                    }
                }
            }
        }
        item(key="resume_progress") {
            Group("播放进度") {
                var enabled by remember { mutableStateOf(model.history.resumeEnabled) }
                SettingRows("LocalSettingsPage.播放进度") {
                    field("label_30320c34e", "切歌后记住进度") { rowTitle ->
                        SwitchPreference(rowTitle, "手动切回时继续播放，自动连播从头开始。关闭会清空单曲进度。",enabled) {
                            model.history.resumeEnabled=it
                            enabled=it
                        }
                    }
                }
            }
        }
        item(key = "library_categories") {
            Group("本地页顶部入口") {
                val mask = value.libraryMask
                SettingRows("LocalSettingsPage.本地页顶部入口") {
                    field("label_e566cafe1", "显示全部入口") { rowTitle ->
                        SwitchPreference(rowTitle, "关闭可一次隐藏四项，也可以逐项开启", mask == 15) { show ->
                            model.updateSettings { it.copy(libraryMask = if (show) 15 else 0) }
                        }
                    }
                }
                SettingRows("local.categories") {
                    listOf(tr("albums", "专辑"), tr("artists", "艺术家"), tr("playback_lists", "播放列表"), tr("lyric_bookmarks", "歌词收藏夹")).forEachIndexed { index, label ->
                        field("library_$index",label) { rowTitle ->
                            val bit = 1 shl index
                            SwitchPreference(rowTitle, checked = mask and bit != 0) { show ->
                                model.updateSettings { it.copy(libraryMask = if (show) it.libraryMask or bit else it.libraryMask and bit.inv()) }
                            }
                        }
                    }
                }
            }
        }
        item(key = "local_devices") { DevicePreferences(model, open) }
        item("local_display") {
            Group(tr("local_home_profile", "首页展示")) {
                SettingRows("LocalSettingsPage.local_home_profile") {
                    field("label_d18472d46", "本地与组合首页快捷入口") { rowTitle ->
                        SwitchPreference(rowTitle, checked = value.showLibraryShortcuts) { show ->
                            model.updateSettings { it.copy(showLibraryShortcuts = show) }
                        }
                    }
                }
                HomeProfilePreferences(model)
                if (!value.sharedHomeBanner) HomeBannerSettings(model, HomeBannerTarget.LOCAL)
            }
        }
    }

}

@Composable
internal fun HomeProfilePreferences(model: AuraViewModel) {
    val value = model.settings.value
    var avatarDialogOpen by remember { mutableStateOf(false) }
    var textTarget by remember { mutableStateOf<LocalProfileTextTarget?>(null) }
    var textDraft by remember { mutableStateOf("") }

    SettingRows("profile.local") {
        field("local_avatar",tr("local_avatar", "头像")) { rowTitle ->
            Preference(
                title = rowTitle,
                summary = if (value.localAvatarPath.isNotBlank()) {
                    tr("local_image_selected", "已自定义")
                } else {
                    tr("default", "默认")
                },
            ) {
                avatarDialogOpen = true
            }
        }
        field("local_username",tr("local_username", "用户名")) { rowTitle ->
            Preference(
                title = rowTitle,
                summary = value.localUserName.ifBlank { tr("local_not_set_default", "未设置（使用默认）") },
            ) {
                textDraft = value.localUserName
                textTarget = LocalProfileTextTarget.USERNAME
            }
        }
        field("local_home_signature",tr("local_home_signature", "首页签名")) { rowTitle ->
            Preference(
                title = rowTitle,
                summary = value.localHomeSignature.ifBlank { tr("local_not_set", "未设置") },
            ) {
                textDraft = value.localHomeSignature
                textTarget = LocalProfileTextTarget.SIGNATURE
            }
        }
    }

    ProfileImagePickerDialog(
        show = avatarDialogOpen,
        title = tr("local_avatar", "头像"),
        savedPath = value.localAvatarPath,
        prefix = "avatar",
        defaultRatio = 1f,
        onDismiss = { avatarDialogOpen = false },
        onSaved = { nextPath -> model.updateSettings { it.copy(localAvatarPath = nextPath) } },
    )

    val editingText = textTarget
    val label = when (editingText) {
        LocalProfileTextTarget.USERNAME -> tr("local_username", "用户名")
        LocalProfileTextTarget.SIGNATURE -> tr("local_home_signature", "首页签名")
        null -> ""
    }
    AuraInputSheet(
        show = editingText != null,
        title = label,
        onDismissRequest = { textTarget = null },
        onConfirm = {
            val trimmed = textDraft.trim()
            when (editingText) {
                LocalProfileTextTarget.USERNAME -> model.updateSettings { it.copy(localUserName = trimmed) }
                LocalProfileTextTarget.SIGNATURE -> model.updateSettings { it.copy(localHomeSignature = trimmed) }
                null -> Unit
            }
            textTarget = null
        },
        confirmLabel = tr("save", "保存"),
    ) {
        MochiFormField(
            value = textDraft,
            onValueChange = { textDraft = it },
            singleLine = editingText == LocalProfileTextTarget.USERNAME,
            label = label,
            useLabelAsPlaceholder = true,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (editingText == LocalProfileTextTarget.SIGNATURE) Modifier.heightIn(min = 100.dp, max = 180.dp) else Modifier),
        )
    }
}

/** 首页横幅样式、图片、高度及液态玻璃材质参数设置项，本地与云端页面共用。 */
@Composable
internal fun HomeBannerSettings(model: AuraViewModel, pageTarget: HomeBannerTarget) {
    val settings = model.settings.value
    val target = pageTarget
    val bannerConfig = settings.bannerConfig(target)
    val followOptions = listOf(null) + HomeBannerTarget.entries.filter { it != target }
    val selectedSource = bannerConfig.followTarget?.takeIf { settings.canFollowBanner(target, it) }
    if(!settings.sharedHomeBanner || selectedSource!=null) GlassDropdownPreference(
        title = tr("local_banner_follow", "跟随首页横幅"),
        items = followOptions.map { source ->
            when (source) {
                null -> tr("local_banner_follow_none", "不跟随")
                HomeBannerTarget.LOCAL -> tr("home_content_local", "本地")
                HomeBannerTarget.NETEASE -> tr("netease", "网易云音乐")
                HomeBannerTarget.QQ -> tr("qq_music", "QQ音乐")
                HomeBannerTarget.KUGOU -> "酷狗概念版"
                HomeBannerTarget.KUGOU_MUSIC -> "酷狗音乐"
                HomeBannerTarget.BODIAN -> "波点音乐"
                HomeBannerTarget.KUWO -> "酷我音乐"
                HomeBannerTarget.MIXED -> "自由组合"
                HomeBannerTarget.WORKSHOP -> "工坊音源"
                HomeBannerTarget.SODA -> "汽水音乐"
            }
        },
        selectedIndex = followOptions.indexOf(selectedSource),
        disabledIndices = followOptions.indices.filterNot { settings.canFollowBanner(target, followOptions[it]) }.toSet(),
        backdrop = LocalToolbarBackdrop.current,
    ) { index ->
        val source = followOptions[index]
        model.updateSettings { current ->
            if (current.canFollowBanner(target, source)) {
                current.withBannerConfig(target) { it.copy(followTarget = source) }
            } else current
        }
    }
    if (selectedSource != null) {
        Preference(if(settings.sharedHomeBanner) "复制为共用横幅" else "复制当前横幅并独立设置",
            "保留图片、样式和动态播放模式，解除跟随。") {
            model.updateSettings { current ->
                current.withBannerConfig(target) { current.effectiveBannerConfig(target).copy(followTarget=null) }
            }
        }
        return
    }

    val activeStyle = bannerConfig.style
    val styleConfig = bannerConfig.styleConfig(activeStyle)
    var bannerDialogOpen by remember { mutableStateOf(false) }
    var glassExpanded by rememberSaveable(target) { mutableStateOf(false) }
    val motionInfo by key(bannerConfig.imagePath) {
        produceState(MotionPhotoInfo()) { value = MotionPhotoSupport.inspectAsync(bannerConfig.imagePath) }
    }

    val bannerStyles = LocalBannerStyle.entries
    val bannerLabels = listOf(
        tr("local_banner_none", "不显示"),
        tr("local_banner_rounded_card", "圆角卡片"),
        tr("local_banner_immersive", "沉浸式"),
        tr("local_banner_immersive_glass", "沉浸玻璃"),
        tr("local_banner_glass", "毛玻璃海报"),
        tr("local_banner_aurora", "流光氛围"),
    )
    val motionModes = BannerMotionPlayMode.entries
    val motionModeLabels = listOf(
        tr("banner_motion_off", "关闭动态"),
        tr("banner_motion_once", "仅播一次"),
        tr("banner_motion_reverse", "倒放"),
        tr("banner_motion_loop", "循环"),
    )
    val backgroundStyles = HomeBackgroundStyle.entries
    val backgroundStyleLabels = listOf(
        tr("home_background_default", "默认"),
        tr("home_background_color", "颜色"),
        tr("home_background_color_blur", "颜色模糊"),
    )

    GlassDropdownPreference(
        title = tr("local_banner_style", "横幅样式"),
        items = bannerLabels,
        selectedIndex = bannerStyles.indexOf(activeStyle),
        backdrop = LocalToolbarBackdrop.current,
    ) { index ->
        model.updateSettings { current ->
            current.withBannerConfig(target) { it.copy(style = bannerStyles[index]) }
        }
    }
    BlurAnimatedVisibility(
        visible = activeStyle != LocalBannerStyle.NONE,
        label = "${target.name}-banner-image-setting",
    ) {
        Column {
            Preference(
                title = tr("local_banner_image", "横幅图片"),
                summary = when {
                    bannerConfig.imagePath.isNotBlank() && motionInfo.isDynamic ->
                        "${tr("local_image_selected", "已自定义")} · ${tr("local_banner_motion_badge", "动态照片")}"
                    bannerConfig.imagePath.isNotBlank() -> tr("local_image_selected", "已自定义")
                    else -> "未选择 · 支持静态图片、动态照片、GIF 和动态 WebP"
                },
            ) {
                bannerDialogOpen = true
            }
            BlurAnimatedVisibility(
                visible = motionInfo.isDynamic,
                label = "${target.name}-banner-motion-mode",
            ) {
                GlassDropdownPreference(
                    title = tr("banner_motion_play_mode", "动态播放模式"),
                    items = motionModeLabels,
                    selectedIndex = motionModes.indexOf(bannerConfig.motionPlayMode).coerceAtLeast(0),
                    backdrop = LocalToolbarBackdrop.current,
                ) { index ->
                    model.updateSettings { current ->
                        current.withBannerConfig(target) { it.copy(motionPlayMode = motionModes[index]) }
                    }
                }
            }
            EditableSliderPreference(
                title = tr("local_banner_height", "横幅高度"),
                value = styleConfig.heightDp.toFloat(),
                valueText = "${styleConfig.heightDp} dp",
                valueRange = LOCAL_BANNER_HEIGHT_DP_RANGE.first.toFloat()..LOCAL_BANNER_HEIGHT_DP_RANGE.last.toFloat(),
                steps = LOCAL_BANNER_HEIGHT_DP_RANGE.last - LOCAL_BANNER_HEIGHT_DP_RANGE.first - 1,
                defaultValue = defaultLocalBannerHeightDp(activeStyle).toFloat(),
                onValueChange = { v ->
                    model.updateSettings { current ->
                        current.withBannerConfig(target) { cfg ->
                            cfg.withStyleConfig(activeStyle) { it.copy(heightDp = v.roundToInt()) }
                        }
                    }
                },
                onValueChangeFinished = {},
            )
        }
    }
    BlurAnimatedVisibility(
        visible = activeStyle == LocalBannerStyle.IMMERSIVE ||
            activeStyle == LocalBannerStyle.IMMERSIVE_GLASS,
        label = "${target.name}-immersive-bg-style",
    ) {
        Column {
            GlassDropdownPreference(
                title = tr("home_background_style", "首页背景样式"),
                items = backgroundStyleLabels,
                selectedIndex = backgroundStyles.indexOf(styleConfig.backgroundStyle).coerceAtLeast(0),
                backdrop = LocalToolbarBackdrop.current,
            ) { index ->
                model.updateSettings { current ->
                    current.withBannerConfig(target) { cfg ->
                        cfg.withStyleConfig(activeStyle) { it.copy(backgroundStyle = backgroundStyles[index]) }
                    }
                }
            }
            BlurAnimatedVisibility(
                visible = styleConfig.backgroundStyle == HomeBackgroundStyle.COLOR_BLUR,
                label = "${target.name}-immersive-bg-blur",
            ) {
                EditableSliderPreference(
                    title = tr("nav_material_blur", "模糊度"),
                    value = styleConfig.backgroundBlurDp.toFloat(),
                    valueText = "${styleConfig.backgroundBlurDp} dp",
                    valueRange = HOME_BACKGROUND_BLUR_DP_RANGE.first.toFloat()..HOME_BACKGROUND_BLUR_DP_RANGE.last.toFloat(),
                    steps = HOME_BACKGROUND_BLUR_DP_RANGE.last - HOME_BACKGROUND_BLUR_DP_RANGE.first - 1,
                    defaultValue = 36f,
                    onValueChange = { v ->
                        model.updateSettings { current ->
                            current.withBannerConfig(target) { cfg ->
                                cfg.withStyleConfig(activeStyle) { it.copy(backgroundBlurDp = v.roundToInt()) }
                            }
                        }
                    },
                    onValueChangeFinished = {},
                )
            }
        }
    }
    BlurAnimatedVisibility(
        visible = activeStyle == LocalBannerStyle.GLASS_POSTER ||
            activeStyle == LocalBannerStyle.IMMERSIVE_GLASS,
        label = "${target.name}-banner-glass-entry",
    ) {
        Column {
            Preference(
                title = tr("local_banner_glass_material", "玻璃材质参数调整"),
                summary = if (glassExpanded) {
                    tr("local_banner_glass_collapse", "点击收起参数")
                } else {
                    tr("local_banner_glass_expand", "调整折射强度、模糊度、不透明度与色散")
                },
            ) {
                glassExpanded = !glassExpanded
            }
            BlurAnimatedVisibility(
                visible = glassExpanded,
                label = "${target.name}-banner-glass-params",
            ) {
                Column {
                    BannerGlassPercentSlider(
                        title = tr("nav_material_refraction", "折射强度"),
                        value = styleConfig.glassRefraction,
                        max = 200,
                    ) { v ->
                        model.updateSettings { current ->
                            current.withBannerConfig(target) { cfg ->
                                cfg.withStyleConfig(activeStyle) { it.copy(glassRefraction = v) }
                            }
                        }
                    }
                    BannerGlassPercentSlider(
                        title = tr("nav_material_blur", "模糊度"),
                        value = styleConfig.glassBlur,
                        max = 300,
                    ) { v ->
                        model.updateSettings { current ->
                            current.withBannerConfig(target) { cfg ->
                                cfg.withStyleConfig(activeStyle) { it.copy(glassBlur = v) }
                            }
                        }
                    }
                    BannerGlassPercentSlider(
                        title = tr("nav_material_opacity", "背景不透明度"),
                        value = styleConfig.glassOpacity,
                        max = 250,
                    ) { v ->
                        model.updateSettings { current ->
                            current.withBannerConfig(target) { cfg ->
                                cfg.withStyleConfig(activeStyle) { it.copy(glassOpacity = v) }
                            }
                        }
                    }
                    BannerGlassPercentSlider(
                        title = tr("nav_material_highlight", "高光强度"),
                        value = styleConfig.glassHighlight,
                        max = 200,
                    ) { v ->
                        model.updateSettings { current ->
                            current.withBannerConfig(target) { cfg ->
                                cfg.withStyleConfig(activeStyle) { it.copy(glassHighlight = v) }
                            }
                        }
                    }
                    EditableSliderPreference(
                        title = tr("local_banner_glass_corner", "圆角大小"),
                        value = styleConfig.glassCorner.toFloat(),
                        valueText = styleConfig.glassCorner.toString(),
                        valueRange = -64f..96f,
                        steps = 159,
                        defaultValue = 0f,
                        centerValue = 0f,
                        onValueChange = { v ->
                            model.updateSettings { current ->
                                current.withBannerConfig(target) { cfg ->
                                    cfg.withStyleConfig(activeStyle) { it.copy(glassCorner = v.roundToInt()) }
                                }
                            }
                        },
                        onValueChangeFinished = {},
                    )
                    SwitchPreference(
                        title = tr("nav_material_dispersion", "色散"),
                        checked = styleConfig.glassDispersion,
                    ) { checked ->
                        model.updateSettings { current ->
                            current.withBannerConfig(target) { cfg ->
                                cfg.withStyleConfig(activeStyle) { it.copy(glassDispersion = checked) }
                            }
                        }
                    }
                }
            }
        }
    }

    ProfileImagePickerDialog(
        show = bannerDialogOpen,
        title = tr("local_banner_image", "横幅图片"),
        savedPath = bannerConfig.imagePath,
        prefix = target.imagePrefix,
        defaultRatio = 16f / 9f,
        preserveMotion = true,
        onDismiss = { bannerDialogOpen = false },
        onSaved = { nextPath ->
            model.updateSettings { current ->
                current.withBannerConfig(target) { it.copy(imagePath = nextPath) }
            }
        },
    )
}

@Composable
private fun ProfileImagePickerDialog(
    show: Boolean,
    title: String,
    savedPath: String,
    prefix: String,
    defaultRatio: Float,
    preserveMotion: Boolean = false,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draftImage by remember(show, savedPath) { mutableStateOf<PickedProfileImage?>(null) }
    var draftCleared by remember(show, savedPath) { mutableStateOf(false) }
    var selectingImage by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf<String?>(null) }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        selectingImage = true
        scope.launch {
            try {
                draftImage = LocalProfileImages.pick(context, uri, preserveMotion = preserveMotion)
                draftCleared = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                imageError = if(preserveMotion) "无法读取横幅，请选择不超过 48 MB 的原始图片。" else tr("tag_image_failed", "无法读取图片，请选择不超过 32 MB 的有效图片")
            } finally {
                selectingImage = false
            }
        }
    }

    AuraInputSheet(
        show = show,
        title = title,
        dismissEnabled = !selectingImage,
        onDismissRequest = onDismiss,
        confirmEnabled = !selectingImage,
        confirmLabel = tr("save", "保存"),
        onConfirm = {
            val picked = draftImage
            val cleared = draftCleared
            if (picked == null && !cleared) {
                onDismiss()
                return@AuraInputSheet
            }
            selectingImage = true
            scope.launch {
                try {
                    val nextPath = if (picked != null) {
                        LocalProfileImages.save(context, prefix, picked)
                    } else {
                        LocalProfileImages.clear(context, prefix)
                        ""
                    }
                    onSaved(nextPath)
                    onDismiss()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    imageError = if(preserveMotion) "无法读取横幅，请选择不超过 48 MB 的原始图片。" else tr("tag_image_failed", "无法读取图片，请选择不超过 32 MB 的有效图片")
                } finally {
                    selectingImage = false
                }
            }
        },
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            LocalProfileImagePreview(
                picked = draftImage,
                savedPath = if (draftCleared) "" else savedPath,
                defaultRatio = defaultRatio,
                modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth(),
            )
        }
        AuraSheetListCard {
            MochiSheetListRow(
                title = tr("select_file", "选择文件"),
                chevron = true,
                enabled = !selectingImage,
                onClick = { pickImage.launch(arrayOf("image/*")) },
            )
            MochiSheetListRow(
                title = tr("restore", "恢复"),
                enabled = !selectingImage && !draftCleared,
                onClick = {
                    draftImage = null
                    draftCleared = true
                },
            )
        }
    }

    WindowDialog(
        show = imageError != null,
        title = tr("notice", "提示"),
        summary = imageError,
        onDismissRequest = { imageError = null },
    ) {
        GlassDialogButton({ imageError = null }, Modifier.fillMaxWidth()) { Text(tr("ok", "确定")) }
    }
}

@Composable
private fun BannerGlassPercentSlider(
    title: String,
    value: Int,
    max: Int,
    onChange: (Int) -> Unit,
) {
    EditableSliderPreference(
        title = title,
        value = value.toFloat(),
        valueText = tr("nav_material_percent", "%d%%").format(value),
        valueRange = 0f..max.toFloat(),
        steps = max - 1,
        defaultValue = 100f,
        onValueChange = { onChange(it.roundToInt()) },
        onValueChangeFinished = {},
    )
}

@Composable
private fun LocalProfileImagePreview(
    picked: PickedProfileImage?,
    savedPath: String,
    defaultRatio: Float,
    modifier: Modifier,
) {
    val context = LocalContext.current
    var savedRatio by remember(savedPath, defaultRatio) { mutableFloatStateOf(defaultRatio) }
    val ratio = remember(picked) {
        if (picked != null && picked.width > 0 && picked.height > 0) {
            (picked.width.toFloat() / picked.height.toFloat()).coerceIn(0.6f, 2.4f)
        } else {
            null
        }
    }
    Box(
        modifier = modifier
            .aspectRatio((ratio ?: savedRatio).coerceIn(0.6f, 2.4f))
            .clip(RoundedCornerShape(26.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (picked != null || savedPath.isNotBlank()) {
            val previewRequest = remember(picked, savedPath, context) {
                ImageRequest.Builder(context)
                    .data(picked?.bytes ?: savedPath)
                    .size(512)
                    .build()
            }
            AsyncImage(
                model = previewRequest,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = {
                    if (picked == null) {
                        val image = it.result.image
                        if (image.width > 0 && image.height > 0) {
                            savedRatio = (image.width.toFloat() / image.height).coerceIn(0.6f, 2.4f)
                        }
                    }
                },
            )
        } else {
            Image(
                imageVector = MiuixIcons.Symbol.Music1.toImageVector(),
                contentDescription = null,
                modifier = Modifier.size(36.dp),
                colorFilter = ColorFilter.tint(MiuixTheme.colorScheme.primary),
            )
        }
    }
}

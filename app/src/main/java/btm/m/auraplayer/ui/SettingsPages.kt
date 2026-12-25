package btm.m.auraplayer.ui

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.BottomNavigationTab
import btm.m.auraplayer.data.CloudAccount
import btm.m.auraplayer.data.HomeBannerTarget
import btm.m.auraplayer.data.LibraryFilter
import btm.m.auraplayer.data.NAVIGATION_OFFSET_DP_RANGE
import btm.m.auraplayer.data.SettingsIconFamily
import btm.m.auraplayer.data.SettingsIconStyle
import btm.m.auraplayer.data.WorkshopCategory
import btm.m.auraplayer.data.homeContentSources
import btm.m.auraplayer.data.stripParentheticalSuffix
import btm.m.auraplayer.ui.navigation.NavigationMaterialSettings
import btm.m.auraplayer.ui.navigation.NavigationStyle
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Audio
import top.yukonga.miuix.kmp.icon.symbol.Camera1
import top.yukonga.miuix.kmp.icon.symbol.CloudFill
import top.yukonga.miuix.kmp.icon.symbol.Financial
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.MyDevice
import top.yukonga.miuix.kmp.icon.symbol.PptNotes
import top.yukonga.miuix.kmp.icon.symbol.RearScreen
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SharedMembers
import top.yukonga.miuix.kmp.icon.symbol.Sidebar
import top.yukonga.miuix.kmp.icon.symbol.SoundWave
import top.yukonga.miuix.kmp.icon.symbol.Theme
import top.yukonga.miuix.kmp.icon.symbol.Update
import top.yukonga.miuix.kmp.icon.symbol.WeatherForecastPlay
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.icons.MochiIonicon
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.theme.MochiTheme
import kotlin.math.roundToInt

@Composable
fun SettingsPage(
    model: AuraViewModel,
    padding: PaddingValues,
    open: (String) -> Unit,
    searchQuery: String = "",
    searchExpanded: Boolean = false,
    onDismissSearch: () -> Unit = {},
) {
    val value = model.settings.value
    val widgetState by model.app.desktopWidget.state.collectAsState()
    val llmState by model.app.llmTranslation.state.collectAsState()
    val cutoutRingState by model.app.cutoutRing.state.collectAsState()
    val rearScreenSupported = remember { btm.m.auraplayer.rear.RearScreenDevice.isSupported() }
    val studio=rememberStudio()
    val filtering = searchQuery.isNotBlank()
    val searchActive = filtering || searchExpanded
    val listState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val highlightController = LocalSettingsHighlight.current
    var surfacesExpanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(searchQuery) { listState.scrollToItem(0) }
    if (!filtering) {
        HandleSettingsHighlightScroll(listState) { targetId ->
            when (targetId) {
                "appearance_settings" -> {
                    val available=listOf("cloud_settings" to "sources","local_settings" to "sources","downloads" to "sources","aura_workshop" to "sources","discovery_settings" to "appearance","appearance_settings" to "appearance","search_settings" to "appearance","home_sidebar_settings" to "appearance","artist_album_settings" to "appearance","now_playing_settings" to "audio","lyrics_settings" to "audio","audio_settings" to "audio","audio_effects" to "audio","mv_playback" to "audio","system_island" to "surface","surfaces" to "surface","other_settings" to "help","ting_feedback" to "help","ting_reward" to "help","software_update" to "help","about" to "help")
                        .filter { (it.first!="cloud_settings" || !value.cloudDisabled) && (studio.editing || !studio.hidden("entry",it.first)) }
                        .map { studio.group(it.first,it.second) }.toSet()
                    studio.ordered("settings",studio.groups().keys.toList())
                        .filter{studio.editing || (it in available && !studio.hidden("settings",it))}
                        .indexOf(studio.group(targetId,"appearance")).takeIf{it>=0}
                }
                else -> null
            }
        }
    }

    val matchedByCategory = if (filtering) {
        val entries = buildSettingsSearchEntries(
            settings = value,
            widgetState = widgetState,
            llmState = llmState,
            cutoutRingState = cutoutRingState,
            rearScreenSupported = rearScreenSupported,
        )
        val searchable = entries.map { row ->
            val route = (row.target as? SettingsSearchTarget.Route)?.route
            // A page alias is also a search term for its children, not their display name.
            val alias = studio.values["name:entry:"+row.id]
            val parent = route?.let { studio.values["name:entry:$it"] }
            val field = studio.values.entries.singleOrNull { (k,_) ->
                k.startsWith("name:fields.") && k.endsWith(":"+row.id)
            }?.value
            row.copy(title=field ?: alias ?: row.title, keywords=row.keywords+listOfNotNull(parent,row.title))
        }
        val matched = filterSettingsSearchEntries(searchable, searchQuery)
        SettingsSearchCategory.entries.mapNotNull { category ->
            val items = matched.filter { it.category == category }
            if (items.isEmpty()) null else category to items
        }
    } else {
        emptyList()
    }

    StudioColumn(
        pageContentModifier().let { if (searchActive) it.imePadding() else it },
        state = listState,
        contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (filtering) {
            if (matchedByCategory.isEmpty()) {
                item(key = "settings_search_empty") {
                    SeamlessCard(
                        Modifier.fillMaxWidth(),
                        cornerRadius = 26.dp,
                        insideMargin = PaddingValues(horizontal = 24.dp, vertical = 32.dp),
                    ) {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = MiuixIcons.Symbol.Search.toImageVector(),
                                contentDescription = null,
                                modifier = Modifier.size(36.dp),
                                tint = MiuixTheme.colorScheme.primary,
                            )
                            Text(
                                text = tr("settings_search_empty_title", "未找到相关设置"),
                                style = MiuixTheme.textStyles.title3,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = tr("settings_search_empty_summary", "试试更换关键词，例如“主题”“歌词”“音频”"),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                matchedByCategory.forEach { (category, entries) ->
                    item(key = "settings_search_group_${category.name}") {
                        Group(settingsSearchCategoryTitle(category)) {
                            entries.forEach { entry ->
                                Preference(
                                    title = entry.title,
                                    summary = formatSettingsSearchSummary(entry),
                                ) {
                                    keyboard?.hide()
                                    when (val target = entry.target) {
                                        is SettingsSearchTarget.Inline -> {
                                            highlightController?.request(entry.id)
                                            onDismissSearch()
                                        }
                                        is SettingsSearchTarget.Route -> {
                                            highlightController?.request(entry.id)
                                            open(SectionRoutes.searchRoute(studio,target.route,entry.id))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return@StudioColumn
        }
        val iconStyle = value.settingsIconStyle
        val useMochiIcons = value.settingsIconFamily == SettingsIconFamily.IOS
        val dynamicColor = value.dynamicColorEnabled
        fun iconSlot(icon: ImageVector?, color: Color, mochiIcon: String? = null): (@Composable () -> Unit)? =
            if (iconStyle == SettingsIconStyle.NONE) {
                null
            } else {
                {
                    SettingsEntryIcon(
                        icon = icon,
                        mochiIcon = mochiIcon.takeIf { useMochiIcons || icon == null },
                        tint = color,
                        style = iconStyle,
                        dynamicColorEnabled = dynamicColor,
                    )
                }
            }
        val hyperBlue = Color(0xFF3480FC)
        val hyperGreen = Color(0xFF1CCC38)
        val hyperPurple = Color(0xFF7464FC)
        val hyperRed = Color(0xFFFC3430)
        val hyperYellow = Color(0xFFFCB810)
        val hyperGray = Color(0xFF8C9CAC)
        val originalNames=mutableMapOf<String,String>()
        val rows=linkedMapOf<String,Triple<String,String,@Composable (String)->Unit>>()
        fun row(id:String,group:String,title:String,render:@Composable (String)->Unit){
            if(id=="cloud_settings" && value.cloudDisabled)return
            originalNames[id]=title
            rows[id]=Triple(studio.group(id,group),studio.name("entry",id,title),render)
        }
        row("cloud_settings","sources",tr("cloud", "云端")){label->
                BlurAnimatedVisibility(visible = !value.cloudDisabled, label = "cloud-settings-entry") {
                    Preference(
                        title = label,
                        startAction = iconSlot(MiuixIcons.Symbol.CloudFill.toImageVector(), hyperBlue, "cloud"),
                    ) { open("cloud_settings") }
                }
        }
        row("local_settings","sources",tr("local", "本地")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.MyDevice.toImageVector(), hyperGreen, "phone-portrait"),
                ) { open("local_settings") }
        }
        row("downloads","sources",tr("choravia_downloads", "下载管理")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(null, hyperBlue, "arrow-down-circle"),
                ) { open("downloads") }
        }
        row("aura_workshop","sources",tr("aura_workshop", "Aura 工坊")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(null, hyperPurple, "extension-puzzle"),
                ) { open("aura_workshop") }
        }
        row("discovery_settings","appearance","首页与推荐"){label->
                Preference(label,
                    startAction = iconSlot(null, hyperBlue, "play-circle")) { open("discovery_settings") }
        }
        row("appearance_settings","appearance",tr("appearance", "外观")){label->
                SettingsHighlightItem("appearance_settings") {
                    Preference(
                        title = label,
                        startAction = iconSlot(MiuixIcons.Symbol.Theme.toImageVector(), hyperPurple, "color-palette"),
                    ) { open("appearance_settings") }
                }
        }
        row("search_settings","appearance",tr("category_search_title", "搜索")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.Search.toImageVector(), hyperYellow, "search-circle"),
                ) { open("search_settings") }
        }
        row("home_sidebar_settings","appearance",tr("home_sidebar", "首页侧边栏")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.Sidebar.toImageVector(), hyperPurple, "journal"),
                ) { open("home_sidebar_settings") }
        }
        row("artist_album_settings","appearance",tr("artist_and_album", "艺术家与专辑")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.SharedMembers.toImageVector(), hyperRed, "people-circle"),
                ) { open("artist_album_settings") }
        }
        row("now_playing_settings","audio",tr("now_playing_page", "正在播放界面")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.WeatherForecastPlay.toImageVector(), hyperPurple, "play-circle"),
                ) { open("now_playing_settings") }
        }
        row("lyrics_settings","audio",tr("lyrics", "歌词")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.PptNotes.toImageVector(), hyperBlue, "text"),
                ) { open("lyrics_settings") }
        }
        row("audio_settings","audio",tr("audio_settings", "音频")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.Audio.toImageVector(), hyperRed, "musical-notes"),
                ) { open("audio_settings") }
        }
        row("audio_effects","audio",tr("audio_effects", "音效")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.SoundWave.toImageVector(), hyperGreen, "volume-medium"),
                ) { open("audio_effects") }
        }
        row("mv_playback","audio",tr("mv_playback", "MV 播放")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.SoundWave.toImageVector(), hyperPurple, "videocam"),
                ) { open("mv_playback") }
        }
        row("system_island","surface",tr("system_island_title", "系统灵动岛")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.Info.toImageVector(), hyperBlue, "information-circle"),
                ) { open("system_island") }
        }
        row("surfaces","surface","小部件与屏幕效果"){label->
                Preference(if (surfacesExpanded) "收起设备显示选项" else label,
                    startAction=iconSlot(MiuixIcons.Symbol.Widget.toImageVector(),hyperBlue,"copy")) {
                    surfacesExpanded=!surfacesExpanded
                }
                BlurAnimatedVisibility(visible=surfacesExpanded,label="display-group") {
                    Column {
                        SettingRows("SettingsPage.Column") {
                            field("lock_player","锁屏播放器") { rowTitle ->
                                Preference(title=rowTitle,startAction=iconSlot(MiuixIcons.Symbol.SoundWave.toImageVector(),hyperPurple,"musical-notes")) { open("lock_player") }
                            }
                            field("lyric_capsule","灵动歌词胶囊") { rowTitle ->
                                Preference(title=rowTitle,startAction=iconSlot(MiuixIcons.Symbol.Audio.toImageVector(),hyperBlue,"musical-notes")) { open("lyric_capsule") }
                            }
                            field("desktop_widgets", tr("desktop_widgets", "桌面小部件")) { rowTitle ->
                                Preference(
                                    title = rowTitle,
                                    startAction = iconSlot(MiuixIcons.Symbol.Widget.toImageVector(), hyperBlue, "copy"),
                                ) { open("desktop_widget_settings") }
                            }
                            field("cutout_ring", tr("cutout_ring", "挖孔光环")) { rowTitle ->
                                Preference(
                                    title = rowTitle,
                                    startAction = iconSlot(MiuixIcons.Symbol.Camera1.toImageVector(), hyperYellow, "disc"),
                                ) { open("cutout_ring") }
                            }
                            if (rearScreenSupported) field("rear_screen",tr("rear_screen","背屏")) { rowTitle ->
                                    Preference(
                                        title = rowTitle,
                                        startAction = iconSlot(MiuixIcons.Symbol.RearScreen.toImageVector(), hyperGreen),
                                    ) { open("rear_screen") }
                            }
                        }
                    }
                }
            
        }
        row("other_settings","help",tr("other", "其他")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(null, hyperGray, "ellipsis-horizontal-circle"),
                ) { open("other_settings") }
        }
        row("ting_feedback","help","反馈与开发者会话"){label->
                Preference(label,startAction=iconSlot(MiuixIcons.Symbol.PptNotes.toImageVector(),hyperGreen,"text")){ open("ting_feedback") }
        }
        row("ting_reward","help","赞赏"){ label ->
            Preference(label, startAction = iconSlot(MiuixIcons.Symbol.Financial.toImageVector(), hyperYellow, "heart")) { open("ting_reward") }
        }
        row("software_update","help",tr("software_update", "软件更新")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.Update.toImageVector(), hyperBlue, "arrow-up-circle"),
                ) { open("software_update") }
        }
        row("about","help",tr("about", "关于")){label->
                Preference(
                    title = label,
                    startAction = iconSlot(MiuixIcons.Symbol.Info.toImageVector(), hyperGray, "information-circle"),
                ) { open("about") }
        }
        val sections=studio.groups()
        val order=studio.ordered("settings",sections.keys.toList())
        order.forEach{group->
            val members=rows.keys.filter{rows.getValue(it).first==group && (studio.editing || !studio.hidden("entry",it))}
            if((members.isNotEmpty() || studio.editing) && (studio.editing || !studio.hidden("settings",group)))item("settings:"+group){
                val heading=studio.name("settings",group,sections.getValue(group))
                StudioFrame(studio,StudioTarget("settings",group,heading,order,rename=true,original=sections[group])){
                    StudioSettingsGroup(studio,group,heading){
                        if(studio.editing && members.isEmpty()){
                            Preference("暂无项目","长按其他设置项，松开后选择「移至其他分组」",false){}
                        }
                        val ids=studio.ordered("group."+group,members)
                        ids.forEach{id-> androidx.compose.runtime.key(id){
                            val data=rows.getValue(id)
                            StudioFrame(studio,StudioTarget("group."+group,id,data.second,ids,regroup=true,rename=true,original=originalNames[id])){
                                data.third(data.second)
                            }
                        }}
                    }
                }
            }
        }
        item("layout_studio"){Group("个性化"){StudioSetting(studio,iconSlot(MiuixIcons.Symbol.Theme.toImageVector(),hyperPurple,"color-palette"))}}

    }
}

@Composable
private fun SettingsEntryIcon(
    icon: ImageVector?,
    mochiIcon: String?,
    tint: Color,
    style: SettingsIconStyle,
    dynamicColorEnabled: Boolean,
) {
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val accent = if (dynamicColorEnabled) scheme.primary else tint
    val glyphOnFilled = if (dynamicColorEnabled && accent.luminance() > 0.62f) scheme.onPrimary else Color.White

    @Composable
    fun Glyph(size: Dp, color: Color) {
        if (mochiIcon != null) {
            MochiIonicon(mochiIcon, style = MochiIconStyle.Filled, tint = color, size = size)
        } else if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(size), tint = color)
        }
    }

    @Composable
    fun FilledBadge(shape: Shape) {
        Box(
            modifier = Modifier
                .padding(end = 4.dp)
                .size(29.dp)
                .clip(shape)
                .background(accent),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(18.dp, glyphOnFilled)
        }
    }

    when (style) {
        SettingsIconStyle.NONE -> Unit
        SettingsIconStyle.ELEMENT -> {
            Box(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(28.dp),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(22.dp, accent)
            }
        }
        SettingsIconStyle.ROUNDED -> FilledBadge(RoundedCornerShape(9.dp))
        SettingsIconStyle.CIRCLE -> FilledBadge(CircleShape)
        SettingsIconStyle.HOLLOW -> {
            val badgeShape = RoundedCornerShape(9.dp)
            Box(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(29.dp)
                    .clip(badgeShape)
                    .background(accent.copy(alpha = if (dark) 0.16f else 0.10f))
                    .border(width = 1.dp, color = accent.copy(alpha = 0.55f), shape = badgeShape),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(18.dp, accent)
            }
        }
    }
}

@Composable
internal fun InlineSettingControl(key: InlineSettingKey, model: AuraViewModel, customTitle: String? = null) {
    val value = model.settings.value
    val highlightId = when (key) {
        InlineSettingKey.SETTINGS_ICON_FAMILY -> "settings_icon_family"
        InlineSettingKey.SETTINGS_ICON_STYLE -> "settings_icon_style"
        InlineSettingKey.NAVIGATION_STYLE -> "navigation_style"
        InlineSettingKey.NAV_VERTICAL_OFFSET -> "nav_vertical_offset"
        InlineSettingKey.NAVIGATION_LABELS -> "navigation_labels"
        InlineSettingKey.PREDICTIVE_BACK -> "predictive_back"
        InlineSettingKey.BACK_MAXIMUM -> "back_maximum"
        InlineSettingKey.ADAPT_IRREGULAR_COVERS -> "adapt_irregular_covers"
        InlineSettingKey.BOTTOM_NAVIGATION_CONTENT -> "bottom_navigation_content"
        InlineSettingKey.DISABLE_CLOUD -> "disable_cloud"
        InlineSettingKey.SELECT_LANGUAGE -> "select_language"
    }
    SettingsHighlightItem(highlightId) {
        when (key) {
            InlineSettingKey.SETTINGS_ICON_FAMILY -> {
                GlassDropdownPreference(
                    customTitle ?: tr("settings_icon_family", "设置首页图标风格"),
                    listOf(tr("settings_icon_family_hyper_os", "HyperOS"), tr("settings_icon_family_ios", "iOS")),
                    value.settingsIconFamily.ordinal,
                    backdrop = LocalToolbarBackdrop.current,
                ) { index -> model.updateSettings { it.copy(settingsIconFamily = SettingsIconFamily.entries[index]) } }
            }
            InlineSettingKey.SETTINGS_ICON_STYLE -> {
                GlassDropdownPreference(
                    customTitle ?: tr("settings_icon_style", "设置首页图标样式"),
                    listOf(
                        tr("settings_icon_style_none", "不显示"),
                        tr("settings_icon_style_element", "元素"),
                        tr("settings_icon_style_rounded", "圆角"),
                        tr("settings_icon_style_circle", "圆形"),
                        tr("settings_icon_style_hollow", "镂空"),
                    ),
                    value.settingsIconStyle.ordinal,
                    backdrop = LocalToolbarBackdrop.current,
                ) { index -> model.updateSettings { it.copy(settingsIconStyle = SettingsIconStyle.entries[index]) } }
            }
            InlineSettingKey.NAVIGATION_STYLE -> {
                val navOptions = listOf(
                    NavigationStyle.HYPER_OS_FLOATING to tr("nav_hyper", "HyperOS 悬浮导航栏"),
                    NavigationStyle.SOFT_GLASS to tr("nav_soft_glass", "柔光玻璃导航栏"),
                    NavigationStyle.HYPER_OS to tr("nav_hyper_glass", "HyperOS 底部导航栏"),
                    NavigationStyle.HARMONY_OS_FLOATING to tr("nav_harmony", "HarmonyOS 悬浮导航栏"),
                    NavigationStyle.LIQUID_GLASS to tr("nav_liquid", "液态玻璃导航栏"),
                    NavigationStyle.MATERIAL to tr("nav_material", "Material 导航栏"),
                    NavigationStyle.ONE to tr("nav_one", "One UI 导航栏"),
                )
                val navigation = NavigationStyle.fromPreference(value.navigation)
                GlassDropdownPreference(
                    customTitle ?: tr("navigation_style", "底部导航栏样式"),
                    navOptions.map { it.second },
                    navOptions.indexOfFirst { it.first == navigation },
                    backdrop = LocalToolbarBackdrop.current,
                ) { index ->
                    model.updateSettings { it.copy(navigation = navOptions[index].first.preferenceValue) }
                }
            }
            InlineSettingKey.NAV_VERTICAL_OFFSET -> {
                SliderPreference(
                    customTitle ?: tr("nav_vertical_offset", "底部导航栏垂直偏移"),
                    value.navigationOffsetDp.toFloat(),
                    NAVIGATION_OFFSET_DP_RANGE.first.toFloat()..NAVIGATION_OFFSET_DP_RANGE.last.toFloat(),
                    "${value.navigationOffsetDp} dp",
                    steps = NAVIGATION_OFFSET_DP_RANGE.last - NAVIGATION_OFFSET_DP_RANGE.first - 1,
                    defaultValue = 0f,
                    centerValue = 0f,
                ) { offset ->
                    model.updateSettings { it.copy(navigationOffsetDp = offset.roundToInt()) }
                }
            }
            InlineSettingKey.NAVIGATION_LABELS -> {
                GlassDropdownPreference(
                    customTitle ?: tr("navigation_labels", "底部导航栏标签显示方式"),
                    listOf(tr("icons_and_text", "图标和文本"), tr("icons_only", "仅图标"), tr("text_only", "仅文本")),
                    listOf("icon_and_text", "icon_only", "text_only").indexOf(value.labels).coerceAtLeast(0),
                    backdrop = LocalToolbarBackdrop.current,
                ) { index ->
                    model.updateSettings { it.copy(labels = listOf("icon_and_text", "icon_only", "text_only")[index]) }
                }
            }
            InlineSettingKey.PREDICTIVE_BACK -> {
                SwitchPreference(
                    customTitle ?: tr("predictive_back", "预测性返回动画"),
                    checked = value.predictive,
                    onCheckedChange = { checked -> model.updateSettings { it.copy(predictive = checked) } },
                )
            }
            InlineSettingKey.BACK_MAXIMUM -> {
                SliderPreference(
                    customTitle ?: tr("back_maximum", "预测性返回动画最大进度"),
                    value.maxBackProgress,
                    .1f..1f,
                    "${(value.maxBackProgress * 100).roundToInt()}%",
                    value.predictive,
                    steps = 89,
                    defaultValue = .9f,
                ) { progress -> model.updateSettings { it.copy(maxBackProgress = progress) } }
            }
            InlineSettingKey.ADAPT_IRREGULAR_COVERS -> {
                SwitchPreference(
                    title = customTitle ?: tr("adapt_irregular_covers", "适配不规则封面"),
                    summary = tr("adapt_irregular_covers_summary", "非 1:1 比例的封面将按原图比例自适应容器尺寸，不再强制裁剪为正方形"),
                    checked = value.adaptIrregularCovers,
                    onCheckedChange = { checked -> model.updateSettings { it.copy(adaptIrregularCovers = checked) } },
                )
            }
            InlineSettingKey.BOTTOM_NAVIGATION_CONTENT -> {
                val tabs = BottomNavigationTab.entries
                val tabLabels = tabs.map { bottomNavigationTabLabel(it) }
                val selectedTabs = tabs.filter { it in value.bottomNavigationTabs }
                GlassMultiSelectDropdownPreference(
                    title = customTitle ?: tr("bottom_navigation_content", "底部导航栏内容"),
                    items = tabLabels,
                    selectedIndices = selectedTabs.mapTo(mutableSetOf()) { it.ordinal },
                    summaryText = selectedTabs.joinToString(" / ") { tabLabels[it.ordinal] },
                    backdrop = LocalToolbarBackdrop.current,
                    requireSelection = true,
                ) { index ->
                    val tab = tabs[index]
                    val current = model.settings.value.bottomNavigationTabs
                    val next = if (tab in current) current - tab else current + tab
                    if (next.isNotEmpty()) model.updateSettings { it.copy(bottomNavigationTabs = next) }
                }
            }
            InlineSettingKey.DISABLE_CLOUD -> {
                SwitchPreference(
                    customTitle ?: tr("disable_cloud", "关闭所有云端功能"),
                    tr("disable_cloud_summary", "开启后隐藏并关闭网易云音乐、QQ音乐等所有云端功能，成为纯本地播放器"),
                    checked = value.cloudDisabled,
                    onCheckedChange = { checked -> model.updateSettings { it.copy(cloudDisabled = checked) } },
                )
            }
            InlineSettingKey.SELECT_LANGUAGE -> AppLanguagePreference(model, customTitle)
        }
    }
}

@Composable
internal fun AppLanguagePreference(model: AuraViewModel, customTitle: String? = null) {
    val currentLanguage = model.settings.value.language
    val workshopStore = model.app.workshop
    val workshopState by workshopStore.state.collectAsState()
    val enabledLanguagePlugins = remember(workshopState.installed) {
        workshopState.installed.filter { it.enabled && it.manifest.category == WorkshopCategory.LANGUAGE }
    }
    val selectedPluginId = workshopState.selectedLanguagePluginId
    val builtInLanguages = listOf(
        "zh" to tr("chinese", "简体中文"),
        "en" to tr("english", "English"),
        "ja" to tr("japanese", "日本語"),
    )
    val items = buildList {
        builtInLanguages.forEach { add(it.second) }
        enabledLanguagePlugins.forEach { plugin ->
            add(stripParentheticalSuffix(plugin.manifest.localizedName(I18n.language)))
        }
    }
    val selectedIndex = if (selectedPluginId != null) {
        val pluginIndex = enabledLanguagePlugins.indexOfFirst { it.manifest.id == selectedPluginId }
        if (pluginIndex >= 0) builtInLanguages.size + pluginIndex else {
            builtInLanguages.indexOfFirst { it.first == currentLanguage }.coerceAtLeast(0)
        }
    } else {
        builtInLanguages.indexOfFirst { it.first == currentLanguage }.coerceAtLeast(0)
    }
    GlassDropdownPreference(
        title = customTitle ?: tr("select_language", "语言"),
        items = items,
        selectedIndex = selectedIndex,
        backdrop = LocalToolbarBackdrop.current,
    ) { index ->
        if (index < builtInLanguages.size) {
            val language = builtInLanguages[index].first
            workshopStore.selectLanguagePlugin(null)
            model.updateSettings { it.copy(language = language) }
            I18n.language = model.settings.value.language
        } else {
            val plugin = enabledLanguagePlugins.getOrNull(index - builtInLanguages.size) ?: return@GlassDropdownPreference
            workshopStore.selectLanguagePlugin(plugin.manifest.id)
        }
    }
}

@Composable
internal fun BlacklistSheet(model: AuraViewModel, close: () -> Unit) {
    var folders by remember { mutableStateOf(model.settings.value.blacklist) }
    var confirmClear by remember { mutableStateOf(false) }
    var folderError by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrDefault("")
        val path = id.substringAfter(':', "")
        val volume = id.substringBefore(':').let { if (it == "primary") "external_primary" else it.lowercase() }
        folderError = path.isBlank() || uri.authority != "com.android.externalstorage.documents"
        if (!folderError) {
            folders = folders + ("$volume:" + LibraryFilter.normalize(path))
        }
    }

    AuraInputSheet(
        show = true,
        title = tr("blacklist", "黑名单"),
        summary = tr("blacklist_summary", "媒体库中将会隐藏黑名单文件夹中的内容"),
        onDismissRequest = close,
        onConfirm = {
            model.updateSettings { it.copy(blacklist = folders) }
            close()
        },
        confirmLabel = tr("save", "保存"),
        dismissEnabled = !confirmClear,
        confirmEnabled = !confirmClear,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MochiButton(
                onClick = { picker.launch(null) },
                modifier = Modifier.weight(1f),
                style = MochiButtonStyle.Tonal,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            ) { MochiText(tr("add", "添加")) }
            MochiButton(
                onClick = { confirmClear = true },
                modifier = Modifier.weight(1f),
                enabled = folders.isNotEmpty(),
                style = MochiButtonStyle.Tonal,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            ) { MochiText(tr("clear", "清空")) }
        }
        if (folderError) {
            MochiText(
                tr("unsupported_folder", "请选择手机或存储卡中的音乐文件夹"),
                color = MochiTheme.colorScheme.error,
                style = MochiTheme.textStyles.bodyMedium,
            )
        }
        if (folders.isEmpty()) {
            MochiText(
                tr("blacklist_empty", "尚未添加文件夹"),
                color = MochiTheme.colorScheme.onSurfaceVariant,
                style = MochiTheme.textStyles.bodyMedium,
            )
        } else {
            AuraSheetListCard {
                for (folder in folders.sorted()) key(folder) {
                    val volume = folder.substringBefore(':', "")
                    val storage = if (volume == "external_primary") tr("internal_storage", "内部存储") else tr("storage_card", "存储卡")
                    MochiSheetListRow(
                        title = folder.substringAfter(':', folder),
                        subtitle = storage,
                        trailing = {
                            MochiButton(
                                onClick = { folders = folders - folder },
                                style = MochiButtonStyle.Text,
                                minHeight = 40.dp,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) { MochiText(tr("remove", "移除")) }
                        },
                    )
                }
            }
        }
        AuraConfirmationDialog(
            show = confirmClear,
            title = tr("clear_blacklist", "清空黑名单？"),
            summary = tr("clear_blacklist_summary", "保存后，这些文件夹中的音乐将重新出现在媒体库"),
            confirmLabel = tr("clear", "清空"),
            onDismissRequest = { confirmClear = false },
            destructive = true,
        ) {
            folders = emptySet()
        }
    }
}

@Composable
fun ThemePage(model: AuraViewModel, padding: PaddingValues) {
    val value = model.settings.value
    DisposableEffect(Unit) { onDispose { model.settings.previewColor = null } }
    val colorIds = listOf("system", "cover") + colorPresets.map { it.first } + "custom"
    val colorNames = listOf(tr("follow_system", "跟随系统"), tr("follow_cover", "跟随封面")) + colorPresets.map { tr("color_${it.first}", it.second) } + tr("custom", "自定义")
    val listState = rememberLazyListState()
    val screenEditor=rememberStudio()
    val screenKeys=listOf("theme_style","theme_colors","theme_note")
    HandleSettingsHighlightScroll(listState) { targetId ->
        when (targetId) {
            "theme_interface_style", "disable_advanced_material", "visual_power_mode" -> screenEditor.visibleGroupIndex("settings.Theme", screenKeys, 0)
            "color_extraction_mode" -> screenEditor.visibleGroupIndex("settings.Theme", screenKeys, 1)
            else -> null
        }
    }
    StudioColumn(pageContentModifier(), state = listState, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        studioList(screenEditor,"settings.Theme") {
        item("theme_style") {
            Group(tr("theme", "主题")) {
                val styleOptions = listOf(tr("style_hyper", "Hyper"), tr("style_material", "Material"), tr("style_one", "One"))
                val styleValues = listOf("hyper", "material", "one")
                SettingRows("ThemePage.theme") {
                    field("interface_style", tr("interface_style", "界面风格")) { rowTitle ->
                        SettingsHighlightItem("theme_interface_style") {
                            GlassDropdownPreference(rowTitle, styleOptions,
                                styleValues.indexOf(value.uiStyle).coerceAtLeast(0), backdrop = LocalToolbarBackdrop.current) { index ->
                                model.updateSettings { it.copy(uiStyle = styleValues[index]) }
                            }
                        }
                    }
                    field("visual_power_mode", tr("visual_power_mode", "低功耗模式")) { rowTitle ->
                        val reduced = LocalLowPower.current
                        SettingsHighlightItem("visual_power_mode") {
                            GlassDropdownPreference(rowTitle, listOf(
                                if (reduced && value.powerMode == btm.m.auraplayer.data.PowerMode.AUTO)
                                    tr("visual_power_auto_on", "自动（当前已开启）") else tr("visual_power_auto", "自动（系统省电或低内存设备）"),
                                tr("visual_power_always", "始终开启"), tr("visual_power_off", "关闭"),
                            ), value.powerMode.ordinal, backdrop = LocalToolbarBackdrop.current) { index ->
                                model.updateSettings { it.copy(powerMode = btm.m.auraplayer.data.PowerMode.entries[index]) }
                            }
                        }
                    }
                    field("disable_advanced_material", tr("disable_advanced_material", "关闭高级材质")) { rowTitle ->
                        SettingsHighlightItem("disable_advanced_material") {
                            SwitchPreference(
                                rowTitle,
                                if (LocalLowPower.current) tr("visual_power_detail", "低功耗模式下暂时停用高级材质、动态背景和频谱，保留歌词同步与音质设置")
                                else tr("disable_advanced_material_summary", "开启后，玻璃、流光等高级材质（包括关于界面）自动回退为纯色"),
                                value.disableAdvancedMaterial || LocalLowPower.current,
                                enabled = !LocalLowPower.current,
                            ) { checked -> model.updateSettings { it.copy(disableAdvancedMaterial = checked) } }
                        }
                    }
                }
            }
        }
        item("theme_colors") {
            Group(tr("colors", "颜色")) {
                val extractionModes = listOf(
                    btm.m.auraplayer.data.ColorExtractionMode.OFF,
                    btm.m.auraplayer.data.ColorExtractionMode.OKLAB,
                    btm.m.auraplayer.data.ColorExtractionMode.MONET,
                )
                val extractionLabels = listOf(
                    tr("color_extraction_off", "关闭"),
                    tr("color_extraction_oklab", "Oklab 颜色"),
                    tr("color_extraction_monet", "Monet 颜色"),
                )
                SettingRows("ThemePage.colors") {
                    field("color_extraction_mode", tr("color_extraction_mode", "取色模式")) { rowTitle ->
                        SettingsHighlightItem("color_extraction_mode") {
                            GlassDropdownPreference(
                                rowTitle,
                                extractionLabels,
                                extractionModes.indexOf(value.colorExtractionMode).coerceAtLeast(0),
                                backdrop = LocalToolbarBackdrop.current,
                            ) { index ->
                                val nextMode = extractionModes[index]
                                if (nextMode == btm.m.auraplayer.data.ColorExtractionMode.OFF) {
                                    model.settings.previewColor = null
                                }
                                model.updateSettings { it.copy(colorExtractionMode = nextMode) }
                            }
                        }
                        AnimatedVisibility(value.dynamicColorEnabled,
                            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                            exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f)) {
                            Column {
                                GlassDropdownPreference(tr("color_theme", "颜色主题"), colorNames, colorIds.indexOf(value.color).coerceAtLeast(0), backdrop = LocalToolbarBackdrop.current) { index ->
                                    model.settings.previewColor = null
                                    model.updateSettings { it.copy(color = colorIds[index]) }
                                }
                                GlassDropdownPreference(tr("palette", "调色盘"), listOf(tr("palette_tonal", "柔和彩调"), tr("palette_neutral", "中性"), tr("palette_vibrant", "鲜艳"),
                                    tr("palette_expressive", "丰富表现"), tr("palette_rainbow", "彩虹"), tr("palette_fruit", "水果沙拉"), tr("palette_mono", "单色"), tr("palette_fidelity", "保真"), tr("palette_content", "内容")),
                                    value.palette.coerceIn(0, 8), backdrop = LocalToolbarBackdrop.current) { index -> model.updateSettings { it.copy(palette = index) } }
                                AnimatedVisibility(value.colorExtractionMode == btm.m.auraplayer.data.ColorExtractionMode.MONET,
                                    enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                                    exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f)) {
                                    GlassDropdownPreference(tr("color_spec", "色彩规范"), listOf(tr("spec_2021", "经典（2021）"), tr("spec_2025", "丰富表现（2025）")),
                                        value.colorSpec.coerceIn(0, 1), backdrop = LocalToolbarBackdrop.current) { index -> model.updateSettings { it.copy(colorSpec = index) } }
                                }
                                AnimatedVisibility(value.color == "custom",
                                    enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = .96f),
                                    exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .96f)) {
                                    ThemeSeedColorPreference(tr("choose_color", "选择颜色"), model.settings.previewColor ?: value.customColor,
                                        onPreviewColor = { model.settings.previewColor = it },
                                        onDismissPreview = { model.settings.previewColor = null },
                                        onColorChange = { color -> model.updateSettings { it.copy(customColor = color, color = "custom") } })
                                }
                            }
                        }
                    }
                }
            }
        }
        if (value.colorExtractionMode == btm.m.auraplayer.data.ColorExtractionMode.MONET && value.colorSpec == 1) item("theme_note") {
            SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(16.dp)) {
                Text(tr("spec_summary", "2025 规范适用于柔和彩调、中性、鲜艳和丰富表现，其余调色盘使用 2021 规范。"), style = MiuixTheme.textStyles.body2)
            }
        }
        }
    }

}

private class NeteaseCloudSectionState(
    endpointState: MutableState<String>,
    countryState: MutableState<String>,
    phoneState: MutableState<String>,
    captchaState: MutableState<String>,
    advancedState: MutableState<Boolean>,
    val launchOfficialLogin: () -> Unit,
) {
    var endpoint by endpointState
    var country by countryState
    var phone by phoneState
    var captcha by captchaState
    var advanced by advancedState
}

@Composable
private fun rememberNeteaseCloudSectionState(model: AuraViewModel): NeteaseCloudSectionState {
    val context = LocalContext.current
    val endpoint = rememberSaveable { mutableStateOf(model.app.endpoint) }
    val country = rememberSaveable { mutableStateOf("86") }
    val phone = rememberSaveable { mutableStateOf("") }
    // Verification codes are transient and never persisted.
    val captcha = remember { mutableStateOf("") }
    val advanced = rememberSaveable { mutableStateOf(false) }
    val officialLoginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val cookie = result.data?.getStringExtra(OfficialLoginActivity.EXTRA_COOKIE).orEmpty()
            if (cookie.isNotBlank()) model.completeOfficialLogin(cookie)
        }
    }
    return remember(model, context, officialLoginLauncher) {
        NeteaseCloudSectionState(
            endpointState = endpoint,
            countryState = country,
            phoneState = phone,
            captchaState = captcha,
            advancedState = advanced,
            launchOfficialLogin = {
                if (model.app.endpoint.isNotBlank()) model.useOfficialService()
                officialLoginLauncher.launch(OfficialLoginActivity.createIntent(context, clearCookies = false))
            },
        )
    }
}

private class QqCloudSectionState(
    endpointState: MutableState<String>,
    uinState: MutableState<String>,
    cookieState: MutableState<String>,
    advancedState: MutableState<Boolean>,
    val launchOfficialLogin: (clearCookies: Boolean) -> Unit,
) {
    var endpoint by endpointState
    var uin by uinState
    var cookie by cookieState
    var advanced by advancedState
}

@Composable
private fun rememberQqCloudSectionState(model: AuraViewModel): QqCloudSectionState {
    val context = LocalContext.current
    val endpoint = rememberSaveable { mutableStateOf(model.app.qqEndpoint) }
    val uin = rememberSaveable { mutableStateOf(model.app.qqUin) }
    val cookie = remember { mutableStateOf(model.app.qqCookie) }
    val advanced = rememberSaveable { mutableStateOf(model.app.qqEndpoint.isNotBlank()) }
    val qqAccount = model.qqAccount
    LaunchedEffect(qqAccount, model.app.qqCookie, model.app.qqUin) {
        cookie.value = model.app.qqCookie
        uin.value = model.app.qqUin
    }
    val officialLoginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val sessionCookie = result.data?.getStringExtra(OfficialLoginActivity.EXTRA_COOKIE).orEmpty()
            if (sessionCookie.isNotBlank()) {
                cookie.value = sessionCookie
                model.completeQqOfficialLogin(sessionCookie)
            }
        }
    }
    return remember(model, context, officialLoginLauncher) {
        QqCloudSectionState(
            endpointState = endpoint,
            uinState = uin,
            cookieState = cookie,
            advancedState = advanced,
            launchOfficialLogin = { clearCookies ->
                if (!clearCookies && model.app.qqEndpoint.isNotBlank()) {
                    model.useQqOfficialService()
                    endpoint.value = ""
                }
                officialLoginLauncher.launch(OfficialLoginActivity.createIntent(context, clearCookies = clearCookies, provider = "qq"))
            },
        )
    }
}

/** 云端设置二级页面，按「通用 / 网易云音乐 / QQ音乐」分页承载全部云端相关配置。 */
@Composable
fun CloudSettingsPage(
    model: AuraViewModel,
    padding: PaddingValues,
    selectedTab: Int,
    open: (String) -> Unit,
) {
    val context = LocalContext.current
    val neteaseState = rememberNeteaseCloudSectionState(model)
    val qqState = rememberQqCloudSectionState(model)
    val workshopStore = model.app.workshop
    val workshopState by workshopStore.state.collectAsState()
    val lang = I18n.language
    val enabledWorkshopSources = remember(workshopState.installed) {
        workshopState.standaloneSources
    }
    var activeSourceSheet by remember { mutableStateOf<btm.m.auraplayer.data.InstalledWorkshopPlugin?>(null) }

    val catalogs=btm.m.auraplayer.data.nativeSources.filter { it!=btm.m.auraplayer.data.KG_APP || workshopState.kugouPluginEnabled }
    val screenEditor=rememberStudio()
    if (selectedTab==0) GeneralSections(model,padding,open)
    else StudioColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        studioList(screenEditor,"settings.cloud.$selectedTab") {
        when (selectedTab) {
            0 -> Unit
            1 -> neteaseCloudItems(model, context, neteaseState, open, includeCachePreference = false)
            2 -> qqCloudItems(model, context, qqState, open)
            in 3..catalogs.size -> catalogSettings(model, catalogs[selectedTab - 1], open)
            else -> {
                val plugin = enabledWorkshopSources.getOrNull(selectedTab - 1 - catalogs.size)
                if (plugin != null) {
                    val src = plugin.manifest.sourcePayload
                    val isQishui = src?.protocol == btm.m.auraplayer.data.WorkshopSourceProtocol.QISHUI_BUILTIN
                    val creds = workshopStore.getSourceCredentials(plugin.manifest.id)
                    val modeSummary = when {
                        creds.baseUrl.isNotBlank() -> creds.baseUrl
                        isQishui -> "直连 · 与内置汽水音乐共用账号和曲库"
                        else -> tr("workshop_source_not_configured", "尚未配置服务器地址")
                    }
                    if (isQishui && creds.baseUrl.isBlank()) {
                        item(key = "workshop_cloud_account_${plugin.manifest.id}") {
                            Group("汽水账号") { CatalogAccountRows(model,btm.m.auraplayer.data.QS) }
                        }
                    }
                    item(key = "workshop_cloud_src_main_${plugin.manifest.id}") {
                        val workshopTargetKey = "workshop:${plugin.manifest.id}"
                        val settingsVal = model.settings.value
                        Group(plugin.catalogLabel(lang)) {
                            SwitchPreference(
                                title = tr("workshop_enable_plugin", "启用插件"),
                                summary = plugin.manifest.localizedSummary(lang),
                                checked = plugin.enabled,
                                onCheckedChange = { workshopStore.setPluginEnabled(plugin.manifest.id, it) },
                            )
                            SwitchPreference(
                                title = tr("home_content", "首页内容"),
                                summary = if (settingsVal.homeContent == workshopTargetKey) {
                                    tr("workshop_set_as_home_on", "当前已接管首页（包含横幅、排序、日推、单曲、歌单与榜单）")
                                } else {
                                    tr("workshop_set_as_home_off", "开启后将首页内容切换为此音源")
                                },
                                checked = settingsVal.homeContent == workshopTargetKey,
                                onCheckedChange = { checked ->
                                    model.updateSettings {
                                        it.copy(homeContent = if (checked) workshopTargetKey else "local")
                                    }
                                },
                            )
                            SwitchPreference(
                                title = tr("cloud_source", "云端内容显示"),
                                summary = if (settingsVal.cloudSource == workshopTargetKey) {
                                    tr("workshop_set_as_cloud_on", "当前云端页仅显示此音源")
                                } else {
                                    tr("workshop_set_as_cloud_off", "开启后将云端页面切换为此音源")
                                },
                                checked = settingsVal.cloudSource == workshopTargetKey,
                                onCheckedChange = { checked ->
                                    model.updateSettings {
                                        it.copy(cloudSource = if (checked) workshopTargetKey else "mix")
                                    }
                                },
                            )
                            Preference(
                                title = tr("workshop_configure_and_browse_source", "配置与浏览音源"),
                                summary = modeSummary,
                            ) { activeSourceSheet = plugin }
                        }
                    }
                    if (!model.settings.value.sharedHomeBanner) item(key = "workshop_cloud_banner_${plugin.manifest.id}") {
                        Group(tr("home_banner_settings", "首页横幅")) {
                            HomeBannerSettings(model, HomeBannerTarget.WORKSHOP)
                        }
                    }
                    item(key = "workshop_cloud_home_order_${plugin.manifest.id}") {
                        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                            Preference(tr("home_section_order", "首页排序")) { open("home_order:netease") }
                        }
                    }
                    item(key = "workshop_cloud_plugin_info_${plugin.manifest.id}") {
                        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
                            Preference(
                                title = tr("aura_workshop", "Aura 工坊"),
                                summary = "v${plugin.manifest.version} · ${plugin.manifest.author}",
                            ) { open("aura_workshop") }
                        }
                    }
                }
            }
        }
        }
    }

    AuraMochiSheet(
        show = activeSourceSheet != null,
        onDismissRequest = { activeSourceSheet = null },
        initiallyExpanded = true,
    ) {
        activeSourceSheet?.let { plugin ->
            WorkshopSourceExplorerSheetContent(
            model=model,
                plugin = plugin,
                lang = lang,
                initialCreds = workshopStore.getSourceCredentials(plugin.manifest.id),
                onSaveCreds = { creds ->
                    workshopStore.saveSourceCredentials(plugin.manifest.id, creds)
                    Toast.makeText(context, tr("workshop_source_saved", "已保存音源配置"), Toast.LENGTH_SHORT).show()
                },
                onPlayTracks = { tracks, idx ->
                    val songs = tracks.map { it.toSong(plugin.manifest.id) }
                    model.play(songs, start = idx)
                },
                onEnqueueAll = { tracks ->
                    val songs = tracks.map { it.toSong(plugin.manifest.id) }
                    if (model.enqueueAll(songs)) {
                        Toast.makeText(
                            context,
                            tr("added_to_queue_count", "已添加 %d 首歌曲到播放队列").format(songs.size),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                onClose = { activeSourceSheet = null },
            )
        }
    }
}

@Composable internal fun GeneralSections(model:AuraViewModel,padding:PaddingValues,open:(String)->Unit) {
    SettingsSections(rememberStudio(),"settings.cloud.0",padding){cloudGeneralItems(model,open)}
}
private fun SectionItems.cloudGeneralItems(model: AuraViewModel, open: (String) -> Unit) {
    item(key="platform_controls") {
        val v=model.settings.value
        LaunchedEffect(model.account?.userId,model.qqAccount?.userId,v.activePlatforms) {
            if (model.account!=null && "netease" in v.activePlatforms && model.cloudVipInfo.label.isBlank()) model.refreshNeteaseBadge()
            if (model.qqAccount!=null && "qq" in v.activePlatforms && model.qqVipInfo.label.isBlank()) model.refreshQq()
        }
        Group("启用音乐平台") {
            val installed by model.app.workshop.state.collectAsState()
            SettingRows("cloud.platforms") {
                for (id in btm.m.auraplayer.data.nativeSources.filter { it!=btm.m.auraplayer.data.KG_APP || installed.kugouPluginEnabled }) field(id, sourceLabel(id)) { rowTitle ->
                val on=id in v.activePlatforms
                val detail=when {
                    !on -> "已停用 · 保留账号"
                    v.activePlatforms.size==1 -> model.accountStatus(id)+" · 至少保留一个平台"
                    else -> model.accountStatus(id)
                }
                SwitchPreference(rowTitle,detail,on,!on || v.activePlatforms.size>1) { enabled ->
                    model.updateSettings { it.enablePlatform(id,enabled) }
                }
                }
            }
        }
    }
    item(key = "cloud_general_display") {
        val value = model.settings.value
        val wsState by model.app.workshop.state.collectAsState()
        val lang = I18n.language
        val enabledWorkshopSources = remember(wsState.installed) {
            wsState.standaloneSources
        }
        Group(tr("cloud_general_display", "内容与显示")) {
            val cloudSources = listOf("mix") + value.activePlatforms + enabledWorkshopSources.map { "workshop:${it.manifest.id}" }
            val cloudSourceLabels = listOf("全部平台") + value.activePlatforms.map(::sourceLabel) + enabledWorkshopSources.map { it.catalogLabel(lang) }
            val searchSources = listOf("mix") + value.activePlatforms
            SettingRows("cloudGeneralItems.cloud_general_display") {
                field("label_50163f7fb", "绑定首页和云端平台") { rowTitle ->
                    SwitchPreference(rowTitle,
                        "开启后两页同步切换，搜索独立。优先沿用首页，首页为本地时沿用云端。本地曲库仍可单独打开。",
                        value.linkHomeCloud, true) { enabled -> model.updateSettings { it.copy(linkHomeCloud = enabled) } }
                }
                field("cloud_source", if (value.linkHomeCloud) "首页和云端平台" else tr("cloud_source", "云端内容显示")) { rowTitle ->
                    GlassDropdownPreference(
                        rowTitle,
                        cloudSourceLabels,
                        cloudSources.indexOf(value.cloudSource).coerceAtLeast(0),
                        backdrop = LocalToolbarBackdrop.current,
                    ) { index ->
                        model.updateSettings { it.copy(cloudSource = cloudSources[index]) }
                    }
                }
                field("cloud_search_source", tr("cloud_search_source", "云端搜索内容")) { rowTitle ->
                    GlassDropdownPreference(
                        rowTitle,
                        listOf("聚合搜索") + value.activePlatforms.map(::sourceLabel),
                        searchSources.indexOf(value.cloudSearchSource).coerceAtLeast(0),
                        backdrop = LocalToolbarBackdrop.current,
                    ) { index ->
                        model.updateSettings { it.copy(cloudSearchSource = searchSources[index]) }
                    }
                }
                field("cloud_show_vip_level", tr("cloud_show_vip_level", "显示账号 VIP 等级")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        summary = "在首页和云端展示各平台会员状态，关闭后仍可在此页查看",
                        checked = value.cloudShowVipLevel,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(cloudShowVipLevel = enabled) } },
                    )
                }
                field("comments_enabled", tr("comments_enabled", "歌曲评论")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        summary = tr("comments_enabled_summary", "在歌曲菜单与播放器「更多」中显示「查看评论」，支持网易云、QQ 音乐、酷狗、酷我、波点与汽水音乐。"),
                        checked = value.commentsEnabled,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(commentsEnabled = enabled) } },
                    )
                    if (value.commentsEnabled) {
                        val commentSortKeys = listOf("hot", "latest")
                        GlassDropdownPreference(
                            tr("comments_default_sort", "默认排序"),
                            listOf(tr("comments_sort_hot", "热门"), tr("comments_sort_latest", "最新")),
                            commentSortKeys.indexOf(value.commentsDefaultSort).coerceAtLeast(0),
                            backdrop = LocalToolbarBackdrop.current,
                        ) { index ->
                            model.updateSettings { it.copy(commentsDefaultSort = commentSortKeys[index]) }
                            model.clearCommentsCache()
                        }
                    }
                }
            }
        }
    }
    item(key = "cloud_shortcuts") {
        Group("相关设置") {
            SettingRows("cloudGeneralItems.相关设置") {
                field("label_6795912aa", "首页与推荐") { rowTitle ->
                    Preference(rowTitle,"音乐卡片、推荐顺序与汽水刷新") { open("discovery_settings") }
                }
                field("label_0b94a1176", "音源与匹配") { rowTitle ->
                    Preference(rowTitle,"跨平台同曲匹配、音质提示与音源管理") { open("aura_workshop") }
                }
            }
        }
    }
    item(key = "cloud_general_cache") {
        Group(tr("cache_and_traffic", "流量与缓存")) {
            val cellularOptions = listOf(
                btm.m.auraplayer.playback.StreamQuality.STANDARD,
                btm.m.auraplayer.playback.StreamQuality.HIGHER,
                btm.m.auraplayer.playback.StreamQuality.HIGH,
                btm.m.auraplayer.playback.StreamQuality.LOSSLESS,
                btm.m.auraplayer.playback.StreamQuality.HIRES,
                null,
            )
            val cellularLabels = listOf(
                tr("quality_standard", "标准"),
                tr("quality_higher", "较高"),
                tr("quality_high", "极高"),
                tr("quality_lossless", "无损"),
                tr("quality_hires", "Hi-Res"),
                tr("cellular_quality_follow", "跟随默认音质"),
            )
            val cacheOptions = (btm.m.auraplayer.playback.PlaybackPreferences.AUDIO_CACHE_LIMIT_OPTIONS_MB + model.audioCacheMaxMb).distinct().sorted()
            val cacheLabels = cacheOptions.map { mb -> if (mb % 1024 == 0) "${mb / 1024} GB" else "$mb MB" }
            SettingRows("cloudGeneralItems.cache_and_traffic") {
                field("cellular_quality", tr("cellular_quality", "移动网络音质")) { rowTitle ->
                    GlassDropdownPreference(
                        title = rowTitle,
                        items = cellularLabels,
                        selectedIndex = cellularOptions.indexOf(model.cellularQuality).coerceAtLeast(0),
                        backdrop = LocalToolbarBackdrop.current,
                    ) { index ->
                        model.changeCellularQuality(cellularOptions[index])
                    }
                }
                field("wifi_only_motion_cover", tr("wifi_only_motion_cover", "仅在 Wi-Fi 下加载动态封面")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        summary = tr("wifi_only_motion_cover_summary", "避免使用移动数据时下载大体积动态封面视频"),
                        checked = model.wifiOnlyMotionCover,
                        onCheckedChange = model::changeWifiOnlyMotionCover,
                    )
                }
                field("audio_cache_limit", tr("audio_cache_limit", "音频缓存上限")) { rowTitle ->
                    GlassDropdownPreference(
                        title = rowTitle,
                        items = cacheLabels,
                        selectedIndex = cacheOptions.indexOf(model.audioCacheMaxMb).coerceAtLeast(0),
                        backdrop = LocalToolbarBackdrop.current,
                    ) { index ->
                        model.changeAudioCacheMaxMb(cacheOptions[index])
                    }
                }
            }
            CustomCacheSize(model)
            CloudCachePreference(model)
        }
    }
}

private fun LazyListScope.neteaseCloudItems(
    model: AuraViewModel,
    context: android.content.Context,
    state: NeteaseCloudSectionState,
    open: (String) -> Unit,
    includeCachePreference: Boolean,
) {
    val account = model.account
    if (account == null) item(key = "netease_official_login") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            ProviderSignIn("netease") {
                state.launchOfficialLogin()
            }
            if (model.savedAccounts.isNotEmpty()) {
                Preference(tr("switch_user", "切换账号")) { open("switch_user") }
            }
        }
    }
    if (account != null || model.app.endpoint.isNotBlank()) item(key = "netease_account_or_phone") {
        if (account != null) Group(tr("account", "账号")) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(account.avatar, Modifier.size(60.dp), circular = true)
                LaunchedEffect(account.userId, model.cloudEnabled) { model.refreshNeteaseBadge() }
                Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(account.nickname)
                    CloudVipBadgeBox(if (model.checkingNetease && model.cloudVipInfo.label.isBlank())
                        btm.m.auraplayer.data.CloudVipInfo("正在查询会员…")
                        else btm.m.auraplayer.data.AccountBadges.display(model.cloudVipInfo))
                    Text("UID ${account.userId}", style = MiuixTheme.textStyles.body2)
                }
            }
            if (model.cloudVipInfo.label.isBlank() || model.cloudVipInfo.tier=="profile") {
                Preference("重新查询会员", "按当前网易云账号核对权益", enabled=model.cloudEnabled && !model.checkingNetease) {
                    model.refreshNeteaseBadge(true)
                }
            }
            Preference(tr("switch_user", "切换账号")) { open("switch_user") }
        } else if (model.app.endpoint.isNotBlank()) Group(tr("phone_login", "手机号验证码登录")) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                AuraTextField(state.country, { state.country = it.filter(Char::isDigit).take(4) }, label = tr("country_code", "国际区号"), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
                AuraTextField(state.phone, { state.phone = it.filter(Char::isDigit).take(20) }, label = tr("phone", "手机号"), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
                GlassDialogButton({ model.sendCaptcha(state.phone, state.country) }, Modifier.fillMaxWidth(),
                    enabled = model.smsRemaining == 0 && !model.cloudBusy && state.phone.length >= 5 && state.country.isNotBlank() && model.app.endpoint.isNotBlank()) {
                    Text(if (model.smsRemaining > 0) "${model.smsRemaining}s" else tr("send_captcha", "获取验证码"))
                }
                AuraTextField(state.captcha, { state.captcha = it.filter(Char::isDigit).take(8) }, label = tr("captcha", "验证码"), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
                GlassDialogButton({ model.login(state.phone, state.country, state.captcha); state.captcha = "" }, Modifier.fillMaxWidth(),
                    enabled = !model.cloudBusy && state.phone.length >= 5 && state.captcha.length >= 4 && state.country.isNotBlank() && model.app.endpoint.isNotBlank(),
                    colors = ButtonDefaults.buttonColorsPrimary()) { Text(if (model.cloudBusy) tr("connecting", "正在连接…") else tr("login", "登录")) }
            }
        }
    }
    item(key = "netease_features") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            val neteaseQualityOptions = listOf(
                btm.m.auraplayer.playback.StreamQuality.STANDARD,
                btm.m.auraplayer.playback.StreamQuality.HIGHER,
                btm.m.auraplayer.playback.StreamQuality.HIGH,
                btm.m.auraplayer.playback.StreamQuality.LOSSLESS,
                btm.m.auraplayer.playback.StreamQuality.HIRES,
                btm.m.auraplayer.playback.StreamQuality.SPATIAL,
                btm.m.auraplayer.playback.StreamQuality.SURROUND,
                btm.m.auraplayer.playback.StreamQuality.VIVID,
                btm.m.auraplayer.playback.StreamQuality.MASTER,
            )
            val neteaseQualityLabels = listOf(
                tr("quality_standard", "标准"),
                tr("quality_higher", "较高"),
                tr("quality_high", "极高"),
                tr("quality_lossless", "无损"),
                tr("quality_hires", "Hi-Res"),
                tr("quality_spatial", "高清臻音"),
                tr("quality_surround", "沉浸环绕声"),
                tr("quality_vivid", "臻音全景声"),
                tr("quality_master", "超清母带"),
            )
            SettingRows("neteaseCloudItems.SeamlessCard") {
                field("default_playback_quality", tr("default_playback_quality", "默认播放音质")) { rowTitle ->
                    GlassDropdownPreference(
                        title = rowTitle,
                        items = neteaseQualityLabels,
                        selectedIndex = neteaseQualityOptions.indexOf(model.neteaseQuality).coerceAtLeast(0),
                        backdrop = LocalToolbarBackdrop.current,
                    ) { index ->
                        model.changeNeteaseQuality(neteaseQualityOptions[index])
                    }
                }
                field("label_18df1a67a", "下载管理") { rowTitle ->
                    Preference(rowTitle, onClick = { open("downloads") })
                    if (includeCachePreference) CloudCachePreference(model)
                }
                field("heartbeat_mode", tr("heartbeat_mode", "心动模式")) { rowTitle ->
                    SwitchPreference(rowTitle, checked = model.settings.value.heartbeatEnabled,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(heartbeatEnabled = enabled) } })
                }
                field("netease_scrobble", tr("netease_scrobble", "同步听歌数据至网易云音乐")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        summary = tr("netease_scrobble_summary", "播放网易云歌曲时自动上报官方听歌记录，计入最近播放、听歌排行与年度报告"),
                        checked = model.settings.value.neteaseScrobbleEnabled,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(neteaseScrobbleEnabled = enabled) } },
                    )
                }
                field("netease_cloud_write", tr("netease_cloud_write", "网易云云端自动写入")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        summary = tr("netease_cloud_write_summary", "关闭时收藏与歌单操作仅修改本机，不改网易云云端；开启后在收藏、歌单增删、新建/改名/删除歌单时同步写入网易云（可选）"),
                        checked = model.settings.value.neteaseCloudWriteEnabled && model.cloudEnabled,
                        enabled = model.cloudEnabled,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(neteaseCloudWriteEnabled = enabled) } },
                    )
                }
                field("show_vip_badge", tr("show_vip_badge", "显示 VIP 歌曲标识")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        checked = model.settings.value.neteaseShowVipBadge,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(neteaseShowVipBadge = enabled) } },
                    )
                }
                field("netease_show_cloud_upload", tr("netease_show_cloud_upload", "本地歌曲显示上传到音乐云盘选项")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        checked = model.showLocalCloudUpload,
                        enabled = model.cloudEnabled,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(neteaseShowCloudUpload = enabled) } },
                    )
                }
            }
        }
    }
    if (!model.settings.value.sharedHomeBanner) item(key = "netease_banner") {
        Group(tr("home_banner_settings", "首页横幅")) {
            HomeBannerSettings(model, HomeBannerTarget.NETEASE)
        }
    }
    item(key = "netease_home_order") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            Preference(tr("home_section_order", "首页排序")) { open("home_order:netease") }
        }
    }
    item(key = "netease_advanced_toggle") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            Preference(tr("advanced_connection", "高级连接设置"), tr("advanced_connection_summary", "可选：使用自建 API 服务")) { state.advanced = !state.advanced }
        }
    }
    if (state.advanced) item(key = "netease_connection") {
        Group(tr("connection", "连接")) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (model.app.endpoint.isNotBlank()) Preference(tr("use_official", "使用网易云官方连接")) {
                    model.useOfficialService(); state.endpoint = ""; state.advanced = false
                }
                AuraTextField(state.endpoint, { state.endpoint = it }, label = tr("api_address", "网易云 API 服务地址"), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                GlassDialogButton({ model.configureApi(state.endpoint) }, Modifier.fillMaxWidth(), enabled = state.endpoint.isNotBlank() && !model.cloudBusy) { Text(tr("save_address", "保存服务地址")) }
                Preference(tr("api_project", "查看 API 开源项目与部署说明")) { openUrl(context, "https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced") }
            }
        }
    }
    if (model.loginMessage.isNotBlank()) item(key = "netease_message") {
        Text(model.loginMessage, color = MiuixTheme.colorScheme.primary, modifier = Modifier.padding(16.dp))
    }
}

private fun LazyListScope.qqCloudItems(
    model: AuraViewModel,
    context: android.content.Context,
    state: QqCloudSectionState,
    open: (String) -> Unit,
) {
    val qqAccount = model.qqAccount
    if (qqAccount == null) item(key = "qq_official_login") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            ProviderSignIn("qq") {
                state.launchOfficialLogin(false)
            }
            if (model.savedQqAccounts.isNotEmpty()) Preference(tr("switch_user", "切换账号")) { open("qq_switch_user") }
        }
    }
    if (qqAccount != null) item(key = "qq_account") {
        Group(tr("account", "账号")) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(qqAccountAvatar(qqAccount), Modifier.size(60.dp), circular = true)
                Column(Modifier.padding(start = 16.dp)) {
                    Text(qqAccount.nickname)
                    Text(model.accountStatus("qq"),style=MiuixTheme.textStyles.body2)
                    if (qqAccount.userId > 0L) Text("QQ ${qqAccount.userId}", style = MiuixTheme.textStyles.body2)
                }
            }
            Preference(tr("switch_user", "切换账号")) { open("qq_switch_user") }
            Preference(tr("qq_relogin", "重新登录")) {
                state.launchOfficialLogin(true)
            }
            Preference(tr("logout", "退出登录")) {
                state.cookie = ""
                model.logoutQq()
            }
        }
    }
    item(key = "qq_features") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            val qqQualityOptions = listOf(
                btm.m.auraplayer.playback.StreamQuality.STANDARD,
                btm.m.auraplayer.playback.StreamQuality.HIGH,
                btm.m.auraplayer.playback.StreamQuality.LOSSLESS,
                btm.m.auraplayer.playback.StreamQuality.HIRES,
                btm.m.auraplayer.playback.StreamQuality.SPATIAL,
                btm.m.auraplayer.playback.StreamQuality.VIVID,
                btm.m.auraplayer.playback.StreamQuality.MASTER,
            )
            val qqQualityLabels = listOf(
                tr("quality_standard", "标准"),
                tr("qq_quality_high", "HQ 高品质"),
                tr("qq_quality_lossless", "SQ 无损品质"),
                tr("quality_hires", "Hi-Res"),
                tr("qq_quality_spatial", "臻品音质"),
                tr("qq_quality_vivid", "臻品全景声"),
                tr("qq_quality_master", "臻品母带"),
            )
            SettingRows("qqCloudItems.SeamlessCard") {
                field("default_playback_quality", tr("default_playback_quality", "默认播放音质")) { rowTitle ->
                    GlassDropdownPreference(
                        title = rowTitle,
                        items = qqQualityLabels,
                        selectedIndex = qqQualityOptions.indexOf(model.qqQuality).coerceAtLeast(0),
                        backdrop = LocalToolbarBackdrop.current,
                    ) { index ->
                        model.changeQqQuality(qqQualityOptions[index])
                    }
                }
                field("show_vip_badge", tr("show_vip_badge", "显示 VIP 歌曲标识")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        checked = model.settings.value.qqShowVipBadge,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(qqShowVipBadge = enabled) } },
                    )
                }
                field("qq_scrobble", tr("qq_scrobble", "同步听歌数据至QQ音乐")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        summary = tr("qq_scrobble_summary", "播放QQ音乐歌曲时自动上报官方听歌记录，计入最近播放与听歌统计（可选）"),
                        checked = model.settings.value.qqScrobbleEnabled && model.cloudEnabled,
                        enabled = model.cloudEnabled,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(qqScrobbleEnabled = enabled) } },
                    )
                }
                field("qq_cloud_write", tr("qq_cloud_write", "QQ 音乐云端自动写入")) { rowTitle ->
                    SwitchPreference(
                        title = rowTitle,
                        summary = tr("qq_cloud_write_summary", "关闭时收藏与歌单操作仅修改本机，不改 QQ 音乐云端；开启后在歌单增删、新建/改名/删除歌单时同步写入 QQ 音乐（「我喜欢」不支持写入，可选）"),
                        checked = model.settings.value.qqCloudWriteEnabled && model.cloudEnabled,
                        enabled = model.cloudEnabled,
                        onCheckedChange = { enabled -> model.updateSettings { it.copy(qqCloudWriteEnabled = enabled) } },
                    )
                }
            }
        }
    }
    if (!model.settings.value.sharedHomeBanner) item(key = "qq_banner") {
        Group(tr("home_banner_settings", "首页横幅")) {
            HomeBannerSettings(model, HomeBannerTarget.QQ)
        }
    }
    item(key = "qq_home_order") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            Preference(tr("home_section_order", "首页排序")) { open("home_order:qq") }
        }
    }
    item(key = "qq_advanced_toggle") {
        SeamlessCard(Modifier.fillMaxWidth(), cornerRadius = 26.dp, insideMargin = PaddingValues(0.dp)) {
            Preference(tr("advanced_connection", "高级连接设置"), tr("advanced_connection_summary", "可选：使用自建 API 服务")) { state.advanced = !state.advanced }
        }
    }
    if (state.advanced) item(key = "qq_connection") {
        Group(tr("connection", "连接")) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (model.app.qqEndpoint.isNotBlank()) Preference(tr("qq_use_official", "使用QQ音乐官方连接")) {
                    model.useQqOfficialService(); state.endpoint = ""; state.advanced = false
                }
                AuraTextField(state.endpoint, { state.endpoint = it }, label = tr("qq_api_address", "QQ音乐 API 服务地址（可选）"), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                AuraTextField(state.uin, { state.uin = it.filter(Char::isDigit).take(12) }, label = tr("qq_number", "QQ 号（用于读取歌单）"), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                AuraTextField(state.cookie, { state.cookie = it }, label = tr("qq_cookie", "y.qq.com Cookie（可选，用于 VIP 歌曲）"), singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                GlassDialogButton({ model.configureQq(state.endpoint, state.uin, state.cookie) }, Modifier.fillMaxWidth(),
                    enabled = state.endpoint.isNotBlank() && !model.qqBusy,
                    colors = ButtonDefaults.buttonColorsPrimary()) { Text(tr("save_address", "保存服务地址")) }
                Preference(tr("api_project", "查看 API 开源项目与部署说明")) { openUrl(context, "https://github.com/jsososo/QQMusicApi") }
            }
        }
    }
    if (model.qqMessage.isNotBlank()) item(key = "qq_message") {
        Text(model.qqMessage, color = MiuixTheme.colorScheme.primary, modifier = Modifier.padding(16.dp))
    }
}

@Composable
fun LoginPage(model: AuraViewModel, padding: PaddingValues, open: (String) -> Unit) {
    val context = LocalContext.current
    val state = rememberNeteaseCloudSectionState(model)
    val screenEditor=rememberStudio()
    StudioColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        studioList(screenEditor,"settings.cloud.1") {
        neteaseCloudItems(model, context, state, open, includeCachePreference = true)
        }
    }
}

/** QQ Music secondary page: mirrors NetEase LoginPage with official WebView login and optional self-hosted QQMusicApi. */
@Composable
fun QqMusicPage(model: AuraViewModel, padding: PaddingValues, open: (String) -> Unit) {
    val context = LocalContext.current
    val state = rememberQqCloudSectionState(model)
    val screenEditor=rememberStudio()
    StudioColumn(pageContentModifier(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        studioList(screenEditor,"settings.cloud.2") {
        qqCloudItems(model, context, state, open)
        }
    }
}

internal fun resolveQqAvatar(userId: Long, avatar: String): String =
    avatar.ifBlank { if (userId > 0L) "https://q.qlogo.cn/g?b=qq&nk=$userId&s=640" else "" }

internal fun qqAccountAvatar(account: CloudAccount?): String =
    account?.let { resolveQqAvatar(it.userId, it.avatar) }.orEmpty()

fun openUrl(context: android.content.Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}


@Composable
internal fun DiscoverySettingsPage(model:AuraViewModel, padding:PaddingValues, open:(String)->Unit) {
    val chooseMotion = LocalWallpaperPicker.current ?: rememberMotionPicker(model)
    val discoveryEditor=rememberStudio()
    SettingsSections(discoveryEditor,"settings.discovery",padding) {
        item("home_profile") {
            SettingsHighlightItem("home_profile") {
                Group("首页资料 · 全部平台与本地") {
                    HomeProfilePreferences(model)
                }
            }
        }
        item("shared_home_banner") {
            Group("通用首页横幅") {
                val shared = model.settings.value.sharedHomeBanner
                SettingRows("DiscoverySettingsPage.通用首页横幅") {
                    field("label_18b58cb3c", "所有首页共用横幅") { rowTitle ->
                        SettingsHighlightItem("shared_home_banner") {
                            SwitchPreference(rowTitle, "共用样式、图片、高度和背景，保留各平台资料。关闭后可在本地和各平台设置中单独调整。", shared) { enabled ->
                                model.updateSettings { it.copy(sharedHomeBanner = enabled) }
                            }
                        }
                    }
                }
                if (shared) HomeBannerSettings(model, HomeBannerTarget.LOCAL)
                else {
                    var picking by remember { mutableStateOf(false) }
                    var extraTarget by remember { mutableStateOf<HomeBannerTarget?>(null) }
                    Preference("更改各个平台首页","分别设置横幅与背景"){picking=true}
                    extraTarget?.let { page ->
                        CompactActionPanel(true,{extraTarget=null},if(page==HomeBannerTarget.MIXED)"自由组合 · 首页横幅" else "工坊音源 · 首页横幅",true) {
                            HomeBannerSettings(model,page)
                        }
                    }
                    if(picking)CompactActionPanel(true,{picking=false},"更改各个平台首页",true){
                        Preference("自由组合"){picking=false;extraTarget=HomeBannerTarget.MIXED}
                        Preference("本地"){picking=false;open("local_settings")}
                        Preference("工坊音源","应用到各工坊音源首页"){picking=false;extraTarget=HomeBannerTarget.WORKSHOP}
                        model.settings.value.activePlatforms.forEach { id->
                            Preference(sourceLabel(id)){picking=false;open(when(id){"netease"->"login";"qq"->"qq_login";else->"catalog_cloud:$id"})}
                        }
                    }
                }
            }
        }
        item("home_motion") {
            SettingsHighlightItem("home_motion") { Group("页面背景") { MotionPreferences(model, chooseMotion) } }
        }
        if (!model.cloudEnabled) return@SettingsSections
        item(key = "cloud_home_cards") {
            val value = model.settings.value
            Group(tr("cloud_home_cards", "首页与音乐卡片")) {
                val workshop by model.app.workshop.state.collectAsState()
                val enabledWorkshopSources = workshop.standaloneSources
                val lang = I18n.language
                val dynamicHomeSources = homeContentSources.filterNot { it in value.disabledPlatforms } + enabledWorkshopSources.map { "workshop:${it.manifest.id}" }
                val dynamicHomeLabels = listOf("自由组合", tr("home_content_local", "本地")) + value.activePlatforms.map(::sourceLabel) + enabledWorkshopSources.map { it.catalogLabel(lang) }
                SettingRows("DiscoverySettingsPage.cloud_home_cards") {
                    if (!value.linkHomeCloud) field("home_content",tr("home_content","首页内容")) { rowTitle ->
                        GlassDropdownPreference(
                            rowTitle,
                            dynamicHomeLabels,
                            dynamicHomeSources.indexOf(value.homeContent).coerceAtLeast(0),
                            backdrop = LocalToolbarBackdrop.current,
                        ) { index ->
                            model.updateSettings { it.copy(homeContent=dynamicHomeSources[index]) }
                        }
                    }
                    if (value.homeContent == btm.m.auraplayer.data.MIX || value.cloudSource == btm.m.auraplayer.data.MIX) {
                        (listOf("local") + value.activePlatforms).distinct().forEach { id ->
                            field("mix.$id", sourceLabel(id)) { rowTitle ->
                                MixPlatformSwitch(model, id, rowTitle, id in value.mixSources)
                            }
                        }
                    }
                    field("label_fc40b6a4e", "紧凑音乐卡片") { rowTitle ->
                        SwitchPreference(rowTitle, "首页使用较小的横幅封面，为下方歌曲留出空间。", value.compactSpotlight, true) { enabled ->
                            model.updateSettings { it.copy(compactSpotlight = enabled) }
                        }
                    }
                    field("label_ccb701f0c", "轻触卡片封面播放") { rowTitle ->
                        SwitchPreference(rowTitle, "点击首页音乐卡片的封面直接播放，点击标题仍可查看详情。", value.tapSpotlightToPlay, true) { enabled ->
                            model.updateSettings { it.copy(tapSpotlightToPlay = enabled) }
                        }
                    }
                }
            }
        }
        item(key = "cloud_taste") {
            val value = model.settings.value
            Group(tr("cloud_taste", "本机推荐与排序")) {
                SettingRows("DiscoverySettingsPage.cloud_taste") {
                    field("label_149cec5e8", "本机个性化推荐") { rowTitle ->
                        SwitchPreference(rowTitle, "根据收听记录、本地与已同步的云端收藏、兴趣标记推荐歌曲。未开启首页排序时，单独显示「本机推荐」。", value.localTaste, true) { enabled ->
                            model.updateSettings { it.copy(localTaste = enabled, localReorder = enabled && it.localReorder) }
                        }
                    }
                    if (value.localTaste) field("taste_order","本机优化首页顺序") { rowTitle ->
                        SwitchPreference(rowTitle, "将本机推荐合并至各平台的个性化栏目和跨平台精选，不再单独展示。每日推荐、榜单和已开始的队列不变。", value.localReorder, true) { enabled ->
                            model.updateSettings { it.copy(localReorder = enabled) }
                        }
                    }
                }
            }
        }

        item("discovery_layout") {
            Group("首页栏目排序") {
                SettingRows("discovery.platforms") {
                    for (id in model.settings.value.activePlatforms.filter { it in btm.m.auraplayer.data.nativeSources }) {
                        field(id, sourceLabel(id)) { rowTitle ->
                            Preference(rowTitle) { open("home_order:$id") }
                        }
                    }
                }
            }
        }
        if ("qishui" in model.settings.value.activePlatforms) item("discovery_soda") {
            val account=model.catalogAccount("qishui")
            Group("汽水音乐 · 听歌模式") {
                SwitchPreference("每次进入时刷新推荐", "点选听歌模式时获取新一批，访客仅重新排序",
                    account.refreshSodaModes, true, account::changeSodaRefresh)
            }
        }
    }
}

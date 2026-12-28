package btm.m.auraplayer.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

internal val homeContentSources = listOf(MIX, "local") + nativeSources

internal fun normalizeCloudDisplay(raw: String?): String = canonicalSource(raw)?.takeIf {
    it in nativeSources || it == MIX || (it.startsWith("workshop:") && it.length > "workshop:".length)
} ?: MIX

internal fun normalizeHomeContent(value: String?) = when {
    value == MIX -> MIX
    value == SODA_LEGACY_SOURCE -> QS
    value == "cloud" || value == "netease" -> "netease"
    value != null && value in nativeSources -> value
    value != null && value.startsWith("workshop:") && value.length > "workshop:".length -> value
    else -> "local"
}

// A catalog shortcut is a temporary scope, not a settings edit.
internal fun Appearance.catalogSearchOverride(provider: String?): String? =
    provider?.takeIf {
        it in catalogSources && it in activePlatforms &&
            SearchContentScope.CLOUD in search.effectiveSources(cloudDisabled)
    }

internal fun Appearance.searchCategoryFor(category: SearchCategory, cloud: Boolean, source: String): SearchCategory {
    val scope = if (cloud) SearchContentScope.CLOUD else SearchContentScope.LOCAL
    val offered = search.categories(scope, source, activePlatforms)
    return category.takeIf { it in offered } ?: offered.firstOrNull() ?: SearchCategory.ALL
}

// Normalize both pages in a single preference transaction. Never change search,
 // mix membership, account state or the currently playing queue.
internal fun Appearance.alignPlatforms(before: Appearance?): Appearance {
    if (!linkHomeCloud) return this
    val home = normalizeHomeContent(homeContent)
    val cloud = normalizeCloudDisplay(cloudSource)
    val target = when {
        before == null || !before.linkHomeCloud -> if (home == "local") cloud else home
        home != before.homeContent -> if (home == "local") MIX else home
        else -> cloud
    }.takeUnless { it in disabledPlatforms } ?: MIX
    return if (homeContent == target && cloudSource == target) this
        else copy(homeContent = target, cloudSource = target)
}

internal val NAVIGATION_OFFSET_DP_RANGE = -64..96
internal val UI_SCALE_PERCENT_HUNDREDTHS_RANGE = 4_000..20_000
internal const val DEFAULT_UI_SCALE_PERCENT = 100
internal val LOCAL_BANNER_HEIGHT_DP_RANGE = 80..360
internal val HOME_BACKGROUND_BLUR_DP_RANGE = 8..120
internal val HOME_SIDEBAR_WIDTH_PERCENT_RANGE = 76..92
internal val HOME_SIDEBAR_CORNER_DP_RANGE = 0..48
internal val HOME_SIDEBAR_BLUR_OFFSET_RANGE = -64..72
internal val HOME_SIDEBAR_TOP_SONG_LIMITS = listOf(3, 6, 10)
internal val HOME_SIDEBAR_TOP_ALBUM_LIMITS = listOf(2, 4, 6)
internal val SEARCH_DEBOUNCE_MS_RANGE = 100..800
internal val SEARCH_HISTORY_LIMITS = listOf(5, 10, 15, 20)
internal val SEARCH_BACKGROUND_PERCENT_RANGE = -100..100
internal val SEARCH_BACKGROUND_DARKEN_PERCENT_RANGE = 0..100

enum class SearchMaterial(
    val key: String,
    val glassMaterial: AppGlassMaterial?,
) {
    FOLLOW_GLOBAL("follow_global", null),
    HYPER_GLASS("hyper_glass", AppGlassMaterial.HYPER_GLASS),
    LIQUID_GLASS("liquid_glass", AppGlassMaterial.GLASS),
    SOLID("solid", AppGlassMaterial.GLASS);

    companion object {
        fun fromKey(key: String?): SearchMaterial = entries.firstOrNull { it.key == key } ?: FOLLOW_GLOBAL
    }
}

enum class SearchContentScope(val key: String) {
    LOCAL("local"),
    CLOUD("cloud");

    companion object {
        val ALL_SET: Set<SearchContentScope> = entries.toSet()
        fun fromKey(raw: String?): SearchContentScope? = entries.firstOrNull { it.key == raw }
    }
}

enum class LocalSearchField(val key: String) {
    TITLE("title"),
    ARTIST("artist"),
    ALBUM("album"),
    FILENAME("filename");

    companion object {
        val DEFAULT_SET: Set<LocalSearchField> = setOf(TITLE, ARTIST, ALBUM)
        fun fromKey(raw: String?): LocalSearchField? = entries.firstOrNull { it.key == raw }
    }
}

data class SearchSettingsConfig(
    val sources: Set<SearchContentScope> = SearchContentScope.ALL_SET,
    val defaultScope: SearchContentScope = SearchContentScope.LOCAL,
    val showCategoryTabs: Boolean = true,
    val defaultCategory: SearchCategory = SearchCategory.ALL,
    val localFields: Set<LocalSearchField> = LocalSearchField.DEFAULT_SET,
    val multiKeyword: Boolean = true,
    val ignoreCase: Boolean = true,
    val prioritizeTitleMatch: Boolean = true,
    val autoFocusKeyboard: Boolean = true,
    val restoreSearchOnBack: Boolean = false,
    val rememberQuery: Boolean = true,
    val rememberFilters: Boolean = false,
    val historyEnabled: Boolean = true,
    val historyLimit: Int = 10,
    val debounceMs: Int = 300,
    val closeOnPlay: Boolean = false,
    val showResultMore: Boolean = true,
    val material: SearchMaterial = SearchMaterial.FOLLOW_GLOBAL,
    val fullScreenBlurPercent: Int = 0,
    val fullScreenOpacityPercent: Int = 0,
    val fullScreenDarkenPercent: Int = 0,
    val searchLyrics: Boolean = true,
) {

    internal fun categories(scope: SearchContentScope, cloudSource: String, active: List<String> = nativeSources): List<SearchCategory> {
        if (scope == SearchContentScope.CLOUD && cloudSource == MIX) {
            val supported = active.filter { it in nativeSources }.flatMap { categories(scope, it) }.toSet()
            return SearchCategory.entries.filter { it == SearchCategory.ALL || it in supported }
        }
        if (scope == SearchContentScope.CLOUD && cloudSource in catalogSources) return buildList {
            add(SearchCategory.ALL)
            add(SearchCategory.SONG)
            add(SearchCategory.ARTIST)
            add(SearchCategory.ALBUM)
            add(SearchCategory.PLAYLIST)
            if (cloudSource != QS && cloudSource != BD) add(SearchCategory.MV)
        }
        val netease = scope == SearchContentScope.CLOUD && cloudSource == "netease"
        return SearchCategory.entries.filter { category ->
            when (category) {
                SearchCategory.LYRICS -> searchLyrics
                SearchCategory.VOICE, SearchCategory.BLOG -> netease
                SearchCategory.MV -> scope == SearchContentScope.CLOUD
                else -> true
            }
        }
    }

    fun effectiveSources(cloudDisabled: Boolean): Set<SearchContentScope> =
        if (cloudDisabled) setOf(SearchContentScope.LOCAL)
        else sources.ifEmpty { setOf(SearchContentScope.LOCAL) }

    fun effectiveDefaultScope(cloudDisabled: Boolean): SearchContentScope {
        val allowed = effectiveSources(cloudDisabled)
        return if (defaultScope in allowed) defaultScope else allowed.first()
    }

    fun normalized(): SearchSettingsConfig {
        val safeSources = sources.ifEmpty { setOf(SearchContentScope.LOCAL) }
        val safeDefault = if (defaultScope in safeSources) defaultScope else safeSources.first()
        val safeFields = localFields.ifEmpty { setOf(LocalSearchField.TITLE) }
        val safeDebounce = ((debounceMs.coerceIn(SEARCH_DEBOUNCE_MS_RANGE) + 25) / 50) * 50
        val safeHistoryLimit = if (historyLimit in SEARCH_HISTORY_LIMITS) historyLimit else 10
        return copy(
            sources = safeSources,
            defaultScope = safeDefault,
            localFields = safeFields,
            historyLimit = safeHistoryLimit,
            debounceMs = safeDebounce.coerceIn(SEARCH_DEBOUNCE_MS_RANGE),
            fullScreenBlurPercent = fullScreenBlurPercent.coerceIn(SEARCH_BACKGROUND_PERCENT_RANGE),
            fullScreenOpacityPercent = fullScreenOpacityPercent.coerceIn(SEARCH_BACKGROUND_PERCENT_RANGE),
            fullScreenDarkenPercent = fullScreenDarkenPercent.coerceIn(SEARCH_BACKGROUND_DARKEN_PERCENT_RANGE),
        )
    }
}

enum class SidebarSwipeGesture(val key: String) {
    DISABLED("disabled"),
    LEFT("left"),
    RIGHT("right"),
    BOTH("both");

    companion object {
        fun fromKey(raw: String?): SidebarSwipeGesture = entries.firstOrNull { it.key == raw } ?: DISABLED
    }
}

data class HomeSidebarConfig(
    val enabled: Boolean = true,
    val sources: Set<ListeningSource> = ListeningSource.ALL_SET,
    val defaultPeriod: ArchivePeriod = ArchivePeriod.WEEK,
    val swipeGesture: SidebarSwipeGesture = SidebarSwipeGesture.DISABLED,
    val showHeaderButton: Boolean = true,
    val showDurationCard: Boolean = true,
    val showHeatmap: Boolean = true,
    val showTopSongs: Boolean = true,
    val topSongsLimit: Int = 6,
    val showTopAlbums: Boolean = true,
    val topAlbumsLimit: Int = 4,
    val widthPercent: Int = 86,
    val followScreenCorner: Boolean = true,
    val cornerRadiusDp: Int = 28,
    val showBorder: Boolean = true,
    val sidebarBlurOffset: Int = 0,
    val backdropBlur: Boolean = true,
    val fullScreenBlurOffset: Int = 0,
) {
    fun normalized(): HomeSidebarConfig = copy(
        sources = sources.ifEmpty { setOf(ListeningSource.LOCAL) },
        topSongsLimit = if (topSongsLimit in HOME_SIDEBAR_TOP_SONG_LIMITS) topSongsLimit else 6,
        topAlbumsLimit = if (topAlbumsLimit in HOME_SIDEBAR_TOP_ALBUM_LIMITS) topAlbumsLimit else 4,
        widthPercent = widthPercent.coerceIn(HOME_SIDEBAR_WIDTH_PERCENT_RANGE),
        cornerRadiusDp = cornerRadiusDp.coerceIn(HOME_SIDEBAR_CORNER_DP_RANGE),
        sidebarBlurOffset = sidebarBlurOffset.coerceIn(HOME_SIDEBAR_BLUR_OFFSET_RANGE),
        fullScreenBlurOffset = fullScreenBlurOffset.coerceIn(HOME_SIDEBAR_BLUR_OFFSET_RANGE),
    )
}

enum class LocalBannerStyle {
    NONE,
    ROUNDED_CARD,
    IMMERSIVE,
    IMMERSIVE_GLASS,
    GLASS_POSTER,
    AURORA_AMBIENT,
}

internal fun LocalBannerStyle.playsMotion(dynamic:Boolean, mode:BannerMotionPlayMode) =
    this!=LocalBannerStyle.NONE && dynamic && mode!=BannerMotionPlayMode.OFF

enum class HomeBackgroundStyle {
    DEFAULT,
    COLOR,
    COLOR_BLUR,
}

enum class ColorExtractionMode(val prefValue: String) {
    OFF("off"),
    OKLAB("oklab"),
    MONET("monet");

    companion object {
        fun fromPref(raw: String?, legacyMonet: Boolean = false): ColorExtractionMode = when (raw) {
            "off" -> OFF
            "oklab" -> OKLAB
            "monet" -> MONET
            else -> if (legacyMonet) MONET else OFF
        }
    }
}

enum class BannerMotionPlayMode {
    OFF,
    ONCE,
    REVERSE,
    LOOP,
}

enum class HomeBannerTarget(val imagePrefix: String) {
    LOCAL("banner"),
    NETEASE("netease-banner"),
    QQ("qq-banner"),
    KUGOU("kugou-banner"),
    SODA("soda-banner"),
    KUGOU_MUSIC("kugou-music-banner"),
    BODIAN("bodian-banner"),
    KUWO("kuwo-banner"),
    MIXED("mixed-banner"),
    WORKSHOP("workshop-banner");

    companion object {
        internal val additional = setOf(KUGOU_MUSIC, BODIAN, KUWO, MIXED, WORKSHOP)
        internal fun fromPage(id:String) = when(id) {
            "netease" -> NETEASE
            "qq" -> QQ
            KG -> KUGOU
            KG_APP -> KUGOU_MUSIC
            QS -> SODA
            KW -> KUWO
            BD -> BODIAN
            MIX -> MIXED
            else -> if (id.startsWith("workshop:")) WORKSHOP else LOCAL
        }
    }
}

enum class HomeSectionTarget {
    NETEASE,
    QQ,
    KUGOU,
    SODA,
    BODIAN,
    KUWO,
}

internal val NETEASE_HOME_SECTION_IDS = listOf(
    "daily_radar",
    "singles",
    "recent",
    "recommend",
    "charts",
    "banners",
    "follow",
    "discover_albums",
)

internal val QQ_HOME_SECTION_IDS = listOf(
    "daily_radar",
    "singles",
    "recent",
    "playlists",
    "charts",
    "discover_albums",
)

internal fun defaultHomeSectionOrder(target: HomeSectionTarget): List<String> = when (target) {
    HomeSectionTarget.NETEASE -> NETEASE_HOME_SECTION_IDS
    HomeSectionTarget.QQ -> QQ_HOME_SECTION_IDS
    HomeSectionTarget.BODIAN -> listOf("spotlight", "suggestions", "local-edition", "singles", "channels", "charts")
    HomeSectionTarget.KUWO -> listOf("spotlight", "suggestions", "kuwo-playlists", "local-edition", "singles", "channels", "charts", "recent")
    HomeSectionTarget.KUGOU -> listOf("daily_radar", "singles", "playlists", "charts", "recent")
    HomeSectionTarget.SODA -> listOf("daily_radar", "singles", "charts", "recent", "recommend")
}

data class HomeSectionLayoutConfig(
    val order: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
) {
    fun normalized(target: HomeSectionTarget): HomeSectionLayoutConfig {
        val defaults = defaultHomeSectionOrder(target)
        val valid = defaults.toSet()
        val seen = LinkedHashSet<String>(defaults.size)
        if (target == HomeSectionTarget.QQ && "daily_radar" !in order) seen.add("daily_radar")
        order.forEach { if (it in valid) seen.add(it) }
        defaults.forEach { seen.add(it) }
        val normalizedHidden = hidden.filterTo(LinkedHashSet()) { it in valid }
        val visibleOrder = seen.filter { it !in normalizedHidden }
        val hiddenOrder = seen.filter { it in normalizedHidden }
        return HomeSectionLayoutConfig(
            order = visibleOrder + hiddenOrder,
            hidden = normalizedHidden,
        )
    }
}

data class HomeBannerConfig(
    val style: LocalBannerStyle = LocalBannerStyle.NONE,
    val imagePath: String = "",
    val motionPlayMode: BannerMotionPlayMode = BannerMotionPlayMode.LOOP,
    val styleConfigs: Map<LocalBannerStyle, LocalBannerStyleConfig> = emptyMap(),
    val followTarget: HomeBannerTarget? = null,
) {
    fun styleConfig(targetStyle: LocalBannerStyle = style): LocalBannerStyleConfig =
        (styleConfigs[targetStyle] ?: defaultLocalBannerStyleConfig(targetStyle)).normalized()

    fun withStyleConfig(
        targetStyle: LocalBannerStyle = style,
        transform: (LocalBannerStyleConfig) -> LocalBannerStyleConfig,
    ): HomeBannerConfig {
        val updated = transform(styleConfig(targetStyle)).normalized()
        return copy(styleConfigs = styleConfigs + (targetStyle to updated))
    }
}

data class LocalBannerStyleConfig(
    val heightDp: Int = 180,
    val glassRefraction: Int = 100,
    val glassBlur: Int = 100,
    val glassOpacity: Int = 100,
    val glassHighlight: Int = 100,
    val glassCorner: Int = 0,
    val glassDispersion: Boolean = true,
    val backgroundStyle: HomeBackgroundStyle = HomeBackgroundStyle.DEFAULT,
    val backgroundBlurDp: Int = 36,
) {
    fun normalized(): LocalBannerStyleConfig = copy(
        heightDp = heightDp.coerceIn(LOCAL_BANNER_HEIGHT_DP_RANGE),
        glassRefraction = glassRefraction.coerceIn(0, 200),
        glassBlur = glassBlur.coerceIn(0, 300),
        glassOpacity = glassOpacity.coerceIn(0, 250),
        glassHighlight = glassHighlight.coerceIn(0, 200),
        glassCorner = glassCorner.coerceIn(-64, 96),
        backgroundBlurDp = backgroundBlurDp.coerceIn(HOME_BACKGROUND_BLUR_DP_RANGE),
    )
}

internal fun defaultLocalBannerHeightDp(style: LocalBannerStyle): Int = when (style) {
    LocalBannerStyle.NONE -> LOCAL_BANNER_HEIGHT_DP_RANGE.first
    LocalBannerStyle.ROUNDED_CARD -> 180
    LocalBannerStyle.IMMERSIVE -> 210
    LocalBannerStyle.IMMERSIVE_GLASS -> 220
    LocalBannerStyle.GLASS_POSTER -> 206
    LocalBannerStyle.AURORA_AMBIENT -> 96
}

internal fun defaultLocalBannerStyleConfig(style: LocalBannerStyle): LocalBannerStyleConfig =
    LocalBannerStyleConfig(heightDp = defaultLocalBannerHeightDp(style)).normalized()

enum class AppGlassMaterial(val preferenceValue: String) {
    GLASS("glass"),
    HYPER_GLASS("hyper_glass"),
    SOFT_GLASS("soft_glass");

    companion object {
        fun fromPreference(value: String?): AppGlassMaterial =
            entries.firstOrNull { it.preferenceValue == value } ?: GLASS
    }
}

enum class LiquidGlassVersion(val number: Int) {
    V26(26),
    V27(27);

    companion object {
        fun fromPreference(value: Int): LiquidGlassVersion = entries.firstOrNull { it.number == value } ?: V26
    }
}

enum class LauncherIconMode(val preferenceValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    APP("app");

    fun usesDarkIcon(systemDark: Boolean, theme: String = "system"): Boolean =
        this == DARK || (this == SYSTEM && systemDark) ||
            (this == APP && when(theme) { "dark" -> true; "light" -> false; else -> systemDark })

    companion object {
        fun fromPreference(value: String?): LauncherIconMode =
            entries.firstOrNull { it.preferenceValue == value } ?: SYSTEM
    }
}

enum class SettingsIconFamily(val preferenceValue: String) {
    HYPER_OS("hyper_os"),
    IOS("ios");

    companion object {
        fun fromPreference(value: String?): SettingsIconFamily =
            entries.firstOrNull { it.preferenceValue == value } ?: HYPER_OS
    }
}

enum class SettingsIconStyle(val preferenceValue: String) {
    NONE("none"),
    ELEMENT("element"),
    ROUNDED("rounded"),
    CIRCLE("circle"),
    HOLLOW("hollow");

    companion object {
        fun fromPreference(value: String?): SettingsIconStyle =
            entries.firstOrNull { it.preferenceValue == value } ?: ROUNDED
    }
}

enum class UiScalePreset(val percent: Int?) {
    PERCENT_50(50),
    PERCENT_75(75),
    PERCENT_100(DEFAULT_UI_SCALE_PERCENT),
    PERCENT_125(125),
    PERCENT_150(150),
    CUSTOM(null);

    companion object {
        fun fromPreference(value: String?): UiScalePreset =
            entries.firstOrNull { it.name == value } ?: PERCENT_100
    }
}

enum class BottomNavigationTab(val key: String) {
    HOME("home"),
    CLOUD("cloud"),
    LOCAL("local");

    companion object {
        val defaults = entries.toSet()
    }
}

data class Appearance(
    val navigation: String = "hyper_os_floating",
    val appGlassMaterial: AppGlassMaterial = AppGlassMaterial.GLASS,
    val liquidGlassVersion: LiquidGlassVersion = LiquidGlassVersion.V26,
    val settingsIconFamily: SettingsIconFamily = SettingsIconFamily.HYPER_OS,
    val settingsIconStyle: SettingsIconStyle = SettingsIconStyle.ROUNDED,
    val hapticStrength: HapticStrength = HapticStrength.DEFAULT,
    val customHapticStrengthTenths: Int = DEFAULT_HAPTIC_STRENGTH_TENTHS,
    val navigationOffsetDp: Int = 0,
    val uiScalePreset: UiScalePreset = UiScalePreset.PERCENT_100,
    val customUiScalePercentHundredths: Int = DEFAULT_UI_SCALE_PERCENT * 100,
    val labels: String = "icon_and_text",
    val predictive: Boolean = true,
    val maxBackProgress: Float = .9f,
    val theme: String = "system",
    val iconStyle: IconStyle = IconStyle.Classic,
    val launcherIconMode: LauncherIconMode = LauncherIconMode.SYSTEM,
    val uiStyle: String = "hyper",
    val colorExtractionMode: ColorExtractionMode = ColorExtractionMode.OFF,
    val color: String = "system",
    val customColor: Int = 0xFF7962D9.toInt(),
    val palette: Int = 0,
    val colorSpec: Int = 0,
    val language: String = "zh",
    val homeContent: String = "local",
    val linkHomeCloud: Boolean = false,
    val whitelist: Boolean = false,
    val durationFilter: Boolean = false,
    val minimumSeconds: Int = 0,
    /** Off by default: only common streaming formats are scanned; complex containers need opt-in. */
    val scanComplexFormats: Boolean = false,
    val blacklist: Set<String> = emptySet(),
    val filenameBlockRules: FilenameBlockRules = FilenameBlockRules(),
    val disableAdvancedMaterial: Boolean = true,
    val powerMode: PowerMode = PowerMode.AUTO,
    val pageMotions: List<String> = List(HomeMotion.extraPages.size) { "" },
    val globalMotion: String = "",
    val introMotion: String = "",
    val introEnabled: Boolean = false,
    val introMatchIcon: Boolean = false,
    val introStyle: Int = 0,
    val introDurationsMs: List<Int> = IntroTiming.defaults(),
    val uiFace: String = "",
    val lyricFace: String = "",
    val uiFile: String = "",
    val lyricFile: String = "",
    val motionKey: String = "",
    val motionEnabled: Boolean = false,
    val motionStrength: Int = 30,
    val pageStrength: List<Int> = List(HomeMotion.pageSlots.size) { 30 },
    val motionHeightPercent: Int = 100,
    val sharedHomeBanner: Boolean = true,
    val showLibraryShortcuts: Boolean = true,
    val libraryMask: Int = 15,
    val playerHandle: Boolean = true,
    val adaptIrregularCovers: Boolean = false,
    val hdrHighlights: Boolean = false,
    val hdrCoverArt: Boolean = false,
    val hdrControlPeakGain: Float = DEFAULT_HDR_PEAK_GAIN,
    /** The previous two-provider choice migrates to the unified library. */
    val cloudSource: String = MIX,
    val disabledPlatforms:Set<String> = emptySet(),
    val mixSources: Set<String> = (nativeSources + "local").toSet(),
    /** Cloud search provider, independent of the providers displayed in the Cloud tab. */
    val cloudSearchSource: String = "netease",
    /** Pure local player mode: hides and disables every cloud feature. */
    val cloudDisabled: Boolean = false,
    val heartbeatEnabled: Boolean = true,
    val neteaseScrobbleEnabled: Boolean = true,
    val neteaseShowVipBadge: Boolean = false,
    val neteaseShowCloudUpload: Boolean = false,
    /** 可选：本机操作同时写入网易云云端（默认关闭，关闭时仅改本机）。 */
    val neteaseCloudWriteEnabled: Boolean = false,
    /** 可选：本机操作同时写入 QQ 音乐云端（默认关闭，关闭时仅改本机）。 */
    val qqCloudWriteEnabled: Boolean = false,
    /** 可选：各平台播放记录回传（默认关闭；关闭时仅记录本机）。 */
    val qqScrobbleEnabled: Boolean = false,
    val kugouScrobbleEnabled: Boolean = false,
    val kugouAppScrobbleEnabled: Boolean = false,
    val kuwoScrobbleEnabled: Boolean = false,
    val bodianScrobbleEnabled: Boolean = false,
    val sodaScrobbleEnabled: Boolean = false,
    /** 可选：目录平台红心回传（默认关闭）。 */
    val kugouCloudWriteEnabled: Boolean = false,
    val kugouAppCloudWriteEnabled: Boolean = false,
    val kuwoCloudWriteEnabled: Boolean = false,
    val bodianCloudWriteEnabled: Boolean = false,
    val sodaCloudWriteEnabled: Boolean = false,
    val qqShowVipBadge: Boolean = false,
    val catalogVipBadges: Set<String> = emptySet(),
    val askSourceQuality: Boolean = true,
    val showPlaybackHints: Boolean = true,
    val localTaste: Boolean = false,
    val localReorder: Boolean = false,
    val mvDefaultQuality: String = "auto",
    val mvWifiOnly: Boolean = false,
    val mvAutoLandscape: Boolean = false,
    val compactSpotlight: Boolean = false,
    val tapSpotlightToPlay: Boolean = false,
    val cloudShowVipLevel: Boolean = true,
    val commentsEnabled: Boolean = false,
    val commentsDefaultSort: String = "hot",
    val localAvatarPath: String = "",
    val localUserName: String = "",
    val localHomeSignature: String = "",
    val localBannerStyle: LocalBannerStyle = LocalBannerStyle.NONE,
    val localBannerPath: String = "",
    val localBannerMotionPlayMode: BannerMotionPlayMode = BannerMotionPlayMode.LOOP,
    val localBannerGlassRefraction: Int = 100,
    val localBannerGlassBlur: Int = 100,
    val localBannerGlassOpacity: Int = 100,
    val localBannerGlassHighlight: Int = 100,
    val localBannerGlassCorner: Int = 0,
    val localBannerGlassDispersion: Boolean = true,
    val localBannerStyleConfigs: Map<LocalBannerStyle, LocalBannerStyleConfig> = emptyMap(),
    val localBannerFollowTarget: HomeBannerTarget? = null,
    val neteaseBannerConfig: HomeBannerConfig = HomeBannerConfig(),
    val qqBannerConfig: HomeBannerConfig = HomeBannerConfig(),
    val sodaBannerConfig: HomeBannerConfig = HomeBannerConfig(followTarget = HomeBannerTarget.NETEASE),
    val sodaHomeLayout: HomeSectionLayoutConfig? = null,
    val kugouBannerConfig: HomeBannerConfig = HomeBannerConfig(followTarget = HomeBannerTarget.QQ),
    val additionalBanners: Map<HomeBannerTarget, HomeBannerConfig> = emptyMap(),
    val kugouHomeLayout: HomeSectionLayoutConfig? = null,
    val kuwoHomeLayout: HomeSectionLayoutConfig? = null,
    val bodianHomeLayout: HomeSectionLayoutConfig? = null,
    val neteaseHomeLayout: HomeSectionLayoutConfig = HomeSectionLayoutConfig().normalized(HomeSectionTarget.NETEASE),
    val qqHomeLayout: HomeSectionLayoutConfig = HomeSectionLayoutConfig().normalized(HomeSectionTarget.QQ),
    val homeSidebar: HomeSidebarConfig = HomeSidebarConfig(),
    val search: SearchSettingsConfig = SearchSettingsConfig(),
    val bottomNavigationTabs: Set<BottomNavigationTab> = BottomNavigationTab.defaults,
) {
    val monet: Boolean get() = colorExtractionMode == ColorExtractionMode.MONET
    val isOklabColor: Boolean get() = colorExtractionMode == ColorExtractionMode.OKLAB
    val dynamicColorEnabled: Boolean get() = colorExtractionMode != ColorExtractionMode.OFF
    internal val hdrCoverArtEnabled: Boolean get() = hdrHighlights && hdrCoverArt
    internal val uiScale: Float get() = uiScalePreset.percent?.let { it / 100f }
        ?: (customUiScalePercentHundredths / 10_000f)

    fun visibleBottomNavigationTabs(): List<BottomNavigationTab> = BottomNavigationTab.entries.filter { tab ->
        tab in bottomNavigationTabs && !(cloudDisabled && tab == BottomNavigationTab.CLOUD)
    }.ifEmpty { listOf(BottomNavigationTab.HOME) }

    fun bannerStyleConfig(style: LocalBannerStyle): LocalBannerStyleConfig =
        (localBannerStyleConfigs[style] ?: defaultLocalBannerStyleConfig(style)).normalized()

    fun withBannerStyleConfig(
        style: LocalBannerStyle,
        transform: (LocalBannerStyleConfig) -> LocalBannerStyleConfig,
    ): Appearance {
        val updated = transform(bannerStyleConfig(style)).normalized()
        return copy(localBannerStyleConfigs = localBannerStyleConfigs + (style to updated))
    }

    // Until a page is customized, preserve the banner it displayed before it had its own editor.
    internal fun mixBannerParent() = when {
        "netease" in mixSources || BD in mixSources -> HomeBannerTarget.NETEASE
        "qq" in mixSources || KG in mixSources || KG_APP in mixSources || KW in mixSources -> HomeBannerTarget.QQ
        QS in mixSources -> HomeBannerTarget.NETEASE
        else -> HomeBannerTarget.LOCAL
    }

    fun bannerConfig(target: HomeBannerTarget): HomeBannerConfig = when (target) {
        HomeBannerTarget.LOCAL -> HomeBannerConfig(
            style = localBannerStyle,
            imagePath = localBannerPath,
            motionPlayMode = localBannerMotionPlayMode,
            styleConfigs = localBannerStyleConfigs,
            followTarget = localBannerFollowTarget,
        )

        HomeBannerTarget.NETEASE -> neteaseBannerConfig
        HomeBannerTarget.QQ -> qqBannerConfig
        HomeBannerTarget.SODA -> sodaBannerConfig
        HomeBannerTarget.KUGOU -> kugouBannerConfig
        else -> additionalBanners[target] ?: HomeBannerConfig(followTarget = when (target) {
            HomeBannerTarget.KUGOU_MUSIC -> HomeBannerTarget.KUGOU
            HomeBannerTarget.KUWO -> HomeBannerTarget.QQ
            HomeBannerTarget.MIXED -> mixBannerParent()
            else -> HomeBannerTarget.NETEASE
        })
    }

    internal val activePlatforms get() = nativeSources.filterNot { it in disabledPlatforms }
    // Older saved selections can still include a disabled or removed provider.
    internal val activeMixSources get() = mixSources.filterTo(linkedSetOf()) {
        it == "local" || (!cloudDisabled && it in nativeSources && it !in disabledPlatforms)
    }
    internal fun enablePlatform(id:String, on:Boolean):Appearance {
        if (id !in nativeSources || (!on && activePlatforms == listOf(id))) return this
        val off = if(on) disabledPlatforms-id else disabledPlatforms+id
        return copy(disabledPlatforms=off, mixSources=if(on) mixSources+id else (mixSources-id).ifEmpty { setOf("local") },
            homeContent=if(homeContent in off) MIX else homeContent, cloudSource=if(cloudSource in off) MIX else cloudSource,
            cloudSearchSource=if(cloudSearchSource in off) MIX else cloudSearchSource)
    }
    internal fun migrateSharedBanner():Appearance {
        if(localBannerStyle!=LocalBannerStyle.NONE || localBannerFollowTarget!=null || localBannerPath.isNotBlank())return this
        val preferred = when (homeContent) { KG -> HomeBannerTarget.KUGOU; QS -> HomeBannerTarget.SODA; "qq" -> HomeBannerTarget.QQ; else -> HomeBannerTarget.NETEASE }
        val visible=(listOf(preferred)+HomeBannerTarget.entries).map(::effectiveBannerConfig).firstOrNull { it.style!=LocalBannerStyle.NONE } ?: return this
        return withBannerConfig(HomeBannerTarget.LOCAL) { visible.copy(followTarget=null) }
    }
    // Share visual parameters, never substitute another platform's account.
    internal fun displayBanner(target: HomeBannerTarget) =
        effectiveBannerConfig(if (sharedHomeBanner) HomeBannerTarget.LOCAL else target)

    internal fun effectiveBannerConfig(target: HomeBannerTarget): HomeBannerConfig =
        bannerConfig(effectiveBannerTarget(target))

    internal fun effectiveBannerTarget(target: HomeBannerTarget): HomeBannerTarget =
        resolveBannerTarget(target, mutableSetOf()) ?: target

    internal fun canFollowBanner(target: HomeBannerTarget, source: HomeBannerTarget?): Boolean =
        source == null || resolveBannerTarget(source, mutableSetOf(target),checkMix=true) != null

    private fun resolveBannerTarget(
        start: HomeBannerTarget,
        visited: MutableSet<HomeBannerTarget>,
        checkMix:Boolean = false,
    ): HomeBannerTarget? {
        var current = start
        while (visited.add(current)) {
            // An untouched mix can change parent when the user changes its platform selection.
            if (checkMix && current==HomeBannerTarget.MIXED && current !in additionalBanners) {
                val parents=listOf(HomeBannerTarget.NETEASE, HomeBannerTarget.QQ, HomeBannerTarget.LOCAL)
                if (parents.any { resolveBannerTarget(it,visited.toMutableSet())==null }) return null
            }
            current = bannerConfig(current).followTarget ?: return current
        }
        return null
    }

    fun withBannerConfig(
        target: HomeBannerTarget,
        transform: (HomeBannerConfig) -> HomeBannerConfig,
    ): Appearance = when (target) {
        HomeBannerTarget.LOCAL -> {
            val next = transform(bannerConfig(HomeBannerTarget.LOCAL))
            copy(
                localBannerStyle = next.style,
                localBannerPath = next.imagePath,
                localBannerMotionPlayMode = next.motionPlayMode,
                localBannerStyleConfigs = next.styleConfigs.mapValues { (_, cfg) -> cfg.normalized() },
                localBannerFollowTarget = next.followTarget,
            )
        }
        HomeBannerTarget.NETEASE -> {
            val next = transform(neteaseBannerConfig)
            copy(neteaseBannerConfig = next.copy(styleConfigs = next.styleConfigs.mapValues { (_, cfg) -> cfg.normalized() }))
        }
        HomeBannerTarget.KUGOU -> copy(kugouBannerConfig = transform(kugouBannerConfig))
        HomeBannerTarget.SODA -> copy(sodaBannerConfig = transform(sodaBannerConfig))
        HomeBannerTarget.KUGOU_MUSIC, HomeBannerTarget.BODIAN, HomeBannerTarget.KUWO,
        HomeBannerTarget.MIXED, HomeBannerTarget.WORKSHOP -> {
            val next = transform(bannerConfig(target))
            copy(additionalBanners = additionalBanners + (target to next.copy(
                styleConfigs = next.styleConfigs.mapValues { (_, cfg) -> cfg.normalized() },
            )))
        }
        HomeBannerTarget.QQ -> {
            val next = transform(qqBannerConfig)
            copy(qqBannerConfig = next.copy(styleConfigs = next.styleConfigs.mapValues { (_, cfg) -> cfg.normalized() }))
        }
    }

    fun homeLayout(target: HomeSectionTarget): HomeSectionLayoutConfig = when (target) {
        HomeSectionTarget.NETEASE -> neteaseHomeLayout.normalized(HomeSectionTarget.NETEASE)
        HomeSectionTarget.QQ -> qqHomeLayout.normalized(HomeSectionTarget.QQ)
        HomeSectionTarget.SODA -> (sodaHomeLayout ?: homeLayout(HomeSectionTarget.NETEASE)).normalized(target)
        HomeSectionTarget.KUGOU -> (kugouHomeLayout ?: homeLayout(HomeSectionTarget.QQ)).normalized(target)
        HomeSectionTarget.KUWO -> (kuwoHomeLayout ?: HomeSectionLayoutConfig()).normalized(target)
        HomeSectionTarget.BODIAN -> (bodianHomeLayout ?: HomeSectionLayoutConfig()).normalized(target)
    }

    fun withHomeLayout(
        target: HomeSectionTarget,
        transform: (HomeSectionLayoutConfig) -> HomeSectionLayoutConfig,
    ): Appearance = when (target) {
        HomeSectionTarget.NETEASE -> copy(
            neteaseHomeLayout = transform(homeLayout(HomeSectionTarget.NETEASE)).normalized(HomeSectionTarget.NETEASE),
        )
        HomeSectionTarget.KUGOU -> copy(kugouHomeLayout = transform(homeLayout(target)).normalized(target))
        HomeSectionTarget.KUWO -> copy(kuwoHomeLayout = transform(homeLayout(target)).normalized(target))
        HomeSectionTarget.BODIAN -> copy(bodianHomeLayout = transform(homeLayout(target)).normalized(target))
        HomeSectionTarget.SODA -> copy(sodaHomeLayout = transform(homeLayout(target)).normalized(target))
        HomeSectionTarget.QQ -> copy(
            qqHomeLayout = transform(homeLayout(HomeSectionTarget.QQ)).normalized(HomeSectionTarget.QQ),
        )
    }
}

class AuraSettings(context: Context) {
    private val appContext = context.applicationContext
    var previewColor by mutableStateOf<Int?>(null)
    private val prefs = LibraryPreferences(context.getSharedPreferences("aura.settings", Context.MODE_PRIVATE))
    var value by mutableStateOf(read()); private set
    private fun read(): Appearance {
        // App settings may have been restored without the files in noBackupFilesDir.
        // A stale override must not mask the global wallpaper, even after a restart.
        fun wallpaperKey(name: String): String {
            val key = prefs.getString(name, "").orEmpty()
            val file = HomeMotion.file(appContext, key) ?: return ""
            return if (file.isFile && file.length() > 0L) key else ""
        }
        val legacyRefraction = prefs.getInt("localBannerGlassRefraction", 100).coerceIn(0, 200)
        val legacyBlur = prefs.getInt("localBannerGlassBlur", 100).coerceIn(0, 300)
        val legacyOpacity = prefs.getInt("localBannerGlassOpacity", 100).coerceIn(0, 250)
        val legacyHighlight = prefs.getInt("localBannerGlassHighlight", 100).coerceIn(0, 200)
        val legacyCorner = prefs.getInt("localBannerGlassCorner", 0).coerceIn(-64, 96)
        val legacyDispersion = prefs.getBoolean("localBannerGlassDispersion", true)
        val hasLegacyGlassOverrides = prefs.contains("localBannerGlassRefraction") ||
            prefs.contains("localBannerGlassBlur") ||
            prefs.contains("localBannerGlassOpacity") ||
            prefs.contains("localBannerGlassHighlight") ||
            prefs.contains("localBannerGlassCorner") ||
            prefs.contains("localBannerGlassDispersion")
        val legacyGlassTemplate = LocalBannerStyleConfig(
            glassRefraction = legacyRefraction,
            glassBlur = legacyBlur,
            glassOpacity = legacyOpacity,
            glassHighlight = legacyHighlight,
            glassCorner = legacyCorner,
            glassDispersion = legacyDispersion,
        )
        val styleConfigs = decodeBannerStyleConfigs(
            raw = prefs.getString("localBannerStyleConfigs", null),
            legacyGlassTemplate = if (hasLegacyGlassOverrides) legacyGlassTemplate else null,
        )
        val navigationTabKeys = prefs.getStringSet("bottomNavigationTabs", null).orEmpty()
        return Appearance(
            navigation = prefs.getString("navigation", "hyper_os_floating")!!,
            appGlassMaterial = AppGlassMaterial.fromPreference(prefs.getString("navigationGlassMaterial", null)),
            liquidGlassVersion = LiquidGlassVersion.fromPreference(prefs.getInt("liquidGlassVersion", 26)),
            settingsIconFamily = SettingsIconFamily.fromPreference(prefs.getString("settingsIconFamily", null)),
            settingsIconStyle = SettingsIconStyle.fromPreference(prefs.getString("settingsIconStyle", null)),
            hapticStrength = HapticStrength.fromPreference(prefs.getString("hapticStrength", null)),
            customHapticStrengthTenths = prefs.getInt("customHapticStrengthTenths", DEFAULT_HAPTIC_STRENGTH_TENTHS)
                .coerceIn(CUSTOM_HAPTIC_STRENGTH_TENTHS_RANGE),
            navigationOffsetDp = prefs.getInt("navigationOffsetDp", 0).coerceIn(NAVIGATION_OFFSET_DP_RANGE),
            uiScalePreset = UiScalePreset.fromPreference(prefs.getString("uiScalePreset", null)),
            customUiScalePercentHundredths = prefs.getInt("customUiScalePercentHundredths", DEFAULT_UI_SCALE_PERCENT * 100)
                .coerceIn(UI_SCALE_PERCENT_HUNDREDTHS_RANGE),
            labels = prefs.getString("labels", "icon_and_text")!!,
            predictive = prefs.getBoolean("predictive", true),
            maxBackProgress = prefs.getFloat("backMaximum", .9f).coerceIn(.1f, 1f),
            theme = prefs.getString("theme", "system")!!,
            iconStyle = IconStyle.read(prefs.getString("iconStyle", null)),
            launcherIconMode = LauncherIconMode.fromPreference(prefs.getString("launcherIconMode", null)),
            uiStyle = normalizeUiStyle(prefs.getString("uiStyle", "hyper")),
            colorExtractionMode = ColorExtractionMode.fromPref(
                raw = prefs.getString("colorExtractionMode", null),
                legacyMonet = prefs.getBoolean("monet", false),
            ),
            color = prefs.getString("color", "system")!!,
            customColor = prefs.getInt("customColor", 0xFF7962D9.toInt()),
            palette = prefs.getInt("palette", 0), colorSpec = prefs.getInt("colorSpec", 0),
            language = prefs.getString("language", "zh")!!,
            linkHomeCloud = prefs.getBoolean("linkHomeCloud", false),
            homeContent = normalizeHomeContent(prefs.getString("homeContent", null)),
            whitelist = prefs.getBoolean("whitelist", false),
            durationFilter = prefs.getBoolean("durationFilter", false),
            minimumSeconds = prefs.getInt("minimumSeconds", 0).coerceIn(SCAN_MINIMUM_SECONDS_RANGE),
            scanComplexFormats = prefs.getBoolean("scanComplexFormats", false),
            blacklist = prefs.getStringSet("blacklist", emptySet())!!.toSet(),
            filenameBlockRules = FilenameBlockRules(
                enabled = prefs.getBoolean("filenameBlockEnabled", true),
                keywords = prefs.getString("filenameBlockKeywords", "").orEmpty(),
                patterns = prefs.getString("filenameBlockPatterns", "").orEmpty(),
            ),
            disableAdvancedMaterial = prefs.getBoolean("disableAdvancedMaterial", true),
            powerMode = PowerMode.read(prefs.getString("visualPowerMode", null)),
            libraryMask = prefs.getInt("sonora.library.mask", 15) and 15,
            playerHandle = prefs.getBoolean("sonora.player.handle", true),
            pageMotions = HomeMotion.extraPages.map { wallpaperKey("motion.page.$it") },
            globalMotion = wallpaperKey("globalMotion"),
            introMotion = prefs.getString("introMotion","").orEmpty().takeIf(HomeMotion::valid).orEmpty(),
            introEnabled = prefs.getBoolean("introEnabled",false),
            introMatchIcon = prefs.getBoolean("introMatchIcon", false),
            introStyle = prefs.getInt("introStyle",0).takeIf { it in 0 until IntroTiming.COUNT } ?: 0,
            introDurationsMs = List(IntroTiming.COUNT) { i ->
                IntroTiming.read(i, prefs.getInt(IntroTiming.key(i), IntroTiming.defaultMs(i)))
            },
            uiFace = prefs.getString("uiFace","").orEmpty(),
            lyricFace = prefs.getString("lyricFace","").orEmpty(),
            uiFile = prefs.getString("uiFile","").orEmpty(),
            lyricFile = prefs.getString("lyricFile","").orEmpty(),
            motionKey = wallpaperKey("homeMotionKey"),
            motionEnabled = prefs.getBoolean("homeMotionEnabled", false),
            motionHeightPercent = prefs.getInt("homeMotionHeightPercent", 100).coerceIn(20, 100),
            motionStrength = prefs.getInt("homeMotionStrength", 30).coerceIn(10,100),
            pageStrength = HomeMotion.pageSlots.map { prefs.getInt("wallpaperStrength.$it",prefs.getInt("homeMotionStrength",30)).coerceIn(10,100) },
            sharedHomeBanner = prefs.getBoolean("sharedHomeBanner", true),
            showLibraryShortcuts = prefs.getBoolean("showLibraryShortcuts", true),
            adaptIrregularCovers = prefs.getBoolean("adaptIrregularCovers", false),
            hdrHighlights = prefs.getBoolean("hdrHighlights", false),
            hdrCoverArt = prefs.getBoolean("hdrCoverArt", false),
            hdrControlPeakGain = prefs.getFloat("hdrControlPeakGain", DEFAULT_HDR_PEAK_GAIN)
                .takeIf { it in HDR_PEAK_GAIN_RANGE } ?: DEFAULT_HDR_PEAK_GAIN,
            cloudSource = normalizeCloudDisplay(prefs.getString("cloudSource", null)),
            disabledPlatforms = prefs.getStringSet("disabledPlatforms",null).orEmpty().intersect(nativeSources.toSet()),
            mixSources = prefs.getStringSet("mixSources", null).orEmpty().intersect((nativeSources + "local").toSet()).ifEmpty { (nativeSources + "local").toSet() },
            cloudSearchSource = normalizeCloudSearchSource(prefs.getString("cloudSearchSource", null), prefs.getString("cloudSource", "all")),
            cloudDisabled = prefs.getBoolean("cloudDisabled", false),
            heartbeatEnabled = prefs.getBoolean("heartbeatEnabled", true),
            neteaseScrobbleEnabled = prefs.getBoolean("neteaseScrobbleEnabled", true),
            neteaseShowVipBadge = prefs.getBoolean("neteaseShowVipBadge", false),
            neteaseShowCloudUpload = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("neteaseShowCloudUpload", false),
            neteaseCloudWriteEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("neteaseCloudWriteEnabled", false),
            qqCloudWriteEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("qqCloudWriteEnabled", false),
            qqScrobbleEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("qqScrobbleEnabled", false),
            kugouScrobbleEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("kugouScrobbleEnabled", false),
            kugouAppScrobbleEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                (if (prefs.contains("kugouAppScrobbleEnabled")) prefs.getBoolean("kugouAppScrobbleEnabled", false)
                else prefs.getBoolean("kugouScrobbleEnabled", false)),
            kuwoScrobbleEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("kuwoScrobbleEnabled", false),
            bodianScrobbleEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("bodianScrobbleEnabled", false),
            sodaScrobbleEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("sodaScrobbleEnabled", false),
            kugouCloudWriteEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("kugouCloudWriteEnabled", false),
            kugouAppCloudWriteEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                (if (prefs.contains("kugouAppCloudWriteEnabled")) prefs.getBoolean("kugouAppCloudWriteEnabled", false)
                else prefs.getBoolean("kugouCloudWriteEnabled", false)),
            kuwoCloudWriteEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("kuwoCloudWriteEnabled", false),
            bodianCloudWriteEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("bodianCloudWriteEnabled", false),
            sodaCloudWriteEnabled = !prefs.getBoolean("cloudDisabled", false) &&
                prefs.getBoolean("sodaCloudWriteEnabled", false),
            qqShowVipBadge = prefs.getBoolean("qqShowVipBadge", false),
            catalogVipBadges = prefs.getStringSet("catalogVipBadges",emptySet()).orEmpty().toSet(),
            askSourceQuality = prefs.getBoolean("askSourceQuality", true),
            showPlaybackHints = prefs.getBoolean("showPlaybackHints", prefs.getBoolean("showMatchHint", true)),
            localTaste = prefs.getBoolean("localTaste", false),
            localReorder = prefs.getBoolean("localReorder", false),
            mvDefaultQuality = prefs.getString("mvDefaultQuality", "auto")?.takeIf { it == "auto" || it == "high" || it == "low" } ?: "auto",
            mvWifiOnly = prefs.getBoolean("mvWifiOnly", false),
            mvAutoLandscape = prefs.getBoolean("mvAutoLandscape", false),
            compactSpotlight = prefs.getBoolean("compactSpotlight", false),
            tapSpotlightToPlay = prefs.getBoolean("tapSpotlightToPlay", false),
            cloudShowVipLevel = prefs.getBoolean("cloudShowVipLevel", true),
            commentsEnabled = prefs.getBoolean("commentsEnabled", false),
            commentsDefaultSort = prefs.getString("commentsDefaultSort", "hot")?.takeIf { it == "hot" || it == "latest" } ?: "hot",
            localAvatarPath = prefs.getString("localAvatarPath", "").orEmpty(),
            localUserName = prefs.getString("localUserName", "").orEmpty(),
            localHomeSignature = prefs.getString("localHomeSignature", "").orEmpty(),
            localBannerStyle = LocalBannerStyle.entries.firstOrNull { it.name == prefs.getString("localBannerStyle", null) }
                ?: LocalBannerStyle.NONE,
            localBannerPath = prefs.getString("localBannerPath", "").orEmpty(),
            localBannerMotionPlayMode = BannerMotionPlayMode.entries.firstOrNull {
                it.name == prefs.getString("localBannerMotionPlayMode", null)
            } ?: BannerMotionPlayMode.LOOP,
            localBannerGlassRefraction = legacyRefraction,
            localBannerGlassBlur = legacyBlur,
            localBannerGlassOpacity = legacyOpacity,
            localBannerGlassHighlight = legacyHighlight,
            localBannerGlassCorner = legacyCorner,
            localBannerGlassDispersion = legacyDispersion,
            localBannerStyleConfigs = styleConfigs,
            localBannerFollowTarget = HomeBannerTarget.entries.firstOrNull {
                it.name == prefs.getString("localBannerFollowTarget", null)
            },
            neteaseBannerConfig = decodeHomeBannerConfig(prefs.getString("neteaseBannerConfig", null)),
            additionalBanners = HomeBannerTarget.additional.mapNotNull { target ->
                prefs.getString("homeBanner."+target.name, null)?.let { target to decodeHomeBannerConfig(it) }
            }.toMap(),
            qqBannerConfig = decodeHomeBannerConfig(prefs.getString("qqBannerConfig", null)),
            sodaBannerConfig = prefs.getString("sodaBannerConfig", null)?.let { decodeHomeBannerConfig(it) }
                ?: HomeBannerConfig(followTarget = HomeBannerTarget.NETEASE),
            sodaHomeLayout = prefs.getString("sodaHomeLayout", null)?.let { decodeHomeSectionLayout(it, HomeSectionTarget.SODA) },
            kugouBannerConfig = prefs.getString("kugouBannerConfig", null)?.let { decodeHomeBannerConfig(it) }
                ?: HomeBannerConfig(followTarget = HomeBannerTarget.QQ),
            kugouHomeLayout = prefs.getString("kugouHomeLayout", null)?.let { decodeHomeSectionLayout(it, HomeSectionTarget.KUGOU) },
            kuwoHomeLayout = prefs.getString("kuwoHomeLayout", null)?.let { decodeHomeSectionLayout(it, HomeSectionTarget.KUWO) },
            bodianHomeLayout = prefs.getString("bodianHomeLayout", null)?.let { decodeHomeSectionLayout(it, HomeSectionTarget.BODIAN) },
            neteaseHomeLayout = decodeHomeSectionLayout(prefs.getString("neteaseHomeLayout", null), HomeSectionTarget.NETEASE),
            qqHomeLayout = decodeHomeSectionLayout(prefs.getString("qqHomeLayout", null), HomeSectionTarget.QQ),
            homeSidebar = decodeHomeSidebarConfig(prefs.getString("homeSidebarConfig", null)),
            search = decodeSearchSettingsConfig(prefs.getString("searchSettingsConfig", null)),
            bottomNavigationTabs = BottomNavigationTab.entries.filter { it.key in navigationTabKeys }.toSet()
                .ifEmpty { BottomNavigationTab.defaults },
        ).let { if(prefs.contains("sharedHomeBanner")) it else it.migrateSharedBanner() }.alignPlatforms(null)
    }
    fun update(transform: (Appearance) -> Appearance) {
        val v = transform(value).let {
            it.copy(homeContent = normalizeHomeContent(it.homeContent), cloudSource = normalizeCloudDisplay(it.cloudSource),
                uiStyle = normalizeUiStyle(it.uiStyle), cloudSearchSource = normalizeCloudSearchSource(it.cloudSearchSource),
                neteaseShowCloudUpload = !it.cloudDisabled && it.neteaseShowCloudUpload,
                neteaseCloudWriteEnabled = !it.cloudDisabled && it.neteaseCloudWriteEnabled,
                qqCloudWriteEnabled = !it.cloudDisabled && it.qqCloudWriteEnabled,
                qqScrobbleEnabled = !it.cloudDisabled && it.qqScrobbleEnabled,
                kugouScrobbleEnabled = !it.cloudDisabled && it.kugouScrobbleEnabled,
                kugouAppScrobbleEnabled = !it.cloudDisabled && it.kugouAppScrobbleEnabled,
                kuwoScrobbleEnabled = !it.cloudDisabled && it.kuwoScrobbleEnabled,
                bodianScrobbleEnabled = !it.cloudDisabled && it.bodianScrobbleEnabled,
                sodaScrobbleEnabled = !it.cloudDisabled && it.sodaScrobbleEnabled,
                kugouCloudWriteEnabled = !it.cloudDisabled && it.kugouCloudWriteEnabled,
                kugouAppCloudWriteEnabled = !it.cloudDisabled && it.kugouAppCloudWriteEnabled,
                kuwoCloudWriteEnabled = !it.cloudDisabled && it.kuwoCloudWriteEnabled,
                bodianCloudWriteEnabled = !it.cloudDisabled && it.bodianCloudWriteEnabled,
                sodaCloudWriteEnabled = !it.cloudDisabled && it.sodaCloudWriteEnabled,
                navigationOffsetDp = it.navigationOffsetDp.coerceIn(NAVIGATION_OFFSET_DP_RANGE),
                customHapticStrengthTenths = it.customHapticStrengthTenths.coerceIn(CUSTOM_HAPTIC_STRENGTH_TENTHS_RANGE),
                customUiScalePercentHundredths = it.customUiScalePercentHundredths.coerceIn(UI_SCALE_PERCENT_HUNDREDTHS_RANGE),
                bottomNavigationTabs = it.bottomNavigationTabs.ifEmpty { BottomNavigationTab.defaults },
                minimumSeconds = it.minimumSeconds.coerceIn(SCAN_MINIMUM_SECONDS_RANGE),
                localBannerGlassRefraction = it.localBannerGlassRefraction.coerceIn(0, 200),
                localBannerGlassBlur = it.localBannerGlassBlur.coerceIn(0, 300),
                localBannerGlassOpacity = it.localBannerGlassOpacity.coerceIn(0, 250),
                localBannerGlassHighlight = it.localBannerGlassHighlight.coerceIn(0, 200),
                localBannerGlassCorner = it.localBannerGlassCorner.coerceIn(-64, 96),
                localBannerStyleConfigs = it.localBannerStyleConfigs.mapValues { (_, cfg) -> cfg.normalized() },
                neteaseBannerConfig = it.neteaseBannerConfig.copy(
                    styleConfigs = it.neteaseBannerConfig.styleConfigs.mapValues { (_, cfg) -> cfg.normalized() },
                ),
                qqBannerConfig = it.qqBannerConfig.copy(
                    styleConfigs = it.qqBannerConfig.styleConfigs.mapValues { (_, cfg) -> cfg.normalized() },
                ),
                neteaseHomeLayout = it.neteaseHomeLayout.normalized(HomeSectionTarget.NETEASE),
                qqHomeLayout = it.qqHomeLayout.normalized(HomeSectionTarget.QQ),
                homeSidebar = it.homeSidebar.normalized(),
                search = it.search.normalized())
        }.alignPlatforms(value)
        prefs.edit().putString("navigation", v.navigation).putString("labels", v.labels)
            .putString("navigationGlassMaterial", v.appGlassMaterial.preferenceValue)
            .putInt("liquidGlassVersion", v.liquidGlassVersion.number)
            .putString("settingsIconFamily", v.settingsIconFamily.preferenceValue)
            .putString("settingsIconStyle", v.settingsIconStyle.preferenceValue)
            .putString("hapticStrength", v.hapticStrength.preferenceValue)
            .putInt("customHapticStrengthTenths", v.customHapticStrengthTenths)
            .putInt("navigationOffsetDp", v.navigationOffsetDp)
            .putString("uiScalePreset", v.uiScalePreset.name)
            .putInt("customUiScalePercentHundredths", v.customUiScalePercentHundredths)
            .putStringSet("bottomNavigationTabs", v.bottomNavigationTabs.mapTo(mutableSetOf()) { it.key })
            .putBoolean("predictive", v.predictive).putFloat("backMaximum", v.maxBackProgress)
            .putString("theme", v.theme).putString("uiStyle", v.uiStyle)
            .putString("iconStyle", v.iconStyle.name)
            .putString("launcherIconMode", v.launcherIconMode.preferenceValue)
            .putString("colorExtractionMode", v.colorExtractionMode.prefValue)
            .putBoolean("monet", v.colorExtractionMode == ColorExtractionMode.MONET)
            .putString("color", v.color)
            .putInt("customColor", v.customColor).putInt("palette", v.palette).putInt("colorSpec", v.colorSpec)
            .putString("language", v.language).putBoolean("whitelist", v.whitelist)
            .putString("homeContent", v.homeContent)
            .putBoolean("linkHomeCloud", v.linkHomeCloud)
            .putBoolean("durationFilter", v.durationFilter).putInt("minimumSeconds", v.minimumSeconds)
            .putBoolean("scanComplexFormats", v.scanComplexFormats)
            .putStringSet("blacklist", v.blacklist)
            .putBoolean("filenameBlockEnabled", v.filenameBlockRules.enabled)
            .putString("filenameBlockKeywords", v.filenameBlockRules.keywords)
            .putString("filenameBlockPatterns", v.filenameBlockRules.patterns)
            .putBoolean("disableAdvancedMaterial", v.disableAdvancedMaterial)
            .putString("visualPowerMode", v.powerMode.name)
            .putInt("sonora.library.mask", v.libraryMask and 15)
            .putBoolean("sonora.player.handle", v.playerHandle)
            .apply { HomeMotion.extraPages.forEach { putString("motion.page.$it", v.motionAt(it)) } }
            .putString("globalMotion",v.globalMotion).putString("introMotion",v.introMotion)
            .putBoolean("introEnabled",v.introEnabled).putInt("introStyle",v.introStyle)
            .putBoolean("introMatchIcon", v.introMatchIcon)
            .apply { for (i in 0 until IntroTiming.COUNT) putInt(IntroTiming.key(i), v.introTime(i)) }
            .putString("uiFace",v.uiFace).putString("lyricFace",v.lyricFace)
            .putString("uiFile",v.uiFile).putString("lyricFile",v.lyricFile)
            .putString("homeMotionKey", v.motionKey)
            .putBoolean("homeMotionEnabled", v.motionEnabled)
            .putInt("homeMotionHeightPercent", v.motionHeightPercent.coerceIn(20, 100))
            .putInt("homeMotionStrength", v.motionStrength.coerceIn(10,100))
            .apply { HomeMotion.pageSlots.forEach { putInt("wallpaperStrength.$it", v.pageOpacity(it)) } }
            .putBoolean("sharedHomeBanner", v.sharedHomeBanner)
            .putBoolean("showLibraryShortcuts", v.showLibraryShortcuts)
            .putBoolean("adaptIrregularCovers", v.adaptIrregularCovers)
            .putBoolean("hdrHighlights", v.hdrHighlights)
            .putBoolean("hdrCoverArt", v.hdrCoverArt)
            .putFloat("hdrControlPeakGain", v.hdrControlPeakGain)
            .putStringSet("disabledPlatforms",v.disabledPlatforms).putStringSet("mixSources",v.mixSources).putString("cloudSource", v.cloudSource).putString("cloudSearchSource", v.cloudSearchSource)
            .putBoolean("cloudDisabled", v.cloudDisabled).putBoolean("heartbeatEnabled", v.heartbeatEnabled)
            .putBoolean("neteaseScrobbleEnabled", v.neteaseScrobbleEnabled)
            .putBoolean("neteaseShowVipBadge", v.neteaseShowVipBadge)
            .putBoolean("neteaseShowCloudUpload", v.neteaseShowCloudUpload)
            .putBoolean("neteaseCloudWriteEnabled", v.neteaseCloudWriteEnabled)
            .putBoolean("qqCloudWriteEnabled", v.qqCloudWriteEnabled)
            .putBoolean("qqScrobbleEnabled", v.qqScrobbleEnabled)
            .putBoolean("kugouScrobbleEnabled", v.kugouScrobbleEnabled)
            .putBoolean("kugouAppScrobbleEnabled", v.kugouAppScrobbleEnabled)
            .putBoolean("kuwoScrobbleEnabled", v.kuwoScrobbleEnabled)
            .putBoolean("bodianScrobbleEnabled", v.bodianScrobbleEnabled)
            .putBoolean("sodaScrobbleEnabled", v.sodaScrobbleEnabled)
            .putBoolean("kugouCloudWriteEnabled", v.kugouCloudWriteEnabled)
            .putBoolean("kugouAppCloudWriteEnabled", v.kugouAppCloudWriteEnabled)
            .putBoolean("kuwoCloudWriteEnabled", v.kuwoCloudWriteEnabled)
            .putBoolean("bodianCloudWriteEnabled", v.bodianCloudWriteEnabled)
            .putBoolean("sodaCloudWriteEnabled", v.sodaCloudWriteEnabled)
            .putBoolean("qqShowVipBadge", v.qqShowVipBadge).putStringSet("catalogVipBadges",v.catalogVipBadges)
            .putBoolean("askSourceQuality", v.askSourceQuality)
            .putBoolean("showPlaybackHints", v.showPlaybackHints)
            .putBoolean("localTaste", v.localTaste)
            .putBoolean("localReorder", v.localReorder)
            .putString("mvDefaultQuality", v.mvDefaultQuality)
            .putBoolean("mvWifiOnly", v.mvWifiOnly)
            .putBoolean("mvAutoLandscape", v.mvAutoLandscape)
            .putBoolean("compactSpotlight", v.compactSpotlight)
            .putBoolean("tapSpotlightToPlay", v.tapSpotlightToPlay)
            .putBoolean("cloudShowVipLevel", v.cloudShowVipLevel)
            .putBoolean("commentsEnabled", v.commentsEnabled)
            .putString("commentsDefaultSort", v.commentsDefaultSort)
            .putString("localAvatarPath", v.localAvatarPath)
            .putString("localUserName", v.localUserName)
            .putString("localHomeSignature", v.localHomeSignature)
            .putString("localBannerStyle", v.localBannerStyle.name)
            .putString("localBannerPath", v.localBannerPath)
            .putString("localBannerMotionPlayMode", v.localBannerMotionPlayMode.name)
            .putInt("localBannerGlassRefraction", v.localBannerGlassRefraction)
            .putInt("localBannerGlassBlur", v.localBannerGlassBlur)
            .putInt("localBannerGlassOpacity", v.localBannerGlassOpacity)
            .putInt("localBannerGlassHighlight", v.localBannerGlassHighlight)
            .putInt("localBannerGlassCorner", v.localBannerGlassCorner)
            .putBoolean("localBannerGlassDispersion", v.localBannerGlassDispersion)
            .putString("localBannerStyleConfigs", encodeBannerStyleConfigs(v.localBannerStyleConfigs))
            .putString("localBannerFollowTarget", v.localBannerFollowTarget?.name)
            .putString("neteaseBannerConfig", encodeHomeBannerConfig(v.neteaseBannerConfig))
            .apply {
                HomeBannerTarget.additional.forEach { target ->
                    putString("homeBanner."+target.name, v.additionalBanners[target]?.let { encodeHomeBannerConfig(it) })
                }
            }
            .putString("qqBannerConfig", encodeHomeBannerConfig(v.qqBannerConfig))
            .putString("sodaBannerConfig", encodeHomeBannerConfig(v.sodaBannerConfig))
            .putString("sodaHomeLayout", v.sodaHomeLayout?.let { encodeHomeSectionLayout(it, HomeSectionTarget.SODA) })
            .putString("kugouBannerConfig", encodeHomeBannerConfig(v.kugouBannerConfig))
            .putString("kugouHomeLayout", v.kugouHomeLayout?.let { encodeHomeSectionLayout(it, HomeSectionTarget.KUGOU) })
            .putString("kuwoHomeLayout", v.kuwoHomeLayout?.let { encodeHomeSectionLayout(it, HomeSectionTarget.KUWO) })
            .putString("bodianHomeLayout", v.bodianHomeLayout?.let { encodeHomeSectionLayout(it, HomeSectionTarget.BODIAN) })
            .putString("neteaseHomeLayout", encodeHomeSectionLayout(v.neteaseHomeLayout, HomeSectionTarget.NETEASE))
            .putString("qqHomeLayout", encodeHomeSectionLayout(v.qqHomeLayout, HomeSectionTarget.QQ))
            .putString("homeSidebarConfig", encodeHomeSidebarConfig(v.homeSidebar))
            .putString("searchSettingsConfig", encodeSearchSettingsConfig(v.search))
            .apply()
        value = v
        btm.m.auraplayer.widget.WidgetUpdateCoordinator.requestUpdate(appContext)
    }

    companion object {
        internal fun decodeBannerStyleConfigs(
            raw: String?,
            legacyGlassTemplate: LocalBannerStyleConfig? = null,
        ): Map<LocalBannerStyle, LocalBannerStyleConfig> {
            val json = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
            return LocalBannerStyle.entries.filter { it != LocalBannerStyle.NONE }.associateWith { style ->
                val defaults = defaultLocalBannerStyleConfig(style)
                val base = if (legacyGlassTemplate != null &&
                    (style == LocalBannerStyle.GLASS_POSTER || style == LocalBannerStyle.IMMERSIVE_GLASS)
                ) {
                    legacyGlassTemplate.copy(heightDp = defaults.heightDp).normalized()
                } else {
                    defaults
                }
                val item = json?.optJSONObject(style.name) ?: return@associateWith base
                val bgStyle = HomeBackgroundStyle.entries.firstOrNull {
                    it.name == item.optString("backgroundStyle")
                } ?: base.backgroundStyle
                base.copy(
                    heightDp = item.optInt("heightDp", base.heightDp),
                    glassRefraction = item.optInt("glassRefraction", base.glassRefraction),
                    glassBlur = item.optInt("glassBlur", base.glassBlur),
                    glassOpacity = item.optInt("glassOpacity", base.glassOpacity),
                    glassHighlight = item.optInt("glassHighlight", base.glassHighlight),
                    glassCorner = item.optInt("glassCorner", base.glassCorner),
                    glassDispersion = item.optBoolean("glassDispersion", base.glassDispersion),
                    backgroundStyle = bgStyle,
                    backgroundBlurDp = item.optInt("backgroundBlurDp", base.backgroundBlurDp),
                ).normalized()
            }
        }

        internal fun encodeBannerStyleConfigs(configs: Map<LocalBannerStyle, LocalBannerStyleConfig>): String =
            encodeBannerStyleConfigsJson(configs).toString()

        private fun encodeBannerStyleConfigsJson(configs: Map<LocalBannerStyle, LocalBannerStyleConfig>): JSONObject =
            JSONObject().apply {
                LocalBannerStyle.entries.filter { it != LocalBannerStyle.NONE }.forEach { style ->
                    val cfg = (configs[style] ?: defaultLocalBannerStyleConfig(style)).normalized()
                    put(style.name, JSONObject().apply {
                        put("heightDp", cfg.heightDp)
                        put("glassRefraction", cfg.glassRefraction)
                        put("glassBlur", cfg.glassBlur)
                        put("glassOpacity", cfg.glassOpacity)
                        put("glassHighlight", cfg.glassHighlight)
                        put("glassCorner", cfg.glassCorner)
                        put("glassDispersion", cfg.glassDispersion)
                        put("backgroundStyle", cfg.backgroundStyle.name)
                        put("backgroundBlurDp", cfg.backgroundBlurDp)
                    })
                }
            }

        internal fun decodeHomeBannerConfig(raw: String?): HomeBannerConfig {
            val json = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: return HomeBannerConfig()
            val style = LocalBannerStyle.entries.firstOrNull { it.name == json.optString("style") }
                ?: LocalBannerStyle.NONE
            val imagePath = json.optString("imagePath", "")
            val motionPlayMode = BannerMotionPlayMode.entries.firstOrNull {
                it.name == json.optString("motionPlayMode")
            } ?: BannerMotionPlayMode.LOOP
            val storedStyles = json.optJSONObject("styleConfigs")
            val styleConfigs = decodeBannerStyleConfigs(storedStyles?.toString()).filterKeys { storedStyles?.has(it.name) == true }
            val followTarget = HomeBannerTarget.entries.firstOrNull { it.name == json.optString("followTarget") }
            return HomeBannerConfig(
                style = style,
                imagePath = imagePath,
                motionPlayMode = motionPlayMode,
                styleConfigs = styleConfigs,
                followTarget = followTarget,
            )
        }

        internal fun encodeHomeBannerConfig(config: HomeBannerConfig): String =
            JSONObject().apply {
                put("style", config.style.name)
                put("imagePath", config.imagePath)
                put("motionPlayMode", config.motionPlayMode.name)
                put("styleConfigs", encodeBannerStyleConfigsJson(config.styleConfigs).apply {
                    // Unset styles inherit defaults; do not freeze them when saving a follow target.
                    LocalBannerStyle.entries.filterNot { it in config.styleConfigs }.forEach { remove(it.name) }
                })
                put("followTarget", config.followTarget?.name)
            }.toString()

        internal fun decodeHomeSectionLayout(raw: String?, target: HomeSectionTarget): HomeSectionLayoutConfig {
            val json = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: return HomeSectionLayoutConfig().normalized(target)
            val orderArray = json.optJSONArray("order")
            val order = buildList {
                if (orderArray != null) {
                    for (i in 0 until orderArray.length()) {
                        orderArray.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
            val hiddenArray = json.optJSONArray("hidden")
            val hidden = buildSet {
                if (hiddenArray != null) {
                    for (i in 0 until hiddenArray.length()) {
                        hiddenArray.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
            return HomeSectionLayoutConfig(order = order, hidden = hidden).normalized(target)
        }

        internal fun encodeHomeSectionLayout(config: HomeSectionLayoutConfig, target: HomeSectionTarget): String {
            val normalized = config.normalized(target)
            return JSONObject().apply {
                put("order", JSONArray(normalized.order))
                put("hidden", JSONArray(normalized.hidden.toList()))
            }.toString()
        }

        internal fun decodeHomeSidebarConfig(raw: String?): HomeSidebarConfig {
            val json = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: return HomeSidebarConfig()
            val sourcesArray = json.optJSONArray("sources")
            val sources = if (sourcesArray != null) {
                buildSet {
                    for (i in 0 until sourcesArray.length()) {
                        ListeningSource.fromKey(sourcesArray.optString(i))?.let(::add)
                    }
                }.ifEmpty { ListeningSource.ALL_SET }
            } else {
                ListeningSource.ALL_SET
            }
            return HomeSidebarConfig(
                enabled = json.optBoolean("enabled", true),
                sources = sources,
                defaultPeriod = ArchivePeriod.fromKey(json.optString("defaultPeriod", null)),
                swipeGesture = if (json.has("swipeGesture")) {
                    SidebarSwipeGesture.fromKey(json.optString("swipeGesture"))
                } else if (json.optBoolean("swipeLeftToOpen", false)) {
                    SidebarSwipeGesture.LEFT
                } else {
                    SidebarSwipeGesture.DISABLED
                },
                showHeaderButton = json.optBoolean("showHeaderButton", true),
                showDurationCard = json.optBoolean("showDurationCard", true),
                showHeatmap = json.optBoolean("showHeatmap", true),
                showTopSongs = json.optBoolean("showTopSongs", true),
                topSongsLimit = json.optInt("topSongsLimit", 6),
                showTopAlbums = json.optBoolean("showTopAlbums", true),
                topAlbumsLimit = json.optInt("topAlbumsLimit", 4),
                widthPercent = json.optInt("widthPercent", 86),
                followScreenCorner = json.optBoolean("followScreenCorner", true),
                cornerRadiusDp = json.optInt("cornerRadiusDp", 28),
                showBorder = json.optBoolean("showBorder", true),
                sidebarBlurOffset = json.optInt("sidebarBlurOffset", 0),
                backdropBlur = json.optBoolean("backdropBlur", true),
                fullScreenBlurOffset = json.optInt("fullScreenBlurOffset", 0),
            ).normalized()
        }

        internal fun encodeHomeSidebarConfig(config: HomeSidebarConfig): String {
            val n = config.normalized()
            return JSONObject().apply {
                put("enabled", n.enabled)
                put("sources", JSONArray(n.sources.map { it.key }))
                put("defaultPeriod", n.defaultPeriod.key)
                put("swipeGesture", n.swipeGesture.key)
                put("showHeaderButton", n.showHeaderButton)
                put("showDurationCard", n.showDurationCard)
                put("showHeatmap", n.showHeatmap)
                put("showTopSongs", n.showTopSongs)
                put("topSongsLimit", n.topSongsLimit)
                put("showTopAlbums", n.showTopAlbums)
                put("topAlbumsLimit", n.topAlbumsLimit)
                put("widthPercent", n.widthPercent)
                put("followScreenCorner", n.followScreenCorner)
                put("cornerRadiusDp", n.cornerRadiusDp)
                put("showBorder", n.showBorder)
                put("sidebarBlurOffset", n.sidebarBlurOffset)
                put("backdropBlur", n.backdropBlur)
                put("fullScreenBlurOffset", n.fullScreenBlurOffset)
            }.toString()
        }

        internal fun decodeSearchSettingsConfig(raw: String?): SearchSettingsConfig {
            val json = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?: return SearchSettingsConfig()
            val sourcesArray = json.optJSONArray("sources")
            val sources = if (sourcesArray != null) {
                buildSet {
                    for (i in 0 until sourcesArray.length()) {
                        SearchContentScope.fromKey(sourcesArray.optString(i))?.let(::add)
                    }
                }.ifEmpty { SearchContentScope.ALL_SET }
            } else {
                SearchContentScope.ALL_SET
            }
            val fieldsArray = json.optJSONArray("localFields")
            val localFields = if (fieldsArray != null) {
                buildSet {
                    for (i in 0 until fieldsArray.length()) {
                        LocalSearchField.fromKey(fieldsArray.optString(i))?.let(::add)
                    }
                }.ifEmpty { LocalSearchField.DEFAULT_SET }
            } else {
                LocalSearchField.DEFAULT_SET
            }
            val defaultScope = SearchContentScope.fromKey(json.optString("defaultScope")) ?: SearchContentScope.LOCAL
            val defaultCategory = SearchCategory.entries.firstOrNull {
                it.name == json.optString("defaultCategory")
            } ?: SearchCategory.ALL
            return SearchSettingsConfig(
                sources = sources,
                defaultScope = defaultScope,
                showCategoryTabs = json.optBoolean("showCategoryTabs", true),
                defaultCategory = defaultCategory,
                localFields = localFields,
                multiKeyword = json.optBoolean("multiKeyword", true),
                ignoreCase = json.optBoolean("ignoreCase", true),
                prioritizeTitleMatch = json.optBoolean("prioritizeTitleMatch", true),
                autoFocusKeyboard = json.optBoolean("autoFocusKeyboard", true),
                restoreSearchOnBack = json.optBoolean("restoreSearchOnBack", false),
                rememberQuery = json.optBoolean("rememberQuery", true),
                rememberFilters = json.optBoolean("rememberFilters", false),
                historyEnabled = json.optBoolean("historyEnabled", true),
                historyLimit = json.optInt("historyLimit", 10),
                debounceMs = json.optInt("debounceMs", 300),
                closeOnPlay = json.optBoolean("closeOnPlay", false),
                showResultMore = json.optBoolean("showResultMore", true),
                material = SearchMaterial.fromKey(json.optString("material")),
                fullScreenBlurPercent = json.optInt("fullScreenBlurPercent", 0),
                fullScreenOpacityPercent = json.optInt("fullScreenOpacityPercent", 0),
                fullScreenDarkenPercent = json.optInt("fullScreenDarkenPercent", 0),
                searchLyrics = json.optBoolean("searchLyrics", true),
            ).normalized()
        }

        internal fun encodeSearchSettingsConfig(config: SearchSettingsConfig): String {
            val n = config.normalized()
            return JSONObject().apply {
                put("sources", JSONArray(n.sources.map { it.key }))
                put("defaultScope", n.defaultScope.key)
                put("showCategoryTabs", n.showCategoryTabs)
                put("defaultCategory", n.defaultCategory.name)
                put("localFields", JSONArray(n.localFields.map { it.key }))
                put("multiKeyword", n.multiKeyword)
                put("ignoreCase", n.ignoreCase)
                put("prioritizeTitleMatch", n.prioritizeTitleMatch)
                put("autoFocusKeyboard", n.autoFocusKeyboard)
                put("restoreSearchOnBack", n.restoreSearchOnBack)
                put("rememberQuery", n.rememberQuery)
                put("rememberFilters", n.rememberFilters)
                put("historyEnabled", n.historyEnabled)
                put("historyLimit", n.historyLimit)
                put("debounceMs", n.debounceMs)
                put("closeOnPlay", n.closeOnPlay)
                put("showResultMore", n.showResultMore)
                put("material", n.material.key)
                put("fullScreenBlurPercent", n.fullScreenBlurPercent)
                put("fullScreenOpacityPercent", n.fullScreenOpacityPercent)
                put("fullScreenDarkenPercent", n.fullScreenDarkenPercent)
                put("searchLyrics", n.searchLyrics)
            }.toString()
        }
        fun normalizeCloudSearchSource(raw: String?, previousDisplaySource: String? = null): String =
            if (raw==MIX) MIX else canonicalSource(raw ?: previousDisplaySource)?.takeIf { it in nativeSources } ?: "netease"

        /** 将持久化或外部传入的界面风格值规范化为已支持的选项。 */
        @JvmStatic
        fun normalizeUiStyle(raw: String?): String = when (raw) {
            "material" -> "material"
            "one" -> "one"
            else -> "hyper"
        }
    }
}

internal fun Song.canRestoreNativeFavorite(): Boolean = when {
    isQq -> uri.startsWith("aura://qqmusic/") && uri.substringAfterLast('/').isNotBlank()
    netease -> uri == "aura://netease/$id"
    else -> false
} && '?' !in uri && '#' !in uri

internal fun cloudPinKey(source: String, owner: String, playlist: String) =
    "$source:${owner.length}:$owner:$playlist"

internal fun resumePoint(position:Long,duration:Long):Long = when {
    position<5000L || duration<=0L || position>=duration-8000L -> 0L
    else -> position
}
class LibraryHistory(context: Context) {
    internal var mediaOwner:java.lang.ref.WeakReference<btm.m.auraplayer.AuraViewModel>?=null
    internal fun mediaFavorite(song:Song)=mediaOwner?.get()?.isFavorite(song) ?: isSaved(song.key)
    internal fun requestFavorite(song:Song,target:Boolean?=null) {
        val owner=mediaOwner?.get()
        if(owner!=null) owner.setFavorite(song,target)
        else if(target==null || target!=isSaved(song.key)) toggle(song)
    }
    private val progress = LibraryPreferences(context.getSharedPreferences("aura.song.position", Context.MODE_PRIVATE))
    var resumeEnabled:Boolean
        get()=progress.getBoolean("enabled",true)
        set(value) { progress.edit().apply { if(!value) clear() }.putBoolean("enabled",value).apply() }
    fun rememberPosition(key:String, position:Long, duration:Long, ended:Boolean) {
        if(!resumeEnabled || key.isBlank() || key.length>2048 || '\n' in key) return
        val keep=if(ended) 0L else resumePoint(position,duration)
        val keys=progress.getString("keys",null).orEmpty().lineSequence().filter { it.isNotEmpty() && it!=key }.toMutableList()
        val edit=progress.edit()
        if(keep>0) { keys.add(0,key);edit.putLong("at.$key",keep) } else edit.remove("at.$key")
        while(keys.size>200) edit.remove("at."+keys.removeAt(keys.lastIndex))
        edit.putString("keys",keys.joinToString("\n")).apply()
    }
    fun resume(key:String,duration:Long)=if(resumeEnabled) resumePoint(progress.getLong("at.$key",0L),duration) else 0L
    private val prefs = LibraryPreferences(context.getSharedPreferences("aura.library", Context.MODE_PRIVATE))
    var revision by mutableStateOf(0); private set
    // Every visible row asks about favorites. Decode a legacy set once, then publish a new
    // immutable snapshot whenever this library changes it, including notification actions.
    private var favoriteKeys by mutableStateOf(prefs.getStringSet("favorites", emptySet()).orEmpty().toSet())
    fun favorites(): Set<String> = favoriteKeys
    fun isSaved(key: String): Boolean = key in favoriteKeys
    internal fun savedAt(song:Song)=prefs.getLong("savedAt.${song.key}",0)
    internal fun saveWorkshopSongs(tracks: List<Song>) {
        val editor = prefs.edit()
        tracks.forEach { song ->
            if (song.workshopPluginId == null && !song.isCatalog && !song.canRestoreNativeFavorite()) return@forEach
            editor.putString("workshopSong.${song.key}", JSONObject()
                .put("id", song.id).put("title", song.title).put("artist", song.artist).put("album", song.album)
                .put("duration", song.duration).put("uri", song.uri).put("artwork", song.artwork)
                .put("nativeCloud", song.canRestoreNativeFavorite()).put("albumId", song.albumId)
                .put("artistId", song.artistId).put("albumRemoteId", song.albumRemoteId)
                .put("provider", song.provider).put("vip", song.vip).put("fileName", song.fileName).toString())
        }
        editor.apply()
    }
    internal fun savedWorkshopSong(key: String): Song? {
        val raw = prefs.getString("workshopSong.$key", null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            Song(
                json.getLong("id"), json.optString("title"), json.optString("artist"), json.optString("album"),
                duration = json.optLong("duration"), uri = json.getString("uri"), artwork = json.optString("artwork"),
                albumId = json.optLong("albumId"), artistId = json.optLong("artistId"), albumRemoteId = json.optString("albumRemoteId"),
                cloud = json.optBoolean("nativeCloud") || json.getString("provider") in catalogSources, provider = json.getString("provider"), vip = json.optBoolean("vip"), fileName = json.optString("fileName"),
            )
        }.getOrNull()
    }
    fun toggle(song: Song) = setSaved(listOf(song), !isSaved(song.key))
    fun favoriteAlbums(): Set<String> = prefs.getStringSet("favorite_albums", emptySet())!!.toSet()
    fun setFavoriteAlbum(key: String, favorite: Boolean) {
        val old = favoriteAlbums()
        val updated = if (favorite) old + key else old - key
        prefs.edit().putStringSet("favorite_albums", updated).apply()
        revision++
    }
    internal fun catalogHistory(id:String):List<String> = prefs.getString("played.$id","").orEmpty()
        .lineSequence().filter { validRecentKey(id,it) }.distinct().take(100).toList()

    internal fun hiddenHistory(source: String, owner: String?): Set<String> =
        if (owner.isNullOrBlank()) emptySet() else prefs.getStringSet("recent.hidden.$source.$owner", emptySet()).orEmpty()

    internal fun removePlays(rows: List<Song>, owner: (String) -> String?) {
        if (rows.isEmpty()) return
        val edit = prefs.edit()
        rows.groupBy(MixRank::source).forEach { (source, songs) ->
            val keys = songs.mapTo(hashSetOf(), Song::key)
            keys.forEach { edit.remove("recent.$it") }
            if (source in nativeSources) {
                edit.putString("played.$source", retainedRecentKeys(catalogHistory(source), keys).joinToString("\n"))
                val account = owner(source)
                if (!account.isNullOrBlank()) {
                    val hidden = hiddenHistory(source, account) + keys
                    edit.putStringSet("recent.hidden.$source.$account", hidden)
                }
            }
        }
        edit.apply()
        revision++
    }

    // Only the playback service commits real starts. Selecting, buffering or failing a track is not a play.
    internal fun rememberPlayed(song:Song) {
        val source=MixRank.source(song)
        val edit=prefs.edit().putLong("recent.${song.key}",System.currentTimeMillis())
            .putInt("count.${song.key}", count(song)+1)
        if ((song.isCatalog || song.canRestoreNativeFavorite()) && validRecentKey(source,song.key)) {
            val owner = mediaOwner?.get()?.historyOwner(source)
            val hidden = hiddenHistory(source, owner)
            if (song.key in hidden) edit.putStringSet("recent.hidden.$source.$owner", hidden - song.key)
            saveWorkshopSongs(listOf(song))
            val keys=(listOf(song.key)+catalogHistory(source)).distinct().take(100)
            edit.putString("played.$source",keys.joinToString("\n"))
        }
        edit.apply();revision++
    }
    fun recent(song: Song) = prefs.getLong("recent.${song.key}", 0)
    fun count(song: Song) = prefs.getInt("count.${song.key}", 0)
    internal fun pins() = prefs.getStringSet("sonora.pins", emptySet()).orEmpty().toSet()
    internal fun flipPin(key: String) {
        val current = pins()
        prefs.edit().putStringSet("sonora.pins", if (key in current) current - key else current + key).apply()
        revision++
    }
    // Display-only overrides: never change the account rows or call a provider.
    internal fun playlistName(ref: PlaylistRef?, original: String): String {
        if (ref == null) return original
        revision
        return prefs.getString("alias." + ref.storageKey, null)?.takeIf { it.isNotBlank() } ?: original
    }

    internal fun playlistHidden(ref: PlaylistRef?): Boolean {
        if (ref == null) return false
        revision
        return prefs.getBoolean("hidden." + ref.storageKey, false)
    }

    internal fun aliasPlaylist(ref: PlaylistRef, name: String?) {
        val value = name?.trim()?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
        prefs.edit().putString("alias." + ref.storageKey, value).apply()
        revision++
    }

    internal fun hidePlaylist(ref: PlaylistRef, hidden: Boolean) {
        prefs.edit().putBoolean("hidden." + ref.storageKey, hidden).apply()
        revision++
    }

    internal fun excluded(ref: PlaylistRef): Set<String> {
        revision
        return prefs.getStringSet(ref.storageKey + ".excluded", emptySet()).orEmpty()
    }

    internal fun editOverlay(ref: PlaylistRef, additions: List<String>, hidden: Set<String>) {
        val key = ref.storageKey
        val editor = prefs.edit()
        if (additions.isEmpty()) editor.remove(key) else editor.putString(key, JSONArray(additions.distinct()).toString())
        if (hidden.isEmpty()) editor.remove("$key.excluded") else editor.putStringSet("$key.excluded", hidden)
        editor.apply()
        revision++
    }

    internal fun localOrder(ref: PlaylistRef): List<String> {
        val raw = prefs.getString(ref.storageKey + ".order", null) ?: return emptyList()
        return runCatching { val a = JSONArray(raw); List(a.length()) { a.getString(it) } }.getOrDefault(emptyList())
    }

    internal fun setLocalOrder(ref: PlaylistRef, keys: List<String>) {
        val key = ref.storageKey + ".order"
        val editor = prefs.edit()
        if (keys.isEmpty()) editor.remove(key) else editor.putString(key, JSONArray(keys.distinct()).toString())
        editor.apply()
        revision++
    }

    internal fun setSaved(tracks: List<Song>, target: Boolean) {
        val changed = tracks.distinctBy(Song::key).filter { isSaved(it.key) != target }
        if (changed.isEmpty()) return
        val keys = changed.mapTo(hashSetOf(), Song::key)
        favoriteKeys = if (target) favoriteKeys + keys else favoriteKeys - keys
        if (target) saveWorkshopSongs(changed)
        val editor = prefs.edit().putStringSet("favorites", favoriteKeys)
        val now = System.currentTimeMillis()
        changed.forEachIndexed { index, song ->
            if (target) editor.putLong("savedAt.${song.key}", now - index)
            else editor.remove("savedAt.${song.key}")
        }
        editor.apply()
        revision++
    }

    internal fun additions(ref: PlaylistRef): List<String> {
        val raw = prefs.getString(ref.storageKey, null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { a.getString(it) }.distinct()
        }.getOrDefault(emptyList())
    }

    internal fun setAdditions(ref: PlaylistRef, keys: List<String>) {
        val editor = prefs.edit()
        if (keys.isEmpty()) editor.remove(ref.storageKey)
        else editor.putString(ref.storageKey, JSONArray(keys.distinct()).toString())
        editor.apply()
        revision++
    }

    fun playlists(): List<LocalPlaylist> = decodeLocalPlaylists(prefs.getString("playlists", null))
    fun savePlaylists(playlists: List<LocalPlaylist>) {
        AppJournal.activity("PLAYLIST_SAVE", "local_count=${playlists.size}")
        val data = JSONArray()
        playlists.forEach { data.put(JSONObject().put("id", it.id).put("name", it.name).put("songs", JSONArray(it.songKeys))) }
        val localKeys = playlists.mapTo(hashSetOf()) { "local:${it.id}" }
        val kept = pins().filterNot { it.startsWith("local:") && it !in localKeys }.toSet()
        prefs.edit().putString("playlists", data.toString()).putStringSet("sonora.pins", kept).apply()
        revision++
    }
    fun searchHistory(): List<String> = runCatching {
        val array = JSONArray(prefs.getString("search_history", "[]"))
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optString(i).trim()
                if (item.isNotEmpty() && item !in this) add(item)
            }
        }
    }.getOrDefault(emptyList())
    fun saveSearchHistory(entries: List<String>) {
        val data = JSONArray()
        entries.forEach { data.put(it) }
        prefs.edit().putString("search_history", data.toString()).apply()
        revision++
    }
}

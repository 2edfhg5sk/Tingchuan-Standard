package btm.m.auraplayer

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.compose.runtime.*
import btm.m.auraplayer.data.*
import btm.m.auraplayer.tags.PlaybackTags
import btm.m.auraplayer.tags.TagJournal
import btm.m.auraplayer.tags.TagReceipt
import btm.m.auraplayer.tags.LocalAudioTags
import btm.m.auraplayer.lyrics.CUSTOM_LYRIC_SCALE_RANGE
import btm.m.auraplayer.lyrics.LlmTranslationCacheEntry
import btm.m.auraplayer.lyrics.LlmTranslationConfig
import btm.m.auraplayer.lyrics.LlmTranslator
import btm.m.auraplayer.playback.PlaybackService
import btm.m.auraplayer.playback.PLAYBACK_SPEED_RANGE
import btm.m.auraplayer.playback.SleepTimerEnd
import btm.m.auraplayer.ui.tr
import kotlinx.coroutines.*
import btm.m.auraplayer.playback.StreamQuality
import btm.m.auraplayer.playback.AudioDetails
import btm.m.auraplayer.ui.player.qualityName
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import coil3.SingletonImageLoader
import coil3.request.ImageRequest

internal const val HEARTBEAT_PLAYBACK_MODE = 3
internal const val ROAMING_PLAYBACK_MODE = 4

internal enum class LlmRegenerationStatus { Started, Succeeded, Failed, SetupRequired }

internal data class LlmRegenerationNotice(val status: LlmRegenerationStatus, val songTitle: String)

class AuraViewModel(application: Application) : AndroidViewModel(application) {
    private data class HeartbeatQueue(
        val items: List<MediaItem>, val index: Int, val positionMs: Long, val content: CloudPlaylistContent?,
    )

    private companion object {
        var originalHeartbeatQueue: HeartbeatQueue? = null
        var roamingModeActive: Boolean = false
        var lastExitedRoamingAtMs: Long = 0L
    }

    val app = application as AuraApplication
    internal val interests by lazy { InterestStore(app) }
    internal val tasteCache = btm.m.auraplayer.data.TasteCache()
    internal val favoriteSamples = FavoriteSamples()
    internal fun knownLikedSongs(): List<Song> = if (account == null || !cloudLikesReady) emptyList()
        else knownSongs.values.filter { it.netease && it.id in cloudLikedIds }.take(500)
    internal val conceptAccount = CatalogAccount(app, KG, viewModelScope)
    internal val sodaAccount = CatalogAccount(app, QS, viewModelScope)
    private val extraAccounts = listOf(KW,BD).associateWith { CatalogAccount(app,it,viewModelScope) }
    internal fun catalogAccount(id:String) = when(id) { KG -> conceptAccount; QS -> sodaAccount; else -> extraAccounts.getValue(id) }
    val settings get() = app.settings
    val history get() = app.history
    val lyricBookmarks get() = app.lyricBookmarks
    val songSort = SongSortSettings(application)
    val playlistSort = PlaylistSortSettings(application)
    var sortedSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var roamingPreviewSong by mutableStateOf<Song?>(null); private set
    private var roamingBatch: List<Song> = emptyList()
    private var roamingRefreshJob: Job? = null
    private var roamingLoadMoreJob: Job? = null
    private var sortJob: Job? = null
    fun sortSongs(order: SongSort) { songSort.update(order); updateSortedSongs() }
    fun playlistSortOrder(collectionKey: String): SongSort = playlistSort.orderFor(collectionKey)
    fun setPlaylistSortOrder(collectionKey: String, order: SongSort) { playlistSort.update(collectionKey, order) }
    private fun updateSortedSongs() {
        sortJob?.cancel()
        val source = songs
        val order = songSort.order
        sortJob = viewModelScope.launch { sortedSongs = withContext(Dispatchers.Default) { order.apply(source) } }
    }
    var songs by mutableStateOf<List<Song>>(emptyList()); private set
    private val blockedSongsStore = BlockedSongsStore(application)
    var blockedSongs by mutableStateOf(blockedSongsStore.load()); private set
    var manualImportCount by mutableIntStateOf(ManualImportStore(application).count()); private set
    var scanning by mutableStateOf(false); private set
    var hasPermission by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var account by mutableStateOf<CloudAccount?>(null); private set
    var cloudVipInfo by mutableStateOf(CloudVipInfo()); private set
    var savedAccounts by mutableStateOf<List<StoredCloudAccount>>(emptyList()); private set
    var cloudPlaylists by mutableStateOf<List<CloudPlaylist>>(emptyList()); private set
    var cloudPlaylistsLoading by mutableStateOf(false); private set
    var cloudPlaylistsFailed by mutableStateOf(false); private set
    var cloudPlaylistsHasMore by mutableStateOf(false); private set
    var cloudPurchasedAlbums by mutableStateOf<List<CloudPurchasedAlbum>>(emptyList()); private set
    var cloudPurchasedAlbumsLoading by mutableStateOf(false); private set
    var cloudPurchasedAlbumsFailed by mutableStateOf(false); private set
    var cloudPurchasedAlbumsHasMore by mutableStateOf(false); private set
    var cloudPurchasedAlbumsTotal by mutableIntStateOf(0); private set
    var cloudPurchasedSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var cloudPurchasedSongsLoading by mutableStateOf(false); private set
    var cloudPurchasedSongsFailed by mutableStateOf(false); private set
    var cloudPurchasedSongsHasMore by mutableStateOf(false); private set
    var cloudPurchasedSongsTotal by mutableIntStateOf(0); private set
    var cloudFollowsPreview by mutableStateOf<List<CloudFollow>>(emptyList()); private set
    var cloudFollowsTotal by mutableIntStateOf(0); private set
    internal var cloudDriveArtwork by mutableStateOf<String?>(null); private set
    private var cloudDriveArtworkJob: Job? = null
    private var cloudPurchasedAlbumsOffset = 0
    private var cloudPurchasedSongsOffset = 0
    private var cloudPurchasedAlbumsJob: Job? = null
    private var cloudPurchasedSongsJob: Job? = null
    private var cloudHubExtrasJob: Job? = null
    private var cloudHubExtrasUserId: Long? = null
    var cloudHomeItems by mutableStateOf<List<CloudHomeItem>>(emptyList()); private set
    var cloudDiscoverAlbums by mutableStateOf<List<CloudHomeItem>>(emptyList()); private set
    var cloudDiscoverAlbumsRefreshing by mutableStateOf(false); private set
    var cloudHomeCharts by mutableStateOf<List<NeteaseChartItem>>(NeteaseChartCatalog.defaultHomeItems()); private set
    var cloudChartsByGroup by mutableStateOf<Map<NeteaseChartGroup, List<NeteaseChartItem>>>(NeteaseChartCatalog.defaultGroupedItems()); private set
    var cloudChartsLoading by mutableStateOf(false); private set
    var cloudChartsFailed by mutableStateOf(false); private set
    var cloudRecommendedPlaylists by mutableStateOf<List<CloudHomeItem>>(emptyList()); private set
    var cloudFollowedAlbums by mutableStateOf<List<CloudHomeItem>>(emptyList()); private set
    var cloudHomeLoading by mutableStateOf(false); private set
    var cloudHomeFailed by mutableStateOf(false); private set
    var cloudRecentSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var cloudRankPreviewSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var cloudDailySongs by mutableStateOf<List<Song>>(emptyList()); private set
    var cloudPublicBanners by mutableStateOf<List<CloudHomeItem>>(emptyList()); private set
    var heartbeatLoading by mutableStateOf(false); private set
    var listeningRankWeek by mutableStateOf(false); private set
    private var cloudHomeJob: Job? = null
    private var cloudChartsJob: Job? = null
    private var cloudChartsHydrated = false
    private var cloudHomePlayJob: Job? = null
    private var dailySongsJob: Deferred<List<Song>?>? = null
    private var dailySongsUserId: Long? = null
    private var cloudHomeUserId: Long? = null
    private var cloudHomeLoadedAtMs: Long = 0L
    private var cloudRecommendedSinglesCache: List<Song> = emptyList()
    private var cloudRecommendedSinglesUserId: Long? = null
    private var rankPreviewJob: Job? = null
    private var heartbeatJob: Job? = null
    private var tasteProfile: NeteaseTasteProfile? = null
    private var tasteProfileJob: Deferred<NeteaseTasteProfile?>? = null
    private var tasteProfileKey: Pair<Int, Long>? = null
    private var tasteProfileStoreRevision: Int = -1
    private var discoverAlbumsJob: Job? = null
    private var cloudPlaylistOffset = 0
    private var cloudPlaylistRetryReset = false
    private var cloudPlaylistRetryRefresh = false
    private var cloudPlaylistJob: Job? = null
    var cloudCollection by mutableStateOf<CloudPlaylistContent?>(null); private set
    private val cloudContents = linkedMapOf<Long, CloudPlaylistContent>()
    private var queueLocalKeys: Set<String> = emptySet()
    private var queueFillFailures = 0
    private var queueFillRetryAtMs = 0L
    private var queueFillLastTrackKey: String? = null
    private var queueFillSameTrackCount = 0
    private var cloudQueue: CloudPlaylistContent? = null
        set(value) {
            field = value
            queueLocalKeys = emptySet()
            queueFillFailures = 0
            queueFillRetryAtMs = 0L
            queueFillLastTrackKey = null
            queueFillSameTrackCount = 0
        }
    var cloudBusy by mutableStateOf(false); private set
    var loginMessage by mutableStateOf(""); private set
    var smsRemaining by mutableIntStateOf(0); private set
    var current by mutableStateOf<Song?>(null); private set
    private val activeCast get() = PlaybackService.activeInstance?.casting?.takeIf { it.selected }
    private var localPlaying by mutableStateOf(false)
    private var localRequested by mutableStateOf(false)
    val playing get() = activeCast?.state?.value?.let { !it.paused && !it.busy } ?: localPlaying
    val playbackRequested get() = activeCast?.state?.value?.let { !it.paused } ?: localRequested
    val playbackPreferences = btm.m.auraplayer.playback.PlaybackPreferences(application)
    var neteaseQuality by mutableStateOf(playbackPreferences.neteaseQuality); private set
    var qqQuality by mutableStateOf(playbackPreferences.qqQuality); private set
    internal val decodedQuality: StreamQuality? get() = SourceQuality.decoded(streamInfo)
    val quality: btm.m.auraplayer.playback.StreamQuality
        get() = current?.takeIf { it.isCatalog }?.let { CatalogClient.quality(app,it.provider) } ?: if (current?.isQq == true) qqQuality else neteaseQuality
    var cellularQuality by mutableStateOf(playbackPreferences.cellularQuality); private set
    var wifiOnlyMotionCover by mutableStateOf(playbackPreferences.wifiOnlyMotionCover); private set
    var audioCacheMaxMb by mutableIntStateOf(playbackPreferences.audioCacheMaxMb); private set
    var showTranslation by mutableStateOf(playbackPreferences.translation); private set
    var showPronunciation by mutableStateOf(playbackPreferences.pronunciation); private set
    var lyricTranslationSource by mutableStateOf(playbackPreferences.translationSource); private set
    var hasDualTranslationSources by mutableStateOf(false); private set
    private var resolvedLyricsVariant: btm.m.auraplayer.lyrics.ResolvedLyrics? = null
    private val lyricPreferences = btm.m.auraplayer.lyrics.LyricPreferences(application)
    val lyricReaderPreferences = btm.m.auraplayer.lyrics.LyricReaderPreferences(application)
    var lyricSize by mutableStateOf(lyricPreferences.size); private set
    internal var usesCustomLyricScale by mutableStateOf(lyricPreferences.usesCustomScale); private set
    internal var customLyricScale by mutableFloatStateOf(lyricPreferences.customScale); private set
    internal val playerLyricScale: Float
        get() = if (usesCustomLyricScale) btm.m.auraplayer.lyrics.LyricSize.REGULAR.scale * customLyricScale else lyricSize.scale

    fun changeLyricSize(value: btm.m.auraplayer.lyrics.LyricSize) {
        lyricSize = value; lyricPreferences.size = value
        usesCustomLyricScale = false
    }
    internal fun changeCustomLyricScale(value: Float) {
        if (value !in CUSTOM_LYRIC_SCALE_RANGE || (usesCustomLyricScale && value == customLyricScale)) return
        lyricPreferences.customScale = value
        customLyricScale = value
        usesCustomLyricScale = true
    }
    fun rememberSongForLyrics(song: btm.m.auraplayer.data.Song) { knownSongs[song.key] = song }
    fun songForLyrics(key: String): btm.m.auraplayer.data.Song? = knownSongs[key] ?: current?.takeIf { it.key == key }
    private var localPosition by mutableLongStateOf(0L)
    var position:Long
        get() = activeCast?.state?.value?.position ?: localPosition
        private set(value) { localPosition=value }
    var duration by mutableLongStateOf(0L); private set
    internal val mixEdition = MixEdition()
    internal val localCandidates = btm.m.auraplayer.data.LocalCandidateCache()
    var queue by mutableStateOf<List<Song>>(emptyList()); private set
    var queueIndex by mutableIntStateOf(-1); private set
    var playbackMode by mutableIntStateOf(0); private set
    var availableQualities by mutableStateOf<List<btm.m.auraplayer.playback.StreamQuality>>(emptyList()); private set
    var qualityLoading by mutableStateOf(false); private set
    var qualityError by mutableStateOf(false); private set
    var qualityDetails by mutableStateOf<List<btm.m.auraplayer.playback.CloudQuality>>(emptyList()); private set
    var playbackSpeed by mutableFloatStateOf(playbackPreferences.speed); private set
    internal var usesCustomPlaybackSpeed by mutableStateOf(playbackPreferences.usesCustomSpeed); private set
    var sleepRemaining by mutableLongStateOf(0L); private set
    internal var sleepTimerEnd by mutableStateOf<SleepTimerEnd?>(null); private set
    var platformDownloadIssue by mutableStateOf(""); private set
    var downloadBusy by mutableStateOf(false); private set
    var downloadedSongs by mutableStateOf<List<Song>>(emptyList()); private set
    private val downloadsPreferences = btm.m.auraplayer.download.MusicDownloads.completedPreferences(application)
    private var downloadsRefresh: Job? = null
    private val downloadsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshDownloadedSongs() }
    var streamInfo by mutableStateOf<btm.m.auraplayer.playback.StreamInfo?>(null); private set
    private var qualityJob: Job? = null
    private var qualitySongKey: String? = null
    var localAudioDetails by mutableStateOf<btm.m.auraplayer.playback.AudioDetails?>(null); private set
    private var localAudioBase: btm.m.auraplayer.playback.AudioDetails? = null
    private var audioJob: Job? = null
    var audioFormat by mutableStateOf<androidx.media3.common.Format?>(null); private set
    var lyrics by mutableStateOf<List<btm.m.auraplayer.lyrics.LyricLine>>(emptyList()); private set
    data class LyricShareDraft(
        val song: Song,
        val lines: List<btm.m.auraplayer.lyrics.LyricLine>,
        val startInPosterStudio: Boolean = true,
        val note: String = "",
    )
    var lyricShareInitialIndex by mutableIntStateOf(-1); private set
    var lyricShareDraft by mutableStateOf<LyricShareDraft?>(null); private set
    fun prepareLyricShare(index: Int) {
        lyricShareDraft = null
        lyricShareInitialIndex = index
    }
    internal fun prepareLyricShareFromReader(song: Song, lines: List<btm.m.auraplayer.lyrics.LyricLine>, index: Int) {
        lyricShareDraft = LyricShareDraft(song, lines, startInPosterStudio = false)
        lyricShareInitialIndex = index
    }
    fun prepareLyricShareFromBookmark(bookmark: LyricBookmark) {
        val resolvedSong = resolveSongForBookmark(bookmark)
        lyricShareInitialIndex = -1
        lyricShareDraft = LyricShareDraft(
            song = resolvedSong,
            lines = bookmark.toLyricLines(),
            startInPosterStudio = true,
            note = bookmark.note.trim(),
        )
    }
    internal fun clearLyricShareDraft(draft: LyricShareDraft) {
        if (lyricShareDraft === draft) lyricShareDraft = null
    }
    fun resolveSongForBookmark(bookmark: LyricBookmark): Song =
        songs.firstOrNull { it.key == bookmark.songKey }
            ?: knownSongs[bookmark.songKey]
            ?: bookmark.toSong()
    fun playSongAtPosition(song: Song, positionMs: Long): Boolean {
        val player = controller ?: run {
            error = tr("player_connecting", "播放服务正在连接，请稍后重试")
            return false
        }
        val targetPosition = positionMs.coerceAtLeast(0L)
        if (current?.key == song.key) {
            val clamped = if (duration > 0L) targetPosition.coerceIn(0L, duration) else targetPosition
            player.seekTo(clamped)
            position = clamped
            if (!player.isPlaying) {
                player.prepare()
                player.play()
            }
            return true
        }
        cancelHeartbeat()
        originalHeartbeatQueue = null
        roamingModeActive = false
        lastExitedRoamingAtMs = 0L
        roamingRefreshJob?.cancel()
        roamingLoadMoreJob?.cancel()
        if (playbackMode == HEARTBEAT_PLAYBACK_MODE || playbackMode == ROAMING_PLAYBACK_MODE) playbackMode = 0
        cloudQueue = null
        val queueSongs = if (!song.cloud && sortedSongs.any { it.key == song.key }) sortedSongs else listOf(song)
        val startIndex = queueSongs.indexOfFirst { it.key == song.key }.coerceAtLeast(0)
        knownSongs.putAll(queueSongs.associateBy { it.key })
        val items = queueSongs.map { mediaItem(it, 0L) }
        playbackMode = when {
            player.repeatMode == Player.REPEAT_MODE_ONE -> 2
            player.shuffleModeEnabled -> 1
            else -> 0
        }
        player.setMediaItems(items, startIndex, targetPosition)
        position = targetPosition
        player.prepare()
        player.play()
        return true
    }
    var lyricsLoading by mutableStateOf(false); private set
    private val lyricRepository get() = app.lyricsRepository
    private var lyricJob: Job? = null
    private var lyricKey: String? = null
    private var lyricIdentity: List<Any?>? = null
    private var lyricGeneration = 0L
    var buffering by mutableStateOf(false); private set
    var collection by mutableStateOf<MusicCollection?>(null); private set
    private val collectionDestinations = mutableStateMapOf<Long, CollectionDestination>()
    private var collectionSerial = 0L
    var activeCollectionId by mutableLongStateOf(0L); private set
    val collectionDestinationIds get() = collectionDestinations.keys.toSet()
    fun collectionDestination(id: Long) = collectionDestinations[id]
    var directory by mutableStateOf<MusicDirectory?>(null); private set
    var searchQuery by mutableStateOf(""); private set
    var searchResults by mutableStateOf<List<Song>>(emptyList()); private set
    var searching by mutableStateOf(false); private set
    var searchHasMore by mutableStateOf(false); private set
    var searchLoadingMore by mutableStateOf(false); private set
    var searchLoadMoreFailed by mutableStateOf(false); private set
    private var cloudSearchOffset = 0
    private var searchJob: Job? = null
    private var cloudJob: Job? = null
    private var scanJob: Job? = null
    private var catalogSearchOverride by mutableStateOf<String?>(null)
    internal val searchSource: String get() = catalogSearchOverride ?: settings.value.cloudSearchSource
    var searchCloud by mutableStateOf(false); private set
    var searchCategory by mutableStateOf(SearchCategory.ALL); private set
    var searchHits by mutableStateOf<List<MusicSearchHit>>(emptyList()); private set
    var searchHistory by mutableStateOf<List<String>>(emptyList()); private set
    private val queries = MutableStateFlow(MusicSearchRequest())
    private var searchRevision = 0
    var cloudLikedIds by mutableStateOf<Set<Long>>(emptySet()); private set
    private fun refreshSystemHeart() = btm.m.auraplayer.playback.PlaybackService.activeInstance?.syncMediaButtonPreferences(true)
    var cloudLikesReady by mutableStateOf(false); private set
    /** Server-confirmed NetEase liked ids (separate from optimistic [cloudLikedIds]). */
    private var cloudLikedConfirmed: Set<Long>? = null
    private var likesJob: Job? = null
    /** 可选网易云云端收藏写入：最近一次请求目标（写入中再次切换合并为最后一次）+ 进行中的歌曲 id。 */
    private val likeDesired = mutableMapOf<Long, Boolean>()
    private val liking = mutableSetOf<Long>()

    // ── 酷狗概念版云端「我喜欢」（只读）──
    // 云端回传已去除，只读取账号「我喜欢」歌单并把其中曲目并入本机收藏/原子岛喜欢列表。
    var kugouLikedSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var kugouLikedKeys by mutableStateOf<Set<String>>(emptySet()); private set
    var kugouLikedLoading by mutableStateOf(false); private set
    /** KG 云端「我喜欢」里被用户在本机取消收藏的曲目（只读云收藏无法回写云端，用本机覆盖态表达取消）。 */
    private var kugouMutedLikes by mutableStateOf<Set<String>>(emptySet()); private set
    private var kugouMutedOwner: String? = null
    private var kugouLikedOwner: String? = null
    private var kugouLikedJob: Job? = null
    private var kugouLikedSyncedRevision = -1
    private fun refreshKugouLiked(force: Boolean = false) {
        if (!cloudEnabled || !conceptAccount.saved || conceptAccount.profile == null ||
            KG !in settings.value.activePlatforms) return
        if (!force && kugouLikedOwner == conceptAccount.profile?.id &&
            kugouLikedSyncedRevision == conceptAccount.revision) return
        // 账号/同步周期变化时替换旧任务；并发触发不重复发出请求。
        if (!force && kugouLikedJob?.isActive == true && kugouLikedOwner == conceptAccount.profile?.id &&
            kugouLikedSyncedRevision == conceptAccount.revision) return
        kugouLikedLoading = true
        val generation = cloudGeneration
        kugouLikedJob?.cancel()
        kugouLikedJob = viewModelScope.launch {
            try {
                val account = conceptAccount
                val owner = account.profile?.id ?: return@launch
                val liked = account.profile?.lists?.firstOrNull { it.liked } ?: return@launch
                val rows = LinkedHashMap<String, Song>()
                var offset = 0
                var pages = 0
                while (pages < 8 && rows.size < 600) {
                    val page = runCatching { account.tracks(liked, offset) }.getOrNull() ?: break
                    page.items.forEach { rows.putIfAbsent(it.key, it) }
                    pages++
                    if (!page.hasMore || page.items.isEmpty() || page.nextOffset <= offset) break
                    offset = page.nextOffset
                }
                if (generation == cloudGeneration && conceptAccount.saved && conceptAccount.profile?.id == owner) {
                    if (kugouMutedOwner != owner) loadKugouMuted(owner)
                    kugouLikedSongs = rows.values.toList()
                    kugouLikedKeys = rows.keys.toSet()
                    kugouLikedOwner = owner
                    kugouLikedSyncedRevision = conceptAccount.revision
                    refreshSystemHeart()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* 只读合并失败不影响本机收藏与播放 */ }
            finally { kugouLikedLoading = false }
        }
    }
    private fun clearKugouLiked() {
        kugouLikedJob?.cancel(); kugouLikedJob = null
        kugouLikedSongs = emptyList(); kugouLikedKeys = emptySet()
        kugouLikedOwner = null; kugouLikedSyncedRevision = -1; kugouLikedLoading = false
        kugouMutedLikes = emptySet(); kugouMutedOwner = null
    }
    var followedArtistStates by mutableStateOf<Map<Long, Boolean>>(emptyMap()); private set
    private val followingArtists = mutableSetOf<Long>()
    var subscribedAlbums by mutableStateOf<List<CatalogAlbum>>(emptyList()); private set
    var subscribedAlbumStates by mutableStateOf<Map<String, Boolean>>(emptyMap()); private set
    private val subscribingAlbums = mutableSetOf<String>()
    var subscribedAlbumsLoading by mutableStateOf(false); private set
    var subscribedAlbumsFailed by mutableStateOf(false); private set
    var subscribedAlbumsHasMore by mutableStateOf(false); private set
    private var subscribedAlbumOffset = 0
    private var subscribedAlbumJob: Job? = null
    private val albumTracksCache = object : LinkedHashMap<Pair<String, Long>, List<Song>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Long>, List<Song>>?) = size > 256
    }
    private val attemptedAlbumTrackIds = mutableSetOf<Pair<String, Long>>()
    private var cloudGeneration = 0
    val cloudEnabled get() = !settings.value.cloudDisabled
    /** 可选云端写：仅在账号已登录且用户显式开启时才会真正写入平台云端，默认关闭。 */
    internal val neteaseCloudWriteAllowed get() = cloudEnabled && settings.value.neteaseCloudWriteEnabled && account != null
    internal val qqCloudWriteAllowed get() = cloudEnabled && settings.value.qqCloudWriteEnabled && qqHasSession()
    /** 最近一次云端写失败提示（供 UI 反馈，不改变原有错误对话框）。 */
    var cloudWriteMessage by mutableStateOf(""); private set
    fun dismissCloudWriteMessage() { cloudWriteMessage = "" }
    private val playlistWrites = mutableSetOf<Pair<PlaylistRef, String>>()
    internal val showLocalCloudUpload get() = cloudEnabled && settings.value.neteaseShowCloudUpload
    internal var neteaseCloudUploadProgress by mutableStateOf<Pair<Int, Int>?>(null); private set
    private var neteaseCloudUploadJob: Job? = null
    var qqAccount by mutableStateOf<CloudAccount?>(null); private set
    var qqVipInfo by mutableStateOf(CloudVipInfo()); private set
    var savedQqAccounts by mutableStateOf<List<StoredCloudAccount>>(emptyList()); private set
    var qqPlaylists by mutableStateOf<List<CloudPlaylist>>(emptyList()); private set
    var qqSubscribedAlbums by mutableStateOf<List<CatalogAlbum>>(emptyList()); private set
    var qqPurchasedAlbums by mutableStateOf<List<CloudPurchasedAlbum>>(emptyList()); private set
    var qqPurchasedSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var qqRecommended by mutableStateOf<List<CloudPlaylist>>(emptyList()); private set
    var qqLoading by mutableStateOf(false); private set
    var qqBusy by mutableStateOf(false); private set
    var qqFailed by mutableStateOf(false); private set
    var qqMessage by mutableStateOf(""); private set
    internal var qqCharts by mutableStateOf<List<QqChartGroup>>(emptyList()); private set
    var qqChartsLoading by mutableStateOf(false); private set
    var qqChartsFailed by mutableStateOf(false); private set
    var qqDiscoverAlbums by mutableStateOf<List<CatalogAlbum>>(emptyList()); private set
    var qqDiscoverAlbumsLoading by mutableStateOf(false); private set
    var qqDiscoverAlbumsFailed by mutableStateOf(false); private set
    private var qqJob: Job? = null
    private var qqAccountJob: Job? = null
    private var qqChartsJob: Job? = null
    private var qqDiscoverAlbumsJob: Job? = null
    private var qqGeneration = 0
    internal var qqDailySongs by mutableStateOf<List<Song>>(emptyList()); private set
    internal var qqNewSongs by mutableStateOf<List<Song>>(emptyList()); private set
    internal var qqCollectedPlaylist by mutableStateOf<QqCollectedPlaylist?>(null); private set
    internal var qqSpotlightLoading by mutableStateOf(false); private set
    private var qqSpotlightLoaded = false
    private var qqSpotlightJob: Job? = null
    private var qqHomePlayJob: Job? = null
    // ── QQ 音乐云端「我喜欢」（只读）：服务器对「我喜欢」写入强制 AG-1 签名，无法回传，
    // 因此只读取账号「我喜欢」歌单并入本机收藏/原子岛喜欢列表，本机取消用 muted 覆盖。 ──
    var qqLikedSongs by mutableStateOf<List<Song>>(emptyList()); private set
    var qqLikedKeys by mutableStateOf<Set<String>>(emptySet()); private set
    var qqLikedLoading by mutableStateOf(false); private set
    private var qqLikedOwner: String? = null
    private var qqLikedSourceKey: String? = null
    private var qqLikedJob: Job? = null
    internal var qqMutedLikes by mutableStateOf<Set<String>>(emptySet()); private set
    private var qqMutedOwner: String? = null

    private fun qqOwnerKey(): String =
        app.qq.userUin().ifBlank { qqAccount?.userId?.toString().orEmpty() }

    internal fun qqHasSession(): Boolean =
        qqAccount != null || app.qqCookie.isNotBlank() || app.qq.userUin().isNotBlank()

    internal fun qqWritablePlaylists(): List<CloudPlaylist> {
        val owner = qqOwnerKey()
        if (!qqHasSession() || owner.isBlank()) return emptyList()
        val ownerId = owner.toLongOrNull() ?: 0L
        return qqPlaylists.filter { row ->
            row.specialType != 5 && row.dirId > 0L && row.dirId != 201L &&
                (ownerId <= 0L || row.creatorId == 0L || row.creatorId == ownerId)
        }
    }

    private fun refreshQqLiked(force: Boolean = false) {
        if (!cloudEnabled || PROVIDER_QQ !in settings.value.activePlatforms) return
        val owner = qqOwnerKey()
        val hasUser = qqHasSession()
        val liked = qqPlaylists.firstOrNull { it.specialType == 5 }?.id ?: 0L
        val sourceKey = "$owner:$liked"
        if (!hasUser || owner.isBlank() || liked <= 0L) {
            if (qqLikedOwner != null || qqLikedKeys.isNotEmpty() || qqLikedSongs.isNotEmpty()) clearQqLiked()
            return
        }
        if (!force && qqLikedOwner == owner && qqLikedSourceKey == sourceKey) return
        if (!force && qqLikedJob?.isActive == true && qqLikedOwner == owner) return
        qqLikedLoading = true
        val generation = qqGeneration
        val api = qqApiSnapshot()
        qqLikedJob?.cancel()
        qqLikedJob = viewModelScope.launch {
            try {
                val rows = LinkedHashMap<String, Song>()
                var offset = 0
                var pages = 0
                var total: Int? = null
                while (pages < 12 && rows.size < 800) {
                    val page = runCatching { api.playlistSongs(liked, offset, refresh = force && pages == 0) }.getOrNull() ?: break
                    if (page.total != null) total = page.total
                    page.items.forEach { rows.putIfAbsent(it.key, it) }
                    pages++
                    if (!page.hasMore || page.items.isEmpty() || page.nextOffset <= offset) break
                    offset = page.nextOffset
                    if (total != null && offset >= total) break
                }
                if (generation == qqGeneration && hasUser && qqOwnerKey() == owner) {
                    if (qqMutedOwner != owner) loadQqMuted(owner)
                    qqLikedSongs = rows.values.toList()
                    qqLikedKeys = rows.keys.toSet()
                    qqLikedOwner = owner
                    qqLikedSourceKey = sourceKey
                    refreshSystemHeart()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* 只读合并失败不影响本机收藏与播放 */ }
            finally { qqLikedLoading = false }
        }
    }

    private fun clearQqLiked() {
        qqLikedJob?.cancel(); qqLikedJob = null
        qqLikedSongs = emptyList(); qqLikedKeys = emptySet()
        qqLikedOwner = null; qqLikedSourceKey = null; qqLikedLoading = false
        qqMutedLikes = emptySet(); qqMutedOwner = null
    }

    private fun loadQqMuted(owner: String?) {
        val stored = runCatching {
            val all = btm.m.auraplayer.data.CatalogClient.prefs(app).getStringSet("qq.likedMuted", emptySet()).orEmpty()
            all.mapNotNull { entry ->
                val cut = entry.indexOf('\t')
                if (cut < 0) entry else if (entry.substring(0, cut) == owner) entry.substring(cut + 1) else null
            }.toSet()
        }.getOrDefault(emptySet())
        qqMutedOwner = owner
        qqMutedLikes = stored
    }

    private fun storeQqMuted(muted: Set<String>) {
        qqMutedLikes = muted
        val owner = qqMutedOwner
        runCatching {
            val prefs = btm.m.auraplayer.data.CatalogClient.prefs(app)
            val all = prefs.getStringSet("qq.likedMuted", emptySet()).orEmpty()
            val kept = all.filter { entry ->
                val cut = entry.indexOf('\t')
                if (cut < 0) owner == null
                else owner != null && entry.substring(0, cut) == owner
            }
            prefs.edit().putStringSet("qq.likedMuted", (kept + muted.map { if (owner == null) it else "$owner\t$it" }).toSet()).apply()
        }
    }

    internal fun qqCloudLiked(key: String): Boolean = key in qqLikedKeys && key !in qqMutedLikes

    private fun resolveQqDirId(playlist: CloudPlaylist): Long {
        if (playlist.provider != PROVIDER_QQ) return 0L
        if (playlist.specialType == 5 || playlist.dirId in 201L..206L) return if (playlist.dirId > 0L) playlist.dirId else 201L
        if (playlist.dirId > 0L) return playlist.dirId
        return qqPlaylists.firstOrNull { it.id == playlist.id }?.dirId ?: 0L
    }

    internal fun refreshQqSpotlight(force: Boolean = false) {
        if (!cloudEnabled || qqSpotlightLoading || (!force && qqSpotlightLoaded)) return
        val api = qqApiSnapshot()
        val hasSession = app.qqCookie.isNotBlank() || api.usingCustomEndpoint && qqAccount != null
        qqSpotlightLoading = true
        qqSpotlightJob = viewModelScope.launch {
            try {
                val daily = async {
                    if (hasSession) cloudSection { api.dailySongs() } else emptyList()
                }
                val collected = async { cloudSection { api.mostCollectedPlaylist() } }
                val new = async { cloudSection { api.newSongs() } }
                daily.await()?.let { qqDailySongs = it }
                qqCollectedPlaylist = collected.await() ?: qqCollectedPlaylist
                new.await()?.let { qqNewSongs = it }
                qqSpotlightLoaded = qqNewSongs.isNotEmpty() && qqCollectedPlaylist != null &&
                    (!hasSession || qqDailySongs.isNotEmpty())
            } finally {
                if (isActive) qqSpotlightLoading = false
            }
        }
    }

    internal suspend fun loadQqRecommendedSingles(refresh: Int, previous: Set<String>): List<Song> = coroutineScope {
        val api = qqApiSnapshot()
        val playlists = if (refresh == 0) qqRecommended else qqRecommended.shuffled()
        val radar = async {
            if (api.usingCustomEndpoint) emptyList()
            else cloudSection { api.radarSongs(refresh + 1) }.orEmpty()
        }
        val candidates = playlists.take(3).map { playlist ->
            async {
                cloudSection { api.playlistSongs(playlist.id, refresh = refresh > 0).items }
                    .orEmpty().let { if (refresh == 0) it else it.shuffled() }.take(25)
            }
        }
        (radar.await() + candidates.awaitAll().flatten()).distinctBy { it.key }.sortedBy { it.key in previous }
    }

    internal fun openQqSpotlightSongs(key: String, title: String, tracks: List<Song>, artwork: String) {
        if (!cloudEnabled || tracks.isEmpty()) return
        val playlist = CloudPlaylist(0, title, tracks.size, artwork, provider = PROVIDER_QQ)
        val content = CloudPlaylistContent(playlist, "qq_spotlight").apply {
            songs = tracks
            hasMore = false
        }
        pushCollection(MusicCollection("cloud:qq:" + key, title, "", tracks, artwork), content)
    }

    fun refreshQqCharts(force: Boolean = false) {
        if (!cloudEnabled || qqChartsLoading || (!force && qqCharts.isNotEmpty())) return
        qqChartsLoading = true
        qqChartsFailed = false
        qqChartsJob = viewModelScope.launch {
            try {
                qqCharts = app.qq.charts(refresh = force)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { qqChartsFailed = true }
            finally { if (isActive) qqChartsLoading = false }
        }
    }

    fun refreshQqDiscoverAlbums(force: Boolean = false) {
        if (!cloudEnabled || qqDiscoverAlbumsLoading || (!force && qqDiscoverAlbums.isNotEmpty())) return
        qqDiscoverAlbumsLoading = true
        qqDiscoverAlbumsFailed = false
        qqDiscoverAlbumsJob = viewModelScope.launch {
            try {
                qqDiscoverAlbums = app.qq.discoverAlbums(refresh = force)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { qqDiscoverAlbumsFailed = true }
            finally { if (isActive) qqDiscoverAlbumsLoading = false }
        }
    }

    private fun clearQqDiscovery() {
        qqChartsJob?.cancel()
        qqDiscoverAlbumsJob?.cancel()
        qqSpotlightJob?.cancel()
        qqHomePlayJob?.cancel()
        qqDailySongs = emptyList()
        qqNewSongs = emptyList()
        qqCollectedPlaylist = null
        qqSpotlightLoading = false
        qqSpotlightLoaded = false
        qqCharts = emptyList(); qqChartsLoading = false; qqChartsFailed = false
        qqDiscoverAlbums = emptyList(); qqDiscoverAlbumsLoading = false; qqDiscoverAlbumsFailed = false
        qqVipInfo = CloudVipInfo(); qqSubscribedAlbums = emptyList(); qqPurchasedAlbums = emptyList(); qqPurchasedSongs = emptyList()
    }
    fun refreshQq() = refreshQqLists(force=false)
    fun refreshQqLists(force:Boolean) {
        if (!cloudEnabled || qqLoading) return
        val generation = qqGeneration
        val api = qqApiSnapshot()
        qqLoading = true; qqFailed = false
        qqJob = viewModelScope.launch {
            try {
                val hasUser = qqAccount != null || app.qq.userUin().isNotBlank() || app.qqCookie.isNotBlank()
                val mine = async { if (hasUser) runCatching { api.playlists(refresh=force).items }.getOrNull() else emptyList() }
                val rec = async { runCatching { api.recommendedPlaylists() }.getOrNull() }
                val vip = async { if (hasUser) runCatching { api.vipInfo() }.getOrNull() else CloudVipInfo() }
                val subAlbums = async { if (hasUser) runCatching { api.subscribedAlbums().items }.getOrNull() else emptyList() }
                val boughtAlbums = async { if (hasUser) runCatching { api.purchasedAlbums().items }.getOrNull() else emptyList() }
                val boughtSongs = async { if (hasUser) runCatching { api.purchasedSongs().items }.getOrNull() else emptyList() }
                val vipInfo = vip.await()
                ensureActive()
                if (generation != qqGeneration) return@launch
                if (vipInfo != null) qqVipInfo = vipInfo
                val mineList = mine.await(); val recList = rec.await()
                val subAlbumList = subAlbums.await()
                val boughtList = boughtAlbums.await(); val boughtSongList = boughtSongs.await()
                ensureActive()
                if (generation != qqGeneration) return@launch
                if (mineList == null && recList == null) { qqFailed = true; qqMessage = tr("qq_request_failed", "QQ音乐请求失败，请检查网络或服务地址") }
                else {
                    if(mineList!=null) { qqPlaylists = mineList; refreshQqLiked(force) }
                    qqRecommended = recList.orEmpty()
                    if (subAlbumList != null) qqSubscribedAlbums = subAlbumList
                    if (boughtList != null) qqPurchasedAlbums = boughtList
                    if (boughtSongList != null) qqPurchasedSongs = boughtSongList
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (generation == qqGeneration) qqFailed = true }
            finally { if (generation == qqGeneration) qqLoading = false }
        }
    }
    fun completeQqOfficialLogin(sessionCookie: String, onSuccess: () -> Unit = {}) {
        AppJournal.activity("ACCOUNT_LOGIN", "qq")
        loginTrace("qq", "complete_start", "cookie=${sessionCookie.isNotBlank()}")
        if (!cloudEnabled) { loginTrace("qq", "skip", "cloud_disabled"); return }
        if (qqBusy) { loginTrace("qq", "skip", "busy"); qqMessage = tr("verifying_account", "正在验证账号…"); return }
        val session = QqSession(sessionCookie.trim())
        if (!session.hasCredentials) {
            loginTrace("qq", "verify_failed", "missing_credentials")
            qqMessage = tr("qq_login_failed", "QQ音乐登录验证失败，请重试")
            return
        }
        qqAccountJob?.cancel(); qqJob?.cancel(); qqLoading = false
        val generation = ++qqGeneration
        qqBusy = true
        qqAccountJob = viewModelScope.launch {
            try {
                val cookie = sessionCookie.trim()
                val user = retryLoginRead { QqMusicApi({ "" }, { "" }, { cookie }).account() }
                ensureActive()
                if (generation != qqGeneration) return@launch
                clearQqAccountContent()
                if (app.qqEndpoint.isNotBlank()) app.useQqOfficialService()
                app.saveQqAccount(user, cookie)
                syncSavedQqAccounts()
                qqAccount = user
                qqMessage = tr("login_success", "登录成功")
                loginTrace("qq", "success", "uid=${user.userId}")
                refreshQq()
                onSuccess()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation != qqGeneration) return@launch
                loginTrace("qq", "verify_failed", "${e.javaClass.simpleName}" + if (e is CloudApiException) " status=${e.status}" else "")
                qqMessage = if (e is CloudApiException && e.status == 301) tr("session_expired", "登录已过期，请重新登录")
                else tr("qq_login_failed", "QQ音乐登录验证失败，请重试")
            } finally { if (generation == qqGeneration) qqBusy = false }
        }
    }
    fun logoutQq() {
        AppJournal.activity("ACCOUNT_LOGOUT", "qq")
        resetQqAccountWork()
        app.clearQqSession()
        syncSavedQqAccounts()
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        qqAccount = null; qqPlaylists = emptyList()
        qqMessage = ""
    }
    fun useQqOfficialService() {
        AppJournal.activity("ACCOUNT_MODE", "qq_official")
        val changed = app.qqEndpoint.isNotBlank()
        if (changed) resetQqAccountWork()
        app.useQqOfficialService()
        syncSavedQqAccounts()
        if (changed) { qqAccount = null; qqPlaylists = emptyList() }
        qqMessage = tr("qq_official_mode", "已切换为QQ音乐官方连接")
        refreshQq()
    }
    fun configureQq(endpoint: String, uin: String, cookie: String): Boolean = runCatching {
        val normalized = endpoint.trim().takeIf { it.isNotEmpty() }?.let { NeteaseApi.normalizeEndpoint(it) }.orEmpty()
        resetQqAccountWork()
        app.saveQq(normalized, uin, cookie)
        syncSavedQqAccounts()
        qqAccount = null
        qqMessage = tr("api_saved", "服务地址已保存")
        if (cookie.isNotBlank() || uin.isNotBlank()) validateQqAccount()
        refreshQq()
    }.onFailure { qqMessage = tr("invalid_api", "请输入 HTTPS 地址；自建局域网服务可使用 HTTP") }.isSuccess

    private fun syncSavedQqAccounts() { savedQqAccounts = app.savedQqAccounts() }

    private fun qqApiSnapshot(): QqMusicApi {
        val endpoint = app.qqEndpoint; val uin = app.qqUin; val cookie = app.qqCookie
        return QqMusicApi({ endpoint }, { uin }, { cookie })
    }

    private fun validateQqAccount() {
        if (!cloudEnabled) return
        qqAccountJob?.cancel()
        val generation = qqGeneration
        val cookie = app.qqCookie
        val api = qqApiSnapshot()
        loginTrace("qq", "restore_start", "cookie=${cookie.isNotBlank()}")
        qqAccountJob = viewModelScope.launch {
            try {
                val user = retryLoginRead { api.account() }
                ensureActive()
                if (generation != qqGeneration) return@launch
                if (cookie.isNotBlank()) app.saveQqAccount(user, cookie)
                syncSavedQqAccounts()
                qqAccount = user
                loginTrace("qq", "restore_success", "uid=${user.userId}")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation != qqGeneration) return@launch
                loginTrace("qq", "restore_failed", "${e.javaClass.simpleName}" + if (e is CloudApiException) " status=${e.status}" else "")
                if (e is CloudApiException && e.status == 301) {
                    resetQqAccountWork()
                    app.clearQqSession()
                    syncSavedQqAccounts()
                    qqAccount = null
                    qqMessage = tr("session_expired", "登录已过期，请重新登录")
                } else if (qqMessage.isBlank()) {
                    qqMessage = tr("qq_login_failed", "QQ音乐登录验证失败，请重试")
                }
            }
        }
    }

    fun switchQqCloudAccount(userId: Long) {
        if (!cloudEnabled || savedQqAccounts.none { it.userId == userId } ||
            qqAccount?.userId == userId && app.qqCookie.isNotBlank()) return
        resetQqAccountWork()
        qqAccount = app.switchQqAccount(userId)?.toAccount()
        syncSavedQqAccounts()
        qqMessage = ""
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        refreshQq()
        validateQqAccount()
    }

    fun deleteQqCloudAccount(userId: Long) {
        val wasActive = app.activeStoredQqAccount()?.userId == userId
        if (wasActive) resetQqAccountWork()
        val next = app.removeQqAccount(userId)
        syncSavedQqAccounts()
        if (wasActive) {
            qqAccount = next?.toAccount()
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            qqMessage = if (next == null) tr("logged_out", "已退出登录") else ""
            refreshQq()
            if (next != null) validateQqAccount()
        }
    }

    private fun resetQqAccountWork() {
        qqGeneration++
        qqAccountJob?.cancel(); qqJob?.cancel()
        qqBusy = false; qqLoading = false; qqFailed = false
        clearQqAccountContent()
    }

    private fun clearQqAccountContent() {
        clearQqDiscovery()
        clearQqLiked()
        qqPlaylists = emptyList(); qqRecommended = emptyList()
        val ids = collectionDestinations.filterValues { it.cloud?.playlist?.provider == PROVIDER_QQ }.keys.toSet()
        ids.forEach { id ->
            collectionDestinations.remove(id)?.cloud?.let {
                it.job?.cancel(); it.albumsJob?.cancel(); it.albumTracksJob?.cancel()
            }
        }
        albumTracksCache.keys.removeAll { it.first == PROVIDER_QQ }
        attemptedAlbumTrackIds.removeAll { it.first == PROVIDER_QQ }
        subscribedAlbumStates = subscribedAlbumStates.filterKeys { !it.startsWith("cloud:album:qq:") }
        cloudContents.filterValues { it.playlist.provider == PROVIDER_QQ }.keys.toList().forEach { cloudContents.remove(it)?.job?.cancel() }
        if (cloudQueue?.playlist?.provider == PROVIDER_QQ) { cloudQueue?.job?.cancel(); cloudQueue = null }
        if (activeCollectionId in ids) {
            val previous = collectionDestinations.maxByOrNull { it.key }?.value
            collection = previous?.collection; cloudCollection = previous?.cloud; activeCollectionId = previous?.id ?: 0L
        }
        controller?.let { player ->
            if (player.currentMediaItem?.mediaId?.startsWith("cloud:qq:") == true) player.pause()
            for (index in player.mediaItemCount - 1 downTo 0) {
                if (player.getMediaItemAt(index).mediaId.startsWith("cloud:qq:")) player.removeMediaItem(index)
            }
        }
        if (searchCloud && searchSource == "qq") submitSearch()
    }
    /** Pure local mode: stop every cloud job, drop cloud queue entries and forget in-memory cloud state. */
    private fun shutdownCloud() {
        qualityPrompt=null; manualTarget=null; matchedQuality=null; manualSourceJob?.cancel()
        rescue?.cancel()
        warmNext?.cancel()
        fileJobs.values.toList().forEach { it.cancel() }
        leaveHeartbeat()
        cloudGeneration++
        cloudJob?.cancel(); qqGeneration++; qqAccountJob?.cancel(); qqJob?.cancel(); qqLoading = false; qqBusy = false
        clearQqDiscovery()
        queries.value.takeIf { it.cloud }?.let { searchCloud = false; submitSearch() }
        controller?.let { player ->
            val keep = (0 until player.mediaItemCount).filter { !songFor(player.getMediaItemAt(it)).cloud }
            if (keep.size != player.mediaItemCount) {
                if (current?.cloud == true) player.stop()
                for (index in (0 until player.mediaItemCount).reversed()) if (index !in keep) player.removeMediaItem(index)
            }
        }
        resetCloudPaging()
        cloudPlaylists = emptyList(); qqPlaylists = emptyList(); qqRecommended = emptyList(); cloudBusy = false
    }
    private var controller: MediaController? = null
    private val knownSongs = mutableMapOf<String, Song>()
    private val artistArtworkCache = mutableStateMapOf<Long, String>()
    private val songArtistCache = mutableMapOf<String, List<SongArtist>>()
    private val cloudCreditsSongSeeds = mutableMapOf<Long, Song>()
    private val songCreditsCache = mutableMapOf<Long, SongCreditsData>()
    private val commentSongSeeds = LinkedHashMap<String, Song>(16, .75f, true)
    private val mvSongSeeds = LinkedHashMap<String, Song>(16, .75f, true)
    private val mvProbeCache = btm.m.auraplayer.data.MvAvailabilityCache()
    private var mvProbeJob: Job? = null
    private var mvProbeKey: String? = null
    private var mvProbeState by mutableStateOf(btm.m.auraplayer.data.MvAvailability.UNKNOWN)
    /** Availability of the current song's MV, filled by a background probe while it plays. */
    internal val mvAvailability: btm.m.auraplayer.data.MvAvailability get() = mvProbeState
    // 列表级 MV 徽标：按候选 key 批量静默探测，结论写入每首歌独立的 Compose 状态（LruCache 有界）。
    private val mvBadgeStates = object : android.util.LruCache<String, MutableState<Boolean>>(2048) {}
    private val mvBadgeRequests = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private val mvBadgeInFlight = HashSet<String>()
    private val mvBadgeQueued = HashSet<String>()
    private val mvBadgeFailedAt = HashMap<String, Long>()
    private var mvBadgeWorker: Job? = null
    private var mvBadgeVersion by mutableStateOf(0)
    private val mvBadgeSeeds = object : LinkedHashMap<String, Song>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Song>?) = size > 512
    }
    private val commentsCache = btm.m.auraplayer.data.CommentWindow()
    private val prefetchedArtists = mutableSetOf<Long>()
    private var lastCurrentKey: String? = null
    private val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    private var reportedStream: String? = null
    private var upgradeJob: Job? = null
    private var upgradeChecked = false
    private fun defaultFor(song: Song): StreamQuality {
        val requested = if (song.isCatalog) CatalogClient.quality(app, song.provider)
            else if (song.isQq) qqQuality else neteaseQuality
        return playbackPreferences.effectiveQuality(requested, NetworkTrafficPolicy.isMetered(app))
    }
    private fun checkDefault(player: Player, song: Song, info: btm.m.auraplayer.playback.StreamInfo) {
        if (RoutePolicy.fast(app,song)) return
        if (upgradeChecked || !player.isPlaying || !song.cloud || song.duration <= 0 ||
            MixRank.source(song) !in nativeSources || info.isTrial || qualityPrompt != null ||
            manualTarget != null || manualSourceJob?.isActive == true || pendingInput != null ||
            requestedInputQuality != null || rescue?.isActive == true) return
        val base = DefaultUpgrade.rank(info) ?: return
        upgradeChecked = true
        val target = defaultFor(song)
        if (!DefaultUpgrade.shouldAutoProbe(base, target, sourceInput)) return
        val slot = player.currentMediaItemIndex
        val priorToken = lastTransport
        val sourceTrack = playbackAttempt?.takeIf { it.token == priorToken }?.sourceTrack
        // Membership protects the working official stream, not a fallback from a failed request.
        fun eligible() = ManualQuality.automaticAllowed(hasPlaybackMembership(song),
            FusionSearch.matching(this, song), sourceTrack != null && playbackAttempt?.token == priorToken)
        fun valid() = cloudEnabled && eligible() && MixRank.source(song) in settings.value.activePlatforms &&
            app.getSharedPreferences("fusion.tools",0).getBoolean("match",true) &&
            player.currentMediaItemIndex == slot && player.currentMediaItem?.mediaId == song.key &&
            player.isPlaying && player.playerError == null && lastTransport == priorToken &&
            qualityPrompt == null && manualTarget == null && manualSourceJob?.isActive != true &&
            player.currentPosition + 15000 < song.duration && defaultFor(song) == target &&
            streamInfo?.let(DefaultUpgrade::rank) == base
        if (!valid()) return
        upgradeJob = viewModelScope.launch {
            delay(1800)
            if (!valid()) return@launch
            val wanted = qualityName(target, song.isQq)
            AppJournal.record(AppEvent.SOURCE_PREPARE, MixRank.source(song), target.ordinal)
            val pick = try {
                DefaultUpgrade.find(this@AuraViewModel, song, target, base, sourceTrack, independentOnly, ::valid)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            ensureActive()
            if (!valid()) {
                AppJournal.record(AppEvent.SOURCE_CANCELLED, MixRank.source(song), target.ordinal)
                return@launch
            }
            if (pick == null || !FusionSearch.matching(this@AuraViewModel, song) || MixRank.source(pick.track) !in settings.value.activePlatforms ||
                (pick.code.isNotEmpty() && FusionScript.sources(app).none { it.ready && it.tag == pick.media.provider })) {
                AppJournal.record(AppEvent.SOURCE_MISS, MixRank.source(song), target.ordinal)
                Toast.makeText(app, "低于默认 $wanted，未找到更合适的同版录音，保留当前音质", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val back = PlaybackService.activeInstance?.currentTransport(song.key, slot) ?: run {
                AppJournal.record(AppEvent.SOURCE_CANCELLED, MixRank.source(song), target.ordinal)
                return@launch
            }
            AppJournal.record(AppEvent.SOURCE_SWITCH, MixRank.source(pick.track), pick.rank)
            val at = player.currentPosition.coerceAtLeast(0)
            val previous = playbackAttempt
            val item = matchedMediaItem(song, pick.media, target, pick.code, pick.track)
            pendingInput = PendingInput(attemptSerial, target, back, at, previous, base)
            player.replaceMediaItem(slot, item)
            player.seekTo(slot, at)
            player.prepare()
        }
    }
    private var rescue: Job? = null
    internal var playbackIssue by mutableStateOf<PlaybackIssue?>(null)
        private set

    private fun PlaybackIssue.isCurrent(player: Player) = matches(
        player.currentMediaItem?.mediaId, player.currentMediaItemIndex, player.playerError?.timestampMs
    )

    internal fun dismissPlaybackIssue(issue: PlaybackIssue?) {
        if (playbackIssue == issue) playbackIssue = null
    }

    internal fun retryPlayback(issue: PlaybackIssue?) {
        val player = controller ?: return
        if (issue == null || !issue.isCurrent(player)) return
        AppJournal.record(AppEvent.PLAYBACK_RETRY)
        connectionRetry.reset()
        restartCurrent(player)
    }

    private fun restartCurrent(player: Player) {
        val item = player.currentMediaItem ?: return
        val index = player.currentMediaItemIndex
        val song = songFor(item)
        if (song.cloud && !cloudEnabled) return
        rescue?.cancel()
        playbackIssue = null
        // An exhausted temporary transport needs a fresh resolution. Preserve a healthy one on output errors.
        if (resetTransportOnRetry && item.mediaId == rescuedKey) {
            val at = player.currentPosition.coerceAtLeast(0L)
            clearRescue()
            player.replaceMediaItem(index, mediaItem(song, sourceIdOf(item)))
            player.seekTo(index, at)
        }
        resetTransportOnRetry = false
        // If this user-initiated prepare fails, move straight to a different catalogue.
        userRetry = if (song.cloud) song.key to index else null
        player.prepare()
        player.play()
    }

    private var userRetry: Pair<String,Int>? = null
    private val connectionRetry = ConnectionRetry()
    private var resetTransportOnRetry = false
    private fun sourceIdOf(item: MediaItem?) = item?.mediaMetadata?.extras?.getLong("sourceId") ?: 0L

    private var rescuedKey: String? = null
    private var rescueOriginal: Song? = null
    private val rescueTried = mutableSetOf<String>()
    private val returnRoutes = ReturnRoutes()
    private var returnedInput: ReturnRoutes.Route? = null
    private var independentOnly = false
    private var attemptSerial = android.os.SystemClock.elapsedRealtime()
    private data class PendingInput(val token: Long, val target: StreamQuality, val original: MediaItem?,
                                    val position: Long, val priorAttempt: PlaybackAttempt?, val above: Int? = null,
                                    val manualBase: Int? = null, val officialCatalog:Boolean = false)
    private var pendingInput: PendingInput? = null
    private var lastTransport: Long? = null
    private var lastMeasured: androidx.media3.common.Format? = null
    internal var sourceInput by mutableStateOf(false); private set
    internal var inputSummary by mutableStateOf(""); private set
    internal var inputRequest by mutableStateOf(""); private set
    internal var inputCode by mutableStateOf(""); private set
    internal val requestedInputQuality: StreamQuality?
        get() = StreamQuality.entries.firstOrNull { it.level == inputRequest }
    internal var fallbackPreference by mutableStateOf<StreamQuality?>(null); private set
    internal val measuredInput: AudioDetails?
        get() = streamInfo?.let { AudioDetails(it.codec, it.sampleRate, it.bits, it.bitrate) }
    internal val playbackLevels: List<btm.m.auraplayer.playback.CloudQuality>
        get() {
            if (!sourceInput) return qualityDetails.ifEmpty { btm.m.auraplayer.ui.player.streamQuality(streamInfo)?.let(::listOf).orEmpty() }
            // These are playback choices, not the original platform's downloadable formats.
            return (qualityDetails.map { it.quality } + StreamQuality.entries.take(5)).distinct().sorted()
                .map { btm.m.auraplayer.playback.CloudQuality(it, AudioDetails()) }
        }
    private fun updateInput(player: Player) {
        val song = current
        val item = player.currentMediaItem
        val extras = item?.mediaMetadata?.extras
        val temporary = extras?.containsKey("restartUri") == true
        val token = if (temporary) extras.getLong("transportId") else null
        if (token != lastTransport) {
            lastTransport = token
            lastMeasured = null
            inputSummary = ""
            inputRequest = extras?.getString("inputRequest").orEmpty()
            fallbackPreference = extras?.getString("fallbackPreference")?.let { name ->
                StreamQuality.entries.firstOrNull { it.level == name }
            }
            inputCode = extras?.getString("inputCode").orEmpty()
            matchedQuality = null
            streamInfo = null
        }
        sourceInput = temporary
        if (!temporary) {
            streamInfo = if (song?.isCatalog == true) {
                if (player.playbackState != Player.STATE_READY || player.playerError != null) null
                else audioFormat?.let { format ->
                    if (format !== lastMeasured || streamInfo == null) {
                        lastMeasured = format
                        SourceQuality.stream(AudioDetails().withFormat(format))
                    } else streamInfo
                }
            } else {
                // A cache hit need not run the platform resolver again. Only use the
                // decoder of this replacement, never the controller's previous Format.
                val recorded = song?.let(btm.m.auraplayer.playback.PlaybackStreams::forSong)
                if (song == null || extras?.containsKey("manualDecode") != true || recorded?.isTrial == true ||
                    player.playbackState != Player.STATE_READY || player.playerError != null) recorded
                else PlaybackService.activeInstance?.readyInput(song.key,player.currentMediaItemIndex,
                    extras.getLong("transportId"))?.let { decoded ->
                    audioFormat = decoded
                    val measured = AudioDetails().withFormat(decoded)
                    if (measured.bitrate > 0 || SourceQuality.measured(measured) != null)
                        SourceQuality.stream(measured) else recorded
                } ?: recorded
            }
            return
        }
        // Never look up a temporary transport under the original platform's preview cache key.
        if (token == null || song == null || item.mediaId != song.key) return
        val input = PlaybackService.activeInstance?.readyInput(song.key, player.currentMediaItemIndex, token)
        if (input == null) {
            audioFormat = lastMeasured
            return
        }
        audioFormat = input
        if (input === lastMeasured && streamInfo != null && pendingInput?.token != token) return
        lastMeasured = input
        val audio = AudioDetails().withFormat(input)
        val actual = SourceQuality.measured(audio)
        matchedQuality = actual
        streamInfo = SourceQuality.stream(audio)
        inputSummary = SourceQuality.detail(audio)
        val pending = pendingInput?.takeIf { it.token == token } ?: return
        pendingInput = null
        val autoMiss = pending.above != null && !DefaultUpgrade.closer(pending.above,
            actual?.ordinal, pending.target,
            if (NetworkTrafficPolicy.isMetered(app)) playbackPreferences.cellularQuality else null)
        val manualMiss = DefaultUpgrade.keepPlaying(pending.manualBase, actual?.ordinal, pending.target) ||
            (pending.officialCatalog && actual != pending.target)
        val mismatch = song.duration > 0 && player.duration > 0 &&
            kotlin.math.abs(player.duration - song.duration) > 6000L
        if (pending.original != null && (autoMiss || manualMiss || mismatch)) {
            val slot = player.currentMediaItemIndex
            AppJournal.record(AppEvent.SOURCE_REJECTED, MixRank.source(song), actual?.ordinal ?: -1)
            val at = maxOf(player.currentPosition, pending.position)
            observeAttempt(player, failed = true)
            clearRescue()
            if (pending.original.mediaMetadata.extras?.containsKey("restartUri") == true) {
                rescuedKey = song.key
                rescueOriginal = song
                playbackAttempt = pending.priorAttempt
                pending.priorAttempt?.let { rescueTried += it.tag }
            }
            player.replaceMediaItem(slot, pending.original)
            player.seekTo(slot, at)
            player.prepare()
            Toast.makeText(app, "候选音质或时长不符，已恢复原播放", Toast.LENGTH_SHORT).show()
            return
        }
        if (pending.officialCatalog && actual == pending.target && ManualQuality.needsVerification(song.provider))
            CatalogClient.setQuality(app,song.provider,pending.target)
        val wanted = qualityName(pending.target, song.isQq)
        val label = actual?.let { qualityName(it, song.isQq) }
        val event = when (actual) {
            null -> AppEvent.SOURCE_UNVERIFIED
            pending.target -> AppEvent.SOURCE_READY
            else -> AppEvent.SOURCE_FALLBACK
        }
        AppJournal.record(event, MixRank.source(song), actual?.ordinal)
        val message = when {
            pending.above != null -> "默认 $wanted · 已匹配同版录音 $label · $inputSummary"
            label == null && audio.bitrate in 32000..111999 ->
                "未匹配 $wanted，已播放相近版本 · $inputSummary"
            label == null -> "所选 $wanted · 音源返回 $inputSummary，档位未确认"
            actual == pending.target -> "音源已就绪 · $label · $inputSummary"
            else -> "音源未匹配 $wanted，已改用 $label · $inputSummary"
        }
        Toast.makeText(app, message, Toast.LENGTH_LONG).show()
    }
    private var playbackAttempt: PlaybackAttempt? = null
    private var matchedAttempt: PlaybackAttempt? = null
    private fun clearRescue() {
        returnedInput = null
        matchedAttempt = null
        resetTransportOnRetry = false
        pendingInput = null
        matchedQuality=null
        rescuedKey = null
        rescueOriginal = null
        rescueTried.clear()
        independentOnly = false
        playbackAttempt = null
    }
    private fun observeAttempt(player: Player, failed: Boolean = false) {
        val item = player.currentMediaItem ?: return
        matchedAttempt?.let { route ->
            route.accept(item.mediaId, item.mediaMetadata.extras?.getLong("transportId"), player.isPlaying, failed)?.let {
                AppJournal.record(if (it) AppEvent.MATCH_PLAYING else AppEvent.MATCH_FAILED, route.tag)
            }
        }
        val attempt = playbackAttempt ?: return
        val token = item.mediaMetadata.extras?.getLong("sourceAttempt")
        val success = attempt.accept(item.mediaId, token, player.isPlaying, failed) ?: return
        FusionScript.sources(app).firstOrNull { it.enabled && it.tag == attempt.tag }?.let {
            FusionScript.outcome(app, attempt.sourceTrack, it, null, success)
        }
    }
    internal val transferSlots = AudioTransferSlots()
    internal val fileTransfers = androidx.compose.runtime.mutableStateMapOf<String, btm.m.auraplayer.ui.FileTransfer>()
    internal val fileJobs = androidx.compose.runtime.mutableStateMapOf<String, Job>()
    private var warmNext: Job? = null
    private var firstRoute: Job? = null
    private fun canRouteFirst(song:Song):Boolean =
        song.cloud && !song.vip && activeCast==null && FusionSearch.matching(this,song) &&
            FusionScript.hasInput(app,listOf(MixRank.source(song)))

    private fun readyInput(song:Song,policy:RoutePolicy):Song? {
        if((policy==RoutePolicy.PLATFORM && !RoutePolicy.fast(app,song)) || !canRouteFirst(song))return null
        return FusionScript.warmInput(app,song)
    }

    // Prepare a transport without altering the currently playing track's rescue state.
    private fun routedItem(base:MediaItem,song:Song,hit:Song,recording:Song=song):MediaItem {
        val token=++attemptSerial
        returnRoutes.put(token,ReturnRoutes.Route(song,recording,hit.provider,false))
        val extras=android.os.Bundle(base.mediaMetadata.extras ?: android.os.Bundle()).apply {
            putLong("transportId",token)
            putLong("sourceAttempt",token)
            putString("restartUri",base.localConfiguration?.uri?.toString() ?: song.uri)
            putString("fallbackPreference",defaultFor(song).level)
            putBoolean("initialInput",true)
        }
        val uri=android.net.Uri.parse(hit.uri).buildUpon().scheme("scriptmedia").fragment("input-$token").build()
        return base.buildUpon().setUri(uri)
            .setMediaMetadata(base.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }
    // Let Media3 open the original immediately. A slow lookup must never replace a
    // playing track, a manual quality request, a different queue or a user's pause.
    private var sodaRace:Job?=null
    private fun startSodaRace(item:MediaItem?) {
        sodaRace?.cancel()
        if(item==null || item.mediaMetadata.extras?.containsKey("restartUri")==true)return
        val player=controller ?: return
        val song=knownSongs[item.mediaId] ?: return
        if(!RoutePolicy.fast(app,song) || activeCast!=null || !FusionSearch.matching(this,song))return
        val uri=item.localConfiguration?.uri ?: return
        if(!uri.isHierarchical || uri.getQueryParameter("quality")!=null)return
        val slot=player.currentMediaItemIndex
        val policy=RoutePolicy.get(app)
        fun pending()=controller===player && player.currentMediaItemIndex==slot &&
            player.currentMediaItem==item && player.playWhenReady && !player.isPlaying &&
            player.playbackState==Player.STATE_BUFFERING && player.playerError==null &&
            manualTarget==null && manualSourceJob?.isActive!=true && qualityPrompt==null &&
            activeCast==null && rescue?.isActive!=true && RoutePolicy.fast(app,song) &&
            RoutePolicy.get(app)==policy && FusionSearch.matching(this,song)
        sodaRace=viewModelScope.launch {
            delay(if(policy==RoutePolicy.PLATFORM) 550L else 100L)
            if(!pending())return@launch
            val winner=CompletableDeferred<Pair<Song,Song>>()
            val alternatives=kotlinx.coroutines.channels.Channel<Song>(capacity=4)
            suspend fun tryTrack(block:suspend ()->Song?) {
                try { block()?.let { winner.complete(song to it) } }
                catch(e:CancellationException){throw e} catch(_:Exception){}
            }
            val script=launch {
                if(canRouteFirst(song)) tryTrack {
                    FusionScript.warmInput(app,song) ?: FusionScript.resolve(app,song,budgetMs=2200L)
                }
            }
            val cross=launch {
                if(song.album.isNotBlank() && song.duration>0 && song.artist.isNotBlank() &&
                    FusionSearch.allowCatalogMatch(this@AuraViewModel,QS,KW)) tryTrack {
                    runInterruptible(Dispatchers.IO) { KuwoClient.freePlaybackMatch(song) }
                }
            }
            // Run metadata lookups alongside the direct stream, but do not
            // queue several parallel JS requests on the shared renderer.
            val lookups=listOf("netease","qq",KG,BD).filter { id ->
                FusionSearch.allowCatalogMatch(this@AuraViewModel,QS,id) &&
                    FusionScript.hasInput(app,listOf(id),includeGeneric=false)
            }.map { id -> launch {
                delay(180L)
                if (!pending() || winner.isCompleted) return@launch
                val query=Recording.queries(song).firstOrNull() ?: return@launch
                val rows=try {
                    FusionSearch.find(this@AuraViewModel,query,song,independentOnly=true,targets=setOf(id))
                } catch(e:CancellationException){throw e} catch(_:Exception){return@launch}
                val row=FusionSearch.fastRecording(song,id,rows.map { it.second },emptySet()) ?: return@launch
                if (pending() && FusionSearch.allowCatalogMatch(this@AuraViewModel,QS,id))
                    alternatives.trySend(row)
            } }
            val via=launch {
                // One renderer: rotate only after the previous recording failed.
                for (row in alternatives) {
                    if (!pending() || winner.isCompleted) break
                    if (!FusionSearch.allowCatalogMatch(this@AuraViewModel,QS,MixRank.source(row))) continue
                    val stream=try {
                        FusionScript.warmInput(app,row,song) ?: FusionScript.resolve(app,row,origin=song,
                            budgetMs=if (lookups.size>1) 1650L else 2500L)
                    } catch(e:CancellationException){throw e} catch(_:Exception){null}
                    if (stream!=null && pending()) {
                        winner.complete(row to stream)
                        break
                    }
                }
            }
            val result=try { withTimeoutOrNull(if(lookups.isEmpty()) 2350L else 3650L){winner.await()} }
                finally {script.cancel();cross.cancel();via.cancel();alternatives.cancel();lookups.forEach { it.cancel() }}
            if(result==null || !pending())return@launch
            val (recording,hit)=result
            if (recording.key!=song.key && !FusionSearch.allowCatalogMatch(this@AuraViewModel,QS,MixRank.source(recording)))return@launch
            val replacement=if(hit.provider.startsWith("script:")){
                if(FusionScript.sources(app).none{it.ready && it.tag==hit.provider})return@launch
                routedItem(item,song,hit,recording)
            }else{
                if(hit.provider!=KW || hit.vip || !Recording.same(song,hit) ||
                    !FusionSearch.allowCatalogMatch(this@AuraViewModel,QS,KW))return@launch
                val token=++attemptSerial
                returnRoutes.put(token,ReturnRoutes.Route(song,hit,hit.key,false))
                val extras=android.os.Bundle(item.mediaMetadata.extras ?: android.os.Bundle()).apply {
                    putLong("transportId",token)
                    putString("restartUri",item.localConfiguration?.uri?.toString() ?: song.uri)
                    putBoolean("initialInput",true)
                }
                val uri=android.net.Uri.parse(hit.uri).buildUpon().appendQueryParameter("quality",StreamQuality.STANDARD.level).build()
                item.buildUpon().setUri(uri).setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
            }
            val position=player.currentPosition.coerceAtLeast(0L)
            player.replaceMediaItem(slot,replacement)
            player.seekTo(slot,position)
        }
    }
    private fun hasPlaybackMembership(song: Song) = when {
        song.provider == KG -> conceptAccount.profile?.member == true || conceptAccount.receipt == Receipt.ACTIVE
        song.isCatalog -> catalogAccount(song.provider).profile?.member == true
        song.isQq -> qqAccount != null && qqVipInfo.active
        song.netease -> account != null && cloudVipInfo.active
        else -> false
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player.isPlaying || userRetry?.let { it.first != player.currentMediaItem?.mediaId ||
                    it.second != player.currentMediaItemIndex } == true) userRetry = null
            if (playbackIssue?.isCurrent(player) == false) playbackIssue = null
            if (player.isPlaying || player.playerError!=null) sodaRace?.cancel()
            if (player.playerError == null) observeAttempt(player)
            current = player.currentMediaItem?.let(::songFor)
            if (current?.key != lastCurrentKey) {
                lastCurrentKey = current?.key
                lastMeasured = null
                lastTransport = null
                inputSummary = ""
                inputRequest = ""
                inputCode = ""
                qualityPrompt = null
                matchedQuality=null; manualTarget=null
                manualSourceJob?.cancel()
                qualityJob?.cancel()
                qualitySongKey = null
                qualityLoading = false
                qualityError = false
                availableQualities = emptyList()
                qualityDetails = emptyList()
                streamInfo = null
                refreshMvAvailability(current)
            }
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) || queue.size != player.mediaItemCount) {
                queue = (0 until player.mediaItemCount).map { songFor(player.getMediaItemAt(it)) }
            }
            queueIndex = player.currentMediaItemIndex
            playbackMode = when {
                originalHeartbeatQueue != null -> HEARTBEAT_PLAYBACK_MODE
                roamingModeActive -> ROAMING_PLAYBACK_MODE
                player.repeatMode == Player.REPEAT_MODE_ONE -> 2
                player.shuffleModeEnabled -> 1
                else -> 0
            }
            duration = player.duration.takeIf { it > 0 } ?: current?.duration ?: 0
            position = player.currentPosition.coerceAtLeast(0)
            audioFormat = player.currentTracks.groups.firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.isSelected }
                ?.let { group -> (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat) }
            updateInput(player)
            loadLyrics(current)
            if (current?.cloud == false) localAudioDetails = (localAudioBase ?: btm.m.auraplayer.playback.AudioDetails()).withFormat(audioFormat)
            localPlaying = player.isPlaying
            localRequested = player.playerError == null && player.playWhenReady && player.playbackState != Player.STATE_ENDED
            buffering = player.playbackState == Player.STATE_BUFFERING
            playbackSpeed = player.playbackParameters.speed
            maybeAutoFillQueue(player)
            if (roamingModeActive && player.currentMediaItemIndex >= player.mediaItemCount - 2) {
                loadMoreRoamingSongs(player)
            }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            connectionRetry.reset()
            rescue?.cancel()
            playbackIssue = null
            manualSourceJob?.cancel()
            reportedStream = null
            upgradeJob?.cancel()
            if (mediaItem?.mediaId != lastCurrentKey || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                upgradeChecked = false
            val transport = mediaItem?.mediaMetadata?.extras?.takeIf { it.containsKey("restartUri") }?.getLong("transportId")
            val route = returnRoutes.get(transport,mediaItem?.mediaId)
            if (transport == null || mediaItem?.mediaId != rescuedKey ||
                (lastTransport != null && lastTransport != transport && route != null && playbackAttempt?.token != transport && route.tag !in rescueTried) ||
                (playbackAttempt != null && playbackAttempt?.token != transport)) clearRescue()
            if (route != null && transport != null && rescuedKey == null) {
                rescueOriginal = route.original
                rescuedKey = route.original.key
                independentOnly = route.denied
                rescueTried += route.tag
                returnedInput = route.takeIf { it.tag.startsWith("script:") }
                if (route.tag.startsWith("script:"))
                    playbackAttempt = PlaybackAttempt(route.original,route.tag,transport,route.source)
            }
            if (pendingInput?.token != mediaItem?.mediaMetadata?.extras?.getLong("transportId")) pendingInput = null
            startSodaRace(mediaItem)
            warmNext?.cancel()
            warmNext = viewModelScope.launch {
                val player = controller ?: return@launch
                delay(750)
                // Wait for a slow initial buffer instead of skipping the entire queue warmup.
                if (withTimeoutOrNull(12000L) {
                    while(!player.isPlaying && activeCast==null) delay(350)
                    true
                }!=true) return@launch
                if (player.currentMediaItem?.mediaId != mediaItem?.mediaId || player.nextMediaItemIndex < 0 ||
                    settings.value.cloudDisabled || NetworkTrafficPolicy.isMetered(app)) return@launch
                val next = songFor(player.getMediaItemAt(player.nextMediaItemIndex))
                val id=MixRank.source(next)
                if (!next.cloud || next == current || id !in settings.value.activePlatforms) return@launch
                if (next.vip) {
                    val activeMember = hasPlaybackMembership(next)
                    if (!activeMember && app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)) {
                        FusionSearch.prepareLocal(this@AuraViewModel,next)
                        if (player.isPlaying && player.currentMediaItem?.mediaId == mediaItem?.mediaId)
                            withContext(Dispatchers.IO) { FusionScript.ordered(app,next).firstOrNull { FusionScript.cachedLevels(next,it)==null } }?.let {
                                withTimeoutOrNull(1800) { FusionScript.qualities(app,next,it) }
                            }
                    }
                    return@launch
                }
                val policy=RoutePolicy.get(app)
                // Guest Kugou cannot open a direct stream. Prepare a public
                // recording in parallel with (not after) the bounded script pass.
                val guest=id==KG && !conceptAccount.saved && policy==RoutePolicy.SMART
                val qqGuest=id=="qq" && qqAccount==null && policy==RoutePolicy.SMART
                suspend fun warmGuest(): Boolean {
                    val slot=player.nextMediaItemIndex
                    fun valid() = slot>=0 && player.isPlaying && player.nextMediaItemIndex==slot &&
                        player.currentMediaItem?.mediaId==mediaItem?.mediaId &&
                        player.getMediaItemAt(slot).mediaId==next.key &&
                        player.getMediaItemAt(slot).mediaMetadata.extras?.containsKey("restartUri")!=true &&
                        !NetworkTrafficPolicy.isMetered(app) && RoutePolicy.get(app)==policy &&
                        (player.duration<=0L || player.duration-player.currentPosition>5500L)
                    if(!valid()) return false
                    FusionSearch.prepareGuest(this@AuraViewModel,next)
                    if(!valid()) return false
                    val service=PlaybackService.activeInstance ?: return false
                    // A metadata match is not evidence that the platform can open the stream.
                    val limit=android.os.SystemClock.elapsedRealtime()+3400L
                    repeat(3) {
                        val track=FusionSearch.preparedGuest(this@AuraViewModel,next,emptySet()) ?: return false
                        val left=limit-android.os.SystemClock.elapsedRealtime()
                        if(left<300L || !valid())return false
                        val count=try {
                            withTimeoutOrNull(minOf(2200L,left)) {
                                runInterruptible(Dispatchers.IO) { service.warmNextTrack(track) }
                            } ?: return false
                        } catch(e:CancellationException){throw e} catch(_:Exception){0}
                        if(!valid() || FusionSearch.preparedGuest(this@AuraViewModel,next,emptySet())!==track)return false
                        if(count>0) {
                            AppJournal.record(AppEvent.WARM_READY,id,count)
                            return true
                        }
                        FusionSearch.rejectGuest(next,track)
                    }
                    return false
                }
                if((guest || (qqGuest && sourceInput)) && warmGuest())return@launch
                var attemptedWarm=false
                if(policy!=RoutePolicy.PLATFORM && canRouteFirst(next)){
                    val index=player.nextMediaItemIndex
                    val base=player.getMediaItemAt(index)
                    if(base.mediaMetadata.extras?.containsKey("restartUri")!=true){
                        var hit=readyInput(next,policy)
                        // In smart mode a guest Kugou queue often needs an input
                        // for both tracks. Avoid waiting for a second platform miss.
                        val sameRoute=policy==RoutePolicy.SMART && sourceInput &&
                            current?.let { MixRank.source(it)==id }==true
                        if(hit==null && (policy==RoutePolicy.SOURCE || RoutePolicy.fast(app,next) || sameRoute)){
                            attemptedWarm=true
                            try { withTimeoutOrNull(if (policy==RoutePolicy.SMART && id==QS) 1100L else if (guest || sameRoute) 4900L else 2900L){FusionScript.warmAvailable(app,next)} }
                            catch(e:CancellationException){throw e} catch(_:Exception){}
                            hit=readyInput(next,policy)
                        }
                        if(player.nextMediaItemIndex!=index || player.currentMediaItem?.mediaId!=mediaItem?.mediaId ||
                            player.getMediaItemAt(index)!=base)return@launch
                        if(hit!=null && RoutePolicy.get(app)==policy && player.isPlaying && !NetworkTrafficPolicy.isMetered(app) &&
                            canRouteFirst(next) && FusionScript.sources(app).any { it.ready && it.tag==hit.provider }){
                            val staged=routedItem(base,next,hit)
                            player.replaceMediaItem(index,staged)
                            staged.localConfiguration?.uri?.let { PlaybackService.activeInstance?.primeNextInput(it) }
                            AppJournal.record(AppEvent.WARM_SOURCE,id)
                            return@launch
                        }
                    }
                }
                // Do not launch a second script batch after an inevitable guest miss.
                if(guest && attemptedWarm && !conceptAccount.saved) {
                    FusionSearch.prepareLocal(this@AuraViewModel,next)
                    return@launch
                }
                val queued=player.nextMediaItemIndex
                if(queued<0 || player.currentMediaItem?.mediaId!=mediaItem?.mediaId ||
                    player.getMediaItemAt(queued).mediaId!=next.key ||
                    player.getMediaItemAt(queued).mediaMetadata.extras?.containsKey("restartUri")==true ||
                    (player.duration>0 && player.duration-player.currentPosition<=5500L)) return@launch
                val service=PlaybackService.activeInstance ?: return@launch
                try {
                    val bytes=withTimeoutOrNull(5500L) {
                        runInterruptible(Dispatchers.IO) { service.warmNextTrack(next) }
                    } ?: 0
                    if (bytes>0) AppJournal.record(AppEvent.WARM_READY,id,bytes)
                } catch(e:CancellationException){throw e}
                  catch(failed:Exception){
                    if (id==QS) android.net.Uri.parse(next.uri).lastPathSegment?.let(CatalogClient::forgetPublicTrack)
                    val eligible=failed.catalogFailure()?.denied!=true && player.currentMediaItem?.mediaId==mediaItem?.mediaId &&
                        (player.isPlaying || activeCast?.wantsTrack==true) && !NetworkTrafficPolicy.isMetered(app) &&
                        FusionSearch.matching(this@AuraViewModel,next) && player.nextMediaItemIndex>=0 &&
                        player.getMediaItemAt(player.nextMediaItemIndex).mediaId==next.key
                    // A missing public Soda stream isn't proof that its generic
                    // adapters work. Warm an independent exact recording while the
                    // current song is still playing, even after an early input miss.
                    val sodaGuest=id==QS && !sodaAccount.saved && policy==RoutePolicy.SMART
                    if(eligible && (sodaGuest || (qqGuest && !sourceInput)) && warmGuest())return@launch
                    val remaining=if(player.duration>0L)
                        (player.duration-player.currentPosition).coerceAtLeast(1L) else 0L
                    val late=SourceRoute.lateWarmBudget(eligible,attemptedWarm,id==QS,policy==RoutePolicy.SMART,remaining)
                    val prepared=if(late==0L || policy!=RoutePolicy.get(app) ||
                        player.currentMediaItem?.mediaId!=mediaItem?.mediaId || player.nextMediaItemIndex!=queued ||
                        player.getMediaItemAt(queued).mediaId!=next.key || !player.isPlaying ||
                        !FusionSearch.matching(this@AuraViewModel,next)) false else try {
                        FusionSearch.prepareLocal(this@AuraViewModel,next)
                        withTimeoutOrNull(late) { FusionScript.warmAvailable(app,next,lateSoda=id==QS && policy==RoutePolicy.SMART) }==true
                    } catch(e:CancellationException){throw e} catch(_:Exception){false}
                    // A late hit after failed platform prefetch must also reach the next queue slot.
                    // Platform-first deliberately leaves the original transport untouched.
                    if(prepared && policy!=RoutePolicy.PLATFORM && policy==RoutePolicy.get(app) &&
                        !NetworkTrafficPolicy.isMetered(app) && player.isPlaying &&
                        player.currentMediaItem?.mediaId==mediaItem?.mediaId && player.nextMediaItemIndex==queued) {
                        val base=player.getMediaItemAt(queued)
                        val hit=readyInput(next,policy)
                        if(hit!=null && base.mediaId==next.key && base.mediaMetadata.extras?.containsKey("restartUri")!=true){
                            val staged=routedItem(base,next,hit)
                            player.replaceMediaItem(queued,staged)
                            staged.localConfiguration?.uri?.let { service.primeNextInput(it) }
                        }
                    }
                    AppJournal.record(if(prepared) AppEvent.WARM_SOURCE else AppEvent.WARM_FAILED,id)
                  }
            }
        }
        override fun onPlayerError(e: PlaybackException) {
            AppJournal.record(AppEvent.PLAYBACK_FAILED, current?.let(MixRank::source).orEmpty(), e.errorCode)
            val player = controller ?: return
            val song = player.currentMediaItem?.let(::songFor) ?: return
            val index = player.currentMediaItemIndex
            val stuck = PlaybackService.activeInstance?.stalledState(song.key, index, e.timestampMs)
                ?: generateSequence<Throwable>(e) { it.cause }.take(8)
                    .filterIsInstance<androidx.media3.common.util.StuckPlayerException>().firstOrNull()?.stuckType
            val offline = song.cloud && runCatching {
                app.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork == null
            }.getOrDefault(false)
            val fault = playbackFault(e.errorCode, stuck, song.cloud, offline)
            val issue = PlaybackIssue(song.key, index, e.timestampMs, fault)
            if (!issue.isCurrent(player)) return
            val afterRetry = userRetry == (song.key to index)
            userRetry = null
            rescue?.cancel()
            warmNext?.cancel()
            manualSourceJob?.cancel()
            qualityPrompt = null
            val pending = pendingInput?.takeIf { it.token == player.currentMediaItem?.mediaMetadata?.extras?.getLong("transportId") }
            pendingInput = null
            if (pending != null) {
                AppJournal.record(AppEvent.SOURCE_FAILED, MixRank.source(song), pending.target.ordinal)
                val back = pending.original
                if (back != null && back.mediaId == song.key && cloudEnabled) {
                    val resume = player.playWhenReady
                    observeAttempt(player, failed = true)
                    clearRescue()
                    if (back.mediaMetadata.extras?.containsKey("restartUri") == true) {
                        rescuedKey = song.key
                        rescueOriginal = song
                        playbackAttempt = pending.priorAttempt
                        pending.priorAttempt?.let { rescueTried += it.tag }
                    }
                    player.replaceMediaItem(index, back)
                    player.seekTo(index, pending.position)
                    player.prepare()
                    player.playWhenReady = resume
                    Toast.makeText(app, "音源打开失败，正在恢复原播放", Toast.LENGTH_SHORT).show()
                    return
                }
            }
            // A stale preheated URL must not skip the platform's original transport.
            val initialItem=player.currentMediaItem
            if(initialItem?.mediaMetadata?.extras?.getBoolean("initialInput")==true && cloudEnabled &&
                MixRank.source(song) in settings.value.activePlatforms && !offline && activeCast==null) {
                val pos=player.currentPosition.coerceAtLeast(0L)
                observeAttempt(player,failed=true)
                clearRescue()
                player.replaceMediaItem(index,mediaItem(song,sourceIdOf(initialItem)))
                player.seekTo(index,pos)
                player.prepare()
                return
            }
            val requested = manualTarget?.takeIf { it.first == song.key }?.second
            manualTarget = null
            val original = rescueOriginal?.takeIf { song.key == rescuedKey } ?: song
            val skipped = rescueTried.toSet()
            // Local audio is paused during a DLNA handoff. Keep the same recovery
            // policy, but never resume on this phone if the selected device is gone.
            val receiver = activeCast?.takeIf { it.wantsTrack }
            fun stillRequested() = if (receiver==null) player.playWhenReady
                else activeCast===receiver && receiver.wantsTrack
            val wasRequested = stillRequested()
            // MediaSession may serialize away the exception subtype. Use only the live
            // service error for this exact queue slot, recording and error timestamp.
            val unavailable = if (original.isCatalog && skipped.isEmpty())
                PlaybackService.activeInstance?.catalogError(song.key, index, e.timestampMs)?.catalogFailure()
                    ?: e.catalogFailure() else null
            if (unavailable?.denied == true) {
                AppJournal.record(AppEvent.CATALOG_DENIED)
                independentOnly = true
            }
            fun stopForRetry() {
                if (!issue.isCurrent(player)) return
                resetTransportOnRetry = fault.canChangeTransport(unavailable != null) && skipped.isNotEmpty()
                player.pause()
                if (wasRequested && receiver==null) playbackIssue = when {
                    independentOnly && skipped.isNotEmpty() -> issue.copy(fault = PlaybackFault.ALTERNATIVES_FAILED)
                    unavailable == null -> issue
                    unavailable.denied -> issue.copy(fault = PlaybackFault.CATALOG_REFUSED)
                    else -> issue.copy(fault = PlaybackFault.CATALOG)
                }
            }
            // Do not let a generic stream retry silently drop the manual tier.
            if (requested!=null && !original.isCatalog && (original.isQq || original.netease) &&
                !independentOnly && fault.canMatch && !offline && wasRequested &&
                receiver==null && hasQualityInput(original) && skipped.isEmpty() && !original.vip) {
                offerManualSource(original,requested,"平台没有返回所选音质的音频。")
                return
            }
            fun matchingEnabled() = FusionSearch.playbackMatching(this@AuraViewModel, original)
            // Only the original connection gets a short retry. A second online failure
            // must reach recording matching, even for non-Qishui catalogues.
            if (!afterRetry && original.cloud && original.provider != QS && skipped.isEmpty() &&
                unavailable == null && !independentOnly && fault == PlaybackFault.NETWORK &&
                matchingEnabled() && connectionRetry.take(fault,!offline,wasRequested,requested == null && pending == null)) {
                rescue = viewModelScope.launch {
                    delay(450)
                    if (!issue.isCurrent(player) || !stillRequested()) return@launch
                    if (!matchingEnabled()) {
                        stopForRetry()
                        return@launch
                    }
                    player.prepare()
                }
                return
            }
            if (original.isCatalog && skipped.isEmpty()) {
                val empty = unavailable != null
                if (empty && !independentOnly && !offline && cloudEnabled && requested != null && requested != StreamQuality.STANDARD) {
                    offerManualSource(original, requested, "平台未返回所选音质的音频。")
                    return
                }
            }
            if (requested != null && cloudEnabled && fault == PlaybackFault.PERMISSION &&
                e.errorCode in listOf(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR)) {
                offerManualSource(song, requested, "平台未能提供所选音质的播放授权。")
                return
            }
            if (fault.canMatch && !offline) observeAttempt(player, failed = true)
            if (!shouldMatchPlayback(fault, unavailable != null, original.cloud, !offline,
                    wasRequested, original.cloud && !offline && matchingEnabled(), skipped.size)) {
                stopForRetry()
                return
            }
            AppJournal.record(AppEvent.MATCH_START)
            rescue = viewModelScope.launch {
                var sourceTrack: Song? = null
                val replacement = try {
                    withTimeoutOrNull(26000) {
                        // Returning to an old queue slot may reopen an expired temporary URL.
                        // Resolve the previous recording once, never a denied original or a disabled source.
                        val prior = returnedInput
                        returnedInput = null
                        val fresh = if (prior != null && fault == PlaybackFault.STREAM &&
                            (!independentOnly || MixRank.source(original) != MixRank.source(prior.source)) &&
                            MixRank.source(prior.source) in settings.value.activePlatforms) {
                            FusionScript.sources(app).firstOrNull { it.ready && it.tag == prior.tag }?.let { src ->
                                FusionScript.resolve(app,prior.source,only=src,budgetMs=4500L)?.takeIf {
                                    matchingEnabled() && src in FusionScript.sources(app) &&
                                        MixRank.source(prior.source) in settings.value.activePlatforms
                                }?.also { sourceTrack = prior.source }
                            }
                        } else null
                        fresh ?: FusionSearch.fallback(this@AuraViewModel, original, skipped, independentOnly, afterRetry) { sourceTrack = it }
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                ensureActive()
                if (!issue.isCurrent(player) || !stillRequested()) return@launch
                AppJournal.record(if (replacement == null) AppEvent.MATCH_EMPTY else AppEvent.MATCH_READY,
                    (sourceTrack ?: replacement)?.let(MixRank::source).orEmpty(), skipped.size)
                val chosen = sourceTrack ?: replacement
                if (replacement == null || !matchingEnabled() ||
                    (chosen != null && chosen.cloud && MixRank.source(chosen) in nativeSources &&
                        MixRank.source(chosen) !in settings.value.activePlatforms) ||
                    (replacement.provider.startsWith("script:") &&
                        FusionScript.sources(app).none { it.ready && it.tag == replacement.provider })) {
                    stopForRetry()
                    return@launch
                }
                val at = player.currentPosition.coerceAtLeast(0)
                val next = matchedMediaItem(original, replacement, sourceTrack = sourceTrack)
                matchedAttempt = PlaybackAttempt(original, MixRank.source(sourceTrack ?: replacement), attemptSerial)
                player.replaceMediaItem(index, next)
                // Replacing an unprepared item may move the cursor to its successor.
                // Re-select the failed slot even when no frames have played yet.
                player.seekTo(index, if (original.duration > 0L && at >= original.duration) 0L else at)
                player.prepare()
                if (receiver==null) player.play()
                android.widget.Toast.makeText(app, "正在尝试同版本录音 · ${replacement.title}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { refreshLibrary(debounce = true) }
    }
    init {
        history.mediaOwner=java.lang.ref.WeakReference(this)
        // 酷狗概念版账号态变化（登录/同步/退出/关闭云端）时同步只读的云端「我喜欢」收藏。
        viewModelScope.launch {
            snapshotFlow {
                val st = settings.value
                Triple(conceptAccount.saved, conceptAccount.profile?.id, conceptAccount.revision) to
                    (!st.cloudDisabled && KG in st.activePlatforms)
            }.collect { (account, enabled) ->
                if (enabled && account.first && account.second != null) refreshKugouLiked()
                else clearKugouLiked()
            }
        }
        // QQ 音乐账号态/平台开关变化时同步只读的云端「我喜欢」收藏。
        viewModelScope.launch {
            snapshotFlow<Pair<Triple<Boolean, String, Long>, Boolean>> {
                val st = settings.value
                Triple(qqHasSession(), qqOwnerKey(), qqPlaylists.firstOrNull { it.specialType == 5 }?.id ?: 0L)
                    .to(!st.cloudDisabled && PROVIDER_QQ in st.activePlatforms)
            }.collect { (account, enabled) ->
                val hasSession = account.first
                val owner = account.second
                val likedId = account.third
                if (enabled && hasSession && owner.isNotBlank() && likedId > 0L) refreshQqLiked()
                else if (!enabled || !hasSession || owner.isBlank() || likedId <= 0L) clearQqLiked()
            }
        }
        app.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
        future.addListener({
            runCatching { future.get() }.onSuccess { controller = it; it.addListener(listener); listener.onEvents(it, Player.Events(androidx.media3.common.FlagSet.Builder().build())) }
                .onFailure { error = tr("player_connect_error", "无法连接播放服务") }
        }, ContextCompat.getMainExecutor(app))
        viewModelScope.launch {
            while (isActive) {
                controller?.let { player ->
                    updateInput(player)
                    val song = current
                    val stream = streamInfo.takeUnless { sourceInput }
                    val target=manualTarget?.takeIf { it.first==song?.key }?.second
                    if (target!=null && song!=null && stream!=null && player.playbackState==Player.STATE_READY) {
                        manualTarget=null
                        if (ManualQuality.downgraded(target,stream.level,stream.isTrial)) {
                            reportedStream=song.key
                            offerManualSource(song,target,if(stream.isTrial) "平台仅返回试听片段。" else "平台没有返回你选择的音质或音效。")
                        }
                    }
                    if (song != null && song.cloud && stream != null && player.isPlaying && song.key != reportedStream) {
                        reportedStream = song.key
                        val member = hasPlaybackMembership(song)
                        val enabled = stream.isTrial && FusionSearch.playbackMatching(this@AuraViewModel,song)
                        if (stream.isTrial && (if (song.isCatalog) needsCatalogAlternative(song.vip, member, false, true, song.provider) else !member) && enabled && song.key != rescuedKey && manualSourceJob?.isActive != true && qualityPrompt == null) {
                            val slot = player.currentMediaItemIndex
                            rescue?.cancel()
                            rescue = viewModelScope.launch {
                                var sourceTrack: Song? = null
                                val alternative = withTimeoutOrNull(26000) { FusionSearch.fallback(this@AuraViewModel,song) { sourceTrack = it } }
                                if (alternative == null) {
                                    if (player.currentMediaItem?.mediaId == song.key && player.isPlaying) android.widget.Toast.makeText(app,"未匹配到可播放版本，继续平台试听",android.widget.Toast.LENGTH_SHORT).show()
                                    return@launch
                                }
                                if (!FusionSearch.playbackMatching(this@AuraViewModel,song) || player.currentMediaItemIndex != slot || !player.isPlaying || player.currentMediaItem?.mediaId != song.key) return@launch
                                val at = player.currentPosition
                                val next = matchedMediaItem(song, alternative, sourceTrack = sourceTrack)
                                matchedAttempt = PlaybackAttempt(song, MixRank.source(sourceTrack ?: alternative), attemptSerial)
                                player.replaceMediaItem(slot,next); player.seekTo(slot,at); player.prepare(); player.play()
                                android.widget.Toast.makeText(app,"正在尝试同版本录音",android.widget.Toast.LENGTH_SHORT).show()
                            }
                        } else if (stream.isTrial && manualSourceJob?.isActive != true && qualityPrompt == null) {
                            android.widget.Toast.makeText(app,"平台仅提供试听",android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    if (!upgradeChecked && song != null && target == null)
                        streamInfo?.let { checkDefault(player, song, it) }
                    position = player.currentPosition.coerceAtLeast(0)
                    duration = player.duration.takeIf { it > 0 } ?: current?.duration ?: 0
                    sleepRemaining = (playbackPreferences.sleepDeadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    sleepTimerEnd = PlaybackService.activeInstance?.sleepTimerEnd
                }
                delay(if (controller?.isPlaying == true) 100L else 1000L)
            }
        }
        refreshLibrary()
        restoreAccount()
        refreshDownloadedSongs()
        downloadsPreferences.registerOnSharedPreferenceChangeListener(downloadsListener)
        viewModelScope.launch {
            var lastWorkshopLocalRev = app.workshop.state.value.localLibraryRevision
            app.workshop.state.collect { ws ->
                if (ws.localLibraryRevision != lastWorkshopLocalRev) {
                    lastWorkshopLocalRev = ws.localLibraryRevision
                    refreshLibrary()
                }
            }
        }
        viewModelScope.launch {
            app.llmTranslation.revision.drop(1).collect {
                lyricRepository.clear()
                btm.m.auraplayer.lyrics.LlmTranslator.clearMemoryCache()
                current?.let { activeSong ->
                    lyricKey = null
                    loadLyrics(activeSong)
                }
            }
        }
        searchHistory = history.searchHistory().take(settings.value.search.historyLimit)
        syncSearchStateToSettings(forceDefaults = true)
        startMvBadgeWorker()
        viewModelScope.launch {
            @OptIn(FlowPreview::class)
            queries.debounce { settings.value.search.debounceMs.toLong() }.collectLatest { request ->
                searchJob?.cancel()
                searching = request.query.isNotBlank()
                searchLoadingMore = false
                searchLoadMoreFailed = false
                try {
                    if (request.query.isBlank()) { searchHits = emptyList(); searchResults = emptyList(); searchHasMore = false }
                    else {
                        val page = if (request.cloud) cloudSearch(request.query, request.category, 0, request.source) else localSearch(request)
                        ensureActive()
                        if (request != queries.value) return@collectLatest
                        searchHits = page.items; searchHasMore = page.hasMore; cloudSearchOffset = page.nextOffset
                        searchResults = page.items.filter { it.kind == SearchCategory.SONG || it.kind == SearchCategory.LYRICS }.mapNotNull { it.song }
                        knownSongs.putAll(searchResults.associateBy { it.key })
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (queries.value == request) error = tr("cloud_search_failed", "云端搜索失败，请重试") }
                finally { if (queries.value == request) searching = false }
            }
        }
    }
    fun dismissError() { error = null }
    fun localSong(uri: String): Song = songs.firstOrNull { it.uri == uri }
        ?: queue.firstOrNull { !it.cloud && it.uri == uri }
        ?: current?.takeIf { !it.cloud && it.uri == uri }
        ?: Song(0, "", "", "", uri = uri)

    private val tagFolder by lazy { btm.m.auraplayer.tags.TagFolder(app) }
    private var batchJob: Job? = null
    private var permissionResult: CompletableDeferred<Boolean>? = null
    internal class TagGrant(val sender: android.content.IntentSender?)
    internal var tagGrant by mutableStateOf<TagGrant?>(null)
        private set
    internal var tagBatchStatus by mutableStateOf("")
        private set
    internal var tagBatchRunning by mutableStateOf(false)
        private set

    internal fun consumeTagGrant(grant: TagGrant): Boolean {
        if (tagGrant !== grant) return false
        tagGrant = null
        return true
    }

    internal fun finishTagGrant(granted: Boolean) {
        permissionResult?.complete(granted)
    }

    private suspend fun awaitGrant(sender: android.content.IntentSender?): Boolean {
        val result = CompletableDeferred<Boolean>()
        permissionResult = result
        tagGrant = TagGrant(sender)
        return try { result.await() } finally { permissionResult = null; tagGrant = null }
    }

    private val tagPrefs by lazy { app.getSharedPreferences("tags.matching",0) }
    internal var tagFillEnabled by mutableStateOf(tagPrefs.getBoolean("optIn",false))
        private set

    internal fun allowTagFill(enabled:Boolean) {
        if (tagBatchRunning) return
        tagFillEnabled=enabled
        tagPrefs.edit().putBoolean("optIn",enabled).apply()
        if (!enabled) tagReviewOpen=false
    }

    private var preferredTagPlatforms by mutableStateOf(tagPrefs.getStringSet("platforms",null)?.toSet())
    internal val tagPlatforms get() = PlaybackTags.selected(settings.value.activePlatforms,preferredTagPlatforms)
    private val tagJournal by lazy { TagJournal(app.getSharedPreferences("tags.undo.v1",0)) }
    internal var tagReviews by mutableStateOf<List<PlaybackTags.Review>>(emptyList())
        private set

    internal fun toggleTagPlatform(id: String) {
        if (!tagFillEnabled || tagBatchRunning || id !in settings.value.activePlatforms) return
        val before = preferredTagPlatforms ?: nativeSources.toSet()
        val after = if (id in before) before - id else before + id
        if (PlaybackTags.selected(settings.value.activePlatforms,after).isEmpty()) return
        preferredTagPlatforms = after
        tagPrefs.edit().putStringSet("platforms",after).apply()
        tagReviewOpen = false
        tagBatchStatus = ""
    }

    internal var tagReviewOpen by mutableStateOf(false)
    internal var tagUndoCount by mutableIntStateOf(0)
        private set
    internal var tagRecovering by mutableStateOf(true)
        private set
    internal var tagRecoveryNeeded by mutableStateOf(false)
        private set
    private suspend fun readTagJournal() {
        val (rows, count, pending) = withContext(Dispatchers.IO) {
            Triple(tagJournal.reviews(),tagJournal.receipts().size,tagJournal.interrupted)
        }
        tagReviews = rows
        tagUndoCount = count
        tagRecoveryNeeded = pending
    }
    init { recoverTags() }

    internal fun recoverTags() {
        if (tagBatchRunning) return
        tagRecovering = true
        tagBatchRunning = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    tagJournal.recover { uri -> LocalAudioTags.mediaFingerprint(app,uri) }
                }
                if (tagRecoveryNeeded) tagBatchStatus = "撤回记录已核对"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { tagBatchStatus = "上次写入中断。请检查文件、读取权限与可用空间，未覆盖文件。" }
            finally {
                withContext(NonCancellable) {
                    readTagJournal()
                    tagBatchRunning = false
                    tagRecovering = false
                }
            }
        }
    }

    internal fun acceptAllTags() {
        if (tagBatchRunning) return
        // Errors and unmatched songs remain actionable, not silently confirmed.
        tagJournal.dismiss(tagReviews.filter { it.changed })
        tagReviews = tagReviews.filterNot { it.changed }
        tagReviewOpen = tagReviews.isNotEmpty()
        tagBatchStatus = "已确认全部补写 · 仍需处理 " + tagReviews.size + " 首"
    }
    internal fun undoAllTags() {
        if (!tagBatchRunning && tagUndoCount>0) startTags(null,null,undoAll=true)
    }
    internal fun deferTagReview(item: PlaybackTags.Review) {
        if (tagBatchRunning || tagReviews.size < 2 || tagReviews.first() !== item) return
        tagReviews = tagReviews.drop(1) + item
    }
    internal fun acceptReview(item: PlaybackTags.Review) {
        if (tagBatchRunning || tagReviews.none { it === item }) return
        tagJournal.dismiss(listOf(item))
        tagReviews = tagReviews.filterNot { it === item }
        tagBatchStatus="核对完成 · 剩余 " + tagReviews.size + " 首"
        tagReviewOpen = tagReviews.isNotEmpty()
    }
    internal fun runTagBatch() {
        if (!tagBatchRunning && tagReviews.isNotEmpty()) { tagReviewOpen=true; return }
        startTags(null,null)
    }
    internal fun undoAutoTags(item: PlaybackTags.Review) {
        if (!tagBatchRunning && item.changed && tagReviews.any { it === item }) startTags(item,null)
    }
    internal fun confirmTags(item: PlaybackTags.Review, choice: btm.m.auraplayer.tags.OnlineTagCandidate) {
        if (tagBatchRunning || tagReviews.none { it === item } || choice !in item.choices ||
            choice.source !in PlaybackTags.sources(tagPlatforms)) return
        startTags(item,choice)
    }

    private fun startTags(review: PlaybackTags.Review?, choice: btm.m.auraplayer.tags.OnlineTagCandidate?, undoAll:Boolean=false) {
        if (tagBatchRunning) {
            if (permissionResult == null) batchJob?.cancel()
            return
        }
        if (tagRecoveryNeeded) { recoverTags(); return }
        val automatic = review == null && !undoAll
        val undo = undoAll || (review != null && choice == null)
        if (!undo && !tagFillEnabled) {
            Toast.makeText(app,"请先在设置 → 本地开启歌曲信息补全",Toast.LENGTH_LONG).show()
            return
        }
        if (!undo && !cloudEnabled) {
            Toast.makeText(app, "请先启用云端功能，才能联网匹配标签", Toast.LENGTH_LONG).show()
            return
        }
        val platforms = tagPlatforms
        if (!undo && platforms.isEmpty()) {
            tagBatchStatus = "请先选择可用的匹配平台"
            return
        }
        tagBatchRunning = true
        tagBatchStatus = "正在读取本地曲库…"
        AppJournal.record(AppEvent.TAGS_SETUP)
        batchJob = viewModelScope.launch {
            var saved = 0
            var failed = 0
            var total = 0
            var unchanged = 0
            val pending = ArrayList<PlaybackTags.Review>()
            var reason = if (undo) "撤回完成" else "已完成"
            fun changed() = !undo && (!tagFillEnabled || !cloudEnabled || platforms != tagPlatforms)
            try {
                if (ContextCompat.checkSelfPermission(app, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED &&
                    !awaitGrant(null)) {
                    reason = "未授予读取权限，未修改文件"
                    return@launch
                }
                var scanned = false
                refreshLibrary { scanned = true }
                scanJob?.join()
                if (!scanned || !hasPermission) {
                    reason = "未能读取曲库，请重新扫描"
                    return@launch
                }
                val receipts = if (undoAll) withContext(Dispatchers.IO) { tagJournal.receipts() } else emptyMap()
                // Song lists are immutable snapshots. Keep the validation O(1) until a rescan
                // replaces the snapshot, then fall back to checking the current library.
                val snapshot = songs
                val all = snapshot.filter { if (undoAll) it.uri in receipts else review == null || (it.uri == review.song.uri && (if (review.fileDigest!=null) true else it.duration == review.song.duration && it.modified == review.song.modified)) }
                    .filterNot { it.cloud || it.provider.startsWith("workshop:") }.distinctBy { it.uri }
                total = all.size
                val work = if (!automatic) all else withContext(Dispatchers.Default) { PlaybackTags.batch(all) }
                if (automatic) {
                    val included = work.mapTo(hashSetOf()) { it.uri }
                    for (row in all) if (row.uri !in included) {
                        pending.add(PlaybackTags.Review(row,reason="格式、时长或文件名无法用于自动写入，请手动检查"))
                    }
                }
                if (work.isEmpty()) {
                    reason = if (undoAll) "未找到原文件，请检查曲库筛选或权限" else if (review!=null) "文件已变化，未修改" else if(total==0) "没有本地音频" else "检查完成"
                    return@launch
                }
                for ((i, part) in work.chunked(500).withIndex()) {
                    ensureActive()
                    if (changed()) {
                        reason = "平台设置已更改，任务停止"
                        return@launch
                    }
                    val items = tagFolder.next(part)
                    if (items.isEmpty()) continue
                    tagBatchStatus = "等待系统授权 · 第 " + (i + 1) + " 批，共 " + items.size + " 首"
                    val approved = awaitGrant(android.provider.MediaStore.createWriteRequest(app.contentResolver, items).intentSender)
                    tagFolder.complete(approved)
                    if (!approved) {
                        reason = "未取得全部写入权限，未修改文件"
                        return@launch
                    }
                    AppJournal.record(AppEvent.TAGS_FOLDER)
                }
                val currentKey = current?.key
                val ordered = work.sortedBy { it.key == currentKey }
                for ((index, song) in ordered.withIndex()) {
                    ensureActive()
                    if (changed()) {
                        reason = "平台设置已更改，任务停止"
                        break
                    }
                    val receipt=receipts[song.uri]
                    val previous=receipt?.first ?: review?.added.orEmpty()
                    val expected=receipt?.second ?: review?.fileDigest
                    val previousCover=receipt?.third ?: (review?.coverAdded==true)
                    tagBatchStatus = (if (undo) "正在撤回 " else "正在补全 ") + (index + 1) + "/" + ordered.size + " · 已写入 $saved 首 · 点击停止"
                    fun safe() = tagFolder.allows(song) && !changed() &&
                        !(current?.key == song.key && (playing || playbackRequested)) &&
                        (songs === snapshot || songs.any { it.uri == song.uri && it.modified == song.modified })
                    fun unresolved(message:String, candidates:List<btm.m.auraplayer.tags.OnlineTagCandidate> = emptyList()) {
                        if (automatic) pending.add(PlaybackTags.Review(song,candidates,message))
                        else reason=message
                    }
                    try {
                        val result=withContext(Dispatchers.Default) {
                            when {
                                choice!=null -> PlaybackTags.Lookup(PlaybackTags.document(choice), emptyList())
                                undo -> PlaybackTags.Lookup(btm.m.auraplayer.tags.AudioTagDocument(emptyMap(),null),emptyList())
                                else -> {
                                    AppJournal.record(AppEvent.TAGS_LOOKUP)
                                    PlaybackTags.lookup(app, requireNotNull(PlaybackTags.target(song)),platforms)
                                }
                            }
                        }
                        val tags=result.tags
                        if (tags==null) {
                            AppJournal.record(AppEvent.TAGS_NO_MATCH)
                            unresolved(result.reason.ifBlank { "没有同版录音候选，请手动搜索或编辑" },result.choices)
                            continue
                        }
                        val options=result.choices
                        if (current?.key==song.key && (playing || playbackRequested)) {
                            pausePlayback()
                            withTimeoutOrNull(1500L) {
                                while (current?.key==song.key && (playing || playbackRequested)) delay(50)
                            }
                        }
                        if (!safe()) {
                            unresolved("正在播放、文件已变化或权限已失效，请暂停后核对",options)
                            continue
                        }
                        AppJournal.record(AppEvent.TAGS_MATCHED)
                        val edit=tagFolder.stage(song,tags,previous,expected,previousCover)
                        if (edit==null) {
                            if (automatic && (tags.cover==null || options.isNotEmpty())) {
                                unresolved("没有可安全补写的新字段或封面，请核对候选",result.matching)
                            } else {
                                unchanged++
                                if (review!=null) tagJournal.dismiss(listOf(review))
                            }
                            AppJournal.record(AppEvent.TAGS_UNCHANGED)
                            continue
                        }
                        edit.session.use {
                            ensureActive()
                            if (!safe()) {
                                unresolved("文件已变化或正在使用，请核对",options)
                                return@use
                            }
                            val added=TagReceipt.changes(edit.session.original,previous,edit.document)
                            val coverAdded=(previousCover || edit.session.original.cover==null) && edit.document.cover!=null
                            val artMissing=edit.document.cover==null
                            val before=expected ?: LocalAudioTags.fingerprint(edit.session.originalFile)
                            val digest=LocalAudioTags.fingerprint(edit.file)
                            val record=if (!coverAdded && added.isEmpty()) null else TagReceipt.encode(added,digest,coverAdded)
                            val checkRow=if (automatic && record!=null && (options.isNotEmpty() || artMissing)) {
                                val note=when {
                                    artMissing -> "已补写文字，未取得可用封面，请核对"
                                    coverAdded -> "已补入匹配信息及封面，请核对"
                                    else -> "已补入最接近的结果，保留原封面，请核对"
                                }
                                PlaybackTags.Review(song,result.matching,note,added,digest,coverAdded)
                            } else null
                            ensureActive()
                            if (!safe()) {
                                unresolved("文件已变化或正在使用，请核对",options)
                                return@use
                            }
                            AppJournal.record(AppEvent.TAGS_STAGED)
                            withContext(NonCancellable) {
                                withContext(Dispatchers.IO) {
                                    tagJournal.publish(song.uri,before,digest,record,checkRow,automatic && saved==0) {
                                        LocalAudioTags.publish(app,edit)
                                    }
                                }
                                saved++
                                AppJournal.record(AppEvent.TAGS_SAVED)
                                lyricRepository.invalidate(song.key)
                                songArtistCache.remove(song.key)
                                if (current?.key==song.key) localTagsSaved(song,edit.document)
                            }
                        }
                    } catch(e: CancellationException) { throw e }
                    catch(e: Exception) {
                        failed++
                        if (tagJournal.interrupted || e.message=="TAG_JOURNAL_FAILED") {
                            reason="写入中断，已停止后续修改，请核对撤回记录"
                            AppJournal.record(AppEvent.TAGS_WRITE_FAILED)
                            break
                        }
                        unresolved(if (e.message=="TAG_CHANGED_AFTER_MATCH") "标签已被修改，未覆盖" else "匹配或写入失败，请核对文件和权限")
                        AppJournal.record(AppEvent.TAGS_WRITE_FAILED)
                    }
                }
            } catch (e: CancellationException) { reason = "已停止"; throw e }
              catch (_: Exception) { reason = "无法完成授权或扫描"; AppJournal.record(AppEvent.TAGS_FAILED) }
            finally {
                tagFolder.clear()
                withContext(NonCancellable) {
                    if (pending.isNotEmpty()) withContext(Dispatchers.IO) { tagJournal.saveIssues(pending) }
                    readTagJournal()
                }
                tagBatchRunning = false
                if (undoAll) {
                    reason += " · 已撤回 $saved · 未撤回 $tagUndoCount"
                }
                tagReviewOpen=tagReviews.isNotEmpty()
                tagBatchStatus=reason + if(total==0 || undoAll) "" else " · 写入 $saved · 无需修改 $unchanged · 待核对 ${tagReviews.size} · 其中失败 $failed"
                if (saved > 0) refreshLibrary(debounce = true)
                Toast.makeText(app, tagBatchStatus, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun localTagsSaved(song: Song, tags: btm.m.auraplayer.tags.AudioTagDocument) {
        val freshVersion = System.currentTimeMillis()
        val updatedArtwork = if (!song.cloud) {
            LocalAudioArtwork.bumpVersion(song.artwork, song.uri, freshVersion)
        } else {
            song.artwork
        }
        val updated = song.copy(title = tags[btm.m.auraplayer.tags.AudioTagField.TITLE],
            artist = tags[btm.m.auraplayer.tags.AudioTagField.ARTIST], album = tags[btm.m.auraplayer.tags.AudioTagField.ALBUM],
            composer = tags[btm.m.auraplayer.tags.AudioTagField.COMPOSER], albumArtist = tags[btm.m.auraplayer.tags.AudioTagField.ALBUM_ARTIST],
            year = tags[btm.m.auraplayer.tags.AudioTagField.YEAR].take(4).toIntOrNull() ?: 0,
            track = tags[btm.m.auraplayer.tags.AudioTagField.TRACK].toIntOrNull() ?: 0,
            artwork = updatedArtwork,
            modified = freshVersion / 1000L,
            artists = emptyList())
        knownSongs[song.key] = updated
        songs = songs.map { if (it.key == song.key) updated else it }
        queue = queue.map { if (it.key == song.key) updated else it }
        searchResults = searchResults.map { if (it.key == song.key) updated else it }
        songArtistCache.remove(song.key)
        lyricRepository.invalidate(song.key)
        if (current?.key == song.key) { current = updated; lyricKey = null; loadLyrics(updated) }
        controller?.let { player ->
            val playingNow = player.isPlaying
            val positionNow = player.currentPosition.coerceAtLeast(0)
            val currentWasEdited = player.currentMediaItem?.mediaId == song.key
            val currentIndex = player.currentMediaItemIndex
            // Tag sizes can change the byte offsets of the current audio stream. Reopen it
            // after writing, retaining its position and playback intent.
            if (currentWasEdited) player.stop()
            for (index in 0 until player.mediaItemCount) if (player.getMediaItemAt(index).mediaId == song.key) {
                player.replaceMediaItem(index, mediaItem(updated))
            }
            if (currentWasEdited) {
                player.prepare()
                player.seekTo(currentIndex, positionNow)
                if (playingNow) player.play()
            }
        }
        updateSortedSongs()
        refreshLibrary()
    }
    internal var importingMotion by mutableStateOf(false)
        private set

    internal fun chooseHomeMotion(uri: android.net.Uri) {
        if (importingMotion) return
        importingMotion = true
        viewModelScope.launch {
            val previous = settings.value.motionKey
            try {
                val key = withContext(Dispatchers.IO) { btm.m.auraplayer.data.HomeMotion.importFile(app,uri) }
                updateSettings { it.copy(motionKey = key, motionEnabled = true) }
                withContext(Dispatchers.IO) { btm.m.auraplayer.data.HomeMotion.remove(app, previous) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = if (e.message == "SIZE") "文件超过 64 MB" else "无法解码动态背景，请换用短视频或动图"
                android.widget.Toast.makeText(app,reason,android.widget.Toast.LENGTH_LONG).show()
            } finally { importingMotion = false }
        }
    }

    internal fun removeHomeMotion() {
        if (importingMotion) return
        val old = settings.value.motionKey
        updateSettings { it.copy(motionKey = "", motionEnabled = false) }
        viewModelScope.launch(Dispatchers.IO) { btm.m.auraplayer.data.HomeMotion.remove(app, old) }
    }

    fun updateSettings(transform: (Appearance) -> Appearance) {
        val before = settings.value
        settings.update(transform)
        val after = settings.value
        if (before != after) AppJournal.activity("SETTINGS_UPDATE", "changed")
        if (before.localTaste != after.localTaste || before.cloudDisabled != after.cloudDisabled ||
            before.activePlatforms != after.activePlatforms) favoriteSamples.bind(tasteOwners())
        if ((before.activePlatforms != after.activePlatforms || after.cloudDisabled) && permissionResult == null) {
            batchJob?.cancel()
        }
        if (before.activePlatforms != after.activePlatforms || after.cloudDisabled) tagReviewOpen = false
        if (before.heartbeatEnabled && !after.heartbeatEnabled) leaveHeartbeat()
        if (!before.cloudDisabled && after.cloudDisabled) shutdownCloud()
        else if (before.cloudDisabled && !after.cloudDisabled) { restoreAccount(); refreshQq() }
        val previousSearch = catalogSearchOverride ?: before.cloudSearchSource
        catalogSearchOverride = if (before.cloudSearchSource != after.cloudSearchSource) null
            else after.catalogSearchOverride(catalogSearchOverride)
        val providerChanged = searchCloud && (previousSearch != searchSource ||
            (searchSource == MIX && before.activePlatforms != after.activePlatforms))
        if (before.search != after.search || before.cloudDisabled != after.cloudDisabled || providerChanged) {
            if (searchHistory.size > after.search.historyLimit) {
                val trimmed = searchHistory.take(after.search.historyLimit)
                searchHistory = trimmed
                history.saveSearchHistory(trimmed)
            }
            val defaultsChanged = before.search.defaultScope != after.search.defaultScope ||
                before.search.defaultCategory != after.search.defaultCategory
            val scopeOrCategoryChanged = syncSearchStateToSettings(
                forceDefaults = defaultsChanged && !after.search.rememberFilters,
            )
            val localMatchChanged = !searchCloud && (
                before.search.localFields != after.search.localFields ||
                    before.search.multiKeyword != after.search.multiKeyword ||
                    before.search.ignoreCase != after.search.ignoreCase ||
                    before.search.prioritizeTitleMatch != after.search.prioritizeTitleMatch
                )
            val lyricSearchChanged = before.search.searchLyrics != after.search.searchLyrics
            if ((scopeOrCategoryChanged || localMatchChanged || providerChanged || lyricSearchChanged) &&
                searchQuery.isNotBlank()
            ) submitSearch()
        }
        if (before.whitelist != after.whitelist || before.blacklist != after.blacklist || before.filenameBlockRules != after.filenameBlockRules ||
            before.durationFilter != after.durationFilter || before.minimumSeconds != after.minimumSeconds) refreshLibrary(debounce = true)
    }
    fun refreshLibrary(debounce: Boolean = false, onComplete: ((Int) -> Unit)? = null) {
        hasPermission = ContextCompat.checkSelfPermission(app, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            if (debounce) delay(300)
            scanning = true
            try {
                val blockedUris = withContext(Dispatchers.IO) { blockedSongsStore.blockedUris() }
                val scanned = if (hasPermission) MediaLibrary(app).scan(settings.value, blockedUris) else emptyList()
                val manual = withContext(Dispatchers.IO) { ManualImportStore(app).load() }
                val workshopMounted = withContext(Dispatchers.IO) { app.workshop.loadMountedLocalSongs() }
                manualImportCount = manual.size
                val merged = mergeSongLists(mergeSongLists(scanned, manual), workshopMounted).filterNot { it.uri in blockedUris }
                songs = merged
                updateSortedSongs()
                if (error == tr("scan_error", "读取音乐失败，请重新扫描")) error = null
                knownSongs.putAll(merged.associateBy { it.key })
                onComplete?.invoke(merged.size)
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) {
                hasPermission = false
                val blockedUris = withContext(Dispatchers.IO) { blockedSongsStore.blockedUris() }
                val manual = withContext(Dispatchers.IO) { ManualImportStore(app).load() }
                val workshopMounted = withContext(Dispatchers.IO) { app.workshop.loadMountedLocalSongs() }
                manualImportCount = manual.size
                val fallback = mergeSongLists(manual, workshopMounted).filterNot { it.uri in blockedUris }
                songs = fallback
                updateSortedSongs()
                knownSongs.putAll(fallback.associateBy { it.key })
                onComplete?.invoke(fallback.size)
            }
            catch (e: Exception) { android.util.Log.e("AuraMediaLibrary", "MediaStore scan failed", e); error = tr("scan_error", "读取音乐失败，请重新扫描") }
            finally { scanning = false }
        }
    }

    fun importManualSongs(drafts: List<ManualAudioDraft>, onComplete: (Int) -> Unit = {}) {
        if (drafts.isEmpty()) {
            onComplete(0)
            return
        }
        viewModelScope.launch {
            val (addedCount, manualSongs, blockedUris) = withContext(Dispatchers.IO) {
                val store = ManualImportStore(app)
                val count = store.addAll(drafts)
                Triple(count, store.load(), blockedSongsStore.blockedUris())
            }
            manualImportCount = manualSongs.size
            val merged = mergeSongLists(songs, manualSongs).filterNot { it.uri in blockedUris }
            songs = merged
            updateSortedSongs()
            knownSongs.putAll(merged.associateBy { it.key })
            onComplete(addedCount)
        }
    }

    fun scanFolder(treeUri: android.net.Uri, onComplete: (Int) -> Unit = {}) {
        hasPermission = ContextCompat.checkSelfPermission(app, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            scanning = true
            try {
                val blockedUris = withContext(Dispatchers.IO) { blockedSongsStore.blockedUris() }
                val result = MediaLibrary(app).scanTree(treeUri, settings.value, blockedUris)
                val manual = withContext(Dispatchers.IO) { ManualImportStore(app).load() }
                manualImportCount = manual.size
                val folderUris = result.folderSongs.mapTo(hashSetOf()) { it.uri }
                val retained = songs.filterNot { existing ->
                    if (existing.cloud || existing.uri in folderUris || existing.uri in blockedUris) return@filterNot true
                    if (result.volume.isNotBlank() && result.relativePrefix.isNotBlank()) {
                        val sameVolume = existing.volume.equals(result.volume, ignoreCase = true)
                        val normPath = LibraryFilter.normalize(existing.relativePath)
                        sameVolume && normPath.startsWith(result.relativePrefix, ignoreCase = true)
                    } else if (result.volume.isNotBlank() && result.relativePrefix.isEmpty()) {
                        existing.volume.equals(result.volume, ignoreCase = true)
                    } else {
                        false
                    }
                }
                val workshopMounted = withContext(Dispatchers.IO) { app.workshop.loadMountedLocalSongs() }
                val merged = mergeSongLists(mergeSongLists(retained + result.folderSongs, manual), workshopMounted).filterNot { it.uri in blockedUris }
                songs = merged
                updateSortedSongs()
                if (error == tr("scan_error", "读取音乐失败，请重新扫描")) error = null
                knownSongs.putAll(merged.associateBy { it.key })
                onComplete(result.folderSongs.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("AuraMediaLibrary", "Partial folder scan failed", e)
                error = tr("scan_error", "读取音乐失败，请重新扫描")
            } finally {
                scanning = false
            }
        }
    }

    fun blockSong(song: Song) {
        blockSongs(listOf(song))
    }

    fun blockSongs(tracks: List<Song>) {
        val targets = tracks.filter { !it.cloud && it.uri.isNotBlank() }.distinctBy { it.uri }
        if (targets.isEmpty()) return
        val targetUris = targets.mapTo(hashSetOf()) { it.uri }
        val targetKeys = targets.mapTo(hashSetOf()) { it.key }
        songs = songs.filterNot { it.uri in targetUris }
        updateSortedSongs()
        searchResults = searchResults.filterNot { !it.cloud && it.uri in targetUris }
        searchHits = searchHits.filterNot { !it.cloud && it.song?.uri in targetUris }
        controller?.let { player ->
            if (player.currentMediaItem?.mediaId in targetKeys) player.pause()
            for (index in player.mediaItemCount - 1 downTo 0) {
                if (player.getMediaItemAt(index).mediaId in targetKeys) player.removeMediaItem(index)
            }
        }
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                var latest: List<BlockedSong>? = null
                for (song in targets) {
                    val fileName = blockedSongsStore.resolveFileName(song)
                    latest = blockedSongsStore.add(song, fileName)
                }
                latest
            }
            if (updated != null) blockedSongs = updated
        }
    }

    fun unblockSong(uri: String) {
        if (uri.isBlank()) return
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                blockedSongsStore.remove(uri)
            }
            blockedSongs = updated
            refreshLibrary(debounce = false)
        }
    }

    fun resolveBlockedSongFileName(uri: String) {
        if (uri.isBlank()) return
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                val resolved = blockedSongsStore.resolveFileNameFromUri(uri)
                if (resolved.isNotBlank()) blockedSongsStore.updateFileName(uri, resolved) else null
            }
            if (updated != null) blockedSongs = updated
        }
    }

    private fun mergeSongLists(primary: List<Song>, secondary: List<Song>): List<Song> {
        val byUri = linkedMapOf<String, Song>()
        for (song in primary) byUri[song.uri] = song
        for (song in secondary) byUri.putIfAbsent(song.uri, song)
        val collator = java.text.Collator.getInstance()
        return byUri.values.sortedWith { first, second -> collator.compare(first.title, second.title) }
    }
    /**
     * Auto-fill the active cloud queue when the end is close. Trigger on the last 3 items or when
     * the remaining time of the current plus following tracks is <= 5 minutes (instead of always
     * preloading at 5 items left, which could fire immediately on short feeds and very early on
     * long playlists). Retries transient failures once/twice with backoff and caps repeated loads
     * for the same track so a provider returning duplicate/empty pages cannot spin.
     */
    private fun maybeAutoFillQueue(player: Player) {
        if (!cloudEnabled || originalHeartbeatQueue != null || roamingModeActive) return
        val content = cloudQueue ?: return
        if (content.loading || !content.hasMore) return
        val total = player.mediaItemCount
        val index = player.currentMediaItemIndex
        if (total <= 0 || index !in 0 until total) return
        val currentKey = player.currentMediaItem?.mediaId
        if (currentKey != null && currentKey != queueFillLastTrackKey) {
            queueFillLastTrackKey = currentKey
            queueFillSameTrackCount = 0
        }
        val remainingItems = total - index
        val currentDuration = player.duration.takeIf { it > 0L }
            ?: knownSongs[currentKey]?.duration?.coerceAtLeast(0L) ?: 0L
        var remainingMs = (currentDuration - player.currentPosition.coerceAtLeast(0L)).coerceAtLeast(0L)
        val lookAhead = minOf(total, index + 10)
        for (i in index + 1 until lookAhead) {
            val item = player.getMediaItemAt(i)
            remainingMs += knownSongs[item.mediaId]?.duration?.coerceAtLeast(0L) ?: 0L
        }
        val nearEnd = remainingItems <= 3 || (remainingMs in 1..300_000L)
        if (!nearEnd) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (content.failed) {
            if (queueFillFailures >= 2 || now < queueFillRetryAtMs) return
            content.failed = false
        }
        if (queueFillSameTrackCount >= 3) return
        queueFillSameTrackCount++
        AppJournal.activity("AUTO_FILL", "queue | ${content.playlist.name.take(50)} | index=${index + 1}/$total | remain=${remainingItems} | ${remainingMs / 1000L}s")
        loadCloudSongs(content)
    }

    internal fun playInOrder(tracks: List<Song>, index: Int) {
        if(index !in tracks.indices) return
        controller?.let { player ->
            if(player.shuffleModeEnabled) player.shuffleModeEnabled=false
            if(player.repeatMode==Player.REPEAT_MODE_ONE) player.repeatMode=Player.REPEAT_MODE_ALL
        }
        play(tracks.toList(),index)
    }
    fun play(queue: List<Song>, start: Int = 0, shuffle: Boolean = false, sourceId: Long = 0L) {
        if (queue.isEmpty()) return
        AppJournal.record(AppEvent.PLAY, MixRank.source(queue[start.coerceIn(queue.indices)]), queue.size)
        queue.getOrNull(start.coerceIn(queue.indices))?.let { song ->
            AppJournal.activity("PLAY_START", "${MixRank.source(song)} | ${song.title.take(80)} - ${song.artist.take(80)} | queue=${queue.size} shuffle=$shuffle")
        }
        rescue?.cancel(); clearRescue(); returnRoutes.clear()
        qualityPrompt = null
        manualTarget = null
        manualSourceJob?.cancel()
        playbackIssue = null
        val player = controller ?: run { error = tr("player_connecting", "播放服务正在连接，请稍后重试"); return }
        cancelHeartbeat()
        originalHeartbeatQueue = null
        roamingModeActive = false
        lastExitedRoamingAtMs = 0L
        roamingRefreshJob?.cancel()
        roamingLoadMoreJob?.cancel()
        if (playbackMode == HEARTBEAT_PLAYBACK_MODE || playbackMode == ROAMING_PLAYBACK_MODE) playbackMode = 0
        sodaModeTitle = null
        pendingSodaPlayer = null
        cloudQueue = null
        knownSongs.putAll(queue.associateBy { it.key })
        val items = queue.map { mediaItem(it, sourceId) }
        val startIndex = if (shuffle) items.indices.random() else start.coerceIn(0, items.lastIndex)
        if (shuffle) {
            player.repeatMode = Player.REPEAT_MODE_ALL
            player.shuffleModeEnabled = true
            playbackMode = 1
        } else {
            playbackMode = when {
                player.repeatMode == Player.REPEAT_MODE_ONE -> 2
                player.shuffleModeEnabled -> 1
                else -> 0
            }
        }
        upgradeJob?.cancel()
        upgradeChecked = false
        val selected=queue[startIndex]
        val at=when {
            shuffle -> 0L
            player.currentMediaItem?.mediaId==selected.key && player.playbackState!=Player.STATE_ENDED -> player.currentPosition.coerceAtLeast(0L)
            else -> history.resume(selected.key,selected.duration)
        }
        firstRoute?.cancel()
        sodaRace?.cancel()
        warmNext?.cancel()
        val policy=RoutePolicy.get(app)
        val cached=readyInput(selected,policy)
        if(cached!=null){
            AppJournal.record(AppEvent.WARM_REUSED,MixRank.source(selected))
            val routed=items.toMutableList()
            routed[startIndex]=routedItem(items[startIndex],selected,cached)
            player.setMediaItems(routed,startIndex,at)
        } else if(policy==RoutePolicy.SOURCE && !RoutePolicy.fast(app,selected) && policy.tryInput(canRouteFirst(selected),false)){
            player.stop()
            player.setMediaItems(items,startIndex,at)
            player.playWhenReady=true
            firstRoute=viewModelScope.launch {
                val hit=try { FusionScript.resolve(app,selected,budgetMs=2400L) }
                    catch(e:CancellationException){throw e} catch(_:Exception){null}
                ensureActive()
                if(controller!==player || player.playbackState!=Player.STATE_IDLE)return@launch
                if(hit!=null && player.playWhenReady && player.currentMediaItemIndex==startIndex &&
                    player.currentMediaItem?.mediaId==selected.key && canRouteFirst(selected) &&
                    RoutePolicy.get(app)==policy && FusionScript.sources(app).any { it.ready && it.tag==hit.provider }){
                    player.replaceMediaItem(startIndex,routedItem(items[startIndex],selected,hit))
                }
                if(player.mediaItemCount>0)player.prepare()
            }
            return
        } else player.setMediaItems(items, startIndex, at)
        player.prepare()
        player.play()
    }
    // A script URL is temporary: keep the original library key, metadata and restart URI.
    private fun matchedMediaItem(original: Song, replacement: Song, targetLevel: StreamQuality? = null, code: String? = null, sourceTrack: Song? = null): MediaItem {
        returnedInput = null
        val transportId = ++attemptSerial
        playbackAttempt = if (replacement.provider.startsWith("script:")) {
            PlaybackAttempt(original, replacement.provider, transportId, sourceTrack ?: original)
        } else null
        rescueOriginal = original
        val tag = if (replacement.provider.startsWith("script:")) replacement.provider else replacement.key
        rescueTried += tag
        val recording = sourceTrack ?: replacement.takeIf { it.cloud } ?: original
        returnRoutes.put(transportId,ReturnRoutes.Route(original,recording,tag,independentOnly))
        rescuedKey = original.key
        knownSongs[original.key] = original
        val base = mediaItem(original, sourceIdOf(controller?.currentMediaItem))
        val extras = android.os.Bundle(base.mediaMetadata.extras ?: android.os.Bundle()).apply {
            putLong("transportId", transportId)
            targetLevel?.let { putString("inputRequest", it.level) }
            if (targetLevel == null && playbackAttempt != null)
                putString("fallbackPreference", defaultFor(original).level)
            code?.let { putString("inputCode", it) }
            playbackAttempt?.let { putLong("sourceAttempt", it.token) }
            putString("restartUri", base.localConfiguration?.uri?.toString() ?: original.uri)
        }
        // Transport may change, but queue, history, likes and resume all belong to the selected recording.
        val target = if(replacement.provider.startsWith("script:"))
            // The same URL can serve multiple tiers. Give Media3 a distinct local identity;
            // the fragment is removed by the service before constructing the network request.
            android.net.Uri.parse(replacement.uri).buildUpon().scheme("scriptmedia").fragment("input-$transportId").build()
        else if (ManualQuality.needsVerification(original.provider) && replacement.key==original.key && targetLevel!=null)
            android.net.Uri.parse(original.uri).buildUpon().appendQueryParameter("quality",targetLevel.level).build()
        else requireNotNull(mediaItem(replacement).localConfiguration).uri
        return base.buildUpon().setUri(target)
            .setMediaMetadata(base.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }
    private fun mediaItem(song: Song): MediaItem = mediaItem(song, 0L, false, null)
    private fun mediaItem(
        song: Song,
        sourceId: Long = 0L,
        manualQuality: Boolean = false,
        qualityOverride: btm.m.auraplayer.playback.StreamQuality? = null,
    ): MediaItem {
        val targetQuality = qualityOverride ?: if (song.isQq) qqQuality else neteaseQuality
        val uri = if (song.isCatalog && manualQuality) {
            android.net.Uri.parse(song.uri).buildUpon().appendQueryParameter("quality",targetQuality.level).build().toString()
        } else if (song.isCatalog) song.uri else if (song.cloud) {
            val base = android.net.Uri.parse(song.uri)
            base.buildUpon().clearQuery().apply {
                for (name in base.queryParameterNames) {
                    if (name != "quality" && name != "manual") {
                        base.getQueryParameters(name).forEach { value -> appendQueryParameter(name, value) }
                    }
                }
                // Default quality is resolved when this track is opened, not when it entered the queue.
                if (manualQuality) {
                    appendQueryParameter("quality", targetQuality.level)
                    appendQueryParameter("manual", "1")
                }
            }.build().toString()
        } else {
            song.workshopPluginId?.let { WorkshopClient.mediaUri(it, song.uri) } ?: song.uri
        }
        return MediaItem.Builder().setMediaId(song.key).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
            // Legacy controllers determine rating type from the queue item on transition.
            .setUserRating(androidx.media3.common.HeartRating(isFavorite(song)))
            // OriginOS 原子随身听读 framework RATING（overallRating 映射），收藏态需同时写入。
            .setOverallRating(androidx.media3.common.HeartRating(isFavorite(song)))
            .setExtras(android.os.Bundle().apply {
                if (manualQuality && song.cloud) {
                    putLong("transportId", ++attemptSerial)
                    putBoolean("manualDecode",true)
                }
                putLong("albumId", song.albumId); putLong("artistId", song.artistId)
                putLong("sourceId", if (sourceId > 0L) sourceId else song.albumId)
                putString("artists", encodeSongArtists(song.artists))
                if (song.workshopPluginId != null || song.isCatalog) putString("provider", song.provider)
                if (song.cloud) putBoolean("catalogVip", song.vip)
                if (song.isCatalog) { putString("catalogUri",song.uri); putLong("catalogId", song.id) }
                if (song.albumRemoteId.isNotEmpty()) putString("albumRemoteId", song.albumRemoteId)
            })
            .setDurationMs(song.duration).setArtworkUri(song.artwork.takeIf { it.isNotBlank() }?.let(android.net.Uri::parse)).build()).build()
    }

    /** Retro home suggestions queue immediately after the current song. */
    fun playNext(tracks: List<Song>) {
        if (tracks.isEmpty()) return
        val player = controller ?: run { error = tr("player_connecting", "播放服务正在连接，请稍后重试"); return }
        knownSongs.putAll(tracks.associateBy { it.key })
        if (player.mediaItemCount == 0) { play(tracks); return }
        val next = (player.currentMediaItemIndex + 1).coerceIn(0, player.mediaItemCount)
        player.addMediaItems(next, tracks.map(::mediaItem))
        if (!player.isPlaying) {
            player.seekToDefaultPosition(next)
            player.prepare()
            player.play()
        }
    }
    private fun songFor(item: MediaItem): Song = knownSongs.getOrPut(item.mediaId) {
        val md = item.mediaMetadata
        val cloud = item.mediaId.startsWith("cloud:")
        val isQq = item.mediaId.startsWith("cloud:qq:")
        val itemUri = item.localConfiguration?.uri
        val cleanUri = when {
            !cloud -> item.mediaId.removePrefix("local:")
            btm.m.auraplayer.data.catalogUriFromKey(item.mediaId) != null -> md.extras?.getString("catalogUri") ?: btm.m.auraplayer.data.catalogUriFromKey(item.mediaId)!!
            md.extras?.getString("restartUri")?.startsWith("aura://")==true -> md.extras!!.getString("restartUri")!!.substringBefore('?')
            itemUri != null && itemUri.scheme == "aura" -> itemUri.buildUpon().clearQuery().build().toString()
            isQq -> "aura://qqmusic/${item.mediaId.removePrefix("cloud:qq:")}"
            else -> "aura://netease/${item.mediaId.removePrefix("cloud:")}"
        }
        val numericId = item.mediaId.removePrefix("cloud:qq:").removePrefix("cloud:").toLongOrNull()
            ?: item.mediaId.hashCode().toLong()
        Song(md.extras?.getLong("catalogId", numericId) ?: numericId,
            md.title?.toString().orEmpty(), md.artist?.toString().orEmpty(), md.albumTitle?.toString().orEmpty(),
            albumId = md.extras?.getLong("albumId") ?: 0L, artistId = md.extras?.getLong("artistId") ?: 0L,
            duration = item.mediaMetadata.durationMs ?: 0,
            uri = cleanUri, vip = md.extras?.getBoolean("catalogVip") == true,
            artwork = md.artworkUri?.toString().orEmpty(), cloud = cloud,
            artists = decodeSongArtists(md.extras?.getString("artists")),
            provider = if (isQq) PROVIDER_QQ else md.extras?.getString("provider") ?: cleanUri.substringAfter("aura://catalog/", "").substringBefore('/'),
            albumRemoteId = md.extras?.getString("albumRemoteId").orEmpty())
    }
    internal fun retryEmptyLyrics() {
        val song=current ?: return
        if (lyricsLoading || lyrics.isNotEmpty() || lyricKey!=song.key) return
        lyricKey=null
        loadLyrics(song, retryMiss = true)
    }

    private fun loadLyrics(song: Song?, retryMiss: Boolean = false) {
        val route = returnRoutes.get(lastTransport,song?.key)
        val alternate = route?.source?.takeIf { it.key != song?.key }
        val preferred = route?.tag?.takeIf { it.startsWith("script:") }
        val identity = song?.let { listOf(it.key, it.title, it.artist, it.album, it.duration, it.modified, alternate?.key to preferred) }
        if (lyricKey == song?.key && lyricIdentity == identity) return
        if (lyricKey != null && lyricKey == song?.key && lyricIdentity?.dropLast(1) != identity?.dropLast(1))
            lyricRepository.invalidate(lyricKey!!)
        lyricIdentity = identity
        val generation = ++lyricGeneration
        audioJob?.cancel(); localAudioBase = null; localAudioDetails = null
        if (song != null && !song.cloud) audioJob = viewModelScope.launch {
            val detail = withContext(Dispatchers.IO) { btm.m.auraplayer.playback.AudioDetails.inspect(app, song) }
            if (current?.key == song.key) { localAudioBase = detail; localAudioDetails = detail.withFormat(audioFormat) }
        }
        lyricKey = song?.key; lyricJob?.cancel(); lyrics = emptyList(); resolvedLyricsVariant = null; hasDualTranslationSources = false; lyricsLoading = song != null
        if (song == null) return
        lyricJob = viewModelScope.launch {
            try {
                lyricRepository.resolveLyrics(song, alternate, retryMiss).collect { resolved ->
                    if (generation != lyricGeneration || current?.key != song.key) return@collect
                    val selected = if (resolved.primaryLines.isEmpty() && song.cloud) {
                        val extra = withTimeoutOrNull(10500L) {
                            FusionSearch.lyricFallback(this@AuraViewModel,song,alternate,preferred)
                        }
                        if (generation != lyricGeneration || current?.key != song.key) return@collect
                        extra?.also {
                            lyricRepository.updateResolvedLyrics(song.key,it)
                            PlaybackService.activeInstance?.supplyBluetoothLyrics(song.key,it.primaryLines)
                        } ?: resolved
                    } else resolved
                    resolvedLyricsVariant = selected
                    hasDualTranslationSources = selected.hasDualTranslationSources
                    lyrics = selected.select(lyricTranslationSource)
                    lyricsLoading = false
                    if (lyrics.isNotEmpty()) {
                        app.floatingLyricsController.updateResolvedLyrics(song.key, selected)
                        app.hyperIslandLyricsController.updateResolvedLyrics(song.key, selected)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("AuraLyrics", "Lyrics lookup failed", e) }
            finally { if (generation == lyricGeneration) lyricsLoading = false }
        }
    }
    fun lyricsOptions(translation: Boolean, pronunciation: Boolean) {
        showTranslation = translation; showPronunciation = pronunciation
        playbackPreferences.translation = translation; playbackPreferences.pronunciation = pronunciation
    }
    fun changeLyricTranslationSource(source: btm.m.auraplayer.playback.LyricTranslationSource) {
        lyricTranslationSource = source
        playbackPreferences.translationSource = source
        resolvedLyricsVariant?.let { lyrics = it.select(source) }
        app.floatingLyricsController.notifyTranslationSourceChanged()
        app.hyperIslandLyricsController.notifyTranslationSourceChanged()
    }
    internal suspend fun generateCurrentLlmTranslation(
        song: Song,
        config: LlmTranslationConfig,
        additionalStylePrompt: String,
    ): Boolean {
        if (current?.key != song.key || lyricKey != song.key) return false
        val resolved = resolvedLyricsVariant ?: return false
        val translated = LlmTranslator.translate(
            songKey = song.key,
            songTitle = song.title,
            artist = song.artist,
            albumTitle = song.album,
            lines = resolved.primaryLines,
            config = config,
            apiKey = app.llmTranslation.apiKeyFor(config.provider),
            cacheRoot = app.cacheDir,
            forceRefresh = true,
            additionalStylePrompt = additionalStylePrompt,
        ) ?: return false
        val updated = resolved.copy(llmLines = translated)
        if (current?.key == song.key && lyricKey == song.key) {
            lyricJob?.cancel()
            resolvedLyricsVariant = updated
            hasDualTranslationSources = updated.hasDualTranslationSources
            lyrics = updated.select(lyricTranslationSource)
            lyricsLoading = false
        }
        app.floatingLyricsController.updateResolvedLyrics(song.key, updated)
        app.hyperIslandLyricsController.updateResolvedLyrics(song.key, updated)
        lyricRepository.updateResolvedLyrics(song.key, updated)
        return true
    }

    private val llmRegenerationEvents = Channel<LlmRegenerationNotice>(Channel.BUFFERED)
    internal val llmRegenerationNotices = llmRegenerationEvents.receiveAsFlow()
    internal var llmRegenerationInProgress by mutableStateOf(false)
        private set
    internal var llmRegenerationRevision by mutableIntStateOf(0)
        private set

    internal fun regenerateLlmTranslation(entry: LlmTranslationCacheEntry, prompt: String): Boolean {
        if (llmRegenerationInProgress) return false
        val store = app.llmTranslation
        val config = store.state.value
        val apiKey = store.apiKeyFor(config.provider)
        if (!config.enabled || apiKey.isBlank() || config.activeModel().isBlank()) {
            llmRegenerationEvents.trySend(LlmRegenerationNotice(LlmRegenerationStatus.SetupRequired, entry.songTitle))
            return false
        }

        llmRegenerationInProgress = true
        llmRegenerationEvents.trySend(LlmRegenerationNotice(LlmRegenerationStatus.Started, entry.songTitle))
        viewModelScope.launch {
            val updated = try {
                LlmTranslator.regenerateCachedEntry(
                    entry = entry,
                    config = config,
                    apiKey = apiKey,
                    cacheRoot = app.cacheDir,
                    additionalStylePrompt = prompt,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                llmRegenerationInProgress = false
            }
            val status = if (updated != null) {
                llmRegenerationRevision++
                notifyLlmTranslationCacheChanged()
                LlmRegenerationStatus.Succeeded
            } else {
                LlmRegenerationStatus.Failed
            }
            llmRegenerationEvents.trySend(LlmRegenerationNotice(status, entry.songTitle))
        }
        return true
    }

    fun notifyLlmTranslationCacheChanged(songKey: String? = null) {
        LlmTranslator.clearMemoryCache()
        if (songKey == null) lyricRepository.clear() else lyricRepository.invalidate(songKey)
        current?.let { activeSong ->
            if (songKey == null || activeSong.key == songKey) {
                lyricKey = null
                loadLyrics(activeSong)
            }
        }
    }
    fun seekTo(value: Long) {
        val at=value.coerceIn(0L, duration.coerceAtLeast(0))
        AppJournal.activity("SEEK", "to=${at}ms")
        activeCast?.let { it.seek(at); return }
        controller?.seekTo(at)
        position=at
    }
    fun queueTo(index: Int) { controller?.let { if (index in 0 until it.mediaItemCount) { if(index!=it.currentMediaItemIndex) {
            val target=it.getMediaItemAt(index)
            it.seekTo(index,history.resume(target.mediaId,target.mediaMetadata.durationMs?:0L))
        }; it.play() } } }
    internal fun editQueue(snapshot: List<Song>, at: Int, removeAt: Int?): btm.m.auraplayer.playback.QueueUndo? {
        if (controller == null || queue !== snapshot || queueIndex != at) return null
        if (removeAt == null && (roamingModeActive || originalHeartbeatQueue != null || heartbeatLoading)) return null
        return PlaybackService.activeInstance?.editQueue(snapshot.map(Song::key), at, removeAt)?.also {
            AppJournal.record(AppEvent.QUEUE_EDIT, number = it.remaining.size)
        }
    }

    internal fun undoQueueEdit(undo: btm.m.auraplayer.playback.QueueUndo): Boolean =
        controller != null && queue.size == undo.remaining.size &&
            queue.indices.all { queue[it].key == undo.remaining[it] } &&
            PlaybackService.activeInstance?.restoreQueue(undo) == true

    internal fun queuePlaylistCandidates(snapshot: List<Song>): List<Song> {
        val enabled = app.workshop.state.value.installed.filter { it.enabled }.mapTo(hashSetOf()) { it.manifest.id }
        val local = if (snapshot.any { !it.cloud }) songs.mapTo(hashSetOf(), Song::key) else emptySet()
        val blocked = blockedSongsStore.blockedUris()
        return queuePlaylistSongs(snapshot, local, enabled, cloudEnabled).filterNot { it.uri in blocked }
    }

    fun removeQueue(index: Int) { controller?.let { if (index in 0 until it.mediaItemCount) it.removeMediaItem(index) } }
    fun moveQueue(from: Int, to: Int) { controller?.let {
        if (from in 0 until it.mediaItemCount && to in 0 until it.mediaItemCount && from != to) it.moveMediaItem(from, to)
    } }
    fun cyclePlaybackMode() {
        val player = controller ?: return
        when {
            originalHeartbeatQueue != null -> leaveHeartbeat()
            heartbeatLoading -> cancelHeartbeat().also { setListRepeat(player) }
            roamingModeActive -> {
                roamingModeActive = false
                lastExitedRoamingAtMs = android.os.SystemClock.elapsedRealtime()
                playbackMode = 0
                setListRepeat(player)
            }
            playbackMode == 0 -> { player.repeatMode = Player.REPEAT_MODE_ALL; player.shuffleModeEnabled = true }
            playbackMode == 1 -> { player.shuffleModeEnabled = false; player.repeatMode = Player.REPEAT_MODE_ONE }
            lastExitedRoamingAtMs > 0L && android.os.SystemClock.elapsedRealtime() - lastExitedRoamingAtMs <= 10_000L -> {
                lastExitedRoamingAtMs = 0L
                roamingModeActive = true
                playbackMode = ROAMING_PLAYBACK_MODE
                setListRepeat(player)
            }
            cloudEnabled && settings.value.heartbeatEnabled && account != null && current?.netease == true -> {
                lastExitedRoamingAtMs = 0L
                enterHeartbeat(player)
            }
            else -> {
                lastExitedRoamingAtMs = 0L
                setListRepeat(player)
            }
        }
    }

    private fun setListRepeat(player: Player) {
        player.shuffleModeEnabled = false
        player.repeatMode = Player.REPEAT_MODE_ALL
    }
    fun refreshQualities() {
        val song = current?.takeIf { it.cloud } ?: return
        qualityJob?.cancel()
        val sameSong = qualitySongKey == song.key
        qualityJob = viewModelScope.launch {
            qualityLoading = true; qualityError = false
            if (!sameSong) {
                availableQualities = emptyList()
                qualityDetails = emptyList()
            }
            qualitySongKey = song.key
            val streamFallback = streamInfo?.let { stream ->
                btm.m.auraplayer.playback.StreamQuality.entries.firstOrNull { it.level == stream.level }?.let {
                    listOf(btm.m.auraplayer.playback.CloudQuality(it, btm.m.auraplayer.playback.AudioDetails(
                        codec = stream.codec, sampleRate = stream.sampleRate, bits = stream.bits, bitrate = stream.bitrate)))
                }
            }.orEmpty()
            try {
                val fetched = when {
                    song.isCatalog -> CatalogClient.qualities.map { btm.m.auraplayer.playback.CloudQuality(it,btm.m.auraplayer.playback.AudioDetails()) }
                    song.isQq -> app.qq.qualityDetails(song.qqMid())
                    else -> app.api.qualityDetails(song.id)
                }
                // The stream endpoint can already have resolved a usable level while
                // detail returns no catalogue (this is common for guest/DRM tracks).
                val levels = if (fetched.isNotEmpty()) fetched else streamFallback
                if (current?.key == song.key) { qualityDetails = levels; availableQualities = levels.map { it.quality } }
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (current?.key == song.key) {
                    qualityError = true
                    if (qualityDetails.isEmpty() && streamFallback.isNotEmpty()) {
                        qualityDetails = streamFallback
                        availableQualities = streamFallback.map { it.quality }
                    }
                }
            }
            finally { if (current?.key == song.key) qualityLoading = false }
        }
    }
    internal data class QualityPrompt(val key:String, val level:StreamQuality, val reason:String)
    internal var qualityPrompt by mutableStateOf<QualityPrompt?>(null); private set
    private var manualSourceJob: Job? = null
    private var manualTarget: Pair<String, StreamQuality>? = null
    private var matchedQuality by mutableStateOf<StreamQuality?>(null)
    private fun hasQualityInput(song:Song):Boolean {
        val origin=MixRank.source(song)
        val active=settings.value.activePlatforms
        if (!cloudEnabled || origin !in active) return false
        val cross=app.getSharedPreferences("fusion.tools",0).getBoolean("match",true)
        return FusionScript.hasInput(app,if (cross) active else listOf(origin))
    }
    private fun offerManualSource(song:Song, value:StreamQuality, reason:String) {
        manualTarget=null
        rescue?.cancel()
        if (!hasQualityInput(song)) {
            Toast.makeText(app, "$reason 当前没有可用音源，仅使用原平台返回的音频。", Toast.LENGTH_LONG).show()
            return
        }
        qualityPrompt=QualityPrompt(song.key,value,reason)
        if (!settings.value.askSourceQuality) confirmSourcePrompt(false)
    }
    internal fun dismissSourcePrompt() { qualityPrompt = null }
    internal fun confirmSourcePrompt(rememberChoice:Boolean) {
        val request = qualityPrompt ?: return
        qualityPrompt = null
        val song = current?.takeIf { it.key == request.key && cloudEnabled } ?: return
        val player = controller ?: return
        val index = player.currentMediaItemIndex
        if(index<0 || player.currentMediaItem?.mediaId!=song.key) return
        if(rememberChoice) updateSettings { it.copy(askSourceQuality=false) }
        val level = request.level
        fun notifyUser(message:String) { android.widget.Toast.makeText(app,message,android.widget.Toast.LENGTH_SHORT).show() }
        if (!hasQualityInput(song)) { notifyUser("请先在工坊导入并启用可信音源");return }
        if (playbackPreferences.effectiveQuality(level, NetworkTrafficPolicy.isMetered(app))!=level) {
            notifyUser("当前流量设置限制了此音质，请连接 Wi-Fi 或调整流量设置");return
        }
        manualSourceJob?.cancel()
        val priorToken = player.currentMediaItem?.mediaMetadata?.extras?.getLong("transportId")
        val active = playbackAttempt?.takeIf { it.token == priorToken }?.tag
        manualSourceJob=viewModelScope.launch {
            notifyUser("正在匹配音源，当前播放将继续")
            val result = try {
                val previous = playbackAttempt?.takeIf { it.token == priorToken }?.sourceTrack
                    ?: returnRoutes.manualCandidate(priorToken,song)
                DefaultUpgrade.manual(this@AuraViewModel, song, level, previous, active)
            }
                catch (e:CancellationException) { throw e } catch (_:Exception) { null }
            ensureActive()
            if (!cloudEnabled || player.currentMediaItemIndex!=index || player.currentMediaItem?.mediaId!=request.key) return@launch
            if (player.currentMediaItem?.mediaMetadata?.extras?.getLong("transportId") != priorToken) return@launch
            if (result == null || MixRank.source(result.track) !in settings.value.activePlatforms ||
                (result.track.key != song.key && !FusionSearch.matching(this@AuraViewModel,song)) ||
                FusionScript.sources(app).none { it.ready && it.tag == result.media.provider } ||
                playbackPreferences.effectiveQuality(level, NetworkTrafficPolicy.isMetered(app)) != level) {
                AppJournal.record(AppEvent.SOURCE_MISS, MixRank.source(song), level.ordinal)
                notifyUser("未找到可用音质，未更换播放来源")
                return@launch
            }
            val position = player.currentPosition.coerceAtLeast(0)
            val resume = player.playWhenReady
            val original = PlaybackService.activeInstance?.currentTransport(song.key, index)
                ?.takeIf { player.playerError == null && player.playbackState == Player.STATE_READY &&
                    it.mediaMetadata.extras?.getLong("transportId") == priorToken }
            val previous = playbackAttempt
            val base = if (original != null)
                audioFormat?.let { SourceQuality.measured(AudioDetails().withFormat(it))?.ordinal } ?: streamInfo?.let(DefaultUpgrade::rank)
                else null
            if (DefaultUpgrade.keepPlaying(base, result.rank, level)) {
                notifyUser("没有更接近所选音质的版本，继续播放当前音频")
                return@launch
            }
            rescue?.cancel(); clearRescue()
            val media = matchedMediaItem(song, result.media, level, result.code, result.track)
            pendingInput = PendingInput(attemptSerial, level, original, position, previous, manualBase=base)
            AppJournal.record(AppEvent.SOURCE_PREPARE, MixRank.source(song), AudioQuality.labels.keys.indexOf(result.code))
            player.replaceMediaItem(index,media)
            player.seekTo(index,position); player.prepare(); player.playWhenReady=resume
        }
    }
    private fun verifyCatalogUpgrade(song:Song, target:StreamQuality, base:Int?) {
        val player=controller ?: return
        val slot=player.currentMediaItemIndex
        val token=player.currentMediaItem?.mediaMetadata?.extras?.getLong("transportId") ?: return
        manualSourceJob=viewModelScope.launch {
            val estimate=try {
                withTimeoutOrNull(3200L) { FusionScript.officialCatalogRank(app,song,target) }
            } catch(e:CancellationException){ throw e } catch(_:Exception){ null }
            ensureActive()
            if (controller!==player || player.currentMediaItemIndex!=slot || current?.key!=song.key ||
                !cloudEnabled || song.provider !in settings.value.activePlatforms || player.playerError!=null ||
                player.playbackState!=Player.STATE_READY ||
                playbackPreferences.effectiveQuality(target,NetworkTrafficPolicy.isMetered(app))!=target) return@launch
            val original=PlaybackService.activeInstance?.currentTransport(song.key,slot)
                ?.takeIf { it.mediaMetadata.extras?.getLong("transportId")==token } ?: return@launch
            if (!ManualQuality.acceptOfficial(base,estimate,target)) {
                if(hasQualityInput(song)) offerManualSource(song,target,"${btm.m.auraplayer.ui.sourceLabel(song.provider)}未能确认所选音质。")
                else Toast.makeText(app,"无法确认升档，继续播放当前音频",Toast.LENGTH_LONG).show()
                return@launch
            }
            val position=player.currentPosition.coerceAtLeast(0L)
            val resume=player.playWhenReady
            val previous=playbackAttempt
            rescue?.cancel()
            clearRescue()
            val media=matchedMediaItem(song,song,target,sourceTrack=song)
            pendingInput=PendingInput(attemptSerial,target,original,position,previous,manualBase=base,officialCatalog=true)
            player.replaceMediaItem(slot,media)
            player.seekTo(slot,position)
            player.prepare()
            player.playWhenReady=resume
        }
    }
    fun selectQuality(value: btm.m.auraplayer.playback.StreamQuality) {
        upgradeChecked = true
        upgradeJob?.cancel()
        manualSourceJob?.cancel()
        manualTarget=null
        qualityPrompt=null
        val candidate=current?.takeIf { it.cloud && cloudEnabled } ?: return
        pendingInput = null
        AppJournal.record(AppEvent.QUALITY_REQUEST, MixRank.source(candidate), value.ordinal)
        if (playbackPreferences.effectiveQuality(value, NetworkTrafficPolicy.isMetered(app)) != value) {
            Toast.makeText(app, "当前流量设置限制了此音质，请连接 Wi-Fi 或调整流量设置", Toast.LENGTH_SHORT).show()
            return
        }
        val member = hasPlaybackMembership(candidate)
        // The catalog can deliver a sub-standard AAC even for a 320k request.
        // Leave the transport and preference intact until a replacement is checked.
        val measuredRank = audioFormat?.let { SourceQuality.measured(AudioDetails().withFormat(it))?.ordinal }
            ?: decodedQuality?.ordinal
        if (ManualQuality.needsVerification(candidate.provider) && controller?.currentMediaItem?.mediaId==candidate.key &&
            controller?.playbackState==Player.STATE_READY && controller?.playerError==null) {
            if (ManualQuality.alreadyPlaying(candidate.provider,value,measuredRank,streamInfo?.isTrial==true)) {
                if(value in CatalogClient.qualities) CatalogClient.setQuality(app,candidate.provider,value)
                return
            }
            if (ManualQuality.verifyFirst(candidate.provider,value,measuredRank)) {
                if (!hasQualityInput(candidate) || member || RoutePolicy.get(app)==RoutePolicy.PLATFORM)
                    verifyCatalogUpgrade(candidate,value,measuredRank)
                else offerManualSource(candidate,value,"${btm.m.auraplayer.ui.sourceLabel(candidate.provider)}无法保证返回所选音质，将先核验候选音频。")
                return
            }
        }
        val reason = when {
            candidate.provider == QS && value != StreamQuality.STANDARD -> "汽水当前提供单档音频，无法直接选择此档位。"
            // Even on a temporary transport, a new member selection retries the original provider.
            ManualQuality.preferOfficial(member,hasQualityInput(candidate)) -> null
            // Direct same-recording replacements have restartUri but no script
            // attempt. Keep the playing transport while resolving the chosen tier.
            controller?.currentMediaItem?.takeIf { it.mediaId==candidate.key }
                ?.mediaMetadata?.extras?.containsKey("restartUri") == true ->
                "当前正在使用其他来源的同版录音。"
            else -> ManualQuality.warning(candidate, value, member, false, conceptAccount.profile != null)
        }
        if (reason!=null) {
            offerManualSource(candidate,value,reason)
            return
        }
        val player = controller
        val activeSong = candidate
        if (activeSong.isCatalog) {
            if (value !in CatalogClient.qualities) {
                offerManualSource(candidate, value, "平台没有提供此音质选项。")
                return
            }
            val singleStream = activeSong.provider==QS
            CatalogClient.setQuality(app,activeSong.provider,value)
            if (singleStream && rescueOriginal?.key != activeSong.key) {
                android.widget.Toast.makeText(app,"已保存音质偏好，单档音频保持原流播放",android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            if (player != null) reloadCurrentQuality(player, candidate, value, manual = true)
            return
        }
        if (!candidate.netease && !candidate.isQq) return
        val activeDefault = if (candidate.isQq) qqQuality else neteaseQuality
        if (value == activeDefault && matchedQuality == null && rescuedKey != candidate.key &&
            streamInfo?.level == value.level && streamInfo?.isTrial != true && player?.playerError == null) return
        if (candidate.isQq) {
            qqQuality = value
            playbackPreferences.qqQuality = value
        } else {
            neteaseQuality = value
            playbackPreferences.neteaseQuality = value
        }
        if (player != null) reloadCurrentQuality(player, candidate, value, manual = true)
    }

    private fun reloadCurrentQuality(player: Player, song: Song, value: StreamQuality, manual: Boolean) {
        val index = player.currentMediaItemIndex
        val item = player.currentMediaItem ?: return
        if (index < 0 || song.key != item.mediaId) return
        val at = player.currentPosition.coerceAtLeast(0L)
        val resume = player.playWhenReady
        rescue?.cancel()
        manualSourceJob?.cancel()
        clearRescue()
        qualityPrompt = null
        playbackIssue = null
        reportedStream = null
        upgradeJob?.cancel()
        upgradeChecked = manual
        if (song.isQq) btm.m.auraplayer.playback.PlaybackStreams.qqRecords.remove(song.qqMid())
        else if (song.netease) btm.m.auraplayer.playback.PlaybackStreams.records.remove(song.id)
        streamInfo = null
        manualTarget = if (manual) song.key to value else null
        // Keep unrelated items (including temporary transports), queue order and playlist attribution intact.
        player.replaceMediaItem(index, mediaItem(song, sourceIdOf(item), true, value))
        player.seekTo(index, at)
        player.prepare()
        player.playWhenReady = resume
    }
    fun changeNeteaseQuality(value: btm.m.auraplayer.playback.StreamQuality) {
        if (neteaseQuality == value) return
        neteaseQuality = value
        playbackPreferences.neteaseQuality = value
        applyDefaultQualityToQueue(targetIsQq = false, value = value)
    }
    fun changeQqQuality(value: btm.m.auraplayer.playback.StreamQuality) {
        if (qqQuality == value) return
        qqQuality = value
        playbackPreferences.qqQuality = value
        applyDefaultQualityToQueue(targetIsQq = true, value = value)
    }
    private fun applyDefaultQualityToQueue(targetIsQq: Boolean, value: btm.m.auraplayer.playback.StreamQuality) {
        val player = controller ?: return
        val active = player.currentMediaItem?.let(::songFor) ?: return
        if (active.cloud && !active.isCatalog && active.isQq == targetIsQq && (active.isQq || active.netease)) {
            reloadCurrentQuality(player, active, value, manual = false)
        }
    }
    fun changeCellularQuality(value: btm.m.auraplayer.playback.StreamQuality?) {
        cellularQuality = value
        playbackPreferences.cellularQuality = value
    }
    fun changeWifiOnlyMotionCover(enabled: Boolean) {
        wifiOnlyMotionCover = enabled
        playbackPreferences.wifiOnlyMotionCover = enabled
    }
    fun changeAudioCacheMaxMb(mb: Int) {
        val clamped = mb.coerceIn(128, 32768)
        audioCacheMaxMb = clamped
        playbackPreferences.audioCacheMaxMb = clamped
        viewModelScope.launch(Dispatchers.IO) {
            btm.m.auraplayer.playback.PlaybackAudioCache.trimToLimit(app, clamped * 1024L * 1024L)
        }
    }
    fun togglePlayback() {
        AppJournal.activity("PLAYBACK_TOGGLE", "cast=${activeCast != null}")
        AppJournal.record(AppEvent.PLAYBACK_TOGGLE)
        activeCast?.let { it.toggle(); return }
        val player = controller ?: return
        when {
            player.playerError != null -> restartCurrent(player)
            player.playWhenReady -> player.pause()
            else -> player.play()
        }
    }
    fun pausePlayback() {
        AppJournal.activity("PLAYBACK_PAUSE")
        activeCast?.let { if (!it.state.value.paused) it.toggle(); return }
        controller?.let { if (it.playWhenReady || it.isPlaying) it.pause() }
    }
    fun next() {
        AppJournal.activity("PLAYBACK_NEXT")
        AppJournal.record(AppEvent.QUEUE_NEXT)
        controller?.seekToNextMediaItem()
    }
    fun previous() {
        AppJournal.activity("PLAYBACK_PREVIOUS")
        AppJournal.record(AppEvent.QUEUE_PREVIOUS)
        val player = controller ?: return
        val native = activeCast == null && app.effects.state.value.nativePreviousBehavior
        btm.m.auraplayer.audio.previousCommand(native, player.hasPreviousMediaItem(),
            { player.seekToPreviousMediaItem() },
            { if (native) player.seekToPrevious() else if (player.currentMediaItem != null) player.seekTo(0L) })
    }
    fun enqueueNext(song: Song) {
        val player = controller ?: run { error = tr("player_connecting", "播放服务正在连接，请稍后重试"); return }
        if (player.mediaItemCount == 0) { play(listOf(song)); return }
        knownSongs[song.key] = song
        player.addMediaItem((player.currentMediaItemIndex + 1).coerceIn(0, player.mediaItemCount), mediaItem(song))
    }
    fun enqueue(song: Song) {
        val player = controller ?: run { error = tr("player_connecting", "播放服务正在连接，请稍后重试"); return }
        knownSongs[song.key] = song
        player.addMediaItem(mediaItem(song))
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }
    fun enqueueAll(tracks: List<Song>): Boolean {
        if (tracks.isEmpty()) return false
        val player = controller ?: run { error = tr("player_connecting", "播放服务正在连接，请稍后重试"); return false }
        knownSongs.putAll(tracks.associateBy { it.key })
        player.addMediaItems(tracks.map(::mediaItem))
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        return true
    }
    fun refreshDownloadedSongs() {
        downloadsRefresh?.cancel()
        downloadsRefresh = viewModelScope.launch {
            // A completed batch can trigger many preference callbacks in one frame.
            delay(80)
            downloadedSongs = withContext(Dispatchers.IO) {
                btm.m.auraplayer.download.MusicDownloads.downloadedSongs(app)
            }
        }
    }
    internal fun selectCustomPlaybackSpeed() {
        if (!usesCustomPlaybackSpeed) changePlaybackSpeed(playbackPreferences.customSpeed, custom = true)
    }

    internal fun changePlaybackSpeed(value: Float, custom: Boolean) {
        if (value !in PLAYBACK_SPEED_RANGE || (value == playbackSpeed && custom == usesCustomPlaybackSpeed)) return
        playbackPreferences.setSpeed(value, custom)
        usesCustomPlaybackSpeed = custom
        if (value != playbackSpeed) controller?.setPlaybackSpeed(value)
        playbackSpeed = value
    }
    fun setSleepTimer(minutes: Int) {
        PlaybackService.activeInstance?.setSleepTimerEnd(null)
        sleepTimerEnd = null
        playbackPreferences.sleepMinutes = minutes
        playbackPreferences.sleepDeadline = if (minutes > 0) android.os.SystemClock.elapsedRealtime() + minutes * 60_000L else 0L
        sleepRemaining = if (minutes > 0) minutes * 60_000L else 0L
    }
    internal fun setSleepTimerEnd(target: SleepTimerEnd) {
        val service = PlaybackService.activeInstance ?: return
        service.setSleepTimerEnd(target)
        sleepTimerEnd = service.sleepTimerEnd
        sleepRemaining = (playbackPreferences.sleepDeadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }
    fun download(song: Song, quality: btm.m.auraplayer.playback.StreamQuality, complete: (Boolean) -> Unit) {
        AppJournal.activity("DOWNLOAD", "${MixRank.source(song)} | ${song.title.take(80)} - ${song.artist.take(80)} | ${quality.name}")
        platformDownloadIssue=""
        if (!song.netease || song.id <= 0 || "netease" !in settings.value.activePlatforms) {
            platformDownloadIssue="仅可在启用网易云时下载其本平台歌曲"
            complete(false); return
        }
        if (downloadBusy || song.key in fileJobs || !cloudEnabled) {
            platformDownloadIssue=if(!cloudEnabled) "云端功能已关闭" else "请等待当前任务结束"
            complete(false); return
        }
        downloadBusy = true
        viewModelScope.launch {
            try {
                val source = app.api.downloadSource(song.id, quality)
                if ("netease" !in settings.value.activePlatforms || !cloudEnabled) {
                    platformDownloadIssue="平台设置已变化，未开始下载"
                    complete(false); return@launch
                }
                withContext(Dispatchers.IO) { btm.m.auraplayer.download.MusicDownloads.enqueue(app, song, source) }
                complete(true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                platformDownloadIssue=when(e.message) {
                    "DOWNLOAD_QUALITY_UNAVAILABLE" -> "平台返回了其他音质，请改选档位"
                    "DOWNLOAD_TRIAL_ONLY" -> "平台只返回了试听片段，未保存"
                    "DOWNLOAD_UNAVAILABLE" -> "平台未返回下载许可，请核对登录、单曲购买或会员权益"
                    else -> "准备下载失败，请检查网络、存储和系统下载管理器"
                }
                android.util.Log.w("AudioSave","platform ${quality.level} ${e.javaClass.simpleName} $platformDownloadIssue")
                complete(false)
            }
            finally { downloadBusy = false }
        }
    }
    fun downloadSongs(
        tracks: List<Song>,
        quality: btm.m.auraplayer.playback.StreamQuality,
        complete: (succeeded: Int, failed: Int) -> Unit,
    ) {
        val targets = tracks.filter { cloudEnabled && "netease" in settings.value.activePlatforms && it.netease && it.id > 0 && it.key !in fileJobs }.distinctBy { it.key }
        if (targets.isEmpty() || downloadBusy) {
            complete(0, if (targets.isEmpty()) tracks.size else 0)
            return
        }
        downloadBusy = true
        viewModelScope.launch {
            var succeeded = 0
            var failed = 0
            try {
                for (song in targets) {
                    try {
                        if (!cloudEnabled || "netease" !in settings.value.activePlatforms) {
                            failed += targets.size - succeeded - failed
                            break
                        }
                        val source = app.api.downloadSource(song.id, quality)
                        if (!cloudEnabled || "netease" !in settings.value.activePlatforms) {
                            failed += targets.size - succeeded - failed
                            break
                        }
                        withContext(Dispatchers.IO) { btm.m.auraplayer.download.MusicDownloads.enqueue(app, song, source) }
                        succeeded++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed++
                    }
                }
                complete(succeeded, failed)
            } finally {
                downloadBusy = false
            }
        }
    }
    fun openSongAlbum(song: Song) = openSongCatalog(song, false)
    fun openSongArtist(song: Song) = openSongCatalog(song, true)
    fun openSongArtist(song: Song, artist: SongArtist) {
        if (song.netease && artist.artwork.isNotBlank()) artistArtworkCache[artist.id] = artist.artwork
        openSongArtist(song.copy(artist = artist.name, artistId = artist.id, artists = listOf(artist)))
    }
    fun rememberSongForCredits(song: Song) {
        if (song.cloud && song.id > 0L) cloudCreditsSongSeeds[song.id] = song
    }
    fun findCloudSongForCredits(songId: Long): Song? {
        if (songId <= 0L) return null
        return cloudCreditsSongSeeds[songId]
            ?: current?.takeIf { it.cloud && it.id == songId }
            ?: knownSongs["cloud:$songId"]
            ?: queue.firstOrNull { it.cloud && it.id == songId }
            ?: collection?.songs?.firstOrNull { it.cloud && it.id == songId }
            ?: cloudCollection?.songs?.firstOrNull { it.cloud && it.id == songId }
            ?: cloudRecentSongs.firstOrNull { it.cloud && it.id == songId }
            ?: cloudRankPreviewSongs.firstOrNull { it.cloud && it.id == songId }
    }
    fun rememberSongForComments(song: Song) {
        if (CommentsClient.supports(song)) {
            commentSongSeeds[song.key] = song
            if (commentSongSeeds.size > 32) commentSongSeeds.remove(commentSongSeeds.keys.first())
        }
    }
    fun findSongForComments(key: String): Song? = commentSongSeeds[key]
        ?: current?.takeIf { it.key == key }
        ?: knownSongs[key]
        ?: queue.firstOrNull { it.key == key }
        ?: collection?.songs?.firstOrNull { it.key == key }
        ?: cloudCollection?.songs?.firstOrNull { it.key == key }
        ?: cloudRecentSongs.firstOrNull { it.key == key }
        ?: cloudRankPreviewSongs.firstOrNull { it.key == key }
        ?: songs.firstOrNull { it.key == key }

    fun rememberSongForMv(song: Song) {
        if (btm.m.auraplayer.data.mvSupports(song)) {
            mvSongSeeds[song.key] = song
            if (mvSongSeeds.size > 32) mvSongSeeds.remove(mvSongSeeds.keys.first())
            mvAutoLandscapeSuppressed = false
        }
    }

    /**
     * Silent background check for the current song's MV. Never blocks playback, never records a
     * PLAY_MV event, and cancels the previous check when the song changes.
     */
    private fun publishMv(key: String, mapped: btm.m.auraplayer.data.MvAvailability) {
        if (mapped == btm.m.auraplayer.data.MvAvailability.UNKNOWN) {
            mvBadgeFailedAt[key] = System.currentTimeMillis()
            return
        }
        mvBadgeFailedAt.remove(key)
        mvProbeCache.put(key, mapped)
        mvBadgeStates.put(key, mutableStateOf(mapped == btm.m.auraplayer.data.MvAvailability.AVAILABLE))
        mvBadgeVersion++
        if (mvProbeKey == key) mvProbeState = mapped
    }

    private fun refreshMvAvailability(song: Song?) {
        mvProbeJob?.cancel()
        mvProbeJob = null
        mvProbeKey = song?.key
        val supported = song != null && btm.m.auraplayer.data.mvSupports(song)
        val cached = song?.let { mvProbeCache.peek(it.key) }
        val meteredBlocked = settings.value.mvWifiOnly &&
            btm.m.auraplayer.data.NetworkTrafficPolicy.isMetered(app)
        if (!supported || cached != null || meteredBlocked) {
            // A cached definitive answer (including an available MV) still wins over the Wi-Fi guard.
            mvProbeState = if (!supported || cached != null) btm.m.auraplayer.data.mvBadgeState(song, cached)
            else btm.m.auraplayer.data.MvAvailability.UNKNOWN
            return
        }
        mvProbeState = btm.m.auraplayer.data.MvAvailability.CHECKING
        val target = song ?: return
        mvProbeJob = viewModelScope.launch {
            var attempt = 0
            while (true) {
                val mapped = try {
                    withTimeoutOrNull(6500L) { btm.m.auraplayer.data.MvResolver.probe(app, target) }
                        ?: btm.m.auraplayer.data.MvAvailability.UNKNOWN
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    btm.m.auraplayer.data.MvAvailability.UNKNOWN
                }
                if (mapped != btm.m.auraplayer.data.MvAvailability.UNKNOWN) {
                    publishMv(target.key, mapped)
                    if (mvProbeKey == target.key) mvProbeState = mapped
                    break
                }
                // Transient failures stay retryable while the same song keeps playing.
                if (attempt >= 1 || mvProbeKey != target.key) break
                attempt++
                delay(4000L)
                if (mvProbeKey != target.key) break
            }
        }
    }

    /** Whether the MV entry should be offered. Qishui only exposes MV when its public page confirms one. */
    fun canOpenMv(song: Song): Boolean {
        if (!btm.m.auraplayer.data.mvSupports(song)) return false
        if (btm.m.auraplayer.data.mvProviderOf(song) != QS) return true
        return mvBadgeStates.get(song.key)?.value == true ||
            mvProbeCache.peek(song.key) == btm.m.auraplayer.data.MvAvailability.AVAILABLE ||
            (current?.key == song.key && mvAvailability == btm.m.auraplayer.data.MvAvailability.AVAILABLE)
    }

    /** Opens the dedicated MV page for [song] after pausing music playback, when allowed. */
    fun openMvForSong(song: Song, openPage: (String) -> Unit): Boolean {
        AppJournal.activity("MV_OPEN", "${MixRank.source(song)} | ${song.title.take(80)} - ${song.artist.take(80)}")
        if (!canOpenMv(song)) return false
        rememberSongForMv(song)
        pausePlayback()
        openPage(btm.m.auraplayer.ui.mvRoute(song))
        return true
    }

    /**
     * 列表行「MV」徽标状态：仅当静默探测确认该云曲目有 MV 时返回 true。
     * 结论按歌曲 key 存在独立的 Compose 状态里，就绪后只刷新读取它的那一行；未知时排队探测并返回 false。
     */
    fun mvBadge(song: Song?): Boolean {
        val target = song ?: return false
        if (btm.m.auraplayer.data.mvProviderOf(target) == null) return false
        mvBadgeStates.get(target.key)?.let { return it.value }
        mvProbeCache.peek(target.key)?.let { return it == btm.m.auraplayer.data.MvAvailability.AVAILABLE }
        // 读取版本号建立快照订阅：后台批量探测落地后，尚未出结论的行会重新求值并显示徽标。
        if (mvBadgeVersion < 0) return false
        if (!cloudEnabled || app.settings.value.cloudDisabled) return false
        val meteredBlocked = settings.value.mvWifiOnly && btm.m.auraplayer.data.NetworkTrafficPolicy.isMetered(app)
        if (meteredBlocked) return false
        if (mvBadgeFailedAt[target.key]?.let { System.currentTimeMillis() - it < 20_000L } == true) return false
        if (target.key in mvBadgeInFlight || target.key in mvBadgeQueued) return false
        if (mvBadgeSeeds.size >= 1024 && target.key !in mvBadgeSeeds) return false
        mvBadgeSeeds[target.key] = target
        mvBadgeQueued += target.key
        mvBadgeRequests.trySend(target.key)
        return false
    }

    /**
     * 后台 MV 徽标探测：轻量元数据探针（不取视频直链），6 路并发、单次 6s 超时；
     * 短暂网络失败 20s 后可重新排队，已确认无 MV 的结果进入缓存。
     */
    private fun startMvBadgeWorker() {
        if (mvBadgeWorker?.isActive == true) return
        mvBadgeWorker = viewModelScope.launch {
            while (true) {
                val first = mvBadgeRequests.receive()
                val pending = LinkedHashSet<String>()
                pending += first
                delay(45L)
                while (pending.size < 96) {
                    val more = mvBadgeRequests.tryReceive().getOrNull() ?: break
                    pending += more
                }
                val batch = pending.toList()
                pending.clear()
                if (!cloudEnabled || app.settings.value.cloudDisabled) {
                    batch.forEach { mvBadgeQueued.remove(it) }
                    continue
                }
                if (settings.value.mvWifiOnly && btm.m.auraplayer.data.NetworkTrafficPolicy.isMetered(app)) {
                    batch.forEach { mvBadgeQueued.remove(it) }
                    continue
                }
                val limit = kotlinx.coroutines.sync.Semaphore(6)
                coroutineScope {
                    for (key in batch) {
                        if (key in mvBadgeInFlight || mvBadgeStates.get(key) != null ||
                            mvProbeCache.peek(key) != null) {
                            mvBadgeQueued.remove(key)
                            continue
                        }
                        val target = mvBadgeSeeds[key] ?: findSongForMv(key)
                        if (target == null) {
                            mvBadgeQueued.remove(key)
                            continue
                        }
                        mvBadgeInFlight += key
                        launch {
                            try {
                                limit.acquire()
                                try {
                                    val mapped = try {
                                        withTimeoutOrNull(6000L) { btm.m.auraplayer.data.MvResolver.probe(app, target) }
                                            ?: btm.m.auraplayer.data.MvAvailability.UNKNOWN
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        btm.m.auraplayer.data.MvAvailability.UNKNOWN
                                    }
                                    if (mapped != btm.m.auraplayer.data.MvAvailability.UNKNOWN) {
                                        publishMv(key, mapped)
                                    } else {
                                        publishMv(key, btm.m.auraplayer.data.MvAvailability.UNKNOWN)
                                    }
                                } finally {
                                    limit.release()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // 瞬时失败不写缓存。
                            } finally {
                                mvBadgeInFlight.remove(key)
                                mvBadgeQueued.remove(key)
                            }
                        }
                    }
                }
            }
        }
    }
    fun findSongForMv(key: String): Song? = mvSongSeeds[key]
        ?: current?.takeIf { it.key == key }
        ?: knownSongs[key]
        ?: queue.firstOrNull { it.key == key }
        ?: collection?.songs?.firstOrNull { it.key == key }
        ?: cloudCollection?.songs?.firstOrNull { it.key == key }
        ?: cloudRecentSongs.firstOrNull { it.key == key }
        ?: cloudRankPreviewSongs.firstOrNull { it.key == key }
        ?: songs.firstOrNull { it.key == key }

    /**
     * Loads one comment page for [song]. [cached] pages are reused unless [forceRefresh] is set; paging
     * forward calls with the cursor returned by the previous page.
     */
    suspend fun loadSongComments(
        song: Song,
        sort: CommentSort,
        page: Int = 0,
        cursor: String = "",
        forceRefresh: Boolean = false,
    ): CommentPage {
        val scope = commentDraftKey(song)
        val cacheKey = btm.m.auraplayer.data.CommentWindow.Key(scope,sort,page,cursor)
        val cacheable = !commentLoggedIn(song) || commentUserId(song).isNotBlank()
        if (forceRefresh) commentsCache.clear()
        if (cacheable) commentsCache[cacheKey]?.let { return it }
        val epoch = commentsCache.epoch()
        var session = ""
        var device: Pair<String, String> = "" to ""
        if (song.provider == QS) {
            session = runCatching { withContext(Dispatchers.IO) { catalogVault(app, QS).read() } }.getOrDefault("")
            val prefs = CatalogClient.prefs(app)
            val dev = prefs.getString("qs.devid", "").orEmpty().let { if (it.length == 16) it else "7293846150283746" }
            val iid = prefs.getString("qs.iid", "").orEmpty().let { if (it.length == 16) it else "7293846150283747" }
            device = dev to iid
        }
        // 已登录时把各平台会话一起带上：列表接口据此返回 liked / IsSelf 等个性化字段，
        // 自己刚发布的评论才能在列表中被识别为本人（可删除、可点赞）。
        val neteaseCookie = if (song.netease && account != null) app.cookie else ""
        val qqCookie = if (song.isQq) app.qqCookie else ""
        val kugouUserId = if (song.provider == KG) commentUserId(song) else ""
        val pageData = withContext(Dispatchers.IO) {
            CommentsClient.load(
                song = song,
                sort = sort,
                page = page,
                cursor = cursor,
                qishuiSession = session,
                concept = if (song.provider == KG) app.concept else null,
                qishuiDevice = device,
                neteaseCookie = neteaseCookie,
                qqCookie = qqCookie,
                kugouUserId = kugouUserId,
            )
        }
        if (scope != commentDraftKey(song)) throw CancellationException("Comment account changed")
        if (cacheable) commentsCache.put(cacheKey,pageData,epoch)
        return pageData
    }

    /**
     * 加载某条评论的楼中楼回复（展开/翻页时按需调用；不走顶层页缓存，账号切换时同样作废）。
     */
    suspend fun loadSongCommentReplies(
        song: Song,
        rootId: String,
        rootSpecialId: String = "",
        cursor: String = "",
        page: Int = 0,
    ): CommentPage {
        val scope = commentDraftKey(song)
        var session = ""
        var device: Pair<String, String> = "" to ""
        if (song.provider == QS) {
            session = runCatching { withContext(Dispatchers.IO) { catalogVault(app, QS).read() } }.getOrDefault("")
            val prefs = CatalogClient.prefs(app)
            val dev = prefs.getString("qs.devid", "").orEmpty().let { if (it.length == 16) it else "7293846150283746" }
            val iid = prefs.getString("qs.iid", "").orEmpty().let { if (it.length == 16) it else "7293846150283747" }
            device = dev to iid
        }
        val neteaseCookie = if (song.netease && account != null) app.cookie else ""
        val kugouSession = if (song.provider == KG && conceptAccount.saved) {
            runCatching { withContext(Dispatchers.IO) { catalogVault(app, KG).read() } }.getOrDefault("")
        } else ""
        val kugouUserId = if (song.provider == KG) commentUserId(song) else ""
        val data = withContext(Dispatchers.IO) {
            CommentsClient.loadReplies(
                song = song,
                rootId = rootId,
                rootSpecialId = rootSpecialId,
                cursor = cursor,
                page = page,
                qishuiSession = session,
                concept = if (song.provider == KG) app.concept else null,
                conceptSession = kugouSession,
                qishuiDevice = device,
                neteaseCookie = neteaseCookie,
                myUserId = kugouUserId,
            )
        }
        if (scope != commentDraftKey(song)) throw CancellationException("Comment account changed")
        return data
    }
    fun clearCommentsCache() { commentsCache.clear() }

    // ---- 本机评论记录：草稿置顶与「我的评论」持久化（按歌曲 + 账号隔离，只存本机） ----
    private fun commentDraftKey(song: Song): String {
        val provider = CommentsClient.writeProvider(song).orEmpty()
        val user = if (commentLoggedIn(song)) commentUserId(song) else ""
        val tag = if (user.isBlank()) "guest" else CloudMetadataCache.digest("$provider:$user").take(12)
        return CloudMetadataCache.digest("${song.key}|$provider|$tag")
    }

    private fun readCommentDraftState(key: String): CommentsClient.CommentDraftStore.State {
        val prefs = CatalogClient.prefs(app)
        return CommentsClient.CommentDraftStore.decode(prefs.getString("comments.mine.$key", ""), System.currentTimeMillis())
    }

    private fun writeCommentDraftState(key: String, state: CommentsClient.CommentDraftStore.State) {
        CatalogClient.prefs(app).edit().putString("comments.mine.$key", CommentsClient.CommentDraftStore.encode(state)).apply()
    }

    internal fun loadCommentDraftState(song: Song): CommentsClient.CommentDraftStore.State =
        readCommentDraftState(commentDraftKey(song))

    fun rememberMyComment(song: Song, comment: Comment) {
        val key = commentDraftKey(song)
        val now = System.currentTimeMillis()
        writeCommentDraftState(key, CommentsClient.CommentDraftStore.putRecord(readCommentDraftState(key), comment, now))
    }

    fun rememberMyReply(song: Song, rootKey: String, reply: Comment) {
        val key = commentDraftKey(song)
        val now = System.currentTimeMillis()
        writeCommentDraftState(key, CommentsClient.CommentDraftStore.putReply(readCommentDraftState(key), rootKey, reply))
    }

    /** 删除成功后同时清理本机草稿，并把平台 id 记入已删除集合（屏蔽上游延迟返回的旧行）。 */
    fun forgetMyComment(song: Song, rootId: String, replyId: String, platformIds: List<String>) {
        val key = commentDraftKey(song)
        val now = System.currentTimeMillis()
        var state = CommentsClient.CommentDraftStore.remove(readCommentDraftState(key), rootId, replyId)
        state = CommentsClient.CommentDraftStore.markDeleted(state, platformIds + listOf(rootId, replyId), now)
        writeCommentDraftState(key, state)
    }

    private suspend fun sodaCommentSession(): Pair<String, Pair<String, String>> {
        val session = runCatching { withContext(Dispatchers.IO) { catalogVault(app, QS).read() } }.getOrDefault("")
        val prefs = CatalogClient.prefs(app)
        val dev = prefs.getString("qs.devid", "").orEmpty().let { if (it.length == 16) it else "7293846150283746" }
        val iid = prefs.getString("qs.iid", "").orEmpty().let { if (it.length == 16) it else "7293846150283747" }
        return session to (dev to iid)
    }

    /** 当前歌曲所属平台在评论区是否已登录。 */
    fun commentLoggedIn(song: Song): Boolean = when (CommentsClient.writeProvider(song)) {
        QS -> sodaAccount.saved
        "netease" -> account != null && app.cookie.isNotBlank()
        PROVIDER_QQ -> QqSession(app.qqCookie).hasCredentials || (qqAccount != null && app.qqCookie.isNotBlank())
        KG -> conceptAccount.saved
        else -> false
    }

    /** 当前歌曲所属平台的账号 id（未登录或资料未加载时为空）；QQ 以接口 IsSelf 标记本人评论。 */
    fun commentUserId(song: Song): String = when (CommentsClient.writeProvider(song)) {
        QS -> sodaAccount.profile?.id.orEmpty()
        "netease" -> account?.userId?.toString().orEmpty()
        PROVIDER_QQ -> qqAccount?.userId?.toString().orEmpty()
        KG -> conceptAccount.profile?.id.orEmpty()
        else -> ""
    }

    /** 当前歌曲所属平台发文账号的昵称与头像（用于发送成功后先把自己刚发的评论放进列表）。 */
    fun commentMyName(song: Song): String = when (CommentsClient.writeProvider(song)) {
        QS -> sodaAccount.profile?.name.orEmpty()
        "netease" -> account?.nickname.orEmpty()
        PROVIDER_QQ -> qqAccount?.nickname.orEmpty()
        KG -> conceptAccount.profile?.name.orEmpty()
        else -> ""
    }

    fun commentMyAvatar(song: Song): String = when (CommentsClient.writeProvider(song)) {
        QS -> sodaAccount.profile?.avatar.orEmpty()
        "netease" -> account?.avatar.orEmpty()
        PROVIDER_QQ -> qqAccount?.avatar.orEmpty()
        KG -> conceptAccount.profile?.avatar.orEmpty()
        else -> ""
    }

    /** 当前歌曲所属平台的登录页路由。 */
    fun commentLoginRoute(song: Song): String = when (CommentsClient.writeProvider(song)) {
        "netease" -> "login"
        PROVIDER_QQ -> "qq_login"
        KG -> "catalog_login:$KG"
        else -> "catalog_login:$QS"
    }

    private fun commentAuthFailure(provider: String, error: CloudApiException): CloudApiException {
        if (error.status != 301 && error.status != 403 && error.status != 10006) return error
        val code = when (provider) {
            "netease" -> "NETEASE_LOGIN_REQUIRED"
            PROVIDER_QQ -> "QQ_LOGIN_REQUIRED"
            else -> "LOGIN_REQUIRED"
        }
        return CloudApiException(301, code)
    }

    private suspend fun sendKugouComment(
        song: Song,
        text: String,
        rootId: String,
        replyId: String,
        replyUserName: String,
        replyContent: String,
        rootSpecialId: String,
    ): String {
        if (!conceptAccount.saved) throw CommentException("KUGOU_LOGIN_REQUIRED")
        val session = runCatching { withContext(Dispatchers.IO) { catalogVault(app, KG).read() } }.getOrDefault("")
        if (session.isBlank()) throw CommentException("KUGOU_LOGIN_REQUIRED")
        val mixId = song.id.toString()
        val params = linkedMapOf(
            "content" to text,
            "mixsongid" to mixId,
            "name" to song.title,
            "resource_type" to "song",
        )
        val topLevel = rootId.isBlank()
        if (!topLevel) {
            params["tid"] = rootId
            if (replyId.isNotBlank()) params["pid"] = replyId
            if (replyId.isNotBlank() && replyUserName.isNotBlank()) params["reply_user_name"] = replyUserName
            val quote = if (replyId.isNotBlank()) CommentsClient.kugouQuoteText(replyContent) else ""
            if (quote.isNotBlank()) params["reply_content"] = quote
            if (rootSpecialId.isNotBlank()) params["special_id"] = rootSpecialId
        }
        val path = if (topLevel) "/comment/music/send" else "/comment/floor/send"
        val json = app.concept.write(session, path, params) ?: throw CommentException("KUGOU_FAILED")
        if (!CommentsClient.kugouCommentOk(json)) {
            val error = CommentsClient.kugouCommentError(json)
            if (error == "KUGOU_VERIFY") throw CommentException("KUGOU_VERIFY")
            if (error.contains("登录") || error.contains("token", ignoreCase = true)) throw CommentException("KUGOU_LOGIN_REQUIRED")
            throw CommentException(error)
        }
        // 本地桥透传上游响应；部分版本会带回新评论 id，用于与首屏列表里的服务端行精确合并。
        val data = json.optJSONObject("data") ?: json
        return data.optString("id").ifBlank { data.optString("comment_id") }
    }

    /** 发送评论或楼中楼回复（按歌曲平台分发）；成功后清空评论缓存，调用方负责重新加载当前页。 */
    suspend fun sendSongComment(
        song: Song,
        text: String,
        replyToCommentId: String = "",
        replyToReplyId: String = "",
        replyToUserId: String = "",
        replyToUserName: String = "",
        replyToContent: String = "",
        rootSpecialId: String = "",
    ): String {
        val provider = CommentsClient.writeProvider(song) ?: throw CommentException("UNSUPPORTED")
        val clean = text.trim()
        if (clean.isEmpty()) throw CommentException("EMPTY_COMMENT")
        AppJournal.activity("COMMENT_SEND", "$provider | reply=${replyToCommentId.isNotBlank()} | len=${clean.length}")
        val created: String = when (provider) {
            QS -> {
                val (session, device) = sodaCommentSession()
                withContext(Dispatchers.IO) {
                    CommentsClient.sendQishuiComment(song, clean, session, device, replyToCommentId, replyToReplyId, replyToUserId)
                }
            }
            "netease" -> {
                if (account == null || app.cookie.isBlank()) throw CommentException("NETEASE_LOGIN_REQUIRED")
                try {
                    app.api.sendComment(song.id, clean, replyToReplyId.ifBlank { replyToCommentId })
                } catch (e: CloudApiException) {
                    throw commentAuthFailure(provider, e)
                }
            }
            PROVIDER_QQ -> {
                if (!QqSession(app.qqCookie).hasCredentials) throw CommentException("QQ_LOGIN_REQUIRED")
                val topId = withContext(Dispatchers.IO) { CommentsClient.resolveQqSongId(song) }
                try {
                    app.qq.addComment(topId, clean, replyToReplyId.ifBlank { replyToCommentId }.takeIf { it.isNotBlank() })
                } catch (e: CloudApiException) {
                    throw commentAuthFailure(provider, e)
                }
            }
            KG -> sendKugouComment(song, clean, replyToCommentId, replyToReplyId, replyToUserName, replyToContent, rootSpecialId)
            else -> throw CommentException("UNSUPPORTED")
        }
        clearCommentsCache()
        AppJournal.activity("COMMENT_SEND_DONE", "$provider | id=$created")
        return created
    }

    suspend fun actSongComment(song: Song, commentId: String, replyId: String, liked: Boolean): Boolean {
        val provider = CommentsClient.writeProvider(song) ?: throw CommentException("UNSUPPORTED")
        AppJournal.activity("COMMENT_LIKE", "$provider | liked=$liked")
        val ok = when (provider) {
            QS -> {
                val (session, device) = sodaCommentSession()
                withContext(Dispatchers.IO) {
                    CommentsClient.actQishuiComment(song, commentId, replyId, liked, session, device)
                }
            }
            "netease" -> {
                if (account == null || app.cookie.isBlank()) throw CommentException("NETEASE_LOGIN_REQUIRED")
                try {
                    app.api.likeComment(song.id, replyId.ifBlank { commentId }, liked)
                } catch (e: CloudApiException) {
                    throw commentAuthFailure(provider, e)
                }
            }
            else -> throw CommentException("UNSUPPORTED")
        }
        clearCommentsCache()
        AppJournal.activity("COMMENT_LIKE_DONE", "$provider | ok=$ok")
        return ok
    }

    suspend fun deleteSongComment(song: Song, commentId: String, replyId: String): Boolean {
        val provider = CommentsClient.writeProvider(song) ?: throw CommentException("UNSUPPORTED")
        AppJournal.activity("COMMENT_DELETE", "$provider | reply=${replyId.isNotBlank()}")
        val ok = when (provider) {
            QS -> {
                val (session, device) = sodaCommentSession()
                withContext(Dispatchers.IO) {
                    CommentsClient.deleteQishuiComment(song, commentId, replyId, session, device)
                }
            }
            "netease" -> {
                if (account == null || app.cookie.isBlank()) throw CommentException("NETEASE_LOGIN_REQUIRED")
                try {
                    app.api.deleteComment(song.id, replyId.ifBlank { commentId })
                } catch (e: CloudApiException) {
                    throw commentAuthFailure(provider, e)
                }
            }
            PROVIDER_QQ -> {
                if (!QqSession(app.qqCookie).hasCredentials) throw CommentException("QQ_LOGIN_REQUIRED")
                try {
                    app.qq.deleteComment(replyId.ifBlank { commentId })
                } catch (e: CloudApiException) {
                    throw commentAuthFailure(provider, e)
                }
            }
            KG -> {
                if (!conceptAccount.saved) throw CommentException("KUGOU_LOGIN_REQUIRED")
                val session = runCatching { withContext(Dispatchers.IO) { catalogVault(app, KG).read() } }.getOrDefault("")
                if (session.isBlank()) throw CommentException("KUGOU_LOGIN_REQUIRED")
                val params = linkedMapOf(
                    "cid" to replyId.ifBlank { commentId },
                    "mixsongid" to song.id.toString(),
                    "resource_type" to "song",
                )
                if (replyId.isNotBlank()) params["tid"] = commentId
                val json = app.concept.write(session, "/comment/music/del", params) ?: throw CommentException("KUGOU_FAILED")
                if (!CommentsClient.kugouCommentOk(json)) {
                    val error = CommentsClient.kugouCommentError(json)
                    if (error == "KUGOU_VERIFY") throw CommentException("KUGOU_VERIFY")
                    if (error.contains("登录") || error.contains("token", ignoreCase = true)) throw CommentException("KUGOU_LOGIN_REQUIRED")
                    throw CommentException(error)
                }
                true
            }
            else -> throw CommentException("UNSUPPORTED")
        }
        clearCommentsCache()
        AppJournal.activity("COMMENT_DELETE_DONE", "$provider | ok=$ok")
        return ok
    }

    /** 当前应用的汽水账号 id（未登录或资料未加载时为空）。 */
    fun sodaCommentUserId(): String = sodaAccount.profile?.id.orEmpty()
    suspend fun loadSongCredits(songId: Long, forceRefresh: Boolean = false): SongCreditsData {
        if (!forceRefresh) songCreditsCache[songId]?.let { return it }
        if (findCloudSongForCredits(songId)?.isQq == true) throw java.io.IOException("UNSUPPORTED")
        val data = app.api.songCredits(songId, findCloudSongForCredits(songId))
        songCreditsCache[songId] = data
        return data
    }
    suspend fun resolveSongArtists(song: Song): List<SongArtist> = coroutineScope {
        if (song.isQq || song.isCatalog) return@coroutineScope song.creditedArtists()
        val credits = if (song.cloud) songArtistCache[song.key] ?: song.artists.ifEmpty {
            try { app.api.songArtists(song.id) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { emptyList() }
        }.ifEmpty { song.creditedArtists() }.also { if (it.all { artist -> artist.id > 0 }) songArtistCache[song.key] = it }
        else song.creditedArtists()
        credits.map { artist -> async {
            if (!song.cloud) {
                val local = songs.firstOrNull { it.artist.equals(artist.name, ignoreCase = true) }
                artist.copy(id = local?.artistId ?: artist.id, artwork = local?.artwork.orEmpty())
            } else {
                val cached = artistArtworkCache[artist.id]
                val artwork = cached ?: artist.artwork.takeIf(String::isNotBlank) ?: if (artist.id > 0) try {
                    app.api.artistArtwork(artist.id)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { "" } else ""
                if (artwork.isNotBlank()) {
                    artistArtworkCache[artist.id] = artwork
                    if (prefetchedArtists.add(artist.id)) SingletonImageLoader.get(app).enqueue(
                        ImageRequest.Builder(app).data(artwork).size(512).build())
                }
                artist.copy(artwork = artwork)
            }
        } }.awaitAll()
    }
    private fun openSongCatalog(song: Song, artist: Boolean) {
        if (song.isCatalog) {
            if (!cloudEnabled || song.provider !in settings.value.activePlatforms || !song.canBrowseRelease(artist)) return
            val request = PlatformCatalog(song, artist)
            if (collection?.key == request.key) return
            val cover = if (artist) song.creditedArtists().firstOrNull()?.artwork.orEmpty().ifBlank { song.artwork } else song.artwork
            val content = CloudPlaylistContent(CloudPlaylist(0, request.title, 0, cover, provider = song.provider), PLATFORM_CATALOG)
            content.platformCatalog = request
            content.albumsHasMore = false
            content.catalog = CatalogInfo(artist = song.artist)
            if (artist && request.name.isNotBlank()) content.songs = listOf(song)
            pushCollection(MusicCollection(request.key, request.title, song.artist, emptyList(), cover), content)
            loadCloudSongs(content)
            return
        }
        val id = if (artist) song.artistId else song.albumId
        val credit = if (artist && song.isQq) song.artists.firstOrNull { it.id == id } else null
        val title = if (artist) credit?.name ?: song.artist else song.album
        val source = if (artist) "artist" else "album"
        song.workshopPluginId?.let { pluginId ->
            if (title.isBlank()) return
            val nextKey = "workshop:$pluginId:$source:$title"
            if (collection?.key == nextKey) return
            val tracks = (sequenceOf(song) + songs.asSequence() + knownSongs.values.asSequence())
                .filter { it.workshopPluginId == pluginId }
                .filter {
                    if (artist) it.creditedArtists().any { credit -> credit.name.equals(title, ignoreCase = true) }
                    else it.album.equals(title, ignoreCase = true)
                }.distinctBy { it.key }.toList()
            pushCollection(MusicCollection(nextKey, title, if (artist) "" else song.artist, tracks, song.artwork), null)
            return
        }
        val nextKey = "${if (song.cloud) "cloud:" else ""}$source:${if (song.isQq) "qq:" else ""}$id"
        if (collection?.key == nextKey || song.cloud && (!cloudEnabled || id <= 0)) return
        if (!song.cloud) {
            val tracks = songs.filter { if (artist) if (id > 0) it.artistId == id else it.creditedArtists().any { credit -> credit.name.equals(title, true) }
                else if (id > 0) it.albumId == id else it.album == title }
            pushCollection(MusicCollection(nextKey, title, song.artist, tracks, song.artwork), null)
        } else if (id > 0) {
            val artwork = when {
                !artist -> song.artwork
                song.isQq -> credit?.artwork.orEmpty()
                else -> artistArtworkCache[id].orEmpty()
            }
            val remoteId = if (artist) credit?.remoteId.orEmpty() else song.albumRemoteId
            val content = CloudPlaylistContent(CloudPlaylist(id, title, 0, artwork, provider = song.provider), source, remoteId)
            pushCollection(MusicCollection(nextKey, title, song.artist, emptyList(), artwork), content)
            loadCloudSongs(content)
        }
    }
    private fun pushCollection(value: MusicCollection, content: CloudPlaylistContent?) {
        val id = ++collectionSerial
        collectionDestinations[id] = CollectionDestination(id, value, content)
        collection = value; cloudCollection = content; activeCollectionId = id
    }
    fun openCollection(value: MusicCollection) { pushCollection(value, null) }
    internal fun openPlatformSongs(provider: String, title: String, tracks: List<Song>, cardArtwork: String = "") {
        if (!cloudEnabled || provider !in catalogSources || tracks.isEmpty()) return
        val songs = tracks.distinctBy { it.key }
        AppJournal.record(AppEvent.OPEN_LIBRARY, provider, songs.size)
        openCollection(MusicCollection("platform:$provider:batch", title, "", songs,
            cardArtwork.ifBlank { songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty() }))
    }

    internal fun feedContent(feed: PlatformPage.Feed, title: String, seed: List<Song>): CloudPlaylistContent {
        val cover = seed.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
        return CloudPlaylistContent(CloudPlaylist(0L, title, seed.size, cover, provider = feed.provider), "platform").also {
            it.platformPage = feed.copy(loginEpoch = catalogAccount(feed.provider).loginEpoch)
            it.songs = seed.toList()
            it.offset = if (seed.isEmpty()) 0 else 1
        }
    }

    // Keep a radio's cursor when moving between aggregate, platform and discovery pages.
    // The queue can retain an older edition independently after an account or day change.
    private val radios = mutableMapOf<String, Pair<java.time.LocalDate, CloudPlaylistContent>>()
    internal fun accountRadio(id: String): CloudPlaylistContent? {
        val account = catalogAccount(id)
        val owner = account.profile?.id?.takeIf { it.isNotBlank() } ?: return null
        val request = PlatformPage.Feed(id, owner, loginEpoch = account.loginEpoch, mode = if (id == KW) "guess" else "")
        if (!validFeed(request)) return null
        val day = AccountWire.today()
        val saved = radios[id]
        if (saved != null && saved.first == day && saved.second.platformPage == request) return saved.second
        return feedContent(request, when (id) { KG -> "私人 FM"; KW -> "猜你喜欢"; else -> "猜你想听" }, emptyList()).also {
            radios[id] = day to it
        }
    }

    private fun validFeed(feed: PlatformPage.Feed): Boolean {
        val account = catalogAccount(feed.provider)
        return cloudEnabled && feed.provider in settings.value.activePlatforms &&
            feed.accepts(account.profile) && feed.loginEpoch == account.loginEpoch
    }

    internal fun openFeed(content: CloudPlaylistContent, cardArtwork: String = "") {
        val feed = content.platformPage as? PlatformPage.Feed ?: return
        if (!validFeed(feed)) return
        val lane = feed.group?.let { "group:${it.module}:${it.index}" } ?: feed.station?.name ?: feed.mode.ifBlank { "radio" }
        pushCollection(MusicCollection("platform:${feed.provider}:$lane", content.playlist.name, "", emptyList(),
            cardArtwork.ifBlank { content.songs.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty() }), content)
    }

    internal var sodaModeTitle by mutableStateOf<String?>(null)
        private set

    // A one-shot request: wait for the media controller to report the selected track.
    // Collapsing, recomposition and automatic queue changes must not reopen the player.
    internal var pendingSodaPlayer by mutableStateOf<String?>(null)
        private set

    internal fun consumeSodaPlayerRequest(): Boolean {
        val key = pendingSodaPlayer ?: return false
        if (current?.key != key || sodaModeTitle == null) return false
        pendingSodaPlayer = null
        return true
    }

    // Transient MV route kept so activity recreation (rotation) restores the MV page.
    internal var pendingMvRoute by mutableStateOf<String?>(null)
        private set

    internal fun setPendingMvRoute(route: String?) {
        pendingMvRoute = route
    }

    // 从搜索等普通页面打开 MV 时的一次性导航请求（由 AuraRoot 消费并压入页面栈）。
    internal var pendingMvNavigate by mutableStateOf<String?>(null)
        private set

    internal fun requestMvNavigate(route: String) {
        AppJournal.activity("MV_NAVIGATE", route.take(160))
        pendingMvNavigate = route
        mvAutoLandscapeSuppressed = false
    }

    internal fun consumeMvNavigate(): String? {
        val value = pendingMvNavigate ?: return null
        pendingMvNavigate = null
        return value
    }

    // Orientation requested before the MV page forced landscape, restored when the page is closed.
    private var mvOrientationBeforeOverride: Int? = null

    internal fun rememberMvOrientation(orientation: Int) {
        if (mvOrientationBeforeOverride == null) mvOrientationBeforeOverride = orientation
    }

    internal fun consumeMvOrientation(): Int? {
        val value = mvOrientationBeforeOverride
        mvOrientationBeforeOverride = null
        return value
    }

    // Set after the user manually returns to portrait so auto-landscape does not force it again.
    internal var mvAutoLandscapeSuppressed: Boolean = false

    // Latest MV page state (resolved renditions, chosen quality, progress) kept only while the page
    // is alive so activity recreation for rotation resumes without re-fetching or restarting.
    private var mvSession: btm.m.auraplayer.data.MvSessionSnapshot? = null

    internal fun cachedMvSession(routeKey: String): btm.m.auraplayer.data.MvSessionSnapshot? =
        mvSession?.takeIf { it.routeKey == routeKey }

    internal fun saveMvSession(snapshot: btm.m.auraplayer.data.MvSessionSnapshot) {
        mvSession = snapshot
    }

    internal fun clearMvSession(routeKey: String) {
        if (mvSession?.routeKey == routeKey) mvSession = null
    }

    internal fun startSodaMode(title: String, songs: List<Song>, index: Int = 0): Boolean {
        val selected = songs.getOrNull(index) ?: return false
        if (controller == null || selected.provider != QS || !cloudEnabled || QS !in settings.value.activePlatforms) return false
        playInOrder(songs, index)
        sodaModeTitle = title
        pendingSodaPlayer = selected.key
        return true
    }

    // Follow the actual player queue (including edits), never a second UI list.
    internal fun swipeSodaTrack(step: Int) {
        if (sodaModeTitle == null || current?.provider != QS || step !in listOf(-1, 1)) return
        val player = controller ?: return
        val index = player.currentMediaItemIndex
        if (index < 0) return
        val target = index + step
        if (target in 0 until player.mediaItemCount) {
            queueTo(target)
        } else if (step > 0) {
            val feed = cloudQueue
            if (feed != null && feed.hasMore) {
                loadMoreCloudSongsFor(feed)
                Toast.makeText(app, "正在续载，稍后请上滑", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(app, "已到最后一首", Toast.LENGTH_SHORT).show()
        } else Toast.makeText(app, "已是第一首", Toast.LENGTH_SHORT).show()
    }

    internal fun playFeed(content: CloudPlaylistContent, index: Int = 0): Boolean {
        val feed = content.platformPage as? PlatformPage.Feed ?: return false
        if (!validFeed(feed) || index !in content.songs.indices) return false
        if (feed.provider == QS) {
            if (!startSodaMode(content.playlist.name, content.songs, index)) return false
        } else playInOrder(content.songs, index)
        if (controller == null) return false
        cloudQueue = content
        controller?.let { maybeAutoFillQueue(it) }
        return true
    }

    internal fun playDiscovery(id:String,row:CatalogShelf) {
        if(!cloudEnabled || id !in listOf(KW,BD)) return
        val content=CloudPlaylistContent(CloudPlaylist(0L,row.title,row.count ?: 0,row.cover,provider=id),"platform")
        content.platformPage=PlatformPage.Discover(id,row,true)
        qqHomePlayJob?.cancel()
        loadCloudSongs(content,onLoaded={ tracks -> playCollection(tracks,0,content) })
        qqHomePlayJob=content.job
    }

    internal fun openDiscovery(id:String,row:CatalogShelf,chart:Boolean) {
        if(!cloudEnabled || id !in listOf(KW,BD)) return
        openPlatformPage(PlatformPage.Discover(id,row,chart),row.title,row.cover,row.count ?: 0)
    }

    internal fun openPlatformShelf(row: ConceptCollection) {
        if (!cloudEnabled) return
        AppJournal.record(AppEvent.OPEN_SHELF, KG, row.shelf.ordinal)
        openPlatformPage(PlatformPage.Shelf(row), row.title, row.cover, 0)
    }

    internal fun openPlatformPlaylist(provider: String, owner: String, row: AccountList, cover: String) {
        val page = PlatformPage.Library(provider, owner, row.key)
        if (!cloudEnabled || page.resolve(catalogAccount(provider).profile) == null) return
        AppJournal.record(AppEvent.OPEN_PLAYLIST, provider)
        openPlatformPage(page, history.playlistName(playlistRef(provider, row.key), row.name), cover, row.count ?: 0)
    }

    /** 波点相似歌曲：以列表中一首歌为种子读取相似推荐；只读接口，不写入任何偏好或播放上报。 */
    internal fun openBodianSimilar(seed: Song) {
        if (!cloudEnabled || seed.provider != BD || !bodianPattern.matches(seed.id.toString())) return
        val account = catalogAccount(BD)
        val owner = account.profile?.id?.takeIf { it.isNotBlank() } ?: return
        val page = PlatformPage.Similar(BD, owner, seed.id.toString(), account.loginEpoch)
        if (!validSimilar(page)) return
        openPlatformPage(page, "相似推荐", seed.artwork, 0)
    }

    private fun validSimilar(page: PlatformPage.Similar): Boolean {
        val account = catalogAccount(BD)
        return cloudEnabled && BD in settings.value.activePlatforms &&
            page.accepts(account.profile) && page.loginEpoch == account.loginEpoch
    }

    private fun openPlatformPage(page: PlatformPage, title: String, cover: String, count: Int) {
        val playlist = CloudPlaylist(0L, title, count.coerceAtLeast(0), cover, provider = page.provider)
        val content = CloudPlaylistContent(playlist, "platform").also { it.platformPage = page }
        pushCollection(MusicCollection(if (page is PlatformPage.Library) "platform:${page.provider}:list:${page.listKey}" else "platform:${page.provider}:paged", title, "", emptyList(), cover), content)
        loadCloudSongs(content)
    }

    private suspend fun requestPlatformPage(request: PlatformPage, offset: Int, content: CloudPlaylistContent): CloudPage<Song> = when (request) {
        is PlatformPage.Feed -> {
            check(validFeed(request))
            val source = catalogAccount(request.provider)
            val seen = content.songs.mapTo(linkedSetOf()) { it.key }
            val next = if (request.provider == QS) {
                nextSodaBatch(offset, seen) { ids, count ->
                    check(validFeed(request))
                    val page = source.sodaNextFeed(request.mode, ids, count)
                    check(validFeed(request))
                    page
                }
            } else if (content.continuationAt < 0) source.nextFeed(request, offset, seen) else null
            if (next != null && (next.items.isNotEmpty() || request.group == null && request.station == null)) next
            else {
                // An AI group can be a finite selection. Continue with the same account's radio,
                // with an explicit boundary and an independent cursor, never as more group results.
                val radio = request.copy(group = null, station = null)
                val continuation = source.nextFeed(radio, content.continuationCursor, seen)
                check(validFeed(request))
                if (continuation.items.isNotEmpty()) {
                    if (content.continuationAt < 0) content.continuationAt = content.songs.size
                    content.continuationCursor = continuation.nextOffset
                }
                continuation.copy(nextOffset = offset + 1)
            }
        }
        is PlatformPage.Discover -> withContext(Dispatchers.IO) {
            when {
                request.provider==KW && request.row.editorial -> KuwoClient.editorialPage(request.row.id, offset)
                request.provider==KW && request.chart -> KuwoClient.chartTracks(request.row.id,offset)
                request.provider==KW -> KuwoClient.search(app,request.row.title,offset)
                request.chart -> BodianClient.chartTracks(app,request.row.id,offset)
                else -> BodianClient.playlistTracks(app,"",request.row.id,offset,false)
            }
        }
        is PlatformPage.Shelf -> with(request.row) {
            conceptSongs(checkNotNull(app.concept.discovery(shelf, offset, id)), offset)
        }
        is PlatformPage.Library -> {
            val account = catalogAccount(request.provider)
            val row = checkNotNull(request.resolve(account.profile))
            val page = account.tracks(row, offset)
            check(cloudEnabled && request.resolve(account.profile) != null)
            page
        }
        is PlatformPage.Similar -> {
            check(validSimilar(request))
            val page = catalogAccount(BD).similarSongs(request.seedId, offset)
            check(validSimilar(request))
            page
        }
    }

    fun closeCollection(id: Long) {
        val removed = collectionDestinations.remove(id)
        val cloud = removed?.cloud
        if (cloud != null && collectionDestinations.values.none { it.cloud === cloud }) {
            cloud.albumsJob?.cancel()
            cloud.albumTracksJob?.cancel()
            if (cloud !== cloudQueue && cloud.source != "playlist") cloud.job?.cancel()
        }
        val previous = collectionDestinations.maxByOrNull { it.key }?.value
        collection = previous?.collection; cloudCollection = previous?.cloud; activeCollectionId = previous?.id ?: 0L
    }
    var separateLocalArtists by mutableStateOf(app.getSharedPreferences("local.artists",0).getBoolean("separate",false))
        private set
    fun changeLocalArtists(value:Boolean) {
        separateLocalArtists=value
        app.getSharedPreferences("local.artists",0).edit().putBoolean("separate",value).apply()
    }
    fun openDirectory(value: MusicDirectory) { directory = value }
    fun closeDirectory() { directory = null }
    private fun contentKey(playlist: CloudPlaylist) = if (playlist.provider == PROVIDER_QQ) -playlist.id else playlist.id
    fun openCloudPlaylist(playlist: CloudPlaylist) {
        if (!cloudEnabled) return
        val contentKey = contentKey(playlist)
        cloudContents[contentKey]?.let { old ->
            if (!old.loading && (old.playlist.count != playlist.count ||
                    old.loadedAt > 0 && System.currentTimeMillis() - old.loadedAt > CloudMetadataCache.FRESH_MS)) {
                cloudContents.remove(contentKey)
            }
        }
        val content = cloudContents.getOrPut(contentKey) { CloudPlaylistContent(playlist) }
        content.trackScope = TrackScope.ALL
        // Keep only a few visited playlists in RAM. Their pages remain in the disk cache.
        while (cloudContents.size > 8) {
            val old = cloudContents.entries.firstOrNull { it.value !== content && it.value !== cloudQueue } ?: break
            old.value.job?.cancel(); cloudContents.remove(old.key)
        }
        pushCollection(MusicCollection(if (playlist.provider == PROVIDER_QQ) "cloud:qq:${playlist.id}" else "cloud:${playlist.id}", history.playlistName(playlistRef(playlist), playlist.name), "", content.songs, playlist.artwork), content)
        if (content.songs.isEmpty() && !content.failed) loadCloudSongs(content)
    }

    fun openCloudHomeItem(item: CloudHomeItem) {
        if (item.actionId <= 0L) return
        when (item.actionType.ifBlank { item.kind }) {
            "playlist" -> openCloudPlaylist(CloudPlaylist(item.actionId, item.title, 0, item.artwork))
            "album" -> openSongAlbum(Song(item.actionId, "", "", item.title, albumId = item.actionId, uri = "", artwork = item.artwork, cloud = true))
            "artist" -> openSongArtist(Song(item.actionId, "", item.title, "", artistId = item.actionId, uri = "", artwork = item.artwork, cloud = true))
            "song" -> viewModelScope.launch { runCatching { app.api.songDetail(item.actionId) }.getOrNull()?.let { play(listOf(it)) } }
        }
    }
    fun playCloudHomeItem(item: CloudHomeItem) {
        if (!cloudEnabled) return
        when (item.actionType.ifBlank { item.kind }) {
            "playlist" -> {
                val playlist = CloudPlaylist(item.actionId, item.title, 0, item.artwork)
                val key = contentKey(playlist)
                val cached = cloudContents[key]?.takeIf {
                    it.songs.isNotEmpty() && !(it.loadedAt > 0 && System.currentTimeMillis() - it.loadedAt > CloudMetadataCache.FRESH_MS)
                }
                if (cached != null) {
                    cached.trackScope = TrackScope.ALL
            playCollection(visiblePlaylist(cached), 0, cached)
                    return
                }
                val content = CloudPlaylistContent(playlist)
                cloudContents[key] = content
                val generation = cloudGeneration
                cloudHomePlayJob?.cancel()
                cloudHomePlayJob = viewModelScope.launch {
                    try {
                        val page = app.api.playlistSongs(playlist.id)
                        ensureActive()
                        if (generation != cloudGeneration) return@launch
                        content.songs = page.items
                        content.offset = page.nextOffset
                        content.loadedAt = System.currentTimeMillis()
                        content.hasMore = page.hasMore
                        content.recordPageTotal(page.total)
                        knownSongs.putAll(page.items.associateBy { it.key })
                        if (visiblePlaylist(content).isNotEmpty()) playCollection(visiblePlaylist(content), 0, content)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { if (generation == cloudGeneration) cloudFailure(e) }
                }
            }
            "album" -> {
                val generation = cloudGeneration
                cloudHomePlayJob?.cancel()
                cloudHomePlayJob = viewModelScope.launch {
                    try {
                        val catalog = app.api.albumPage(item.actionId)
                        ensureActive()
                        if (generation == cloudGeneration && catalog.page.items.isNotEmpty()) play(catalog.page.items, 0)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { if (generation == cloudGeneration) cloudFailure(e) }
                }
            }
            "song" -> {
                val generation = cloudGeneration
                cloudHomePlayJob?.cancel()
                cloudHomePlayJob = viewModelScope.launch {
                    runCatching { app.api.songDetail(item.actionId) }.getOrNull()?.let {
                        if (generation == cloudGeneration) play(listOf(it))
                    }
                }
            }
        }
    }
    fun openCloudChart(chart: NeteaseChartItem, title: String) {
        if (!cloudEnabled) return
        val resolvedTitle = title.ifBlank { chart.spec.defaultTitle }
        when (chart.spec.source) {
            NeteaseChartSource.PLAYLIST -> {
                openCloudPlaylist(CloudPlaylist(chart.spec.id, resolvedTitle, 0, chart.artwork))
            }
            NeteaseChartSource.STYLE_TAG -> {
                val playlist = CloudPlaylist(chart.spec.id, resolvedTitle, 0, chart.artwork)
                val cacheKey = -(1_000_000_000_000L + chart.spec.id)
                cloudContents[cacheKey]?.let { old ->
                    if (!old.loading && old.loadedAt > 0 && System.currentTimeMillis() - old.loadedAt > CloudMetadataCache.FRESH_MS) {
                        cloudContents.remove(cacheKey)
                    }
                }
                val content = cloudContents.getOrPut(cacheKey) { CloudPlaylistContent(playlist, source = "style_chart") }
                while (cloudContents.size > 8) {
                    val old = cloudContents.entries.firstOrNull { it.value !== content && it.value !== cloudQueue } ?: break
                    old.value.job?.cancel(); cloudContents.remove(old.key)
                }
                pushCollection(
                    MusicCollection("cloud:style:${chart.spec.id}", resolvedTitle, "", content.songs, chart.artwork),
                    content,
                )
                if (content.songs.isEmpty() && !content.failed) loadCloudSongs(content)
            }
        }
    }

    fun playCloudChart(chart: NeteaseChartItem, title: String) {
        if (!cloudEnabled) return
        val resolvedTitle = title.ifBlank { chart.spec.defaultTitle }
        when (chart.spec.source) {
            NeteaseChartSource.PLAYLIST -> {
                playCloudHomeItem(
                    CloudHomeItem(
                        id = chart.spec.id,
                        title = resolvedTitle,
                        artwork = chart.artwork,
                        kind = "playlist",
                        actionType = "playlist",
                        actionId = chart.spec.id,
                    ),
                )
            }
            NeteaseChartSource.STYLE_TAG -> {
                val playlist = CloudPlaylist(chart.spec.id, resolvedTitle, 0, chart.artwork)
                val cacheKey = -(1_000_000_000_000L + chart.spec.id)
                val cached = cloudContents[cacheKey]?.takeIf {
                    it.songs.isNotEmpty() && !(it.loadedAt > 0 && System.currentTimeMillis() - it.loadedAt > CloudMetadataCache.FRESH_MS)
                }
                if (cached != null) {
                    cached.trackScope = TrackScope.ALL
            playCollection(visiblePlaylist(cached), 0, cached)
                    return
                }
                val content = CloudPlaylistContent(playlist, source = "style_chart")
                cloudContents[cacheKey] = content
                val generation = cloudGeneration
                cloudHomePlayJob?.cancel()
                cloudHomePlayJob = viewModelScope.launch {
                    try {
                        val page = app.api.styleChartSongs(chart.spec.id)
                        ensureActive()
                        if (generation != cloudGeneration) return@launch
                        content.songs = page.items
                        content.offset = page.nextOffset
                        content.loadedAt = System.currentTimeMillis()
                        content.hasMore = page.hasMore
                        content.recordPageTotal(page.total)
                        knownSongs.putAll(page.items.associateBy { it.key })
                        if (visiblePlaylist(content).isNotEmpty()) playCollection(visiblePlaylist(content), 0, content)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { if (generation == cloudGeneration) cloudFailure(e) }
                }
            }
        }
    }

    fun loadMoreCloudSongs() { cloudCollection?.let { loadCloudSongs(it) } }
    fun loadMoreCloudSongsFor(content: CloudPlaylistContent) { loadCloudSongs(content) }
    private fun qqChartContent(chart: QqChart) = CloudPlaylistContent(chart.playlist, "qq_chart", chart.period)

    internal fun playQqChart(chart: QqChart) = playQqHomeCollection(qqChartContent(chart))

    internal fun playQqHomePlaylist(playlist: CloudPlaylist) = playQqHomeCollection(CloudPlaylistContent(playlist))

    private fun playQqHomeCollection(content: CloudPlaylistContent) {
        if (!cloudEnabled) return
        qqHomePlayJob?.cancel()
        loadCloudSongs(content, onLoaded = { tracks -> playCollection(tracks, 0, content) })
        qqHomePlayJob = content.job
    }

    internal fun openQqChart(chart: QqChart) {
        if (!cloudEnabled) return
        val playlist = chart.playlist
        val content = qqChartContent(chart)
        pushCollection(MusicCollection("cloud:qq:chart:${playlist.id}", playlist.name, "", emptyList(), playlist.artwork), content)
        loadCloudSongs(content)
    }
    fun refreshCloudSongs() {
        val destination = collectionDestinations[activeCollectionId] ?: return
        refreshCloudSongs(destination)
    }
    private fun refreshCloudSongs(destination: CollectionDestination, force: Boolean = false) {
        val old = destination.cloud ?: return
        if (old.platformPage is PlatformPage.Feed) {
            if (!old.loading) { old.hasMore = true; loadCloudSongs(old) }
            return
        }
        if ((!force && old.loading) || old.source == "qq_spotlight") return
        val content = CloudPlaylistContent(old.playlist, old.source, old.remoteId).also {
            it.platformPage = old.platformPage
            it.platformCatalog = old.platformCatalog
            if (old.platformCatalog != null) {
                it.albumsHasMore = false
                it.catalog = CatalogInfo(artist = old.platformCatalog?.seed?.artist.orEmpty())
            }
        }
        if (old.source == "playlist") cloudContents[contentKey(old.playlist)] = content
        else if (old.source == "style_chart") cloudContents[-(1_000_000_000_000L + old.playlist.id)] = content
        if (old !== cloudQueue) old.job?.cancel()
        destination.cloud = content
        if (destination.id == activeCollectionId) cloudCollection = content
        loadCloudSongs(content, refresh = true)
    }
    private suspend fun platformCatalogPage(content: CloudPlaylistContent): CloudCatalogPage {
        val request = checkNotNull(content.platformCatalog)
        val provider = request.provider
        check(provider in settings.value.activePlatforms && cloudEnabled)
        val account = catalogAccount(provider)
        val epoch = account.loginEpoch
        val snapshot = if (content.offset == 0) (queue + knownSongs.values).filter { it.provider == provider }
            else emptyList()
        val existing = content.songs
        val offset = content.offset
        val (resolved, result) = withContext(Dispatchers.IO) {
            request.page(offset, existing, snapshot,
                albumTracks = { id -> withContext(Dispatchers.Main.immediate) { account.sodaAlbumTracks(id) } },
                query = { text, cursor -> CatalogClient.query(app, provider, text, cursor) })
        }
        currentCoroutineContext().ensureActive()
        check(epoch == account.loginEpoch && provider in settings.value.activePlatforms && cloudEnabled)
        content.platformCatalog = resolved
        val rows = (existing + result.items).distinctBy { it.key }
        val albums = resolved.releases(rows)
        content.albums = albums
        val info = CatalogInfo(artist = resolved.seed.artist, albums = albums,
            artistSongCount = rows.size, artistAlbumCount = albums.size)
        return CloudCatalogPage(resolved.title, resolved.seed.artwork, result, info)
    }

    private fun loadCloudSongs(
        content: CloudPlaylistContent,
        refresh: Boolean = false,
        onLoaded: ((List<Song>) -> Unit)? = null,
    ) {
        if (!cloudEnabled || content.loading || !content.hasMore) return
        if (content.source == NETEASE_CLOUD_DRIVE_SOURCE && account?.userId != content.playlist.id) return
        val generation = cloudGeneration
        val isQq = content.playlist.provider == PROVIDER_QQ
        val qqSessionGeneration = qqGeneration
        val remoteId = content.remoteId.ifBlank { content.playlist.id.toString() }
        val rankType = if (listeningRankWeek) 1 else 0
        content.loading = true; content.failed = false
        var addedCount = 0
        content.job = viewModelScope.launch {
            try {
                val catalog = when (content.source) {
                    PLATFORM_CATALOG -> platformCatalogPage(content)
                    "album" -> if (isQq) app.qq.albumPage(remoteId, content.offset, refresh) else app.api.albumPage(content.playlist.id)
                    "artist" -> if (isQq) app.qq.artistPage(remoteId, content.offset, refresh) else app.api.artistPage(content.playlist.id, content.offset)
                    else -> null
                }
                val page = catalog?.page ?: when (content.source) {
                    "platform" -> requestPlatformPage(checkNotNull(content.platformPage), content.offset, content)
                    "rank" -> app.api.listeningRank(content.playlist.id, rankType).let { CloudPage(it, it.size, false, it.size) }
                    "recent" -> app.api.recentSongs(limit = 100).let { CloudPage(it, it.size, false, it.size) }
                    NETEASE_CLOUD_DRIVE_SOURCE -> app.api.cloudDriveSongs(content.offset)
                    "radio" -> app.api.radioPrograms(content.playlist.id, content.offset)
                    "style_chart" -> app.api.styleChartSongs(content.playlist.id, content.offset, refresh = refresh)
                    "qq_chart" -> app.qq.chartSongs(content.playlist.id, content.remoteId, content.offset, refresh)
                    else -> if (isQq) app.qq.playlistSongs(content.playlist.id, content.offset, refresh = refresh)
                        else app.api.playlistSongs(content.playlist.id, content.offset, refresh = refresh)
                }
                ensureActive()
                if (generation != cloudGeneration || isQq && qqSessionGeneration != qqGeneration) return@launch
                if (content.source == "rank" && rankType == 0) cloudRankPreviewSongs = page.items
                if (content.source == "recent") cloudRecentSongs = page.items
                if (catalog != null) collectionDestinations.values.filter { it.cloud === content }.forEach { destination ->
                    destination.collection = destination.collection.copy(
                        title = catalog.title.ifBlank { destination.collection.title }, artwork = catalog.artwork.ifBlank { destination.collection.artwork })
                    if (destination.id == activeCollectionId) collection = destination.collection
                }
                catalog?.info?.let { content.catalog = it }
                val existing = content.songs.mapTo(hashSetOf()) { it.key }
                val additions = page.items.distinctBy { it.key }.filterNot { it.key in existing }
                val platform = content.platformPage
                val newSongs = if (content.rankHomePages && platform is PlatformPage.Feed &&
                    settings.value.localTaste && settings.value.localReorder && additions.size > 1) {
                    val taste = tasteForBatch(true)
                    val marks = interests.marks
                    val ranked = withContext(Dispatchers.Default) { orderEdition(taste?.rank(additions) ?: additions, marks) }
                    if (generation != cloudGeneration || !validFeed(platform)) return@launch
                    ranked
                } else additions
                if (platform != null) {
                    AppJournal.record(AppEvent.PAGE_LOADED, platform.provider, newSongs.size)
                    if (content.offset == 0 && !platform.keepPlaylistCover(content.playlist.artwork)) {
                        val cover = newSongs.firstOrNull { it.artwork.isNotBlank() }?.artwork
                        if (cover != null) {
                            collectionDestinations.values.filter { it.cloud === content }.forEach { destination ->
                                destination.collection = destination.collection.copy(artwork = cover)
                                if (destination.id == activeCollectionId) collection = destination.collection
                            }
                        }
                    }
                }
                content.songs = content.songs + newSongs
                content.hasMore = if (platform != null) page.canAdvance(content.offset, newSongs.size) else page.hasMore
                content.offset = page.nextOffset
                content.loadedAt = System.currentTimeMillis()
                content.recordPageTotal(page.total)
                if (platform != null && platform !is PlatformPage.Library) content.total = if (content.hasMore) maxOf(content.total, content.songs.size) else content.songs.size
                playlistRef(content)?.let { ref ->
                    measuredPlaylists[ref] = content.playlistSize().copy(complete = !content.hasMore)
                    recordLikes(ref, content.songs, !content.hasMore)
                }
                knownSongs.putAll(newSongs.associateBy { it.key })
                if (content.source == "album" && !page.hasMore && content.songs.isNotEmpty()) {
                    albumTracksCache[content.playlist.provider to content.playlist.id] = content.songs
                    val update = mapOf(content.playlist.id to content.songs)
                    collectionDestinations.values.mapNotNull { it.cloud }
                        .filter { it.source == "artist" && it.playlist.provider == content.playlist.provider }
                        .distinct()
                        .forEach { applyAlbumTracksBatch(it, update) }
                } else if (content.source == "artist" && catalog?.info != null) {
                    hydrateArtistAlbumTracks(content)
                }
                if (originalHeartbeatQueue == null && cloudQueue === content && newSongs.isNotEmpty()) {
                    val srcId = content.playlist.id.takeIf { content.source in setOf("playlist", "album") } ?: 0L
                    val playerQueueKeys = controller?.let { p ->
                        (0 until p.mediaItemCount).mapTo(hashSetOf()) { p.getMediaItemAt(it).mediaId }
                    }.orEmpty()
                    val queued = newSongs.filterNot { it.key in queueLocalKeys || it.key in playerQueueKeys }
                    if (queued.isNotEmpty()) controller?.addMediaItems(queued.map { mediaItem(it, srcId) })
                }
                if (content === cloudQueue && newSongs.isNotEmpty()) {
                    queueFillFailures = 0
                    queueFillRetryAtMs = 0L
                }
                addedCount = newSongs.size
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == cloudGeneration && (!isQq || qqSessionGeneration == qqGeneration)) {
                    content.failed = true
                    if (content === cloudQueue) {
                        queueFillFailures++
                        queueFillRetryAtMs = android.os.SystemClock.elapsedRealtime() + 15_000L * queueFillFailures
                        AppJournal.activity("AUTO_FILL_FAILED", "queue | ${e.javaClass.simpleName}: ${e.message.orEmpty().take(100)}")
                    }
                    if (content.source == "platform" || content.source == PLATFORM_CATALOG) AppJournal.record(AppEvent.PAGE_FAILED, content.playlist.provider, content.offset)
                    else if (isQq) error = tr("qq_request_failed", "QQ音乐请求失败，请检查网络或服务地址") else cloudFailure(e)
                }
            } catch (e: LinkageError) {
                if (content.source != "platform") throw e
                content.failed = true
                AppJournal.record(AppEvent.PAGE_FAILED, content.playlist.provider, -1)
            } finally { content.loading = false }
            if (!content.failed && content.songs.isNotEmpty()) onLoaded?.invoke(content.songs)
            // An unavailable slice can be empty despite further IDs being available. Only
            // auto-continue an empty initial page; queue refill is re-evaluated from player
            // events/backoff above instead of recursing immediately without progress.
            if (!content.failed && content.hasMore && content.songs.isEmpty() && addedCount == 0) {
                loadCloudSongs(content, onLoaded = onLoaded)
            } else if (!content.failed && content.hasMore && content === cloudQueue &&
                addedCount == 0 && content.songs.isNotEmpty() && queueFillSameTrackCount < 3) {
                viewModelScope.launch {
                    delay(1_500L)
                    if (cloudEnabled && cloudQueue === content) controller?.let { maybeAutoFillQueue(it) }
                }
            }
        }
    }
    fun playCollection(
        tracks: List<Song>,
        index: Int = 0,
        content: CloudPlaylistContent? = cloudCollection,
        shuffle: Boolean = false,
    ) {
        val sourceId = content?.playlist?.id?.takeIf { content.source in setOf("playlist", "album") } ?: 0L
        if (content?.platformPage is PlatformPage.Feed) {
            if (!validFeed(content.platformPage as PlatformPage.Feed)) return
            if (!shuffle && tracks == content.songs) {
                playFeed(content, index)
                return
            }
            // A user-defined sort or shuffle is a snapshot. Do not append rows in another order.
            play(tracks, index, shuffle = shuffle)
            return
        }
        play(tracks, index, shuffle = shuffle, sourceId = sourceId)
        if (controller != null && tracks.isNotEmpty() && content != null && content.trackScope != TrackScope.DEVICE && !shuffle && tracks == visiblePlaylist(content)) {
            cloudQueue = content
            queueLocalKeys = if (content.trackScope == TrackScope.CLOUD) emptySet() else playlistRef(content)?.let {
                localRows(it).mapTo(hashSetOf()) { song -> song.key } + mutedLikes(it)
            }.orEmpty()
            val activeIndex = controller?.currentMediaItemIndex ?: index
            if (shuffle) loadCloudSongs(content)
            else controller?.let { maybeAutoFillQueue(it) }
        }
    }
    /** Cloud search uses its own provider preference, independent of the Cloud tab's display. */
    private suspend fun cloudSearch(query: String, category: SearchCategory, offset: Int, source: String): CloudPage<MusicSearchHit> {
        if (!cloudEnabled) return CloudPage(emptyList(), 0, false)
        if (category == SearchCategory.PLAYLIST) return searchLists(query, source, offset)
        if (category == SearchCategory.MV) {
            if (query.isBlank()) return CloudPage(emptyList(), offset, false)
            if (source in catalogSources) return CatalogClient.searchMv(this, source, query, offset)
            if (source != MIX) {
                if (offset > 0) return CloudPage(emptyList(), offset, false)
                return try {
                    if (source == PROVIDER_QQ) qqApiSnapshot().searchCategory(query, category, 0, false)
                    else app.api.searchCategory(query, category, 0, false)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { throw java.io.IOException("SEARCH_UNAVAILABLE") }
            }
            if (offset > 0) return CloudPage(emptyList(), offset, false)
            if (source in settings.value.disabledPlatforms) return CloudPage(emptyList(), offset, false)
            val providers = settings.value.activePlatforms
            val pages = kotlinx.coroutines.supervisorScope {
                providers.map { id -> async {
                    try { withTimeoutOrNull(9000) {
                        cloudSearch(query, SearchCategory.MV, 0, id).items
                    } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                } }.map { it.await() }
            }
            if (pages.all { it == null }) throw java.io.IOException("SEARCH_UNAVAILABLE")
            return btm.m.auraplayer.data.mergedMvHits(providers, pages.map { it.orEmpty() }, query)
        }
        if (source==MIX || source in catalogSources && category in listOf(SearchCategory.ARTIST,SearchCategory.ALBUM)) {
            if(offset>0) return CloudPage(emptyList(),offset,false)
            if (source in settings.value.disabledPlatforms) return CloudPage(emptyList(),offset,false)
            val providers=if(source==MIX) settings.value.activePlatforms else listOf(source)
            val pages=kotlinx.coroutines.supervisorScope {
                providers.map { id -> async {
                    try { withTimeoutOrNull(9000) {
                        val list=if(id in catalogSources) withContext(Dispatchers.IO) { CatalogClient.query(app,id,query.trim().take(512),0).items }
                            else cloudSearch(query,SearchCategory.SONG,0,id).items.mapNotNull { it.song }
                        list
                    } } catch (e:CancellationException) { throw e } catch (_:Exception) { null }
                } }.map { it.await() }
            }
            if (pages.all { it==null }) throw java.io.IOException("SEARCH_UNAVAILABLE")
            return mergedHits(providers,pages.map { it.orEmpty() },category,query)
        }
        if (source in catalogSources) return CatalogClient.search(this, source, query, offset)
        val searchLyrics = settings.value.search.searchLyrics
        return if (source == PROVIDER_QQ) qqApiSnapshot().searchCategory(query, category, offset, searchLyrics)
        else app.api.searchCategory(query, category, offset, searchLyrics)
    }
    private suspend fun localSearch(request: MusicSearchRequest): CloudPage<MusicSearchHit> {
        if (request.category == SearchCategory.PLAYLIST) return searchLists(request.query, "local", 0)
        val library = songs
        val config = settings.value.search
        return withContext(Dispatchers.IO) {
            localMusicSearch(library, request, config) { song, matches ->
                ensureActive()
                lyricRepository.matchLocalLyrics(song, matches)
            }
        }
    }

    fun search(query: String) {
        if (query != searchQuery) {
            searchQuery = query
            AppJournal.activity("SEARCH", query.take(160))
            submitSearch()
        }
    }
    fun onSearchOpened(provider: String? = null) {
        val cfg = settings.value.search
        val queryCleared = !cfg.rememberQuery && searchQuery.isNotEmpty()
        if (queryCleared) searchQuery = ""
        val previousSource = searchSource
        catalogSearchOverride = settings.value.catalogSearchOverride(provider)
        if (catalogSearchOverride != null) {
            searchCloud = true
            searchCategory = availableSearchCategory(SearchCategory.SONG, true)
            submitSearch()
            return
        }
        val changed = syncSearchStateToSettings(forceDefaults = !cfg.rememberFilters)
        if (queryCleared || ((changed || previousSource != searchSource) && searchQuery.isNotBlank())) submitSearch()
    }
    internal fun chooseSearchSource(source: String) {
        if (source != MIX && source !in settings.value.activePlatforms) return
        if (source != settings.value.cloudSearchSource) {
            updateSettings { it.copy(cloudSearchSource = source) }
        } else if (catalogSearchOverride != null) {
            val changed = searchSource != source
            catalogSearchOverride = null
            if (changed) {
                searchCategory = availableSearchCategory(searchCategory, searchCloud)
                submitSearch()
            }
        }
    }
    private fun syncSearchStateToSettings(forceDefaults: Boolean): Boolean {
        val cfg = settings.value.search
        val allowed = cfg.effectiveSources(settings.value.cloudDisabled)
        val wantedCloud = when {
            allowed.size == 1 -> SearchContentScope.CLOUD in allowed
            forceDefaults -> cfg.effectiveDefaultScope(settings.value.cloudDisabled) == SearchContentScope.CLOUD
            else -> searchCloud && cloudEnabled && SearchContentScope.CLOUD in allowed
        }
        val category = if (forceDefaults) cfg.defaultCategory else searchCategory
        val wantedCategory = availableSearchCategory(category, wantedCloud)
        val changed = wantedCloud != searchCloud || wantedCategory != searchCategory
        searchCloud = wantedCloud
        searchCategory = wantedCategory
        return changed
    }
    fun recordSearchHistory(query: String = searchQuery) {
        val trimmed = query.trim()
        val cfg = settings.value.search
        if (!cfg.historyEnabled || trimmed.isEmpty()) return
        val updated = (listOf(trimmed) + searchHistory.filterNot { it.equals(trimmed, ignoreCase = true) })
            .take(cfg.historyLimit)
        if (updated != searchHistory) {
            searchHistory = updated
            history.saveSearchHistory(updated)
        }
    }
    fun removeSearchHistoryItem(query: String) {
        val updated = searchHistory.filterNot { it == query }
        if (updated != searchHistory) {
            searchHistory = updated
            history.saveSearchHistory(updated)
        }
    }
    fun clearSearchHistory() {
        if (searchHistory.isNotEmpty()) {
            searchHistory = emptyList()
            history.saveSearchHistory(emptyList())
        }
    }
    fun changeSearchScope(cloud: Boolean) {
        val allowed = settings.value.search.effectiveSources(settings.value.cloudDisabled)
        val nextCloud = cloud && cloudEnabled && SearchContentScope.CLOUD in allowed
        searchCloud = if (SearchContentScope.LOCAL !in allowed && cloudEnabled) true else nextCloud
        searchCategory = availableSearchCategory(searchCategory, searchCloud)
        submitSearch()
    }
    private fun availableSearchCategory(category: SearchCategory, cloud: Boolean): SearchCategory =
        settings.value.searchCategoryFor(category, cloud, searchSource)
    fun changeSearchCategory(category: SearchCategory) {
        searchCategory = availableSearchCategory(category, searchCloud)
        submitSearch()
    }
    internal suspend fun refreshSearch() {
        if (searchQuery.isBlank() || searching) return
        submitSearch(keepResults = true)
        val request = queries.value
        combine(queries, snapshotFlow { searching }) { current, loading ->
            current != request || !loading
        }.first { it }
    }

    private fun submitSearch(keepResults: Boolean = false) {
        AppJournal.activity("SEARCH_SUBMIT", "${if (searchCloud) "cloud" else "local"} | ${searchSource} | ${searchCategory} | ${searchQuery.take(140)}")
        searchJob?.cancel()
        searchLoadingMore = false
        searchLoadMoreFailed = false
        if (!keepResults) {
            searchHits = emptyList()
            searchResults = emptyList()
            searchHasMore = false
        }
        searching = searchQuery.isNotBlank()
        queries.value = MusicSearchRequest(searchQuery, searchCloud, searchCategory, searchSource, ++searchRevision)
    }
    fun loadMoreSearch() {
        if (searching || searchLoadingMore || !searchHasMore || !searchCloud) return
        val request = queries.value
        AppJournal.activity("SEARCH_MORE", "start | ${request.source} | ${request.category} | offset=$cloudSearchOffset")
        searchLoadingMore = true
        searchLoadMoreFailed = false
        searchJob = viewModelScope.launch {
            searching = true
            try {
                val page = cloudSearch(request.query, request.category, cloudSearchOffset, request.source)
                if (request == queries.value) {
                    cloudSearchOffset = page.nextOffset; searchHasMore = page.hasMore
                    searchHits = (searchHits + page.items).distinctBy { it.key }
                    searchResults = searchHits.filter { it.kind == SearchCategory.SONG || it.kind == SearchCategory.LYRICS }.mapNotNull { it.song }
                    knownSongs.putAll(searchResults.associateBy { it.key })
                    AppJournal.activity("SEARCH_MORE", "done | hits=${searchHits.size} | hasMore=$searchHasMore")
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (queries.value == request) {
                    searchLoadMoreFailed = true
                    AppJournal.activity("SEARCH_MORE", "failed | ${request.source} | ${request.category}")
                    error = tr("cloud_search_failed", "云端搜索失败，请重试")
                }
            }
            finally {
                if (queries.value == request) {
                    searching = false
                    searchLoadingMore = false
                }
            }
        }
    }
    fun openSearchHit(hit: MusicSearchHit) {
        AppJournal.activity("SEARCH_HIT", "${hit.kind} | ${hit.title.take(100)}")
        recordSearchHistory(searchQuery)
        hit.playlist?.let { openListTarget(it); return }
        if(hit.group.isNotEmpty()) {
            openCollection(MusicCollection("results:${hit.key}",hit.title,hit.subtitle,hit.group,hit.artwork));return
        }
        when (hit.kind) {
            SearchCategory.MV -> {
                if (hit.mvId.isNotBlank()) { pausePlayback(); requestMvNavigate(btm.m.auraplayer.ui.mvHitRoute(hit)) }
            }
            SearchCategory.SONG, SearchCategory.LYRICS -> hit.song?.let { song -> play(searchResults, searchResults.indexOf(song)) }
            SearchCategory.ALBUM -> openSongAlbum(hit.song ?: Song(0, "", hit.subtitle, hit.title, hit.id, hit.artistId, uri = "", artwork = hit.artwork, cloud = hit.cloud))
            SearchCategory.ARTIST -> openSongArtist(hit.song ?: Song(0, "", hit.title, "", artistId = hit.id, uri = "", artwork = hit.artwork, cloud = hit.cloud))
            SearchCategory.VOICE -> viewModelScope.launch { try { app.api.voiceSong(hit.id)?.let { play(listOf(it)) } }
                catch (e: CancellationException) { throw e } catch (e: Exception) { cloudFailure(e) } }
            SearchCategory.BLOG -> {
                val content = CloudPlaylistContent(CloudPlaylist(hit.id, hit.title, 0, hit.artwork), "radio")
                pushCollection(MusicCollection("cloud:radio:${hit.id}", hit.title, hit.subtitle, emptyList(), hit.artwork), content)
                loadCloudSongs(content)
            }
            else -> Unit
        }
    }
    private fun loadKugouMuted(owner: String?) {
        val stored = runCatching {
            val all = btm.m.auraplayer.data.CatalogClient.prefs(app).getStringSet("kg.likedMuted", emptySet()).orEmpty()
            all.mapNotNull { entry ->
                val cut = entry.indexOf('\t')
                // 兼容旧版无归属前缀的 key（仅当前账号沿用一次）。
                if (cut < 0) entry else if (entry.substring(0, cut) == owner) entry.substring(cut + 1) else null
            }.toSet()
        }.getOrDefault(emptySet())
        kugouMutedOwner = owner
        kugouMutedLikes = stored
    }
    private fun storeKugouMuted(muted: Set<String>) {
        kugouMutedLikes = muted
        val owner = kugouMutedOwner
        runCatching {
            val prefs = btm.m.auraplayer.data.CatalogClient.prefs(app)
            val all = prefs.getStringSet("kg.likedMuted", emptySet()).orEmpty()
            val kept = all.filter { entry ->
                val cut = entry.indexOf('\t')
                if (cut < 0) owner == null
                else owner != null && entry.substring(0, cut) == owner
            }
            prefs.edit().putStringSet("kg.likedMuted", (kept + muted.map { if (owner == null) it else "$owner\t$it" }).toSet()).apply()
        }
    }
    internal fun kugouCloudLiked(key:String):Boolean = key in kugouLikedKeys && key !in kugouMutedLikes
    // Per signed-in library, independent of recommendation sampling and the taste switch.
    // Map equality ignores order. Keep the sequence separately so changing only
    // the first song still invalidates the artwork in Compose.
    private val observedLikes = mutableStateMapOf<PlaylistRef, Map<String, Song>>()
    private val shelfRows = mutableStateMapOf<PlaylistRef, List<Song>>()
    private val recentShelves = linkedSetOf<PlaylistRef>()

    internal fun recordLikes(ref: PlaylistRef, rows: List<Song>, complete: Boolean) {
        if (playlistRef(ref.platform, ref.remote) != ref) return
        val liked = isLikes(ref)
        val visible = if (complete || !liked) rows.distinctBy(Song::key)
            else unionTracks(rows, shelfRows[ref].orEmpty())
        shelfRows[ref] = visible
        recentShelves.remove(ref)
        if (!liked) {
            recentShelves.add(ref)
            while (recentShelves.size > 8) {
                val oldest = recentShelves.first()
                recentShelves.remove(oldest)
                shelfRows.remove(oldest)
            }
            return
        }
        val next = visible.associateBy(Song::key)
        if (next != observedLikes[ref]) {
            observedLikes[ref] = next
            refreshSystemHeart()
        }
    }

    private fun likeRefs(): List<PlaylistRef> = playlistTargets(true).map { it.ref }.filter(::isLikes)
    private fun remoteHeart(song: Song): Boolean {
        if (!cloudEnabled) return false
        val id = MixRank.source(song)
        if (id !in settings.value.activePlatforms) return false
        val ref = likeRefs().firstOrNull { it.platform == id }
        if (ref != null && song.key in observedLikes[ref].orEmpty()) return true
        return when {
            song.netease -> account != null && song.id in cloudLikedIds
            id == KG -> conceptAccount.profile != null && song.key in kugouLikedKeys
            id == PROVIDER_QQ -> qqHasSession() && song.key in qqLikedKeys
            else -> false
        }
    }

    fun isFavorite(song: Song): Boolean {
        if (history.isSaved(song.key)) return true
        val refs = likeRefs()
        if (refs.any { song.key in history.additions(it) }) return true
        val ref = refs.firstOrNull { it.platform == MixRank.source(song) }
        return isMergedFavorite(false, remoteHeart(song), ref != null && song.key in mutedLikes(ref))
    }

    fun toggleFavorite(song: Song) = setFavorite(song, null)

    /** User and system hearts edit the same device overlay. Never infer a server write from a UI state. */
    internal fun setFavorite(song: Song, requested: Boolean?) {
        val target = requested ?: !isFavorite(song)
        AppJournal.activity("FAVORITE", "${if (target) "add" else "remove"} | ${MixRank.source(song)} | ${song.title.take(80)} - ${song.artist.take(80)}")
        val key = song.key
        for (ref in likeRefs()) {
            val old = history.additions(ref)
            if (ref.platform != MixRank.source(song) && key !in old) continue
            val hidden = history.excluded(ref)
            val next = if (target) hidden - key else hidden + key
            if (key in old || hidden != next) history.editOverlay(ref, old - key, next)
            if (target) clearLegacyMute(ref, setOf(key))
        }
        history.setSaved(listOf(song), target)
        refreshSystemHeart()
        // 可选云端写：默认关闭；开启且已登录时，才额外同步网易云「我喜欢」。
        if (neteaseCloudWriteAllowed && song.netease && song.id > 0L) writeNeteaseCloudLike(song, target)
        // 目录平台（酷狗 / 汽水 / 波点）与 QQ 音乐的红心回传：各自开关开启且已登录时尽力写入，失败只提示并回滚云端覆盖态。
        val source = MixRank.source(song)
        if (source != "netease" && source != "local") writeCatalogCloudLike(song, source, target)
    }

    // ── 可选云端写：目录平台 / QQ 红心回传（默认关闭；仅开启且登录时写入平台云端）──

    private data class CatalogLikeSnapshot(val inKeys: Boolean, val muted: Set<String>, val mutedOwner: String?)

    private val catalogLikeDesired = mutableMapOf<String, Boolean>()
    private val catalogLikeRunning = mutableSetOf<String>()

    /** 目录平台账号已登录（会话已保存），用于用户显式触发的云端歌单操作。 */
    private fun catalogLoggedIn(provider: String): Boolean {
        if (!cloudEnabled) return false
        return when (provider) {
            KG -> conceptAccount.saved && conceptAccount.profile != null
            QS -> sodaAccount.saved
            BD -> catalogAccount(BD).saved
            KW -> catalogAccount(KW).saved
            else -> false
        }
    }

    private fun catalogCloudWriteAllowed(source: String): Boolean {
        if (!cloudEnabled) return false
        val s = settings.value
        return when (source) {
            KG -> s.kugouCloudWriteEnabled && conceptAccount.saved && conceptAccount.profile != null
            QS -> s.sodaCloudWriteEnabled && sodaAccount.saved
            BD -> s.bodianCloudWriteEnabled && catalogAccount(BD).saved
            KW -> s.kuwoCloudWriteEnabled && catalogAccount(KW).saved
            PROVIDER_QQ -> s.qqCloudWriteEnabled && qqHasSession()
            else -> false
        }
    }

    /**
     * 目录平台云端歌单操作（新建/改名/删除/加删歌）统一受该平台“云端回写”开关与登录态约束；
     * 开关关闭时入口隐藏且内部入口同样拒绝执行，避免开关关闭仍写入云端。
     */
    private fun catalogExplicitPlaylistAllowed(provider: String): Boolean =
        provider in setOf(KG, QS, BD, KW) && catalogCloudWriteAllowed(provider) &&
            catalogAccount(provider).profile?.id?.isNotBlank() == true && provider in settings.value.activePlatforms

    internal fun songCollectionTargets(song: Song): List<SongCollectionTarget> {
        if (song.provider !in setOf(QS, BD, KG) || !catalogCloudWriteAllowed(song.provider)) return emptyList()
        val account = catalogAccount(song.provider)
        return song.collectionTargets(account.profile?.id.orEmpty(), account.loginEpoch)
    }

    private val collectingSongs = mutableSetOf<SongCollectionTarget>()

    internal fun collectSongItem(song: Song, target: SongCollectionTarget, collect: Boolean) {
        if (target !in songCollectionTargets(song)) {
            noteCloudWriteFailure("账号或歌曲信息已变化，请重新打开歌曲菜单")
            return
        }
        if (!collectingSongs.add(target)) return
        viewModelScope.launch {
            try {
                val accepted = withContext(Dispatchers.IO) {
                    val session = catalogVault(app, target.provider).read()
                    if (session.isBlank() || catalogAccount(target.provider).loginEpoch != target.epoch) return@withContext false
                    val album = target.kind == CollectionKind.ALBUM
                    when (target.provider) {
                        QS -> if (album) SodaClient.collectAlbums(session, sodaDeviceId(), listOf(target.id), collect)
                            else SodaClient.collectArtists(session, sodaDeviceId(), listOf(target.id), collect)
                        BD -> session.substringBefore(':') == target.owner &&
                            BodianClient.setCollect(app, session, if (album) 6 else 7, target.id, collect)
                        KG -> !album && app.concept.followArtist(session, target.id.toLong(), collect).ok
                        else -> false
                    }
                }
                if (target in songCollectionTargets(song)) {
                    if (accepted) cloudWriteMessage = "平台已确认对「${target.label}」的操作"
                    else noteCloudWriteFailure("平台未确认操作，请检查账号和网络")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (target in songCollectionTargets(song)) noteCloudWriteFailure("云端操作失败，请检查账号和网络")
            } finally {
                collectingSongs.remove(target)
            }
        }
    }

    internal fun canEditSodaCollection(row: SodaCollection) =
        catalogExplicitPlaylistAllowed(QS) && row.canEditCollection(sodaAccount.profile)

    internal fun editSodaCollection(row: SodaCollection, owner: String, epoch: Int, collect: Boolean, done: (Boolean) -> Unit) {
        fun current() = sodaAccount.loginEpoch == epoch && sodaAccount.profile?.id == owner && canEditSodaCollection(row)
        if (!current()) { done(false); return }
        viewModelScope.launch {
            val accepted = try {
                withContext(Dispatchers.IO) {
                    val session = catalogVault(app, QS).read()
                    if (session.isBlank() || sodaAccount.loginEpoch != epoch) return@withContext false
                    if (row.type == "album") SodaClient.collectAlbums(session, sodaDeviceId(), listOf(row.id), collect)
                    else SodaClient.collectPlaylists(session, sodaDeviceId(), listOf(row.id), collect)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!current()) { done(false); return@launch }
            if (accepted) cloudWriteMessage = if (collect) "已在汽水音乐重新收藏" else "已在汽水音乐取消收藏"
            else noteCloudWriteFailure("汽水音乐未确认操作，请检查账号和网络")
            done(accepted)
        }
    }

    internal fun bodianCollectionTarget(page: PlatformPage?): BodianCollectionTarget? {
        if (page !is PlatformPage.Discover || page.provider != BD || !catalogCloudWriteAllowed(BD)) return null
        val account = catalogAccount(BD)
        return page.bodianCollectionTarget(account.profile, account.loginEpoch)
    }

    private val collectingPlaylists = mutableSetOf<BodianCollectionTarget>()

    internal fun collectBodianPlaylist(page: PlatformPage?, target: BodianCollectionTarget, collect: Boolean) {
        if (bodianCollectionTarget(page) != target) {
            noteCloudWriteFailure("账号或歌单已变化，请重新打开歌单")
            return
        }
        if (!collectingPlaylists.add(target)) return
        viewModelScope.launch {
            try {
                val accepted = withContext(Dispatchers.IO) {
                    val session = catalogVault(app, BD).read()
                    session.substringBefore(':') == target.owner &&
                        BodianClient.setCollect(app, session, 4, target.id, collect)
                }
                if (bodianCollectionTarget(page) == target) {
                    if (accepted) cloudWriteMessage = if (collect) "已在波点收藏歌单" else "已在波点取消收藏歌单"
                    else noteCloudWriteFailure("波点未确认歌单收藏操作，请刷新账号后重试")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (bodianCollectionTarget(page) == target) noteCloudWriteFailure("波点歌单收藏操作失败，请检查登录状态和网络")
            } finally {
                collectingPlaylists.remove(target)
            }
        }
    }

    /** 可新建云端歌单的平台（网易云 / QQ / 已登录的目录平台）。 */
    internal fun cloudPlaylistCreatePlatforms(): List<String> = buildList {
        if (neteaseCloudWriteAllowed) add("netease")
        if (qqCloudWriteAllowed && app.qqEndpoint.isBlank()) add(PROVIDER_QQ)
        for (p in listOf(KG, QS, BD, KW)) if (catalogExplicitPlaylistAllowed(p)) add(p)
    }

    internal fun createCloudPlaylistForPlatform(platform: String, name: String, tracks: List<Song> = emptyList(), complete: (Boolean) -> Unit = {}) {
        val compatible = tracks.playlistWriteGroups()[platform].orEmpty()
        if (tracks.isNotEmpty() && compatible.isEmpty()) {
            noteCloudWriteFailure("所选歌曲中没有可写入该平台的歌曲")
            complete(false)
            return
        }
        when (platform) {
            "netease" -> createNeteaseCloudPlaylist(name, compatible, complete)
            PROVIDER_QQ -> createQqCloudPlaylist(name, compatible, complete)
            else -> createCatalogCloudPlaylist(platform, name, compatible, complete)
        }
    }

    private fun catalogLikeSnapshot(source: String, key: String): CatalogLikeSnapshot? = when (source) {
        KG -> CatalogLikeSnapshot(key in kugouLikedKeys, kugouMutedLikes, kugouMutedOwner)
        PROVIDER_QQ -> CatalogLikeSnapshot(key in qqLikedKeys, qqMutedLikes, qqMutedOwner)
        else -> null
    }

    private fun applyCatalogLike(source: String, key: String, liked: Boolean) {
        when (source) {
            KG -> {
                kugouLikedKeys = if (liked) kugouLikedKeys + key else kugouLikedKeys - key
                val muted = if (liked) kugouMutedLikes - key else kugouMutedLikes + key
                if (muted != kugouMutedLikes) storeKugouMuted(muted)
            }
            PROVIDER_QQ -> {
                qqLikedKeys = if (liked) qqLikedKeys + key else qqLikedKeys - key
                val muted = if (liked) qqMutedLikes - key else qqMutedLikes + key
                if (muted != qqMutedLikes) storeQqMuted(muted)
            }
        }
        refreshSystemHeart()
    }

    private fun restoreCatalogLike(source: String, key: String, snapshot: CatalogLikeSnapshot?) {
        if (snapshot == null) return
        when (source) {
            KG -> {
                kugouLikedKeys = if (snapshot.inKeys) kugouLikedKeys + key else kugouLikedKeys - key
                if (kugouMutedLikes != snapshot.muted || kugouMutedOwner != snapshot.mutedOwner) {
                    kugouMutedOwner = snapshot.mutedOwner
                    storeKugouMuted(snapshot.muted)
                }
            }
            PROVIDER_QQ -> {
                qqLikedKeys = if (snapshot.inKeys) qqLikedKeys + key else qqLikedKeys - key
                if (qqMutedLikes != snapshot.muted || qqMutedOwner != snapshot.mutedOwner) {
                    qqMutedOwner = snapshot.mutedOwner
                    storeQqMuted(snapshot.muted)
                }
            }
        }
        refreshSystemHeart()
    }

    /** 红心回传（KG / QS / BD / QQ）：乐观更新云端覆盖态并合并连续点击，失败回滚并提示。 */
    private fun writeCatalogCloudLike(song: Song, source: String, desiredTarget: Boolean) {
        if (!catalogCloudWriteAllowed(source)) {
            AppJournal.activity("CLOUD_WRITE_SKIP", "catalog_like | $source | disabled-or-not-logged-in")
            return
        }
        AppJournal.activity("CLOUD_WRITE", "catalog_like | $source | ${if (desiredTarget) "add" else "remove"} | ${song.title.take(60)}")
        val key = song.key
        catalogLikeDesired[key] = desiredTarget
        if (!catalogLikeRunning.add(key)) return
        viewModelScope.launch {
            try {
                while (true) {
                    val want = catalogLikeDesired[key] ?: break
                    if (!catalogCloudWriteAllowed(source)) break
                    val snapshot = catalogLikeSnapshot(source, key)
                    applyCatalogLike(source, key, want)
                    val ok = try {
                        withContext(Dispatchers.IO) { syncCatalogLike(song, source, want) }
                        true
                    } catch (e: CancellationException) {
                        restoreCatalogLike(source, key, snapshot)
                        throw e
                    } catch (e: Exception) {
                        restoreCatalogLike(source, key, snapshot)
                        if (catalogLikeDesired[key] == want) {
                            AppJournal.activity("CLOUD_WRITE_FAILED", "catalog_like | $source | ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
                            noteCloudWriteFailure(catalogWriteFailure(source, e))
                        }
                        false
                    }
                    if (ok && catalogLikeDesired[key] == want) {
                        AppJournal.activity("CLOUD_WRITE_DONE", "catalog_like | $source | ${if (want) "add" else "remove"} | ${song.title.take(60)}")
                    }
                    if (catalogLikeDesired[key] == want) break
                }
            } finally {
                catalogLikeRunning.remove(key)
                catalogLikeDesired.remove(key)
            }
        }
    }

    private suspend fun syncCatalogLike(song: Song, source: String, liked: Boolean) {
        when (source) {
            KG -> {
                val cookie = catalogVault(app, KG).read()
                if (cookie.isBlank() || !app.concept.hasSession(cookie)) throw CloudApiException(301, "LOGIN_REQUIRED")
                val (mixId, hash) = kugouIdentity(song)
                var albumId = song.albumRemoteId.toLongOrNull() ?: 0L
                var mix = mixId
                if (mix <= 0L && hash.isNotBlank()) {
                    val meta = app.concept.resolveMixMeta(hash, albumId)
                    if (meta.first > 0L) mix = meta.first
                    if (albumId <= 0L && meta.second > 0L) albumId = meta.second
                }
                if (mix <= 0L && hash.isBlank()) throw java.io.IOException("INVALID_TRACK")
                val result = app.concept.setFavorite(cookie, liked, hash, mix, albumId,
                    song.title, song.artist, song.duration)
                if (!result.ok) {
                    if (result.expired) throw CloudApiException(301, "KG_AUTH_EXPIRED")
                    throw java.io.IOException(result.message.ifBlank { "KUGOU_WRITE_FAILED" })
                }
            }
            QS -> {
                val cookie = catalogVault(app, QS).read()
                if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                val id = catalogRawId(song, "aura://catalog/qishui/")
                if (!Regex("[0-9]{10,22}").matches(id) || id.all { it == '0' }) throw java.io.IOException("INVALID_TRACK")
                SodaClient.setFavorite(cookie, sodaDeviceId(), id, liked)
            }
            BD -> {
                val cookie = catalogVault(app, BD).read()
                if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                val id = catalogRawId(song, "aura://catalog/bodian/")
                if (!bodianPattern.matches(id) || id.all { it == '0' }) throw java.io.IOException("INVALID_TRACK")
                if (!BodianClient.setFavorite(app, cookie, id, liked)) throw java.io.IOException("BODIAN_LIST_UNRESOLVED")
            }
            KW -> {
                val cookie = catalogVault(app, KW).read()
                if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                val id = catalogRawId(song, "aura://catalog/kuwo/")
                if (!kuwoPattern.matches(id) || id.all { it == '0' }) throw java.io.IOException("INVALID_TRACK")
                if (!KuwoClient.setFavorite(app, cookie, id, liked)) throw java.io.IOException("KUWO_LIKE_FAILED")
            }
            PROVIDER_QQ -> {
                val api = qqApiSnapshot()
                if (api.usingCustomEndpoint) throw CloudApiException(501, "QQ_CUSTOM_ENDPOINT_UNSUPPORTED")
                if (app.qqCookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                val mid = song.qqMid().ifBlank { song.key.removePrefix("cloud:qq:") }.trim()
                if (mid.isEmpty()) throw java.io.IOException("INVALID_TRACK")
                val songId = api.qqNumericSongId(mid)
                if (songId <= 0L) throw java.io.IOException("QQ_SONG_ID_UNRESOLVED")
                if (!api.qqSetLiked(songId, liked)) throw java.io.IOException("QQ_LIKE_FAILED")
            }
        }
    }

    private fun sodaDeviceId(): String {
        val prefs = CatalogClient.prefs(app)
        val saved = prefs.getString("qs.devid", "").orEmpty()
        if (saved.length == 16) return saved
        val random = (1 + kotlin.random.Random.nextInt(9)).toString() +
            (1..15).joinToString("") { kotlin.random.Random.nextInt(10).toString() }
        prefs.edit().putString("qs.devid", random).apply()
        return random
    }

    private fun catalogWriteFailure(source: String, e: Exception): String {
        val message = e.message.orEmpty()
        val auth = e is CloudApiException && e.status == 301 ||
            message == "SODA_AUTH_EXPIRED" || message == "SODA_LOGIN_REQUIRED" ||
            message == "BODIAN_11012" || message == "BODIAN_-101" || message == "KUWO_AUTH"
        return when (source) {
            KG -> if (auth) "酷狗收藏同步失败：登录已失效，请重新登录" else "酷狗收藏同步失败，请检查网络或稍后重试"
            QS -> if (auth) "汽水音乐收藏同步失败：登录已失效，请重新登录" else "汽水音乐收藏同步失败，请检查网络或稍后重试"
            BD -> if (auth) "波点收藏同步失败：登录已失效，请重新登录" else "波点收藏同步失败，请检查网络或稍后重试"
            KW -> if (auth) "酷我收藏同步失败：登录已失效，请重新登录" else "酷我收藏同步失败，请检查网络或稍后重试"
            PROVIDER_QQ -> when {
                auth -> "QQ 音乐收藏同步失败：登录已失效，请重新登录"
                e is CloudApiException && e.status == 80105 -> "QQ 音乐未允许此次收藏写入，请稍后在官方客户端确认"
                e is CloudApiException && e.status == 501 -> "当前使用自建 QQ 音乐服务，不支持收藏同步"
                else -> "QQ 音乐收藏同步失败，请检查网络或稍后重试"
            }
            else -> "收藏同步失败，请检查网络或稍后重试"
        }
    }



    /** 网易云「我喜欢」云端写入（仅在开关开启时调用）；乐观更新并合并连续点击，失败回滚。 */
    private fun writeNeteaseCloudLike(song: Song, desiredTarget: Boolean) {
        AppJournal.activity("CLOUD_WRITE", "netease_like | ${if (desiredTarget) "add" else "remove"} | id=${song.id}")
        val user = account ?: return
        val generation = cloudGeneration
        val wasLiked = song.id in cloudLikedIds
        likeDesired[song.id] = desiredTarget
        if (desiredTarget != wasLiked) {
            cloudLikedIds = if (desiredTarget) cloudLikedIds + song.id else cloudLikedIds - song.id
            refreshSystemHeart()
        }
        if (!liking.add(song.id)) return
        viewModelScope.launch {
            var confirmed = wasLiked
            try {
                likesJob?.join()
                while (true) {
                    if (generation != cloudGeneration || account?.userId != user.userId) break
                    if (!cloudLikesReady || cloudLikedConfirmed == null) {
                        val ids = app.api.likedSongIds(user.userId)
                        cloudLikedConfirmed = ids
                        cloudLikesReady = true
                        var projected = ids
                        likeDesired.forEach { (id, pendingWant) ->
                            projected = if (pendingWant) projected + id else projected - id
                        }
                        cloudLikedIds = projected
                        refreshSystemHeart()
                    }
                    if (generation != cloudGeneration || account?.userId != user.userId) break
                    val want = likeDesired[song.id] ?: break
                    // Decide against the server-confirmed set, never the optimistic UI overlay.
                    val serverLiked = song.id in (cloudLikedConfirmed ?: emptySet())
                    confirmed = serverLiked
                    if (want == serverLiked) {
                        confirmed = want
                        cloudLikedIds = if (want) cloudLikedIds + song.id else cloudLikedIds - song.id
                        refreshSystemHeart()
                        AppJournal.activity("CLOUD_WRITE_SKIP", "netease_like | already=$serverLiked | id=${song.id}")
                        break
                    }
                    val likedPlaylistId = cloudPlaylists.firstOrNull { it.specialType == 5 && it.creatorId == user.userId }?.id ?: 0L
                    app.api.likeSong(song.id, want, user.userId, likedPlaylistId)
                    if (generation != cloudGeneration || account?.userId != user.userId) break
                    AppJournal.activity("CLOUD_WRITE_DONE", "netease_like | ${if (want) "add" else "remove"} | id=${song.id}")
                    confirmed = want
                    cloudLikedConfirmed = if (want) (cloudLikedConfirmed ?: emptySet()) + song.id
                        else (cloudLikedConfirmed ?: emptySet()) - song.id
                    cloudLikedIds = if (want) cloudLikedIds + song.id else cloudLikedIds - song.id
                    refreshSystemHeart()
                    val liked = cloudPlaylists.firstOrNull { it.specialType == 5 && it.creatorId == user.userId }
                    if (liked != null) {
                        cloudPlaylists = cloudPlaylists.map {
                            if (it.id == liked.id) it.copy(count = (it.count + if (want) 1 else -1).coerceAtLeast(0)) else it
                        }
                        cloudContents.remove(contentKey(liked))
                        collectionDestinations.values.mapNotNull { it.cloud }
                            .filter { it.source == "playlist" && it.playlist.id == liked.id }
                            .distinct()
                            .forEach { content ->
                                content.songs = if (want) (listOf(song) + content.songs).distinctBy(Song::key)
                                else content.songs.filterNot { it.id == song.id }
                                content.total = (content.total + if (want) 1 else -1).coerceAtLeast(0)
                            }
                        withContext(Dispatchers.IO) { app.api.invalidatePlaylist(liked.id) }
                    }
                    if (likeDesired[song.id] == want) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == cloudGeneration && account?.userId == user.userId) {
                    cloudLikedIds = if (confirmed) cloudLikedIds + song.id else cloudLikedIds - song.id
                    refreshSystemHeart()
                    AppJournal.activity("CLOUD_WRITE_FAILED", "netease_like | ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
                }
                if (generation == cloudGeneration) cloudFailure(e)
            } finally {
                liking.remove(song.id)
                likeDesired.remove(song.id)
                refreshSystemHeart()
            }
        }
    }

    private fun clearLegacyMute(ref: PlaylistRef, keys: Set<String>) {
        when (ref.platform) {
            KG -> if (kugouMutedLikes.any { it in keys }) storeKugouMuted(kugouMutedLikes - keys)
            PROVIDER_QQ -> if (qqMutedLikes.any { it in keys }) storeQqMuted(qqMutedLikes - keys)
        }
    }

    fun isArtistFollowed(artistId: Long): Boolean? = followedArtistStates[artistId]
    suspend fun refreshArtistFollowed(artistId: Long): Boolean? {
        val user = account ?: return null
        if (!cloudEnabled || artistId <= 0L) return null
        val generation = cloudGeneration
        return try {
            val followed = app.api.artistFollowed(artistId)
            if (generation == cloudGeneration && account?.userId == user.userId) {
                followedArtistStates = followedArtistStates + (artistId to followed)
                followed
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    fun toggleArtistFollow(artistId: Long, targetFollow: Boolean, onResult: (Boolean) -> Unit = {}) {
        val user = account ?: run { onResult(false); return }
        if (!cloudEnabled || artistId <= 0L) { onResult(false); return }
        if (!followingArtists.add(artistId)) return
        val generation = cloudGeneration
        viewModelScope.launch {
            try {
                app.api.followArtist(artistId, targetFollow)
                if (generation != cloudGeneration || account?.userId != user.userId) {
                    onResult(false)
                    return@launch
                }
                followedArtistStates = followedArtistStates + (artistId to targetFollow)
                onResult(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == cloudGeneration) cloudFailure(e)
                onResult(false)
            } finally {
                followingArtists.remove(artistId)
            }
        }
    }
    fun addSongToCloudPlaylist(playlist: CloudPlaylist, song: Song, complete: (Boolean) -> Unit = {}) {
        addSongsToCloudPlaylist(playlist, listOf(song), complete)
    }

    fun addSongsToCloudPlaylist(playlist: CloudPlaylist, tracks: List<Song>, complete: (Boolean) -> Unit = {}) {
        if (playlist.provider == PROVIDER_QQ) {
            addSongsToQqPlaylist(playlist, tracks, complete)
            return
        }
        val user = account ?: run { complete(false); return }
        val neteaseSongs = tracks.filter { it.netease && it.id > 0L }.distinctBy { it.key }
        val songIds = neteaseSongs.map { it.id }.distinct()
        if (songIds.isEmpty() || playlist.creatorId != user.userId || playlist.specialType == 5) {
            complete(false)
            return
        }
        val generation = cloudGeneration
        viewModelScope.launch {
            try {
                app.api.addSongsToPlaylist(playlist.id, songIds)
                if (generation != cloudGeneration) { complete(false); return@launch }
                cloudContents.remove(contentKey(playlist))
                collectionDestinations.values.mapNotNull { it.cloud }
                    .filter { it.source == "playlist" && it.playlist.id == playlist.id }
                    .distinct()
                    .forEach { content ->
                        val existingKeys = content.songs.mapTo(hashSetOf()) { it.key }
                        val appended = neteaseSongs.filterNot { it.key in existingKeys }
                        if (appended.isNotEmpty()) {
                            content.songs = appended + content.songs
                            content.total += appended.size
                        }
                    }
                cloudPlaylists = cloudPlaylists.map { entry ->
                    if (entry.id == playlist.id) entry.copy(count = entry.count + songIds.size) else entry
                }
                complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                complete(false)
            }
        }
    }

    /** 新建 QQ 音乐云端自建歌单（官方连接），成功后刷新歌单列表；仅在用户开启 QQ 云端写时可调用。 */
    fun createQqCloudPlaylist(name: String, tracks: List<Song> = emptyList(), complete: (Boolean) -> Unit = {}) {
        AppJournal.activity("CLOUD_WRITE", "create_playlist | qq | name=${name.trim().take(60)} | tracks=${tracks.size}")
        val trimmed = name.trim()
        if (trimmed.isEmpty() || !qqCloudWriteAllowed || app.qqEndpoint.isNotBlank()) { complete(false); return }
        val api = qqApiSnapshot()
        val generation = qqGeneration
        viewModelScope.launch {
            try {
                val created = api.createPlaylist(trimmed)
                ensureActive()
                if (generation != qqGeneration) { complete(false); return@launch }
                qqPlaylists = listOf(created) + qqPlaylists.filterNot { it.id == created.id }
                if (tracks.isNotEmpty() && !qqCloudWriteAllowed) {
                    noteCloudWriteFailure("歌单已创建，回写已关闭，已停止加歌")
                    complete(true)
                } else if (tracks.isNotEmpty()) addSongsToQqPlaylist(created, tracks) { ok ->
                    if (!ok) noteCloudWriteFailure("歌单已创建，歌曲未能全部写入，请在原歌单中重试")
                    complete(true)
                }
                else complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == qqGeneration) qqFailure(e)
                complete(false)
            }
        }
    }

    /** QQ 音乐自建歌单可写（「我喜欢」除外）：按 mid 解析真实 songId/songType，再按 dirId 批量加歌。 */
    private fun addSongsToQqPlaylist(playlist: CloudPlaylist, tracks: List<Song>, complete: (Boolean) -> Unit) {
        val dirId = resolveQqDirId(playlist)
        val qqSongs = tracks.filter { it.isQq && it.qqMid().isNotBlank() }.distinctBy { it.key }
        if (dirId <= 0L || dirId in 201L..206L || qqSongs.isEmpty() || !qqHasSession()) {
            complete(false)
            return
        }
        val api = qqApiSnapshot()
        val ownerKey = qqOwnerKey()
        val generation = qqGeneration
        viewModelScope.launch {
            try {
                var added = 0
                val mids = qqSongs.map { it.qqMid() }.distinct()
                val refs = runCatching { api.qqTrackRefs(mids) }.getOrDefault(emptyMap())
                val pending = LinkedHashMap<String, OfficialQqClient.QqTrackRef>()
                for (song in qqSongs) {
                    val ref = refs[song.qqMid()] ?: continue
                    pending[song.key] = ref
                }
                if (pending.size != qqSongs.size) { complete(false); return@launch }
                if (pending.isNotEmpty()) {
                    added = withContext(Dispatchers.IO) {
                        api.qqAddSongsToPlaylist(dirId, pending.values.toList())
                    }
                }
                ensureActive()
                if (generation != qqGeneration) { complete(false); return@launch }
                if (added <= 0 && pending.isEmpty()) { complete(false); return@launch }
                cloudContents.remove(contentKey(playlist))
                collectionDestinations.values.mapNotNull { it.cloud }
                    .filter { it.source == "playlist" && it.playlist.provider == PROVIDER_QQ && it.playlist.id == playlist.id }
                    .distinct()
                    .forEach { content ->
                        val existingKeys = content.songs.mapTo(hashSetOf()) { it.key }
                        val appended = qqSongs.filter { it.key in pending.keys && it.key !in existingKeys }
                        if (appended.isNotEmpty()) {
                            content.songs = appended + content.songs
                            content.total += appended.size
                        }
                    }
                if (added > 0) {
                    qqPlaylists = qqPlaylists.map { entry ->
                        if (entry.id == playlist.id) entry.copy(count = entry.count + added) else entry
                    }
                }
                complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == qqGeneration) qqFailure(e)
                complete(false)
            }
        }
    }

    fun removeSongsFromCloudPlaylist(playlist: CloudPlaylist, tracks: List<Song>, complete: (Boolean) -> Unit = {}) {
        if (playlist.provider == PROVIDER_QQ) {
            removeSongsFromQqPlaylist(playlist, tracks, complete)
            return
        }
        val user = account ?: run { complete(false); return }
        val ownerId = playlist.creatorId.takeIf { it > 0L }
            ?: cloudPlaylists.firstOrNull { it.id == playlist.id }?.creatorId
            ?: 0L
        val songIds = tracks.filter { it.netease && it.id > 0L }.map { it.id }.distinct()
        if (songIds.isEmpty() || ownerId != user.userId || playlist.provider == PROVIDER_QQ) {
            complete(false)
            return
        }
        val idSet = songIds.toHashSet()
        val generation = cloudGeneration
        viewModelScope.launch {
            try {
                app.api.removeSongsFromPlaylist(playlist.id, songIds)
                if (generation != cloudGeneration) { complete(false); return@launch }
                cloudContents.remove(contentKey(playlist))
                collectionDestinations.values.mapNotNull { it.cloud }
                    .filter { it.source == "playlist" && it.playlist.id == playlist.id }
                    .distinct()
                    .forEach { content ->
                        val before = content.songs.size
                        content.songs = content.songs.filterNot { it.id in idSet }
                        val removedCount = (before - content.songs.size).coerceAtLeast(songIds.size)
                        content.total = (content.total - removedCount).coerceAtLeast(content.songs.size)
                    }
                cloudPlaylists = cloudPlaylists.map { entry ->
                    if (entry.id == playlist.id) entry.copy(count = (entry.count - songIds.size).coerceAtLeast(0)) else entry
                }
                if (playlist.specialType == 5) {
                    cloudLikedIds = cloudLikedIds - idSet; refreshSystemHeart()
                }
                complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                complete(false)
            }
        }
    }

    private fun removeSongsFromQqPlaylist(playlist: CloudPlaylist, tracks: List<Song>, complete: (Boolean) -> Unit) {
        val dirId = resolveQqDirId(playlist)
        val qqSongs = tracks.filter { it.isQq && it.qqMid().isNotBlank() }.distinctBy { it.key }
        if (dirId <= 0L || dirId in 201L..206L || qqSongs.isEmpty() || !qqHasSession()) {
            complete(false)
            return
        }
        val api = qqApiSnapshot()
        val generation = qqGeneration
        viewModelScope.launch {
            try {
                val mids = qqSongs.map { it.qqMid() }.distinct()
                val refs = runCatching { api.qqTrackRefs(mids) }.getOrDefault(emptyMap())
                val pending = LinkedHashMap<String, OfficialQqClient.QqTrackRef>()
                for (song in qqSongs) {
                    val ref = refs[song.qqMid()] ?: continue
                    pending[song.key] = ref
                }
                if (pending.isEmpty()) { complete(false); return@launch }
                val changed = withContext(Dispatchers.IO) {
                    api.qqRemoveSongsFromPlaylist(dirId, pending.values.toList())
                }
                ensureActive()
                if (generation != qqGeneration) { complete(false); return@launch }
                if (!changed) { complete(false); return@launch }
                cloudContents.remove(contentKey(playlist))
                collectionDestinations.values.mapNotNull { it.cloud }
                    .filter { it.source == "playlist" && it.playlist.provider == PROVIDER_QQ && it.playlist.id == playlist.id }
                    .distinct()
                    .forEach { content ->
                        val removedKeys = content.songs.filter { it.key in pending.keys }
                        if (removedKeys.isNotEmpty()) {
                            content.songs = content.songs.filterNot { it.key in pending.keys }
                            content.total = (content.total - removedKeys.size).coerceAtLeast(content.songs.size)
                        }
                    }
                qqPlaylists = qqPlaylists.map { entry ->
                    if (entry.id == playlist.id) entry.copy(count = (entry.count - pending.size).coerceAtLeast(0)) else entry
                }
                complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == qqGeneration) qqFailure(e)
                complete(false)
            }
        }
    }

    private fun qqFailure(e: Exception) {
        val message = when {
            e is CloudApiException && e.status == 301 -> tr("session_expired", "登录已过期，请重新登录")
            e is CloudApiException && e.status == 429 -> "QQ音乐操作过于频繁，请稍后再试"
            e is CloudApiException && e.status == 80105 -> "QQ音乐「我喜欢」不支持从本应用写入"
            e is CloudApiException && e.status == 2000 -> "QQ音乐要求签名请求，暂不支持该写入"
            e is CloudApiException -> tr("qq_request_failed", "QQ音乐请求失败，请检查网络或服务地址") + " (${e.status})"
            else -> "QQ音乐请求失败，请检查网络后重试"
        }
        qqMessage = message
        error = message
    }

    fun isOwnedNeteasePlaylist(content: CloudPlaylistContent?): Boolean {
        if (content == null || content.source != "playlist") return false
        if (content.playlist.provider == PROVIDER_QQ) {
            if (!qqHasSession()) return false
            if (playlistRef(content)?.let { history.additions(it).isNotEmpty() } == true) return false
            val owner = qqOwnerKey()
            return owner.isNotBlank() && content.playlist.specialType != 5 &&
                resolveQqDirId(content.playlist).let { it > 0L && it !in 201L..206L }
        }
        val user = account ?: return false
        if (playlistRef(content)?.let { history.additions(it).isNotEmpty() } == true) return false
        val ownerId = content.playlist.creatorId.takeIf { it > 0L }
            ?: cloudPlaylists.firstOrNull { it.id == content.playlist.id }?.creatorId
            ?: 0L
        return ownerId == user.userId && ownerId > 0L
    }

    fun reorderCloudPlaylist(content: CloudPlaylistContent, orderedSongs: List<Song>) {
        val user = account ?: return
        if (content.source != "playlist" || content.playlist.provider == PROVIDER_QQ) return
        val ownerId = content.playlist.creatorId.takeIf { it > 0L }
            ?: cloudPlaylists.firstOrNull { it.id == content.playlist.id }?.creatorId
            ?: 0L
        if (ownerId != user.userId) return
        val uniqueOrdered = orderedSongs.distinctBy { it.key }
        val previousSongs = content.songs
        content.songs = uniqueOrdered
        cloudContents[contentKey(content.playlist)]?.let { cached ->
            if (cached !== content) cached.songs = uniqueOrdered
        }
        val generation = cloudGeneration
        viewModelScope.launch {
            try {
                val orderedIds = uniqueOrdered.map { it.id }.filter { it > 0L }
                val allIds = if (!content.hasMore) {
                    orderedIds
                } else {
                    val fullIds = app.api.playlistTrackIds(content.playlist.id)
                    if (fullIds.isEmpty()) orderedIds
                    else {
                        val orderedSet = orderedIds.toHashSet()
                        orderedIds + fullIds.filterNot { it in orderedSet }
                    }
                }
                app.api.updatePlaylistSongOrder(content.playlist.id, allIds)
                if (generation != cloudGeneration) return@launch
                cloudContents.remove(contentKey(content.playlist))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == cloudGeneration) {
                    content.songs = previousSongs
                    cloudFailure(e)
                }
            }
        }
    }

    private val measuredPlaylists = mutableStateMapOf<PlaylistRef, PlaylistSize>()

    internal fun playlistRef(id: String, remote: String): PlaylistRef? {
        if (!cloudEnabled || id !in settings.value.activePlatforms || remote.isBlank()) return null
        val owner = when (id) {
            "netease" -> account?.userId?.takeIf { it > 0 }?.toString()
            PROVIDER_QQ -> qqAccount?.userId?.takeIf { it > 0 }?.toString()
            in catalogSources -> catalogAccount(id).profile?.id
            else -> null
        }?.takeIf { it.isNotBlank() } ?: return null
        return PlaylistRef(id, owner, remote)
    }

    internal fun playlistRef(row: CloudPlaylist): PlaylistRef? =
        playlistRef(if (row.provider == PROVIDER_QQ) PROVIDER_QQ else "netease", row.id.toString())

    internal fun playlistRef(content: CloudPlaylistContent): PlaylistRef? {
        val page = content.platformPage
        if (page is PlatformPage.Library) return playlistRef(page.provider, page.listKey)?.takeIf { it.owner == page.owner }
        return if (content.source == "playlist") playlistRef(content.playlist) else null
    }

    internal fun playlistTargets(includeHidden: Boolean = false): List<PlaylistTarget> = buildList {
        for (row in cloudPlaylists + qqPlaylists) {
            val ref = playlistRef(row) ?: continue
            add(PlaylistTarget(ref, row.name, row.artwork, row.count.takeIf { it > 0 }))
        }
        for (id in catalogSources) {
            for (row in catalogAccount(id).profile?.lists.orEmpty()) {
                val ref = playlistRef(id, row.key) ?: continue
                add(PlaylistTarget(ref, row.name, row.cover, row.count))
            }
        }
    }.distinctBy { it.ref }.filterNot { !includeHidden && history.playlistHidden(it.ref) }
        .map { it.copy(name = history.playlistName(it.ref, it.name)) }

    internal fun rememberSize(ref: PlaylistRef, size: PlaylistSize) {
        if (playlistRef(ref.platform, ref.remote) == ref) measuredPlaylists[ref] = size
    }

    internal fun playlistCount(ref: PlaylistRef?, count: Int?): Int? {
        val observed = ref?.let { measuredPlaylists[it] } ?: return count?.takeIf { it >= 0 }
        return observed.cardCount(count)
    }

    // A card preview and a native detail route can coexist during the transition.
    // Share account-scoped rows, never a separate, stale copy of the likes queue.
    internal fun mixedRows(ref: PlaylistRef): List<Song>? =
        if (cloudEnabled && playlistRef(ref.platform, ref.remote) == ref) shelfRows[ref] else null

    internal fun mixedComplete(ref: PlaylistRef, count: Int?): Boolean {
        val rows = mixedRows(ref) ?: return false
        val size = measuredPlaylists[ref] ?: return false
        return size.complete && size.loaded == rows.size &&
            (count == null || count == size.listing || count == size.catalog || count == size.loaded)
    }

    internal fun shelf(ref: PlaylistRef?, count: Int?, cover: String): ShelfPreview {
        if (ref == null) return ShelfPreview(count,cover,false)
        history.revision
        val remote = shelfRows[ref].orEmpty()
        val size = measuredPlaylists[ref]
        val total = playlistCount(ref,count)
        val complete = (size == null && total == 0 && remote.isEmpty()) || size?.complete == true && size.loaded == remote.size &&
            (count == null || count == size.listing || count == size.catalog || count == size.loaded)
        return shelfPreview(localRows(ref),remote,mutedLikes(ref),history.localOrder(ref),total,complete,cover)
    }

    internal fun playlistSummary(ref: PlaylistRef?, count: Int?): String {
        val total = playlistCount(ref, count)
        if (ref != null && (isLikes(ref) || history.additions(ref).isNotEmpty() || history.excluded(ref).isNotEmpty())) {
            val card = shelf(ref,count,"")
            return listOfNotNull(card.count?.let { if (card.partial) "已合并 $it 首" else "合并后 $it 首" },
                total?.let { "云端 $it 首" }).joinToString(" · ").ifBlank { "查看曲目" }
        }
        return total?.let { "$it 首" } ?: "查看曲目"
    }

    internal fun localMember(ref: PlaylistRef, song: Song): Boolean =
        song.key in history.additions(ref) ||
            (isLikes(ref) && MixRank.source(song) == ref.platform && history.isSaved(song.key))

    internal fun toggleLocalAddition(ref: PlaylistRef, song: Song): Boolean =
        editPlaylist(ref, listOf(song), !localMember(ref, song))

    internal fun editPlaylist(ref: PlaylistRef, tracks: List<Song>, add: Boolean): Boolean {
        if (playlistRef(ref.platform, ref.remote) != ref || playlistTargets().none { it.ref == ref }) return false
        AppJournal.activity("PLAYLIST_EDIT", "${if (add) "add" else "remove"} | ${ref.platform} | remote=${ref.remote.take(40)} | tracks=${tracks.size}")
        if (tracks.isEmpty() || (add && tracks.any { it.cloud && !it.isCatalog && !it.canRestoreNativeFavorite() && it.workshopPluginId == null })) return false
        val likes = isLikes(ref)
        val pending = if (canWriteCloudPlaylist(ref)) tracks.playlistWriteGroups()[ref.platform].orEmpty() else emptyList()
        if (pending.any { (ref to it.key) in playlistWrites }) {
            noteCloudWriteFailure("该歌单中的所选歌曲正在同步，请稍后重试")
            return false
        }
        val keys = tracks.mapTo(linkedSetOf(), Song::key)
        val extras = history.additions(ref) - keys
        val hidden = history.excluded(ref)
        val local = tracks.filter { !likes || MixRank.source(it) != ref.platform }
        if (add) history.saveWorkshopSongs(local)
        history.editOverlay(ref, if (add) local.map(Song::key) + extras else extras,
            if (add) hidden - keys else hidden + keys)
        if (likes) {
            if (add) clearLegacyMute(ref, keys)
            history.setSaved(tracks.filter { MixRank.source(it) == ref.platform }, add)
            refreshSystemHeart()
        }
        if (pending.isNotEmpty()) when (ref.platform) {
            PROVIDER_QQ -> writeQqPlaylistTracks(ref, pending, add)
            "netease" -> writeNeteasePlaylistTracks(ref, pending, add)
            else -> writeCatalogPlaylistTracks(ref, pending, add)
        }
        return true
    }

    /** 可选云端写：把目录平台账号歌单映射回 AccountList；仅自建、非「我喜欢」歌单可写。 */
    private fun catalogPlaylistRow(ref: PlaylistRef): btm.m.auraplayer.data.AccountList? {
        if (ref.platform != KG && ref.platform != QS && ref.platform != BD && ref.platform != KW) return null
        val row = catalogAccount(ref.platform).profile?.lists?.firstOrNull { it.key == ref.remote } ?: return null
        if (!row.own || row.liked) return null
        return row
    }

    /** 可选云端写：目录平台自建歌单加删歌（KG 复用 add_song/delete_songs；QS PC playlist media；BD playlist/music）。 */
    private fun writeCatalogPlaylistTracks(ref: PlaylistRef, pending: List<Song>, add: Boolean) {
        if (!catalogCloudWriteAllowed(ref.platform)) {
            AppJournal.activity("CLOUD_WRITE_SKIP", "${ref.platform}_playlist | switch-off-or-not-logged-in | remote=${ref.remote.take(40)}")
            return
        }
        val row = catalogPlaylistRow(ref)
            ?: run {
                AppJournal.activity("CLOUD_WRITE_SKIP", "${ref.platform}_playlist | row-not-own-or-missing | remote=${ref.remote.take(40)}")
                return
            }
        pending.forEach { playlistWrites.add(ref to it.key) }
        AppJournal.activity("CLOUD_WRITE", "${ref.platform}_playlist | ${if (add) "add" else "remove"} | list=${row.id} | tracks=${pending.size}")
        val name = when (ref.platform) { KG -> "酷狗"; QS -> "汽水音乐"; KW -> "酷我"; else -> "波点" }
        val failure = "${name}歌单写入失败，请检查网络或稍后重试"
        viewModelScope.launch {
            try {
                val ok = withContext(Dispatchers.IO) {
                    when (ref.platform) {
                        BD -> {
                            val cookie = catalogVault(app, BD).read()
                            if (cookie.isBlank()) return@withContext false
                            val ids = pending.map { catalogRawId(it, "aura://catalog/bodian/") }
                                .filter { bodianPattern.matches(it) && it.any { ch -> ch != '0' } }
                            if (ids.isEmpty()) return@withContext false
                            try {
                                BodianClient.editPlaylistTracks(app, cookie, row.id, ids, add) > 0
                            } catch (e: Exception) {
                                if (e.message == "BODIAN_11012" || e.message == "BODIAN_-101") throw CloudApiException(301, "LOGIN_REQUIRED")
                                throw e
                            }
                        }
                        QS -> {
                            val cookie = catalogVault(app, QS).read()
                            if (cookie.isBlank()) return@withContext false
                            val ids = pending.map { catalogRawId(it, "aura://catalog/qishui/") }
                                .filter { Regex("[0-9]{10,22}").matches(it) && it.any { ch -> ch != '0' } }
                            if (ids.isEmpty()) return@withContext false
                            if (add) SodaClient.appendPlaylistMedia(cookie, sodaDeviceId(), row.id, ids)
                            else SodaClient.removePlaylistMedia(cookie, sodaDeviceId(), row.id, ids)
                        }
                        KW -> {
                            val cookie = catalogVault(app, KW).read()
                            if (cookie.isBlank()) return@withContext false
                            val ids = pending.map { catalogRawId(it, "aura://catalog/kuwo/") }
                                .filter { kuwoPattern.matches(it) && it.any { ch -> ch != '0' } }
                            if (ids.isEmpty()) return@withContext false
                            KuwoClient.editPlaylistTracks(app, cookie, row.id, ids, add) > 0
                        }
                        KG -> {
                            val cookie = catalogVault(app, KG).read()
                            if (cookie.isBlank() || !app.concept.hasSession(cookie)) return@withContext false
                            val listId = row.id.toLongOrNull() ?: return@withContext false
                            var any = false
                            for (song in pending) {
                                val (mixId, hash) = kugouIdentity(song)
                                var mix = mixId
                                var albumId = song.albumRemoteId.toLongOrNull() ?: 0L
                                if (mix <= 0L && hash.isNotBlank()) {
                                    val meta = app.concept.resolveMixMeta(hash, albumId)
                                    if (meta.first > 0L) mix = meta.first
                                    if (albumId <= 0L && meta.second > 0L) albumId = meta.second
                                }
                                if (mix <= 0L && hash.isBlank()) continue
                                val result = app.concept.editPlaylist(cookie, listId, add, hash, mix, albumId,
                                    song.title, song.artist, song.duration)
                                if (!result.ok) {
                                    if (result.expired) throw CloudApiException(301, "LOGIN_REQUIRED")
                                    throw java.io.IOException(result.message.ifBlank { "KUGOU_PLAYLIST_WRITE_FAILED" })
                                }
                                any = true
                            }
                            any
                        }
                        else -> false
                    }
                }
                if (!ok) noteCloudWriteFailure(failure)
                else AppJournal.activity("CLOUD_WRITE_DONE", "${ref.platform}_playlist | ${if (add) "add" else "remove"} | list=${row.id} | tracks=${pending.size}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteCloudWriteFailure(failure)
            } finally {
                pending.forEach { playlistWrites.remove(ref to it.key) }
            }
        }
    }

    /** 可选云端写：把 ref 对应的 QQ 自建歌单映射回 CloudPlaylist；不支持时返回 null。 */
    private fun qqPlaylistForRef(ref: PlaylistRef): CloudPlaylist? {
        if (ref.platform != PROVIDER_QQ) return null
        val row = qqPlaylists.firstOrNull { it.id.toString() == ref.remote } ?: return null
        if (app.qqEndpoint.isNotBlank() || (row.creatorId > 0 && row.creatorId.toString() != ref.owner)) return null
        val dirId = resolveQqDirId(row)
        if (dirId <= 0L || dirId in 201L..206L || row.specialType == 5 || row.specialType in 201..206) return null
        return row
    }

    /** 可选云端写：把 ref 对应的网易云自建歌单映射回 CloudPlaylist。 */
    private fun neteasePlaylistForRef(ref: PlaylistRef): CloudPlaylist? {
        if (ref.platform != "netease") return null
        val user = account ?: return null
        val row = cloudPlaylists.firstOrNull { it.id.toString() == ref.remote } ?: return null
        val ownerId = row.creatorId.takeIf { it > 0L } ?: 0L
        if (row.specialType == 5 || ownerId != user.userId || ownerId <= 0L) return null
        return row
    }

    private fun writeQqPlaylistTracks(ref: PlaylistRef, pending: List<Song>, add: Boolean) {
        val playlist = qqPlaylistForRef(ref) ?: return
        AppJournal.activity("CLOUD_WRITE", "qq_playlist | ${if (add) "add" else "remove"} | list=${playlist.id} | tracks=${pending.size}")
        pending.forEach { playlistWrites.add(ref to it.key) }
        val done: (Boolean) -> Unit = { ok ->
            pending.forEach { playlistWrites.remove(ref to it.key) }
            if (!ok) noteCloudWriteFailure("QQ 音乐歌单写入失败，请检查网络或稍后重试")
        }
        if (add) addSongsToQqPlaylist(playlist, pending, done)
        else removeSongsFromQqPlaylist(playlist, pending, done)
    }

    private fun writeNeteasePlaylistTracks(ref: PlaylistRef, pending: List<Song>, add: Boolean) {
        val playlist = neteasePlaylistForRef(ref) ?: return
        AppJournal.activity("CLOUD_WRITE", "netease_playlist | ${if (add) "add" else "remove"} | list=${playlist.id} | tracks=${pending.size}")
        pending.forEach { playlistWrites.add(ref to it.key) }
        if (add) addSongsToCloudPlaylist(playlist, pending) { ok ->
            pending.forEach { playlistWrites.remove(ref to it.key) }
            if (!ok) noteCloudWriteFailure("网易云歌单写入失败，请检查网络或稍后重试")
        } else removeSongsFromCloudPlaylist(playlist, pending) { ok ->
            pending.forEach { playlistWrites.remove(ref to it.key) }
            if (!ok) noteCloudWriteFailure("网易云歌单写入失败，请检查网络或稍后重试")
        }
    }

    private fun noteCloudWriteFailure(message: String) {
        AppJournal.activity("CLOUD_WRITE_FAILED", message)
        cloudWriteMessage = message
        error = message
    }

    /** 该歌单是否可以在开启开关时云端改名/删除（仅本账号自建歌单）。 */
    internal fun canWriteCloudPlaylist(ref: PlaylistRef): Boolean =
        playlistRef(ref.platform, ref.remote) == ref && !isLikes(ref) && when (ref.platform) {
            PROVIDER_QQ -> qqCloudWriteAllowed && qqPlaylistForRef(ref) != null
            "netease" -> neteaseCloudWriteAllowed && neteasePlaylistForRef(ref) != null
            KG, QS, BD, KW -> catalogExplicitPlaylistAllowed(ref.platform) && catalogPlaylistRow(ref) != null
            else -> false
        }

    // ── 可选云端写：歌单新建 / 改名 / 删除（默认关闭，开启后才会写入平台云端）──

    /** 可选云端写：在网易云新建自建歌单。失败时保持本地不变并提示。 */
    fun createNeteaseCloudPlaylist(name: String, tracks: List<Song> = emptyList(), complete: (Boolean) -> Unit = {}) {
        AppJournal.activity("CLOUD_WRITE", "create_playlist | netease | name=${name.trim().take(60)} | tracks=${tracks.size}")
        val trimmed = name.trim()
        val user = account
        if (trimmed.isEmpty() || !neteaseCloudWriteAllowed || user == null) { complete(false); return }
        val generation = cloudGeneration
        viewModelScope.launch {
            try {
                val id = app.api.createPlaylist(trimmed)
                ensureActive()
                if (generation != cloudGeneration || account?.userId != user.userId) { complete(false); return@launch }
                val created = CloudPlaylist(id, trimmed, 0, "", 0, user.userId, "netease")
                cloudPlaylists = listOf(created) + cloudPlaylists.filterNot { it.id == id }
                if (tracks.isNotEmpty() && !neteaseCloudWriteAllowed) {
                    noteCloudWriteFailure("歌单已创建，回写已关闭，已停止加歌")
                    complete(true)
                } else if (tracks.isNotEmpty()) addSongsToCloudPlaylist(created, tracks) { ok ->
                    if (!ok) noteCloudWriteFailure("歌单已创建，歌曲未能全部写入，请在原歌单中重试")
                    complete(true)
                }
                else complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == cloudGeneration) noteCloudWriteFailure(tr("cloud_write_failed", "云端写入失败，请检查网络后重试"))
                complete(false)
            }
        }
    }

    /** 目录平台新建云端歌单（QS/BD/KG），成功后更新账号歌单列表并可选批量加歌。 */
    fun createCatalogCloudPlaylist(platform: String, name: String, tracks: List<Song> = emptyList(), complete: (Boolean) -> Unit = {}) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || !catalogExplicitPlaylistAllowed(platform)) {
            AppJournal.activity("CLOUD_WRITE_FAILED", "create_playlist | $platform | not-logged-in-or-empty")
            complete(false)
            return
        }
        val epoch = catalogAccount(platform).loginEpoch
        AppJournal.activity("CLOUD_WRITE", "create_playlist | $platform | name=${trimmed.take(60)} | tracks=${tracks.size}")
        viewModelScope.launch {
            try {
                val newId = withContext(Dispatchers.IO) {
                    when (platform) {
                        QS -> {
                            val cookie = catalogVault(app, QS).read()
                            if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                            SodaClient.createPlaylist(cookie, sodaDeviceId(), trimmed)
                        }
                        BD -> {
                            val cookie = catalogVault(app, BD).read()
                            if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                            BodianClient.createPlaylist(app, cookie, trimmed)
                        }
                        KG -> {
                            val cookie = catalogVault(app, KG).read()
                            if (cookie.isBlank() || !app.concept.hasSession(cookie)) throw CloudApiException(301, "LOGIN_REQUIRED")
                            val (result, id) = app.concept.createPlaylist(cookie, trimmed)
                            if (!result.ok) {
                                if (result.expired) throw CloudApiException(301, "LOGIN_REQUIRED")
                                throw java.io.IOException(result.message.ifBlank { "KUGOU_CREATE_FAILED" })
                            }
                            id ?: throw java.io.IOException("KUGOU_CREATE_NO_ID")
                        }
                        KW -> {
                            val cookie = catalogVault(app, KW).read()
                            if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                            // 歌曲随后走统一 writeCatalogPlaylistTracks 写入，避免在此重复添加。
                            KuwoClient.createPlaylist(app, cookie, trimmed)
                        }
                        else -> throw java.io.IOException("UNSUPPORTED")
                    }
                } ?: throw java.io.IOException("CREATE_NO_ID")
                ensureActive()
                AppJournal.activity("CLOUD_WRITE_DONE", "create_playlist | $platform | id=$newId | name=${trimmed.take(60)}")
                val account = catalogAccount(platform)
                if (account.loginEpoch != epoch || !catalogExplicitPlaylistAllowed(platform)) {
                    noteCloudWriteFailure("歌单已创建，账号或回写设置已变化，已停止后续加歌")
                    complete(true)
                    return@launch
                }
                val current = account.profile?.lists.orEmpty()
                val created = btm.m.auraplayer.data.AccountList(newId, trimmed, own = true, count = 0)
                account.updateLists(listOf(created) + current.filterNot { it.id == newId && it.own }, "已创建歌单「$trimmed」")
                if (tracks.isNotEmpty()) {
                    val pending = tracks.playlistWriteGroups()[platform].orEmpty()
                    if (pending.isNotEmpty()) {
                        val ref = playlistRef(platform, created.key)
                        if (ref != null) {
                            // 先写入本地 overlay，再调用统一云端写路径（内含开关/失败提示）。
                            history.editOverlay(ref, pending.map(Song::key), history.excluded(ref) - pending.map(Song::key).toSet())
                            writeCatalogPlaylistTracks(ref, pending, true)
                        }
                    }
                }
                complete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val name = when (platform) { KG -> "酷狗"; QS -> "汽水音乐"; KW -> "酷我"; else -> "波点" }
                noteCloudWriteFailure("${name}新建歌单失败，请检查网络或稍后重试")
                complete(false)
            }
        }
    }

    /** 可选云端写：重命名当前平台上的自建歌单（网易云/QQ/目录平台自建歌单）。 */
    internal fun renameCloudPlaylist(ref: PlaylistRef, newName: String, complete: (Boolean) -> Unit = {}) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isISOControl() }) { complete(false); return }
        AppJournal.activity("CLOUD_WRITE", "rename_playlist | ${ref.platform} | remote=${ref.remote.take(40)} | name=${trimmed.take(60)}")
        if (ref.platform == PROVIDER_QQ) {
            val row = qqPlaylistForRef(ref)
            if (row == null || !qqCloudWriteAllowed) { complete(false); return }
            val api = qqApiSnapshot()
            val generation = qqGeneration
            viewModelScope.launch {
                try {
                    api.qqEditPlaylist(resolveQqDirId(row), trimmed)
                    ensureActive()
                    if (generation != qqGeneration) { complete(false); return@launch }
                    qqPlaylists = qqPlaylists.map { if (it.id == row.id) it.copy(name = trimmed) else it }
                    history.aliasPlaylist(ref, null)
                    cloudContents.remove(contentKey(row))
                    complete(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation == qqGeneration) qqFailure(e)
                    complete(false)
                }
            }
        } else if (ref.platform == KG || ref.platform == QS || ref.platform == BD || ref.platform == KW) {
            val row = catalogPlaylistRow(ref)
            if (row == null || !catalogExplicitPlaylistAllowed(ref.platform)) { complete(false); return }
            val account = catalogAccount(ref.platform)
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val cookie = catalogVault(app, ref.platform).read()
                        if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                        when (ref.platform) {
                            QS -> SodaClient.updatePlaylist(cookie, sodaDeviceId(), row.id, name = trimmed)
                            BD -> BodianClient.renamePlaylist(app, cookie, row.id, trimmed)
                            KW -> KuwoClient.renamePlaylist(app, cookie, row.id, trimmed)
                            KG -> {
                                val id = row.id.toLongOrNull() ?: throw java.io.IOException("PLAYLIST_ID_INVALID")
                                if (!app.concept.hasSession(cookie)) throw CloudApiException(301, "LOGIN_REQUIRED")
                                val result = app.concept.renamePlaylist(cookie, id, trimmed)
                                if (!result.ok) {
                                    if (result.expired) throw CloudApiException(301, "LOGIN_REQUIRED")
                                    throw java.io.IOException(result.message.ifBlank { "KUGOU_RENAME_FAILED" })
                                }
                            }
                            else -> Unit
                        }
                    }
                    ensureActive()
                    account.updateLists(account.profile?.lists.orEmpty().map {
                        if (it.key == row.key) it.copy(name = trimmed) else it
                    }, "已重命名歌单")
                    history.aliasPlaylist(ref, null)
                    complete(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val name = when (ref.platform) { KG -> "酷狗"; QS -> "汽水音乐"; KW -> "酷我"; else -> "波点" }
                    noteCloudWriteFailure("${name}重命名歌单失败，请检查网络或稍后重试")
                    complete(false)
                }
            }
        } else {
            val row = neteasePlaylistForRef(ref)
            val user = account
            if (row == null || user == null || !neteaseCloudWriteAllowed) { complete(false); return }
            val generation = cloudGeneration
            viewModelScope.launch {
                try {
                    app.api.updatePlaylist(row.id, name = trimmed)
                    ensureActive()
                    if (generation != cloudGeneration || account?.userId != user.userId) { complete(false); return@launch }
                    cloudPlaylists = cloudPlaylists.map { if (it.id == row.id) it.copy(name = trimmed) else it }
                    history.aliasPlaylist(ref, null)
                    cloudContents.remove(contentKey(row))
                    complete(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation == cloudGeneration) cloudFailure(e)
                    complete(false)
                }
            }
        }
    }

    /** 可选云端写：删除当前平台上的自建歌单（网易云/QQ 自建歌单）。 */
    internal fun deleteCloudPlaylist(ref: PlaylistRef, complete: (Boolean) -> Unit = {}) {
        AppJournal.activity("CLOUD_WRITE", "delete_playlist | ${ref.platform} | remote=${ref.remote.take(40)}")
        if (ref.platform == PROVIDER_QQ) {
            val row = qqPlaylistForRef(ref)
            if (row == null || !qqCloudWriteAllowed) { complete(false); return }
            val api = qqApiSnapshot()
            val generation = qqGeneration
            viewModelScope.launch {
                try {
                    api.qqDeletePlaylist(resolveQqDirId(row))
                    ensureActive()
                    if (generation != qqGeneration) { complete(false); return@launch }
                    removeCloudPlaylistRow(row)
                    complete(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation == qqGeneration) qqFailure(e)
                    complete(false)
                }
            }
        } else if (ref.platform == KG || ref.platform == QS || ref.platform == BD || ref.platform == KW) {
            val row = catalogPlaylistRow(ref)
            if (row == null || !catalogExplicitPlaylistAllowed(ref.platform)) { complete(false); return }
            val account = catalogAccount(ref.platform)
            viewModelScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val cookie = catalogVault(app, ref.platform).read()
                        if (cookie.isBlank()) throw CloudApiException(301, "LOGIN_REQUIRED")
                        when (ref.platform) {
                            QS -> SodaClient.deletePlaylist(cookie, sodaDeviceId(), row.id)
                            BD -> BodianClient.deletePlaylist(app, cookie, row.id)
                            KW -> KuwoClient.deletePlaylist(app, cookie, row.id)
                            KG -> {
                                val id = row.id.toLongOrNull() ?: throw java.io.IOException("PLAYLIST_ID_INVALID")
                                if (!app.concept.hasSession(cookie)) throw CloudApiException(301, "LOGIN_REQUIRED")
                                val result = app.concept.deletePlaylist(cookie, id)
                                if (!result.ok) {
                                    if (result.expired) throw CloudApiException(301, "LOGIN_REQUIRED")
                                    throw java.io.IOException(result.message.ifBlank { "KUGOU_DELETE_FAILED" })
                                }
                            }
                            else -> Unit
                        }
                    }
                    ensureActive()
                    account.updateLists(account.profile?.lists.orEmpty().filterNot { it.key == row.key }, "已删除歌单")
                    measuredPlaylists.remove(ref)
                    history.hidePlaylist(ref, false)
                    complete(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val name = when (ref.platform) { KG -> "酷狗"; QS -> "汽水音乐"; KW -> "酷我"; else -> "波点" }
                    noteCloudWriteFailure("${name}删除歌单失败，请检查网络或稍后重试")
                    complete(false)
                }
            }
        } else {
            val row = neteasePlaylistForRef(ref)
            val user = account
            if (row == null || user == null || !neteaseCloudWriteAllowed) { complete(false); return }
            val generation = cloudGeneration
            viewModelScope.launch {
                try {
                    app.api.deletePlaylist(row.id)
                    ensureActive()
                    if (generation != cloudGeneration || account?.userId != user.userId) { complete(false); return@launch }
                    removeCloudPlaylistRow(row)
                    complete(true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation == cloudGeneration) cloudFailure(e)
                    complete(false)
                }
            }
        }
    }

    /** 云端歌单删除成功后的统一状态清理：列表、缓存、合并视图与依赖桌面的数据。 */
    private fun removeCloudPlaylistRow(row: CloudPlaylist) {
        val key = contentKey(row)
        cloudContents.remove(key)
        cloudContents.values.removeAll { it.playlist.id == row.id && (it.playlist.provider == PROVIDER_QQ) == (row.provider == PROVIDER_QQ) }
        collectionDestinations.values.mapNotNull { it.cloud }
            .filter { it.source == "playlist" && it.playlist.id == row.id && (it.playlist.provider == PROVIDER_QQ) == (row.provider == PROVIDER_QQ) }
            .distinct()
            .forEach { content ->
                content.songs = emptyList()
                content.total = 0
                content.hasMore = false
            }
        val ref = playlistRef(row)
        if (ref != null) {
            observedLikes.remove(ref)
            shelfRows.remove(ref)
            recentShelves.remove(ref)
            measuredPlaylists.remove(ref)
            history.hidePlaylist(ref, false)
        }
        if (row.provider == PROVIDER_QQ) {
            qqPlaylists = qqPlaylists.filterNot { it.id == row.id }
            val liked = qqPlaylists.firstOrNull { it.specialType == 5 }?.id ?: 0L
            if (liked != 0L) refreshQqLiked(true)
        } else {
            cloudPlaylists = cloudPlaylists.filterNot { it.id == row.id }
        }
        refreshSystemHeart()
    }

    internal fun restoreOverlay(ref: PlaylistRef, tracks: List<Song>) {
        if (playlistRef(ref.platform, ref.remote) != ref) return
        val keys = tracks.mapTo(hashSetOf(), Song::key)
        history.editOverlay(ref, history.additions(ref), history.excluded(ref) - keys)
        if (isLikes(ref)) {
            clearLegacyMute(ref, keys)
            refreshSystemHeart()
        }
    }

    internal fun orderOnDevice(content: CloudPlaylistContent, rows: List<Song>) {
        val ref = playlistRef(content) ?: return
        if (content.trackScope != TrackScope.ALL || rows.map(Song::key).toSet() != visiblePlaylist(content).map(Song::key).toSet()) return
        history.setLocalOrder(ref, rows.map(Song::key))
    }

    internal fun isLikes(ref: PlaylistRef): Boolean {
        val rows = when (ref.platform) {
            "netease" -> cloudPlaylists
            PROVIDER_QQ -> qqPlaylists
            else -> return ref.matchesLike(null, catalogAccount(ref.platform).profile?.lists?.firstOrNull { it.key == ref.remote })
        }
        return ref.matchesLike(rows.firstOrNull { it.id.toString() == ref.remote }, null)
    }

    internal fun deviceFavorites(): List<Song> = localPlaylistTracks(LocalPlaylist("", "", history.favorites().toList()))
        .sortedByDescending(history::savedAt)

    internal fun localLikes(platform: String): List<Song> {
        val keys = history.favorites()
        return savedWorkshopSongs(keys).filter { MixRank.source(it) == platform }
            .sortedByDescending(history::savedAt)
    }

    internal fun localRows(ref: PlaylistRef): List<Song> {
        val keys = history.additions(ref)
        val extras = if (keys.isEmpty()) emptyList() else localPlaylistTracks(LocalPlaylist("", "", keys))
        return if (isLikes(ref)) unionTracks(extras, localLikes(ref.platform)) else extras
    }

    internal fun mutedLikes(ref: PlaylistRef): Set<String> = history.excluded(ref) + if (!isLikes(ref)) emptySet() else when (ref.platform) {
        PROVIDER_QQ -> qqMutedLikes
        KG -> kugouMutedLikes
        else -> emptySet()
    }

    internal fun visiblePlaylist(content: CloudPlaylistContent): List<Song> {
        val ref = playlistRef(content) ?: return content.songs
        val rows = scopedTracks(content.trackScope, localRows(ref), content.songs, mutedLikes(ref))
        return if (content.trackScope == TrackScope.ALL) orderedOverlay(rows, history.localOrder(ref)) else rows
    }

    fun addSongsToLocalPlaylist(playlistId: String, tracks: List<Song>) {
        val keys = tracks.filter { !it.cloud || it.isCatalog || it.canRestoreNativeFavorite() }.map { it.key }.distinct()
        if (keys.isEmpty()) return
        AppJournal.activity("LOCAL_PLAYLIST_ADD", "id=$playlistId | tracks=${keys.size}")
        history.saveWorkshopSongs(tracks)
        history.savePlaylists(history.playlists().map { playlist ->
            if (playlist.id == playlistId) playlist.copy(songKeys = (playlist.songKeys + keys).distinct()) else playlist
        })
    }

    fun createLocalPlaylistWithSongs(name: String, tracks: List<Song>) {
        val trimmed = name.trim()
        val saved = tracks.filter { !it.cloud || it.isCatalog || it.canRestoreNativeFavorite() }.distinctBy(Song::key)
        if (trimmed.isEmpty() || saved.isEmpty()) return
        AppJournal.activity("LOCAL_PLAYLIST_CREATE", "name=${trimmed.take(80)} | tracks=${saved.size}")
        history.saveWorkshopSongs(saved)
        history.savePlaylists(history.playlists() + LocalPlaylist(java.util.UUID.randomUUID().toString(), trimmed, saved.map(Song::key)))
    }

    /** 酷狗云端「我喜欢」中没有被本机取消（覆盖）的曲目。 */
    internal fun effectiveKugouLiked(): List<Song> {
        if (!cloudEnabled || !conceptAccount.saved || conceptAccount.profile == null || KG !in settings.value.activePlatforms) return emptyList()
        return kugouLikedSongs.filter { kugouCloudLiked(it.key) }
    }

    /** QQ 音乐云端「我喜欢」中没有被本机取消（覆盖）的曲目。 */
    internal fun effectiveQqLiked(): List<Song> {
        if (!cloudEnabled || !qqHasSession() || PROVIDER_QQ !in settings.value.activePlatforms) return emptyList()
        return qqLikedSongs.filter { qqCloudLiked(it.key) }
    }

    internal fun savedWorkshopSongs(keys: Iterable<String>): List<Song> {
        val enabledIds = app.workshop.state.value.installed.filter { it.enabled }.map { it.manifest.id }.toSet()
        
        val blockedUris = blockedSongsStore.blockedUris()
        return restoreLibraryRows(keys, history::savedWorkshopSong)
            .filter { (it.workshopPluginId in enabledIds || (cloudEnabled && (it.isCatalog || it.canRestoreNativeFavorite()))) && it.uri !in blockedUris }
    }

    // ── OriginOS 原子随身听 browse 树取数口（PlaybackService 经 history.mediaOwner 调用） ──
    internal fun atomFavoriteSongs(): List<Song> {
        val enabledIds = app.workshop.state.value.installed.filter { it.enabled }.map { it.manifest.id }.toSet()
        val blocked = blockedSongsStore.blockedUris()
        val localByKey = songs.associateBy { it.key }
        val result = LinkedHashMap<String, Song>()
        history.favorites().forEach { key ->
            localByKey[key]?.let { result[key] = it }
                ?: knownSongs[key]?.let { result[key] = it }
                ?: history.savedWorkshopSong(key)?.let { result[key] = it }
        }
        effectiveKugouLiked().forEach { song ->
            // 云端收藏保留完整曲目信息（歌名/歌手/封面），列表与点歌都能解析。
            if (song.key !in result || result[song.key]?.title.isNullOrBlank()) result[song.key] = song
        }
        effectiveQqLiked().forEach { song ->
            if (song.key !in result || result[song.key]?.title.isNullOrBlank()) result[song.key] = song
        }
        if (cloudEnabled && account != null) {
            cloudLikedIds.forEach { id ->
                val key = "cloud:$id"
                if (key !in result) {
                    result[key] = knownSongs[key] ?: history.savedWorkshopSong(key)
                        ?: Song(id = id, title = "", artist = "", album = "", uri = "aura://netease/$id", cloud = true)
                }
            }
        }
        val local = history.favorites().toMutableSet()
        val excluded = mutableSetOf<String>()
        likeRefs().forEach { ref ->
            localRows(ref).forEach { row -> local.add(row.key); result[row.key] = row }
            observedLikes[ref]?.forEach { (key, row) -> result[key] = row }
            excluded.addAll(mutedLikes(ref))
        }
        return result.values.filter { song ->
            if (song.key !in local && song.key in excluded) return@filter false
            if (song.cloud && MixRank.source(song) in nativeSources && MixRank.source(song) !in settings.value.activePlatforms) return@filter false
            val allowed = !song.cloud || song.workshopPluginId in enabledIds ||
                (cloudEnabled && (song.isCatalog || song.canRestoreNativeFavorite()))
            allowed && song.uri !in blocked
        }.distinctBy { it.key }
    }

    internal fun atomLocalSongs(): List<Song> = songs.filter { !it.cloud }

    internal fun atomCurrentSongs(): List<Song> = queue.ifEmpty { listOfNotNull(current) }

    internal fun atomResolveSong(mediaId: String): Song? =
        knownSongs[mediaId] ?: songs.firstOrNull { it.key == mediaId }
            ?: history.savedWorkshopSong(mediaId)
            ?: likeRefs().firstNotNullOfOrNull { observedLikes[it]?.get(mediaId) }
            ?: effectiveKugouLiked().firstOrNull { it.key == mediaId }
            ?: kugouLikedSongs.firstOrNull { it.key == mediaId }
            ?: effectiveQqLiked().firstOrNull { it.key == mediaId }
            ?: qqLikedSongs.firstOrNull { it.key == mediaId }
            ?: cloudLikedIds.firstOrNull { "cloud:$it" == mediaId }?.let { id ->
                knownSongs["cloud:$id"]
                    ?: Song(id = id, title = "", artist = "", album = "", uri = "aura://netease/$id", cloud = true)
            }

    internal fun atomMediaItem(song: Song): MediaItem = mediaItem(song)

    internal fun localPlaylistTracks(playlist: LocalPlaylist): List<Song> {
        val songsByKey = songs.associateBy { it.key }
        val saved = savedWorkshopSongs(playlist.songKeys.filterNot(songsByKey::containsKey)).associateBy { it.key }
        return playlist.songKeys.mapNotNull { songsByKey[it] ?: saved[it] }.distinctBy { it.key }
    }

    fun removeSongsFromLocalPlaylist(playlistId: String, songKeys: Set<String>) {
        if (songKeys.isEmpty()) return
        AppJournal.activity("LOCAL_PLAYLIST_REMOVE", "id=$playlistId | tracks=${songKeys.size}")
        history.savePlaylists(history.playlists().map { playlist ->
            if (playlist.id == playlistId) playlist.copy(songKeys = playlist.songKeys.filterNot { it in songKeys }) else playlist
        })
    }

    fun reorderLocalPlaylist(playlistId: String, orderedSongKeys: List<String>) {
        AppJournal.activity("LOCAL_PLAYLIST_REORDER", "id=$playlistId | tracks=${orderedSongKeys.size}")
        val orderedSet = orderedSongKeys.toSet()
        history.savePlaylists(history.playlists().map { playlist ->
            if (playlist.id == playlistId) {
                val hiddenKeys = playlist.songKeys.filterNot { it in orderedSet }
                playlist.copy(songKeys = orderedSongKeys + hiddenKeys)
            } else playlist
        })
    }

    suspend fun refreshCloudDailyCollectionNow() {
        if (!cloudEnabled || account == null) return
        val generation = cloudGeneration
        val tracks = fetchCloudDailySongs(refresh = true)
        if (generation != cloudGeneration) return
        val artwork = tracks.firstOrNull { it.artwork.isNotBlank() }?.artwork.orEmpty()
        collectionDestinations.values.filter { it.collection.key == "cloud:daily" }.forEach { destination ->
            destination.collection = destination.collection.copy(
                songs = tracks,
                artwork = artwork.ifBlank { destination.collection.artwork },
            )
            if (destination.id == activeCollectionId) collection = destination.collection
        }
    }

    fun refreshCloudDailyCollection() {
        viewModelScope.launch { refreshCloudDailyCollectionNow() }
    }
    fun openListeningRank() {
        val user = account ?: return
        listeningRankWeek = false
        val content = CloudPlaylistContent(CloudPlaylist(user.userId, tr("listening_rank", "听歌排行"), 0, ""), "rank")
        pushCollection(MusicCollection("cloud:rank:${user.userId}", content.playlist.name, "", emptyList(), content.playlist.artwork), content)
        loadCloudSongs(content)
    }
    internal fun openNeteaseCloudDrive() {
        val user = account?.takeIf { cloudEnabled } ?: return
        val playlist = CloudPlaylist(user.userId, tr("netease_cloud_drive", "音乐云盘"), 0, "")
        val content = CloudPlaylistContent(playlist, NETEASE_CLOUD_DRIVE_SOURCE)
        pushCollection(MusicCollection("cloud:drive:${user.userId}", playlist.name, "", emptyList()), content)
        loadCloudSongs(content)
    }

    internal fun uploadLocalSongsToNetease(songs: List<Song>): Boolean {
        if (!showLocalCloudUpload) return false
        return uploadToNeteaseCloud(songs.filter { !it.cloud && it.workshopPluginId == null }.map { Uri.parse(it.uri) to it })
    }

    internal fun uploadFilesToNeteaseCloud(uris: List<Uri>) {
        uploadToNeteaseCloud(uris.map { it to null })
    }

    private fun uploadToNeteaseCloud(files: List<Pair<Uri, Song?>>): Boolean {
        val tracks = files.distinctBy { it.first }
        if (!cloudEnabled || tracks.isEmpty() || neteaseCloudUploadJob?.isCompleted == false) return false
        val user = account ?: run {
            error = tr("login_required", "请先登录网易云音乐")
            return false
        }
        val uploader = app.api.cloudUploader(app)
        neteaseCloudUploadProgress = 1 to tracks.size
        Toast.makeText(app, tr("netease_cloud_upload_started", "开始上传 %d 首歌曲到音乐云盘").format(tracks.size), Toast.LENGTH_SHORT).show()
        neteaseCloudUploadJob = viewModelScope.launch {
            var succeeded = 0
            try {
                tracks.forEachIndexed { index, (uri, song) ->
                    ensureActive()
                    neteaseCloudUploadProgress = index + 1 to tracks.size
                    try {
                        uploader.upload(uri, song)
                        succeeded++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (e is CloudApiException && e.status == 301) {
                            cloudFailure(e)
                            return@launch
                        }
                    }
                }
                if (succeeded > 0) {
                    refreshCloudDriveArtwork(force = true)
                    collectionDestinations.values.filter {
                        it.cloud?.source == NETEASE_CLOUD_DRIVE_SOURCE && it.cloud?.playlist?.id == user.userId
                    }.forEach { refreshCloudSongs(it, force = true) }
                }
                val message = when (succeeded) {
                    tracks.size -> tr("netease_cloud_upload_success", "已上传 %d 首歌曲到音乐云盘").format(succeeded)
                    0 -> tr("netease_cloud_upload_failed", "上传到音乐云盘失败，请重试")
                    else -> tr("netease_cloud_upload_partial", "已上传 %1\$d 首歌曲，%2\$d 首上传失败")
                        .format(succeeded, tracks.size - succeeded)
                }
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            } finally {
                neteaseCloudUploadProgress = null
            }
        }
        return true
    }

    fun openCloudRecent() {
        val user = account ?: return
        val initialSongs = cloudRecentSongs
        val artwork = initialSongs.firstOrNull()?.artwork.orEmpty()
        val content = CloudPlaylistContent(CloudPlaylist(user.userId, tr("recent_played", "最近播放"), initialSongs.size, artwork), "recent")
        if (initialSongs.isNotEmpty()) {
            content.songs = initialSongs
            content.total = initialSongs.size
            content.hasMore = false
        }
        pushCollection(MusicCollection("cloud:recent:${user.userId}", content.playlist.name, "", initialSongs, artwork), content)
        if (initialSongs.isEmpty()) loadCloudSongs(content)
    }
    fun playCloudPlaylist(playlist: CloudPlaylist) {
        if (!cloudEnabled) return
        val key = contentKey(playlist)
        val cached = cloudContents[key]?.takeIf {
            it.songs.isNotEmpty() && !(it.loadedAt > 0 && System.currentTimeMillis() - it.loadedAt > CloudMetadataCache.FRESH_MS)
        }
        if (cached != null) {
            cached.trackScope = TrackScope.ALL
            playCollection(visiblePlaylist(cached), 0, cached)
            return
        }
        val content = CloudPlaylistContent(playlist)
        cloudContents[key] = content
        val generation = cloudGeneration
        val isQq = playlist.provider == PROVIDER_QQ
        val qqGen = qqGeneration
        cloudHomePlayJob?.cancel()
        cloudHomePlayJob = viewModelScope.launch {
            try {
                val page = if (isQq) app.qq.playlistSongs(playlist.id) else app.api.playlistSongs(playlist.id)
                ensureActive()
                if (generation != cloudGeneration || (isQq && qqGen != qqGeneration)) return@launch
                content.songs = page.items
                content.offset = page.nextOffset
                content.loadedAt = System.currentTimeMillis()
                content.hasMore = page.hasMore
                content.recordPageTotal(page.total)
                playlistRef(content)?.let { ref ->
                    rememberSize(ref,content.playlistSize())
                    recordLikes(ref,content.songs,!content.hasMore)
                }
                if (visiblePlaylist(content).isNotEmpty()) playCollection(visiblePlaylist(content), 0, content)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == cloudGeneration) error = tr("cloud_play_failed", "播放失败，请稍后重试")
            }
        }
    }
    fun changeListeningRankPeriod(week: Boolean) {
        if (listeningRankWeek == week) return
        val old = cloudCollection?.takeIf { it.source == "rank" } ?: return
        listeningRankWeek = week
        old.job?.cancel()
        val content = CloudPlaylistContent(old.playlist, old.source)
        cloudCollection = content
        collectionDestinations[activeCollectionId]?.cloud = content
        loadCloudSongs(content)
    }
    private fun cancelHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        heartbeatLoading = false
    }
    private fun enterHeartbeat(player: MediaController) {
        val user = account ?: return
        val startingItem = player.currentMediaItem ?: return
        val generation = cloudGeneration
        heartbeatLoading = true
        heartbeatJob = viewModelScope.launch {
            try {
                var liked = cloudPlaylists.firstOrNull { it.specialType == 5 && it.creatorId == user.userId }
                if (liked == null) liked = app.api.playlists(user.userId).items.firstOrNull { it.specialType == 5 && it.creatorId == user.userId }
                val likedIds = if (liked != null) app.api.likedSongIds(user.userId) else emptySet()
                val seed = current?.id?.takeIf { it in likedIds } ?: likedIds.randomOrNull()
                if (liked == null || seed == null) {
                    error = tr("heartbeat_needs_likes", "先收藏几首喜欢的音乐，再试试心动模式")
                    setListRepeat(player)
                    return@launch
                }
                val tracks = app.api.heartbeatSongs(liked.id, seed)
                ensureActive()
                if (generation != cloudGeneration || originalHeartbeatQueue != null || !settings.value.heartbeatEnabled ||
                    player.currentMediaItem != startingItem || player.repeatMode != Player.REPEAT_MODE_ONE) return@launch
                if (tracks.isEmpty()) {
                    error = tr("heartbeat_empty", "暂时没有心动推荐")
                    setListRepeat(player)
                    return@launch
                }
                originalHeartbeatQueue = HeartbeatQueue(List(player.mediaItemCount, player::getMediaItemAt),
                    player.currentMediaItemIndex, player.currentPosition.coerceAtLeast(0), cloudQueue)
                cloudQueue = null
                playbackMode = HEARTBEAT_PLAYBACK_MODE
                setListRepeat(player)
                knownSongs.putAll(tracks.associateBy { it.key })
                player.setMediaItems(tracks.map(::mediaItem), 0, 0L)
                player.prepare()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == cloudGeneration) { setListRepeat(player); cloudFailure(e) }
            }
            finally {
                if (generation == cloudGeneration && isActive) { heartbeatJob = null; heartbeatLoading = false }
            }
        }
    }
    private fun leaveHeartbeat() {
        cancelHeartbeat()
        val original = originalHeartbeatQueue ?: return
        val player = controller ?: return
        originalHeartbeatQueue = null
        val content = original.content ?: cloudQueue
        cloudQueue = content
        playbackMode = 0
        setListRepeat(player)
        val savedIds = original.items.mapTo(hashSetOf()) { it.mediaId }
        val loadedWhileAway = content?.songs.orEmpty().filter { it.key !in savedIds }.map(::mediaItem)
        player.setMediaItems(original.items + loadedWhileAway, original.index, original.positionMs)
        player.prepare()
    }
    fun refreshRoamingPreview() {
        if (!cloudEnabled || account == null) return
        val generation = cloudGeneration
        viewModelScope.launch {
            val songs = cloudSection { app.api.personalFmSongs() }.orEmpty()
            if (generation != cloudGeneration || songs.isEmpty()) return@launch
            roamingBatch = songs
            roamingPreviewSong = songs.firstOrNull()
        }
    }
    fun startRoamingMode() {
        val player = controller ?: run { error = tr("player_connecting", "播放服务正在连接，请稍后重试"); return }
        if (!cloudEnabled || account == null) return
        val generation = cloudGeneration
        roamingRefreshJob?.cancel()
        roamingLoadMoreJob?.cancel()
        viewModelScope.launch {
            val tracks = roamingBatch.ifEmpty { cloudSection { app.api.personalFmSongs() }.orEmpty() }
            if (generation != cloudGeneration) return@launch
            if (tracks.isEmpty()) {
                error = tr("roaming_empty", "暂时没有漫游推荐")
                return@launch
            }
            cancelHeartbeat()
            originalHeartbeatQueue = null
            cloudQueue = null
            roamingModeActive = true
            lastExitedRoamingAtMs = 0L
            playbackMode = ROAMING_PLAYBACK_MODE
            setListRepeat(player)
            knownSongs.putAll(tracks.associateBy { it.key })
            player.setMediaItems(tracks.map(::mediaItem), 0, 0L)
            player.prepare()
            player.play()
            roamingBatch = emptyList()
            roamingRefreshJob = viewModelScope.launch {
                delay(30_000L)
                if (generation == cloudGeneration) {
                    refreshRoamingPreview()
                }
            }
        }
    }
    private fun loadMoreRoamingSongs(player: Player) {
        if (roamingLoadMoreJob?.isActive == true || !cloudEnabled || account == null) return
        val generation = cloudGeneration
        roamingLoadMoreJob = viewModelScope.launch {
            try {
                val tracks = cloudSection { app.api.personalFmSongs() }.orEmpty()
                if (generation != cloudGeneration || !roamingModeActive || tracks.isEmpty()) return@launch
                val existingIds = (0 until player.mediaItemCount).mapTo(hashSetOf()) { player.getMediaItemAt(it).mediaId }
                val fresh = tracks.filter { it.key !in existingIds }
                if (fresh.isNotEmpty()) {
                    knownSongs.putAll(fresh.associateBy { it.key })
                    player.addMediaItems(fresh.map(::mediaItem))
                }
            } finally {
                if (generation == cloudGeneration) roamingLoadMoreJob = null
            }
        }
    }
    fun openCatalogAlbum(album: CatalogAlbum, cloud: Boolean = true) {
        if (album.provider in catalogSources) {
            album.tracks.firstOrNull { it.isCatalog && it.provider == album.provider }?.let(::openSongAlbum)
            return
        }
        openSongAlbum(Song(0, "", album.artist, album.title, album.id, album.artistId, uri = "", artwork = album.artwork,
            cloud = cloud, provider = album.provider, albumRemoteId = album.remoteId))
    }
    fun loadMoreSubscribedAlbums(reset: Boolean = false) {
        if (subscribedAlbumsLoading || !reset && !subscribedAlbumsHasMore) return
        val user = account ?: return
        val generation = cloudGeneration
        subscribedAlbumsLoading = true; subscribedAlbumsFailed = false
        subscribedAlbumJob = viewModelScope.launch {
            try {
                val page = app.api.subscribedAlbums(if (reset) 0 else subscribedAlbumOffset)
                if (generation == cloudGeneration && user.userId == account?.userId) {
                    subscribedAlbums = ((if (reset) emptyList() else subscribedAlbums) + page.items).distinctBy { it.id }
                    subscribedAlbumOffset = page.nextOffset; subscribedAlbumsHasMore = page.hasMore
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (generation == cloudGeneration) { subscribedAlbumsFailed = true; cloudFailure(e) } }
            finally { if (generation == cloudGeneration) subscribedAlbumsLoading = false }
        }
    }
    fun isAlbumFavorite(collectionKey: String, albumId: Long, isQq: Boolean): Boolean {
        val rev = app.history.revision
        subscribedAlbumStates[collectionKey]?.let { return it }
        if (!isQq && albumId > 0L && subscribedAlbums.any { it.id == albumId }) return true
        return rev >= 0 && collectionKey in app.history.favoriteAlbums()
    }
    suspend fun refreshAlbumFavorite(collectionKey: String, albumId: Long, isQq: Boolean): Boolean? {
        if (isQq || albumId <= 0L || !cloudEnabled) return null
        val user = account ?: return null
        val generation = cloudGeneration
        return try {
            val subscribed = app.api.albumSubscribed(albumId)
            if (generation == cloudGeneration && account?.userId == user.userId) {
                subscribedAlbumStates = subscribedAlbumStates + (collectionKey to subscribed)
                app.history.setFavoriteAlbum(collectionKey, subscribed)
                subscribed
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    fun toggleAlbumFavorite(
        collection: MusicCollection,
        albumId: Long,
        isQq: Boolean,
        tracks: List<Song> = emptyList(),
        onResult: (Boolean) -> Unit = {},
    ) {
        val key = collection.key
        val target = !isAlbumFavorite(key, albumId, isQq)
        if (!isQq && albumId > 0L && account != null && cloudEnabled) {
            if (!subscribingAlbums.add(key)) return
            val generation = cloudGeneration
            val user = account
            viewModelScope.launch {
                try {
                    app.api.subscribeAlbum(albumId, target)
                    if (generation == cloudGeneration && account?.userId == user?.userId) {
                        subscribedAlbumStates = subscribedAlbumStates + (key to target)
                        app.history.setFavoriteAlbum(key, target)
                        subscribedAlbums = if (target) {
                            (listOf(CatalogAlbum(albumId, collection.title, collection.artwork, artistId = tracks.firstOrNull()?.artistId ?: 0L, artist = tracks.firstOrNull()?.artist.orEmpty())) + subscribedAlbums).distinctBy { it.id }
                        } else {
                            subscribedAlbums.filterNot { it.id == albumId }
                        }
                        onResult(true)
                    } else onResult(false)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { if (generation == cloudGeneration) cloudFailure(e); onResult(false) }
                finally { subscribingAlbums.remove(key) }
            }
            return
        }
        if (isQq && qqAccount != null && cloudEnabled) {
            val remoteId = collectionDestinations.values.firstOrNull { it.collection.key == key }?.cloud?.remoteId
                ?.takeIf(String::isNotBlank)
            val numericId = albumId.takeIf { it > 0L }?.toString()
            val midOrId = if (app.qq.usingCustomEndpoint) remoteId ?: numericId else numericId ?: remoteId
            if (midOrId != null) {
                if (!subscribingAlbums.add(key)) return
                val generation = qqGeneration
                val api = qqApiSnapshot()
                viewModelScope.launch {
                    try {
                        api.subscribeAlbum(midOrId, target)
                        if (generation != qqGeneration) { onResult(false); return@launch }
                        subscribedAlbumStates = subscribedAlbumStates + (key to target)
                        app.history.setFavoriteAlbum(key, target)
                        onResult(true)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        if (generation == qqGeneration) error = tr("qq_request_failed", "QQ音乐请求失败，请检查网络或服务地址")
                        onResult(false)
                    }
                    finally { subscribingAlbums.remove(key) }
                }
                return
            }
        }
        app.history.setFavoriteAlbum(key, target)
        subscribedAlbumStates = subscribedAlbumStates + (key to target)
        onResult(true)
    }
    fun loadMoreArtistAlbums(content: CloudPlaylistContent) {
        if (content.source == PLATFORM_CATALOG) {
            loadCloudSongs(content)
            return
        }
        if (!cloudEnabled || content.albumsLoading || !content.albumsHasMore) return
        val isQq = content.playlist.provider == PROVIDER_QQ
        content.albumsLoading = true; content.albumsFailed = false
        content.albumsJob = viewModelScope.launch {
            try {
                val page = if (isQq) app.qq.artistAlbums(content.remoteId.ifBlank { content.playlist.id.toString() }, content.albumsOffset)
                    else app.api.artistAlbums(content.playlist.id, content.albumsOffset)
                content.albums = applyCachedTracksToAlbums((content.albums + page.items).distinctBy { it.id })
                content.albumsOffset = page.nextOffset; content.albumsHasMore = page.hasMore
                hydrateArtistAlbumTracks(content)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                content.albumsFailed = true
                if (isQq) error = tr("qq_request_failed", "QQ音乐请求失败，请检查网络或服务地址") else cloudFailure(e)
            }
            finally { content.albumsLoading = false }
        }
    }

    private fun applyCachedTracksToAlbums(albums: List<CatalogAlbum>): List<CatalogAlbum> = albums.map { album ->
        if (album.tracks.isEmpty()) {
            albumTracksCache[album.provider to album.id]?.let { tracks ->
                album.copy(tracks = tracks, count = album.count.takeIf { it > 0 } ?: tracks.size)
            } ?: album
        } else {
            album
        }
    }

    private fun applyAlbumTracksBatch(content: CloudPlaylistContent, batch: Map<Long, List<Song>>) {
        if (batch.isEmpty()) return
        fun enrich(albums: List<CatalogAlbum>): List<CatalogAlbum>? {
            var changed = false
            val updated = albums.map { album ->
                val tracks = batch[album.id]
                if (tracks != null && tracks.isNotEmpty() && album.tracks != tracks) {
                    changed = true
                    album.copy(tracks = tracks, count = album.count.takeIf { it > 0 } ?: tracks.size)
                } else {
                    album
                }
            }
            return if (changed) updated else null
        }
        content.catalog?.let { info -> enrich(info.albums)?.let { content.catalog = info.copy(albums = it) } }
        if (content.albums.isNotEmpty()) enrich(content.albums)?.let { content.albums = it }
    }

    private fun hydrateArtistAlbumTracks(content: CloudPlaylistContent) {
        if (!cloudEnabled || content.source != "artist") return
        content.catalog?.let { info ->
            val enriched = applyCachedTracksToAlbums(info.albums)
            if (enriched != info.albums) content.catalog = info.copy(albums = enriched)
        }
        if (content.albums.isNotEmpty()) {
            val enriched = applyCachedTracksToAlbums(content.albums)
            if (enriched != content.albums) content.albums = enriched
        }
        val combined = (content.albums + content.catalog?.albums.orEmpty()).distinctBy { it.id }
        val indexById = combined.withIndex().associate { it.value.id to it.index }
        val pending = combined.filter {
            val key = it.provider to it.id
            it.id > 0L &&
                it.tracks.isEmpty() &&
                !albumTracksCache.containsKey(key) &&
                key !in attemptedAlbumTrackIds
        }
        if (pending.isEmpty()) return
        val prioritized = pending.sortedWith(
            compareBy<CatalogAlbum>(
                { it.count != 0 && it.count !in 1..12 },
                { indexById[it.id] ?: Int.MAX_VALUE },
            )
        ).take(12)
        content.albumTracksJob?.cancel()
        val generation = cloudGeneration
        content.albumTracksJob = viewModelScope.launch {
            for (chunk in prioritized.chunked(4)) {
                ensureActive()
                if (generation != cloudGeneration) return@launch
                val results = chunk.map { album ->
                    async(Dispatchers.IO) {
                        val fetched = try {
                            if (album.provider == PROVIDER_QQ) app.qq.albumTracks(album.remoteId.ifBlank { album.id.toString() })
                            else app.api.albumTracks(album.id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                        album.id to fetched
                    }
                }.awaitAll()
                ensureActive()
                if (generation != cloudGeneration) return@launch
                val batch = mutableMapOf<Long, List<Song>>()
                for ((albumId, tracks) in results) {
                    val key = content.playlist.provider to albumId
                    attemptedAlbumTrackIds.add(key)
                    if (tracks.isNotEmpty()) {
                        albumTracksCache[key] = tracks
                        batch[albumId] = tracks
                    }
                }
                if (batch.isNotEmpty()) {
                    applyAlbumTracksBatch(content, batch)
                }
            }
        }
    }
    fun configureApi(value: String): Boolean = runCatching {
        cloudGeneration++
        cloudJob?.cancel()
        val changed = app.endpoint != NeteaseApi.normalizeEndpoint(value)
        if (changed) clearCloudQueue()
        app.saveEndpoint(value)
        syncSavedAccounts()
        if (changed) { account = null; cloudPlaylists = emptyList() }
        loginMessage = tr("api_saved", "服务地址已保存")
    }.onFailure { loginMessage = tr("invalid_api", "请输入 HTTPS 地址；自建局域网服务可使用 HTTP") }.isSuccess

    private fun cloudAction(block: suspend () -> Unit) {
        cloudJob?.cancel()
        cloudJob = viewModelScope.launch {
            cloudBusy = true
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { cloudFailure(e) }
            finally { cloudBusy = false }
        }
    }
    private fun cloudFailure(e: Exception) {
        if (e is CloudApiException && e.status == 301) {
            cloudGeneration++
            resetCloudPaging()
            app.clearCookie(); syncSavedAccounts(); account = null; cloudPlaylists = emptyList()
        }
        loginTrace("netease", "request_failed", "${e.javaClass.simpleName}" + if (e is CloudApiException) " status=${e.status}" else "")
        val message = when {
            e is CloudApiException && e.status == 301 -> tr("session_expired", "登录已过期，请重新登录")
            e is CloudApiException -> tr("cloud_request_failed", "网易云请求失败") + " (${e.status})"
            else -> tr("cloud_network_error", "连接失败，请检查网络后重试")
        }
        loginMessage = message; error = message
    }
    private fun resetCloudPaging() {
        neteaseCloudUploadJob?.cancel()
        neteaseCloudUploadProgress = null
        cloudDriveArtworkJob?.cancel()
        cloudDriveArtwork = null
        likesJob?.cancel(); subscribedAlbumJob?.cancel()
        cloudHomeJob?.cancel(); cloudChartsJob?.cancel(); cloudHomePlayJob?.cancel(); dailySongsJob?.cancel(); rankPreviewJob?.cancel(); tasteProfileJob?.cancel(); discoverAlbumsJob?.cancel(); leaveHeartbeat()
        dailySongsJob = null; dailySongsUserId = null
        cloudHomeLoadedAtMs = 0L
        cloudRecommendedSinglesCache = emptyList(); cloudRecommendedSinglesUserId = null
        tasteProfile = null; tasteProfileJob = null; tasteProfileKey = null; tasteProfileStoreRevision = -1
        cloudDiscoverAlbumsRefreshing = false
        cloudHomeLoading = false
        cloudChartsLoading = false; cloudChartsFailed = false; cloudChartsHydrated = false
        cloudLikedIds = emptySet(); cloudLikedConfirmed = null; cloudLikesReady = false; observedLikes.clear(); shelfRows.clear(); recentShelves.clear(); clearKugouLiked(); clearQqLiked(); refreshSystemHeart()
        followedArtistStates = emptyMap(); followingArtists.clear()
        cloudHomeItems = emptyList(); cloudDiscoverAlbums = emptyList(); cloudHomeCharts = NeteaseChartCatalog.defaultHomeItems(); cloudChartsByGroup = NeteaseChartCatalog.defaultGroupedItems(); cloudRecommendedPlaylists = emptyList(); cloudFollowedAlbums = emptyList(); cloudRecentSongs = emptyList(); cloudRankPreviewSongs = emptyList(); cloudDailySongs = emptyList(); cloudPublicBanners = emptyList(); cloudHomeFailed = false
        badgeJob?.cancel(); badgeOwner = 0L; checkedAt = 0L; checkingNetease = false
        cloudVipInfo = CloudVipInfo()
        cloudPurchasedAlbumsJob?.cancel(); cloudPurchasedSongsJob?.cancel(); cloudHubExtrasJob?.cancel()
        cloudHubExtrasUserId = null
        cloudPurchasedAlbums = emptyList(); cloudPurchasedAlbumsOffset = 0; cloudPurchasedAlbumsLoading = false; cloudPurchasedAlbumsFailed = false; cloudPurchasedAlbumsHasMore = false; cloudPurchasedAlbumsTotal = 0
        cloudPurchasedSongs = emptyList(); cloudPurchasedSongsOffset = 0; cloudPurchasedSongsLoading = false; cloudPurchasedSongsFailed = false; cloudPurchasedSongsHasMore = false; cloudPurchasedSongsTotal = 0
        cloudFollowsPreview = emptyList(); cloudFollowsTotal = 0
        roamingPreviewSong = null; roamingBatch = emptyList(); roamingRefreshJob?.cancel(); roamingLoadMoreJob?.cancel()
        subscribedAlbums = emptyList(); subscribedAlbumOffset = 0; subscribedAlbumsLoading = false
        subscribedAlbumsHasMore = false; subscribedAlbumsFailed = false
        collectionDestinations.values.forEach {
            it.cloud?.albumsJob?.cancel()
            it.cloud?.albumTracksJob?.cancel()
        }
        albumTracksCache.clear()
        attemptedAlbumTrackIds.clear()
        cloudPlaylistJob?.cancel()
        cloudContents.values.forEach { it.job?.cancel() }
        val cloudIds = collectionDestinations.filterValues { it.cloud != null }.keys.toList()
        cloudIds.forEach { collectionDestinations[it]?.cloud?.job?.cancel(); collectionDestinations.remove(it) }
        cloudCollection?.job?.cancel()
        cloudQueue?.job?.cancel()
        cloudQueue = null; cloudCollection = null; cloudContents.clear(); radios.clear(); measuredPlaylists.clear()
        cloudPlaylistOffset = 0; cloudPlaylistsLoading = false
        cloudPlaylistRetryReset = false; cloudPlaylistRetryRefresh = false
        cloudPlaylistsFailed = false; cloudPlaylistsHasMore = false
        val previous = collectionDestinations.maxByOrNull { it.key }?.value
        collection = previous?.collection; cloudCollection = previous?.cloud; activeCollectionId = previous?.id ?: 0L
    }
    private fun syncSavedAccounts() {
        savedAccounts = app.savedAccounts()
    }
    private fun restoreAccount() {
        syncSavedAccounts()
        syncSavedQqAccounts()
        if (!cloudEnabled) return
        app.activeStoredAccount()?.let { account = it.toAccount() }
        if (app.cookie.isNotBlank()) cloudAction {
            val generation = cloudGeneration
            loginTrace("netease", "restore_start")
            val user = retryLoginRead { app.api.account() }
            currentCoroutineContext().ensureActive()
            if (generation != cloudGeneration) return@cloudAction
            app.saveAccountSession(user, app.cookie)
            syncSavedAccounts()
            account = user
            loginTrace("netease", "restore_success", "uid=${user.userId}")
            loadCloudPlaylists(reset = true)
        }
        qqAccount = app.savedQqAccount()
        if (app.qqCookie.isNotBlank() || (app.qqEndpoint.isNotBlank() && app.qqUin.isNotBlank())) {
            validateQqAccount()
        }
    }
    fun refreshCloud(withQq:Boolean=true) {
        if (!cloudEnabled) return
        loadCloudPlaylists(reset = true, refresh = true); if(withQq) refreshQqLists(force=true)
    }
    private fun applyToplistMeta(
        specs: List<NeteaseChartSpec>,
        metaMap: Map<Long, NeteaseToplistMeta>,
        existing: Map<String, NeteaseChartItem> = emptyMap(),
    ): List<NeteaseChartItem> = specs.map { spec ->
        val key = "${spec.group.name}:${spec.source.name}:${spec.id}"
        val prev = existing[key]
        if (spec.source == NeteaseChartSource.PLAYLIST) {
            val meta = metaMap[spec.id]
            NeteaseChartItem(
                spec = spec,
                artwork = meta?.artwork?.takeIf { it.isNotBlank() } ?: prev?.artwork.orEmpty(),
                topSongArtwork = meta?.topSongArtwork?.takeIf { it.isNotBlank() } ?: prev?.topSongArtwork.orEmpty(),
                updateFrequency = meta?.updateFrequency?.takeIf { it.isNotBlank() }
                    ?: prev?.updateFrequency?.takeIf { it.isNotBlank() }
                    ?: spec.defaultFrequency,
                tracks = meta?.tracks?.takeIf { it.isNotEmpty() } ?: prev?.tracks.orEmpty(),
            )
        } else {
            prev ?: NeteaseChartItem(spec)
        }
    }

    private suspend fun fetchCloudTasteProfile(forceRefresh: Boolean = false): NeteaseTasteProfile? {
        val user = account ?: return null
        if (!cloudEnabled) return null
        val generation = cloudGeneration
        val key = generation to user.userId
        val storeRev = app.neteaseListenStore.revision
        val staleByRevision = tasteProfileStoreRevision != storeRev
        val cached = tasteProfile?.takeIf {
            !forceRefresh && !staleByRevision && tasteProfileKey == key &&
                System.currentTimeMillis() - it.loadedAtMs < 120_000L
        }
        if (cached != null) return cached
        val inFlight = if (!forceRefresh && !staleByRevision && tasteProfileKey == key) {
            tasteProfileJob?.takeIf { it.isActive }
        } else null
        if (inFlight != null) return inFlight.await()
        tasteProfileKey = key
        tasteProfileStoreRevision = storeRev
        val likedSnapshot = if (cloudLikesReady) cloudLikedIds else null
        val likedPid = cloudPlaylists.firstOrNull { it.specialType == 5 && it.creatorId == user.userId }?.id
        val recentSnapshot = if (!forceRefresh && !staleByRevision) cloudRecentSongs.takeIf { it.isNotEmpty() } else null
        val job = viewModelScope.async {
            cloudSection {
                NeteaseHomeRecommendations.loadTasteProfile(
                    api = app.api,
                    store = app.neteaseListenStore,
                    userId = user.userId,
                    cachedLikedIds = likedSnapshot,
                    cachedLikedPlaylistId = likedPid,
                    cachedRecentSongs = recentSnapshot,
                )
            }
        }
        tasteProfileJob = job
        val profile = job.await()
        if (generation == cloudGeneration && account?.userId == user.userId && profile != null) {
            tasteProfile = profile
        }
        return profile
    }

    suspend fun loadCloudRecommendedSingles(refresh: Boolean, previousKeys: Set<String> = emptySet()): List<Song> {
        if (!cloudEnabled) return emptyList()
        val user = account
        if (!refresh && cloudRecommendedSinglesUserId == user?.userId && cloudRecommendedSinglesCache.isNotEmpty()) {
            return cloudRecommendedSinglesCache
        }
        val profile = if (user != null) fetchCloudTasteProfile(forceRefresh = false) else null
        return NeteaseHomeRecommendations.loadRecommendedSingles(
            api = app.api,
            profile = profile,
            targetCount = 25,
            refresh = refresh,
            previousKeys = previousKeys,
            fallbackPlaylists = cloudRecommendedPlaylists.filter { it.section == "recommended" },
            dailySongsProvider = { force -> fetchCloudDailySongs(force) },
        ).also { loaded ->
            if (loaded.isNotEmpty()) {
                cloudRecommendedSinglesUserId = user?.userId
                cloudRecommendedSinglesCache = loaded
            }
        }
    }

    fun refreshCloudDiscoverAlbums() {
        if (!cloudEnabled || cloudDiscoverAlbumsRefreshing) return
        val user = account
        val generation = cloudGeneration
        val previousIds = cloudDiscoverAlbums.mapTo(hashSetOf()) { it.id }
        val homeAlbumItems = cloudHomeItems.filter { it.kind == "album" }
        cloudDiscoverAlbumsRefreshing = true
        discoverAlbumsJob?.cancel()
        discoverAlbumsJob = viewModelScope.launch {
            try {
                val profile = if (user != null) fetchCloudTasteProfile(forceRefresh = false) else null
                val albums = cloudSection {
                    NeteaseHomeRecommendations.loadDiscoverAlbums(
                        api = app.api,
                        profile = profile,
                        limit = 16,
                        refresh = true,
                        previousIds = previousIds,
                        homeAlbumItems = homeAlbumItems,
                    )
                }.orEmpty()
                ensureActive()
                if (generation == cloudGeneration && account?.userId == user?.userId && albums.isNotEmpty()) {
                    cloudDiscoverAlbums = albums
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (generation == cloudGeneration && isActive) {
                    cloudDiscoverAlbumsRefreshing = false
                }
            }
        }
    }

    fun refreshCloudHome(force: Boolean = false) {
        if (!cloudEnabled) return
        val user = account
        if (cloudHomeLoading && cloudHomeUserId == user?.userId) return
        if (!force && cloudHomeUserId == user?.userId &&
            (cloudHomeItems.isNotEmpty() || cloudRecommendedPlaylists.isNotEmpty()) &&
            System.currentTimeMillis() - cloudHomeLoadedAtMs < 10 * 60 * 1000L
        ) {
            return
        }
        cloudHomeUserId = user?.userId
        cloudHomeLoading = true; cloudHomeFailed = false
        val generation = cloudGeneration
        cloudHomeJob?.cancel()
        cloudHomeJob = viewModelScope.launch {
            try {
                if (force) withContext(Dispatchers.IO) { app.api.invalidateHomeCaches() }
                val home = async { cloudSection { app.api.homeItems() } }
                val recommended = async { cloudSection { app.api.recommendedPlaylists(personalized = user != null) } }
                val daily = async { if (user != null) fetchCloudDailySongs() else emptyList() }
                val followed = async { if (user != null) cloudSection { app.api.followedArtistAlbums() } else null }
                val banners = async { cloudSection { app.api.publicBanners() } }
                val toplistMetaDeferred = async { cloudSection { app.api.toplistMetaMap() } }
                val tasteProfileDeferred = async { if (user != null) fetchCloudTasteProfile() else null }
                val homeItems = home.await()
                val homeAlbumItems = homeItems.orEmpty().filter { it.kind == "album" }
                val profile = tasteProfileDeferred.await()
                val discoveredAlbums = cloudSection {
                    NeteaseHomeRecommendations.loadDiscoverAlbums(
                        api = app.api,
                        profile = profile,
                        limit = 16,
                        refresh = false,
                        homeAlbumItems = homeAlbumItems,
                    )
                }
                val recommendations = recommended.await()
                daily.await()
                val recentTracks = profile?.recentSongs
                val toplistMeta = toplistMetaDeferred.await().orEmpty()
                ensureActive()
                if (generation == cloudGeneration && account?.userId == user?.userId) {
                    cloudHomeItems = homeItems.orEmpty()
                    if (!discoveredAlbums.isNullOrEmpty()) cloudDiscoverAlbums = discoveredAlbums
                    if (toplistMeta.isNotEmpty()) {
                        val existingHome = cloudHomeCharts.associateBy { it.stableKey }
                        val existingAll = cloudChartsByGroup.values.flatten().associateBy { it.stableKey }
                        cloudHomeCharts = applyToplistMeta(NeteaseChartCatalog.homeSpecs, toplistMeta, existingHome)
                        cloudChartsByGroup = NeteaseChartCatalog.specsByGroup.mapValues { (_, specs) ->
                            applyToplistMeta(specs, toplistMeta, existingAll)
                        }
                    }
                    val playlists = (recommendations.orEmpty() + homeItems.orEmpty().filter { it.kind == "playlist" })
                        .sortedBy { it.section == "recommended" }.distinctBy { it.id }
                    cloudRecommendedPlaylists = playlists
                    if (user == null) cloudRecentSongs = emptyList()
                    else recentTracks?.let { cloudRecentSongs = it }
                    cloudPublicBanners = banners.await()
                        .orEmpty()
                    cloudFollowedAlbums = followed.await().orEmpty()
                    cloudHomeFailed = homeItems == null && recommendations == null && discoveredAlbums.isNullOrEmpty() && toplistMeta.isEmpty()
                    if (!cloudHomeFailed) cloudHomeLoadedAtMs = System.currentTimeMillis()
                    val covers = playlists.filter { it.section == "radar" }.take(6).map { radar ->
                        async { radar.id to cloudSection { app.api.playlistSongs(radar.id, limit = 1).items.firstOrNull()?.artwork } }
                    }.awaitAll().toMap()
                    val homeChartPreviews = cloudHomeCharts.filter { it.tracks.isEmpty() }.map { chart ->
                        async {
                            chart.spec.id to cloudSection {
                                app.api.playlistSongs(chart.spec.id, limit = 3).items
                            }
                        }
                    }.awaitAll().toMap()
                    ensureActive()
                    cloudRecommendedPlaylists = playlists.map { item ->
                        covers[item.id]?.takeIf(String::isNotBlank)?.let { item.copy(artwork = it) } ?: item
                    }
                    if (homeChartPreviews.isNotEmpty()) {
                        cloudHomeCharts = cloudHomeCharts.map { chart ->
                            val previewSongs = homeChartPreviews[chart.spec.id].orEmpty()
                            if (previewSongs.isEmpty()) chart
                            else chart.copy(
                                artwork = chart.artwork.ifBlank { previewSongs.firstOrNull()?.artwork.orEmpty() },
                                tracks = previewSongs.take(3).map { NeteaseChartTrackPreview(it.title, it.artist) },
                            )
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (generation == cloudGeneration) cloudHomeFailed = true }
            finally { if (generation == cloudGeneration && isActive) cloudHomeLoading = false }
        }
    }

    fun refreshCloudCharts(force: Boolean = false) {
        if (!cloudEnabled) return
        if (cloudChartsLoading && !force) return
        if (!force && cloudChartsHydrated && cloudChartsByGroup.values.flatten().any { it.artwork.isNotBlank() }) return
        val generation = cloudGeneration
        cloudChartsLoading = true
        cloudChartsFailed = false
        cloudChartsJob?.cancel()
        cloudChartsJob = viewModelScope.launch {
            try {
                val meta = cloudSection { app.api.toplistMetaMap(refresh = force) }.orEmpty()
                ensureActive()
                if (generation != cloudGeneration) return@launch
                if (meta.isNotEmpty()) {
                    val existingAll = cloudChartsByGroup.values.flatten().associateBy { it.stableKey }
                    val existingHome = cloudHomeCharts.associateBy { it.stableKey }
                    cloudChartsByGroup = NeteaseChartCatalog.specsByGroup.mapValues { (_, specs) ->
                        applyToplistMeta(specs, meta, existingAll)
                    }
                    cloudHomeCharts = applyToplistMeta(NeteaseChartCatalog.homeSpecs, meta, existingHome)
                }
                val styleHydration = NeteaseChartCatalog.styleSpecs.map { spec ->
                    async {
                        spec.id to cloudSection { app.api.styleChartSongs(spec.id, cursor = 0, size = 3, refresh = force).items }
                    }
                }.awaitAll().toMap()
                ensureActive()
                if (generation != cloudGeneration) return@launch
                val currentById = cloudChartsByGroup.values.flatten().associateBy { it.spec.id }
                val playlistsNeedingTopSong = NeteaseChartCatalog.topSongCoverPlaylistSpecs.filter { spec ->
                    force || currentById[spec.id]?.let { it.topSongArtwork.isBlank() || it.tracks.isEmpty() } != false
                }
                val playlistTopSongHydration = playlistsNeedingTopSong.map { spec ->
                    async {
                        spec.id to cloudSection { app.api.playlistSongs(spec.id, offset = 0, limit = 1, refresh = force).items.firstOrNull() }
                    }
                }.awaitAll().toMap()
                ensureActive()
                if (generation != cloudGeneration) return@launch
                cloudChartsByGroup = cloudChartsByGroup.mapValues { (_, list) ->
                    list.map { item ->
                        when (item.spec.source) {
                            NeteaseChartSource.STYLE_TAG -> {
                                val songs = styleHydration[item.spec.id].orEmpty()
                                if (songs.isEmpty()) item
                                else {
                                    val cover = songs.firstOrNull { it.artwork.isNotBlank() }?.artwork
                                        ?.replaceFirst("http://", "https://")
                                        ?: item.artwork
                                    item.copy(
                                        artwork = cover,
                                        topSongArtwork = cover,
                                        tracks = songs.take(3).map { NeteaseChartTrackPreview(it.title, it.artist) },
                                    )
                                }
                            }
                            NeteaseChartSource.PLAYLIST -> {
                                val topSong = playlistTopSongHydration[item.spec.id]
                                if (topSong == null) item
                                else {
                                    val topCover = topSong.artwork.replaceFirst("http://", "https://")
                                    item.copy(
                                        topSongArtwork = topCover.ifBlank { item.topSongArtwork },
                                        tracks = if (item.tracks.isNotEmpty()) item.tracks else listOf(NeteaseChartTrackPreview(topSong.title, topSong.artist)),
                                    )
                                }
                            }
                        }
                    }
                }
                val anyHydrated = meta.isNotEmpty() || styleHydration.values.any { !it.isNullOrEmpty() } || playlistTopSongHydration.values.any { it != null }
                cloudChartsHydrated = anyHydrated
                cloudChartsFailed = !anyHydrated
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == cloudGeneration) cloudChartsFailed = true
            } finally {
                if (generation == cloudGeneration && isActive) cloudChartsLoading = false
            }
        }
    }
    suspend fun fetchCloudDailySongs(refresh: Boolean = false): List<Song> {
        val user = account ?: return emptyList()
        if (!cloudEnabled) return emptyList()
        if (!refresh && dailySongsUserId == user.userId && cloudDailySongs.isNotEmpty()) return cloudDailySongs
        val inFlight = if (!refresh && dailySongsUserId == user.userId) dailySongsJob?.takeIf { it.isActive } else null
        if (inFlight != null) return inFlight.await().orEmpty()
        val generation = cloudGeneration
        dailySongsUserId = user.userId
        val job = viewModelScope.async { cloudSection { app.api.dailySongs(refresh) } }
        dailySongsJob = job
        val tracks = job.await()
        if (generation == cloudGeneration && account?.userId == user.userId && tracks != null) {
            cloudDailySongs = tracks
        }
        return tracks.orEmpty()
    }
    fun refreshListeningRankPreview() {
        val user = account ?: return
        if (!cloudEnabled || cloudRankPreviewSongs.isNotEmpty() || rankPreviewJob?.isActive == true) return
        val generation = cloudGeneration
        rankPreviewJob = viewModelScope.launch {
            val tracks = cloudSection { app.api.listeningRank(user.userId) }
            ensureActive()
            if (generation == cloudGeneration && tracks != null) cloudRankPreviewSongs = tracks
        }
    }
    private fun refreshCloudDriveArtwork(force: Boolean) {
        val user = account ?: return
        if (!cloudEnabled || !force && (cloudDriveArtwork != null || cloudDriveArtworkJob?.isActive == true)) return
        val generation = cloudGeneration
        cloudDriveArtworkJob?.cancel()
        cloudDriveArtworkJob = viewModelScope.launch {
            val page = cloudSection { app.api.cloudDriveSongs(offset = 0, limit = 1) } ?: return@launch
            ensureActive()
            val song = page.items.firstOrNull()
            val artwork = song?.artwork?.takeUnless { it.isBlank() || it == "null" }
                ?: song?.let { cloudSection { app.api.songDetail(it.id) }?.artwork }
            ensureActive()
            if (generation == cloudGeneration && account?.userId == user.userId) {
                cloudDriveArtwork = artwork?.takeUnless { it == "null" }.orEmpty()
            }
        }
    }
    private var badgeJob: Job? = null
    private var badgeOwner = 0L
    private var checkedAt = 0L
    var checkingNetease by mutableStateOf(false); private set
    fun refreshNeteaseBadge(force: Boolean = false) {
        val uid = account?.userId ?: return
        if (!cloudEnabled || uid <= 0L) return
        val generation = cloudGeneration
        val same = badgeOwner == uid
        if (same && badgeJob?.isActive == true) return
        val ttl = if (cloudVipInfo.label.isBlank()) 15000L else 300000L
        if (!force && same && android.os.SystemClock.elapsedRealtime() - checkedAt < ttl) return
        badgeJob?.cancel()
        if (!same) cloudVipInfo = CloudVipInfo()
        badgeOwner = uid
        checkingNetease = true
        badgeJob = viewModelScope.launch {
            try {
                val result = kotlinx.coroutines.withTimeoutOrNull(18000L) {
                    cloudSection { app.api.vipInfo(uid, refresh = force || same) }
                }
                ensureActive()
                if (account?.userId != uid || generation != cloudGeneration || !cloudEnabled) return@launch
                checkedAt = android.os.SystemClock.elapsedRealtime()
                cloudVipInfo = result ?: CloudVipInfo()
            } finally {
                if (badgeOwner == uid && generation == cloudGeneration) checkingNetease = false
            }
        }
    }

    fun refreshCloudHubExtras(force: Boolean = false) {
        val user = account ?: return
        if (!cloudEnabled) return
        refreshNeteaseBadge(force)
        refreshCloudDriveArtwork(force)
        if (!force && cloudHubExtrasUserId == user.userId && cloudHubExtrasJob?.isActive == true) return
        if (!force && cloudHubExtrasUserId == user.userId && (cloudVipInfo.label.isNotEmpty() || cloudRecentSongs.isNotEmpty())) return
        val generation = cloudGeneration
        cloudHubExtrasUserId = user.userId
        cloudHubExtrasJob?.cancel()
        cloudHubExtrasJob = viewModelScope.launch {

            val recentDeferred = async {
                if (!force && cloudRecentSongs.isNotEmpty()) cloudRecentSongs
                else cloudSection { app.api.recentSongs(limit = 100) }
            }
            val rankDeferred = async {
                if (!force && cloudRankPreviewSongs.isNotEmpty()) cloudRankPreviewSongs
                else cloudSection { app.api.listeningRank(user.userId) }
            }
            val followsDeferred = async {
                if (!force && cloudFollowsPreview.isNotEmpty()) null
                else cloudSection { app.api.follows(user.userId, offset = 0, limit = 10) }
            }
            val albumsDeferred = async {
                if (!force && cloudPurchasedAlbums.isNotEmpty()) null
                else cloudSection { app.api.purchasedAlbums(offset = 0, limit = 30, refresh = force) }
            }
            val songsDeferred = async {
                if (!force && cloudPurchasedSongs.isNotEmpty()) null
                else cloudSection { app.api.purchasedSongs(offset = 0, limit = 30, refresh = force) }
            }

            ensureActive()
            if (generation != cloudGeneration || account?.userId != user.userId) return@launch

            val recent = recentDeferred.await()
            val rank = rankDeferred.await()
            val follows = followsDeferred.await()
            val boughtAlbums = albumsDeferred.await()
            val boughtSongs = songsDeferred.await()
            ensureActive()
            if (generation != cloudGeneration || account?.userId != user.userId) return@launch
            if (recent != null) cloudRecentSongs = recent
            if (rank != null) cloudRankPreviewSongs = rank
            if (follows != null) {
                cloudFollowsPreview = follows.items
                cloudFollowsTotal = follows.total ?: follows.items.size
            }
            if (boughtAlbums != null) {
                cloudPurchasedAlbums = boughtAlbums.items
                cloudPurchasedAlbumsOffset = boughtAlbums.nextOffset
                cloudPurchasedAlbumsHasMore = boughtAlbums.hasMore
                cloudPurchasedAlbumsTotal = boughtAlbums.total ?: boughtAlbums.items.size
                cloudPurchasedAlbumsFailed = false
            }
            if (boughtSongs != null) {
                cloudPurchasedSongs = boughtSongs.items
                cloudPurchasedSongsOffset = boughtSongs.nextOffset
                cloudPurchasedSongsHasMore = boughtSongs.hasMore
                cloudPurchasedSongsTotal = boughtSongs.total ?: boughtSongs.items.size
                cloudPurchasedSongsFailed = false
            }
        }
    }
    fun refreshCloudPurchased(force: Boolean = true) {
        loadCloudPurchasedAlbums(reset = true, refresh = force)
        loadCloudPurchasedSongs(reset = true, refresh = force)
    }
    fun loadMoreCloudPurchasedAlbums() = loadCloudPurchasedAlbums(reset = false, refresh = false)
    fun loadMoreCloudPurchasedSongs() = loadCloudPurchasedSongs(reset = false, refresh = false)
    private fun loadCloudPurchasedAlbums(reset: Boolean, refresh: Boolean) {
        val user = account ?: return
        if (!cloudEnabled || cloudPurchasedAlbumsLoading || (!reset && !cloudPurchasedAlbumsHasMore)) return
        val generation = cloudGeneration
        val offset = if (reset) 0 else cloudPurchasedAlbumsOffset
        cloudPurchasedAlbumsLoading = true
        cloudPurchasedAlbumsFailed = false
        cloudPurchasedAlbumsJob?.cancel()
        cloudPurchasedAlbumsJob = viewModelScope.launch {
            try {
                val page = app.api.purchasedAlbums(offset = offset, limit = 30, refresh = refresh)
                ensureActive()
                if (generation != cloudGeneration || account?.userId != user.userId) return@launch
                cloudPurchasedAlbums = if (reset) page.items else (cloudPurchasedAlbums + page.items).distinctBy { it.id }
                cloudPurchasedAlbumsOffset = page.nextOffset
                cloudPurchasedAlbumsHasMore = page.hasMore
                cloudPurchasedAlbumsTotal = page.total ?: cloudPurchasedAlbums.size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == cloudGeneration) cloudPurchasedAlbumsFailed = true
            } finally {
                if (generation == cloudGeneration) cloudPurchasedAlbumsLoading = false
            }
        }
    }
    private fun loadCloudPurchasedSongs(reset: Boolean, refresh: Boolean) {
        val user = account ?: return
        if (!cloudEnabled || cloudPurchasedSongsLoading || (!reset && !cloudPurchasedSongsHasMore)) return
        val generation = cloudGeneration
        val offset = if (reset) 0 else cloudPurchasedSongsOffset
        cloudPurchasedSongsLoading = true
        cloudPurchasedSongsFailed = false
        cloudPurchasedSongsJob?.cancel()
        cloudPurchasedSongsJob = viewModelScope.launch {
            try {
                val page = app.api.purchasedSongs(offset = offset, limit = 30, refresh = refresh)
                ensureActive()
                if (generation != cloudGeneration || account?.userId != user.userId) return@launch
                cloudPurchasedSongs = if (reset) page.items else (cloudPurchasedSongs + page.items).distinctBy { it.id }
                cloudPurchasedSongsOffset = page.nextOffset
                cloudPurchasedSongsHasMore = page.hasMore
                cloudPurchasedSongsTotal = page.total ?: cloudPurchasedSongs.size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == cloudGeneration) cloudPurchasedSongsFailed = true
            } finally {
                if (generation == cloudGeneration) cloudPurchasedSongsLoading = false
            }
        }
    }
    suspend fun loadNeteaseListenReport(period: ListenReportPeriod, periodOffset: Int = 0): NeteaseListenReportData? {
        val user = account ?: return null
        if (!cloudEnabled) return null
        return NeteaseListenReportBuilder.load(app.api, app.neteaseListenStore, user.userId, period, periodOffset)
    }
    private fun refreshCloudExtras() {
        refreshKugouLiked(force = true)
        refreshQqLiked(force = true)
        val user = account ?: return
        val generation = cloudGeneration
        likesJob?.cancel()
        likesJob = viewModelScope.launch {
            try { val ids = app.api.likedSongIds(user.userId)
                if (generation == cloudGeneration && account?.userId == user.userId) { cloudLikedIds = ids; cloudLikedConfirmed = ids; cloudLikesReady = true; refreshSystemHeart() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { if (generation == cloudGeneration) cloudFailure(e) }
        }
        loadMoreSubscribedAlbums(reset = true)
    }
    fun loadMoreCloudPlaylists() {
        loadCloudPlaylists(reset = cloudPlaylistsFailed && cloudPlaylistRetryReset,
            refresh = cloudPlaylistsFailed && cloudPlaylistRetryRefresh)
    }
    fun forgetCloudMetadataCache(categories: Set<CloudCacheCategory>) {
        if (CloudCacheCategory.METADATA in categories) {
            cloudContents.clear()
            cloudHomeLoadedAtMs = 0L
            cloudRecommendedSinglesCache = emptyList()
            lyricRepository.clear()
        }
    }
    private fun loadCloudPlaylists(reset: Boolean = false, refresh: Boolean = false) {
        val user = account ?: return
        if (!cloudEnabled || cloudPlaylistsLoading || !reset && !cloudPlaylistsHasMore) return
        if (reset) refreshCloudExtras()
        val generation = cloudGeneration
        val offset = if (reset) 0 else cloudPlaylistOffset
        cloudPlaylistRetryReset = reset; cloudPlaylistRetryRefresh = refresh
        cloudPlaylistsLoading = true; cloudPlaylistsFailed = false
        cloudPlaylistJob = viewModelScope.launch {
            try {
                val page = app.api.playlists(user.userId, offset, refresh = refresh)
                ensureActive()
                if (generation != cloudGeneration || account?.userId != user.userId) return@launch
                cloudPlaylists = ((if (reset) emptyList() else cloudPlaylists) + page.items).distinctBy { it.id }.sortedByDescending { it.specialType == 5 && it.creatorId == user.userId }
                cloudPlaylistOffset = page.nextOffset; cloudPlaylistsHasMore = page.hasMore
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == cloudGeneration) { cloudPlaylistsFailed = true; cloudFailure(e) }
            }
            finally { if (generation == cloudGeneration) cloudPlaylistsLoading = false }
        }
    }
    fun sendCaptcha(phone: String, country: String) {
        if (smsRemaining > 0 || phone.isBlank() || country.isBlank()) return
        loginTrace("netease", "captcha_request", "phone_len=${phone.trim().length}")
        cloudAction {
            app.api.sendCaptcha(phone.trim(), country.trim().removePrefix("+"))
            loginTrace("netease", "captcha_sent")
            loginMessage = tr("captcha_sent", "验证码已发送")
            viewModelScope.launch { smsRemaining = 60; while (smsRemaining > 0) { delay(1000); smsRemaining-- } }
        }
    }
    fun login(phone: String, country: String, captcha: String, onSuccess: () -> Unit = {}) = cloudAction {
        val generation = cloudGeneration
        loginTrace("netease", "phone_start", "phone_len=${phone.trim().length}")
        val (cookie, user) = try {
            app.api.login(phone.trim(), country.trim().removePrefix("+"), captcha.trim())
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            loginTrace("netease", "verify_failed", "${e.javaClass.simpleName}" + if (e is CloudApiException) " status=${e.status}" else "")
            // 登录失败不应清掉设备上已保存的旧账号。
            val message = when {
                e is CloudApiException && e.status == 301 -> tr("session_expired", "登录已过期，请重新登录")
                e is CloudApiException -> tr("cloud_request_failed", "网易云请求失败") + " (${e.status})"
                else -> tr("cloud_network_error", "连接失败，请检查网络后重试")
            }
            loginMessage = message; error = message
            return@cloudAction
        }
        currentCoroutineContext().ensureActive()
        if (generation != cloudGeneration) return@cloudAction
        val previousUserId = account?.userId
        if (previousUserId != null && previousUserId != user.userId) clearCloudQueue() else resetCloudPaging()
        cloudPlaylists = emptyList()
        app.saveAccountSession(user, cookie)
        syncSavedAccounts()
        account = user
        loginMessage = tr("login_success", "登录成功")
        loginTrace("netease", "success", "uid=${user.userId}")
        loadCloudPlaylists(reset = true)
        if (settings.value.homeContent == "netease") refreshCloudHome()
        onSuccess()
    }
    fun completeOfficialLogin(sessionCookie: String, onSuccess: () -> Unit = {}) {
        AppJournal.activity("ACCOUNT_LOGIN", "netease")
        loginTrace("netease", "complete_start", "cookie=${sessionCookie.isNotBlank()}")
        if (cloudBusy) { loginTrace("netease", "skip", "busy"); return }
        if (app.endpoint.isNotBlank()) {
            loginTrace("netease", "skip", "custom_endpoint")
            loginMessage = "当前使用自建服务地址，请先切换为网易云官方连接后再登录"
            return
        }
        if (sessionCookie.isBlank()) {
            loginTrace("netease", "verify_failed", "empty_cookie")
            loginMessage = tr("official_login_failed", "登录验证失败，请重试")
            return
        }
        cloudAction {
            val generation = cloudGeneration
            loginTrace("netease", "verify_start")
            val user = try {
                withContext(Dispatchers.IO) { retryLoginRead { NeteaseApi({ "" }, { sessionCookie }).account() } }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                loginTrace("netease", "verify_failed", "${e.javaClass.simpleName}" + if (e is CloudApiException) " status=${e.status}" else "")
                // 新登录授权验证失败时保留原账号，不触发 cloudFailure 的会话清理。
                loginMessage = if (e is CloudApiException && e.status == 301) tr("session_expired", "登录已过期，请重新登录")
                else tr("official_login_failed", "登录验证失败，请重试")
                return@cloudAction
            }
            currentCoroutineContext().ensureActive()
            if (generation != cloudGeneration) return@cloudAction
            val previousUserId = account?.userId
            if (previousUserId != null && previousUserId != user.userId) clearCloudQueue() else resetCloudPaging()
            cloudPlaylists = emptyList()
            app.saveAccountSession(user, sessionCookie.trim())
            syncSavedAccounts()
            account = user
            loginMessage = tr("login_success", "登录成功")
            loginTrace("netease", "success", "uid=${user.userId}")
            loadCloudPlaylists(reset = true)
            if (settings.value.homeContent == "netease") refreshCloudHome()
            onSuccess()
        }
    }
    fun switchCloudAccount(userId: Long) {
        if (account?.userId == userId && app.cookie.isNotBlank()) return
        cloudGeneration++
        cloudJob?.cancel()
        clearCloudQueue()
        val selected = app.switchAccount(userId)
        syncSavedAccounts()
        cloudPlaylists = emptyList()
        account = selected?.toAccount()
        if (selected == null) return
        loadCloudPlaylists(reset = true)
        if (settings.value.homeContent == "netease") refreshCloudHome()
        cloudAction {
            val generation = cloudGeneration
            val refreshed = app.api.account()
            currentCoroutineContext().ensureActive()
            if (generation == cloudGeneration && refreshed.userId == userId) {
                app.saveAccountSession(refreshed, app.cookie)
                syncSavedAccounts()
                account = refreshed
            }
        }
    }
    fun deleteCloudAccount(userId: Long) {
        val wasActive = account?.userId == userId || app.activeStoredAccount()?.userId == userId
        val nextActive = app.removeAccount(userId)
        syncSavedAccounts()
        if (wasActive) {
            cloudGeneration++
            cloudJob?.cancel()
            clearCloudQueue()
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            cloudPlaylists = emptyList()
            cloudBusy = false
            account = nextActive?.toAccount()
            if (nextActive != null) {
                loadCloudPlaylists(reset = true)
                if (settings.value.homeContent == "netease") refreshCloudHome()
            } else {
                loginMessage = tr("logged_out", "已退出登录")
            }
        }
    }
    fun useOfficialService() {
        AppJournal.activity("ACCOUNT_MODE", "netease_official")
        cloudGeneration++
        cloudJob?.cancel()
        clearCloudQueue()
        app.useOfficialService()
        syncSavedAccounts()
        account = null; cloudPlaylists = emptyList(); cloudBusy = false; loginMessage = ""
    }
    fun logout() {
        AppJournal.activity("ACCOUNT_LOGOUT", "netease")
        cloudGeneration++
        cloudJob?.cancel()
        clearCloudQueue()
        app.clearCookie()
        syncSavedAccounts()
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        account = null
        cloudPlaylists = emptyList()
        cloudBusy = false
        loginMessage = tr("logged_out", "已退出登录")
    }
    private fun clearCloudQueue() {
        resetCloudPaging()
        controller?.let { player ->
            if (player.currentMediaItem?.mediaId?.startsWith("cloud:") == true) player.pause()
            for (index in player.mediaItemCount - 1 downTo 0) {
                if (player.getMediaItemAt(index).mediaId.startsWith("cloud:")) player.removeMediaItem(index)
            }
        }
    }
    override fun onCleared() {
        if(history.mediaOwner?.get()===this) history.mediaOwner=null
        downloadsPreferences.unregisterOnSharedPreferenceChangeListener(downloadsListener)
        app.contentResolver.unregisterContentObserver(observer)
        controller?.removeListener(listener)
        MediaController.releaseFuture(future)
        super.onCleared()
    }
}

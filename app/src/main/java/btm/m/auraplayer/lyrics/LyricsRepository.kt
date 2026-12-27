// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.data.isQq
import btm.m.auraplayer.data.KG
import btm.m.auraplayer.data.KG_APP
import btm.m.auraplayer.data.KW
import btm.m.auraplayer.data.workshopPluginId
import btm.m.auraplayer.playback.LyricTranslationSource
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.io.File

// Use only files with the same basename. A broken or inaccessible higher-priority
// sidecar must not prevent a usable LRC from being tried.
internal fun sidecarLines(audio: File): List<LyricLine> {
    val limit = 1024 * 1024
    for (ext in listOf("ttml", "TTML", "yrc", "YRC", "lrc", "LRC")) {
        try {
            val file = File(audio.parentFile, audio.nameWithoutExtension + "." + ext)
            if (!file.isFile || !file.canRead() || file.length() !in 1L..limit.toLong()) continue
            val bytes = file.inputStream().use { it.readNBytes(limit + 1) }
            if (bytes.size !in 2..limit) continue
            val bom = ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
            val text = if (bom == 0xfeff || bom == 0xfffe) String(bytes, Charsets.UTF_16)
            else try {
                bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            } catch (_: java.nio.charset.CharacterCodingException) {
                if (!ext.equals("lrc", true)) continue
                String(bytes, charset("GB18030"))
            }
            if (text.isBlank() || '\u0000' in text || '\uFFFD' in text) continue
            val parsed = LyricParse.splitInlineTranslations(LyricParse.parse(text))
            if (parsed.isNotEmpty()) return parsed
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { continue }
    }
    return emptyList()
}

// QqMusicApi substitutes a positive MID hash when the response omits songid.
// Such hashes must never be treated as real lyric IDs.
internal fun qqLyricId(song: Song): String? {
    if (!song.isQq || song.id <= 0 || !song.uri.startsWith("aura://qqmusic/")) return null
    val mid = song.uri.substringBefore('?').substringBefore('#').removePrefix("aura://qqmusic/")
    if (mid.isBlank() || '/' in mid || song.id == (mid.hashCode().toLong() and 0x7fffffffL)) return null
    return song.id.toString()
}

// Do not strip Live/remix/version labels. These can have entirely different timestamps.
internal fun lyricFallback(song: Song): Song? {
    val track = if (song.cloud) song else {
        // Use an already displayed artist - title, not a private filename/path.
        val parts = song.title.split(" - ",limit=2)
        if (parts.size == 2 && parts.all { it.isNotBlank() && it.length <= 160 &&
                !it.contains("://") && !it.startsWith('/') && '\\' !in it && !it.any(Char::isISOControl) } &&
            (song.artist.isBlank() || song.artist in setOf("<unknown>", "未知艺术家") ||
                song.artist.equals(parts.first().trim(),true))) {
            song.copy(title=parts.last().trim(),artist=parts.first().trim())
        } else song
    }
    val title = btm.m.auraplayer.data.Recording.searchTitle(track.title)
    val artist = track.artist.trim().replace(Regex("""\s*[,，、&＆;；]\s*"""), "/")
    if (title.isBlank() || artist.isBlank() || (title == song.title && artist == song.artist)) return null
    return song.copy(title = title, artist = artist)
}

internal fun bodianLyricId(song: Song): String? =
    song.uri.substringBefore('?').substringBefore('#').removePrefix("aura://catalog/bodian/").takeIf {
        song.cloud && song.provider == btm.m.auraplayer.data.BD &&
            song.uri.startsWith("aura://catalog/bodian/") && it.matches(Regex("[1-9][0-9]{0,18}"))
    }

/** The recording's own Kugou hash (aura://catalog/kugou/<mixId>/<hash>), for an exact lyric lookup. */
internal fun kugouLyricHash(song: Song): String? {
    if (!song.cloud || song.provider !in setOf(KG, KG_APP)) return null
    val parts = song.uri.substringBefore('?').substringBefore('#').split('/')
    if (parts.size != 6 || parts[0] != "aura:" || parts[1].isNotEmpty() || parts[2] != "catalog" ||
        parts[3] != song.provider) return null
    return parts[5].lowercase().takeIf { it.matches(Regex("[0-9a-f]{32}")) }
}

internal fun lyricProviderPackage(song: Song): String = when {
    !song.cloud -> "btm.m.auraplayer"
    song.provider == KG || song.provider == KG_APP -> "com.kugou.android"
    song.provider == KW -> "cn.kuwo.player"
    song.provider.isEmpty() || song.provider == "netease" -> "com.netease.cloudmusic"
    else -> "btm.m.auraplayer"
}

internal data class LyricChoice(val label: String, val lyrics: ResolvedLyrics)

data class ResolvedLyrics(
    val primaryLines: List<LyricLine>,
    val llmLines: List<LyricLine>? = null,
    val networkLines: List<LyricLine>? = null,
    // Untimed text is for reading only. Never expose it as a timeline to playback sinks.
    val plainLines: List<String> = emptyList(),
) {
    internal val readable get() = primaryLines.isNotEmpty() || plainLines.isNotEmpty()
    val hasDualTranslationSources: Boolean
        get() = llmLines != null &&
            networkLines != null &&
            llmLines.any { !it.translation.isNullOrBlank() } &&
            networkLines.any { !it.translation.isNullOrBlank() }

    fun select(preferred: LyricTranslationSource): List<LyricLine> = when {
        hasDualTranslationSources && preferred == LyricTranslationSource.NETWORK -> networkLines!!
        llmLines != null -> llmLines
        networkLines != null -> networkLines
        else -> primaryLines
    }
}

/** Aura's lifecycle adapter around HyperChanger/HyperMusicCover's original providers and parser. */
class LyricsRepository(
    private val context: Context,
    private val llmConfigProvider: () -> LlmTranslationConfig = { LlmTranslationConfig() },
    private val llmApiKeyProvider: () -> String = { "" },
    private val preferEmbeddedLyricsProvider: () -> Boolean = { true },
    private val lyricLibraryProvider: () -> LyricLibraryStore? = { null },
    private val preferLyricLibraryProvider: () -> Boolean = { true },
    private val workshopLyricsProvider: (Song) -> String? = { null },
) {
    private val cache = object : LinkedHashMap<String, ResolvedLyrics>(24, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedLyrics>) = size > 24
    }
    private val diskCacheDir by lazy { context.cacheDir.resolve("cloud-lyrics") }
    private val pendingLyrics = LyricFlights()
    private val choices = object : LinkedHashMap<String, LyricChoice>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricChoice>) = size > 16
    }
    private fun selected(key: String) = synchronized(cache) { choices[key] }
    private val choiceRevision = java.util.concurrent.atomic.AtomicLong()
    private fun choiceFile(key: String) = context.getSharedPreferences(
        "lyric-version-" + diskCacheFile(key).nameWithoutExtension, Context.MODE_PRIVATE)

    internal suspend fun choice(key: String): LyricChoice? = withContext(Dispatchers.IO) {
        selected(key)?.let { return@withContext it }
        val epoch = choiceRevision.get()
        if (!context.getSharedPreferences("lyric-choice-index", Context.MODE_PRIVATE).contains(key)) return@withContext null
        val json = choiceFile(key).getString("choice", null) ?: return@withContext null
        val saved = runCatching {
            val o = org.json.JSONObject(json)
            val lines = o.getJSONArray("lines")
            val plain = o.optJSONArray("plain")
            LyricChoice(o.getString("label"), ResolvedLyrics(
                List(lines.length()) { decodeLine(lines.getJSONObject(it)) },
                plainLines = if (plain != null && lines.length() == 0) List(plain.length()) { plain.getString(it) } else emptyList(),
            ))
        }.getOrNull()?.takeIf { it.lyrics.readable } ?: return@withContext null
        synchronized(cache) {
            if (epoch == choiceRevision.get()) choices.putIfAbsent(key, saved)
            choices[key]
        }
    }

    internal suspend fun prepareChoice(key: String, choice: LyricChoice?): () -> Unit = withContext(Dispatchers.IO) {
        val prefs = choiceFile(key)
        val text = choice?.let {
            require(it.lyrics.readable)
            org.json.JSONObject().put("label", it.label).put("plain", org.json.JSONArray(it.lyrics.plainLines)).put("lines", org.json.JSONArray().apply {
                it.lyrics.primaryLines.forEach { line -> put(encodeLine(line)) }
            }).toString().also { value -> require(value.length <= 2_000_000) }
        }
        val commit: () -> Unit = {
            synchronized(cache) {
                prefs.edit().putString("choice", text).apply()
                val index = context.getSharedPreferences("lyric-choice-index", Context.MODE_PRIVATE).edit()
                if (choice == null) index.remove(key) else index.putBoolean(key, true)
                index.apply()
                choiceRevision.incrementAndGet()
                cache.remove(key)
                if (choice == null) choices.remove(key) else choices[key] = choice
            }
        }
        commit
    }
    private data class Answer(val rank: Int, val lines: List<LyricLine>)

    internal fun updateResolvedLyrics(songKey: String, resolved: ResolvedLyrics) {
        synchronized(cache) { cache[songKey] = resolved }
    }

    fun invalidate(songKey: String) {
        synchronized(cache) { cache.remove(songKey) }
        runCatching { diskCacheFile(songKey).delete() }
    }
    fun clear() {
        synchronized(cache) { cache.clear() }
        runCatching { diskCacheDir.listFiles().orEmpty().filter(File::isFile).forEach { it.delete() } }
    }

    fun lyrics(song: Song): Flow<List<LyricLine>> = resolveLyrics(song).map { it.select(LyricTranslationSource.LLM) }

    fun resolveLyrics(song: Song, alternative: Song? = null, retryMiss: Boolean = false): Flow<ResolvedLyrics> = flow {
        choice(song.key)?.let { emit(it.lyrics); return@flow }
        pendingLyrics.resolve(song.key, alternative != null) { resolveUnshared(song, alternative, retryMiss) }
            .collect { emit(selected(song.key)?.lyrics ?: it) }
    }

    internal fun cachedResolved(song: Song): ResolvedLyrics? =
        selected(song.key)?.lyrics ?: synchronized(cache) { cache[song.key] }?.takeIf {
            !song.cloud || RecordingLyrics.usable(it.primaryLines, song.duration)
        }

    private fun resolveUnshared(song: Song, alternative: Song?, retryMiss: Boolean): Flow<ResolvedLyrics> = flow {
        cachedResolved(song)?.let { emit(it); return@flow }
        val preferLibrary = preferLyricLibraryProvider()
        suspend fun libraryMatch(): List<LyricLine> = withContext(Dispatchers.IO) {
            try {
                val library = lyricLibraryProvider() ?: return@withContext emptyList()
                library.lookup(song.title,song.artist).orEmpty().ifEmpty {
                    val retry = lyricFallback(song) ?: return@withContext emptyList()
                    library.lookup(retry.title,retry.artist).orEmpty()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { emptyList() }
        }
        val libraryLines = if (preferLibrary) libraryMatch() else emptyList()
        val isWorkshop = song.workshopPluginId != null
        val sourceLyrics = if (isWorkshop && libraryLines.isEmpty()) {
            withContext(Dispatchers.IO) {
                runCatching { workshopLyricsProvider(song)?.let(LyricParse::parse).orEmpty() }
                    .getOrDefault(emptyList())
            }
        } else emptyList()
        var own = if (libraryLines.isNotEmpty()) {
            libraryLines
        } else if (isWorkshop) {
            sourceLyrics
        } else {
            withContext(Dispatchers.IO) {
                if (song.cloud) readDiskLyrics(song.key) else local(song)
            }
        }
        if (libraryLines.isEmpty() && (song.cloud || isWorkshop) && !RecordingLyrics.usable(own, song.duration)) own = emptyList()
        val fromLibrary = libraryLines.isNotEmpty()
        val preferEmbedded = !song.cloud && preferEmbeddedLyricsProvider()
        val fromCloudDiskCache = !fromLibrary && song.cloud && own.isNotEmpty()
        var llmVersion: List<LyricLine>? = null
        var networkVersion: List<LyricLine>? = own.takeIf { lines -> lines.any { !it.translation.isNullOrBlank() } }

        suspend fun publish(persistCloud: Boolean = false) {
            currentCoroutineContext().ensureActive()
            val resolved = ResolvedLyrics(
                primaryLines = own,
                llmLines = llmVersion,
                networkLines = networkVersion ?: own.takeIf { lines -> lines.any { !it.translation.isNullOrBlank() } },
            )
            if (own.isNotEmpty()) {
                updateResolvedLyrics(song.key, resolved)
                if (persistCloud && song.cloud && !fromLibrary) {
                    withContext(Dispatchers.IO) { writeDiskLyrics(song.key, own) }
                }
            }
            emit(resolved)
        }
        if (own.isNotEmpty()) publish()
        if (fromLibrary || fromCloudDiskCache || (isWorkshop && own.isNotEmpty()) || (preferEmbedded && own.isNotEmpty())) {
            val llmConfig = llmConfigProvider()
            val llmApiKey = llmApiKeyProvider()
            if (llmConfig.enabled && !LlmLyricLanguageSupport.isSameLanguage(llmConfig, own)) {
                val translated = LlmTranslator.translate(
                    songKey = song.key,
                    songTitle = song.title,
                    artist = song.artist,
                    albumTitle = song.album,
                    lines = own,
                    config = llmConfig,
                    apiKey = llmApiKey,
                    cacheRoot = context.cacheDir,
                )
                if (translated != null) {
                    llmVersion = translated
                    publish()
                }
            }
            return@flow
        }
        // Same race and 400ms database grace as LyricSource.race; rich ID sources do not
        // delay the catalogue fallback. The original five-provider matching stays intact.
        supervisorScope {
            val answers = Channel<Answer>(Channel.UNLIMITED)
            val jobs = mutableListOf<Job>()
            val hasRows = java.util.concurrent.atomic.AtomicBoolean(own.isNotEmpty())
            fun request(rank: Int, delayMs: Long = 0, block: () -> List<LyricLine>) {
                jobs += launch(Dispatchers.IO) {
                    if (delayMs > 0) delay(delayMs)
                    val rows = try { runInterruptible { block() }.takeIf { RecordingLyrics.usable(it, song.duration) }.orEmpty() } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    if (rows.isNotEmpty()) hasRows.set(true)
                    answers.trySend(Answer(rank, rows))
                }
            }
            val neteaseSong = song.cloud && (song.provider.isEmpty() || song.provider == "netease")
            fun queryFor(track: Song): NcmLyrics.Query {
                val base = NcmLyrics.build(track.title, track.artist, track.album, track.duration)
                    ?: return NcmLyrics.Query("", "", "", track.duration, qqLyricId(track), retryMiss)
                return NcmLyrics.Query(base.title, base.artist, base.album, base.durationMs, qqLyricId(track), retryMiss)
            }
            val query = queryFor(song)
            val cleaned = lyricFallback(song)
            // Race one more public lookup only if the actual search terms change.
            // Never append a second network timeout after the eight-second race.
            cleaned?.let(::queryFor)?.takeIf {
                it.title != query.title || NcmLyrics.firstArtist(it.artist) != NcmLyrics.firstArtist(query.artist)
            }?.let { terms ->
                request(10, 1800L) {
                    if (hasRows.get()) emptyList()
                    else OnlineLyrics.ask(OnlineLyrics.Src.LRCLIB, terms)?.let {
                        LyricParse.withLineFallback(it.body, it.translation, it.roma, it.lineFallback)
                    }.orEmpty()
                }
            }
            val order = OnlineLyrics.order(lyricProviderPackage(song))
            val soda = song.cloud && song.provider == btm.m.auraplayer.data.QS
            // A malformed answer or a transient provider failure must not end the fallback chain.
            suspend fun lookup(source: OnlineLyrics.Src, terms: NcmLyrics.Query = query): List<LyricLine> = try {
                withContext(Dispatchers.IO) {
                    runInterruptible {
                        OnlineLyrics.ask(source, terms)?.let { LyricParse.withLineFallback(it.body, it.translation, it.roma, it.lineFallback) }.orEmpty()
                    }
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { emptyList() }
            // Only reuse an ID from an independently matched recording. A Soda track ID
            // must never be treated as a NetEase song ID or a QQ MID.
            val same = alternative?.takeIf { it.cloud && it.key != song.key &&
                RecordingLyrics.score(song, it) != null }
            if (same != null && (same.provider.isEmpty() || same.provider == "netease") && same.id > 0) {
                request(0) { NcmLyrics.lyricsOf(same.id.toString(), android.os.SystemClock.uptimeMillis())?.let {
                    LyricParse.withLineFallback(it.body, it.translation, it.roma, it.lineFallback)
                }.orEmpty() }
            }
            val sodaTrack = if (soda) song else same?.takeIf { it.provider == btm.m.auraplayer.data.QS }
            if (sodaTrack != null) request(0) { btm.m.auraplayer.data.CatalogClient.publicSodaLines(sodaTrack) }
            if (song.cloud && song.provider == btm.m.auraplayer.data.KW) request(0) {
                RecordingLyrics.exact(context, song).takeIf { rows ->
                    rows.all { it.start >= 0 && (song.duration <= 0 || it.start <= song.duration + 2500) }
                }.orEmpty()
            }
            if (song.isQq && query.title.isBlank() && qqLyricId(song) != null) request(0) {
                RecordingLyrics.exact(context, song)
            }
            val bdId = bodianLyricId(song)
            if (bdId != null) request(0) {
                btm.m.auraplayer.data.BodianClient.lyrics(context,bdId)?.let(LyricParse::parse).orEmpty()
            }
            // A Kugou catalogue song carries its own recording hash: ask for that
            // recording's lyrics first instead of searching by name (covers, remixes and
            // Live versions often find nothing by name, or find the wrong version).
            val kgHash = kugouLyricHash(song)
            if (kgHash != null) request(0) {
                WebLyrics.byRecordingHash(kgHash, query)?.let { LyricParse.parse(it.body) }.orEmpty()
            }
            if (neteaseSong) {
                request(1) { NcmLyrics.lyricsOf(song.id.toString(), android.os.SystemClock.uptimeMillis())?.let {
                    LyricParse.withLineFallback(it.body, it.translation, it.roma, it.lineFallback)
                }.orEmpty() }
                listOf(
                    "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main/ncm-lyrics/${song.id}.ttml",
                    "https://cdn.jsdelivr.net/gh/amll-dev/amll-ttml-db@main/ncm-lyrics/${song.id}.ttml",
                ).forEach { url -> request(0) { Http.get(url, "AuraTtml").body?.let(LyricParse::parse).orEmpty() } }
                request(0) { TtmlHub.lookup(context, "ncm-lyrics", song.id.toString())?.let(LyricParse::parse).orEmpty() }
                request(2) { OnlineLyrics.ask(OnlineLyrics.Src.QQ, query)?.let { LyricParse.withLineFallback(it.body, it.translation, it.roma, it.lineFallback) }.orEmpty() }
                // Do not wait for a stalled TTML mirror before starting metadata lookup.
                // Higher-ranked exact IDs can still replace an approximate answer.
                order.filterNot { it == OnlineLyrics.Src.QQ }.forEachIndexed { index, source ->
                    request(3 + index, 1250L + 600L * index) {
                        if (hasRows.get()) emptyList()
                        else OnlineLyrics.ask(source, query)?.let {
                            LyricParse.withLineFallback(it.body, it.translation, it.roma, it.lineFallback)
                        }.orEmpty()
                    }
                }
            } else {
                order.forEachIndexed { index, source ->
                    request(index + 1, if (index < 2) 0L else 550L + (index - 2) * 350L) {
                    if (index >= 2 && hasRows.get()) emptyList() else OnlineLyrics.ask(source, query)?.let { LyricParse.withLineFallback(it.body, it.translation, it.roma, it.lineFallback) }.orEmpty()
                } }
            }
            var rank = if (own.isEmpty() || !preferEmbedded) Int.MAX_VALUE else -1
            var grace: Answer? = null
            var sodaGraceUntil = 0L
            val overallDeadline = android.os.SystemClock.uptimeMillis() + 8000L
            var deadline = overallDeadline
            var pending = jobs.size
            try {
                while (pending > 0) {
                    val left = deadline - android.os.SystemClock.uptimeMillis()
                    if (left <= 0) break
                    val answer = withTimeoutOrNull(left) { answers.receive() }
                    if (answer == null) {
                        val ready = grace ?: break
                        val rows = LyricParse.splitInlineTranslations(ready.lines)
                        own = if (own.isEmpty()) rows else LyricParse.borrow(own, rows, true, true).lines
                        rank = minOf(rank, ready.rank); grace = null
                        networkVersion = own.takeIf { lines -> lines.any { !it.translation.isNullOrBlank() } }
                        publish()
                        if (soda && rank == 0) break
                        // A fast metadata match may be displayed while the same recording's ID is still loading.
                        if (soda && sodaGraceUntil == 0L) sodaGraceUntil = android.os.SystemClock.uptimeMillis() + 1600L
                        deadline = if (soda) minOf(overallDeadline, sodaGraceUntil) else overallDeadline
                        continue
                    }
                    pending--
                    if (btm.m.auraplayer.BuildConfig.DEBUG && soda)
                        android.util.Log.d("LyricsLookup","soda rank=" + answer.rank + " rows=" + answer.lines.size)
                    if (answer.lines.isEmpty()) continue
                    if (own.isEmpty() && song.cloud && answer.rank > 0 && pending > 0) {
                        if (grace == null || answer.rank < grace.rank) grace = answer
                        deadline = minOf(deadline, android.os.SystemClock.uptimeMillis() + 400L)
                        continue
                    }
                    val preferred = grace?.takeIf { it.rank < answer.rank } ?: answer
                    grace = null
                    val rows = LyricParse.splitInlineTranslations(preferred.lines)
                    own = if (preferred.rank < rank) {
                        val merged = LyricParse.borrow(rows, own, true, true).lines
                        rank = preferred.rank
                        merged
                    } else LyricParse.borrow(own, rows, true, true).lines
                    networkVersion = own.takeIf { lines -> lines.any { !it.translation.isNullOrBlank() } }
                    publish()
                    if (soda && rank == 0 && own.isNotEmpty()) break
                }
                grace?.let { answer ->
                    val rows = LyricParse.splitInlineTranslations(answer.lines)
                    own = if (own.isEmpty()) rows else LyricParse.borrow(own, rows, true, true).lines
                    networkVersion = own.takeIf { lines -> lines.any { !it.translation.isNullOrBlank() } }
                    publish()
                }
                jobs.forEach { it.cancel() }
                val missedPrimary = own.isEmpty()
                if (own.isEmpty()) withTimeoutOrNull(2200L) {
                    val tried = mutableSetOf(query.key())
                    for (retry in listOfNotNull(same, cleaned)) {
                        if (own.isNotEmpty()) break
                        val terms = queryFor(retry)
                        if (tried.add(terms.key())) {
                            for (source in OnlineLyrics.order(lyricProviderPackage(retry)).take(2)) {
                                val found = lookup(source, terms)
                                if (!RecordingLyrics.usable(found, song.duration)) continue
                                own = LyricParse.splitInlineTranslations(found)
                                if (own.isNotEmpty()) {
                                    networkVersion = own.takeIf { lines -> lines.any { !it.translation.isNullOrBlank() } }
                                    publish()
                                    break
                                }
                            }
                        }
                    }
                }
                if (own.isEmpty() && !preferLibrary) {
                    val fallbackLibrary = libraryMatch()
                    if (fallbackLibrary.isNotEmpty()) {
                        own = fallbackLibrary
                        networkVersion = own.takeIf { lines -> lines.any { !it.translation.isNullOrBlank() } }
                        publish()
                    }
                }
                if (own.isNotEmpty()) {
                    if (!missedPrimary) {
                        for (source in order.drop(2)) {
                            val translations = own.none { !it.translation.isNullOrBlank() } && LyricParse.foreign(own)
                            val romas = own.none { !it.roma.isNullOrBlank() } && LyricParse.romanisable(own)
                            if (!translations && !romas) break
                            currentCoroutineContext().ensureActive()
                            val other = lookup(source)
                            if (!RecordingLyrics.usable(other, song.duration)) continue
                            val loan = LyricParse.borrow(own, other, translations, romas)
                            if (loan.translations > 0 || loan.romas > 0) {
                                own = loan.lines
                                if (own.any { !it.translation.isNullOrBlank() }) {
                                    networkVersion = own
                                }
                                publish()
                            }
                        }
                    }
                    val llmConfig = llmConfigProvider()
                    val llmApiKey = llmApiKeyProvider()
                    val canRunLlm = llmConfig.enabled &&
                        !LlmLyricLanguageSupport.isSameLanguage(llmConfig, own)
                    if (canRunLlm) {
                        val translated = LlmTranslator.translate(
                            songKey = song.key,
                            songTitle = song.title,
                            artist = song.artist,
                            albumTitle = song.album,
                            lines = own,
                            config = llmConfig,
                            apiKey = llmApiKey,
                            cacheRoot = context.cacheDir,
                        )
                        if (translated != null) {
                            llmVersion = translated
                            publish()
                        }
                    }
                }
                // Some blocking catalogue reads take longer than the race deadline
                // to unwind. End the loading state before waiting for cancellation.
                if (own.isEmpty()) publish()
            } finally { jobs.forEach { it.cancel() }; answers.close() }
        }
        if (own.isNotEmpty()) publish(persistCloud = true)
    }

    private fun diskCacheFile(songKey: String): File {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(songKey.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(diskCacheDir, "$digest.json")
    }

    private fun encodeLine(line: LyricLine): org.json.JSONObject = org.json.JSONObject().apply {
        put("t", line.text)
        line.translation?.let { put("tr", it) }
        line.roma?.let { put("r", it) }
        put("s", line.start)
        put("e", line.end)
        if (line.opposite) put("o", true)
        line.sylStart?.let { arr -> put("ss", org.json.JSONArray().apply { arr.forEach(::put) }) }
        line.sylEnd?.let { arr -> put("se", org.json.JSONArray().apply { arr.forEach(::put) }) }
        line.charEnd?.let { arr -> put("ce", org.json.JSONArray().apply { arr.forEach(::put) }) }
        line.bg?.let { put("bg", encodeLine(it)) }
    }

    private fun decodeLine(obj: org.json.JSONObject): LyricLine {
        fun intArray(key: String): IntArray? {
            val arr = obj.optJSONArray(key) ?: return null
            return IntArray(arr.length()) { arr.getInt(it) }
        }
        return LyricLine(
            obj.getString("t"),
            if (obj.has("tr")) obj.optString("tr").takeIf { it.isNotEmpty() } else null,
            if (obj.has("r")) obj.optString("r").takeIf { it.isNotEmpty() } else null,
            obj.getInt("s"),
            obj.getInt("e"),
            obj.optBoolean("o", false),
            intArray("ss"),
            intArray("se"),
            intArray("ce"),
        ).apply {
            obj.optJSONObject("bg")?.let { bg = decodeLine(it) }
        }
    }

    private fun readDiskLyrics(songKey: String): List<LyricLine> = runCatching {
        val file = diskCacheFile(songKey)
        if (!file.isFile) return@runCatching emptyList()
        val obj = org.json.JSONObject(file.readText())
        val age = System.currentTimeMillis() - obj.optLong("savedAt", 0L)
        if (age < 0L || age > 14L * 24 * 60 * 60 * 1000) {
            file.delete()
            return@runCatching emptyList()
        }
        val arr = obj.getJSONArray("lines")
        List(arr.length()) { decodeLine(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun writeDiskLyrics(songKey: String, lines: List<LyricLine>) {
        if (lines.isEmpty()) return
        runCatching {
            diskCacheDir.mkdirs()
            val target = diskCacheFile(songKey)
            val tmp = File(diskCacheDir, "${target.name}.tmp")
            val arr = org.json.JSONArray().apply { lines.forEach { put(encodeLine(it)) } }
            tmp.writeText(org.json.JSONObject().put("savedAt", System.currentTimeMillis()).put("lines", arr).toString())
            java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            val files = diskCacheDir.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.lastModified() }
            var totalBytes = files.sumOf { it.length() }
            val maxBytes = 8L * 1024 * 1024
            for (old in files) {
                if (totalBytes <= maxBytes) break
                val len = old.length()
                if (old.delete()) totalBytes -= len
            }
        }
    }

    internal fun matchLocalLyrics(song: Song, matches: (String) -> Boolean): String? {
        if (song.cloud) return null
        fun snippet(lines: List<LyricLine>): String? = lines.firstNotNullOfOrNull { line ->
            listOfNotNull(line.text, line.translation, line.roma, line.bg?.text).firstOrNull(matches)
        }

        return snippet(embeddedLocalLyrics(song, copyWhenMissingLyrics = false))
            ?: snippet(sidecarLyrics(song))
            ?: try {
                val library = lyricLibraryProvider() ?: return null
                val lines = library.lookup(song.title, song.artist).orEmpty().ifEmpty {
                    val retry = lyricFallback(song) ?: return null
                    library.lookup(retry.title, retry.artist).orEmpty()
                }
                snippet(lines)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
    }

    private fun local(song: Song): List<LyricLine> {
        if (song.cloud) return emptyList()
        return embeddedLocalLyrics(song).ifEmpty { sidecarLyrics(song) }
    }

    private fun embeddedLocalLyrics(song: Song, copyWhenMissingLyrics: Boolean = true): List<LyricLine> {
        val embedded = runCatching {
            btm.m.auraplayer.tags.LocalAudioTags.embeddedLyrics(context, song, copyWhenMissingLyrics)
        }.getOrDefault("")
        return if (embedded.isBlank()) emptyList() else LyricParse.splitInlineTranslations(LyricParse.parse(embedded))
    }

    private fun sidecarLyrics(song: Song): List<LyricLine> {
        return runCatching {
            val uri = Uri.parse(song.uri)
            val path = if (uri.scheme == "file") uri.path else context.contentResolver
                .query(uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            if (path.isNullOrBlank()) return@runCatching emptyList()
            sidecarLines(File(path))
        }.getOrDefault(emptyList())
    }
}

internal fun scriptLyrics(raw:org.json.JSONObject,duration:Long):ResolvedLyrics? {
    fun field(key:String)=(raw.opt(key) as? String)?.takeIf { it.length in 1..65536 && it.isNotBlank() }
    val text=field("lyric") ?: return null
    val rows=try { LyricParse.parse(text,field("translation"),field("roma")) }
        catch (_:Exception) { return null }
    if (rows.isEmpty() || rows.size>2000 || rows.any { it.start<0 || (duration>0 && it.start>duration+2500) } ||
        rows.none { it.text.isNotBlank() }) return null
    return ResolvedLyrics(LyricParse.splitInlineTranslations(rows))
}

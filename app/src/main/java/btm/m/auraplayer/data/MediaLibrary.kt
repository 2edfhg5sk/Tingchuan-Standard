package btm.m.auraplayer.data

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media as Audio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.Collator
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

data class PartialScanResult(
    val volume: String,
    val relativePrefix: String,
    val folderSongs: List<Song>,
)

/** Streaming-common formats are scanned by default; complex containers are opt-in. */
internal object AudioScanFormats {
    val common: Set<String> = setOf(
        "mp3", "flac", "m4a", "aac", "ogg", "wav",
    )
    val complex: Set<String> = setOf(
        "oga", "opus", "wave", "aif", "aiff", "aifc", "caf", "dsf", "dff", "wv", "ape", "wma",
        "mka", "mp4", "mp2", "mp1", "ac3", "ec3", "eac3", "dts", "mlp",
        "thd", "amr", "3gp", "webm",
    )
    fun allowed(complexEnabled: Boolean): Set<String> =
        if (complexEnabled) common + complex else common
    fun accepts(name: String, complexEnabled: Boolean): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in allowed(complexEnabled)
    }
}

internal fun Song.withLocalCredits(saved: Song?): Song {
    if (artist.isNotBlank() && !artist.equals("<unknown>", true)) return this
    val match = saved?.takeIf {
        uri == it.uri && fileName.isNotBlank() && fileName == it.fileName &&
            duration > 0 && it.duration > 0 &&
            kotlin.math.abs(it.duration-duration) <= maxOf(1500L, duration / 50) &&
            (title.isBlank() || title == it.title || title == fileName.substringBeforeLast('.') || title == fileName)
    }
    val credit = match?.artist.orEmpty().takeUnless { it.equals("<unknown>",true) }.orEmpty()
    return copy(title = match?.title?.takeIf { it.isNotBlank() } ?: title, artist = credit)
}

class MediaLibrary(private val context: Context) {
    private val audioExtensions get() = AudioScanFormats.allowed(true)

    suspend fun scan(settings: Appearance, blockedUris: Set<String> = emptySet()): List<Song> = withContext(Dispatchers.IO) {
        val indexed = queryMediaStore(settings = settings, blockedUris = blockedUris)
        if (settings.scanComplexFormats || indexed.isEmpty()) indexed + queryUnindexedAudio(settings, indexed, blockedUris)
        else indexed
    }

    /**
     * MediaStore's audio table omits valid containers it cannot classify (CAF, DSF, WavPack,
     * some AIFF/ALAC files); they remain in the files table with MEDIA_TYPE_NONE. Include the
     * audio extensions our extractors handle so a large mixed-format library is not truncated.
     */
    private suspend fun queryUnindexedAudio(
        settings: Appearance,
        indexed: List<Song>,
        blockedUris: Set<String>,
    ): List<Song> {
        val filenameMatcher = settings.filenameBlockRules.compile()
        val extensions = AudioScanFormats.allowed(settings.scanComplexFormats)
        val known = indexed.mapTo(hashSetOf()) { "${LibraryFilter.normalize(it.relativePath)}|${it.fileName.lowercase()}" }
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.VOLUME_NAME,
        )
        val extras = mutableListOf<Song>()
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        runCatching {
            context.contentResolver.query(
                collection,
                projection,
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ?",
                arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_NONE.toString()),
                null,
            )?.use { cursor ->
                val ixId = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                val ixData = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                val ixName = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val ixRel = cursor.getColumnIndex(MediaStore.Files.FileColumns.RELATIVE_PATH)
                val ixMod = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val ixAdded = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_ADDED)
                val ixVol = cursor.getColumnIndex(MediaStore.Files.FileColumns.VOLUME_NAME)
                while (cursor.moveToNext() && extras.size < 8000) {
                    currentCoroutineContext().ensureActive()
                    val displayName = if (ixName >= 0) cursor.getString(ixName).orEmpty() else ""
                    val ext = displayName.substringAfterLast('.', "").lowercase()
                    if (ext !in extensions) continue
                    val dataPath = if (ixData >= 0) cursor.getString(ixData).orEmpty() else ""
                    if (dataPath.isBlank()) continue
                    val lowerPath = dataPath.replace('\\', '/').lowercase()
                    if (lowerPath.contains("/android/") || lowerPath.contains("/ringtones/") ||
                        lowerPath.contains("/notifications/") || lowerPath.contains("/alarms/") ||
                        lowerPath.contains("/audiobooks/") || displayName.startsWith(".") ||
                        dataPath.split('/').any { it.startsWith(".") }) continue
                    val relativePath = LibraryFilter.normalize(
                        if (ixRel >= 0) cursor.getString(ixRel).orEmpty() else dataPath.substringBeforeLast('/', "").substringAfter("/0/", "")
                    )
                    val key = "$relativePath|${displayName.lowercase()}"
                    if (key in known) continue
                    val volume = if (ixVol >= 0) cursor.getString(ixVol).orEmpty().ifBlank { MediaStore.VOLUME_EXTERNAL_PRIMARY }
                        else MediaStore.VOLUME_EXTERNAL_PRIMARY
                    if (filenameMatcher.blocks(displayName)) continue
                    val uri = Uri.fromFile(java.io.File(dataPath)).toString()
                    if (uri in blockedUris) continue
                    val modified = if (ixMod >= 0) cursor.getLong(ixMod) else 0L
                    val added = if (ixAdded >= 0) cursor.getLong(ixAdded) else modified
                    val id = cursor.getLong(ixId).takeIf { it > 0L } ?: stableManualSongId(uri)
                    // Best effort metadata; unknown containers still remain playable through our extractors.
                    var title = displayName.substringBeforeLast('.').ifBlank { displayName }
                    var artist = ""
                    var album = ""
                    var duration = 0L
                    var track = 0
                    var year = 0
                    val retriever = MediaMetadataRetriever()
                    val ok = runCatching {
                        retriever.setDataSource(dataPath)
                        title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim().ifBlank { title }
                        artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
                        album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim()
                        duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                        track = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 0
                        year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull() ?: 0
                        true
                    }.getOrDefault(false)
                    runCatching { retriever.release() }
                    if (!LibraryFilter.accepts(relativePath, duration, settings.whitelist, settings.blacklist,
                            settings.durationFilter, settings.minimumSeconds, volume)) continue
                    extras += Song(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        duration = duration,
                        uri = uri,
                        artwork = LocalAudioArtwork.uriFor(songUri = uri, version = modified.takeIf { it > 0L } ?: added),
                        relativePath = relativePath,
                        added = added,
                        track = track,
                        volume = volume,
                        year = year,
                        modified = modified,
                        fileName = displayName,
                    )
                    known += key
                }
            }
        }
        currentCoroutineContext().ensureActive()
        // Some Android versions restrict the Files table to app-owned/non-media rows, so
        // also walk the common audio folders directly. READ_MEDIA_AUDIO grants access to
        // these audio files; MediaMetadataRetriever failures still keep the entry playable.
        val storage = Environment.getExternalStorageDirectory()
        val stack = ArrayDeque<Pair<java.io.File, Int>>()
        for (name in listOf("Music", "Download", "Documents", "Audio", "Recordings")) {
            val dir = java.io.File(storage, name)
            if (dir.isDirectory) stack.addLast(dir to 0)
        }
        var visited = 0
        while (stack.isNotEmpty() && visited < 20000 && extras.size < 6000) {
            val (dir, depth) = stack.removeLast()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (file in children) {
                currentCoroutineContext().ensureActive()
                if (++visited > 20000) break
                val displayName = file.name
                if (displayName.startsWith(".") || displayName.equals("Android", true)) continue
                if (file.isDirectory) {
                    if (depth < 8 && !file.name.equals("cache", true) && !file.name.equals("thumbnails", true)) {
                        stack.addLast(file to (depth + 1))
                    }
                    continue
                }
                val ext = displayName.substringAfterLast('.', "").lowercase()
                if (ext !in extensions) continue
                val dataPath = file.absolutePath
                val lowerPath = dataPath.replace('\\', '/').lowercase()
                if (lowerPath.contains("/android/") || lowerPath.contains("/ringtones/") ||
                    lowerPath.contains("/notifications/") || lowerPath.contains("/alarms/")) continue
                val relative = dataPath.removePrefix(storage.absolutePath).trimStart('/')
                val relativePath = LibraryFilter.normalize(relative.substringBeforeLast('/', ""))
                val key = "$relativePath|${displayName.lowercase()}"
                if (key in known) continue
                if (filenameMatcher.blocks(displayName)) continue
                val uri = Uri.fromFile(file).toString()
                if (uri in blockedUris) continue
                var title = displayName.substringBeforeLast('.').ifBlank { displayName }
                var artist = ""
                var album = ""
                var duration = 0L
                var track = 0
                var year = 0
                val retriever = MediaMetadataRetriever()
                runCatching {
                    retriever.setDataSource(dataPath)
                    title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim().ifBlank { title }
                    artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
                    album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim()
                    duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    track = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.toIntOrNull() ?: 0
                    year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull() ?: 0
                }
                runCatching { retriever.release() }
                val modified = file.lastModified() / 1000L
                if (!LibraryFilter.accepts(relativePath, duration, settings.whitelist, settings.blacklist,
                        settings.durationFilter, settings.minimumSeconds, MediaStore.VOLUME_EXTERNAL_PRIMARY)) continue
                extras += Song(
                    id = stableManualSongId(uri),
                    title = title,
                    artist = artist,
                    album = album,
                    duration = duration,
                    uri = uri,
                    artwork = LocalAudioArtwork.uriFor(songUri = uri, version = modified.takeIf { it > 0L } ?: 1L),
                    relativePath = relativePath,
                    added = modified,
                    track = track,
                    volume = MediaStore.VOLUME_EXTERNAL_PRIMARY,
                    year = year,
                    modified = modified,
                    fileName = displayName,
                )
                known += key
            }
        }
        return extras
    }

    /**
     * Scans a SAF-picked folder: triggers MediaScanner indexing for new audio files in that tree,
     * re-queries MediaStore for that folder prefix, and falls back to reading SAF audio files directly
     * if MediaStore has not indexed them yet.
     */
    suspend fun scanTree(treeUri: Uri, settings: Appearance, blockedUris: Set<String> = emptySet()): PartialScanResult = withContext(Dispatchers.IO) {
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        val isExternalStorageDoc = treeUri.authority == "com.android.externalstorage.documents" && treeId.contains(':')
        val volume = if (isExternalStorageDoc) {
            treeId.substringBefore(':').let { if (it == "primary") MediaStore.VOLUME_EXTERNAL_PRIMARY else it.lowercase() }
        } else {
            ""
        }
        val relativePrefix = if (isExternalStorageDoc) {
            LibraryFilter.normalize(treeId.substringAfter(':', ""))
        } else {
            ""
        }

        val filenameMatcher = settings.filenameBlockRules.compile()
        val discoveredDocs = if (treeId.isNotBlank()) {
            collectSafAudioDocs(treeUri, treeId, relativePrefix, AudioScanFormats.allowed(settings.scanComplexFormats))
                .filterNot { filenameMatcher.blocks(it.displayName) || it.uri.toString() in blockedUris }
        } else emptyList()
        if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) {
            val scanPaths = discoveredDocs.mapNotNull { doc ->
                doc.externalRelativePath.takeIf { it.isNotBlank() }?.let { rel ->
                    File(Environment.getExternalStorageDirectory(), rel).takeIf { it.isFile }?.absolutePath
                }
            }.distinct()
            if (scanPaths.isNotEmpty()) {
                triggerMediaScanner(scanPaths)
            }
        }

        val mediaStoreMatches = if (volume.isNotEmpty()) {
            queryMediaStore(
                settings = settings,
                filenameMatcher = filenameMatcher,
                targetVolume = volume,
                relativePrefix = relativePrefix,
                blockedUris = blockedUris,
            )
        } else {
            emptyList()
        }

        val indexedKeys = mediaStoreMatches.mapTo(hashSetOf()) { "${LibraryFilter.normalize(it.relativePath)}|${it.title}|${it.duration}" }
        val indexedPaths = mediaStoreMatches.mapTo(hashSetOf()) { "${LibraryFilter.normalize(it.relativePath)}${it.title}" }
        val safExtras = mutableListOf<Song>()
        val nowSec = System.currentTimeMillis() / 1000L
        for (doc in discoveredDocs) {
            currentCoroutineContext().ensureActive()
            val normFolder = LibraryFilter.normalize(doc.folderRelativePath)
            val fallbackTitle = doc.displayName.substringBeforeLast('.').ifBlank { doc.displayName }
            if (isExternalStorageDoc && !LibraryFilter.accepts(normFolder, 60_000L, settings.whitelist, settings.blacklist, false, 0, volume)) {
                continue
            }
            val alreadyInMediaStore = mediaStoreMatches.any { ms ->
                LibraryFilter.normalize(ms.relativePath) == normFolder &&
                    (ms.title.equals(fallbackTitle, ignoreCase = true) || ms.uri == doc.uri.toString())
            }
            if (alreadyInMediaStore) continue

            val extracted = extractSafAudioSong(doc, normFolder, volume.ifBlank { MediaStore.VOLUME_EXTERNAL_PRIMARY }, nowSec)
                ?: continue
            if (!LibraryFilter.acceptsDuration(extracted.duration, settings.durationFilter, settings.minimumSeconds)) {
                continue
            }
            val sig = "$normFolder|${extracted.title}|${extracted.duration}"
            if (sig !in indexedKeys && "$normFolder${extracted.title}" !in indexedPaths) {
                safExtras += extracted
            }
        }

        val combined = (mediaStoreMatches + safExtras)
        val collator = Collator.getInstance()
        PartialScanResult(
            volume = volume,
            relativePrefix = relativePrefix,
            folderSongs = combined.sortedWith { first, second -> collator.compare(first.title, second.title) },
        )
    }

    private suspend fun queryMediaStore(
        settings: Appearance,
        filenameMatcher: FilenameBlockMatcher = settings.filenameBlockRules.compile(),
        targetVolume: String? = null,
        relativePrefix: String? = null,
        blockedUris: Set<String> = emptySet(),
    ): List<Song> {
        val columns = arrayOf(
            Audio._ID, Audio.TITLE, Audio.ARTIST, Audio.ALBUM, Audio.ALBUM_ID, Audio.ARTIST_ID,
            Audio.DURATION, Audio.RELATIVE_PATH, Audio.DATE_ADDED, Audio.TRACK, Audio.VOLUME_NAME,
            Audio.YEAR, Audio.DATE_MODIFIED, Audio.COMPOSER, Audio.ALBUM_ARTIST, Audio.DISPLAY_NAME,
        )
        val songs = mutableListOf<Song>()
        val downloads by lazy(LazyThreadSafetyMode.NONE) {
            btm.m.auraplayer.download.MusicDownloads.downloadedSongs(context).associateBy { it.uri }
        }
        val extensions = AudioScanFormats.allowed(settings.scanComplexFormats)
        val collection = Audio.getContentUri(MediaStore.VOLUME_EXTERNAL)
        context.contentResolver.query(
            collection,
            columns,
            "${Audio.IS_MUSIC} != 0 AND ${Audio.IS_PENDING} = 0 AND ${Audio.IS_TRASHED} = 0",
            null,
            null,
        )?.use { cursor ->
            val ix = columns.map(cursor::getColumnIndexOrThrow)
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val volume = cursor.getString(ix[10]) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
                if (targetVolume != null && !volume.equals(targetVolume, ignoreCase = true)) continue
                val path = cursor.getString(ix[7]).orEmpty()
                val normalizedPath = LibraryFilter.normalize(path)
                if (!relativePrefix.isNullOrEmpty() && !normalizedPath.startsWith(relativePrefix, ignoreCase = true)) {
                    continue
                }
                val duration = cursor.getLong(ix[6])
                if (!LibraryFilter.accepts(path, duration, settings.whitelist, settings.blacklist, settings.durationFilter, settings.minimumSeconds, volume)) {
                    continue
                }
                val displayName = cursor.getString(ix[15]).orEmpty().ifBlank { path.trimEnd('/').substringAfterLast('/') }
                if (!AudioScanFormats.accepts(displayName, settings.scanComplexFormats)) continue
                if (filenameMatcher.blocks(displayName)) continue
                val id = cursor.getLong(ix[0])
                val albumId = cursor.getLong(ix[4])
                val modified = cursor.getLong(ix[12])
                val songCollection = Audio.getContentUri(volume)
                val songUri = ContentUris.withAppendedId(songCollection, id).toString()
                if (songUri in blockedUris) continue
                val albumArtUri = ContentUris.withAppendedId(Uri.parse("content://media/$volume/audio/albumart"), albumId).toString()
                val scanned = Song(
                    id = id,
                    title = cursor.getString(ix[1]).orEmpty(),
                    artist = cursor.getString(ix[2]).orEmpty(),
                    album = cursor.getString(ix[3]).orEmpty(),
                    albumId = albumId,
                    artistId = cursor.getLong(ix[5]),
                    duration = duration,
                    uri = songUri,
                    artwork = LocalAudioArtwork.uriFor(songUri = songUri, albumArtUri = albumArtUri, version = modified),
                    relativePath = normalizedPath,
                    added = cursor.getLong(ix[8]),
                    track = cursor.getInt(ix[9]),
                    volume = volume,
                    year = cursor.getInt(ix[11]),
                    modified = modified,
                    composer = cursor.getString(ix[13]).orEmpty(),
                    albumArtist = cursor.getString(ix[14]).orEmpty(),
                    fileName = displayName,
                )
                songs += if (scanned.artist.isBlank() || scanned.artist.equals("<unknown>", true)) {
                    scanned.withLocalCredits(downloads[songUri])
                } else scanned
            }
        }
        return songs
    }

    private data class SafAudioDoc(
        val uri: Uri,
        val displayName: String,
        val folderRelativePath: String,
        val externalRelativePath: String,
    )

    private suspend fun collectSafAudioDocs(
        treeUri: Uri,
        rootDocId: String,
        rootRelPath: String,
        allowedExtensions: Set<String>,
    ): List<SafAudioDoc> {
        val docs = mutableListOf<SafAudioDoc>()
        val queue = ArrayDeque<Pair<String, String>>()
        val visited = hashSetOf<String>()
        queue.addLast(rootDocId to rootRelPath)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        while (queue.isNotEmpty() && docs.size < 4000) {
            currentCoroutineContext().ensureActive()
            val (parentDocId, parentRel) = queue.removeFirst()
            if (!visited.add(parentDocId)) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (cursor.moveToNext() && docs.size < 4000) {
                        val childId = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        if (childId.isBlank()) continue
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            val subRel = if (name.isNotBlank()) "${parentRel}${name}/" else parentRel
                            queue.addLast(childId to subRel)
                        } else if (isAudioMimeOrExt(mime, name, allowedExtensions)) {
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                            val relFilePath = if (childId.contains(':')) {
                                childId.substringAfter(':').trimStart('/')
                            } else {
                                "${parentRel}${name}".trimStart('/')
                            }
                            docs += SafAudioDoc(
                                uri = docUri,
                                displayName = name.ifBlank { childId.substringAfterLast('/') },
                                folderRelativePath = parentRel,
                                externalRelativePath = relFilePath,
                            )
                        }
                    }
                }
            }
        }
        return docs
    }

    private fun isAudioMimeOrExt(mime: String, name: String, allowedExtensions: Set<String>): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) return ext in allowedExtensions
        return mime.startsWith("audio/", ignoreCase = true) || mime.equals("application/ogg", ignoreCase = true)
    }

    private fun extractSafAudioSong(
        doc: SafAudioDoc,
        normalizedFolder: String,
        volume: String,
        nowSec: Long,
    ): Song? {
        val retriever = MediaMetadataRetriever()
        var title = ""
        var artist = ""
        var album = ""
        var duration = 0L
        var track = 0
        var year = 0
        val ok = runCatching {
            retriever.setDataSource(context, doc.uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim()
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            track = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                ?.substringBefore('/')
                ?.toIntOrNull() ?: 0
            year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull() ?: 0
            true
        }.getOrDefault(false)
        runCatching { retriever.release() }
        if (!ok) return null
        val songUri = doc.uri.toString()
        val fallbackTitle = doc.displayName.substringBeforeLast('.').ifBlank { doc.displayName }
        return Song(
            id = stableManualSongId(songUri),
            title = title.ifBlank { fallbackTitle },
            artist = artist,
            album = album,
            duration = duration,
            uri = songUri,
            artwork = LocalAudioArtwork.uriFor(songUri = songUri, version = nowSec),
            relativePath = normalizedFolder,
            added = nowSec,
            track = track,
            volume = volume,
            year = year,
            modified = nowSec,
            fileName = doc.displayName,
        )
    }

    private suspend fun triggerMediaScanner(paths: List<String>) {
        if (paths.isEmpty()) return
        withTimeoutOrNull(4_500L) {
            suspendCancellableCoroutine<Unit> { continuation ->
                val remaining = AtomicInteger(paths.size)
                MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ ->
                    if (remaining.decrementAndGet() <= 0 && continuation.isActive) {
                        continuation.resume(Unit)
                    }
                }
            }
        }
    }
}

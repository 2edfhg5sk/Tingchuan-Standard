package btm.m.auraplayer.download

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.*
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.*
import btm.m.auraplayer.R
import btm.m.auraplayer.data.Song
import btm.m.auraplayer.data.verifyStagedAudio
import btm.m.auraplayer.data.SourceFailure
import btm.m.auraplayer.playback.DownloadSource
import btm.m.auraplayer.playback.PlaybackAudioCache
import btm.m.auraplayer.ui.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// The spatial tiers have no equivalent bitrate preset. Still inspect the container and duration.
internal fun platformDownloadTier(level: String): String? = when (level) {
    "standard" -> "128k"
    "higher" -> "192k"
    "exhigh" -> "320k"
    "lossless" -> "flac"
    "hires" -> "flac24bit"
    else -> null
}

/** DownloadManager owns network transfer; WorkManager durably owns conversion, tagging and publishing. */
object MusicDownloads {
    private val cachedDownloadIds = AtomicLong(0L)
    private fun prefs(context: Context) = context.getSharedPreferences("aura.downloads", Context.MODE_PRIVATE)
    internal fun completedPreferences(context: Context) = context.getSharedPreferences("aura.downloaded", Context.MODE_PRIVATE)

    fun isDownloaded(context: Context, song: Song, quality: btm.m.auraplayer.playback.StreamQuality): Boolean =
        completedPreferences(context).contains("${song.id}:${quality.level}")

    fun downloadedSongs(context: Context): List<Song> = decodeDownloads(completedPreferences(context).all.values)

    internal fun decodeDownloads(records: Collection<*>): List<Song> = decodeHistory(records).map { it.song }
    internal data class Saved(val completed: Long, val song: Song, val detail: String)
    internal fun history(context: Context) = decodeHistory(completedPreferences(context).all.values)
    internal fun decodeHistory(records: Collection<*>): List<Saved> = records.mapNotNull { value ->
        val text = value as? String ?: return@mapNotNull null
        runCatching {
            val o = JSONObject(text)
            val uri = o.getString("uri").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
            val detail = listOfNotNull(
                btm.m.auraplayer.data.AudioQuality.description(o.optString("measured")),
                o.optString("sourceName").takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            Saved(o.optLong("completed"), Song(o.getLong("id"), o.optString("title"), o.optString("artist"), o.optString("album"),
                o.optLong("albumId"), o.optLong("artistId"), o.optLong("duration"), uri,
                o.optString("artwork"), fileName=o.optString("fileName"), relativePath = o.optString("relativePath","Music/Aura Player/"), cloud = false,
                artists = btm.m.auraplayer.data.decodeSongArtists(o.optString("artists"))), detail)
        }.getOrNull()
    }.sortedWith(compareByDescending<Saved> { it.completed }.thenBy { it.song.uri })
        .distinctBy { it.song.uri }

    internal fun markDownloaded(context: Context, song: Song, quality: String, publishedUri: String,
                                measured: String? = null, sourceName: String? = null, sourcePlatform: String? = null) {
        check(completedPreferences(context).edit().putString("${song.id}:$quality", JSONObject().apply {
            measured?.let { put("measured", it) }
            sourceName?.let { put("sourceName", it.take(48)) }
            sourcePlatform?.let { put("sourcePlatform", it) }
            put("id", song.id); put("title", song.title); put("artist", song.artist); put("album", song.album)
            put("albumId", song.albumId); put("artistId", song.artistId); put("duration", song.duration)
            put("completed",System.currentTimeMillis()); put("uri", publishedUri); put("fileName",song.fileName); put("relativePath","Music/听川/"); put("artwork", song.artwork); put("artists", btm.m.auraplayer.data.encodeSongArtists(song.artists))
        }.toString()).commit())
    }

    internal fun markDownloaded(context: Context, info: JSONObject, publishedUri: String) {
        markDownloaded(context, Song(info.getLong("id"), info.optString("title"), info.optString("artist"), info.optString("album"),
            info.optLong("albumId"), info.optLong("artistId"), info.optLong("duration"), publishedUri, info.optString("artwork"), fileName=info.optString("fileName"),
            artists = btm.m.auraplayer.data.decodeSongArtists(info.optString("artists"))), info.optString("quality"), publishedUri,
            measured = info.optString("measured").takeIf(String::isNotBlank), sourcePlatform = "netease")
    }
    internal data class Transfer(val id:Long,val title:String,val detail:String,val cancellable:Boolean)
    internal fun transfers(c:Context):List<Transfer> {
        val tasks=prefs(c).all.mapNotNull { (key,v) ->
            val id=key.toLongOrNull() ?: return@mapNotNull null
            runCatching { id to JSONObject(v.toString()) }.getOrNull()
        }.sortedByDescending { it.second.optLong("started") }
        val ids=tasks.map { it.first }.filter { it>=0 }.toLongArray()
        val stages=mutableMapOf<Long,Pair<String,Boolean>>()
        if(ids.isNotEmpty()) runCatching {
            c.getSystemService(DownloadManager::class.java).query(DownloadManager.Query().setFilterById(*ids))?.use { cursor ->
                fun number(key:String)=cursor.getLong(cursor.getColumnIndexOrThrow(key))
                while(cursor.moveToNext()) {
                    val size=number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val bytes=number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    stages[number(DownloadManager.COLUMN_ID)]=when(number(DownloadManager.COLUMN_STATUS).toInt()) {
                        DownloadManager.STATUS_PENDING -> "等待下载" to true
                        DownloadManager.STATUS_RUNNING -> (if(size>0) "下载中 · ${bytes*100/size}%" else "下载中 · ${bytes/1024} KB") to true
                        DownloadManager.STATUS_PAUSED -> "等待系统恢复" to true
                        DownloadManager.STATUS_FAILED -> "下载失败" to false
                        else -> "整理标签并写入音乐库" to false
                    }
                }
            }
        }
        return tasks.map { (id,o) ->
            val pair=if (o.optBoolean("publishing")) "整理标签并写入音乐库" to false else stages[id] ?: ((if(id<0) "从缓存写入" else "等待系统处理") to false)
            Transfer(id,o.optString("title"),"网易云 · ${o.optString("quality")} · ${pair.first}",pair.second)
        }
    }
    @Synchronized internal fun cancelTransfer(c:Context,id:Long) {
        if(id<=0 || transfers(c).none { it.id==id && it.cancellable }) return
        if (record(c, id)?.optBoolean("publishing") != false) return
        remove(c,id)
        WorkManager.getInstance(c).cancelUniqueWork("music-download-$id")
        c.getSystemService(DownloadManager::class.java).remove(id)
    }
    // The worker and cancel button must agree on ownership before any media is published.
    @Synchronized internal fun beginPublish(c: Context, id: Long): Boolean {
        val current = record(c, id) ?: return false
        if (!current.optBoolean("publishing")) save(c, id, current.put("publishing", true))
        return true
    }
    @Synchronized fun enqueue(context: Context, song: Song, source: DownloadSource): Long {
        for((key,value) in prefs(context).all) {
            val old=runCatching { JSONObject(value.toString()) }.getOrNull() ?: continue
            if(old.optLong("id")==song.id && old.optString("quality")==source.quality.level) key.toLongOrNull()?.let { return it }
        }
        val cacheKey = PlaybackAudioCache.key(context, song.id, source.quality)
        val cachedId = -(System.currentTimeMillis() * 1000L + (cachedDownloadIds.incrementAndGet() % 1000L))
        val cached = File(context.cacheDir, "download-cache-$cachedId.source")
        if (PlaybackAudioCache.copyIfFullyCached(context, cacheKey, cached)) {
            val record = downloadRecord(song, source, cached.name, cachedSource = cached.absolutePath)
            check(prefs(context).edit().putString("$cachedId", record.toString()).commit())
            schedule(context, cachedId)
            return cachedId
        }
        val name = "aura-${song.id}-${System.currentTimeMillis()}.source"
        val manager = context.getSystemService(DownloadManager::class.java)
        val request = DownloadManager.Request(Uri.parse(source.url))
            .setTitle(song.title).setDescription(song.artist)
            .addRequestHeader("Referer", "https://music.163.com/")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, name)
        val id = manager.enqueue(request)
        val record = downloadRecord(song, source, name)
        if (!prefs(context).edit().putString("$id", record.toString()).commit()) {
            manager.remove(id); error("DOWNLOAD_SAVE_FAILED")
        }
        schedule(context, id, delay = 3)
        return id
    }
    fun schedule(context: Context, id: Long, delay: Long = 0) {
        if (!prefs(context).contains("$id")) return
        val request = OneTimeWorkRequestBuilder<MusicDownloadWorker>().setInputData(workDataOf("downloadId" to id))
            .setInitialDelay(delay, TimeUnit.SECONDS).setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("music-download-$id", ExistingWorkPolicy.KEEP, request)
    }
    fun resume(context: Context) { prefs(context).all.keys.mapNotNull(String::toLongOrNull).forEach { schedule(context, it) } }
    internal fun record(context: Context, id: Long): JSONObject? = prefs(context).getString("$id", null)?.let(::JSONObject)
    internal fun save(context: Context, id: Long, value: JSONObject) { check(prefs(context).edit().putString("$id", value.toString()).commit()) }
    internal fun remove(context: Context, id: Long) { prefs(context).edit().remove("$id").commit() }

    private fun downloadRecord(song: Song, source: DownloadSource, name: String, cachedSource: String? = null) =
        JSONObject().put("id", song.id).put("title", song.title).put("artist", song.artist)
            .put("album", song.album).put("albumId", song.albumId).put("artistId", song.artistId).put("duration", song.duration)
            .put("artwork", song.artwork).put("track", song.track).put("year", song.year)
            .put("artists", btm.m.auraplayer.data.encodeSongArtists(song.artists))
            .put("quality", source.quality.level).put("codec", source.codec).put("name", name)
            .put("cachedSource", cachedSource ?: "").put("started", System.currentTimeMillis())
}

class DownloadCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) MusicDownloads.schedule(context, intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1))
    }
}

class MusicDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val id = inputData.getLong("downloadId", -1)
        val info = MusicDownloads.record(context, id) ?: return@withContext Result.success()
        val manager = context.getSystemService(DownloadManager::class.java)
        val cachedSource = info.optString("cachedSource").takeIf(String::isNotBlank)
        val status = if (cachedSource != null) DownloadManager.STATUS_SUCCESSFUL else manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else null
        }
        if (status in setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED)) return@withContext Result.retry()
        if (!MusicDownloads.beginPublish(context, id)) return@withContext Result.success()
        info.put("publishing", true)
        val source = cachedSource?.let(::File) ?: File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), info.getString("name"))
        val decoded = File(context.cacheDir, "download-$id.decoded")
        val tagged = File(context.cacheDir, "download-$id.tagged")
        val resolver = context.contentResolver
        var row = info.optString("published").takeIf { it.isNotBlank() }?.let(Uri::parse)
        var verifyPublication = row != null
        try {
            // Only a definite IS_PENDING row may be overwritten. A transient query or
            // history failure must never remove a file already visible in the library.
            row?.let { uri ->
                val previous = publication(context, uri)
                when {
                    previous == null -> row = null
                    !previous.pending -> {
                        MusicDownloads.markDownloaded(context, info.put("fileName", previous.name), uri.toString())
                        source.delete()
                        MusicDownloads.remove(context, id)
                        return@withContext Result.success()
                    }
                }
                verifyPublication = false
            }
            check(status == DownloadManager.STATUS_SUCCESSFUL && source.isFile) { "DOWNLOAD_FAILED" }
            val audio = AudioFileTools.decode(source, decoded, MusicTags(info.optString("title"), info.optString("artist"), info.optString("album"), info.optInt("track"), info.optInt("year")))
            val cover = audio.cover.takeIf { it.isNotEmpty() } ?: loadCover(info.optString("artwork"))
            AudioFileTools.writeTags(audio, tagged, cover)
            val tier = platformDownloadTier(info.optString("quality"))
            val verified = verifyStagedAudio(tagged, info.optLong("duration"), tier, flexible = false)
            if (verified.extension != audio.codec) throw SourceFailure("文件格式与音轨不符，未保存")
            info.put("measured", verified.measured)
            val title = "${audio.tags.artist} - ${audio.tags.title}".replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(150)
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "$title.${audio.codec}")
                put(MediaStore.Audio.Media.MIME_TYPE, if (audio.codec == "flac") "audio/flac" else "audio/mpeg")
                put(MediaStore.Audio.Media.TITLE, audio.tags.title); put(MediaStore.Audio.Media.ARTIST, audio.tags.artist)
                put(MediaStore.Audio.Media.ALBUM, audio.tags.album)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/听川/"); put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = row ?: resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: error("MEDIASTORE_INSERT_FAILED")
            row = uri
            MusicDownloads.save(context, id, info.put("published", uri.toString()).put("fileName","$title.${audio.codec}"))
            // A previous process may have written only part of this private row.
            checkNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                tagged.inputStream().use { input -> check(input.copyTo(output) == tagged.length()) }
            }
            verifyPublication = true
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)==1) { "PUBLISH_FAILED" }
            val saved = checkNotNull(publication(context, uri))
            check(!saved.pending)
            MusicDownloads.markDownloaded(context, info.put("fileName", saved.name), uri.toString())
            notify(context, id, info.optString("title"), tr("download_complete", "下载完成，已保存到 Music/听川"), uri,
                if (audio.codec == "flac") "audio/flac" else "audio/mpeg")
            source.delete(); MusicDownloads.remove(context, id)
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.e("AuraDownload", "Download conversion failed ($id)" + " " + btm.m.auraplayer.data.DiagnosticPrivacy.scrub(e.stackTraceToString()))
            if (verifyPublication && info.optInt("publicationRetries") < 3) {
                info.put("publicationRetries", info.optInt("publicationRetries") + 1)
                if (runCatching { MusicDownloads.save(context, id, info) }.isSuccess) return@withContext Result.retry()
            }
            row?.let { uri ->
                runCatching {
                    if (publication(context, uri)?.pending == true) resolver.delete(uri, null, null)
                }
            }
            val message = (e as? SourceFailure)?.message ?: tr("download_failed", "下载或处理失败，请重新选择音质下载")
            notify(context, id, info.optString("title"), message)
            source.delete(); MusicDownloads.remove(context, id)
            Result.failure()
        } finally { decoded.delete(); tagged.delete() }
    }
    private data class Publication(val pending: Boolean, val name: String)

    private fun publication(context: Context, uri: Uri): Publication? {
        val columns = arrayOf(MediaStore.Audio.Media.IS_PENDING, MediaStore.Audio.Media.DISPLAY_NAME)
        val result = checkNotNull(context.contentResolver.query(uri, columns, null, null, null))
        return result.use { cursor ->
            if (!cursor.moveToFirst()) null
            else Publication(cursor.getInt(0) != 0, checkNotNull(cursor.getString(1)))
        }
    }

    private fun loadCover(url: String): ByteArray {
        if (!url.startsWith("https://")) return byteArrayOf()
        return runCatching {
            OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build().newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return@use byteArrayOf()
                val input = response.body?.byteStream() ?: return@use byteArrayOf()
                input.use { it.readNBytes(8 * 1024 * 1024 + 1).takeIf { bytes -> bytes.size <= 8 * 1024 * 1024 } ?: byteArrayOf() }
            }
        }.getOrDefault(byteArrayOf())
    }
    private fun notify(context: Context, id: Long, title: String, text: String, uri: Uri? = null, mime: String? = null) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("music-downloads", tr("downloads", "音乐下载"), NotificationManager.IMPORTANCE_DEFAULT))
        runCatching {
            val notification = NotificationCompat.Builder(context, "music-downloads").setSmallIcon(R.drawable.ic_sonora_status)
                .setContentTitle(title).setContentText(text).setAutoCancel(true)
            if (uri != null) notification.setContentIntent(android.app.PendingIntent.getActivity(context, id.toInt(),
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), android.app.PendingIntent.FLAG_IMMUTABLE))
            manager.notify(id.toInt(), notification.build())
        }
    }
}

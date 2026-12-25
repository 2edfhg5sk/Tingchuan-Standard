// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.*

/** Only app-owned files can become a wallpaper. Picker URIs are never passed to the player. */
internal object HomeMotion {
    // Keep the existing targets in place. The fifth dropdown item must never write to GLOBAL.
    const val SEARCH = 3
    const val GLOBAL = 4
    const val INTRO = 5
    const val SETTINGS = 6
    val pageSlots = listOf(0, 1, 2, SEARCH, SETTINGS)
    val extraPages = pageSlots.drop(1)

    const val maxBytes = 64 * 1024 * 1024
    private val validKey = Regex("[a-f0-9]{32}\\.(mp4|gif|webp|jpg|png)")
    fun valid(key: String) = validKey.matches(key)
    fun opacity(percent: Int) = percent.coerceIn(10, 100) / 100f
    fun fits(w: Int, h: Int) = w in 1..3840 && h in 1..3840 && w.toLong() * h <= 3840L * 2160L

    fun copyLimited(input: InputStream, output: OutputStream, limit: Int = maxBytes) {
        val buf = ByteArray(65536)
        var size = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            require(n > 0 && n <= limit - size) { "SIZE" }
            output.write(buf, 0, n)
            size += n
        }
        require(size > 0)
    }

    private fun dir(context: Context) = File(context.noBackupFilesDir, "home-motion")
    fun file(context: Context, key: String): File? =
        if (valid(key)) File(dir(context), key) else null

    fun remove(context: Context, key: String) {
        val source = file(context, key) ?: return
        source.delete()
        File(source.path + ".jpg").delete()
    }

    private fun videoPoster(file: File): Bitmap = MediaMetadataRetriever().use { reader ->
        reader.setDataSource(file.path)
        fun number(key: Int) = reader.extractMetadata(key)?.toIntOrNull() ?: 0
        val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        require(fits(w,h) && number(MediaMetadataRetriever.METADATA_KEY_DURATION) > 0)
        checkNotNull(reader.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 960))
    }

    private fun rasterPoster(file: File): Bitmap {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        require(fits(opts.outWidth, opts.outHeight))
        opts.inJustDecodeBounds = false
        while (maxOf(opts.outWidth,opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 1440)
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        return checkNotNull(BitmapFactory.decodeFile(file.path,opts))
    }

    suspend fun importFile(context: Context, uri: Uri, animationOnly: Boolean = false): String {
        require(uri.scheme == "content")
        val folder = dir(context).apply { check(isDirectory || mkdir()) }
        val id = UUID.randomUUID().toString().replace("-", "")
        val stage = File(folder, "$id.part")
        var saved = false
        var key = ""
        try {
            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                stage.outputStream().use { output -> copyLimited(input, output) }
            }
            currentCoroutineContext().ensureActive()
            val head = stage.inputStream().use { String(it.readNBytes(12), Charsets.ISO_8859_1) }
            val extension = when {
                head.startsWith("\u00ff\u00d8") -> "jpg"
                head.startsWith("\u0089PNG") -> "png"
                head.startsWith("GIF8") -> "gif"
                head.startsWith("RIFF") && head.endsWith("WEBP") -> "webp"
                head.length == 12 && head.substring(4,8) == "ftyp" -> "mp4"
                else -> error("FORMAT")
            }
            key = "$id.$extension"
            val target = checkNotNull(file(context,key))
            check(stage.renameTo(target))
            if (animationOnly && extension != "mp4") {
                val drawable = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(target)) { decoder, info, _ ->
                    require(fits(info.size.width, info.size.height))
                    decoder.setTargetSampleSize(4)
                }
                require(drawable is android.graphics.drawable.AnimatedImageDrawable) { "ANIMATION" }
            }
            val poster = if (extension == "mp4") videoPoster(target) else rasterPoster(target)
            try {
                File(target.path + ".jpg").outputStream().use { check(poster.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            } finally { poster.recycle() }
            currentCoroutineContext().ensureActive()
            saved = true
            return key
        } finally {
            stage.delete()
            if (!saved) remove(context,key)
        }
    }
}

internal fun Appearance.motionAt(slot: Int) = when(slot) {
    0 -> motionKey
    HomeMotion.GLOBAL -> globalMotion
    HomeMotion.INTRO -> introMotion
    else -> pageMotions.getOrNull(HomeMotion.extraPages.indexOf(slot)).orEmpty()
}

internal fun Appearance.usesMotion(key: String): Boolean = key.isNotBlank() &&
    (key == motionKey || key == globalMotion || key == introMotion || key in pageMotions)

private fun Appearance.hasOwnWallpaper(slot: Int) = slot in HomeMotion.pageSlots &&
    (slot != 0 || motionEnabled) && HomeMotion.valid(motionAt(slot))

internal fun Appearance.wallpaper(slot: Int): String = when {
    slot !in HomeMotion.pageSlots -> ""
    hasOwnWallpaper(slot) -> motionAt(slot)
    else -> globalMotion.takeIf(HomeMotion::valid).orEmpty()
}

internal fun Appearance.withMotion(slot: Int, key: String) = when(slot) {
    0 -> copy(motionKey = key, motionEnabled = key.isNotEmpty())
    HomeMotion.GLOBAL -> copy(globalMotion = key)
    HomeMotion.INTRO -> copy(introMotion = key, introStyle = when {
        key.isNotBlank() -> IntroTiming.CUSTOM
        introStyle == IntroTiming.CUSTOM -> 0
        else -> introStyle
    })
    in HomeMotion.extraPages -> copy(pageMotions = HomeMotion.extraPages.map { if (it == slot) key else motionAt(it) })
    else -> this
}

internal fun Appearance.pageOpacity(slot: Int) =
    (pageStrength.getOrNull(HomeMotion.pageSlots.indexOf(slot)) ?: motionStrength).coerceIn(10, 100)

internal fun Appearance.withPageOpacity(slot: Int, opacity: Int): Appearance {
    if (slot !in HomeMotion.pageSlots) return this
    return copy(pageStrength = HomeMotion.pageSlots.map { if (it == slot) opacity.coerceIn(10,100) else pageOpacity(it) })
}

internal fun Appearance.strengthFor(slot: Int) = if (hasOwnWallpaper(slot)) pageOpacity(slot) else motionStrength

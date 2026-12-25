// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.update

import android.content.Context
import btm.m.auraplayer.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class TingAnnouncement(
    val id: Long,
    val title: String,
    val content: String,
    val kind: String,
    val linkUrl: String,
    val publishedAt: String,
)

/** Client for the update site's popup announcements and per-device read receipts. */
internal object TingAnnouncements {
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    internal fun deviceId(c: Context): String = TingDevice.id(c)

    internal fun parse(raw: String): List<TingAnnouncement> {
        val root = JSONObject(raw)
        val items = root.optJSONArray("items") ?: return emptyList()
        val result = ArrayList<TingAnnouncement>(minOf(items.length(), 3))
        for (i in 0 until items.length()) {
            if (result.size >= 3) break
            val o = items.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            val title = o.optString("title").trim().take(120)
            val content = o.optString("content").trim().take(4000)
            if (id <= 0L || title.isBlank() || content.isBlank()) continue
            val link = o.optString("linkUrl").trim().takeIf {
                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
            }.orEmpty()
            result.add(
                TingAnnouncement(
                    id = id,
                    title = title,
                    content = content,
                    kind = o.optString("kind").take(20).ifBlank { "notice" },
                    linkUrl = link,
                    publishedAt = o.optString("publishedAt").ifBlank { o.optString("createdAt") }.take(40),
                )
            )
        }
        return result
    }

    suspend fun fetch(c: Context): List<TingAnnouncement> = withContext(Dispatchers.IO) {
        val address = TingUpdate.url("announcements/popup", BuildConfig.VERSION_NAME).newBuilder()
            .addQueryParameter("deviceId", deviceId(c))
            .build()
        val request = Request.Builder().url(address).get().build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val body = response.body?.string().orEmpty()
            parse(body)
        }
    }

    suspend fun markSeen(c: Context, ids: List<Long>): Boolean = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext false
        val array = JSONArray()
        ids.distinct().take(20).forEach(array::put)
        val payload = JSONObject()
            .put("ids", array)
            .put("platform", "android")
            .put("version", BuildConfig.VERSION_NAME)
            .put("deviceId", deviceId(c))
            .toString()
        val request = Request.Builder()
            .url(TingUpdate.url("announcements/seen", BuildConfig.VERSION_NAME))
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { it.isSuccessful }
    }
}

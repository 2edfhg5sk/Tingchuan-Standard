package btm.m.auraplayer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import coil3.Extras
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.size.Dimension
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

private val OriginalCloudArtwork = Extras.Key(default = false)

internal fun ImageRequest.Builder.useOriginalCloudArtwork() {
    extras[OriginalCloudArtwork] = true
}

/** Network classification and shared HTTP clients for cloud traffic optimization. */
object NetworkTrafficPolicy {
    fun isMetered(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return cm.isActiveNetworkMetered
        val caps = cm.getNetworkCapabilities(network) ?: return cm.isActiveNetworkMetered
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return true
        cm.isActiveNetworkMetered
    }.getOrDefault(false)
}

internal fun playbackAddresses(answers:List<java.net.InetAddress>, publicV6:Boolean):List<java.net.InetAddress> {
    val v4=answers.filterIsInstance<java.net.Inet4Address>()
    if (publicV6 || v4.isEmpty()) return answers
    // ULA-only emulators may return a dozen AAAA records without an IPv6 uplink.
    // Keep a v6 fallback for networks that translate local addresses.
    return v4 + answers.filterIsInstance<java.net.Inet6Address>().take(1)
}

internal fun playbackHttp(context:Context):OkHttpClient {
    val cm=context.applicationContext.getSystemService(ConnectivityManager::class.java)
    val base=CloudHttpClient.media
    // Playback has a retry/fallback path. Do not spend the shared 25s
    // artwork/download timeout waiting for the first byte of a resumed range.
    return base.newBuilder().connectTimeout(4,TimeUnit.SECONDS)
        .readTimeout(6,TimeUnit.SECONDS)
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname:String):List<java.net.InetAddress> {
                val answers=base.dns.lookup(hostname)
                val links=runCatching { cm?.activeNetwork?.let { cm.getLinkProperties(it) } }.getOrNull()
                    ?: return answers
                val publicV6=links.linkAddresses.any {
                    val ip=it.address
                    ip is java.net.Inet6Address && (ip.address[0].toInt() and 0xe0)==0x20
                }
                return playbackAddresses(answers,publicV6)
            }
        }).build()
}

object CloudHttpClient {
    private val pool = ConnectionPool(8, 5, TimeUnit.MINUTES)

    /** Shared client for NetEase / QQ JSON endpoints (preserves followRedirects = false). */
    val api: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(CatalogueCalls)
            .connectionPool(pool)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    /** Shared client for CDN media streams, artwork, and downloads. */
    val media: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(pool)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .addNetworkInterceptor(WorkshopClient.scopedAuth)
            .build()
    }
}

/** Normalizes NetEase / QQ cover URLs into two canonical size tiers to eliminate raw 2-8 MB cover downloads. */
object CloudImageUrl {
    const val THUMBNAIL_TIER_PX = 300
    const val DETAIL_TIER_PX = 800
    private const val THUMBNAIL_THRESHOLD_PX = 360

    fun tierForPixels(maxDimensionPx: Int): Int =
        if (maxDimensionPx in 1..THUMBNAIL_THRESHOLD_PX) THUMBNAIL_TIER_PX else DETAIL_TIER_PX

    internal fun originalForExport(rawUrl: String): String {
        val uri = Uri.parse(rawUrl)
        val host = uri.host?.lowercase().orEmpty()
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return rawUrl
        if ((host == "y.qq.com" || host == "y.gtimg.cn") &&
            uri.encodedPath?.startsWith("/music/photo_new/T002R") == true
        ) {
            val path = uri.encodedPath.orEmpty().replaceFirst(QQ_COVER_SIZE, "T002R0x0M000")
            return uri.buildUpon().scheme("https").encodedPath(path).build().toString()
        }
        if (host != "music.126.net" && !host.endsWith(".music.126.net")) return rawUrl
        val builder = uri.buildUpon().scheme("https")
        val resizeKeys = setOf("param", "imageview", "imageview2")
        val originalQuery = uri.encodedQuery?.split('&')?.filterNot {
            it.substringBefore('=').substringBefore('/').lowercase() in resizeKeys
        }
        builder.encodedQuery(originalQuery.orEmpty().joinToString("&").ifEmpty { null })
        return builder.build().toString()
    }

    private val QQ_COVER_SIZE = Regex("T002R\\d+x\\d+M000")

    fun resizeForTarget(rawUrl: String, maxDimensionPx: Int): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return rawUrl
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return rawUrl
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return rawUrl
        val host = uri.host?.lowercase().orEmpty()
        val tier = tierForPixels(maxDimensionPx)

        if (host.endsWith(".music.126.net") || host == "music.126.net") {
            val base = if (lower.startsWith("http://")) "https://" + trimmed.removePrefix("http://") else trimmed
            val parsed = runCatching { Uri.parse(base) }.getOrNull() ?: return base
            if (parsed.getQueryParameter("param") != null) return base
            // Skip if URL already carries explicit image processing query or path directives.
            if (parsed.getQueryParameter("imageView") != null) return base
            return parsed.buildUpon()
                .appendQueryParameter("param", "${tier}y${tier}")
                .build()
                .toString()
        }

        if (host == "y.qq.com" && trimmed.contains("/music/photo_new/T002R500x500M000") && tier == THUMBNAIL_TIER_PX) {
            return trimmed.replaceFirst("http://", "https://")
                .replace("/music/photo_new/T002R500x500M000", "/music/photo_new/T002R300x300M000")
        }

        return rawUrl
    }
}

/** Coil pipeline interceptor that downsizes cloud cover URLs to match the requested view dimensions. */
internal class CloudImageResizeInterceptor : Interceptor {
    // Resolve only visible requests. Stripe identical keys onto the same lock and bound concurrent I/O.
    private val locks = Array(4) { Mutex() }
    private val images = android.util.LruCache<String,String>(512)
    private suspend fun lookup(key:String):String? = locks[key.hashCode() and 3].withLock {
        images.get(key) ?: withContext(Dispatchers.IO) {
            try { KuwoClient.resolveImage(key)?.also { images.put(key,it) } }
            catch (_:java.io.IOException) { null }
            catch (_:org.json.JSONException) { null }
        }
    }
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val data = request.data
        val raw = when (data) {
            is String -> data
            is Uri -> data.toString()
            else -> null
        } ?: return chain.proceed()

        val maxDim = maxOf(
            (chain.size.width as? Dimension.Pixels)?.px ?: 0,
            (chain.size.height as? Dimension.Pixels)?.px ?: 0,
        )
        val resized = if (raw.startsWith("kuwo-cover://") || raw.startsWith("kuwo-chart://")) lookup(raw) ?: return chain.proceed()
        else if (request.getExtra(OriginalCloudArtwork)) CloudImageUrl.originalForExport(raw)
        else CloudImageUrl.resizeForTarget(raw, maxDim)
        if (resized == raw) return chain.proceed()

        val nextData: Any = if (data is Uri) Uri.parse(resized) else resized
        val updated = request.newBuilder().data(nextData).build()
        return chain.withRequest(updated).proceed()
    }
}

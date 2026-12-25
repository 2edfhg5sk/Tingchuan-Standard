// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import btm.m.auraplayer.AuraApplication
import java.util.concurrent.atomic.AtomicLong

/** Shared by the UI and the service. Metadata contains the original queue identity, never a playable URL. */
internal object InputTransport {
    private val serial = AtomicLong(System.nanoTime() ushr 10)
    fun nextId(): Long = serial.incrementAndGet()

    fun scriptUri(app: AuraApplication, hit: Song, tag: String, original: Song? = null,
                  recording: Song? = null, target: btm.m.auraplayer.playback.StreamQuality? = null): Uri {
        if (original != null) btm.m.auraplayer.playback.ReplayCache.bind(app,tag,original,recording ?: original,hit,target)
        val parsed = Uri.parse(hit.uri)
        FusionScript.bindHeaders(tag, hit)
        val consent = FusionScript.sources(app).firstOrNull { it.tag == hit.provider }
            ?.let { it.httpConsent && SourceRepair.supportsHttp(it) } == true
        val flags = buildString {
            if (parsed.scheme.equals("http", true)) append(";h=1")
            if (consent) append(";c=1")
        }
        return parsed.buildUpon().scheme("scriptmedia").fragment(tag + flags).build()
    }

    private fun configuration(app:AuraApplication):String {
        val prefs=app.getSharedPreferences("fusion.tools",0)
        val state=listOf(RoutePolicy.get(app),ListeningGoal.get(app),prefs.getBoolean("match",true),
            prefs.getBoolean(RoutePolicy.FAST,false), app.settings.value.activePlatforms,
            FusionScript.playbackPlugins(app).map { it.id to it.revision })
        return CloudMetadataCache.digest(state.toString())
    }

    fun canAdopt(app:AuraApplication,item:MediaItem):Boolean {
        val extras=item.mediaMetadata.extras ?:return false
        if (!extras.getBoolean("initialInput") || app.settings.value.cloudDisabled ||
            extras.getString("queuedConfig")!=configuration(app)) return false
        val route=app.returnRoutes.get(extras.getLong("transportId"),item.mediaId) ?:return false
        if (!route.tag.startsWith("script:") || route.tag!=extras.getString("sourceTag"))return false
        val uri=item.localConfiguration?.uri ?:return false
        if (!btm.m.auraplayer.playback.ReplayCache.belongsTo(app,uri,route))return false
        return FusionScript.stagedValid(app,route,extras.getString("routeDigest") ?: return false)
    }

    fun routed(app: AuraApplication, base: MediaItem, song: Song, recording: Song, hit: Song, token: Long,
               attempted: Set<String> = emptySet(), alternateTier: Boolean = false, preference: String? = null): MediaItem {
        app.returnRoutes.put(token, ReturnRoutes.Route(song, recording, hit.provider, false))
        val quality = FusionScript.automaticQuality(app, song)
        val extras = Bundle(base.mediaMetadata.extras ?: Bundle()).apply {
            putLong("transportId", token)
            putLong("sourceAttempt", token)
            putString("sourceTag", hit.provider)
            val digest=FusionScript.routeDigest(hit)
            putString("routeDigest",digest)
            SourceHealth.live.operation(hit.provider.removePrefix("script:"),digest)?.let { putString("sourceOp",it) }
            putString("restartUri", getString("restartUri") ?: base.localConfiguration?.uri
                ?.takeIf { it.scheme == "aura" }?.toString() ?: song.uri)
            putString("fallbackPreference", preference ?: quality.target.level)
            putBoolean("initialInput", true)
            putString("queuedConfig",configuration(app))
            putString("automaticQuality", quality.key)
            putBoolean("alternateTier", alternateTier)
            putStringArrayList("sourceChain", ArrayList(attempted + hit.sourceAttempts + hit.provider))
        }
        return base.buildUpon().setUri(scriptUri(app, hit, "input-$token",song,recording,quality.target))
            .setMediaMetadata(base.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    // Fresh transport selection must not inherit the previous attempt's chain, tier or headers.
    fun original(item: MediaItem): MediaItem {
        val old = item.mediaMetadata.extras ?: return item
        val uri = old.getString("restartUri")?.takeIf { it.startsWith("aura://") }
            ?: item.localConfiguration?.uri?.takeIf { it.scheme == "aura" && old.getBoolean("serviceExhausted") }?.toString()
            ?: return item
        val extras = Bundle(old)
        for (key in listOf("transportId", "sourceAttempt", "sourceTag", "routeDigest", "sourceOp", "restartUri",
                "fallbackPreference", "initialInput", "queuedConfig", "automaticQuality", "alternateTier", "sourceChain",
                "inputCode", "inputRequest", "rejectedSources", "manualDecode", "serviceExhausted")) extras.remove(key)
        return item.buildUpon().setUri(uri).setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    fun guest(app: AuraApplication, song: Song): Boolean = when {
        song.netease -> app.accountsState.activeAccount == null
        song.isQq -> app.qqAccountsState.activeAccount == null && app.qqCookie.isBlank() && app.qqUin.isBlank()
        song.isCatalog -> {
            val prefs = CatalogClient.prefs(app)
            val id = song.provider
            !prefs.getBoolean("$id.saved", false) || (id == KG || id == KG_APP) &&
                prefs.getString("$id.uid", null).let { it.isNullOrBlank() || it == "null" }
        }
        else -> false
    }
}

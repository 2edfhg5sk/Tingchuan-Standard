// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.audio.FadingPlayer
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

/** Playback-only queue owner while the process has no Activity. All commits run on the player thread. */
internal class ServiceInputs(
    private val app: AuraApplication,
    private val player: ExoPlayer,
    private val transport: FadingPlayer,
    private val scope: CoroutineScope,
    private val row: (MediaItem) -> Song,
    private val owns: () -> Boolean,
    private val reader: () -> androidx.media3.datasource.DataSource,
    private val settled: () -> Unit,
) {
    private var pending: Job? = null
    val requested: Boolean get() = pending?.isActive == true
    private val state=QueueRecovery(app.skipHistory.recent) { android.os.SystemClock.elapsedRealtime() }
    private val networkRetry=ConnectionRetry()
    private var stable:Job?=null
    private var revision=0L
    private val prefs get()=app.getSharedPreferences("fusion.tools",0)
    fun cancel() {
        state.cancel()
        pending?.cancel()
        pending=null
        stable?.cancel()
        stable=null
    }
    fun changed() { revision++ }
    fun transition(natural:Boolean) {
        if(!owns())return
        val next=player.queueSlot()
        if(natural || state.target!=next) {
            cancel()
            networkRetry.reset()
            state.transition(next,natural)
        }
    }
    fun progress() {
        stable?.cancel()
        if(!owns() || !player.isPlaying)return
        val slot=player.queueSlot() ?:return
        stable=scope.launch {
            val at=player.currentPosition
            delay(10_000)
            if(owns() && player.isPlaying && player.queueSlot()==slot && player.currentPosition-at>=5000) {
                state.stable(slot)
                networkRetry.reset()
            }
        }
    }
    private fun runPending(block:suspend CoroutineScope.()->Unit) {
        val work=scope.launch(start=CoroutineStart.LAZY,block=block)
        pending=work
        work.invokeOnCompletion { if(pending===work)pending=null }
        work.start()
    }

    private fun eligible(song: Song, policy: RoutePolicy): Int {
        if (!song.cloud || policy == RoutePolicy.PLATFORM || app.settings.value.cloudDisabled ||
            MixRank.source(song) !in app.settings.value.activePlatforms) return 0
        val count = PlaybackInputs.count(app, song)
        return if (count > 0 && (policy.prefersSources || InputTransport.guest(app, song) ||
                PlaybackInputs.warm(app, song) != null)) count else 0
    }

    fun prefers(item: MediaItem): Boolean = item.localConfiguration?.uri?.scheme == "aura" &&
        item.mediaMetadata.extras?.containsKey("transportId") != true &&
        item.mediaMetadata.extras?.containsKey("rejectedSources") != true &&
        item.mediaMetadata.extras?.getBoolean("serviceExhausted") != true &&
        eligible(row(item), RoutePolicy.get(app)) > 0

    private suspend fun resolve(base: MediaItem, policy: RoutePolicy, count: Int, skip: Set<String>,
                                prior: Song? = null, digest: String? = null): MediaItem? {
        val song = row(base)
        if(skip.isEmpty() && digest==null && QueueProbe.hasCache(app,base))return null
        val budget = if (skip.isEmpty() && policy != RoutePolicy.PLATFORM) policy.firstPassMs(count) else 6500L
        val hit = try {
            PlaybackInputs.resolve(app, song, policy, budget, skip, digest, prior ?: song)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            MusicSourceLog.resolve("service route failure type=" + e.javaClass.simpleName)
            null
        } ?: return null
        currentCoroutineContext().ensureActive()
        if (policy != RoutePolicy.get(app) || app.settings.value.cloudDisabled ||
            MixRank.source(hit.track) !in app.settings.value.activePlatforms) return null
        return InputTransport.routed(app, base, song, hit.track, hit.stream, InputTransport.nextId(), skip)
    }

    // The remote session stays alive during this lookup. Only the current handoff may commit.
    suspend fun castItem(base:MediaItem):MediaItem? {
        if(!prefers(base))return null
        val policy=RoutePolicy.get(app)
        val count=eligible(row(base),policy)
        return if(count==0)null else resolve(base,policy,count,emptySet())
    }

    // Media3 may ask for the next period before reporting a transition.
    suspend fun stage(uri: Uri): Boolean {
        val slot = player.nextMediaItemIndex
        if (slot !in 0 until player.mediaItemCount || slot == player.currentMediaItemIndex) return false
        val from = player.currentMediaItem
        val base = player.getMediaItemAt(slot)
        fun current() = player.playWhenReady && player.currentMediaItem == from &&
            player.repeatMode != Player.REPEAT_MODE_ONE && player.nextMediaItemIndex == slot &&
            slot in 0 until player.mediaItemCount && player.getMediaItemAt(slot) == base
        if (!current() || base.localConfiguration?.uri != uri) return false
        val policy = RoutePolicy.get(app)
        val count = eligible(row(base), policy)
        if (count == 0) return false
        val resolved = resolve(base, policy, count, emptySet()) ?: return false
        if (!current()) return false
        player.replaceMediaItem(slot, resolved)
        AppJournal.record(AppEvent.WARM_SOURCE, MixRank.source(row(base)))
        return true
    }

    fun select(slot:Int,at:Long,play:Boolean,action:QueueAction):Boolean {
        val target=player.queueSlot(slot) ?:return false
        val before=player.getMediaItemAt(slot)
        if (play && slot==player.nextMediaItemIndex && slot!=player.currentMediaItemIndex &&
            player.playerError==null && player.playbackState!=Player.STATE_IDLE && InputTransport.canAdopt(app,before)) {
            cancel()
            networkRetry.reset()
            state.select(target,action)
            player.seekTo(slot,at.coerceAtLeast(0L))
            transport.play()
            AppJournal.record(AppEvent.WARM_REUSED,MixRank.source(row(before)))
            return true
        }
        val base=InputTransport.original(before)
        val policy=RoutePolicy.get(app)
        val count=eligible(row(base),policy)
        cancel()
        networkRetry.reset()
        state.select(target,action)
        transport.pause()
        player.pause()
        player.stop()
        if(base!==before)player.replaceMediaItem(slot,base)
        player.seekTo(slot,at.coerceAtLeast(0L))
        if(!play)return true
        if(count==0) {
            transport.play()
            return true
        }
        runPending {
            val chosen=resolve(base,policy,count,emptySet())
            ensureActive()
            if(player.queueSlot()!=target || player.currentMediaItem!=base ||
                player.playbackState!=Player.STATE_IDLE || player.playWhenReady)return@runPending
            if(chosen!=null) {
                val position=player.currentPosition.coerceAtLeast(0L)
                player.replaceMediaItem(slot,chosen)
                player.seekTo(slot,position)
            }
            transport.play()
        }
        return true
    }

    fun recover():Boolean {
        val current=player.currentMediaItem ?:return false
        val error=player.playerError ?:return false
        if(!owns() || !player.playWhenReady || requested)return false
        val slot=player.queueSlot() ?:return false
        if(state.target!=slot)transition(false)
        val song=row(current)
        val offline=QueueProbe.offline(app)
        val stuck=generateSequence<Throwable>(error) { it.cause }.take(8)
            .filterIsInstance<androidx.media3.common.util.StuckPlayerException>().firstOrNull()?.stuckType
        val fault=when {
            error.noSourceAudio() -> PlaybackFault.SOURCE_ONLY
            error.insufficientQuality() -> PlaybackFault.QUALITY
            error.previewAudio()!=null -> PlaybackFault.LENGTH
            error.catalogFailure()?.denied==true -> PlaybackFault.CATALOG_REFUSED
            error.catalogFailure()!=null -> PlaybackFault.CATALOG
            else -> playbackFault(error.errorCode,stuck,song.cloud,offline)
        }
        val issue=PlaybackIssue(slot.key,slot.index,error.timestampMs,fault)
        val options=SkipOptions.read(prefs)
        val policy=RoutePolicy.get(app)
        val epoch=state.epoch
        val version=revision
        val at=player.currentPosition.coerceAtLeast(0L)
        state.error(at)
        fun currentError()=owns() && player.playerError===error && player.playWhenReady &&
            player.queueSlot()==slot && player.currentMediaItem==current && epoch==state.epoch
        fun valid()=currentError() && version==revision && RoutePolicy.get(app)==policy
        fun finish() { if(currentError()){transport.pause();settled()} }
        if(!fault.trackSpecific() || error.errorCode==androidx.media3.common.PlaybackException.ERROR_CODE_IO_NO_PERMISSION) {
            finish()
            return true
        }
        val extras=current.mediaMetadata.extras
        val automatic=extras?.containsKey("inputRequest")!=true && extras?.getBoolean("manualDecode")!=true
        val initial=extras?.getBoolean("initialInput")==true
        val exhausted=extras?.getBoolean("serviceExhausted")==true
        val original=InputTransport.original(current)
        runPending {
            if(song.cloud && !offline && automatic && fault != PlaybackFault.SOURCE_ONLY && !app.settings.value.cloudDisabled &&
                MixRank.source(song) in app.settings.value.activePlatforms && state.repairRemaining>0L) {
                if(!initial && !exhausted && state.repairRemaining>1000 &&
                    networkRetry.take(fault,true,true,true)) {
                    delay(950)
                    if(!valid()){finish();return@runPending}
                    if(state.resumeAt>0L)player.seekTo(slot.index,state.resumeAt)
                    player.prepare()
                    return@runPending
                }
                val tried=extras?.getStringArrayList("sourceChain").orEmpty().toSet()
                val digest=extras?.getString("routeDigest")
                val tag=extras?.getString("sourceTag")
                if(initial)SourceHealth.live.reject(digest,fault==PlaybackFault.LENGTH)
                val skip=if(initial && tag!=null && !extras.getBoolean("alternateTier"))tried-tag else tried
                val prior=app.returnRoutes.get(extras?.getLong("transportId"),song.key)?.source
                // Do not reuse a rejected platform or an authorization-denied recording.
                val mayRoute=!exhausted && fault!=PlaybackFault.CATALOG_REFUSED && (initial || prefs.getBoolean("match",true))
                val count=if(mayRoute)PlaybackInputs.count(app,song) else 0
                val next=if(count>0 && tried.size<=3)withTimeoutOrNull(state.repairRemaining) {
                    resolve(original,policy,count,skip,prior,digest)
                } else null
                ensureActive()
                if(!valid()){finish();return@runPending}
                if(next!=null || policy.allowsPlatform && initial && original!==current) {
                    val item=next ?:original
                    val extra=android.os.Bundle(item.mediaMetadata.extras ?:android.os.Bundle())
                    if(next==null)extra.putBoolean("serviceExhausted",true)
                    if(next!=null && tag!=null && extra.getString("sourceTag")==tag)extra.putBoolean("alternateTier",true)
                    if(next!=null)extra.putStringArrayList("sourceChain",ArrayList(tried+extra.getStringArrayList("sourceChain").orEmpty()))
                    player.replaceMediaItem(slot.index,item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extra).build()).build())
                    player.seekTo(slot.index,state.resumeAt)
                    player.prepare()
                    return@runPending
                }
            }
            if(!valid() || !state.allows(options,issue,player.repeatMode==Player.REPEAT_MODE_ONE,false,
                !automatic,QueueProbe.blocked(app,song))){finish();return@runPending}
            val advanced=QueueProbe.search(app,player,state,issue,options,policy,::valid,{ candidate,local,report ->
                val base=InputTransport.original(player.getMediaItemAt(candidate.index))
                QueueProbe.candidate(app,base,row(base),policy,local,reader,report)
            }) { candidate,item,rows ->
                networkRetry.reset()
                player.replaceMediaItem(candidate.slot.index,item)
                player.seekTo(candidate.slot.index,0L)
                player.prepare()
                transport.play()
                AppJournal.activity("SKIP_SERVICE","from=${slot.index} to=${candidate.slot.index} skipped=${rows.size}")
                if(app.settings.value.showPlaybackHints && options.notify)android.widget.Toast.makeText(app,"已跳过 ${rows.size} 首暂时无法播放的歌曲",
                    android.widget.Toast.LENGTH_SHORT).show()
            }
            if(!advanced)finish()
        }
        return true
    }
}

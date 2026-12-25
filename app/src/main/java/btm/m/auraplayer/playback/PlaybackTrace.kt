// SPDX-License-Identifier: AGPL-3.0-or-later
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package btm.m.auraplayer.playback

import android.os.SystemClock
import androidx.media3.common.Player
import btm.m.auraplayer.data.AppJournal
import btm.m.auraplayer.data.MusicSourceLog
import btm.m.auraplayer.data.SourceHealth
import btm.m.auraplayer.data.nativeSources

// A media key can embed a local path or an account-specific ID. Emit only a known provider.
internal fun playbackProvider(id:String?):String {
    if(id==null)return "unknown"
    if(id.startsWith("local:"))return "local"
    if(!id.startsWith("cloud:"))return "unknown"
    val end=id.indexOf(':',6)
    if(end<0 && id.length in 7..26 && id.substring(6).toLongOrNull()!=null)return "netease"
    if(end !in 7..24 || end==id.lastIndex)return "unknown"
    return id.substring(6,end).takeIf { it in nativeSources } ?: "unknown"
}

/** Called only on a player event. Never polls playback position or copies media locations. */
internal class PlaybackTrace {
    private var serial=0L
    private var bufferingSince:Long?=null
    private var lastMode:Int?=null
    private var oldSlot=-1
    private var reason="restore"
    fun transition(value:Int) {
        serial++
        reason=when(value) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "auto"
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeat"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "seek"
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "playlist"
            else -> "other"
        }
        bufferingSince=null
    }
    fun record(player:Player, events:Player.Events, cast:Boolean) {
        val changed=events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
        val modeChanged=events.containsAny(Player.EVENT_REPEAT_MODE_CHANGED,Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
        val failed=events.contains(Player.EVENT_PLAYER_ERROR) && player.playerError!=null
        val stateChanged=events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
        if(!changed && !modeChanged && !failed && !stateChanged && lastMode!=null)return
        val now=SystemClock.elapsedRealtime()
        val mode=player.queueMode()
        val slot=player.currentMediaItemIndex
        val next=player.nextMediaItemIndex
        val sid=MusicSourceLog.session
        if(lastMode!=mode || modeChanged) {
            AppJournal.activity("QUEUE_MODE","sid=$sid elapsedMs=$now from=${lastMode?.let(::modeName) ?: "start"} mode=${modeName(mode)} repeat=${player.repeatMode} shuffle=${player.shuffleModeEnabled} slot=$slot next=$next count=${player.mediaItemCount}")
            lastMode=mode
        }
        if(!changed && !failed && !stateChanged)return
        val elapsed=bufferingSince?.let { (now-it).coerceAtLeast(0L) }
        val state=when(player.playbackState) {
            Player.STATE_BUFFERING -> "buffering"
            Player.STATE_READY -> "ready"
            Player.STATE_ENDED -> "ended"
            else -> "idle"
        }
        if(state=="buffering" && !failed) { if(bufferingSince==null)bufferingSince=now }
        else bufferingSince=null
        val item=player.currentMediaItem
        val data=item?.mediaMetadata?.extras
        val transport=data?.getLong("transportId") ?: 0L
        val source=data?.getString("sourceTag")?.removePrefix("script:")
        val op=data?.getString("sourceOp") ?: source?.let { SourceHealth.live.operation(it,data.getString("routeDigest")) }
        val flow="sid=$sid provider=${playbackProvider(item?.mediaId)} seq=$serial elapsedMs=$now mode=${modeName(mode)} from=$oldSlot slot=$slot next=$next count=${player.mediaItemCount} reason=${if(changed)reason else "state"} state=$state"
        val outcome=" transport=$transport op=${op ?: "-"} posMs=${player.currentPosition} bufferMs=${elapsed ?: -1L} cast=$cast code=${player.playerError?.errorCode ?: 0}"
        AppJournal.activity("PLAY_FLOW",flow+outcome)
        oldSlot=slot
    }
}

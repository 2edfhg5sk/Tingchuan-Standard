// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import btm.m.auraplayer.data.AppEvent
import btm.m.auraplayer.data.AppJournal
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import btm.m.auraplayer.lyrics.LyricLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

// AVRCP and the phone's media controls read the same session title. External
// lyric displays can treat each new title as a track transition.
internal fun defaultStableBluetoothTitle(hyperOs: Boolean, island: Boolean, lyricon: Boolean) =
    hyperOs || island || lyricon

internal fun bluetoothTitle(text:String?):String? =
    text?.replace(Regex("[\\p{Cntrl}\\s]+")," ")?.trim()?.take(240)?.trimEnd()
        ?.dropLastWhile { it.isHighSurrogate() }?.takeIf(String::isNotBlank)

internal fun bluetoothIndex(rows:List<LyricLine>, position:Long):Int {
    var lo=0
    var hi=rows.size
    while (lo<hi) {
        val mid=(lo+hi) ushr 1
        if(rows[mid].start<=position) lo=mid+1 else hi=mid
    }
    return lo-1
}

private val musicAttributes by lazy {
    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
}

// A paired headset isn't necessarily the current output. Null means routing is unavailable.
internal fun bluetoothMediaRoute(audio: AudioManager): Boolean? = runCatching {
    audio.getAudioDevicesForAttributes(musicAttributes).any { device ->
        when (device.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> true
            else -> false
        }
    }
}.getOrNull()

@UnstableApi
internal class BluetoothLyrics(
    private val player: Player,
    private val sessionPlayer: SessionLyricsPlayer,
    private val mediaRoute: () -> Boolean?,
    private val scope: CoroutineScope,
    private val isEnabled: () -> Boolean,
    private val isTitleStable: () -> Boolean,
    private val isUsbExclusiveActive: () -> Boolean,
) {
    private var lines: List<LyricLine> = emptyList()
    private var job: Job? = null
    private var lineOwner:String?=null
    private var lastRoute:Int?=null
    private var lastLine=-2
    private var lastState:AppEvent?=null
    private fun state(event:AppEvent) {
        if(lastState!=event) { AppJournal.record(event); lastState=event }
    }
    fun frame():org.json.JSONObject? {
        if(!isEnabled())return null
        val item=player.currentMediaItem
        val available=if(item!=null && item.mediaId==lineOwner)lines else emptyList()
        val pos=player.currentPosition.coerceAtLeast(0L)
        val i=bluetoothIndex(available,pos)
        fun text(index:Int)=available.getOrNull(index)?.text.orEmpty().take(400)
        return org.json.JSONObject().apply {
            put("title",item?.mediaMetadata?.title?.toString().orEmpty().take(180))
            put("artist",item?.mediaMetadata?.artist?.toString().orEmpty().take(180))
            put("position",pos);put("duration",player.duration.coerceAtLeast(0L))
            put("playing",player.isPlaying);put("count",available.size);put("index",i)
            put("before",if(i>0)text(i-1) else "")
            put("line",text(i));put("next",text(i+1))
        }
    }

    fun setLines(lines: List<LyricLine>) {
        lineOwner=player.currentMediaItem?.mediaId
        if(lastLine>=0 && lines.isEmpty())AppJournal.record(AppEvent.BT_RESET)
        lastLine=-2
        this.lines = lines.sortedBy { it.start }
        if(isEnabled())AppJournal.record(AppEvent.BT_LINES,number=lines.size)
        refresh()
    }

    fun refresh() {
        job?.cancel()
        job = null
        val mediaId = player.currentMediaItem?.mediaId
        val enabled = isEnabled()
        val stable = enabled && isTitleStable()
        if (!enabled || stable || !player.isPlaying || lines.isEmpty() || mediaId == null || lineOwner!=mediaId) {
            state(when {
                !enabled -> AppEvent.BT_DISABLED
                stable -> AppEvent.BT_STABLE_TITLE
                !player.isPlaying -> AppEvent.BT_PAUSED
                else -> AppEvent.BT_WAITING
            })
            if(lastLine>=0)AppJournal.record(AppEvent.BT_RESET)
            lastLine=-2
            lastRoute=null
            sessionPlayer.publishBluetoothLyric(null, null)
            return
        }

        job = scope.launch {
            state(AppEvent.BT_ENABLED)
            while (true) {
                val position = player.currentPosition
                if (player.currentMediaItem?.mediaId != mediaId || !player.isPlaying || !isEnabled()) {
                    sessionPlayer.publishBluetoothLyric(null, null)
                    break
                }
                val route=if(isUsbExclusiveActive())-2 else when(mediaRoute()) {
                    true->1;false->0;null->-1
                }
                if(route!=lastRoute) { AppJournal.record(AppEvent.BT_ROUTE,number=route);lastRoute=route }
                val hasBluetoothRoute = route==1
                val index = if (hasBluetoothRoute) bluetoothIndex(lines,position) else -1
                val line = bluetoothTitle(lines.getOrNull(index)?.text)
                sessionPlayer.publishBluetoothLyric(mediaId, line?.takeIf(String::isNotEmpty))
                if(index!=lastLine) {
                    if(!line.isNullOrEmpty()) AppJournal.record(AppEvent.BT_PUBLISHED,number=index+1)
                    else if(lastLine>=0)AppJournal.record(AppEvent.BT_RESET)
                    lastLine=index
                }

                // Media routing can change without a physical device being added or removed.
                val nextStart = lines.getOrNull(index + 1)?.start
                val waitMs = if (hasBluetoothRoute && nextStart != null) {
                    ceil((nextStart - position) / player.playbackParameters.speed.toDouble())
                        .toLong().coerceIn(10L, 500L)
                } else {
                    500L
                }
                delay(waitMs)
            }
        }
    }
}

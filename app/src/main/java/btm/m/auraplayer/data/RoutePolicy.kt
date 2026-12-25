// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import android.content.Context
import btm.m.auraplayer.playback.StreamQuality

internal fun sourceWindowMs(remaining: Long, count: Int): Long = when {
    remaining <= 0 -> 0
    count <= 1 -> remaining
    else -> (remaining / count).coerceIn(1100L,4100L).coerceAtMost(remaining)
}

internal enum class ListeningGoal(val title:String, val help:String) {
    QUALITY("音质优先","先找目标音质的同版录音，缺档时允许使用相近音质"),
    SPEED("流畅优先","先用首个可用来源，避免等待其他平台的更高档位"),
    EXACT("严格音质","按当前网络上限校验目标音质。低于要求或无法确认时，换源或保留待重试。");

    /** Try each tier across the enabled catalogues before accepting a lower one. */
    fun passes(target:StreamQuality, declared:Set<Int> = emptySet(), ceiling:StreamQuality?=null):List<StreamQuality> {
        if(this!=QUALITY)return listOf(target)
        val normal=(listOf(target)+StreamQuality.entries.filter { it < target && it <= StreamQuality.HIRES }.asReversed()).distinct()
        if (declared.isEmpty()) return normal
        // Finish declared fallbacks too. A source may only offer another lossless
        // encoding, or a tier above the preference. Never exceed a data ceiling.
        if (target.ordinal in declared || target > StreamQuality.HIRES) {
            val plain = normal.filter { it.ordinal in declared && (ceiling == null || it <= ceiling) }
            val above = StreamQuality.entries.filter {
                it > target && it <= StreamQuality.HIRES && it.ordinal in declared && (ceiling == null || it <= ceiling)
            }
            // When ordinary lossless is preferred, finish the remaining lossless
            // encodings before considering a compressed fallback.
            val ordered = if (target == StreamQuality.LOSSLESS)
                plain.take(1) + above + plain.drop(1) else plain + above
            return ordered.ifEmpty { normal }
        }
        // Missing 192k is common. Use the nearest declared tier, respecting the
        // configured data ceiling, including when the network is metered.
        val allowed=StreamQuality.entries.filter {
            it<=StreamQuality.HIRES && it.ordinal in declared && (ceiling==null || it<=ceiling)
        }
        return allowed.sortedBy { DefaultUpgrade.distance(it.ordinal,target) }.ifEmpty { normal }
    }
    companion object {
        const val KEY="playback.goal"
        fun get(c:Context):ListeningGoal {
            val mode=c.getSharedPreferences("fusion.tools",0).getString(KEY,null)
            return entries.firstOrNull { it.name==mode } ?: QUALITY
        }
    }
}
internal enum class RoutePolicy(val label:String, val detail:String) {
    SMART("智能调度","优先复用同曲音源，未登录时优先尝试已启用的音源。"),
    PLATFORM("平台优先","先尝试平台，失败后按已有授权和匹配设置重试。"),
    SOURCE("音源优先","按启用顺序尝试音源。开启跨平台匹配后也会查找同版录音，未找到可用音源再尝试平台。"),
    SOURCE_ONLY("仅音源","在线播放只用已启用的音源，不回退到平台音频或平台缓存。可按同曲匹配设置查找其他平台的录音。本地文件和下载选择不变。");

    val prefersSources get() = this == SOURCE || this == SOURCE_ONLY
    val allowsPlatform get() = this != SOURCE_ONLY

    // This gate sits before the platform URL resolver and the audio cache, including range reopens.
    // Workshop transports are explicit user-installed sources, not native catalogue streams.
    fun allowsAudio(scheme: String?, host: String?): Boolean =
        allowsPlatform || scheme != "aura" || host == "workshop"

    fun tryInput(eligible:Boolean, warm:Boolean, guest:Boolean=false):Boolean =
        eligible && (prefersSources || this==SMART && (warm || guest))

    // Matching controls cross-catalogue searches independently of direct resolution.
    fun directAllowed(cloud:Boolean, active:Boolean, matching:Boolean):Boolean =
        cloud && active && (this != PLATFORM || matching)

    fun firstPassMs(count:Int):Long = when (this) {
        PLATFORM -> 0L
        SMART -> if (count <= 1) 4800L else 6500L
        SOURCE, SOURCE_ONLY -> if (count <= 1) 7800L else 12500L
    }

    // Explicit downloads never change delivery type (platform file, source
    // file or custom URL). Only schedule authorized, enabled candidates.
    fun downloadProbeMs(contenders:Int):Long = when {
        contenders<=3 -> DownloadBudget.RESOLVE_MS
        this==SMART && contenders>=12 -> 2300L
        prefersSources -> 4300L
        else -> 3800L
    }
    fun refineMs():Long = when(this) { SMART -> 4500L; PLATFORM -> 7000L; SOURCE, SOURCE_ONLY -> 6000L }

    companion object {
        const val FAST="qishui.fast"
        fun fast(c:Context,song:Song):Boolean {
            if(ListeningGoal.get(c)!=ListeningGoal.SPEED)return false
            if(song.provider!=QS || !song.cloud || song.vip || get(c)!=SMART)return false
            val p=c.getSharedPreferences("fusion.tools",0)
            return p.getBoolean(FAST,false) && p.getBoolean("match",true)
        }
        const val KEY="route.policy"
        fun parse(value:String?)=entries.firstOrNull{it.name==value} ?: SMART
        fun get(c:Context)=parse(c.getSharedPreferences("fusion.tools",0).getString(KEY,null))
    }
}

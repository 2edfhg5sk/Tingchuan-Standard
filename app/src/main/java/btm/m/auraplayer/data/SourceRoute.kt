// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

/** Smaller is better. Preserve user ordering on ties. Never interpret a fast error as a success. */
internal object SourceRoute {
    // Spend the caller's remaining wall time, not a second, larger timeout.
    // Fast misses donate unused time to later candidates. Keep a useful minimum
    // window even for very large libraries; the outer deadline remains absolute.
    fun slice(remainingMs: Long, count: Int): Long {
        if (count < 1 || remainingMs <= 100) return 0
        val usable = remainingMs - 100
        return minOf(usable, maxOf(1100L, usable / count.coerceAtMost(5)))
    }

    // Allow a complete lookup and prefix check on a known route while keeping
    // the overall interactive deadline. Cold discovery still rotates quickly.
    fun verifiedSlice(remaining:Long,count:Int,declared:Boolean,preferred:Boolean):Long {
        val basic=slice(remaining,count)
        if (basic==0L || (count<=3 && !preferred)) return basic
        val floor=when { preferred -> 2200L; declared -> 1850L; else -> 0L }
        return minOf(remaining-100L,maxOf(basic,floor))
    }
    // The long fallback is entered only after the platform failed to return
    // a stream. Keep short races short. Never extend the caller's deadline.
    fun deferredBudget(quick:Boolean,first:Long):Long =
        ((if(quick)6800L else 4800L)-first).coerceAtLeast(0L)
    fun allowRankedRecovery(soda:Boolean,publicTrack:Boolean,automatic:Boolean,matching:Boolean) =
        soda && publicTrack && automatic && matching
    fun rescueWindow(remaining:Long,initial:Long,ordinary:Long,listed:Boolean):Long =
        if(listed && initial>=3500L && ordinary>0L)
            maxOf(ordinary,minOf(5500L,(remaining-100L).coerceAtLeast(0L))) else ordinary
    fun lateWarmBudget(eligible:Boolean,attempted:Boolean,soda:Boolean,smart:Boolean,remaining:Long):Long {
        if(!eligible)return 0L
        if(attempted && (!soda || !smart))return 0L
        if(remaining in 1L..5500L)return 0L
        val budget=if(soda && smart) 5900L else 3200L
        return if(remaining>0L) minOf(budget,remaining-1000L) else budget
    }
    fun qualityWindow(passMs:Long,fast:Boolean,multiple:Boolean):Long = when {
        fast -> minOf(passMs,(passMs*2/3).coerceIn(1650L,2050L))
        multiple -> minOf(passMs,2350L,(passMs/2).coerceAtLeast(1350L))
        else -> passMs
    }
    fun downloadHint(pending: Int, targets: Boolean, matching: Boolean, metadata: Boolean): String = when {
        targets && !matching -> "跨平台同曲匹配未启用"
        targets && !metadata -> "缺少专辑或时长，无法核对同版录音"
        targets -> "其他平台有下载音质，未找到可确认的同版录音"
        pending > 0 -> "已检查的音源暂未提供下载音质"
        else -> "已启用的音源未声明可用的下载音质"
    }

    fun publicTrack(pay:org.json.JSONObject?):Boolean = pay!=null &&
        listOf("paytype","cannotOnlinePlay","cannotDownload","listen_fragment","local_encrypt").all { pay.optString(it)=="0" }

    fun uniqueRecording(original:Song,candidates:List<Song>):Song? =
        if (original.vip) null else freePlaybackRecording(original,candidates)

    // Caller has already applied publicTrack() to every target from the independent service.
    fun freePlaybackRecording(original:Song,candidates:List<Song>):Song? {
        val album=Recording.canonical(original.album)
        if((!original.isQq && original.provider !in setOf(BD,KG,KG_APP,QS)) || album.isBlank() || Recording.canonical(original.title).isEmpty() ||
            Recording.canonical(original.artist).isEmpty()) return null
        return candidates.filter { it.cloud && it.provider==KW && !it.vip && Recording.canonical(it.album)==album && Recording.same(original,it) }
            .distinctBy { it.key }.singleOrNull()
    }

    fun cost(declaration:Int, fit:Boolean, outcome:Int, health:Int, latency:Long):Int {
        val delay=when { latency<=0 -> 3; latency<750 -> 0; latency<1800 -> 1; latency<3500 -> 3; else -> 6 }
        return declaration*12 + (if(fit) 0 else 10) + (if(outcome>0) 40 else outcome*8) + health.coerceAtLeast(0)*30 + delay
    }
    fun sampleCost(declaration:Int,fit:Boolean,history:Int,failed:Int,latency:Long,bonus:Int):Int {
        val effective=if(fit && bonus==9)minOf(0,history) else history
        return cost(declaration,fit,effective,failed,latency)-bonus
    }

    fun smooth(previous:Long, sample:Long):Long {
        val value=sample.coerceIn(1,18000)
        return if(previous !in 1..18000) value else (previous*3+value)/4
    }

    // A valid stream can be below the advertised tier. Keep that separate from
    // a non-audio response; approximate bitrate is never a verified download.
    // Estimates are only used to rank alternatives until the player reports its format.
    fun approximateRank(prefix:ByteArray,total:Long,expected:Long):Int? {
        if(expected<=0L || !plausible(prefix,total,expected))return null
        val info=AudioQuality.flacStream(prefix)
        if(info!=null && info.bits>=16)return if(info.bits>=24 && info.hz>48000)4 else 3
        if(total<=0L || prefix.take(4).toByteArray().contentEquals("fLaC".toByteArray()))return null
        val rate=total.toDouble()*8/expected
        return when{
            rate>=300 -> 2
            rate>=160 -> 1
            rate>=112 -> 0
            rate>=32 -> -1
            else -> null
        }
    }
    // MPEG-1 Layer III frame counts distinguish previews from complete low-rate files.
    internal fun shortSample(bytes:ByteArray,expected:Long):Boolean = expected >= 90000L &&
        (mp3HeaderDuration(bytes) ?: 0L) in 1000L..(expected*3/4)

    internal fun mp3HeaderDuration(bytes:ByteArray):Long? {
        if(bytes.size<48)return null
        fun b(i:Int)=bytes[i].toInt() and 255
        var pos=0
        if(String(bytes,0,3,Charsets.US_ASCII)=="ID3"){
            for(i in 6..9) {
                if(b(i)>127)return null
                pos=pos*128+b(i)
            }
            pos+=10
        }
        if(pos+48>bytes.size || b(pos)!=255 || (b(pos+1) and 254)!=250)return null
        val hz=listOf(44100,48000,32000).getOrNull((b(pos+2) shr 2) and 3) ?: return null
        val x=pos+4+(if((b(pos+3) shr 6)==3)17 else 32)
        if(String(bytes,x,4,Charsets.US_ASCII) !in listOf("Xing","Info") || (b(x+7) and 1)==0)return null
        var frames=0L
        for(i in x+8..x+11)frames=frames*256+b(i)
        return frames*1152000L/hz
    }
    fun tierWarning(prefix:ByteArray,total:Long,expected:Long,quality:String?):String? {
        if(quality==null || !plausible(prefix,total,expected) || plausible(prefix,total,expected,quality))return null
        if(quality.startsWith("flac"))return "格式或位深不符"
        val kbps=if(total>0 && expected>0)(total.toDouble()*8/expected).toInt() else 0
        return if(kbps>0)"估算约 ${kbps} kbps，低于请求档位" else "音质不符"
    }

    /** Reject obvious truncated responses, not VBR based on an assumed file size. */
    fun plausible(prefix:ByteArray, total:Long, expected:Long, quality:String?=null):Boolean {
        if(!FusionScript.validAudioPrefix(prefix)) return false
        val flac=AudioQuality.flacInfo(prefix)
        if(flac!=null && flac.second>0) return AudioQuality.valid(quality?.takeIf { it.startsWith("flac") },"flac",0,flac.first,expected,flac.second)
        if(total>0 && expected>=90000 && total < expected*3) return false
        // At an explicit quality request an entire 64 kb/s AAC file cannot be
        // 128 kb/s. Leave unknown lengths and short recordings to the decoder.
        if (total > 0 && expected >= 90000 && quality != null) {
            val floor = when (quality.lowercase()) {
                "192k" -> 160L
                "128k", "standard" -> 100L
                "320k", "high" -> 240L
                else -> 0L
            }
            if (total.toDouble() * 8 / expected < floor) return false
        }
        if(quality?.startsWith("flac")==true && !prefix.copyOfRange(0,4).contentEquals("fLaC".toByteArray())) return false
        return true
    }
}

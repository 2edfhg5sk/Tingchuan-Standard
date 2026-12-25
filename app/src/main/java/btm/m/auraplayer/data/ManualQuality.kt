package btm.m.auraplayer.data

import btm.m.auraplayer.playback.StreamQuality

internal object ManualQuality {
    // Both catalogues may return a lower encoding for a higher tier.
    fun needsVerification(provider:String) = provider == KW || provider == BD

    fun alreadyPlaying(provider:String, target:StreamQuality, current:Int?, trial:Boolean) =
        needsVerification(provider) && !trial && current == target.ordinal && target <= StreamQuality.HIRES

    fun acceptOfficial(current:Int?, estimate:Int?, target:StreamQuality) =
        estimate == target.ordinal && (current == null || current < target.ordinal)

    fun keepOfficialCandidate(current: Int?, actual: Int?, target: StreamQuality): Boolean {
        if (actual == null || actual < 0) return false
        if (current == null || current < 0) return actual == target.ordinal
        return DefaultUpgrade.closer(current, actual, target)
    }

    fun verifyFirst(provider:String, target:StreamQuality, current:Int?) =
        needsVerification(provider) && target > StreamQuality.STANDARD && (current == null || target.ordinal > current)

    // Never replace a member's working platform stream in the background.
    // Explicit user choices and a failed original request are separate flows.
    fun automaticAllowed(member:Boolean, matching:Boolean, temporarySource:Boolean = false) =
        matching && (!member || temporarySource)
    fun preferOfficial(member:Boolean, sourceReady:Boolean) = member || !sourceReady

    fun warning(song:Song, target:StreamQuality, member:Boolean, external:Boolean, conceptSignedIn:Boolean, regularKugouSignedIn:Boolean=false):String? = when {
        external -> null
        song.provider==QS && target!=StreamQuality.STANDARD -> "汽水当前提供单档音频，无法直接选择此档位。"
        song.provider==KG && !conceptSignedIn -> "酷狗访客无法确认此音质的播放权限。"
        song.provider==KG_APP && !regularKugouSignedIn -> "酷狗音乐访客无法确认此音质的播放权限。"
        !member && (song.vip || target.ordinal>=StreamQuality.LOSSLESS.ordinal) -> "当前账号未确认拥有此音质的播放权限。"
        else -> null
    }
    fun downgraded(target:StreamQuality, level:String, trial:Boolean):Boolean {
        val actual=StreamQuality.entries.firstOrNull { it.level==level }
        // Proprietary effects are not progressively higher bitrates. A different effect is not an upgrade.
        return trial || (actual != null && actual != target &&
            (actual < target || target > StreamQuality.HIRES || actual > StreamQuality.HIRES))
    }
}

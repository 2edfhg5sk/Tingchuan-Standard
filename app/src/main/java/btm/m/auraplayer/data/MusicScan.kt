// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import kotlinx.coroutines.*

/** One challenge per request. Its issuer retains polling credentials and owns disposal. */
internal fun interface MusicScanPartner { suspend fun issue():MusicChallenge }
internal interface MusicChallenge:AutoCloseable {
    val code:String
    val validMillis:Long
    suspend fun next():ScanEvent
}
internal sealed interface ScanEvent {
    object Scanned:ScanEvent
    object Expired:ScanEvent
    object Denied:ScanEvent
    class Confirmed(val session:String,val accountId:String):ScanEvent
}
internal class ScanStopped(message:String):Exception(message)
internal class VerifiedMusicGrant(val session:String,val profile:MemberProfile)
internal suspend fun runMusicScan(provider:MusicScanPartner,show:suspend (String)->Unit,scanned:()->Unit,
    identity:suspend (String)->MemberProfile):VerifiedMusicGrant {
    val request=withTimeoutOrNull(15000) { provider.issue() } ?: throw ScanStopped("二维码申请超时，请重试")
    val grant=try {
        if(request.code.isBlank() || request.code.length>2048 || request.validMillis<=0) throw ScanStopped("二维码无效，请重新获取")
        withTimeoutOrNull(minOf(request.validMillis,180000L)) {
            show(request.code)
            var confirmed:ScanEvent.Confirmed?=null
            var seen=false
            while(confirmed==null) {
                currentCoroutineContext().ensureActive()
                when(val event=request.next()) {
                    ScanEvent.Scanned -> if(!seen) { seen=true;scanned() }
                    ScanEvent.Expired -> throw ScanStopped("二维码已过期，请重新获取")
                    ScanEvent.Denied -> throw ScanStopped("手机已取消授权，原账号未更改")
                    is ScanEvent.Confirmed -> confirmed=event
                }
            }
            confirmed
        } ?: throw ScanStopped("二维码已过期，请重新获取")
    } finally { request.close() }
    currentCoroutineContext().ensureActive()
    check(grant.session.isNotBlank() && grant.accountId.isNotBlank())
    val me=withTimeoutOrNull(15000) { identity(grant.session) } ?: throw ScanStopped("核验超时，原账号未更改")
    check(me.id==grant.accountId)
    return VerifiedMusicGrant(grant.session,me)
}

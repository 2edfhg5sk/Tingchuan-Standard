// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.data.LockEntry

/** One screen-off / wake pair. Never use a successful startActivity call as proof of visibility. */
internal class LockCycle {
    var id = 0L
        private set
    private var mode = LockEntry.OFF
    private var fromPlayer = false
    private var started = false
    private var armed = false
    private var settled = true
    var waiting = false
        private set
    var prepared = false
        private set

    fun sleep(entry: LockEntry, inPlayer: Boolean, foreground: Boolean, playing: Boolean,
              call: Boolean, existing: Boolean, preview: Boolean, lockedOverlay: Boolean=false): Boolean {
        reset()
        mode=entry
        fromPlayer=inPlayer
        armed=!preview && playing && !call && eligible(entry)
        settled=!armed
        // An opted-in automatic session with overlay access may prepare on an already locked phone.
        prepared=armed && !existing && (foreground || entry==LockEntry.AUTO && lockedOverlay)
        return prepared
    }
    private fun eligible(entry:LockEntry)=entry==mode &&
        (entry==LockEntry.AUTO || entry==LockEntry.PLAYER && fromPlayer)
    fun current(token:Long,entry:LockEntry)=token==id && armed && eligible(entry) && !settled
    fun prepareAfterLock(token:Long,entry:LockEntry,locked:Boolean,interactive:Boolean,
                         overlay:Boolean,playing:Boolean,calling:Boolean,existing:Boolean):Boolean {
        if(!current(token,entry) || prepared || waiting || started || entry!=LockEntry.AUTO ||
            interactive || !locked || !overlay || !playing || calling || existing)return false
        prepared=true
        return true
    }
    fun wake():Boolean {
        if(!armed || settled || waiting) return false
        waiting=true
        return true
    }
    fun tryStart(token:Long, entry:LockEntry, locked:Boolean, playing:Boolean,
                 interactive:Boolean, calling:Boolean, visible:Boolean):Boolean {
        if(!waiting || started || !current(token,entry) ||
            !SurfacePolicy.canAuto(entry,fromPlayer,locked,playing,interactive,calling,visible))return false
        started=true
        return true
    }
    fun receive(token:Long,entry:LockEntry,preparing:Boolean):Boolean = current(token,entry) &&
        if(preparing) prepared else started && waiting
    fun finish(token:Long):Boolean {
        if(token!=id || settled)return false
        settled=true
        waiting=false
        return true
    }
    fun reset() {
        id++
        waiting=false
        started=false
        prepared=false
        armed=false
        settled=true
    }
}

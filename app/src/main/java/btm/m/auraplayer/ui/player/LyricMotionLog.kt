package btm.m.auraplayer.ui.player
import kotlinx.coroutines.*

internal object LyricMotionLog {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(1))
    private val history=ArrayDeque<String>()
    fun event(detail:String){
        val entry=System.currentTimeMillis().toString()+" "+detail
        synchronized(history){
            if(history.size>=256)history.removeFirst()
            history.addLast(entry)
        }
        scope.launch { btm.m.auraplayer.data.AppJournal.activity("LYRIC_MOTION",detail) }
    }
    fun snapshot()=synchronized(history){history.joinToString("\n")}
}

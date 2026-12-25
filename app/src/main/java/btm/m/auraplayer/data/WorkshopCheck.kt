// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.playback.PlaybackPreferences
import kotlinx.coroutines.*

/** Explicit checks use one selected recording, with no queue mutation or saved media. */
internal suspend fun checkSourceTiers(model:AuraViewModel,source:FusionScript.Source,only:String?=null,
                                      publish:(String)->Unit) {
    val app=model.app
    val song=model.current?.takeIf { it.cloud } ?:return
    val settings=model.settings.value.activePlatforms.toSet()
    val matching=FusionSearch.matching(model,song)
    fun valid()=model.cloudEnabled && model.current?.key==song.key && settings==model.settings.value.activePlatforms.toSet() &&
        matching==FusionSearch.matching(model,song) && source in FusionScript.sources(app)
    fun checkCurrent(){ if(!valid())throw CancellationException("selection changed") }
    checkCurrent()
    val declared=withContext(Dispatchers.IO){FusionScript.probeCapabilities(app,source)} ?:run {
        publish("未取得平台声明，请检查配置");return
    }
    val targets=declared.keys.filter { only==null || it==only }
    val groups=linkedMapOf(FusionScript.platform(song) to song)
    if(matching && source.kind!="MusicFree") {
        val wanted=settings.filterTo(linkedSetOf()){
            val code=FusionScript.sourcePlatform(it)?.code
            code in targets && code !in groups
        }
        if(wanted.isNotEmpty()){
            publish("正在查找同版录音")
            for (query in Recording.queries(song).take(2)) {
                checkCurrent()
                val rows=withTimeoutOrNull(3800) {
                    FusionSearch.find(model,query,song,independentOnly=true,targets=wanted)
                }.orEmpty()
                val verified=PlaybackInputs.exact(song,rows.map { it.second },wanted)
                for(row in verified)groups.putIfAbsent(FusionScript.platform(row),row)
                wanted.removeAll { FusionScript.sourcePlatform(it)?.code in groups }
                if(wanted.isEmpty())break
            }
        }
    }
    for(platform in targets){
        currentCoroutineContext().ensureActive()
        checkCurrent()
        val name=SourcePlatform.tryFromCode(platform)?.label ?:platform
        val row=groups[platform]
        if(row==null || MixRank.source(row) !in settings) {
            publish("$name · 未找到允许使用的同版录音，未请求");continue
        }
        val levels=declared[platform]?.play.orEmpty().distinct()
        if(levels.isEmpty())publish("$name · 未声明具体档位")
        for(tier in levels){
            checkCurrent()
            val cap=if(NetworkTrafficPolicy.isMetered(app)) PlaybackPreferences(app).cellularQuality else null
            if(cap!=null && (SourceQuality.codeRank(tier) ?: Int.MAX_VALUE)>cap.ordinal) {
                publish("$name · $tier 超过流量限制，已略过");continue
            }
            val route=SourceHealth.Route(source.key,platform,tier)
            val held=SourceHealth.live.blocked(route)
            if(held==SourceHealth.Problem.KEY || held==SourceHealth.Problem.LIMIT){
                publish("$name · $tier ${held.label}")
                if(held==SourceHealth.Problem.KEY)return
                break
            }
            val result=try {
                withTimeoutOrNull(6200L) { withContext(Dispatchers.IO) {
                    FusionScript.checkTier(app,row,source,route)
                } } ?: "检测超时"
            } catch(e:CancellationException){throw e} catch(_:Exception){"检测未完成"}
            checkCurrent()
            publish("$name · $tier  $result")
            delay(130)
        }
    }
}

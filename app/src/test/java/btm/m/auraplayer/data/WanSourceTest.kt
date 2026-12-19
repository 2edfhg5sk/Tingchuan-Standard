package btm.m.auraplayer.data
import org.junit.Assert.*
import org.junit.Test

class WanSourceTest {
    @Test fun exactTemplateOnly() {
        val empty=FusionScript.Source("3035916d00df1a4c44e5cd19fb00ee7f7b3da0cca6847e2df55c152146c3b4a7","wan","洛雪",true)
        assertTrue(empty.needsKey)
        val ready=empty.copy(configured=true)
        assertTrue(ready.ready)
        assertFalse(ready.copy(key="modified").wanTemplate)
        assertEquals(listOf(ready),FusionScript.candidates(listOf(empty,ready),emptySet()))
        assertTrue(FusionScript.cachedLevels(Song(1,"","","",uri=""),empty)!!.isEmpty())
    }
    @Test fun configuredTemplateUsesLxWithoutReimport() {
        val template=FusionScript.Source("3035916d00df1a4c44e5cd19fb00ee7f7b3da0cca6847e2df55c152146c3b4a7",
            "万象","洛雪 · 待配置",true)
        val active=template.copy(configured=true)
        assertTrue(active.ready)
        assertEquals("洛雪",active.adapterKind)
        assertFalse(template.ready)
        assertFalse(active.copy(key="different").ready)
        assertEquals("MusicFree",template.copy(key="other",kind="MusicFree").adapterKind)
        assertEquals("洛雪",template.copy(key="other",kind="洛雪候选").adapterKind)
        assertTrue(FusionScript.filterSources(listOf(active),"待配置",0,emptyMap(),emptySet()).isEmpty())
    }
    @Test fun exactDestinationOnly() {
        val keys=listOf("CHORAVIA_WAN_LOCAL")
        fun allowed(host:String="api.vsaa.cn",scheme:String="https",port:Int=443,values:List<String> = keys)=
            FusionScript.wanEndpointAllowed(host,scheme,port,values)
        assertTrue(allowed())
        assertFalse(allowed("api.vsaa.cn.example.org"))
        assertFalse(allowed(scheme="http"))
        assertFalse(allowed(port=444))
        assertFalse(allowed(values=keys+keys))
        assertFalse(allowed(values=emptyList()))
    }
    @Test fun emptyFileCannotBeUsed() {
        val code="// @name 万象音乐源\n// EVENT_NAMES inited api.vsaa.cn\nconst API_KEY = ''"
        assertEquals("洛雪 · 待配置",FusionScript.format(code))
        assertEquals("洛雪",FusionScript.format(code.replace("''","'test'")))
        assertFalse(FusionScript.validWanKey(""))
        assertFalse(FusionScript.validWanKey("hello\nworld"))
        assertTrue(FusionScript.validWanKey("sample123"))
    }
    @Test fun publicTargetDoesNotGrantDownload() {
        val a=Song(1,"a","b","c",duration=180000L,uri="aura://catalog/bodian/1",provider=BD,cloud=true,vip=true)
        val b=a.copy(uri="aura://catalog/kuwo/2",provider=KW,vip=false)
        assertEquals(b,SourceRoute.freePlaybackRecording(a,listOf(b)))
        assertNull(SourceRoute.uniqueRecording(a,listOf(b)))
        assertNull(SourceRoute.freePlaybackRecording(a,listOf(b.copy(vip=true))))
        assertNull(SourceRoute.freePlaybackRecording(a,listOf(b.copy(duration=90000L))))
    }
}

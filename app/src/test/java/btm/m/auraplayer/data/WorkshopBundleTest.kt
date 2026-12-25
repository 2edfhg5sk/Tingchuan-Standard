package btm.m.auraplayer.data

import java.io.ByteArrayOutputStream
import java.util.zip.*
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class WorkshopBundleTest {
    private fun manifest(payload:String,type:String="THEME")="""{"schemaVersion":1,"id":"test.new.plugin","category":"$type","name":"New","versionCode":1,"payload":$payload}"""
    private fun zip(raw:String,vararg files:String):ByteArray{
        val output=ByteArrayOutputStream()
        ZipOutputStream(output).use { z->
            for(path in listOf("plugin.json")+files){
                z.putNextEntry(ZipEntry(path))
                z.write((if(path=="plugin.json")raw else "fixture").toByteArray())
                z.closeEntry()
            }
        }
        return output.toByteArray()
    }
    private fun parse(bytes:ByteArray):WorkshopPluginManifest{
        val (raw,_)=WorkshopBundle.unpack(bytes){_,_->1L}
        return WorkshopCodec.parseManifest(raw)
    }
    private fun reject(raw:String){assertTrue(runCatching{parse(raw.toByteArray())}.isFailure)}
    @Test fun newPanelAndTexture(){
        val raw=manifest("""{"modVersion":1}""")
        val bytes=zip(raw,"panel/index.html","panel/components/new.js","textures/settings.png")
        assertEquals(WorkshopCategory.THEME,parse(bytes).category)
        assertEquals(3,WorkshopBundle.unpack(bytes){_,_->1L}.second.size)
        reject(raw)
    }
    @Test fun newWidget(){
        val raw=manifest("""{"widget":{"actions":["FAVORITE"],"subtitle":"QUALITY"}}""","WIDGET")
        assertEquals(WorkshopCategory.WIDGET,parse(raw.toByteArray()).category)
        assertEquals(WorkshopCategory.WIDGET,parse(zip(raw,"widget/background.png")).category)
        reject(manifest("""{"widget":{"actions":["NEXT","NEXT"]}}""","WIDGET"))
    }
    @Test fun rejectUnknown(){
        reject(manifest("{}","FUTURE"))
        reject(manifest("""{"source":{"protocol":"FUTURE"}}""","SOURCE"))
        val json=JSONObject(manifest("""{"widget":{}}""","WIDGET"))
        reject(json.put("schemaVersion",2).toString())
        reject(json.put("schemaVersion",1).put("minAppVersion","99.0.0").toString())
    }
    @Test fun rejectInvalidResources(){
        val raw=manifest("""{"modVersion":1}""")
        for(path in listOf("../file","panel/../logo.png","/panel/tool.js","panel/file.dex","textures/unknown.png")){
            assertTrue(runCatching{parse(zip(raw,"panel/index.html",path))}.isFailure)
        }
        assertTrue(runCatching{WorkshopBundle.read(ByteArray(12).inputStream(),11)}.isFailure)
        assertTrue(runCatching{WorkshopBundle.unpack(zip(raw,"textures/play.png")){_,_->12000001L}}.isFailure)
    }
    @Test fun matchingAndPriority(){
        val raw="""{"scenes":[{"when":{"artist":"Artist","source":"WORKSHOP","minSeconds":600},"shortcuts":[{"seekSeconds":-15}]},{"when":{"dark":true,"landscape":true},"appearance":{"showVolume":false}}]}"""
        parse(manifest(raw).toByteArray())
        val list=JSONObject(raw).getJSONArray("scenes")
        fun match(ms:Long,land:Boolean)=WorkshopBundle.match(list,"WORKSHOP","ARTIST 2",ms,land,true)
        assertSame(list[0],match(600000,true))
        assertSame(list[1],match(0,true))
        assertNull(match(599999,false))
    }
    @Test fun rejectInvalidActions(){
        for(action in listOf(""" "seekSeconds":0 """,""" "speedPercent":201 """,""" "sleepMinutes":-1 """,""" "next":1 """)){
            reject(manifest("""{"scenes":[{"shortcuts":[{$action}]}]}"""))
        }
    }
}

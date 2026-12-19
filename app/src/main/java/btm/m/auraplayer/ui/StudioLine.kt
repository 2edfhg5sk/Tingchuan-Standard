// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ColorFilter
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.icon.symbol.Ok
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Text

internal data class StudioLine(val x:Int=0,val y:Int=0,val tint:Int=0,val fx:Int=0,val hidden:Boolean=false){
    fun encode()=listOf(x,y,tint,fx,if(hidden)1 else 0).joinToString(",")
    companion object {
        val palette=intArrayOf(0,0xffffffff.toInt(),0xffffb3c5.toInt(),0xffacddff.toInt(),0xff81edbc.toInt(),0xffffd07b.toInt(),0xffb8a5ff.toInt(),0xff302a37.toInt())
        fun decode(data:String?):StudioLine{
            if(data==null)return StudioLine()
            val p=data.split(",").map{it.toIntOrNull()?:0}
            if(p.size!=5)return StudioLine()
            return StudioLine(p[0].coerceIn(-40,40),p[1].coerceIn(-10,10),p[2].coerceIn(palette.indices),p[3].coerceIn(0,2),p[4]==1)
        }
    }
}

@Composable internal fun StudioLineSheet(studio:LayoutStudio){
    val id=studio.line?:return
    var line by remember(id){mutableStateOf(StudioLine.decode(studio.values[id]))}
    fun apply(value:StudioLine){
        line=value
        studio.set(id,if(value==StudioLine())null else value.encode())
    }
    CompactActionPanel(show=true,onDismissRequest={studio.line=null},title="逐行样式"){
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),horizontalArrangement=Arrangement.SpaceEvenly){
            StudioLine.palette.forEachIndexed{i,argb->
                val background=if(i==0) MiuixTheme.colorScheme.surface else Color(argb)
                Box(Modifier.size(32.dp).background(background,CircleShape).clickable{apply(line.copy(tint=i))},contentAlignment=Alignment.Center){
                    if(i==line.tint)Image(MiuixIcons.Symbol.Ok.toImageVector(),"已选中",Modifier.size(18.dp),
                        colorFilter=ColorFilter.tint(if(i==0)MiuixTheme.colorScheme.onSurface else if(i==7)Color.White else Color.Black))
                    else if(i==0)Text("原",color=MiuixTheme.colorScheme.onSurface)
                }
            }
        }
        SliderPreference("左右偏移",line.x.toFloat(),-40f..40f,"${line.x} dp",defaultValue=0f){apply(line.copy(x=it.toInt()))}
        SliderPreference("上下偏移",line.y.toFloat(),-10f..10f,"${line.y} dp",defaultValue=0f){apply(line.copy(y=it.toInt()))}
        Preference("文字效果",listOf("跟随主题","柔光","轻微倾斜")[line.fx]){apply(line.copy(fx=(line.fx+1)%3))}
        SwitchPreference("隐藏本行","保留时间轴，编辑时仍可选中",line.hidden){apply(line.copy(hidden=it))}
        Preference("恢复这一行",startAction=studioIcon("reset")){apply(StudioLine());studio.line=null}
    }
}


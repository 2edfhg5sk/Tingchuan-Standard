// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.widget

import android.app.*
import android.appwidget.*
import android.content.*
import android.graphics.*
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import btm.m.auraplayer.AuraApplication
import btm.m.auraplayer.R
import btm.m.auraplayer.data.WorkshopCategory
import org.json.*

private fun Context.choices()=getSharedPreferences("workshop_widgets",0)
private fun Context.widgets()=(applicationContext as AuraApplication).workshop.state.value.installed.filter {
    it.enabled && it.manifest.category==WorkshopCategory.WIDGET
}

class SelectWorkshopWidget:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val id=intent.getIntExtra("widget",-1)
        val list=widgets()
        val dialog=AlertDialog.Builder(this).setTitle("选择工坊组件").setNegativeButton("取消"){_,_->finish()}
            .setOnCancelListener{finish()}
        if(list.isEmpty())dialog.setMessage("请先在听川工坊启用桌面组件插件")
        else dialog.setItems(list.map{it.manifest.name}.toTypedArray()){_,index->
            choices().edit().putString(id.toString(),list[index].manifest.id).apply()
            WidgetUpdateCoordinator.requestUpdate(this)
            finish()
        }
        dialog.show()
    }
}
class WorkshopWidget: AppWidgetProvider(){
    override fun onUpdate(c:Context,m:AppWidgetManager,ids:IntArray){WidgetUpdateCoordinator.requestUpdate(c)}
    override fun onDeleted(c:Context,ids:IntArray){
        val e=c.choices().edit()
        ids.forEach{e.remove(it.toString())}
        e.apply()
    }
    companion object{
        internal fun render(c:Context,id:Int,s:WidgetPlaybackSnapshot,art:Bitmap?){
            val selected=c.choices().getString(id.toString(),null)
            val p=c.widgets().firstOrNull{it.manifest.id==selected}
            val w=p?.let{JSONObject(it.rawJson).getJSONObject("payload").getJSONObject("widget")}?:JSONObject()
            val v=RemoteViews(c.packageName,R.layout.workshop_widget)
            val flags=PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            v.setOnClickPendingIntent(R.id.work_root,PendingIntent.getActivity(c,id,Intent(c,SelectWorkshopWidget::class.java).putExtra("widget",id),flags))
            fun color(k:String,f:String)=Color.parseColor(w.optString(k,f))
            fun visible(key:Int,b:Boolean){v.setViewVisibility(key,if(b)View.VISIBLE else View.GONE)}
            v.setInt(R.id.work_root,"setBackgroundColor",color("background","#182033"))
            val fg=color("foreground","#FFFFFF")
            val accent=color("accent","#A6D7FF")
            val bg=p?.let{(c.applicationContext as AuraApplication).workshop.resource(it,"widget/background.png")}
            visible(R.id.work_bg,bg!=null)
            if(bg!=null)v.setImageViewBitmap(R.id.work_bg,BitmapFactory.decodeByteArray(bg,0,bg.size))
            visible(R.id.work_art,p!=null && art!=null && w.optBoolean("showArtwork",true))
            if(art!=null && w.optBoolean("showArtwork",true))v.setImageViewBitmap(R.id.work_art,art)
            v.setTextColor(R.id.work_title,fg)
            v.setTextColor(R.id.work_sub,accent)
            v.setTextViewText(R.id.work_title,if(p==null)"选择听川工坊组件" else s.current?.title?:p.manifest.name)
            val sub=when(w.optString("subtitle")){
                "UP_NEXT"->s.upcoming.firstOrNull()?.title
                "QUALITY"->s.qualityLabel
                else->null
            }
            v.setTextViewText(R.id.work_sub,if(p==null)"点此选择已启用的插件" else sub?.takeIf{it.isNotBlank()}?:s.current?.artist.orEmpty())
            visible(R.id.work_progress,p!=null && w.optBoolean("showProgress",true))
            v.setProgressBar(R.id.work_progress,1000,(1000*s.progressFraction).toInt(),false)
            val buttons=w.optJSONArray("actions")?:JSONArray(listOf("PREVIOUS","PLAY_PAUSE","NEXT"))
            listOf(R.id.work_btn0,R.id.work_btn1,R.id.work_btn2).forEachIndexed { i,key->
                visible(key,p!=null && i<buttons.length())
                val (action,text)=when(buttons.optString(i)){
                    "PREVIOUS"->WidgetActionReceiver.ACTION_PREV to "⏮"
                    "NEXT"->WidgetActionReceiver.ACTION_NEXT to "⏭"
                    "FAVORITE"->WidgetActionReceiver.ACTION_TOGGLE_FAVORITE to if(s.isFavorite)"♥" else "♡"
                    else->WidgetActionReceiver.ACTION_PLAY_PAUSE to if(s.isPlaying)"Ⅱ" else "▶"
                }
                v.setTextColor(key,accent)
                v.setTextViewText(key,text)
                v.setOnClickPendingIntent(key,PendingIntent.getBroadcast(c,id,Intent(c,WidgetActionReceiver::class.java).setAction(action),flags))
            }
            AppWidgetManager.getInstance(c).updateAppWidget(id,v)
        }
    }
}

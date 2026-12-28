// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Icon
import android.os.Bundle
import android.util.AtomicFile
import android.widget.RemoteViews
import btm.m.auraplayer.data.AppJournal
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal enum class IconTarget { SHORTCUT, WIDGET }
internal enum class IconStage {
    IDLE, REQUESTED, CALLBACK, CONFIRMED, CHANGED, TIMEOUT, UNSUPPORTED, DECLINED, BUSY, ERROR, MISSING;

    val waiting get()=this==REQUESTED || this==CALLBACK
    companion object {
        const val WAIT_MS=15_000L
        fun read(value:String?)=entries.firstOrNull { it.name==value } ?: IDLE
        fun reconcile(before:IconStage, since:Long, now:Long, listed:Boolean?):IconStage = when {
            listed==true && before.waiting -> CONFIRMED
            listed==true && before in listOf(IDLE,TIMEOUT,MISSING,UNSUPPORTED,DECLINED) -> CONFIRMED
            before.waiting && (since<=0L || now-since !in 0L until WAIT_MS) -> TIMEOUT
            listed==false && (before==CONFIRMED || before==CHANGED) -> MISSING
            else -> before
        }
        fun callback(current:IconStage, start:Long, incoming:Long):IconStage =
            if(start>0 && start==incoming && (current==REQUESTED || current==TIMEOUT)) CALLBACK else current
    }
}

internal data class IconReport(val target:IconTarget, val stage:IconStage, val present:Boolean?, val opened:Boolean=false) {
    val title get()=if(target==IconTarget.SHORTCUT) "快捷方式" else "小组件"
    val manualWidget get()=target==IconTarget.WIDGET && present!=true && when(stage) {
        IconStage.TIMEOUT, IconStage.DECLINED, IconStage.UNSUPPORTED, IconStage.ERROR, IconStage.MISSING -> true
        else -> false
    }
    fun label():String = when(stage) {
        IconStage.REQUESTED -> "已提交，请在系统桌面确认添加$title"
        IconStage.CALLBACK -> "桌面已回执，正在核实$title"
        IconStage.CONFIRMED -> when {
            target==IconTarget.WIDGET -> "桌面已有自定义图标小组件，点按可打开听川"
            opened -> "已固定，并已从快捷方式打开听川"
            else -> "桌面已固定，请点新图标打开听川"
        }
        IconStage.CHANGED -> when {
            target==IconTarget.WIDGET -> "已刷新现有小组件"
            opened -> "系统已接受更新，请点新图标确认外观"
            else -> "系统已接受更新，请从桌面打开快捷方式"
        }
        IconStage.TIMEOUT -> "桌面尚未确认$title，可能未弹出或已取消"
        IconStage.UNSUPPORTED -> "当前桌面不支持应用内添加$title"
        IconStage.DECLINED -> "系统未接受添加${title}的请求"
        IconStage.MISSING -> "系统未列出之前的$title，可重新添加"
        IconStage.BUSY -> "系统限制了更新频率，请稍后重试"
        IconStage.ERROR -> "无法添加或更新$title，请检查桌面设置"
        IconStage.IDLE -> if(present==null)"无法读取桌面的${title}状态" else ""
    }
}

/** A flattened local copy survives restarts and temporary photo-picker grants. */
internal data class PersonalDesign(val label:String, val bitmap:Bitmap, val circle:Boolean) {
    fun masked():Bitmap {
        val n=bitmap.width.toFloat()
        val r=n*if(circle) .5f else .24f
        val fill=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader=BitmapShader(bitmap, Shader.TileMode.CLAMP,Shader.TileMode.CLAMP)
        }
        return Bitmap.createBitmap(bitmap.width,bitmap.height,Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawRoundRect(0f,0f,n,n,r,r,fill)
        }
    }
}

internal object PersonalIcons {
    val io=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private fun prefs(c:Context)=c.getSharedPreferences("entry_guard",0)
    private fun store(c:Context)=AtomicFile(c.filesDir.resolve("personal-icon.dat"))
    @Synchronized fun load(c:Context):PersonalDesign?=runCatching {
        DataInputStream(store(c).openRead()).use { input ->
            check(input.readInt()==1)
            val label=input.readUTF()
            val circle=input.readBoolean()
            val bmp=requireNotNull(BitmapFactory.decodeStream(input))
            check(bmp.width==bmp.height && bmp.width in 1..512)
            PersonalDesign(label,bmp,circle)
        }
    }.getOrNull()
    @Synchronized fun save(c:Context, design:PersonalDesign) {
        val file=store(c)
        val stream=file.startWrite()
        try {
            val out=DataOutputStream(stream)
            out.writeInt(1)
            out.writeUTF(design.label)
            out.writeBoolean(design.circle)
            check(design.bitmap.compress(Bitmap.CompressFormat.PNG,100,out))
            out.flush()
            file.finishWrite(stream)
        } catch(error:Throwable) {
            file.failWrite(stream)
            throw error
        }
        prefs(c).edit().putBoolean("hasPersonalDesign",true).putString("label",design.label).apply()
    }
    private fun component(c:Context)=ComponentName(c,PersonalIconWidget::class.java)
    private fun ids(c:Context)=AppWidgetManager.getInstance(c).getAppWidgetIds(component(c))
    private fun views(c:Context,design:PersonalDesign?):RemoteViews {
        val view=RemoteViews(c.packageName,R.layout.personal_icon_widget)
        val label=design?.label ?: "听川"
        if(design!=null)view.setImageViewBitmap(R.id.personal_icon_picture,design.masked())
        view.setTextViewText(R.id.personal_icon_caption,label)
        view.setContentDescription(R.id.personal_icon_root,"打开$label")
        // A widget click is deliberately distinct from a pinned-shortcut verification.
        val open=Intent(c,MainActivity::class.java).setAction("${c.packageName}.OPEN_ICON_WIDGET")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        view.setOnClickPendingIntent(R.id.personal_icon_root,PendingIntent.getActivity(c,165,open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        return view
    }
    fun updateWidgets(c:Context,widgetIds:IntArray,design:PersonalDesign?=load(c)) {
        if(widgetIds.isNotEmpty())AppWidgetManager.getInstance(c).updateAppWidget(widgetIds,views(c,design))
    }
    private fun stage(c:Context,target:IconTarget)=IconStage.read(prefs(c).getString("stage_$target",null))
    private fun start(c:Context,target:IconTarget)=prefs(c).getLong("time_$target",0L)
    @Synchronized private fun mark(c:Context,target:IconTarget,value:IconStage,stamp:Long?=null) {
        if(stamp==null && stage(c,target)==value)return
        val edit=prefs(c).edit().putString("stage_$target",value.name)
        if(stamp!=null)edit.putLong("time_$target",stamp)
        edit.apply()
        AppJournal.activity("SHORTCUT","kind=$target phase=$value")
    }
    @Synchronized fun callback(c:Context,intent:Intent) {
        val t=IconTarget.entries.firstOrNull { it.name==intent.getStringExtra("kind") } ?:return
        val value=IconStage.callback(stage(c,t),start(c,t),intent.getLongExtra("at",0L))
        mark(c,t,value)
    }
    private fun receiver(c:Context,target:IconTarget,at:Long)=PendingIntent.getBroadcast(c,161+target.ordinal,
        Intent(c,ShortcutPinned::class.java).putExtra("kind",target.name).putExtra("at",at),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT)

    /** Run launcher queries off the UI thread. A successful API return acknowledges submission only. */
    fun report(c:Context,t:IconTarget):IconReport {
        val present=runCatching { when(t) {
            IconTarget.SHORTCUT -> c.getSystemService(ShortcutManager::class.java)?.pinnedShortcuts
                ?.any { it.id==EntryGuard.ID && it.isEnabled }
            IconTarget.WIDGET -> ids(c).isNotEmpty()
        } }.getOrNull()
        return synchronized(this) {
            val next=IconStage.reconcile(stage(c,t),start(c,t),System.currentTimeMillis(),present)
            mark(c,t,next)
            IconReport(t,next,present,t==IconTarget.SHORTCUT && present==true && EntryGuard.shortcutVerified(c))
        }
    }
    /** Remove the app-published shortcut from launcher menus when supported.
     * A shortcut already pinned to the home screen remains under launcher control.
     */
    fun hideShortcut(c: Context): String {
        if (android.os.Build.VERSION.SDK_INT < 25) return "当前系统不支持隐藏应用快捷方式"
        val manager = c.getSystemService(ShortcutManager::class.java)
            ?: return "当前桌面不支持快捷方式管理"
        return runCatching {
            val dynamic = manager.dynamicShortcuts.any { it.id == EntryGuard.ID }
            if (dynamic) manager.removeDynamicShortcuts(listOf(EntryGuard.ID))
            AppJournal.activity("SHORTCUT", "phase=hide_menu dynamic=$dynamic pinned=${manager.pinnedShortcuts.any { it.id == EntryGuard.ID }}")
            if (manager.pinnedShortcuts.any { it.id == EntryGuard.ID && it.isEnabled })
                ""
            else if (dynamic) "已隐藏应用快捷方式"
            else "当前没有可隐藏的应用快捷方式"
        }.getOrElse {
            AppJournal.activity("SHORTCUT", "phase=hide_menu_failed cause=${it.javaClass.simpleName}")
            "当前桌面拒绝隐藏快捷方式"
        }
    }
    /** Preserve the user's bitmap and label when an upgrade or style switch changes the real alias. */
    fun rebindShortcut(c:Context) {
        val app=c.applicationContext
        io.launch {
            runCatching {
                val manager=app.getSystemService(ShortcutManager::class.java) ?: return@launch
                val existing=manager.pinnedShortcuts.firstOrNull { it.id==EntryGuard.ID } ?: return@launch
                val alias=app.packageManager.getLaunchIntentForPackage(app.packageName)?.component ?: return@launch
                if(existing.activity==alias && existing.isEnabled)return@launch
                if(!existing.isEnabled) manager.enableShortcuts(listOf(EntryGuard.ID))
                val ok=manager.updateShortcuts(listOf(ShortcutInfo.Builder(app,EntryGuard.ID).setActivity(alias).build()))
                AppJournal.activity("SHORTCUT","phase=alias_rebind accepted=${ok}")
            }.onFailure { AppJournal.activity("SHORTCUT","phase=alias_rebind cause=${it.javaClass.simpleName}") }
        }
    }
    private fun shortcutInfo(c:Context, design:PersonalDesign):ShortcutInfo {
        val builder=ShortcutInfo.Builder(c,EntryGuard.ID).setShortLabel(design.label).setLongLabel(design.label)
            .setIcon(Icon.createWithBitmap(design.masked())).setIntent(EntryGuard.shortcut(c))
        c.packageManager.getLaunchIntentForPackage(c.packageName)?.component?.let { builder.setActivity(it) }
        return builder.build()
    }
    fun submit(c:Context,design:PersonalDesign,target:IconTarget):IconReport {
        val previous=report(c,target)
        if(previous.stage.waiting || EntryGuard.hidden(c))return previous
        try {
            save(c,design)
            when(target) {
                IconTarget.SHORTCUT -> {
                    val sm=requireNotNull(c.getSystemService(ShortcutManager::class.java))
                    val old=sm.pinnedShortcuts.firstOrNull { it.id==EntryGuard.ID }
                    val info=shortcutInfo(c,design)
                    val published=sm.dynamicShortcuts.any { it.id==EntryGuard.ID }
                    AppJournal.activity("SHORTCUT","phase=prepare supported=${sm.isRequestPinShortcutSupported} existing=${old!=null} menu=$published")
                    // Version 1.4.62 published a dynamic shortcut with the pin's id. Update its
                    // actual artwork once. Android may ignore new fields for a known shortcut id.
                    if(old!=null || published) {
                        if(old!=null && !old.isEnabled)sm.enableShortcuts(listOf(EntryGuard.ID))
                        if(!sm.updateShortcuts(listOf(info))) {
                            mark(c,target,IconStage.BUSY)
                            return report(c,target)
                        }
                    }
                    if(old!=null)mark(c,target,IconStage.CHANGED)
                    else if(!sm.isRequestPinShortcutSupported)mark(c,target,IconStage.UNSUPPORTED)
                    else request(c,target) { sm.requestPinShortcut(info,it.intentSender) }
                }
                IconTarget.WIDGET -> {
                    val wm=AppWidgetManager.getInstance(c)
                    val widgets=ids(c)
                    AppJournal.activity("SHORTCUT","phase=widget supported=${wm.isRequestPinAppWidgetSupported} existing=${widgets.size}")
                    if(widgets.isNotEmpty()) {
                        updateWidgets(c,widgets,design)
                        mark(c,target,IconStage.CHANGED)
                    } else if(!wm.isRequestPinAppWidgetSupported)mark(c,target,IconStage.UNSUPPORTED)
                    else request(c,target) { callback ->
                        // The system layout is sufficient on launchers that ignore a RemoteViews preview.
                        // A new pin request always requires the user's tap. Never repeat it on a timer.
                        val basic=previous.manualWidget || android.os.Build.MANUFACTURER.equals("vivo",true)
                        val extra=if(basic) null else Bundle().apply {
                            putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW,views(c,design))
                        }
                        AppJournal.activity("SHORTCUT","phase=widget_request preview=${!basic}")
                        wm.requestPinAppWidget(component(c),extra,callback)
                    }
                }
            }
        } catch(e:Exception) {
            AppJournal.activity("SHORTCUT","phase=error kind=$target cause=${e.javaClass.simpleName}")
            mark(c,target,IconStage.ERROR)
        }
        return report(c,target)
    }
    private fun request(c:Context,target:IconTarget,send:(PendingIntent)->Boolean) {
        val at=System.currentTimeMillis()
        val result=receiver(c,target,at)
        mark(c,target,IconStage.REQUESTED,at)
        if(!send(result))synchronized(this) {
            if(stage(c,target)==IconStage.REQUESTED && start(c,target)==at)mark(c,target,IconStage.DECLINED)
        }
    }
}

class PersonalIconWidget:AppWidgetProvider() {
    override fun onUpdate(context:Context,manager:AppWidgetManager,appWidgetIds:IntArray) {
        val app=context.applicationContext
        val pending=goAsync()
        PersonalIcons.io.launch {
            try {
                PersonalIcons.updateWidgets(app,appWidgetIds)
                PersonalIcons.report(app,IconTarget.WIDGET)
            } catch(e:Exception) {
                AppJournal.activity("SHORTCUT","phase=widget_update_failed cause=${e.javaClass.simpleName}")
            } finally { pending.finish() }
        }
    }
}

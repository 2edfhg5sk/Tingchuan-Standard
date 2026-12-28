package btm.m.auraplayer.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.EntryGuard
import btm.m.auraplayer.IconReport
import btm.m.auraplayer.IconTarget
import btm.m.auraplayer.PersonalDesign
import btm.m.auraplayer.PersonalIcons
import androidx.lifecycle.compose.LifecycleResumeEffect
import btm.m.auraplayer.R
import btm.m.auraplayer.data.IconStyle
import btm.m.auraplayer.data.visibleIcon
import btm.m.auraplayer.data.linkedIcon
import btm.m.auraplayer.data.LauncherIconMode
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class IconCrop(val scale:Float=1f,val x:Float=0f,val y:Float=0f) {
    fun adjusted(w:Int,h:Int,zoom:Float,dx:Float,dy:Float):IconCrop {
        val z=(scale*zoom).coerceIn(1f,5f)
        fun clamp(value:Float,side:Int):Float {
            val edge=((side*z/minOf(w,h)-1f)/2f).coerceAtLeast(0f)
            return value.coerceIn(-edge,edge)
        }
        return IconCrop(z,clamp(x+dx,w),clamp(y+dy,h))
    }
}

private data class Artwork(val res:Int,val image:Bitmap?,val crop:IconCrop,val logo:Boolean) {
    fun draw(c:Context,canvas:AndroidCanvas,n:Int) {
        canvas.save()
        canvas.clipRect(0,0,n,n)
        if (image != null) canvas.drawColor(0xff192033.toInt())
        if(image==null) {
            val icon = c.getDrawable(res) as AdaptiveIconDrawable
            val margin=n/4
            listOf(icon.background,icon.foreground).forEach {
                it?.setBounds(-margin,-margin,n+margin,n+margin)
                it?.draw(canvas)
            }
        } else {
            val factor=n*crop.scale/minOf(image.width,image.height)
            val w=image.width*factor
            val h=image.height*factor
            val l=(n-w)/2+crop.x*n
            val t=(n-h)/2+crop.y*n
            canvas.drawBitmap(image,null,RectF(l,t,l+w,t+h),Paint(Paint.FILTER_BITMAP_FLAG))
            if(logo) {
                canvas.drawColor(0x55000000)
                c.getDrawable(R.drawable.ic_sonora_mono)?.apply {
                    setBounds(-n/4,-n/4,n+n/4,n+n/4)
                    draw(canvas)
                }
            }
        }
        canvas.restore()
    }
    fun render(c:Context,n:Int) = Bitmap.createBitmap(n,n,Bitmap.Config.ARGB_8888).also { draw(c,AndroidCanvas(it),n) }
}

/** Built-in adaptive icons only. No Activity, user artwork or custom name enters the cache. */
internal object IconPreviews {
    private const val tilePx=160
    private const val previewPx=352
    private val tiles=android.util.LruCache<Int,ImageBitmap>(32)
    private val previews=android.util.LruCache<Int,ImageBitmap>(3)
    private val paintLock=Mutex()
    private fun cache(large:Boolean)=if(large)previews else tiles
    fun cached(id:Int,large:Boolean)=cache(large).get(id)
    private suspend fun draw(app:Context,id:Int,large:Boolean):ImageBitmap {
        cached(id,large)?.let { return it }
        return paintLock.withLock {
            cached(id,large) ?: Artwork(id,null,IconCrop(),false).render(app,if(large)previewPx else tilePx)
                .asImageBitmap().also { cache(large).put(id,it) }
        }
    }
    suspend fun warm(app:Context,style:IconStyle,dark:Boolean)=withContext(Dispatchers.Default) {
        draw(app,if(dark)style.dark else style.light,true)
        for(item in IconStyle.entries) {
            ensureActive()
            draw(app,if(dark)item.dark else item.light,false)
        }
    }
    @Composable fun Picture(id:Int,description:String,large:Boolean,modifier:Modifier) {
        val app=LocalContext.current.applicationContext
        key(id,large) {
            var bitmap by remember { mutableStateOf(cached(id,large)) }
            if(bitmap==null) LaunchedEffect(id,large) {
                bitmap=withContext(Dispatchers.Default) { draw(app,id,large) }
            }
            val shown=bitmap ?: if(large)cached(id,false) else null
            if(shown!=null) Image(shown,description,modifier)
            else Box(modifier.background(MiuixTheme.colorScheme.onSurface.copy(alpha=.07f)))
        }
    }
}

@Composable
private fun StudioButton(label:String,selected:Boolean=false,modifier:Modifier=Modifier,click:()->Unit) {
    val colors=MiuixTheme.colorScheme
    val bg=if(selected) colors.primary else colors.onSurface.copy(alpha=.07f)
    Box(modifier.heightIn(min=46.dp).clip(RoundedCornerShape(16.dp)).background(bg)
        .clickable(onClick=click).padding(horizontal=8.dp,vertical=9.dp),contentAlignment=Alignment.Center) {
        Text(label,color=if(selected) colors.onPrimary else colors.onSurface,fontSize=14.sp)
    }
}

@Composable
internal fun IconStudio(model:AuraViewModel,close:()->Unit) {
    val c=LocalContext.current
    val app=model.app
    val saved=model.settings.value
    val scope=rememberCoroutineScope()
    val prefs=remember { c.getSharedPreferences("entry_guard",0) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,_->revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val hidden=remember(revision){EntryGuard.hidden(c)}
    val trial=remember(revision){EntryGuard.trial(c)}
    var restricted by remember { mutableStateOf<Boolean?>(null) }
    var style by rememberSaveable { mutableStateOf(saved.visibleIcon) }
    var mode by rememberSaveable { mutableStateOf(saved.launcherIconMode) }
    val night=mode.usesDarkIcon(isSystemInDarkTheme(),saved.theme)
    var personal by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf(prefs.getString("label","听川").orEmpty()) }
    // This sentinel is local only. We never persist photo picker paths or short-lived grants.
    val draft="personal-icon:local"
    var uri by rememberSaveable { mutableStateOf(if(prefs.getBoolean("hasPersonalDesign",false))draft else "") }
    var crop by remember { mutableStateOf(IconCrop()) }
    var logo by rememberSaveable { mutableStateOf(false) }
    var circle by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        foreground=true
        onPauseOrDispose { foreground=false;restricted=null }
    }
    var shortcut by remember { mutableStateOf<IconReport?>(null) }
    var widget by remember { mutableStateOf<IconReport?>(null) }
    var recheck by remember { mutableIntStateOf(0) }
    var checkedAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(personal,foreground,revision,recheck,hidden) {
        if(!personal || !foreground || hidden)return@LaunchedEffect
        restricted=withContext(Dispatchers.IO) { EntryGuard.blocked(app) }
        for(wait in listOf(0L,1100L,3500L,11_000L)) {
            if(wait>0)delay(wait)
            val reports=withContext(Dispatchers.IO) {
                PersonalIcons.report(app,IconTarget.SHORTCUT) to PersonalIcons.report(app,IconTarget.WIDGET)
            }
            shortcut=reports.first
            widget=reports.second
            checkedAt=System.currentTimeMillis()
            if(!reports.first.stage.waiting && !reports.second.stage.waiting)break
        }
    }
    var busy by remember { mutableStateOf(false) }
    fun say(s:String) = Toast.makeText(c,s,Toast.LENGTH_LONG).show()
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){ if(it!=null){uri=it.toString();crop=IconCrop()} }
    var image by remember(uri){mutableStateOf<Bitmap?>(null)}
    LaunchedEffect(uri,personal) {
        if(!personal || image!=null)return@LaunchedEffect
        if(uri==draft) {
            val existing=withContext(Dispatchers.IO) { PersonalIcons.load(app) }
            if(existing==null) {
                uri=""
                prefs.edit().remove("hasPersonalDesign").apply()
            } else {
                image=existing.bitmap
                circle=existing.circle
            }
        } else if(uri.isNotBlank()) {
            val b=runCatching { withContext(Dispatchers.IO){
                val result=SingletonImageLoader.get(c).execute(ImageRequest.Builder(c).data(uri)
                    .size(1536).allowHardware(false).build()) as? SuccessResult
                result?.image?.toBitmap()
            }
            }.getOrNull()
            ensureActive()
            if(b==null){uri="";say("图片无法读取，请重新选择")} else image=b
        }
    }
    val art=Artwork(if(night)style.dark else style.light,if(personal) image else null,crop,logo)
    val mask=RoundedCornerShape(if(circle) 50 else 24)
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")){ dest->
        if(dest!=null) scope.launch {
            busy=true
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(c.contentResolver.openOutputStream(dest)).use {
                        check(art.render(c,1024).compress(Bitmap.CompressFormat.PNG,100,it))
                    }
                }
                say("已保存 1024 × 1024 PNG")
            } catch(e:CancellationException){throw e} catch(_:Exception){say("保存失败，请检查目标位置")}
            finally {busy=false}
        }
    }
    fun applyStyle() {
        if(model.app.setLauncherIconMode(mode,style)) {
            say(if(shortcut?.present==true)"已替换听川应用图标。旧快捷方式可在桌面长按移除" else "已替换应用图标，桌面可能稍后刷新")
        } else say("无法确认应用入口，请恢复后重试")
    }
    fun editLabel(){
        val field=android.widget.EditText(c).apply {
            setSingleLine()
            hint="听川"
            filters=arrayOf(android.text.InputFilter.LengthFilter(16))
            setText(name)
            selectAll()
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val dialog=android.app.AlertDialog.Builder(c).setTitle("快捷方式名称").setView(field)
            .setPositiveButton("确定"){_,_->
                name=field.text.toString().filterNot(Char::isISOControl).trim().ifBlank{"听川"}
                prefs.edit().putString("label",name).apply()
            }.setNegativeButton("取消",null).create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnShowListener {
            field.requestFocus()
            field.post { field.windowInsetsController?.show(android.view.WindowInsets.Type.ime()) }
        }
        field.setOnEditorActionListener { _,action,_ ->
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE) false else dialog.getButton(-1).performClick()
        }
        dialog.show()
    }
    fun applyDesign(target:IconTarget?=null,goHome:Boolean=false) {
        if(busy || !foreground || hidden)return
        val label=name.trim().ifBlank { "听川" }
        val round=circle
        busy=true
        scope.launch {
            try {
                val result=withContext(Dispatchers.IO) {
                    val design=PersonalDesign(label,art.render(c,256),round)
                    ensureActive()
                    if(target==null) {
                        PersonalIcons.save(app,design)
                        null
                    } else PersonalIcons.submit(app,design,target)
                }
                if(result!=null) {
                    if(result.target==IconTarget.SHORTCUT)shortcut=result else widget=result
                    recheck++
                    say(result.label().ifEmpty { "请检查系统桌面" })
                } else if(goHome && foreground) {
                    say("已保存。长按桌面空白处，选择小组件里的听川自定义图标")
                    runCatching { c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { say("请返回桌面，长按空白处添加小组件") }
                } else say("已保存到听川，之后可从桌面添加自定义图标小组件")
            } catch(cancel:CancellationException){ throw cancel }
            catch(_:Exception){ say("保存图标失败，请重新选择图片并重试") }
            finally { busy=false }
        }
    }
    var visible by remember { mutableStateOf(true) }
    // Stage lower rows during sheet entry. Keep their exact space so the sheet never reanchors.
    var lowerIconsReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        lowerIconsReady = true
    }
    AuraMochiSheet(show=visible,onDismissRequest={visible=false},onDismissFinished=close,initiallyExpanded=true) {
        AuraMochiSheetHeader(title="应用图标",onClose={visible=false},onConfirm=null)
        AuraMochiSheetContent(modifier=Modifier.align(Alignment.CenterHorizontally).widthIn(max=500.dp)) {
            if(hidden) {
                Text(if(trial) "请在 60 秒内从桌面点开自定义快捷方式，否则将自动恢复原入口。" else "原入口已隐藏。更换桌面或删除快捷方式前，请先恢复。")
                StudioButton("恢复听川原入口",true,Modifier.fillMaxWidth()) {
                    say(if(EntryGuard.restore(c)) "原入口已开启" else "恢复失败，请重试")
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                StudioButton("图标库",!personal,Modifier.weight(1f)){personal=false}
                StudioButton("自定义",personal,Modifier.weight(1f)){personal=true}
            }
            val picture=art.image
            val gestures=if(picture==null) Modifier else Modifier.pointerInput(picture) {
                detectTransformGestures { _,pan,zoom,_ ->
                    crop=crop.adjusted(picture.width,picture.height,zoom,pan.x/size.width,pan.y/size.height)
                }
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(
                Brush.linearGradient(listOf(Color(0xff243450),Color(0xff476478),Color(0xff947d89)))).padding(18.dp),
                horizontalArrangement=Arrangement.spacedBy(18.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    if(picture==null)IconPreviews.Picture(art.res,style.label,true,Modifier.size(112.dp).clip(mask))
                    else Canvas(Modifier.size(112.dp).clip(mask).then(gestures)) {
                        art.draw(c,drawContext.canvas.nativeCanvas,size.width.toInt())
                    }
                    Text(if(personal) name.trim().ifBlank{"听川"} else "听川",color=Color.White,fontSize=14.sp,maxLines=1,modifier=Modifier.widthIn(max=120.dp).padding(top=6.dp))
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(if(picture!=null) "双指缩放，拖动取景" else style.label+" · "+if(night)"深色" else "浅色",color=Color.White)
                    StudioButton(if(circle)"预览圆角" else "预览圆形",true){circle=!circle}
                }
            }
            if(!personal){
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    LauncherIconMode.entries.forEach { option ->
                        val label=when(option){LauncherIconMode.DARK->"深色";LauncherIconMode.LIGHT->"浅色";LauncherIconMode.SYSTEM->"随系统";LauncherIconMode.APP->"随应用"}
                        StudioButton(label,mode==option,Modifier.weight(1f)){mode=option}
                    }
                }
                Text("直接替换听川应用图标，保留一个可打开应用的入口，不带快捷方式角标。",fontSize=13.sp)
                if (saved.linkedIcon != null) Text("桌面正跟随开场。应用其他图标将关闭跟随。", fontSize = 13.sp)
                remember { IconStyle.entries.chunked(4) }.forEachIndexed { row, group ->
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        group.forEach { item ->
                            val res=if(night)item.dark else item.light
                            val colors=MiuixTheme.colorScheme
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                .background(if(style==item)colors.primary.copy(alpha=.15f) else Color.Transparent)
                                .clickable{style=item}.padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                if (row < 2 || lowerIconsReady) IconPreviews.Picture(res,item.label,false,Modifier.size(54.dp).clip(mask))
                                else Spacer(Modifier.size(54.dp))
                                Text(item.label,fontSize=13.sp,color=if(item==style)colors.primary else colors.onSurface)
                            }
                        }
                    }
                }
                if(!hidden) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    StudioButton("恢复默认",false,Modifier.weight(1f)){style=IconStyle.Classic;mode=LauncherIconMode.SYSTEM;applyStyle()}
                    StudioButton("替换原图标",true,Modifier.weight(1f)){applyStyle()}
                }
            } else {
                val cover=model.current?.artwork.orEmpty()
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    StudioButton("相册图片",false,Modifier.weight(1f)){runCatching{picker.launch("image/*")}.onFailure{say("没有可用的图片选择器")}}
                    StudioButton("当前封面",false,Modifier.weight(1f)){if(cover.isBlank()) say("当前歌曲没有可用封面") else {uri=cover;crop=IconCrop()}}
                }
                if(picture!=null) Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    StudioButton("听川标志",logo,Modifier.weight(1f)){logo=!logo}
                    StudioButton("重置",false,Modifier.weight(1f)){crop=IconCrop()}
                    StudioButton("用图标库",false,Modifier.weight(1f)){uri=""}
                }
                Text("自选图片和名称推荐用 1×1 小组件，可避开快捷方式右下角的应用标识。若只想保留一个入口，可在图标库替换原图标。",fontSize=13.sp)
                StudioButton("编辑名称 · "+name.ifBlank{"听川"},false,Modifier.fillMaxWidth()){editLabel()}
                val ready=uri.isBlank() || picture!=null
                if(!ready) Text("正在读取图片…")
                else if(busy)Text("正在处理图标…")
                else {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        StudioButton("导出 PNG",false,Modifier.weight(1f)){runCatching{export.launch("听川图标.png")}.onFailure{say("无法打开文件选择器")}}
                        if(!hidden)StudioButton("仅保存设计",false,Modifier.weight(1f)){applyDesign()}
                    }
                    if(!hidden) {
                        if(widget?.stage?.waiting!=true)StudioButton(when {
                            widget?.present==true -> "更新桌面图标小组件"
                            widget?.manualWidget==true -> "重新请求添加 1×1 小组件"
                            else -> "添加无快捷方式角标的图标 · 1×1"
                        },true,Modifier.fillMaxWidth()){applyDesign(IconTarget.WIDGET)}
                        widget?.label()?.takeIf { it.isNotEmpty() }?.let { Text(it,fontSize=13.sp) }
                        if(widget?.present!=true) {
                            Text("若没有确认框，长按桌面空白处 → 小组件或原子组件 → 听川 → 自定义图标，拖到桌面。",fontSize=13.sp)
                            if(widget?.manualWidget==true) StudioButton("保存并去桌面手动添加",false,Modifier.fillMaxWidth()) {
                                applyDesign(goHome=true)
                            }
                        }
                        if(shortcut?.stage?.waiting!=true)StudioButton(
                            if(shortcut?.present==true)"更新普通快捷方式" else "添加普通快捷方式",false,Modifier.fillMaxWidth()
                        ){applyDesign(IconTarget.SHORTCUT)}
                        StudioButton("隐藏快捷方式",false,Modifier.fillMaxWidth()) {
                            scope.launch {
                                val message=withContext(Dispatchers.IO) { PersonalIcons.hideShortcut(app) }
                                if(message.isEmpty()) {
                                    android.app.AlertDialog.Builder(c).setTitle("移除桌面快捷方式")
                                        .setMessage("已固定的图标需要在桌面长按，选择「移除」或拖到移除区。请保留听川原图标，勿选择卸载。")
                                        .setPositiveButton("前往桌面") { _,_ ->
                                            runCatching { c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
                                                .onFailure { say("请返回桌面操作") }
                                        }.setNegativeButton("取消",null).show()
                                } else say(message)
                                recheck++
                            }
                        }
                        Text("普通快捷方式的角标由系统桌面添加，应用无法去掉。确认新入口能打开听川后，可以长按旧快捷方式选择移除。",fontSize=13.sp)
                        shortcut?.label()?.takeIf { it.isNotEmpty() }?.let { Text(it,fontSize=13.sp) }
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            StudioButton("检查桌面状态",false,Modifier.weight(1f)){recheck++}
                            StudioButton("应用设置",false,Modifier.weight(1f)){
                                runCatching {
                                    c.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+c.packageName)))
                                }.onFailure { say("请进入系统应用管理，允许创建桌面快捷方式") }
                            }
                        }
                    }
                }
                if(!hidden && restricted==true) {
                    Text("此桌面可能将隐藏的应用替换为“应用信息”。听川会保留可正常打开的入口。如只想在主屏保留自选图标，可使用抽屉模式，在主屏长按原图标选择移除。没有移除选项时请勿卸载。",fontSize=13.sp)
                    StudioButton("去图标库替换原图标",false,Modifier.fillMaxWidth()){personal=false}
                }
                if(!hidden && restricted==false)StudioButton(if(advanced)"收起原入口设置" else "保留快捷方式，隐藏原图标",false,Modifier.fillMaxWidth()) {
                    advanced=!advanced
                    confirm=false
                }
                if(!hidden && advanced && restricted==false){
                    fun mark(key:String):String = when {
                        key=="opened" && shortcut?.present!=true -> "未确认固定"
                        !EntryGuard.fresh(prefs.getLong(key,0L),checkedAt) -> "待验证"
                        else -> "已验证"
                    }
                    Text("仅隐藏原入口需要在 10 分钟内分别点开快捷方式和恢复磁贴。小组件不能替代恢复验证。",fontSize=13.sp)
                    Text("快捷方式 "+mark("opened")+" · 恢复听川 "+mark("tile"),fontSize=13.sp)
                    var tileMsg by remember { mutableStateOf("") }
                    StudioButton("添加「恢复听川」快捷设置磁贴", false, Modifier.fillMaxWidth()) {
                        EntryGuard.requestAddTile(c) { msg -> tileMsg = msg; say(msg) }
                    }
                    if(tileMsg.isNotBlank()) Text(tileMsg,fontSize=13.sp)
                    if(confirm) {
                        Text("隐藏后需在 60 秒内再点开快捷方式。若打不开，可随时下拉点「恢复听川」。")
                        StudioButton("确认试用隐藏",true,Modifier.fillMaxWidth()){
                            confirm=false
                            if(!EntryGuard.hide(app)) {
                                restricted=EntryGuard.blocked(c)
                                say(if(restricted==true)"桌面会保留应用信息入口，已尝试恢复正常图标" else "无法核实隐藏结果，请保留原入口")
                            }
                        }
                        StudioButton("取消"){confirm=false}
                    } else StudioButton("验证并隐藏原入口",false,Modifier.fillMaxWidth()){
                        if(EntryGuard.ready(c)) confirm=true else say("请先固定桌面快捷方式，并验证快捷方式和恢复磁贴")
                    }
                }
            }
        }
    }
}

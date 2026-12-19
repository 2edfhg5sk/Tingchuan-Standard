// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import btm.m.auraplayer.update.*
import btm.m.auraplayer.data.AppJournal
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable internal fun FeedbackMessage(title:String,body:String) {
    Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=12.dp)) {
        Text(title,style=MiuixTheme.textStyles.body2,color=MiuixTheme.colorScheme.primary)
        Spacer(Modifier.height(5.dp))
        Text(body,style=MiuixTheme.textStyles.body1,color=MiuixTheme.colorScheme.onSurface)
    }
}

@Composable internal fun FeedbackPage(padding:PaddingValues) {
    val c=LocalContext.current.applicationContext
    val f=FeedbackClient
    val scope=rememberCoroutineScope()
    var history by remember {mutableStateOf(f.history(c))}
    var draft by remember {mutableStateOf("")}
    var edit by remember {mutableStateOf("")}
    var category by remember {mutableStateOf("bug")}
    var snapshot by remember { mutableStateOf<LogSnapshot?>(null) }
    val logs=snapshot?.rows.orEmpty()
    var panel by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    var status by remember {mutableStateOf("开发者公开答复时，问题摘要也可能公开。请勿填写隐私信息。")}
    var active by remember {mutableStateOf<Receipt?>(null)}
    var chat by remember {mutableStateOf<Discussion?>(null)}
    var contact by remember { mutableStateOf("") }
    var contactKind by remember { mutableStateOf("email") }
    var bind by remember { mutableStateOf<Receipt?>(null) }
    var draftContact by remember { mutableStateOf<FeedbackClient.Contact?>(null) }
    val retries=remember { mutableStateMapOf<Long,FeedbackClient.Contact>() }
    val contactState=remember { mutableStateMapOf<Long,String>() }
    fun openContact(ticket:Receipt?){
        contact=""
        bind=ticket
        panel="contactKind"
    }
    suspend fun sendFor(ticket:Receipt?, entry:FeedbackClient.Contact?):String {
        if(entry==null)return ""
        if(ticket==null || !ticket.valid())return " · 无法关联，联系方式未发送"
        return try {
            val receipt=withContext(Dispatchers.IO){ checkNotNull(f.bindContact(ticket,entry){ owner, value -> f.uploadContact(c,owner,value) }) }
            retries.remove(ticket.id)
            contactState[ticket.id]="已关联 · 联系方式回执 #"+receipt
            " · 联系方式已关联 #"+ticket.id
        } catch(e:CancellationException){throw e}
          catch(e:Exception){
            retries[ticket.id]=entry
            contactState[ticket.id]=(e as? FeedbackFailure)?.hint ?: "回执未确认，请核实后再试"
            " · 联系方式未确认，请在会话 #"+ticket.id+" 中处理，无需重发反馈"
        }
    }
    var follow by remember {mutableStateOf<Receipt?>(null)}
    var message by remember {mutableStateOf("")}
    var chatStatus by remember {mutableStateOf("")}
    var public by remember {mutableStateOf<List<DeveloperNote>?>(null)}
    fun runTask(task:suspend ()->Unit){
        if(busy)return
        busy=true
        scope.launch{
            try{task()}
            catch(e:CancellationException){throw e}
            catch(e:FeedbackFailure){status=e.hint}
            catch(_:Exception){status="未收到有效回执，请检查网络。如已发送，请勿重复提交。"}
            finally{busy=false}
        }
    }
    fun load(item:Receipt)=runTask {
        if(active?.id!=item.id)chat=null
        active=item
        chatStatus="正在刷新…"
        try {
            chat=withContext(Dispatchers.IO){f.load(item)}
            chatStatus="会话已刷新"
        } catch(e:CancellationException){throw e}
          catch(e:FeedbackFailure){chatStatus=e.hint}
          catch(_:Exception){chatStatus="刷新失败，点按重试"}
    }
    if(panel=="preview"){
        androidx.activity.compose.BackHandler {panel=""}
        LazyColumn(pageContentModifier(),contentPadding=padding){
            item { Preference("返回反馈", snapshot?.label) {panel=""} }
            items(logs.size){i->
                val row=logs[i]
                FeedbackMessage(row.group+" · "+row.event,listOf(row.time,row.level,row.source,row.value).joinToString(" "))
            }
        }
        return
    }
    LazyColumn(pageContentModifier(),contentPadding=padding,verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Group("意见反馈"){
            Preference("问题类型",f.categories[category],!busy){panel="type"}
            Preference("填写反馈",draft.take(86).ifBlank{"描述操作步骤、实际表现或建议 · 5 至 2000 字"},!busy){
                edit=draft;panel="edit"
            }
            SwitchPreference("附上诊断日志",snapshot?.label ?: "默认不上传 · 仅限脱敏事件，最大 2 MiB",snapshot!=null,!busy){on->
                if(!on){snapshot=null;status="已取消附加日志"} else runTask{
                    snapshot=withContext(Dispatchers.IO){
                        LogSnapshot.build(AppJournal.read().asReversed().mapNotNull(DiagnosticReader::parse))
                    }
                    status=if(snapshot==null)"暂无可上传的事件" else "已选中诊断快照，提交前可在本机查看"
                }
            }
            if(snapshot!=null)Preference("查看日志内容","仅发送预览中的事件，不含账号和链接",!busy){panel="preview"}
            Preference("联系方式（选填）",draftContact?.let { f.contactKinds[it.kind]+" · 将随本条反馈提交，点按修改" }
                ?: "仅关联本次反馈，不写入公开正文",!busy,startAction=studioIcon("edit")){openContact(null)}
            if(draftContact!=null)Preference("移除本次联系方式",enabled=!busy){draftContact=null}
            Preference(if(busy)"处理中…" else "提交反馈",status,!busy){if(f.valid(draft))panel="send" else {edit=draft;panel="edit"}}
        }}
        item{Group("与开发者的会话"){
            Preference("公开答疑",if(public==null)"查看适用于此版本的开发者答复" else "刷新 · "+public!!.size+" 条",!busy){
                runTask{
                    public=withContext(Dispatchers.IO){f.publicNotes()}
                    status="公开答疑已刷新"
                }
            }
            if(history.isEmpty())Preference("暂无会话","发送反馈后在这里查看回复。回执仅存本机。",false){}
            history.forEach{ticket->
                val selected=active?.id==ticket.id
                val ref=if(ticket.parent>0)" · 补充 #"+ticket.parent else ""
                Preference(ticket.label+" #"+ticket.id+ref,if(selected)chatStatus.ifBlank{"查看开发者回复"} else "查看开发者回复",!busy){load(ticket)}
                if(selected){
                    val pending=retries[ticket.id]
                    val state=contactState[ticket.id] ?: f.contactReceipt(c,ticket)?.let {"已关联 · 联系方式回执 #"+it}
                    Preference(if(pending!=null)"重试关联联系方式 #"+ticket.id else "反馈 #"+ticket.id+" 的联系方式",
                        state ?: "可选 · 仅关联此条反馈",!busy && (pending!=null || state==null),startAction=studioIcon("edit")){
                        if(pending==null) openContact(ticket) else {
                            bind=ticket;contact=pending.text;contactKind=pending.kind;panel="confirmContact"
                        }
                    }
                    if(pending!=null)Preference("放弃本次重试",enabled=!busy){retries.remove(ticket.id);contactState.remove(ticket.id)}
                }
                if(selected)chat?.let{thread->
                    FeedbackMessage("我的反馈 · "+if(thread.status=="unread")"待查看" else "已查看",thread.question)
                    if(thread.replies.isEmpty())Preference("等待开发者回复","点按上方会话可刷新",false){}
                    thread.replies.forEach{reply->FeedbackMessage("开发者 · "+reply.time.take(10),reply.answer)}
                    Preference("继续反馈","引用 #"+ticket.id+"，另建回执，不附带日志",!busy,startAction=studioIcon("edit")){
                        if(follow?.id!=ticket.id)message=""
                        follow=ticket;panel="reply"
                    }
                    history.firstOrNull{it.id==ticket.parent}?.let{original->
                        Preference("查看原反馈 #"+original.id,enabled=!busy){load(original)}
                    }
                    history.filter{it.parent==ticket.id}.forEach{child->
                        Preference("查看补充 #"+child.id,enabled=!busy){load(child)}
                    }
                }
            }
            if(history.isNotEmpty())Preference("清除本机会话回执","不会删除服务端的反馈",!busy){panel="clear"}
        }}
        public?.let {notes->
            if(notes.isEmpty())item{Preference("尚无公开答复",enabled=false){}}
            notes.forEach{note->item{Group("公开答疑 · "+note.time.take(10)){
                FeedbackMessage("问题",note.question)
                FeedbackMessage("开发者",note.answer)
            }}}
        }
    }
    follow?.let{ticket->
        val prefix="补充反馈 #"+ticket.id+"\n"
        val limit=2000-prefix.length
        AuraInputSheet(panel=="reply","补充反馈 #"+ticket.id,{panel=""},{panel="confirmReply"},
            summary="5 至 "+limit+" 字 · 仅引用编号，不沿用原联系方式。提交后可在新会话中单独关联。",confirmEnabled=f.followUp(ticket.id,message)!=null,confirmLabel="下一步"){
            MochiFormField(message,{message=it.take(4000)},Modifier.fillMaxWidth(),label="补充说明",maxLines=5)
        }
        AuraConfirmationDialog(panel=="confirmReply","发送补充反馈？","将附上原反馈编号 #"+ticket.id+"、平台和版本，不发送原文、查询码或日志。公开答复可能展示问题摘要。","发送",{panel="reply"}){
            panel=""
            runTask {
                val kind=f.categories.entries.firstOrNull{it.value==ticket.label}?.key ?: "other"
                val result=try{withContext(Dispatchers.IO+NonCancellable){f.submit(c,kind,message,null,ticket.id)}}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){chatStatus=(e as? FeedbackFailure)?.hint ?: "回执未确认，请勿重复提交";throw e}
                history=f.history(c)
                message="";follow=null;status=result.second
                active=result.first;chat=null;chatStatus="点按查看补充反馈"
            }
        }
    }
    if(panel=="contactKind")CompactActionPanel(true,{panel="";bind=null},"选择联系方式"){
        f.contactKinds.forEach{(kind,name)->Preference(name){
            contactKind=kind
            contact=draftContact?.takeIf { bind==null && it.kind==kind }?.text.orEmpty()
            panel="contact"
        }}
    }
    val binding=bind?.let{"关联反馈 #"+it.id} ?: "仅随本次反馈发送"
    val label=f.contactKinds.getValue(contactKind)
    AuraInputSheet(panel=="contact",label,{panel="";contact="";bind=null},{
        if(bind==null){
            draftContact=FeedbackClient.Contact(contactKind,contact.trim())
            contact="";panel=""
        }else panel="confirmContact"
    },
        summary=binding+" · "+when(contactKind){
            "email"->"请填写有效的电子邮箱"
            "phone"->"至少 6 位数字，可含区号、空格或短横线"
            else->"请注明联系方式类型，3 至 120 字"
        },confirmEnabled=!busy && f.validContact(contactKind,contact),confirmLabel=if(bind==null)"保存" else "下一步"){
        MochiFormField(contact,{contact=it.take(240)},Modifier.fillMaxWidth(),label=label,singleLine=true)
    }
    bind?.let { ticket ->
        AuraConfirmationDialog(panel=="confirmContact","发送联系方式？",
            binding+"。仅提交所填"+label+"、平台、版本和本条反馈核验信息，不重发正文或日志。","发送",{panel="contact"}){
            val entry=FeedbackClient.Contact(contactKind,contact.trim())
            panel="";contact="";bind=null
            runTask {
                withContext(NonCancellable){ sendFor(ticket,entry) }
            }
        }
    }
    if(panel=="type")AuraActionSheet(show=true,onDismissRequest={panel=""},title="问题类型",initiallyExpanded=true){
        f.categories.forEach{(id,name)->Preference(name,if(category==id)"已选中" else null){category=id;panel=""}}
    }
    AuraInputSheet(panel=="edit","填写反馈",{panel=""},{draft=edit.trim();panel=""},summary="5 至 2000 字 · 公开答疑可能展示问题摘要，请勿填写账号、密钥或联系方式。",confirmEnabled=f.valid(edit),confirmLabel="保存"){
        MochiFormField(edit,{edit=it.take(4000)},Modifier.fillMaxWidth(),label="问题描述",maxLines=5)
    }
    AuraConfirmationDialog(panel=="send","确认发送给开发者？","将发送问题类型、正文、平台和版本。"+(if(logs.isEmpty())"不含日志。" else "包含预览的 "+logs.size+" 条诊断事件。")+(draftContact?.let { "将以本次反馈编号关联"+f.contactKinds[it.kind]+"，仅开发者可见。" } ?: "不附联系方式。")+"开发者公开答复时可能展示问题摘要。","发送",{panel=""}){
        panel=""
        runTask {
            val attachment=snapshot?.text
            val entry=draftContact
            withContext(NonCancellable){
                val result=withContext(Dispatchers.IO){f.submit(c,category,draft,attachment)}
                history=f.history(c)
                draft="";edit="";snapshot=null;draftContact=null
                active=result.first;chat=null;chatStatus="点按查看会话"
                status=result.second+sendFor(result.first,entry)
            }
        }
    }
    AuraConfirmationDialog(panel=="clear","清除本机会话回执？","清除后将无法再通过本机查看这些私人回复。","清除",{panel=""},destructive=true){
        f.forget(c);contactState.clear();retries.clear();bind=null;contact="";history=emptyList();chat=null;active=null;follow=null;message="";chatStatus="";panel=""
    }
}

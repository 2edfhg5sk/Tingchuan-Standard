// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LocalStudioPanel = staticCompositionLocalOf { false }

/** Reserve a row instead of floating the editor over navigation, lyrics, or sheet handles. */
@Composable
internal fun StudioBar(studio: LayoutStudio?, sheet: Boolean = false) {
    if (studio == null || !studio.editing) return
    val insets = if (sheet) Modifier else Modifier.windowInsetsPadding(
        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    )
    Row(
        Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.surface).then(insets)
            .height(44.dp).padding(horizontal=8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        GlassToolbarIconButton(MiuixIcons.Symbol.Edit.toImageVector(), "定制布局与分组",
            backdrop=null, collapsedFraction=1f, buttonSize=40.dp, iconSize=20.dp) { studio.options=true }
        top.yukonga.miuix.kmp.basic.Text(
            if(studio.dirty)"定制中 · 未保存" else "定制布局",
            modifier=Modifier.weight(1f).padding(start=6.dp),maxLines=1,
            color=MiuixTheme.colorScheme.onSurfaceVariantSummary,style=MiuixTheme.textStyles.body2
        )
        if (studio.canUndo) GlassToolbarIconButton(MiuixIcons.Symbol.ChevronBackward.toImageVector(), "撤销上一步",
            backdrop=null, collapsedFraction=1f, buttonSize=40.dp, iconSize=20.dp) { studio.undo() }
        if (studio.canRedo) GlassToolbarIconButton(MiuixIcons.Symbol.ChevronForward.toImageVector(), "重做上一步",
            backdrop=null, collapsedFraction=1f, buttonSize=40.dp, iconSize=20.dp) { studio.redo() }
        GlassToolbarIconButton(MiuixIcons.Symbol.Ok.toImageVector(), "保存并退出定制",
            backdrop=null, collapsedFraction=1f, buttonSize=40.dp, iconSize=20.dp) { studio.save() }
    }
}

/** Keep one stable content slot, including while entering/exiting edit mode. */
@Composable
internal fun StudioPanelHost(studio:LayoutStudio?, sheet:Boolean, panel:Boolean, content:@Composable ()->Unit) {
    val editingHost=studio!=null && !panel
    Column(Modifier.fillMaxSize()) {
        if(editingHost) StudioBar(studio,sheet)
        val taken = if (!sheet && editingHost && studio?.editing == true) WindowInsets.safeDrawing.only(WindowInsetsSides.Top) else WindowInsets(0,0,0,0)
        val board=remember { StudioDragBoard() }
        val host=Modifier.fillMaxWidth().weight(1f).consumeWindowInsets(taken)
        CompositionLocalProvider(LocalDragBoard provides board) {
            Box(if(studio?.editing==true)board.overlay(host) else host) { content() }
        }
    }
}

internal class StudioHistory(private val limit:Int=24) {
    private val back=ArrayDeque<Map<String,String>>()
    private val forward=ArrayDeque<Map<String,String>>()
    val canUndo get()=back.isNotEmpty()
    val canRedo get()=forward.isNotEmpty()
    fun clear(){back.clear();forward.clear()}
    fun remember(before:Map<String,String>) {
        if(back.size>=limit)back.removeFirst()
        back.addLast(before)
        forward.clear()
    }
    fun undo(now:Map<String,String>):Map<String,String> {
        if(back.isEmpty())return now
        forward.addLast(now)
        return back.removeLast()
    }
    fun redo(now:Map<String,String>):Map<String,String> {
        if(forward.isEmpty())return now
        back.addLast(now)
        return forward.removeLast()
    }
}

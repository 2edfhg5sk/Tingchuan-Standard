// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.key

/** Descriptors, not alternate controls: the original Aura row owns state and actions. */
internal class SettingFields {
    class Field(val title: String, val content: @Composable (String) -> Unit)
    val entries = linkedMapOf<String, Field>()
    fun field(id: String, title: String, content: @Composable (String) -> Unit) {
        entries[id] = Field(title, content)
    }
}

@Composable
internal fun SettingRows(section: String, build: SettingFields.() -> Unit) {
    val studio = rememberStudio()
    val fields = SettingFields().apply(build).entries
    val area = "fields.$section"
    // One edit handle per parent card. Child controls retain their original
    // order, conditions and user labels. Old per-field off/order keys are inert.
    if(fields.size<6 || studio.editing){
        fields.forEach { (id,field)->key(area,id){field.content(studio.name(area,id,field.title))} }
        return
    }
    val groups=fields.entries.groupBy { (_,field) ->
        val title=field.title
        when {
            listOf("主题","背景","配色","颜色","外观","材质").any(title::contains) -> "主题与颜色"
            listOf("歌词","字幕","字号","字体","逐字","行距").any(title::contains) -> "歌词与文字"
            listOf("动画","动效","视差","旋转","过渡").any(title::contains) -> "动画与交互"
            listOf("音质","下载","缓存","流量","网络").any(title::contains) -> "音质与网络"
            listOf("封面","图片","专辑图").any(title::contains) -> "封面与图片"
            listOf("通知","状态栏","锁屏","灵动岛").any(title::contains) -> "通知与锁屏"
            else -> ""
        }
    }
    val emitted=mutableSetOf<String>()
    fields.forEach { (id, field) ->
        val group=groups.entries.firstOrNull { it.key.isNotEmpty() && it.value.size>=3 && it.value.any { row->row.key==id } }
        if(group==null){
            key(area,id) { field.content(studio.name(area,id,field.title)) }
        } else if(emitted.add(group.key)) key(area,group.key) {
            var expanded by remember { mutableStateOf(false) }
            Preference(group.key,if(expanded)"收起" else group.value.take(2).joinToString(" · "){ it.value.title }+" 等 "+group.value.size+" 项"){expanded=!expanded}
            if(expanded) group.value.forEach { (childId,child) ->
                key(childId){child.content(studio.name(area,childId,child.title))}
            }
        }
    }
}

internal fun LayoutStudio.visibleGroupIndex(area: String, keys: List<String>, original: Int): Int? {
    val id = keys.getOrNull(original) ?: return null
    return ordered(area,keys).filter { editing || !hidden(area, it) }.indexOf(id).takeIf { it >= 0 }
}

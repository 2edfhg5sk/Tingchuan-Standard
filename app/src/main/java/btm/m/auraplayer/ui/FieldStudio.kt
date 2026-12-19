// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import androidx.compose.runtime.Composable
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
    fields.forEach { (id, field) ->
        key(area,id) { field.content(studio.name(area,id,field.title)) }
    }
}

internal fun LayoutStudio.visibleGroupIndex(area: String, keys: List<String>, original: Int): Int? {
    val id = keys.getOrNull(original) ?: return null
    return ordered(area,keys).filter { editing || !hidden(area, it) }.indexOf(id).takeIf { it >= 0 }
}

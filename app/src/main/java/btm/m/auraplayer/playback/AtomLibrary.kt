// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

internal fun <T> atomPage(items:List<T>, page:Int, size:Int):List<T> {
    if (page < 0 || size <= 0) return emptyList()
    val first = page.toLong()*size
    if (first >= items.size) return emptyList()
    return items.subList(first.toInt(), minOf(first + size, items.size.toLong()).toInt())
}

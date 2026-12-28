package btm.m.auraplayer.ui

import btm.m.auraplayer.data.Song

internal fun playlistPlayingRow(tracks: List<Song>, key: String, columns: Int, leadingItems: Int): Int? {
    val index = tracks.indexOfFirst { it.key == key }
    return if (index < 0) null else leadingItems + index / columns.coerceAtLeast(1)
}

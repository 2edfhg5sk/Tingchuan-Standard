package btm.m.auraplayer.download

import btm.m.auraplayer.data.Song

internal fun downloadResults(all: List<Song>, query: String, byTitle: Boolean): List<Song> {
    val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    val hits = if (terms.isEmpty()) all else all.filter { song ->
        terms.all { term ->
            song.title.contains(term, true) || song.artist.contains(term, true) ||
                song.album.contains(term, true) || song.albumArtist.contains(term, true) ||
                song.fileName.contains(term, true)
        }
    }
    if (!byTitle) return hits
    val collator = java.text.Collator.getInstance(java.util.Locale.CHINA)
    return hits.sortedWith { a, b -> collator.compare(a.title, b.title) }
}

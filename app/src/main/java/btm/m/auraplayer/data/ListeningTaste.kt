// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import btm.m.auraplayer.AuraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/** Ephemeral local profile. Build once per log revision, score only new recommendation batches. */
internal class ListeningTaste(records: List<ListeningProfileRecord>, now: Long, favorites: List<Song> = emptyList(),
                              marks: Map<String, Int> = emptyMap()) {
    private val saved = hashSetOf<String>()
    private val artists = hashMapOf<String, Double>()
    private val albums = hashMapOf<String, Double>()
    private val recent = hashSetOf<String>()
    private val tracks = hashMapOf<String, Double>()
    private val days = hashMapOf<String, MutableSet<Long>>()
    private val partial = hashMapOf<String, Int>()
    private val separator = Regex("""\s*(?:[、,，;；/&×]|\bfeat\.?\s+)\s*""", RegexOption.IGNORE_CASE)
    private fun norm(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).trim().lowercase()
    private fun credits(name: String) = name.split(separator).map(::norm).filterNot { it in unknown }.distinct().take(6)
    private fun key(artist: String, title: String) = "$artist\u0000${norm(title)}"

    init {
        // A saved recording is one positive signal even when mirrored in several libraries.
        // Do not turn it into a simulated listen: recency, skips and day counts stay independent.
        for (song in favorites.recommended(marks)) {
            val artist = norm(song.artist)
            if (artist in unknown || song.title.isBlank() || !saved.add(HomeSingles.recording(song))) continue
            for (credit in (credits(artist) + artist).distinct()) {
                artists[credit] = (artists[credit] ?: 0.0) + if (credit == artist) .95 else .5
            }
            if (song.album.isNotBlank()) {
                val album = key(artist, song.album)
                albums[album] = (albums[album] ?: 0.0) + .5
            }
        }
        val dailyWeight = hashMapOf<Pair<String,Long>,Double>()
        val exclusions = marks.containsValue(-1)
        for (r in records.takeLast(4000).asReversed()) {
            val age = (now - r.timestampMs) / 86400000.0
            if (age !in 0.0..120.0 || r.playedSec < 5) continue
            if (exclusions && marks.voteFor(r.toSong()) < 0) continue
            val artist = norm(r.artist)
            if (artist in unknown) continue
            val fraction = (r.playedSec.toDouble() / (if (r.durationSec <= 0) 210 else r.durationSec.coerceAtLeast(30))).coerceAtMost(1.0)
            val weight = (0.65 * fraction + 0.35 * r.playedSec.coerceAtMost(150) / 150.0) / (1.0 + age / 14.0)
            val song = key(artist, r.title)
            // A brief preview never trains artist or album affinity. Repeated short plays
            // are weak negative evidence for this recording only, not the entire artist.
            if (fraction < .3 && r.playedSec < 45) {
                if (age < 14) partial[song] = (partial[song] ?: 0) + 1
                continue
            }
            val bucket = song to (r.timestampMs / 86400000L)
            val used = dailyWeight[bucket] ?: 0.0
            val interest = (weight * if (fraction >= .9) 1.4 else 1.0).coerceAtMost(2.2 - used)
            if (interest <= 0.0) continue
            dailyWeight[bucket] = used + interest
            tracks[song] = (tracks[song] ?: 0.0) + interest
            for (credit in (credits(artist) + artist).distinct()) {
                val value = if (credit == artist) interest else interest * .55
                artists[credit] = (artists[credit] ?: 0.0) + value
                if (fraction >= .55) days.getOrPut(credit) { hashSetOf() }.add(r.timestampMs / 86400000L)
            }
            if (r.album.isNotBlank()) {
                val album = key(artist, r.album)
                albums[album] = (albums[album] ?: 0.0) + interest
            }
            if (age < 1) recent.add(key(artist, r.title))
        }
    }

    private data class Pick(val song: Song, val artist: String, val score: Double, val explore: Boolean)

    fun rank(input: List<Song>): List<Song> {
        if ((artists.isEmpty() && partial.isEmpty()) || input.size < 2) return input
        // Bound displacement and CPU even for large libraries. Preserve provider order on ties.
        val result = ArrayList<Song>(input.size)
        var last = ""
        val rotation = ArrayDeque<String>()
        val served = hashMapOf<String,Int>()
        for (window in input.chunked(50)) {
            val choices = window.mapIndexed { index, song ->
                val artist = norm(song.artist)
                val credits = credits(artist)
                val guest = credits.maxOfOrNull { artists[it] ?: 0.0 } ?: 0.0
                val affinity = sqrt(maxOf(artists[artist] ?: 0.0, guest * .6)).coerceAtMost(3.0)
                val familiarity = (days[artist]?.size ?: 0).coerceAtMost(6)
                val id = key(artist, song.title)
                val replay = sqrt(tracks[id] ?: 0.0).coerceAtMost(2.0)
                val shortPenalty = if (replay < 1) ((partial[id] ?: 0) - 1).coerceIn(0, 3) * 9 else 0
                val album = sqrt(albums[key(artist, song.album)] ?: 0.0).coerceAtMost(2.0)
                val repeat = id in recent
                val favorite = saved.isNotEmpty() && HomeSingles.recording(song) in saved
                val score = (if (favorite) 4.0 else 0.0) + affinity * 8 + album * 3 + familiarity + replay * 3 - index * .65 - shortPenalty
                Pick(song, artist, score - (if (repeat) 44 else 0), affinity == 0.0 && !repeat && shortPenalty == 0)
            }.sortedByDescending { it.score }.toMutableList()
            while (choices.isNotEmpty()) {
                val explore = result.size % 5 == 4
                val fresh = choices.filter { it.artist !in rotation && it.artist !in unknown }
                val next = (if (explore) fresh.firstOrNull { it.explore } else null)
                    ?: fresh.maxByOrNull { it.score - 2.0 * (served[it.artist] ?: 0) }
                    ?: choices.firstOrNull { it.artist != last || last.isBlank() } ?: choices.first()
                if (next.artist !in unknown) {
                    rotation.addLast(next.artist)
                    if (rotation.size>2) rotation.removeFirst()
                    served[next.artist]=(served[next.artist]?:0)+1
                }
                result.add(next.song)
                last = next.artist
                choices.remove(next)
            }
        }
        return result
    }
    companion object { private val unknown = setOf("", "未知歌手", "未知艺术家", "unknown", "unknown artist", "<unknown>") }
}

/** Run before publishing a batch, never in the click handler or on playback ticks. */
internal object HomeSingles {
    fun ordered(candidates: List<Song>, taste: ListeningTaste?, limit: Int = 25): List<Song> {
        val unique = candidates.distinctBy { it.key }
        return (taste?.rank(unique) ?: unique).take(limit)
    }

    // Keep version words such as Live, 混音 and 翻唱. Ignore typography and credit order.
    private val credits = Regex("""\s*(?:[、,，;；/&×]|\bfeat\.?\s+)\s*""", RegexOption.IGNORE_CASE)
    private val spacing = Regex("""[\s\p{Z}()（）\[\]【】「」“”]+""")
    private fun canonical(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
        .lowercase().replace(spacing, "")
    internal fun recording(song: Song): String {
        val name = canonical(song.title)
        val artist = song.artist.split(credits).map(::canonical).filter { it.isNotBlank() }.sorted().joinToString("|")
        return if (name.isBlank() || artist.isBlank()) song.key else "$name\u0000$artist"
    }

    fun available(pools: List<List<Song>>, excluded: List<Song>): List<List<Song>> {
        val ids = excluded.mapTo(hashSetOf()) { it.key }
        val recordings = excluded.mapTo(hashSetOf(), ::recording)
        return pools.map { pool -> pool.filter { ids.add(it.key) && recordings.add(recording(it)) } }
    }

    /** Score a detached copy. Rotating this edition must never shuffle the provider's rows. */
    fun localEdition(pools: List<List<Song>>, taste: ListeningTaste, round: Int,
                     recent: List<Song> = emptyList(), saved: List<Song> = emptyList(),
                     excluded: List<Song> = emptyList(), previous: List<Song> = emptyList()): List<Song> {
        val eligible = available(pools, excluded)
        val fresh = if (previous.isEmpty()) eligible else available(eligible, previous)
        val rotated = (if (fresh.any { it.isNotEmpty() }) fresh else eligible).map { input ->
            val rows = input.take(150).distinctBy { it.key }
            val start = if (rows.isEmpty()) 0 else ((round.toLong() * 17) % rows.size).toInt()
            rows.drop(start) + rows.take(start)
        }
        if (rotated.size != 1) return mixed(rotated, taste, recent, saved)
        val ranked = taste.rank(rotated.single())
        val byArtist = hashMapOf<String, Int>()
        return ranked.filter { song ->
            val artist = canonical(song.artist).ifBlank { song.key }
            val count = byArtist.getOrDefault(artist, 0)
            byArtist[artist] = count + 1
            count < 3
        }.take(25)
    }

    fun mixed(pools: List<List<Song>>, taste: ListeningTaste?, recent: List<Song>, saved: List<Song>): List<Song> {
        // Keep source quotas and recording de-duplication. Local history must not leak into the off path.
        if (taste == null) return MixRank.songs(pools, emptyList(), emptyList())
        val balanced = MixRank.songs(pools.map { ordered(it.take(100), taste, 60) }, recent, saved)
        return ordered(balanced, taste)
    }
}

internal class TasteCache {
    private var snapshot: ListeningTaste? = null
    private var revision = -1
    private var hour = -1L
    private var favorites = emptyList<Song>()
    private var votes = emptyMap<String, Int>()
    @Synchronized fun get(store: ListeningProfileStore, likes: List<Song> = emptyList(), marks: Map<String, Int> = emptyMap()): ListeningTaste {
        val now = System.currentTimeMillis()
        val current = store.revision
        if (revision != current || hour != now / 3600000 || snapshot == null || favorites != likes || votes != marks) {
            snapshot = ListeningTaste(store.allRecords(), now, likes, marks)
            votes = marks
            favorites = likes
            revision = current
            hour = now / 3600000
        }
        return checkNotNull(snapshot)
    }
}

internal suspend fun AuraViewModel.tasteForBatch(enabled: Boolean): ListeningTaste? {
    if (!enabled || !settings.value.localTaste) return null
    val input = withContext(Dispatchers.Main.immediate) { favoriteTasteInput() }
    val marks = interests.marks
    val result = withContext(Dispatchers.IO) {
        val local = input.library.filter { it.key in input.savedKeys }
        val restored = savedWorkshopSongs(input.savedKeys.filterNot { it.startsWith("local:") })
            .filter { !it.cloud || it.provider.ifBlank { "netease" } in input.enabled }
        tasteCache.get(app.listeningProfileStore, local + restored + input.cloud, marks)
    }
    return result.takeIf { settings.value.localTaste && input.owners == tasteOwners() && marks == interests.marks }
}

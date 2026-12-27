// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import btm.m.auraplayer.AuraViewModel
import btm.m.auraplayer.data.*
import kotlinx.coroutines.*

private fun AuraViewModel.owners(ids: List<String>): List<Any?> = ids.map { id ->
    when (id) {
        "local" -> id
        "netease" -> id to account?.userId
        "qq" -> Triple(id, qqAccount?.userId, app.qqEndpoint)
        else -> catalogAccount(id).let { Triple(id, it.profile?.id, it.loginEpoch) }
    }
}

/** Only the view model and data snapshots are retained when the user leaves the home screen. */
internal fun AuraViewModel.singlesSource(ids: List<String>, round: Int, mixed: Boolean = false,
    localEdition: Boolean = false, seeds: List<Song> = emptyList(), reserve: List<Song> = emptyList(),
): RecommendationSource {
    val lane = (if (mixed) "all" else "platform") + (if (localEdition) ".taste" else ".singles")
    val accountScope = owners(ids)
    val limit = if (mixed || localEdition || ids.firstOrNull() in listOf("qq", "netease")) 25 else 72
    return RecommendationSource(lane, accountScope, round, limit, valid = {
        val current = settings.value
        val enabled = if (mixed) ids.toSet() == current.activeMixSources else ids.all {
            it == "local" || (cloudEnabled && it in nativeSources && it !in current.disabledPlatforms)
        }
        ids.isNotEmpty() && enabled && (!localEdition || (current.localTaste && !current.localReorder)) &&
            accountScope == owners(ids)
    }) { next, skip ->
        val pools = coroutineScope {
            val kg = if (localEdition || ids.none { it == KG || it == KG_APP }) null
                else async { withTimeoutOrNull(15_000L) { loadSection { app.concept.newSongs(next) } }.orEmpty() }
            ids.map { id -> async {
                val spare = reserve.filter { MixRank.source(it) == id && it.key !in skip }.recommended(interests.marks)
                val fresh = if (spare.size >= limit && !mixed) emptyList() else withTimeoutOrNull(15_000L) { loadSection {
                    when {
                        localEdition -> candidatesFor(id, seeds.filter { MixRank.source(it) == id }.recommended(interests.marks), next)
                        id == "local" -> songs
                        id == "netease" -> loadCloudRecommendedSingles(true, skip)
                        id == "qq" -> loadQqRecommendedSingles(next, skip) + qqDailySongs + qqNewSongs
                        id == KG || id == KG_APP -> kg?.await().orEmpty().map { it.forKugou(id) }
                        id == BD || id == KW -> extraDiscovery(this@singlesSource, id, next)
                        id == QS -> withContext(Dispatchers.IO) { CatalogClient.sodaDirectory("") }
                        else -> emptyList()
                    }
                } }.orEmpty()
                (spare + fresh).asSequence().filter { it.key !in skip && MixRank.source(it) == id }
                    .distinctBy(Song::key).take(160).toList()
            } }.awaitAll()
        }
        val taste = tasteForBatch(localEdition || settings.value.localReorder)
        val marks = interests.marks
        withContext(Dispatchers.Default) {
            val allowed = pools.map { it.recommended(marks) }
            when {
                localEdition && taste != null -> orderEdition(HomeSingles.localEdition(allowed, taste, next, excluded = seeds), marks, seeds.recommended(marks))
                localEdition -> emptyList()
                else -> {
                    val rows = if (mixed) HomeSingles.mixed(allowed, taste, emptyList(), emptyList()) else allowed.flatten().distinctBy(HomeSingles::recording)
                    when {
                        taste == null -> rows
                        mixed -> orderEdition(rows, marks)
                        else -> orderEdition(taste.rank(rows), marks)
                    }
                }
            }
        }
    }
}

internal fun AuraViewModel.poolSource(pool: List<Song>, count: Int, round: Int,
    plugin: String? = null, revision: Long = 0L): RecommendationSource =
    RecommendationSource(if (plugin == null) "rediscover" else "workshop", listOf(plugin, revision), round, count, valid = {
        plugin == null || app.workshop.state.value.let { state ->
            (state.sourceConfigRevisions[plugin] ?: 0L) == revision && state.installed.any { it.enabled && it.manifest.id == plugin }
        }
    }) { next, skip ->
        val library = if (plugin == null) songs else null
        val extra = if (plugin != null && pool.none { it.key !in skip }) loadSection {
            val installed = app.workshop.state.value.installed.firstOrNull { it.enabled && it.manifest.id == plugin }
            val payload = installed?.manifest?.sourcePayload ?: return@loadSection emptyList()
            val credentials = app.workshop.getSourceCredentials(plugin)
            WorkshopClient.fetchSourceHomeContent(payload, credentials).singleTracks.map { it.toSong(plugin) }
        } else emptyList()
        val marks = interests.marks
        withContext(Dispatchers.Default) {
            val localKeys = library?.mapTo(hashSetOf(), Song::key)
            val remaining = (pool + extra).recommended(marks).filter { it.key !in skip && (localKeys == null || it.key in localKeys) }
            if (plugin == null) remaining.take(count) else remaining.shuffled(kotlin.random.Random(next)).take(count)
        }
    }

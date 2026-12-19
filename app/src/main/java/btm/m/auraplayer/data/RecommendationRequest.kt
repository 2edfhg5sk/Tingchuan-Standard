// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.json.JSONObject

/** Read-only recommendation parameters. No listen, skip or preference events are synthesized. */
internal object RecommendationRequest {
    val conceptDay = mapOf("platform" to "android")
    fun conceptRadio(batch: Int): Map<String, String> {
        require(batch > 0)
        return mapOf("action" to if (batch == 1) "login" else "play", "mode" to "normal")
    }

    fun bodianScroll(batch: Int, started: Long): List<Pair<String, String>> {
        require(batch > 0 && started > 0)
        return listOf("fg" to "1", "lock" to "0", "lastColdStartTime" to started.toString(),
            "scrollNum" to batch.toString(), "resourceId" to "0", "recoMode" to "normal",
            "source" to "0", "sourceId" to "0", "totalNum" to "20")
    }

    fun groupDetail(group: BodianGroup): List<Pair<String, String>> = buildList {
        require(group.index >= 0 && group.module in listOf(1, 12))
        require(group.module != 12 || group.recName.isNotBlank())
        add("index" to group.index.toString())
        if (group.recName.isNotBlank()) add("passRecName" to group.recName)
    }

    fun modules(data: JSONObject): List<Int> {
        val list = data.optJSONArray("moduleList") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val row = list.optJSONObject(i) ?: return@mapNotNull null
            when (val id = row.optInt("moduleId", row.optInt("id"))) {
                1, 3, 10, 12 -> id
                else -> null
            }
        }.distinct()
    }
}

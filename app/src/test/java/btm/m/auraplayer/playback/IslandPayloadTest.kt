// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.playback

import btm.m.auraplayer.data.HyperIslandExpandedStyle
import btm.m.auraplayer.data.HyperIslandLyricsConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IslandPayloadTest {
    private val input = HyperIslandLyricsRenderInput(
        summaryText = "风吹过夏夜的星海",
        expandedTitle = "风吹过夏夜的星海",
        expandedContent = "周杰伦 · 晴天",
        shortTrackTitle = "晴天",
        progressPercent = 42,
        accentHex = "#3482FF",
        hasCoverPic = true,
        playPauseLabel = "暂停",
        nextLabel = "下一首",
    )

    @Test
    fun payloadKeepsNotificationFallbackWhenFocusPermissionMissing() {
        val payload = JSONObject(buildHyperIslandLyricsPayload(HyperIslandLyricsConfig(), input))
        val param = payload.getJSONObject("param_v2")
        assertEquals(1, param.getInt("protocol"))
        assertEquals("lyric_display", param.getString("business"))
        assertFalse(param.getBoolean("filterWhenNoPermission"))
        assertTrue(param.getBoolean("isShowNotification"))
        assertTrue(param.getBoolean("updatable"))
        assertFalse(param.getBoolean("enableFloat"))
    }

    @Test
    fun payloadStaysWithinHyperOsLimitForLongLyrics() {
        val long = "这是一首很长的歌词".repeat(80)
        val payload = buildHyperIslandLyricsPayload(
            HyperIslandLyricsConfig(expandedStyle = HyperIslandExpandedStyle.MEDIA_ACTIONS, outerGlow = true),
            input.copy(summaryText = long, expandedTitle = long, expandedContent = long, shortTrackTitle = long),
        )
        assertTrue(payload.toByteArray(Charsets.UTF_8).size <= 3072)
        val param = JSONObject(payload).getJSONObject("param_v2")
        assertTrue(param.has("param_island"))
        assertTrue(param.getBoolean("filterWhenNoPermission") == false)
        val island = param.getJSONObject("param_island")
        assertTrue(island.has("bigIslandArea"))
        assertTrue(island.has("smallIslandArea"))
        assertTrue(param.has("textButton"))
    }
}

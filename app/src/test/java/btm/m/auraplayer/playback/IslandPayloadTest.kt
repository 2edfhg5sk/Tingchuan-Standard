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
    fun firstPostUsesTheCompletePreLyriconNotificationAndKeepsThePicker() {
        val config = HyperIslandLyricsConfig(expandedStyle = HyperIslandExpandedStyle.MEDIA_ACTIONS, firstFloat = true)
        val initial = JSONObject(buildHyperIslandLyricsPayload(config, input)).getJSONObject("param_v2")
        assertTrue(initial.getBoolean("islandFirstFloat"))
        repeat(12) { n ->
            val text = "第" + n + "行"
            val update = JSONObject(buildHyperIslandLyricsPayload(config, input.copy(summaryText=text))).getJSONObject("param_v2")
            assertTrue(update.getBoolean("updatable"))
            assertEquals("reopen", update.getString("reopen"))
            assertEquals(text, update.getString("ticker"))
            assertEquals(text, update.getString("aodTitle"))
            assertEquals(HYPER_ISLAND_PIC_SUMMARY, update.getString("tickerPic"))
            assertTrue(update.getBoolean("islandFirstFloat"))
            assertTrue(update.getJSONObject("param_island").toString().contains(text))
            val buttons = update.getJSONArray("textButton")
            assertEquals(HYPER_ISLAND_ACTION_NEXT,buttons.getJSONObject(0).getString("action"))
            assertEquals(HYPER_ISLAND_ACTION_LYRICS,buttons.getJSONObject(1).getString("action"))
            assertEquals("换源",buttons.getJSONObject(1).getString("actionTitle"))
        }
    }

    @Test
    fun externalLyricChangesDoNotInvalidateTheIsland() {
        val config = HyperIslandLyricsConfig(enabled = true)
        val withOutput = config.copy(lyricon = config.lyricon.copy(enabled = true, offsetMs = 500))
        assertEquals(config, withOutput.notificationConfig())
        assertTrue(withOutput.lyricon.enabled)
        for (style in HyperIslandExpandedStyle.entries) {
            val p = JSONObject(buildHyperIslandLyricsPayload(config.copy(expandedStyle = style), input)).getJSONObject("param_v2")
            assertFalse(p.getBoolean("islandFirstFloat"))
            assertEquals(input.summaryText, p.getString("ticker"))
            assertEquals(720, p.getInt("timeout"))
        }
    }

    @Test
    fun updatesNeverRequestRepeatedEntranceAndStillCarryCurrentLyrics() {
        for (style in HyperIslandExpandedStyle.entries) {
            val config = HyperIslandLyricsConfig(expandedStyle = style, firstFloat = true)
            repeat(12) { index ->
                val text = "第"+index+"行"
                val update = JSONObject(buildHyperIslandLyricsPayload(config,
                    input.copy(summaryText = text, progressPercent = index), continuing = true)).getJSONObject("param_v2")
                assertTrue(update.getBoolean("updatable"))
                assertFalse(update.getBoolean("islandFirstFloat"))
                for (key in listOf("reopen", "ticker", "tickerPic")) assertFalse(update.has(key))
                assertEquals(text, update.getString("aodTitle"))
                assertTrue(update.getJSONObject("param_island").toString().contains(text))
            }
        }
    }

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

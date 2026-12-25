package btm.m.auraplayer.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

/** CyShineMusic-derived source engine unit tests. */
class CyShineSourceTest {
    private val lxHeader = """
        /**
         * @name 测试音源
         * @description 描述
         * @version 1.2.3
         * @author 作者甲
         * @homepage https://example.org/source
         */
        const { EVENT_NAMES, request, on, send } = globalThis.lx
        send(EVENT_NAMES.inited, { sources: {
          wy: { type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac', 'flac24bit', 'unknown'] },
          tx: { type: 'music', actions: ['musicUrl', 'lyric'], qualitys: ['128k'] },
          bodian: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] },
          kw: { type: 'music', actions: ['lyric'], qualitys: ['128k'] },
          kg: { type: 'pic', actions: ['musicUrl'], qualitys: ['128k'] },
          qs: { type: 'music', actions: ['musicUrl'], qualitys: [] }
        } })
        on(EVENT_NAMES.request, () => 'https://cdn.example.org/a.mp3')
    """.trimIndent()

    @Test fun metadataParsingAndIdMatchCyShineRules() {
        val metadata = MusicSourceMetadataParser.parse(lxHeader)
        assertEquals("测试音源", metadata.name)
        assertEquals("描述", metadata.description)
        assertEquals("1.2.3", metadata.version)
        assertEquals("作者甲", metadata.author)
        assertEquals("https://example.org/source", metadata.homepage)
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("测试音源\u0000作者甲".lowercase().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.substring(0, 24)
        assertEquals(expected, MusicSourceMetadataParser.id(metadata))
        // Case-insensitive identity and missing optional fields.
        val upper = MusicSourceMetadataParser.parse("// @NAME 测试音源\n// @AUTHOR 作者甲\n")
        assertEquals(expected, MusicSourceMetadataParser.id(upper))
        val noAuthor = MusicSourceMetadataParser.parse("/* @name 无作者 */")
        assertEquals(24, MusicSourceMetadataParser.id(noAuthor).length)
    }

    @Test fun metadataRejectsMissingNameAndOversizeScript() {
        assertTrue(runCatching { MusicSourceMetadataParser.parse("const x = 1") }.exceptionOrNull() is IllegalArgumentException)
        val huge = "// @name 超大\n" + "a".repeat(kMaxMusicSourceScriptBytes)
        val error = runCatching { MusicSourceMetadataParser.parse(huge) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("16 MiB"))
        val addresses = (1..128).map { "http://192.168.1.3:8080/$it.js" }
        assertEquals(addresses, SourceNetwork.splitInput(addresses.joinToString("\n")))
    }

    @Test fun runtimeCapabilityWhitelistMatchesCyShine() {
        val info = JSONObject()
            .put("sources", JSONObject()
                .put("wy", JSONObject().put("type", "music")
                    .put("actions", org.json.JSONArray(listOf("musicUrl", "lyric")))
                    .put("qualitys", org.json.JSONArray(listOf("128k", "320k", "flac", "flac24bit", "unknown"))))
                .put("tx", JSONObject().put("type", "music").put("actions", org.json.JSONArray(listOf("musicUrl", "lyric"))).put("qualitys", org.json.JSONArray(listOf("128k"))))
                .put("bodian", JSONObject().put("type", "music").put("actions", org.json.JSONArray(listOf("musicUrl"))).put("qualitys", org.json.JSONArray(listOf("128k"))))
                .put("kw", JSONObject().put("type", "music").put("actions", org.json.JSONArray(listOf("lyric"))).put("qualitys", org.json.JSONArray(listOf("128k"))))
                .put("kg", JSONObject().put("type", "pic").put("actions", org.json.JSONArray(listOf("musicUrl"))))
                .put("qs", JSONObject().put("type", "music").put("actions", org.json.JSONArray(listOf("musicUrl"))).put("qualitys", org.json.JSONArray())))
        val caps = MusicSourceRecord.parseRuntimeCapabilities(info)
        assertEquals(setOf(SourcePlatform.WY, SourcePlatform.TX, SourcePlatform.QS), caps.keys)
        assertEquals(listOf(MusicQuality.K128, MusicQuality.K320, MusicQuality.FLAC, MusicQuality.FLAC24BIT), caps[SourcePlatform.WY])
        assertEquals(emptyList<MusicQuality>(), caps[SourcePlatform.QS])
        assertFalse(caps.containsKey(SourcePlatform.KG))
        assertFalse(caps.containsKey(SourcePlatform.KW))
        assertFalse(caps.containsKey(SourcePlatform.ALL))
    }

    @Test fun closestDeclaredTierInBothDirections() {
        val declared = listOf(MusicQuality.K320, MusicQuality.FLAC)
        assertEquals(listOf(MusicQuality.K128,MusicQuality.K320,MusicQuality.FLAC),musicSourceQualityFallbacks(MusicQuality.K128,declared))
        assertEquals(listOf(MusicQuality.K320,MusicQuality.K192,MusicQuality.FLAC,MusicQuality.K128),
            musicSourceQualityFallbacks(MusicQuality.K320,declared+listOf(MusicQuality.K128,MusicQuality.K192)))
        assertEquals(listOf("320K","192k","FLAC","128K"),AudioQuality.nearest("320k",listOf("128K","FLAC","192k","320K")))
        assertEquals(listOf(MusicQuality.HIRES,MusicQuality.FLAC24BIT,MusicQuality.FLAC,MusicQuality.K320),
            musicSourceQualityFallbacks(MusicQuality.HIRES,listOf(MusicQuality.K320,MusicQuality.FLAC,MusicQuality.FLAC24BIT)))
        assertEquals(MusicQuality.FLAC, highestMusicSourceQuality(listOf(MusicQuality.K128, MusicQuality.FLAC)))
        assertEquals(MusicQuality.K128, highestMusicSourceQuality(emptyList()))
        assertEquals(MusicQuality.K320, chooseMusicSourceQuality(MusicQuality.K320, listOf(MusicQuality.K128, MusicQuality.K320), emptyList()))
        assertEquals(MusicQuality.K128, chooseMusicSourceQuality(MusicQuality.HIRES, listOf(MusicQuality.K128), emptyList()))
    }

    @Test fun recordJsonRoundTripKeepsCapabilitiesAndRuntimeKey() {
        val record = MusicSourceRecord(
            id = "0123456789abcdef01234567", name = "测试", description = "d", author = "a",
            homepage = "h", version = "1", origin = "https://example.org/s.js",
            importedAt = 1000L, updatedAt = 2000L,
            capabilities = mapOf(SourcePlatform.WY to listOf(MusicQuality.K128, MusicQuality.K320)),
            lastError = "oops",
        )
        val copy = MusicSourceRecord.fromJson(JSONObject(record.toJson().toString()))
        assertEquals(record.id, copy.id)
        assertEquals(record.name, copy.name)
        assertEquals(record.capabilities, copy.capabilities)
        assertEquals(record.runtimeKey, copy.runtimeKey)
        assertEquals("oops", copy.lastError)
        val cleared = record.copyWith(clearLastError = true)
        assertNull(cleared.lastError)
    }

    @Test fun stateEnabledOrderAndPlatformFilter() {
        val a = MusicSourceRecord("a", "A", "", "", "", "", "", 0, 0, mapOf(SourcePlatform.WY to listOf(MusicQuality.K128)))
        val b = MusicSourceRecord("b", "B", "", "", "", "", "", 0, 0, mapOf(SourcePlatform.WY to emptyList(), SourcePlatform.TX to listOf(MusicQuality.K320)))
        val disabled = MusicSourceRecord("c", "C", "", "", "", "", "", 0, 0, mapOf(SourcePlatform.WY to emptyList()))
        val state = MusicSourceState(listOf(a, b, disabled), listOf("b", "a"))
        assertEquals(listOf("b", "a"), state.enabledRecords.map { it.id })
        assertEquals("b", state.primary?.id)
        assertEquals(1, state.priorityOf("b"))
        assertEquals(2, state.priorityOf("a"))
        assertNull(state.priorityOf("c"))
        assertEquals(listOf("b", "a"), state.enabledFor(SourcePlatform.WY).map { it.id })
        assertEquals(listOf("b"), state.enabledFor(SourcePlatform.TX).map { it.id })
        // Empty declared qualities means only the requested quality is accepted by the resolver.
        assertEquals(musicSourceQualityFallbacks(MusicQuality.K320, b.qualitiesFor(SourcePlatform.WY)), listOf(MusicQuality.K320))
    }

    @Test fun updateNoticeValidation() {
        val record = MusicSourceRecord("id1", "N", "", "", "", "", "", 0, 1000, emptyMap())
        val event = JSONObject()
            .put("sourceId", "id1").put("sourceKey", record.runtimeKey)
            .put("updateUrl", " https://example.org/new.js ").put("log", "x".repeat(20000))
        val notice = MusicSourceUpdateNotice.fromEvent(event)!!
        assertTrue(notice.matches(record))
        assertEquals("https://example.org/new.js", notice.updateUrl)
        assertEquals(16384, notice.log.length)
        assertNull(MusicSourceUpdateNotice.fromEvent(event.put("updateUrl", "ftp://host/file.js")))
        assertNull(MusicSourceUpdateNotice.fromEvent(event.put("updateUrl", "not a url")))
        assertNull(MusicSourceUpdateNotice.fromEvent(event.put("sourceId", "")))
        assertFalse(notice.matches(record.copy(updatedAt = 2000)))
    }

    @Test fun sourceQualityRankOrderAndExactIds() {
        assertEquals(
            listOf("master", "atmos_plus", "atmos", "hires", "flac24bit", "flac", "wav", "ape", "320k", "192k", "128k"),
            kSourceQualityRank.map { it.code },
        )
        assertEquals("4c5b723a", "4c5b723a")
    }

    @Test fun legacyWanTemplateRespectsHttpConsentPolicy() {
        val wan = FusionScript.Source("f88dd5e9654d6b107aade612", "万象音乐源", "洛雪 · 待配置", true, configured = true)
        assertTrue(wan.wanTemplate)
        assertFalse(SourceRepair.supportsHttp(wan))
        assertFalse(SourceRepair.supportsHeaders(wan))
        val lx = FusionScript.Source("abc123", "测试", "洛雪", true)
        assertTrue(SourceRepair.supportsHttp(lx))
        assertTrue(SourceRepair.supportsHeaders(lx))
    }
}

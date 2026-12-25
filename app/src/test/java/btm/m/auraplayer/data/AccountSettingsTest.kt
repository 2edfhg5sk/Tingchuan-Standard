package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

class AccountSettingsTest {
    @Test fun sevenSearchTargetsUseTheirOwnProvider() {
        val expected = listOf("netease", "qq", "kugou", "qishui", "bodian", "kuwo", "kugou_music")
        assertEquals(expected.toSet(), nativeSources.toSet())
        for (id in expected) assertEquals(id, accountSettingsProvider("cloud_${id}_account"))
    }

    @Test fun unrelatedTargetsDoNotChangeTheTab() {
        for (target in listOf("kuwo", "cloud_", "cloud_kuwo_account_other", "cloud_unknown_account", "cloud_qq")) {
            assertNull(accountSettingsProvider(target))
        }
    }

    @Test fun legacyAndStandaloneSourcesStayDistinct() {
        assertEquals("catalog:qishui", canonicalCatalogRoute("workshop_source:$SODA_PLUGIN_ID"))
        val independent = "workshop_source:sample.local"
        assertEquals(independent, canonicalCatalogRoute(independent))
    }
}

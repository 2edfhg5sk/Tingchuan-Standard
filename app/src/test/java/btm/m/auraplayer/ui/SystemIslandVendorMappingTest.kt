// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 每个识别到的手机品牌都必须映射到唯一的系统灵动岛厂商分类，OriginOS 归入 vivo 分类。 */
class SystemIslandVendorMappingTest {
    @Test
    fun everyBrandMapsToItsVendorIsland() {
        assertEquals(SystemIslandVendor.XIAOMI, systemIslandVendorFor(FloatingLyricsBrand.XIAOMI))
        assertEquals(SystemIslandVendor.VIVO, systemIslandVendorFor(FloatingLyricsBrand.VIVO))
        assertEquals(SystemIslandVendor.OPPO_GROUP, systemIslandVendorFor(FloatingLyricsBrand.OPPO_GROUP))
        assertEquals(SystemIslandVendor.HONOR, systemIslandVendorFor(FloatingLyricsBrand.HONOR))
        assertEquals(SystemIslandVendor.SAMSUNG, systemIslandVendorFor(FloatingLyricsBrand.SAMSUNG))
        assertEquals(SystemIslandVendor.MEIZU, systemIslandVendorFor(FloatingLyricsBrand.MEIZU))
        assertEquals(SystemIslandVendor.ANDROID, systemIslandVendorFor(FloatingLyricsBrand.GENERIC_ANDROID))
        assertEquals(SystemIslandVendor.HUAWEI, systemIslandVendorFor(FloatingLyricsBrand.HUAWEI))
    }

    @Test
    fun brandMappingIsTotalAndDeterministic() {
        val mapped = FloatingLyricsBrand.entries.map(::systemIslandVendorFor)
        assertEquals(FloatingLyricsBrand.entries.size, mapped.size)
        assertEquals(mapped.toSet().size, mapped.size)
        assertEquals(mapped, FloatingLyricsBrand.entries.map(::systemIslandVendorFor))
    }
}

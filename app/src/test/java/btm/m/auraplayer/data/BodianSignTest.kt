// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.data

import org.junit.Assert.*
import org.junit.Test

/** 波点签名与编码：向量由 MIT 参考实现 PyBodian 的 `_query_sign` / `urllib.parse.urlencode` 计算。 */
class BodianSignTest {
    @Test fun moduleRequestMatchesReferenceVector() {
        val args = listOf("moduleId" to "1", "uid" to "1001", "token" to "abc123", "timestamp" to "1797378570000")
        assertEquals("36e34aa3d6c65de3d01fa2a6709a066d", bodianSign("/api/service/home/module", args))
    }

    @Test fun homeIndexMatchesReferenceVector() {
        val args = listOf("uid" to "1001", "token" to "abc123", "timestamp" to "1797378570000")
        assertEquals("e104869720781ccb7efbb75f62c70316", bodianSign("/api/service/home/index", args))
    }

    @Test fun signedQueryAppendsCredentialsTimestampAndSign() {
        val out = bodianSigned("/api/service/home/module", listOf("moduleId" to "1"), "1001:abc123", 1797378570000L)
        assertEquals(listOf("moduleId", "uid", "token", "timestamp", "sign"), out.map { it.first })
        assertEquals("36e34aa3d6c65de3d01fa2a6709a066d", out.last().second)
    }

    @Test fun encoderFollowsPythonUrlencode() {
        assertEquals("a+b%2Fc~%2A", bodianEncode("a b/c~*"))
        assertEquals("%E5%BC%B1%E6%B0%B4", bodianEncode("弱水"))
        assertEquals("A1_.-~", bodianEncode("A1_.-~"))
    }

    @Test fun bodyParticipatesOnlyWhenPresent() {
        val get = bodianSign("p", listOf("a" to "1"))
        val withBody = bodianSign("p", listOf("a" to "1"), "{}")
        assertNotEquals(get, withBody)
        assertEquals(bodianSign("p", listOf("a" to "1"), ""), get)
    }
}

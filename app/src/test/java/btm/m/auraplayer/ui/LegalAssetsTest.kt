// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LegalAssetsTest {
    @Test fun allLocalesHaveReadableDocumentsAndReportingChannels() {
        val issues = "https://github.com/2edfhg5sk/Tingchuan-Standard/issues"
        for (lang in listOf("zh", "en", "ja")) {
            val folder = File("src/main/assets/legal/$lang")
            for (name in listOf("user_agreement", "privacy", "disclaimer", "copyright")) {
                val file = File(folder, "$name.txt")
                val lines = file.readLines()
                assertTrue(file.path, lines.first().isNotBlank())
                assertTrue(file.path, lines.count { it.startsWith("## ") } >= 2)
                if (name == "copyright") assertTrue(file.path, "$issues/new" in lines)
                if (name == "privacy") assertTrue(file.path, issues in lines)
            }
        }
    }
}

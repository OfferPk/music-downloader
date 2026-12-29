package com.offerpk.musicdownloader

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v4.35 integrator guard: Urdu batch D. */
class AsalGapsV435Test {

    @Test
    fun batchDStringsUrduScript() {
        val candidates = listOf(
            File("src/main/res/values-ur/strings.xml"),
            File("app/src/main/res/values-ur/strings.xml"),
            File("../app/src/main/res/values-ur/strings.xml"),
        )
        val ur = candidates.first { it.exists() }.readText()
        val entries = Regex(
            "<string name=\"([^\"]+)\">(.*?)</string>",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(ur).associate {
            it.groupValues[1] to it.groupValues[2]
        }
        val formatOnly = setOf(
            "metadata_change_line",
            "dl_health_section_score",
            "scheduler_time_value",
            "scheduler_minus_15",
            "scheduler_plus_15",
            "scheduler_minus_60",
            "scheduler_plus_60",
        )
        val prefixes = listOf(
            "metadata_", "dl_", "scheduler_", "repair_",
        )
        val romanOnly = entries.filter { (key, value) ->
            prefixes.any { key.startsWith(it) } &&
                key !in formatOnly &&
                value.any { it in 'A'..'Z' || it in 'a'..'z' } &&
                value.none { it.code in 0x0600..0x06FF }
        }
        assertTrue(
            "roman-only left: ${romanOnly.keys}",
            romanOnly.isEmpty(),
        )
    }
}

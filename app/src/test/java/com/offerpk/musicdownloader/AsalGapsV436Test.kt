package com.offerpk.musicdownloader

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v4.36 integrator guard: Urdu batch E. */
class AsalGapsV436Test {

    @Test
    fun batchEStringsUrduScript() {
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
        // Format-only value (a signed dB number), no words.
        val formatOnly = setOf("v359_boost_value")
        val prefixes = listOf(
            "v359_", "trash_", "theme_", "goal_", "remix_",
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

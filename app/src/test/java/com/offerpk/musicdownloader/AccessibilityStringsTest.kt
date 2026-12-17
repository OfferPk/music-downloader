package com.offerpk.musicdownloader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the English / Urdu (Roman Urdu) string tables: every key must
 * exist in both, be non-empty, and carry the same format arguments, so
 * a missing translation can never silently fall back or crash a
 * formatted string at runtime.
 */
class AccessibilityStringsTest {

    private fun stringsFile(relative: String): File {
        // Gradle unit tests run from the module dir, but stay robust if
        // the working directory is the repo root instead.
        val candidates = listOf(
            File(relative),
            File("app/$relative"),
            File("../$relative"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("strings file not found: $relative (cwd=${File(".").absolutePath})")
    }

    private fun parse(file: File): Map<String, String> {
        val regex = Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        return regex.findAll(file.readText()).associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun formatArgs(value: String): List<String> =
        Regex("""%\d+\$[a-zA-Z]""").findAll(value).map { it.value }.sorted().toList()

    @Test
    fun englishAndUrduKeysMatch() {
        val en = parse(stringsFile("src/main/res/values/strings.xml"))
        val ur = parse(stringsFile("src/main/res/values-ur/strings.xml"))
        assertTrue("english strings parsed", en.isNotEmpty())
        assertEquals("missing in values-ur", emptySet<String>(), en.keys - ur.keys)
        assertEquals("extra in values-ur", emptySet<String>(), ur.keys - en.keys)
    }

    @Test
    fun noEmptyStringsAndFormatArgsMatch() {
        val en = parse(stringsFile("src/main/res/values/strings.xml"))
        val ur = parse(stringsFile("src/main/res/values-ur/strings.xml"))
        for ((key, value) in en) {
            assertTrue("empty english string: $key", value.isNotBlank())
            val translated = ur[key] ?: continue
            assertTrue("empty urdu string: $key", translated.isNotBlank())
            assertEquals(
                "format args differ for $key",
                formatArgs(value),
                formatArgs(translated),
            )
        }
    }
}

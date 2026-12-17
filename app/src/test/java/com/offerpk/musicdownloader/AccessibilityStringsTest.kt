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
        // The unit-test working directory varies (module dir, repo
        // root, or a build subdir), so walk up from it looking for
        // the resource file in either layout.
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(File(base, relative), File(base, "app/$relative"))) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("strings file not found: $relative (cwd=${File(".").absolutePath})")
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

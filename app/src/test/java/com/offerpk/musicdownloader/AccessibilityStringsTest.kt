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
    fun noDuplicateKeysAndArgsArePositional() {
        for (relative in listOf(
            "src/main/res/values/strings.xml",
            "src/main/res/values-ur/strings.xml",
        )) {
            val text = stringsFile(relative).readText()
            val names = Regex("<string name=\"([^\"]+)\"")
                .findAll(text).map { it.groupValues[1] }.toList()
            assertEquals(
                "duplicate keys in $relative",
                names.size,
                names.toSet().size,
            )
            for ((key, value) in parse(stringsFile(relative))) {
                // Every format specifier must be positional (%1$s),
                // never bare (%s), and indices must run 1..n with no
                // gaps, so EN/UR word order can differ safely.
                val bare = Regex("%(?![0-9]+\\$|%)[a-zA-Z]")
                assertTrue(
                    "bare format arg in $relative:$key",
                    !bare.containsMatchIn(value),
                )
                val indices = Regex("%([0-9]+)\\$[a-zA-Z]")
                    .findAll(value)
                    .map { it.groupValues[1].toInt() }
                    .toSet()
                if (indices.isNotEmpty()) {
                    assertEquals(
                        "format indices have a gap in $relative:$key",
                        (1..(indices.maxOrNull() ?: 0)).toSet(),
                        indices,
                    )
                }
            }
        }
    }

    @Test
    fun noHardcodedToastText() {
        // Toasts must come from strings.xml (EN/UR), never a literal:
        // walk up to the module dir, then scan the main sources.
        val strings = stringsFile("src/main/res/values/strings.xml")
        val mainDir = File(
            strings.parentFile.parentFile.parentFile,
            "java",
        )
        assertTrue("main java dir found", mainDir.isDirectory)
        val literalToast = Regex(
            "Toast\\.makeText\\(\\s*[^,]+,\\s*\"",
        )
        val offenders = mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { literalToast.containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        assertEquals(
            "hardcoded Toast text (use R.string)",
            emptyList<String>(),
            offenders,
        )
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

    private fun parsePlurals(
        file: File,
    ): Map<String, Map<String, String>> {
        val block = Regex(
            "<plurals name=\"([^\"]+)\">(.*?)</plurals>",
            RegexOption.DOT_MATCHES_ALL,
        )
        val item = Regex(
            "<item quantity=\"([^\"]+)\">(.*?)</item>",
            RegexOption.DOT_MATCHES_ALL,
        )
        return block.findAll(file.readText()).associate { match ->
            match.groupValues[1] to item
                .findAll(match.groupValues[2])
                .associate {
                    it.groupValues[1] to it.groupValues[2]
                }
        }
    }

    @Test
    fun englishAndUrduPluralsMatch() {
        // Plurals parity (v3.70): same names, same quantities,
        // same format args, non-empty in both languages, so a
        // quantity can never fall back or crash when formatted.
        val en = parsePlurals(
            stringsFile("src/main/res/values/strings.xml"),
        )
        val ur = parsePlurals(
            stringsFile("src/main/res/values-ur/strings.xml"),
        )
        assertTrue("english plurals parsed", en.isNotEmpty())
        assertEquals(
            "plurals missing in values-ur",
            emptySet<String>(), en.keys - ur.keys,
        )
        assertEquals(
            "plurals extra in values-ur",
            emptySet<String>(), ur.keys - en.keys,
        )
        for ((name, quantities) in en) {
            val translated = ur[name] ?: continue
            assertEquals(
                "quantities differ for plurals $name",
                quantities.keys, translated.keys,
            )
            for ((quantity, value) in quantities) {
                assertTrue(
                    "empty english plurals $name/$quantity",
                    value.isNotBlank(),
                )
                val urValue = translated[quantity].orEmpty()
                assertTrue(
                    "empty urdu plurals $name/$quantity",
                    urValue.isNotBlank(),
                )
                assertEquals(
                    "format args differ for plurals " +
                        "$name/$quantity",
                    formatArgs(value),
                    formatArgs(urValue),
                )
            }
        }
    }

    @Test
    fun noHardcodedTextLiterals() {
        // Shown text must come from strings.xml (EN/UR), never
        // a literal in Text(...): scan the main sources for
        // Text("...") / Text(text = "...") carrying real words.
        // Allowed: format labels that read the same in both
        // languages (128k, MP3 320k, 720p, ...), interpolations
        // of already-localised/dynamic values, and pure
        // symbols/emoji with no letters.
        val allowed = setOf(
            "128k", "320k", "M4A", "MP3 128k", "MP3 320k",
            "720p", "480p",
        )
        val strings = stringsFile("src/main/res/values/strings.xml")
        val mainDir = File(
            strings.parentFile.parentFile.parentFile,
            "java",
        )
        assertTrue("main java dir found", mainDir.isDirectory)
        val literalText = Regex(
            "Text\\(\\s*(?:text\\s*=\\s*)?\"([^\"]*)\"",
        )
        val word = Regex("[A-Za-z]{2,}")
        val offenders = mutableListOf<String>()
        mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                literalText.findAll(file.readText())
                    .forEach { match ->
                        val literal = match.groupValues[1]
                        if (literal in allowed) return@forEach
                        if ("$" in literal) return@forEach
                        if (!word.containsMatchIn(literal)) {
                            return@forEach
                        }
                        offenders += "${file.name}: \"$literal\""
                    }
            }
        assertEquals(
            "hardcoded Text literal (use R.string EN/UR)",
            emptyList<String>(),
            offenders,
        )
    }
}

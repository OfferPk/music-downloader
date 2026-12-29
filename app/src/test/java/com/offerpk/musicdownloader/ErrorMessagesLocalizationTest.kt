package com.offerpk.musicdownloader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards v2.41: every engine/ViewModel error message lives in
 * strings.xml in both English and Urdu (Roman Urdu), is actually
 * referenced from code, and the old hardcoded wording cannot creep
 * back into the engines/ViewModels. Key/format parity itself is
 * covered by AccessibilityStringsTest; this test ties the err_*
 * keys to the code that must use them.
 */
class ErrorMessagesLocalizationTest {

    private fun resFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(File(base, relative), File(base, "app/$relative"))) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("file not found: $relative (cwd=${File(".").absolutePath})")
    }

    private fun parse(file: File): Map<String, String> {
        val regex = Regex(
            """<string name="([^"]+)">(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        return regex.findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun mainSources(): List<File> {
        val strings = resFile("src/main/res/values/strings.xml")
        val mainDir = File(strings.parentFile.parentFile.parentFile, "java")
        assertTrue("main java dir found", mainDir.isDirectory)
        return mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
    }

    @Test
    fun everyErrorKeyExistsInEnglishAndUrduAndIsUsed() {
        val en = parse(resFile("src/main/res/values/strings.xml"))
        val ur = parse(resFile("src/main/res/values-ur/strings.xml"))
        val errorKeys = en.keys.filter { it.startsWith("err_") }.toSet()
        assertTrue(
            "error string table present (${errorKeys.size} keys)",
            errorKeys.size >= 60,
        )
        assertEquals(
            "err_ keys missing in values-ur",
            emptySet<String>(),
            errorKeys - ur.keys,
        )
        val code = mainSources().joinToString("\n") { it.readText() }
        val compact = code.replace(Regex("\\s+"), "")
        val unused = errorKeys.filter { "R.string.$it" !in compact }
        assertEquals("err_ keys never referenced from code", emptyList<String>(), unused)
        // Urdu wording must be a real translation, not the English
        // copied over (brand names alone may match, sentences may not).
        val untranslated = errorKeys.filter { en[it] == ur[it] }
        assertEquals("err_ keys identical in EN and UR", emptyList<String>(), untranslated)
    }

    @Test
    fun noHardcodedErrorWordingInEnginesOrViewModels() {
        // The pre-v2.41 literals. If one returns, that failure is
        // English-only (or Urdu-only) again.
        val banned = listOf(
            "Downloader is still starting",
            "Download failed. Check your connection",
            "Download nahi ho saka — dobara",
            "Play nahi ho saka — dobara",
            "rate-limiting downloads",
            "rate-limiting searches",
            "No internet connection. Check",
            "The connection timed out.",
            "Video unavailable — check the link",
            "This video is private.\"",
            "No audio stream found for this",
            "Search failed. Check your connection",
            "That does not look like a",
            "file was not found. Tap",
            "The update download failed",
            "Paused — waiting for",
            "stream link expired and could not be",
        )
        val offenders = mutableListOf<String>()
        for (file in mainSources()) {
            val text = file.readText()
            for (phrase in banned) {
                if (phrase in text) offenders += "${file.name}: $phrase"
            }
        }
        assertEquals(
            "hardcoded error wording (use R.string err_*)",
            emptyList<String>(),
            offenders,
        )
    }
}

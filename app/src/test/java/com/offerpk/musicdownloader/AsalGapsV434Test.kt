package com.offerpk.musicdownloader

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v4.34 integrator guards: Urdu batch C + wiring. */
class AsalGapsV434Test {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path), File("app/$path"), File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $path")
    }

    private fun mainSource(rel: String): String = source(
        "src/main/java/com/offerpk/musicdownloader/$rel",
    )

    @Test
    fun batchCStringsUrduScript() {
        val ur = source("src/main/res/values-ur/strings.xml")
        val entries = Regex(
            "<string name=\"([^\"]+)\">(.*?)</string>",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(ur).associate {
            it.groupValues[1] to it.groupValues[2]
        }
        // "%1$d · %2$s · %3$d%%" is format-only.
        val formatOnly = setOf("storage_analyzer_row")
        val romanOnly = entries.filter { (key, value) ->
            (key.startsWith("storage_") ||
                key.startsWith("smart_")) &&
                key !in formatOnly &&
                value.any { it in 'A'..'Z' || it in 'a'..'z' } &&
                value.none { it.code in 0x0600..0x06FF }
        }
        assertTrue(
            "roman-only left: ${romanOnly.keys}",
            romanOnly.isEmpty(),
        )
    }

    @Test
    fun integratorWiringPresent() {
        val main = mainSource("MainActivity.kt")
        assertTrue(main.contains("onExtendSleepTimer"))
        assertTrue(main.contains("sleepRemainingMs = sleepRemainingMs"))
        assertTrue(
            main.contains("rearmDownloadForegroundService()"),
        )
        val library = mainSource("ui/LibraryScreen.kt")
        assertTrue(library.contains("onGoToArtist = onGoToArtist"))
        val queue = mainSource("ui/DownloadsQueueScreen.kt")
        assertTrue(queue.contains("storageBanner"))
        assertTrue(queue.contains("pc_storage_auto_paused_title"))
    }
}

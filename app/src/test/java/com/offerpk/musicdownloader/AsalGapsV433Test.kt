package com.offerpk.musicdownloader

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v4.33 integrator guards: Roman-Urdu batch B and the
 * held-drain fix reaching every engine + launch restore.
 */
class AsalGapsV433Test {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.first { it.exists() }.readText()
    }

    private fun mainSource(path: String): String = source(
        "src/main/java/com/offerpk/musicdownloader/$path",
    )

    // Core: Roman-Urdu batch B (backup/import/auto-backup)
    // converted to salees Urdu script.
    @Test
    fun batchBStringsUrduScript() {
        val ur = source("src/main/res/values-ur/strings.xml")
        val prefixes = listOf(
            "backup_", "import_", "auto_backup_",
        )
        val entries = Regex(
            "<string name=\"([^\"]+)\">(.*?)</string>",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(ur).associate {
            it.groupValues[1] to it.groupValues[2]
        }
        val formatOnly = setOf(
            // "%1$s: %2$d" — category name + count only.
            "import_preview_category",
            // "%1$s: %2$d" — section name + count only.
            "backup_missing_download_category",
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

    // Core: held drain one-by-one in every engine and on
    // launch restore; ALREADY_QUEUED never saves back, so
    // cancelling the live copy cannot resurrect the ask.
    @Test
    fun heldDrainOneByOneEverywhere() {
        for (path in listOf(
            "download/DownloadEngine.kt",
            "download/FacebookVideoEngine.kt",
            "download/TikTokAudioEngine.kt",
            "MusicApp.kt",
        )) {
            val src = mainSource(path)
            assertTrue(
                "$path must use heldDrainAction",
                src.contains("heldDrainAction"),
            )
            assertTrue(
                "$path must not clear-then-submit held links",
                !src.contains("takeHeldLinks(OWNER).forEach") &&
                    !src.contains("clearHeldLinks()\n                held"),
            )
        }
        val app = mainSource("MusicApp.kt")
        assertTrue(
            "restore must not save ALREADY_QUEUED back",
            !app.contains(
                "ShareDownloadOutcome.ALREADY_QUEUED\n" +
                    "                ) {\n" +
                    "                    downloadEngine.saveHeldLink",
            ),
        )
    }
}

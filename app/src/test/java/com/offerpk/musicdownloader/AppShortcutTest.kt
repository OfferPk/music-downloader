package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Launcher shortcut parsing: each known target lands on its own
 * section (category isolation starts at the shortcut), an unknown
 * shortcut falls back safely home, and a non-shortcut intent is
 * left completely alone.
 */
class AppShortcutTest {

    @Test fun knownTargetsParse() {
        assertEquals(
            ShortcutTarget.SONGS,
            AppShortcut.parse(AppShortcut.ACTION, "songs"),
        )
        assertEquals(
            ShortcutTarget.NAAT,
            AppShortcut.parse(AppShortcut.ACTION, "naat"),
        )
        assertEquals(
            ShortcutTarget.QAWWALI,
            AppShortcut.parse(AppShortcut.ACTION, "qawwali"),
        )
        assertEquals(
            ShortcutTarget.DOWNLOAD,
            AppShortcut.parse(AppShortcut.ACTION, "download"),
        )
    }

    @Test fun targetIsTrimmedAndCaseInsensitive() {
        assertEquals(
            ShortcutTarget.NAAT,
            AppShortcut.parse(AppShortcut.ACTION, "  Naat "),
        )
        assertEquals(
            ShortcutTarget.QAWWALI,
            AppShortcut.parse(AppShortcut.ACTION, "QAWWALI"),
        )
    }

    @Test fun unknownShortcutFallsBackHome() {
        assertEquals(
            ShortcutTarget.HOME,
            AppShortcut.parse(AppShortcut.ACTION, "podcast"),
        )
        assertEquals(
            ShortcutTarget.HOME,
            AppShortcut.parse(AppShortcut.ACTION, ""),
        )
        assertEquals(
            ShortcutTarget.HOME,
            AppShortcut.parse(AppShortcut.ACTION, "   "),
        )
        assertEquals(
            ShortcutTarget.HOME,
            AppShortcut.parse(AppShortcut.ACTION, null),
        )
    }

    @Test fun nonShortcutIntentIsIgnored() {
        assertNull(AppShortcut.parse("android.intent.action.MAIN", "naat"))
        assertNull(AppShortcut.parse("android.intent.action.SEND", "songs"))
        assertNull(AppShortcut.parse(null, "download"))
    }

    private fun mainFile(relative: String): File {
        // Same walk-up as AccessibilityStringsTest: the unit
        // test working directory varies by runner.
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("file not found: $relative")
    }

    @Test fun shortcutsAreStaticOnlyExactlyFour() {
        // v3.78 pin: shortcuts are static XML only. No dynamic
        // shortcut API anywhere in the main sources, so nothing
        // can add/remove/reorder launcher shortcuts at runtime
        // (which could mix sections or surprise the user).
        val xml = mainFile("src/main/res/xml/shortcuts.xml")
            .readText()
        val ids = Regex("""android:shortcutId="([^"]+)"""")
            .findAll(xml).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf(
                "shortcut_songs", "shortcut_naat",
                "shortcut_qawwali", "shortcut_download",
            ),
            ids,
        )
        val targets = Regex(
            """android:name="shortcut_target"\s+""" +
                """android:value="([^"]+)"""",
        ).findAll(xml).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf("songs", "naat", "qawwali", "download"),
            targets,
        )
        // Every static intent sends the one known action.
        val actions = Regex("""android:action="([^"]+)"""")
            .findAll(xml).map { it.groupValues[1] }.toList()
        assertEquals(4, actions.size)
        assertTrue(actions.all { it == AppShortcut.ACTION })

        val mainDir = File(
            mainFile("src/main/res/xml/shortcuts.xml")
                .parentFile.parentFile.parentFile,
            "java",
        )
        assertTrue("main java dir found", mainDir.isDirectory)
        val dynamicApis = listOf(
            "ShortcutManager", "ShortcutInfo",
            "setDynamicShortcuts", "addDynamicShortcuts",
            "pushDynamicShortcut", "updateShortcuts",
            "removeDynamicShortcuts", "requestPinShortcut",
            "ShortcutManagerCompat",
        )
        val offenders = mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText()
                dynamicApis.any { it in text }
            }
            .map { it.name }
            .toList()
        assertEquals(
            "dynamic shortcut API used (static only)",
            emptyList<String>(),
            offenders,
        )
    }

    @Test fun categoryMappingKeepsSectionsIsolated() {
        assertEquals(
            ContentCategory.SONGS,
            AppShortcut.categoryFor(ShortcutTarget.SONGS),
        )
        assertEquals(
            ContentCategory.NAAT,
            AppShortcut.categoryFor(ShortcutTarget.NAAT),
        )
        assertEquals(
            ContentCategory.QAWWALI,
            AppShortcut.categoryFor(ShortcutTarget.QAWWALI),
        )
        assertNull(AppShortcut.categoryFor(ShortcutTarget.DOWNLOAD))
        assertNull(AppShortcut.categoryFor(ShortcutTarget.HOME))
    }
}

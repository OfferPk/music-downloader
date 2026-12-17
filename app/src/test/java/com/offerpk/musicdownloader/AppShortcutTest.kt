package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

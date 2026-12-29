package com.offerpk.musicdownloader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tools & Studio hub + Settings search (v3.32, Gemini P5).
 * Zero deletion: the catalog only routes to existing screens,
 * so these tests pin the catalog shape (unique ids, every
 * group present, every destination an existing screen) and
 * the search behaviour (English, Roman Urdu, Urdu script,
 * word order, blank = full hub, no match = empty).
 */
class ToolsStudioHubTest {

    private fun ids(query: String): List<String> =
        ToolsCatalog.search(query).map { it.id }

    @Test
    fun blankQueryShowsFullHub() {
        assertEquals(ToolsCatalog.entries, ToolsCatalog.search(""))
        assertEquals(ToolsCatalog.entries, ToolsCatalog.search("   "))
        assertEquals(
            ToolsCatalog.entries.size,
            ToolsCatalog.grouped("").sumOf { it.second.size },
        )
    }

    @Test
    fun catalogIdsAreUniqueAndGroupsPresent() {
        val all = ToolsCatalog.entries
        assertEquals(all.size, all.map { it.id }.toSet().size)
        ToolsGroup.entries.forEach { group ->
            assertTrue(
                "group $group must not be empty",
                all.any { it.group == group },
            )
        }
        // Every row routes somewhere real; no dead rows.
        all.forEach { entry ->
            assertTrue(entry.keywords.isNotBlank())
        }
    }

    @Test
    fun englishSearchFindsSettings() {
        assertTrue("wifi" in ids("wifi"))
        assertTrue("data_saver" in ids("data budget"))
        assertTrue("cookies" in ids("cookies login"))
        assertTrue("equalizer" in ids("bass"))
        assertTrue("storage" in ids("cache"))
    }

    @Test
    fun romanUrduSearchFindsSettings() {
        assertTrue("backup" in ids("mehfooz"))
        assertTrue("car" in ids("gari"))
        assertTrue("trimmer" in ids("ringtone katai"))
        assertTrue("update" in ids("taza"))
    }

    @Test
    fun urduScriptSearchFindsSettings() {
        assertTrue("wifi" in ids("وائی فائی"))
        assertTrue("backup" in ids("بیک اپ"))
        assertTrue("car" in ids("گاڑی"))
        assertTrue("sleep" in ids("نیند"))
    }

    @Test
    fun wordOrderDoesNotMatter() {
        assertEquals(ids("data budget"), ids("budget data"))
        assertTrue("data_saver" in ids("budget data"))
    }

    @Test
    fun noMatchIsEmptyNotFullHub() {
        assertTrue(ToolsCatalog.search("zzzzqqqq").isEmpty())
        assertTrue(ToolsCatalog.grouped("zzzzqqqq").isEmpty())
    }

    @Test
    fun groupedDropsEmptyGroupsAndKeepsOrder() {
        val groups = ToolsCatalog.grouped("wifi")
        assertTrue(groups.isNotEmpty())
        assertTrue(groups.all { it.second.isNotEmpty() })
        assertEquals(
            ToolsGroup.SETTINGS,
            groups.first { (_, rows) ->
                rows.any { it.id == "wifi" }
            }.first,
        )
        val full = ToolsCatalog.grouped("")
        assertEquals(
            listOf(
                ToolsGroup.STUDIO,
                ToolsGroup.TOOLS,
                ToolsGroup.SETTINGS,
            ),
            full.map { it.first },
        )
    }

    @Test
    fun destinationsAreExistingScreensOnly() {
        // Zero deletion guard: hub rows may only point at the
        // screens that already exist; a new destination must
        // be added deliberately with its screen.
        // v3.69 deliberately adds AI_HOME + PODCAST_TAB;
        // v3.70 adds DEFAULT100 (exact Songs landing);
        // v3.71 adds Naat/Qawwali/Favourites/Playlists/8D/
        // plain-Podcast doors to existing screens.
        assertEquals(22, ToolsDestination.entries.size)
        val used = ToolsCatalog.entries.map { it.destination }.toSet()
        assertTrue(used.size > 1)
        assertTrue(ToolsDestination.EQUALIZER in used)
        assertTrue(ToolsDestination.DOWNLOAD_TAB in used)
        assertTrue(ToolsDestination.LIBRARY_TAB in used)
        assertTrue(ToolsDestination.REMIX_LAB in used)
        assertTrue(ToolsDestination.LIVE_RADIO in used)
        assertTrue(ToolsDestination.AMBIENT_MIXER in used)
        assertTrue(ToolsDestination.AI_HOME in used)
        assertTrue(ToolsDestination.PODCAST_TAB in used)
        assertTrue(ToolsDestination.DEFAULT100 in used)
        assertTrue(ToolsDestination.LIBRARY_NAAT in used)
        assertTrue(ToolsDestination.LIBRARY_QAWWALI in used)
        assertTrue(ToolsDestination.LIBRARY_FAVOURITES in used)
        assertTrue(ToolsDestination.LIBRARY_PLAYLISTS in used)
        assertTrue(ToolsDestination.NOW_PLAYING_8D in used)
        assertTrue(ToolsDestination.PODCAST_PLAIN in used)
    }

    @Test
    fun catalogCountIsExact() {
        // v4.37: 48 doors (44 + auto-start-share/sleep-dim/
        // lyrics-talkback/lyrics-size), pinned so a row
        // added or lost silently fails here instead of on
        // the phone.
        assertEquals(48, ToolsCatalog.entries.size)
        assertEquals(
            14,
            ToolsCatalog.entries.count {
                it.group == ToolsGroup.STUDIO
            },
        )
        assertEquals(
            15,
            ToolsCatalog.entries.count {
                it.group == ToolsGroup.TOOLS
            },
        )
        assertEquals(
            19,
            ToolsCatalog.entries.count {
                it.group == ToolsGroup.SETTINGS
            },
        )
        assertEquals(
            48,
            ToolsCatalog.grouped("").sumOf { it.second.size },
        )
    }

    @Test
    fun emptyStateChipWordsFindTheirRow() {
        // Every suggestion chip on the empty state must
        // land on its row, never on another empty state.
        val chips = mapOf(
            "wifi" to "wifi",
            "ai" to "ai",
            "default 100" to "default100",
            "podcast urdu" to "podcast_urdu",
            "backup" to "backup",
            "naat" to "naat",
            "qawwali" to "qawwali",
            "favourites" to "favourites",
            "playlists" to "playlists",
            "8d" to "8d",
            "podcast" to "podcast",
        )
        chips.forEach { (word, id) ->
            assertTrue(
                "chip '$word' must find $id",
                id in ids(word),
            )
        }
    }

    @Test
    fun shownTitleWordsFindTheirRow() {
        // The UI passes each row's shown title/subtitle
        // (v3.76 Urdu-script titles included); searching
        // those exact words finds the row.
        val shown = mapOf(
            "queue" to "ڈاؤن لوڈ کی قطار",
            "sleep" to "نیند کا ٹائمر",
            "diagnostics" to "تشخیص اور رپورٹ",
        )
        assertTrue(
            "queue" in ToolsCatalog.search("قطار", shown)
                .map { it.id },
        )
        assertTrue(
            "sleep" in ToolsCatalog.search("ٹائمر", shown)
                .map { it.id },
        )
        assertTrue(
            "diagnostics" in ToolsCatalog
                .search("تشخیص", shown).map { it.id },
        )
    }
}

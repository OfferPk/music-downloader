package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Default 100 (v3.67): exactly 100 metadata entries in the
 * ordered groups, all Songs, no bundled/guessed video ids, hide /
 * undo / reset touching only the list, backup round-trip with old
 * backups safe, library badge matching without crossing sections,
 * and search-match picking that refuses a guess.
 */
class Default100CatalogTest {

    @Test fun exactly100InOrderedGroups() {
        assertEquals(100, Default100Catalog.entries.size)
        assertEquals(
            30,
            Default100Catalog.countIn(
                Default100Group.SIDHU_MOOSE_WALA,
            ),
        )
        assertEquals(
            20,
            Default100Catalog.countIn(
                Default100Group.GURINDER_GILL,
            ),
        )
        assertEquals(
            25,
            Default100Catalog.countIn(
                Default100Group.URDU_PAKISTANI,
            ),
        )
        assertEquals(
            25,
            Default100Catalog.countIn(Default100Group.INDIAN),
        )
    }

    @Test fun idsQueriesAndNumbersAreUniqueAndStable() {
        val entries = Default100Catalog.entries
        assertEquals(100, entries.map { it.id }.toSet().size)
        assertEquals(
            100,
            entries.map { it.searchQuery }.toSet().size,
        )
        assertEquals(
            (1..100).toList(),
            entries.map { Default100Catalog.numberOf(it) },
        )
        entries.forEach { entry ->
            assertTrue(entry.id.isNotBlank())
            assertTrue(entry.title.isNotBlank())
            assertTrue(entry.artist.isNotBlank())
            assertTrue(entry.language.isNotBlank())
            assertTrue(entry.searchQuery.contains(entry.title))
            assertTrue(entry.searchQuery.contains(entry.artist))
            entry.year?.let { year ->
                assertTrue(year in 2015..2026)
            }
        }
    }

    @Test fun allSongsAndNoGuessedVideoIds() {
        Default100Catalog.entries.forEach { entry ->
            assertEquals(ContentCategory.SONGS, entry.category)
            // Query route only: an invented id could fetch the
            // wrong song, so none is bundled.
            assertNull(entry.videoId)
        }
    }

    @Test fun hideUndoResetTouchOnlyTheList() {
        val first = Default100Catalog.entries.first()
        val second = Default100Catalog.entries[1]
        var hidden = Default100Policy.hide(emptySet(), first.id)
        hidden = Default100Policy.hide(hidden, second.id)
        assertEquals(setOf(first.id, second.id), hidden)
        assertEquals(
            98,
            Default100Policy.visible(hidden).size,
        )
        // Numbers of the remaining entries do not shift.
        assertEquals(
            3,
            Default100Catalog.numberOf(
                Default100Catalog.entries[2],
            ),
        )
        hidden = Default100Policy.unhide(hidden, first.id)
        assertEquals(setOf(second.id), hidden)
        assertEquals(
            99,
            Default100Policy.visible(hidden).size,
        )
        assertEquals(emptySet<String>(), Default100Policy.reset())
        assertEquals(
            100,
            Default100Policy.visible(Default100Policy.reset()).size,
        )
        // Unknown id hides nothing.
        assertEquals(
            hidden,
            Default100Policy.hide(hidden, "no-such-entry"),
        )
    }

    @Test fun hiddenEncodeDecodeIsCanonicalAndSafe() {
        val a = Default100Catalog.entries[5].id
        val b = Default100Catalog.entries[2].id
        // Catalog order regardless of set order.
        assertEquals(
            "$b,$a",
            Default100Policy.encodeHidden(setOf(a, b)),
        )
        assertEquals(
            setOf(a, b),
            Default100Policy.decodeHidden("$a,$b,$a"),
        )
        // Unknown / hand-edited values drop out, never crash and
        // never hide everything.
        assertEquals(
            setOf(a),
            Default100Policy.decodeHidden("bogus, $a ,,"),
        )
        assertEquals(
            emptySet<String>(),
            Default100Policy.decodeHidden(null),
        )
        assertEquals(
            emptySet<String>(),
            Default100Policy.decodeHidden(""),
        )
        assertEquals(
            emptySet<String>(),
            Default100Policy.decodeHidden(";;;"),
        )
    }

    @Test fun groupChipsAndSearchFilter() {
        assertEquals(
            30,
            Default100Policy.visible(
                emptySet(),
                Default100Group.SIDHU_MOOSE_WALA,
            ).size,
        )
        val jhol = Default100Policy.visible(
            emptySet(), null, "jhol",
        )
        assertEquals(1, jhol.size)
        assertEquals("Jhol", jhol.single().title)
        assertTrue(
            Default100Policy.visible(
                emptySet(), null, "gurinder",
            ).isNotEmpty(),
        )
        assertTrue(
            Default100Policy.visible(
                emptySet(),
                Default100Group.INDIAN,
                "sidhu",
            ).isEmpty(),
        )
    }

    private fun song(
        videoId: String,
        title: String,
        uploader: String,
        category: String = "SONGS",
        trashedAt: Long? = null,
    ) = Song(
        id = videoId.hashCode().toLong(),
        videoId = videoId,
        title = title,
        uploader = uploader,
        durationSec = 200,
        filePath = "/music/$videoId.mp3",
        thumbnailPath = null,
        category = category,
        trashedAt = trashedAt,
    )

    @Test fun libraryMatchNeedsTitleAndArtistInSongs() {
        val goatSidhu = Default100Catalog.entries.first {
            it.title == "GOAT" &&
                it.group == Default100Group.SIDHU_MOOSE_WALA
        }
        val goatGurinder = Default100Catalog.entries.first {
            it.title == "Goat" &&
                it.group == Default100Group.GURINDER_GILL
        }
        val sidhuSong = song(
            "v1", "GOAT Sidhu Moose Wala", "Sidhu Moose Wala",
        )
        assertEquals(
            sidhuSong,
            Default100Policy.libraryMatch(
                goatSidhu, listOf(sidhuSong),
            ),
        )
        // Same title, other artist: never claimed.
        assertNull(
            Default100Policy.libraryMatch(
                goatGurinder, listOf(sidhuSong),
            ),
        )
        // A Naat/Qawwali row can never claim a Default entry.
        assertNull(
            Default100Policy.libraryMatch(
                goatSidhu,
                listOf(sidhuSong.copy(category = "QAWWALI")),
            ),
        )
        // Trashed copy does not count as in Library.
        assertNull(
            Default100Policy.libraryMatch(
                goatSidhu,
                listOf(sidhuSong.copy(trashedAt = 123L)),
            ),
        )
        // Title alone, no artist word anywhere: no claim.
        assertNull(
            Default100Policy.libraryMatch(
                goatSidhu,
                listOf(song("v2", "GOAT", "Someone Else")),
            ),
        )
    }

    @Test fun pickBestMatchRefusesGuessesAndOtherVersions() {
        val entry = Default100Catalog.entries.first {
            it.title == "295"
        }
        val official = Default100Candidate(
            "official1",
            "295 (Official Audio) | Sidhu Moose Wala",
            "Sidhu Moose Wala",
        )
        val cover = Default100Candidate(
            "cover1",
            "295 Cover Version | Sidhu Moose Wala Tribute",
            "Some Channel",
        )
        val wrongArtist = Default100Candidate(
            "wrong1", "295 Official Audio", "Other Singer",
        )
        val slowed = Default100Candidate(
            "slow1",
            "295 Slowed Reverb Sidhu Moose Wala",
            "Sidhu Moose Wala",
        )
        assertEquals(
            official,
            Default100Policy.pickBestMatch(
                entry,
                listOf(cover, wrongArtist, slowed, official),
            ),
        )
        // Nothing certain: null, so nothing downloads on a guess.
        assertNull(
            Default100Policy.pickBestMatch(
                entry, listOf(cover, wrongArtist, slowed),
            ),
        )
        assertNull(
            Default100Policy.pickBestMatch(entry, emptyList()),
        )
    }

    @Test fun backupRoundTripCarriesHiddenIds() {
        val hidden = Default100Policy.encodeHidden(
            setOf(
                Default100Catalog.entries[0].id,
                Default100Catalog.entries[99].id,
            ),
        )
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 777L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(
                default100HiddenIds = hidden,
            ),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(hidden, parsed.settings?.default100HiddenIds)
        assertEquals(
            Default100Policy.decodeHidden(hidden),
            Default100Policy.decodeHidden(
                parsed.settings?.default100HiddenIds,
            ),
        )
        // Change counting sees the field like every other.
        assertEquals(
            1,
            countSettingsChanges(
                BackupSettings(default100HiddenIds = hidden),
                BackupSettings(default100HiddenIds = ""),
            ),
        )
        assertEquals(
            0,
            countSettingsChanges(
                BackupSettings(default100HiddenIds = hidden),
                BackupSettings(default100HiddenIds = hidden),
            ),
        )
    }

    @Test fun oldBackupWithoutFieldLeavesHiddenAlone() {
        // A backup written before v3.67: no default100HiddenIds.
        val old = """
            {"version":2,"exportedAt":111,"songs":[],
             "libraries":[],"settings":{"wifiOnlyDownloads":true}}
        """.trimIndent()
        val parsed = BackupFormat.parse(old)
        assertNull(parsed.settings?.default100HiddenIds)
        // Absent = says nothing: zero changes counted for it, so
        // restore leaves the phone's hidden set untouched.
        assertEquals(
            0,
            countSettingsChanges(
                parsed.settings!!,
                BackupSettings(
                    wifiOnlyDownloads = true,
                    default100HiddenIds = "anything",
                ),
            ),
        )
    }

    @Test fun handEditedBackupHiddenIdsAreSanitised() {
        val known = Default100Catalog.entries[3].id
        val json = """
            {"version":2,"exportedAt":111,"songs":[],
             "libraries":[],"settings":{
               "default100HiddenIds":"bogus,$known,$known"}}
        """.trimIndent()
        val parsed = BackupFormat.parse(json)
        assertEquals(known, parsed.settings?.default100HiddenIds)
        assertFalse(
            parsed.settings!!.default100HiddenIds!!
                .contains("bogus"),
        )
    }
}

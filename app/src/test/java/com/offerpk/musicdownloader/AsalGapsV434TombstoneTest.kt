package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiTombstone
import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.34 tombstone single-unblock: the list, the exact-row
 * removal, and the Index deleted-key matching that must
 * travel with it so an unblock is never half-done.
 * Pure policy only — store IO rides the vault lock.
 */
class AsalGapsV434TombstoneTest {

    private fun stone(
        title: String,
        artist: String = "ali",
        durationSec: Long = 240L,
        atMs: Long = 1_000L,
        category: ContentCategory? = ContentCategory.SONGS,
    ): AiTombstone = AiTombstone(
        titleKey = title,
        artistKey = artist,
        durationSec = durationSec,
        atMs = atMs,
        category = category,
    )

    @Test
    fun visibleListIsScopedPlusLegacyOnly() {
        val scoped = stone("dil", category = ContentCategory.NAAT)
        val legacy = stone("purana", category = null)
        val other = stone("geet", category = ContentCategory.SONGS)
        val visible = AiGeminiIdeasPolicy.visibleTombstones(
            listOf(scoped, legacy, other),
            ContentCategory.NAAT,
        )
        assertEquals(setOf(scoped, legacy), visible.toSet())
    }

    @Test
    fun visibleListNewestFirstCappedAtFifty() {
        val stones = (1..60).map { i ->
            stone("song $i", atMs = i.toLong())
        }
        val visible = AiGeminiIdeasPolicy.visibleTombstones(
            stones, ContentCategory.SONGS,
        )
        assertEquals(50, visible.size)
        assertEquals("song 60", visible.first().titleKey)
        assertEquals("song 11", visible.last().titleKey)
        assertTrue(visible.none { it.titleKey == "song 10" })
    }

    @Test
    fun visibleListHonoursSmallerAndZeroLimit() {
        val stones = listOf(
            stone("a", atMs = 1L),
            stone("b", atMs = 2L),
        )
        assertEquals(
            listOf("b"),
            AiGeminiIdeasPolicy.visibleTombstones(
                stones, ContentCategory.SONGS, limit = 1,
            ).map { it.titleKey },
        )
        assertTrue(
            AiGeminiIdeasPolicy.visibleTombstones(
                stones, ContentCategory.SONGS, limit = 0,
            ).isEmpty(),
        )
    }

    @Test
    fun withoutIdentityRemovesExactRowOnly() {
        val target = stone("dil", durationSec = 240L)
        val otherDuration = stone("dil", durationSec = 300L)
        val otherSection = stone(
            "dil", category = ContentCategory.NAAT,
        )
        val legacy = stone("dil", category = null)
        val remaining = AiGeminiIdeasPolicy
            .withoutTombstoneIdentity(
                listOf(target, otherDuration, otherSection, legacy),
                AiGeminiIdeasPolicy.tombstoneIdentity(target),
            )
        assertEquals(
            listOf(otherDuration, otherSection, legacy),
            remaining,
        )
    }

    @Test
    fun withoutIdentityRemovesDuplicateRowsTogether() {
        val first = stone("dil", atMs = 1L)
        val duplicate = stone("dil", atMs = 2L)
        val remaining = AiGeminiIdeasPolicy
            .withoutTombstoneIdentity(
                listOf(first, duplicate),
                AiGeminiIdeasPolicy.tombstoneIdentity(first),
            )
        // Leaving one duplicate would keep blocking while
        // the UI claimed the song was allowed again.
        assertTrue(remaining.isEmpty())
    }

    @Test
    fun labelKindHidesRawBucketKeys() {
        assertEquals(
            AiGeminiIdeasPolicy.TombstoneLabelKind.NOISE_ONLY,
            AiGeminiIdeasPolicy.tombstoneLabelKind(
                stone("__noise__"),
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.TombstoneLabelKind.SYMBOL_ONLY,
            AiGeminiIdeasPolicy.tombstoneLabelKind(
                stone("__symbol__"),
            ),
        )
        assertEquals(
            AiGeminiIdeasPolicy.TombstoneLabelKind.KEY,
            AiGeminiIdeasPolicy.tombstoneLabelKind(stone("dil")),
        )
    }

    @Test
    fun parseDeletedKeySplitsFirstTwoSeparatorsOnly() {
        val parsed = AiIndexPolicy.parseDeletedKey(
            "NAAT|dil|ali|khan",
        )
        assertEquals(ContentCategory.NAAT, parsed?.category)
        assertEquals("dil", parsed?.titleKey)
        assertEquals("ali|khan", parsed?.artistKey)
    }

    @Test
    fun parseDeletedKeyRejectsUnknownAndMalformed() {
        // Unknown category never reads as Songs.
        assertNull(AiIndexPolicy.parseDeletedKey("ROCK|dil|ali"))
        assertNull(AiIndexPolicy.parseDeletedKey("dil|ali"))
        assertNull(AiIndexPolicy.parseDeletedKey(""))
        assertNull(AiIndexPolicy.parseDeletedKey("|dil|ali"))
    }

    @Test
    fun deletedKeyMatchingCoversEveryStoredKeyForm() {
        val name = "Dil (Official Video)"
        val artist = "Ali Khan"
        val tombstone = AiGeminiIdeasPolicy.tombstoneFor(
            name, artist, 240L, ContentCategory.SONGS,
        )
        val forms = setOf(
            AiIndexEntry.keyOf(name, artist, ContentCategory.SONGS),
            AiIndexEntry.v415KeyOf(
                name, artist, ContentCategory.SONGS,
            ),
            AiIndexEntry.previousKeyOf(
                name, artist, ContentCategory.SONGS,
            ),
            AiIndexEntry.legacyKeyOf(
                name, artist, ContentCategory.SONGS,
            ),
        )
        for (key in forms) {
            assertTrue(
                "key form must match: $key",
                AiIndexPolicy.deletedKeyMatchesTombstone(
                    key, tombstone,
                ),
            )
        }
    }

    @Test
    fun scopedStoneNeverClaimsOtherSectionKey() {
        val scoped = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil", "Ali", 240L, ContentCategory.SONGS,
        )
        assertFalse(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "NAAT|dil|ali", scoped,
            ),
        )
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|dil|ali", scoped,
            ),
        )
    }

    @Test
    fun legacyStoneClaimsMatchingKeysInAllCategories() {
        val legacy = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil", "Ali", 240L, category = null,
        )
        for (category in ContentCategory.entries) {
            assertTrue(
                AiIndexPolicy.deletedKeyMatchesTombstone(
                    "${category.name}|dil|ali", legacy,
                ),
            )
        }
        // A different song is never claimed.
        assertFalse(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|geet|ali", legacy,
            ),
        )
    }

    @Test
    fun withoutDeletedKeysKeepsEverythingElse() {
        val scoped = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil", "Ali", 240L, ContentCategory.SONGS,
        )
        val keys = setOf(
            "SONGS|dil|ali",
            "NAAT|dil|ali",
            "SONGS|geet|ali",
            "not-a-key",
            "ROCK|dil|ali",
        )
        assertEquals(
            keys - "SONGS|dil|ali",
            AiIndexPolicy.withoutDeletedKeysFor(
                keys, listOf(scoped),
            ),
        )
        // No stones: the set is returned untouched.
        assertEquals(
            keys,
            AiIndexPolicy.withoutDeletedKeysFor(keys, emptyList()),
        )
    }

    @Test
    fun noiseBucketKeysMatchNoiseTombstone() {
        val tombstone = AiGeminiIdeasPolicy.tombstoneFor(
            "Live", "Ali", 0L, ContentCategory.SONGS,
        )
        assertEquals("__noise__", tombstone.titleKey)
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|__noise__|ali", tombstone,
            ),
        )
        // Legacy form stored the raw noise word.
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|live|ali", tombstone,
            ),
        )
        // Another artist's noise bucket stays blocked.
        assertFalse(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|__noise__|khan", tombstone,
            ),
        )
    }

    @Test
    fun symbolBucketKeysMatchSymbolTombstone() {
        val tombstone = AiGeminiIdeasPolicy.tombstoneFor(
            "🎵🎵", "Ali", 0L, ContentCategory.SONGS,
        )
        assertEquals("__symbol__", tombstone.titleKey)
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|__symbol__|ali", tombstone,
            ),
        )
        // keyOf stores a blank title for symbol-only names.
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS||ali", tombstone,
            ),
        )
        // Legacy form stored the raw symbols.
        assertTrue(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|🎵🎵|ali", tombstone,
            ),
        )
        // A normal title is never claimed by the bucket.
        assertFalse(
            AiIndexPolicy.deletedKeyMatchesTombstone(
                "SONGS|dil|ali", tombstone,
            ),
        )
    }

    @Test
    fun clearScopedStillLeavesLegacyRows() {
        val scoped = stone("dil")
        val legacy = stone("purana", category = null)
        val other = stone("geet", category = ContentCategory.NAAT)
        assertEquals(
            listOf(legacy, other),
            AiGeminiIdeasPolicy.clearScopedTombstones(
                listOf(scoped, legacy, other),
                ContentCategory.SONGS,
            ),
        )
    }

    @Test
    fun goToArtistParamReachesSongRowInBothScreens() {
        fun source(path: String): String {
            val candidates = listOf(
                File(path),
                File("app/$path"),
                File("../app/$path"),
            )
            return candidates.first { it.exists() }.readText()
        }
        val base = "src/main/java/com/offerpk/" +
            "musicdownloader/ui/"
        for (file in listOf(
            "SmartPlaylistSection.kt",
            "LibraryDetailScreen.kt",
        )) {
            val src = source(base + file)
            assertTrue(
                "$file must take the optional param",
                src.contains(
                    "onGoToArtist: ((Song) -> Unit)? = null",
                ),
            )
            assertTrue(
                "$file must pass it to SongRow",
                src.contains("onGoToArtist = onGoToArtist"),
            )
        }
    }
}

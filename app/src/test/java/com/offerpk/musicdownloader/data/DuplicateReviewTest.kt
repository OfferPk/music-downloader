package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateReviewTest {

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun song(
        id: Long,
        title: String = "Song $id",
        category: String = "SONGS",
        durationSec: Long = 180,
        favourite: Boolean = false,
        favoritedAt: Long? = null,
        playCount: Int = 0,
        lastPlayedAt: Long? = null,
        dateAdded: Long = id * 1_000L,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = "Uploader",
        durationSec = durationSec,
        filePath = "/music/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        favoritedAt = favoritedAt,
        category = category,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
    )

    private fun candidate(
        song: Song,
        hash: String? = null,
        size: Long? = null,
    ) = DuplicateCandidate(song, hash, size)

    @Test
    fun exactHashGroupsAcrossTitlesAndCategoriesWithWarning() {
        val groups = DuplicateReview.group(
            listOf(
                candidate(song(1, "Alpha"), hashA, 1_000),
                candidate(song(2, "Totally Different", "NAAT"), hashA, 1_000),
                candidate(song(3, "Alpha"), hashB, 2_000),
            ),
        )
        assertEquals(1, groups.size)
        val group = groups.single()
        assertEquals(DuplicateConfidence.EXACT_HASH, group.confidence)
        assertEquals(listOf(1L, 2L), group.songs.map { it.id }.sorted())
        // Same file in Songs + Naat: found, but flagged so the UI
        // warns before anything crosses the section boundary.
        assertTrue(group.crossCategory)
        assertEquals(
            setOf(ContentCategory.SONGS, ContentCategory.NAAT),
            group.categories,
        )
        assertEquals(hashA, group.audioHash)
    }

    @Test
    fun exactHashNeedsValidHashAndAgreeingSize() {
        val groups = DuplicateReview.group(
            listOf(
                // Malformed / missing hashes never prove exactness.
                candidate(song(1, "One", durationSec = 100), "not-a-hash", 10),
                candidate(song(2, "Two", durationSec = 200), null, 10),
                // Same hash, different known sizes: stale fingerprint,
                // the odd one out must not join the exact group.
                candidate(song(3, "Three", durationSec = 300), hashA, 1_000),
                candidate(song(4, "Four", durationSec = 400), hashA, 1_000),
                candidate(song(5, "Five", durationSec = 500), hashA, 9_999),
            ),
        )
        assertEquals(1, groups.size)
        assertEquals(listOf(3L, 4L), groups.single().songs.map { it.id }.sorted())
    }

    @Test
    fun probableNeedsSameNormalisedTitleAndCloseDuration() {
        val groups = DuplicateReview.group(
            listOf(
                candidate(song(1, "My Song (Official Video)", durationSec = 180)),
                candidate(song(2, "my song", durationSec = 182)),
                // Same title, far longer: a different recording.
                candidate(song(3, "My Song", durationSec = 240)),
                // Close duration, different title: not a duplicate.
                candidate(song(4, "Other Song", durationSec = 181)),
                // Unknown duration cannot prove probable either.
                candidate(song(5, "My Song", durationSec = 0)),
            ),
        )
        assertEquals(1, groups.size)
        val group = groups.single()
        assertEquals(DuplicateConfidence.PROBABLE, group.confidence)
        assertEquals(listOf(1L, 2L), group.songs.map { it.id }.sorted())
        assertNull(group.audioHash)
        assertFalse(group.crossCategory)
    }

    @Test
    fun probableClustersAnchorToShortestCopy() {
        // 180, 183, 186: each step is 3s, but 186 is 6s from the
        // anchor, so chaining must not pull it into the group.
        val groups = DuplicateReview.group(
            listOf(
                candidate(song(1, "Chain", durationSec = 180)),
                candidate(song(2, "Chain", durationSec = 183)),
                candidate(song(3, "Chain", durationSec = 186)),
            ),
        )
        assertEquals(1, groups.size)
        assertEquals(listOf(1L, 2L), groups.single().songs.map { it.id }.sorted())
    }

    @Test
    fun exactMembersAreNeverRegroupedAsProbable() {
        val groups = DuplicateReview.group(
            listOf(
                candidate(song(1, "Same", durationSec = 180), hashA, 100),
                candidate(song(2, "Same", durationSec = 180), hashA, 100),
                // Would match both by title+duration, but the pair
                // above is already one exact group; this third copy
                // is left alone rather than forming a second group
                // that could delete a copy twice.
                candidate(song(3, "Same", durationSec = 181), hashB, 200),
            ),
        )
        assertEquals(1, groups.size)
        assertEquals(DuplicateConfidence.EXACT_HASH, groups.single().confidence)
    }

    @Test
    fun suggestedKeepPrefersPresentFavouriteMostPlayedOldest() {
        val groups = DuplicateReview.group(
            listOf(
                // Missing file (no hash): never suggested first.
                candidate(song(1, "Pick", favourite = true, playCount = 99)),
                candidate(song(2, "Pick", playCount = 5), hashA, 100),
                candidate(
                    song(3, "Pick", favourite = true, playCount = 1),
                    hashA, 100,
                ),
            ),
        )
        // Exact pair is 2+3; favourite 3 is suggested over 2.
        val exact = groups.first {
            it.confidence == DuplicateConfidence.EXACT_HASH
        }
        assertEquals(3L, exact.suggestedKeep.id)
    }

    private fun mergeGroup(): DuplicateGroup = DuplicateReview.group(
        listOf(
            candidate(
                song(1, "Merge", playCount = 4, lastPlayedAt = 500),
                hashA, 100,
            ),
            candidate(
                song(
                    2, "Merge", favourite = true, favoritedAt = 700,
                    playCount = 6, lastPlayedAt = 900,
                ),
                hashA, 100,
            ),
            candidate(
                song(
                    3, "Merge", "QAWWALI", favourite = true,
                    favoritedAt = 300, playCount = 1, lastPlayedAt = 100,
                ),
                hashA, 100,
            ),
        ),
    ).single()

    @Test
    fun planRefusesWithoutPerGroupConfirmation() {
        val group = mergeGroup()
        assertNull(
            DuplicateMergePlanner.plan(
                group, keepId = 1,
                options = DuplicateMergeOptions(),
                playlistIdsBySong = emptyMap(),
                confirmed = false,
            ),
        )
        // Keep copy outside the group is refused too.
        assertNull(
            DuplicateMergePlanner.plan(
                group, keepId = 99,
                options = DuplicateMergeOptions(),
                playlistIdsBySong = emptyMap(),
                confirmed = true,
            ),
        )
    }

    @Test
    fun planMergesFavouritePlaylistsAndPlayCount() {
        val group = mergeGroup()
        val plan = DuplicateMergePlanner.plan(
            group, keepId = 1,
            options = DuplicateMergeOptions(),
            playlistIdsBySong = mapOf(
                1L to listOf(10L),
                2L to listOf(10L, 11L),
                3L to listOf(11L, 12L),
            ),
            confirmed = true,
        )!!
        assertEquals(listOf(2L, 3L), plan.deleteIds.sorted())
        assertTrue(plan.favouriteAfter)
        // Earliest favourite time survives the merge.
        assertEquals(300L, plan.favoritedAtAfter)
        assertEquals(11, plan.playCountAfter)
        assertEquals(900L, plan.lastPlayedAtAfter)
        // Union of extras' playlists, minus the keep copy's own.
        assertEquals(listOf(11L, 12L), plan.playlistIdsToAdd)
        assertTrue(plan.crossCategory)
    }

    @Test
    fun planWithMergeOptionsOffKeepsOnlyKeepCopyTraces() {
        val group = mergeGroup()
        val plan = DuplicateMergePlanner.plan(
            group, keepId = 1,
            options = DuplicateMergeOptions(
                mergeFavourite = false,
                mergePlaylists = false,
                mergePlayCount = false,
            ),
            playlistIdsBySong = mapOf(2L to listOf(11L)),
            confirmed = true,
        )!!
        assertFalse(plan.favouriteAfter)
        assertNull(plan.favoritedAtAfter)
        assertEquals(4, plan.playCountAfter)
        assertEquals(500L, plan.lastPlayedAtAfter)
        assertTrue(plan.playlistIdsToAdd.isEmpty())
        // Deleting is still only the other copies of this group.
        assertEquals(listOf(2L, 3L), plan.deleteIds.sorted())
    }

    @Test
    fun planKeepsFavouriteKeepCopyUnchanged() {
        val group = mergeGroup()
        val plan = DuplicateMergePlanner.plan(
            group, keepId = 2,
            options = DuplicateMergeOptions(),
            playlistIdsBySong = emptyMap(),
            confirmed = true,
        )!!
        assertTrue(plan.favouriteAfter)
        assertEquals(700L, plan.favoritedAtAfter)
        assertEquals(listOf(1L, 3L), plan.deleteIds.sorted())
    }

    @Test
    fun planMarksSameFilePathExtrasRowOnly() {
        // Two rows pointing at one file: deleting the extra row
        // must not delete the file the kept copy still uses.
        val shared = song(1, "Shared").copy(filePath = "/music/one.mp3")
        val sameFile = song(2, "Shared").copy(filePath = "/music/one.mp3")
        val ownFile = song(3, "Shared").copy(filePath = "/music/two.mp3")
        val group = DuplicateReview.group(
            listOf(
                candidate(shared, hashA, 100),
                candidate(sameFile, hashA, 100),
                candidate(ownFile, hashA, 100),
            ),
        ).single()
        val plan = DuplicateMergePlanner.plan(
            group, keepId = 1,
            options = DuplicateMergeOptions(),
            playlistIdsBySong = emptyMap(),
            confirmed = true,
        )!!
        assertEquals(listOf(2L, 3L), plan.deleteIds.sorted())
        assertEquals(listOf(2L), plan.rowOnlyDeleteIds)
    }

    @Test
    fun emptyAndUniqueLibrariesHaveNoGroups() {
        assertTrue(DuplicateReview.group(emptyList()).isEmpty())
        assertTrue(
            DuplicateReview.group(
                listOf(
                    candidate(song(1, "Alpha"), hashA, 100),
                    candidate(song(2, "Beta"), hashB, 100),
                ),
            ).isEmpty(),
        )
    }
}

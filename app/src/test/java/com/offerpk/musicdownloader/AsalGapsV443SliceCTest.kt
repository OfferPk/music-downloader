package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.AbLoop
import com.offerpk.musicdownloader.data.BookmarkPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackBookmark
import com.offerpk.musicdownloader.playback.QueueRemoveUndoPolicy
import com.offerpk.musicdownloader.playback.searchCarSongGroups
import com.offerpk.musicdownloader.playback.searchCarSongs
import com.offerpk.musicdownloader.search.DiscoverSeedKind
import com.offerpk.musicdownloader.search.planDiscoverSuggestionSeeds
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.43 slice C asal gaps + enhancements:
 * Core9 unknown category strict — Discover seeds and
 * Bookmarks/A-B loop refuse unknown (never Songs, old
 * rows kept), CategoryPill shows the unknown pill
 * (حصہ معلوم نہیں, EN/UR parity). Core10 Car voice
 * search — no-hint results section-grouped/labelled,
 * unknown excluded, LibrarySearchText matching
 * (dil finds دل). Enh4 queue Remove polite announcement
 * + Undo at the same index/occurrence. Enh5 widget
 * Previous restart truth, blank-artist summary, 250dp
 * compact layout.
 */
class AsalGapsV443SliceCTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    private fun res(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("app/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing res $rel")
    }

    private fun song(
        id: Long,
        category: String,
        title: String = "Track $id",
        uploader: String = "Artist $id",
        favourite: Boolean = false,
        dateAdded: Long = id * 1000,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        isFavourite = favourite,
        dateAdded = dateAdded,
        category = category,
    )

    // ---- Core9: Discover strict ----

    @Test fun unknownCategorySeedsNoDiscoverSection() {
        val songs = listOf(
            song(
                1, "PODCAST", title = "Mystery",
                uploader = "Unknown Artist X", favourite = true,
            ),
            song(
                2, "", title = "Blank",
                uploader = "Blank Artist", favourite = true,
            ),
        )
        val seeds = planDiscoverSuggestionSeeds(songs)
        // Only the always-on Songs trending row; unknown
        // rows earn no artist/favourite seed and no
        // Naat/Qawwali trending interest.
        assertEquals(1, seeds.size)
        assertEquals(ContentCategory.SONGS, seeds[0].category)
        assertEquals(DiscoverSeedKind.TRENDING, seeds[0].kind)
        assertTrue(seeds.none { it.titleArg != null })
    }

    @Test fun knownCategoryStillSeedsBesideUnknown() {
        val songs = listOf(
            song(
                1, "NAAT", title = "Ya Nabi",
                uploader = "Naat Artist", favourite = true,
            ),
            song(
                2, "WAT", title = "Mystery",
                uploader = "Mystery Artist", favourite = true,
                dateAdded = 999_000,
            ),
        )
        val seeds = planDiscoverSuggestionSeeds(songs)
        assertTrue(
            seeds.any {
                it.category == ContentCategory.NAAT &&
                    it.kind == DiscoverSeedKind.ARTIST &&
                    it.titleArg == "Naat Artist"
            },
        )
        assertTrue(seeds.none { it.titleArg == "Mystery Artist" })
        assertTrue(seeds.none { it.titleArg == "Mystery" })
    }

    // ---- Core9: Bookmarks / A-B loop strict ----

    @Test fun bookmarkLoopRefusesUnknownCategory() {
        assertNull(
            BookmarkPolicy.makeLoop(1, "PODCAST", 0, 5_000, 60_000),
        )
        assertNull(BookmarkPolicy.makeLoop(1, "", 0, 5_000, 60_000))
        val loop = BookmarkPolicy.makeLoop(
            1, "NAAT", 0, 5_000, 60_000,
        )
        assertEquals("NAAT", loop?.category)
        // Unknown on either side never matches, even
        // unknown-vs-unknown (old code read both as Songs).
        assertFalse(AbLoop(1, "WAT", 0, 5_000).isFor(1, "WAT"))
        assertFalse(AbLoop(1, "WAT", 0, 5_000).isFor(1, "SONGS"))
        assertFalse(AbLoop(1, "SONGS", 0, 5_000).isFor(1, "WAT"))
        assertTrue(AbLoop(1, "SONGS", 0, 5_000).isFor(1, "SONGS"))
    }

    @Test fun bookmarkUseAndImportRefuseUnknown() {
        val unknown = TrackBookmark(
            id = 7, songId = 1, positionMs = 1_000,
            category = "WAT",
        )
        val songsMark = TrackBookmark(
            id = 8, songId = 1, positionMs = 2_000,
            category = "SONGS",
        )
        assertFalse(BookmarkPolicy.canUse(unknown, 1, "SONGS"))
        assertFalse(BookmarkPolicy.canUse(unknown, 1, "WAT"))
        assertFalse(BookmarkPolicy.canUse(songsMark, 1, "WAT"))
        assertTrue(BookmarkPolicy.canUse(songsMark, 1, "SONGS"))
        // Import: unknown incoming skipped, unknown target
        // section imports nothing; known still imports.
        assertTrue(
            BookmarkPolicy.mergeIncoming(
                existing = emptyList(),
                incoming = listOf(unknown.copy(id = 0)),
                songId = 1, category = "SONGS",
                durationMs = 60_000,
            ).isEmpty(),
        )
        assertTrue(
            BookmarkPolicy.mergeIncoming(
                existing = emptyList(),
                incoming = listOf(songsMark.copy(id = 0)),
                songId = 1, category = "WAT",
                durationMs = 60_000,
            ).isEmpty(),
        )
        assertEquals(
            1,
            BookmarkPolicy.mergeIncoming(
                existing = emptyList(),
                incoming = listOf(songsMark.copy(id = 0)),
                songId = 1, category = "SONGS",
                durationMs = 60_000,
            ).size,
        )
    }

    @Test fun bookmarkRepositoryRefusesUnknownCreateAndEdit() {
        val src = source("data/TrackBookmarks.kt")
        assertFalse(src.contains("ContentCategory.fromName"))
        assertTrue(src.contains("parseStrict(song.category)"))
        assertTrue(
            src.contains("parseStrict(bookmark.category) == null"),
        )
        // Old rows are never deleted by the strict path.
        assertFalse(src.contains("deleteById(bookmark.id)\n        }"))
    }

    @Test fun categoryPillShowsUnknownPill() {
        val components = source("ui/Components.kt")
        val pill = components.substringAfter("fun CategoryPill")
            .substringBefore("\n}\n")
        assertTrue(pill.contains("R.string.category_unknown"))
        assertFalse(pill.contains("?: return"))
        assertTrue(pill.contains("errorContainer"))
        assertTrue(pill.contains("maxLines = 1"))
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        assertTrue(
            en.contains(
                "<string name=\"category_unknown\">" +
                    "Section unknown</string>",
            ),
        )
        assertTrue(
            ur.contains(
                "<string name=\"category_unknown\">" +
                    "حصہ معلوم نہیں</string>",
            ),
        )
    }

    // ---- Core10: Car voice search ----

    @Test fun carSearchGroupsBySectionNeverInterleaves() {
        val songs = listOf(
            song(1, "SONGS", title = "Dil Diyan Gallan"),
            song(2, "NAAT", title = "Dil Se Dua"),
            song(3, "QAWWALI", title = "Dil Ka Qarar"),
            song(4, "SONGS", title = "Mera Dil"),
            song(5, "NAAT", title = "Dil Ki Sada"),
        )
        val groups = searchCarSongGroups(songs, "dil")
        assertEquals(3, groups.size)
        // Each group is one section only, contiguous.
        for (group in groups) {
            assertTrue(
                group.songs.all {
                    it.category == group.category.name
                },
            )
        }
        val flat = searchCarSongs(songs, "dil")
        assertEquals(groups.flatMap { it.songs }, flat)
        val sectionsInOrder = flat.map { it.category }
        assertEquals(
            sectionsInOrder.distinct().size,
            sectionsInOrder.zipWithNext()
                .count { (a, b) -> a != b } + 1,
        )
    }

    @Test fun carSearchExcludesUnknownCategory() {
        val songs = listOf(
            song(1, "WAT", title = "Dil Mystery"),
            song(2, "", title = "Dil Blank"),
            song(3, "SONGS", title = "Dil Song"),
        )
        assertEquals(
            listOf(3L),
            searchCarSongs(songs, "dil").map { it.id },
        )
        // Even a spoken Songs hint cannot pull unknown in.
        assertEquals(
            listOf(3L),
            searchCarSongs(songs, "play songs dil").map { it.id },
        )
    }

    @Test fun carSearchMatchesDilToUrduScript() {
        val songs = listOf(
            song(1, "SONGS", title = "دل دیاں گلاں"),
            song(2, "NAAT", title = "دل سے دعا"),
            song(3, "SONGS", title = "Adil Khan Live"),
        )
        val ids = searchCarSongs(songs, "dil").map { it.id }
        assertTrue(1L in ids)
        assertTrue(2L in ids)
        // Alias words match by word prefix: Adil is not Dil.
        assertFalse(3L in ids)
        // And the reverse direction: دل finds Dilbar.
        val reverse = listOf(
            song(4, "SONGS", title = "Dilbar Janiya"),
        )
        assertEquals(
            listOf(4L),
            searchCarSongs(reverse, "دل").map { it.id },
        )
    }

    @Test fun carSearchTopHitIsGlobalBestAcrossGroups() {
        val songs = listOf(
            song(1, "SONGS", title = "Mera Dil Kahin"),
            song(2, "NAAT", title = "Dil"),
        )
        // Exact Naat title outranks the weaker Songs hit,
        // so its group (and the voice top hit) comes first.
        val groups = searchCarSongGroups(songs, "dil")
        assertEquals(ContentCategory.NAAT, groups[0].category)
        assertEquals(2L, searchCarSongs(songs, "dil")[0].id)
    }

    @Test fun carSearchResultsLabelledWithSection() {
        val service = source("playback/PlaybackService.kt")
        assertTrue(service.contains("sectionLabel = ContentCategory"))
        val mapper = source("playback/MediaItemMapper.kt")
        assertTrue(mapper.contains(".setSubtitle("))
        assertTrue(mapper.contains("sectionLabel"))
    }

    // ---- Enh4: queue Remove announcement + Undo ----

    @Test fun queueRemoveUndoRestoresSameIndexOccurrence() {
        // Duplicate id 9 twice upcoming; remove the second
        // occurrence (index 3), undo returns it to index 3.
        val queue = listOf(1L, 9L, 2L, 9L, 3L)
        val snapshot = QueueRemoveUndoPolicy.snapshot(
            queueIds = queue, currentIndex = 0, removedIndex = 3,
        )!!
        assertEquals(9L, snapshot.removedSongId)
        assertEquals(listOf(1L, 9L, 2L, 3L), snapshot.idsAfterRemoval)
        assertEquals(3, snapshot.remainingUpcoming)
        assertEquals(queue, QueueRemoveUndoPolicy.idsAfterUndo(snapshot))
        assertTrue(
            QueueRemoveUndoPolicy.canUndo(
                snapshot,
                liveMediaItemCount = 4,
                liveIds = snapshot.idsAfterRemoval,
                shownQueueIds = snapshot.idsAfterRemoval,
                liveCurrentIndex = 0,
            ),
        )
    }

    @Test fun queueRemoveUndoRefusedAfterQueueChanges() {
        val snapshot = QueueRemoveUndoPolicy.snapshot(
            queueIds = listOf(1L, 2L, 3L),
            currentIndex = 0, removedIndex = 1,
        )!!
        // Playback advanced: slot no longer upcoming.
        assertFalse(
            QueueRemoveUndoPolicy.canUndo(
                snapshot, 2, listOf(1L, 3L), listOf(1L, 3L), 1,
            ),
        )
        // Another edit happened since the removal.
        assertFalse(
            QueueRemoveUndoPolicy.canUndo(
                snapshot, 3, listOf(1L, 3L, 4L),
                listOf(1L, 3L, 4L), 0,
            ),
        )
        // Playing/history rows never snapshot for removal.
        assertNull(
            QueueRemoveUndoPolicy.snapshot(
                listOf(1L, 2L), currentIndex = 1, removedIndex = 1,
            ),
        )
        assertNull(
            QueueRemoveUndoPolicy.snapshot(
                listOf(1L, 2L), currentIndex = 1, removedIndex = 0,
            ),
        )
    }

    @Test fun queueRemoveAnnouncementAndUndoWired() {
        val screen = source("ui/NowPlayingScreen.kt")
        assertTrue(screen.contains("queue_removed_announcement"))
        assertTrue(screen.contains("queue_remove_undo"))
        assertTrue(screen.contains("LiveRegionMode.Polite"))
        assertTrue(screen.contains("onRestoreQueueItem"))
        val controller = source("playback/PlayerController.kt")
        assertTrue(controller.contains("fun restoreQueueItem"))
        assertTrue(controller.contains("QueueRemoveUndoPolicy.canUndo"))
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        for (name in listOf(
            "queue_removed_announcement",
            "queue_remove_undo",
            "queue_remove_undo_named",
            "queue_restored_announcement",
        )) {
            assertTrue(en.contains("name=\"$name\""))
            assertTrue(ur.contains("name=\"$name\""))
        }
        assertTrue(ur.contains("واپس لائیں"))
    }

    // ---- Enh5: widget Previous truth + compact ----

    @Test fun widgetPreviousTruthAndCompactPolicy() {
        assertTrue(NowPlayingWidgetPolicy.previousIsRestart(false))
        assertFalse(NowPlayingWidgetPolicy.previousIsRestart(true))
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(250))
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(300))
        // v4.48 Enh3 widened compact through the former
        // 301-355dp title-sliver band.
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(301))
        assertTrue(NowPlayingWidgetPolicy.isCompactWidth(355))
        assertFalse(NowPlayingWidgetPolicy.isCompactWidth(356))
        assertFalse(NowPlayingWidgetPolicy.isCompactWidth(0))
        assertFalse(NowPlayingWidgetPolicy.summaryHasArtist(""))
        assertFalse(NowPlayingWidgetPolicy.summaryHasArtist("  "))
        assertTrue(NowPlayingWidgetPolicy.summaryHasArtist("Atif"))
    }

    @Test fun widgetProviderRestartBlankArtistCompact() {
        val provider = source("widget/NowPlayingWidgetProvider.kt")
        assertTrue(provider.contains("ic_widget_restart"))
        assertTrue(provider.contains("widget_restart_track"))
        assertTrue(provider.contains("v445c_widget_summary_playing_no_artist_a11y"))
        assertTrue(provider.contains("widget_now_playing_compact"))
        assertTrue(provider.contains("onAppWidgetOptionsChanged"))
        assertTrue(provider.contains("state.hasPrevious"))
        val compact = res("layout/widget_now_playing_compact.xml")
        // Same ids, artwork dropped, 48dp controls kept.
        for (id in listOf(
            "widget_root", "widget_title", "widget_artist",
            "widget_category", "widget_previous",
            "widget_play", "widget_pause", "widget_next",
        )) {
            assertTrue(compact.contains("@+id/$id"))
        }
        assertTrue(compact.contains("android:visibility=\"gone\""))
        val en = res("values/strings.xml")
        val ur = res("values-ur/strings.xml")
        for (name in listOf(
            "widget_restart_track",
            "widget_summary_no_artist_a11y",
        )) {
            assertTrue(en.contains("name=\"$name\""))
            assertTrue(ur.contains("name=\"$name\""))
        }
        assertTrue(ur.contains("دوبارہ شروع کریں"))
    }

    @Test fun enUrStringParityForSliceC() {
        fun names(xml: String): Set<String> =
            Regex("<string name=\"([^\"]+)\"")
                .findAll(xml).map { it.groupValues[1] }.toSet()
        val en = names(res("values/strings.xml"))
        val ur = names(res("values-ur/strings.xml"))
        for (name in listOf(
            "category_unknown",
            "queue_removed_announcement",
            "queue_remove_undo",
            "queue_remove_undo_named",
            "queue_restored_announcement",
            "widget_restart_track",
            "widget_summary_no_artist_a11y",
        )) {
            assertTrue(name in en)
            assertTrue(name in ur)
        }
    }
}

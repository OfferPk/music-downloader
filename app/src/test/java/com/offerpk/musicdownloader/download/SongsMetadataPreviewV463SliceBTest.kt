package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.MetadataError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.63 slice B: pre-download metadata preview store.
 * The library editor (v2.69) already covered post-download
 * edits; these pin the new pre-download rules — exact
 * section isolation, blank album stays null (never
 * invented), expiry, and strict decode.
 */
class SongsMetadataPreviewV463SliceBTest {

    private val now = 1_800_000_000_000L

    private fun edit(
        section: ContentCategory = ContentCategory.SONGS,
        title: String = "Clean Title",
        artist: String = "Real Artist",
        album: String = "",
        videoId: String = "abc123XYZ09",
        at: Long = now,
    ) = SongsMetadataPreview.validate(
        videoId, section, title, artist, album, at,
    ).first!!

    @Test
    fun validateNormalizesAndBlankAlbumStaysNull() {
        val e = edit(title = "  Clean   Title ", album = "   ")
        assertEquals("Clean Title", e.title)
        assertNull(e.album)
        val withAlbum = edit(album = " My  Album ")
        assertEquals("My Album", withAlbum.album)
    }

    @Test
    fun blankTitleOrArtistIsRefusedWithEditorErrors() {
        val (noTitle, v1) = SongsMetadataPreview.validate(
            "abc123XYZ09", ContentCategory.SONGS,
            " ", "Artist", "", now,
        )
        assertNull(noTitle)
        assertTrue(MetadataError.TITLE_BLANK in v1.errors)
        val (noArtist, v2) = SongsMetadataPreview.validate(
            "abc123XYZ09", ContentCategory.SONGS,
            "Title", "", "", now,
        )
        assertNull(noArtist)
        assertTrue(MetadataError.ARTIST_BLANK in v2.errors)
    }

    @Test
    fun storeRoundTripsFreeTextSafely() {
        val tricky = edit(
            title = "A|B %100\nNew",
            artist = "X|Y",
            album = "P%Q",
        )
        val raw = SongsMetadataPreview.upsert("", tricky, now)
        assertEquals(
            tricky,
            SongsMetadataPreview.lookup(
                raw, tricky.videoId, ContentCategory.SONGS, now,
            ),
        )
        // One entry, one line: separators in text cannot
        // smuggle a second entry.
        assertEquals(1, SongsMetadataPreview.decode(raw).size)
    }

    @Test
    fun sectionIsolationExactOnly() {
        val raw = SongsMetadataPreview.upsert("", edit(), now)
        assertNull(
            SongsMetadataPreview.lookup(
                raw, "abc123XYZ09", ContentCategory.NAAT, now,
            ),
        )
        assertNull(
            SongsMetadataPreview.lookup(
                raw, "abc123XYZ09", ContentCategory.QAWWALI, now,
            ),
        )
        assertNull(
            SongsMetadataPreview.lookup(
                raw, "otherVideo1", ContentCategory.SONGS, now,
            ),
        )
    }

    @Test
    fun sameVideoTwoSectionsKeepSeparateEdits() {
        var raw = SongsMetadataPreview.upsert(
            "", edit(title = "Songs Copy"), now,
        )
        raw = SongsMetadataPreview.upsert(
            raw,
            edit(
                section = ContentCategory.NAAT,
                title = "Naat Copy",
            ),
            now,
        )
        assertEquals(
            "Songs Copy",
            SongsMetadataPreview.lookup(
                raw, "abc123XYZ09", ContentCategory.SONGS, now,
            )?.title,
        )
        assertEquals(
            "Naat Copy",
            SongsMetadataPreview.lookup(
                raw, "abc123XYZ09", ContentCategory.NAAT, now,
            )?.title,
        )
        // Consuming the Songs line leaves the Naat line.
        val after = SongsMetadataPreview.remove(
            raw, "abc123XYZ09", ContentCategory.SONGS,
        )
        assertNull(
            SongsMetadataPreview.lookup(
                after, "abc123XYZ09", ContentCategory.SONGS, now,
            ),
        )
        assertEquals(
            "Naat Copy",
            SongsMetadataPreview.lookup(
                after, "abc123XYZ09", ContentCategory.NAAT, now,
            )?.title,
        )
    }

    @Test
    fun newestConfirmationForSamePairWins() {
        var raw = SongsMetadataPreview.upsert(
            "", edit(title = "First"), now,
        )
        raw = SongsMetadataPreview.upsert(
            raw, edit(title = "Second", at = now + 1000), now + 1000,
        )
        assertEquals(1, SongsMetadataPreview.decode(raw).size)
        assertEquals(
            "Second",
            SongsMetadataPreview.lookup(
                raw, "abc123XYZ09", ContentCategory.SONGS, now + 1000,
            )?.title,
        )
    }

    @Test
    fun expiredEditNeverAppliesAndIsPrunedOnUpsert() {
        val old = edit(at = now - SongsMetadataPreview.MAX_AGE_MS - 1)
        val raw = SongsMetadataPreview.encode(listOf(old))
        assertNull(
            SongsMetadataPreview.lookup(
                raw, old.videoId, ContentCategory.SONGS, now,
            ),
        )
        val pruned = SongsMetadataPreview.upsert(
            raw, edit(videoId = "zzz999YYY88"), now,
        )
        assertEquals(1, SongsMetadataPreview.decode(pruned).size)
        // Still inside the window: applies.
        val fresh = edit(at = now - SongsMetadataPreview.MAX_AGE_MS + 1)
        assertEquals(
            fresh,
            SongsMetadataPreview.lookup(
                SongsMetadataPreview.encode(listOf(fresh)),
                fresh.videoId, ContentCategory.SONGS, now,
            ),
        )
    }

    @Test
    fun corruptLinesAreDroppedNeverGuessedAsSongs() {
        val raw = listOf(
            "abc123XYZ09|BOGUS|$now|Title|Artist|",
            "abc123XYZ09|SONGS|notanumber|Title|Artist|",
            "abc123XYZ09|SONGS|$now||Artist|",
            "abc123XYZ09|SONGS|$now|Title|Artist|%ZZ",
            "too|few|parts",
            "",
        ).joinToString("\n")
        assertTrue(SongsMetadataPreview.decode(raw).isEmpty())
        assertNull(
            SongsMetadataPreview.lookup(
                raw, "abc123XYZ09", ContentCategory.SONGS, now,
            ),
        )
    }

    @Test
    fun storeStaysBoundedOldestFirstOut() {
        var raw = ""
        repeat(SongsMetadataPreview.MAX_ENTRIES + 5) { i ->
            raw = SongsMetadataPreview.upsert(
                raw,
                edit(videoId = "vid%08d".format(i), at = now + i),
                now + i,
            )
        }
        val entries = SongsMetadataPreview.decode(raw)
        assertEquals(SongsMetadataPreview.MAX_ENTRIES, entries.size)
        assertEquals("vid00000005", entries.first().videoId)
    }
}

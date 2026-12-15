package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.MetadataCleaner
import org.junit.Assert.assertEquals
import org.junit.Test

class MetadataCleanerTest {

    @Test
    fun stripsClutter() {
        assertEquals(
            "Song Name - Artist",
            MetadataCleaner.cleanTitle("Song Name - Artist [Official Video]"),
        )
        assertEquals(
            "Song Name",
            MetadataCleaner.cleanTitle("Song Name (Official Audio) [HD]"),
        )
        assertEquals(
            "Song Name",
            MetadataCleaner.cleanTitle("  Song   Name  [Lyrics] "),
        )
    }

    @Test
    fun keepsRealTitle() {
        assertEquals(
            "Live at Wembley (1992)",
            MetadataCleaner.cleanTitle("Live at Wembley (1992)"),
        )
        assertEquals("[Official Video]", MetadataCleaner.cleanTitle("[Official Video]"))
    }

    @Test
    fun artistAndFileStem() {
        assertEquals("Unknown artist", MetadataCleaner.cleanArtist(null))
        assertEquals("Unknown artist", MetadataCleaner.cleanArtist("  "))
        assertEquals("Arijit Singh", MetadataCleaner.cleanArtist(" Arijit  Singh "))
        assertEquals("Song Name", MetadataCleaner.safeFileStem("Song: Name? [HD]"))
    }

    @Test
    fun albumFallback() {
        assertEquals("Driving Mix", MetadataCleaner.albumFor("YouTube", "Driving Mix"))
        assertEquals("YouTube", MetadataCleaner.albumFor("YouTube", null))
        assertEquals("Instagram", MetadataCleaner.albumFor("Instagram", "  "))
    }
}

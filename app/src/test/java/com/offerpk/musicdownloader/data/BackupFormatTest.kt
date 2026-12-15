package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupFormatTest {
    @Test fun roundTrip() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 123L,
            songs = listOf(BackupSong("abc", "Title", "Artist", true)),
            libraries = listOf(BackupLibrary("Favs", listOf("abc"))),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(data.songs, parsed.songs)
        assertEquals(data.libraries, parsed.libraries)
    }
}

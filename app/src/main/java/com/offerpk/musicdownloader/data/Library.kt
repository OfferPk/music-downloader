package com.offerpk.musicdownloader.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A custom library (playlist) the user names themselves — e.g. "Driving",
 * "Favourites 2", "Morning". A library only groups songs; deleting it
 * never deletes songs or files.
 */
@Entity(tableName = "libraries")
data class Library(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /**
     * App-private custom playlist cover copy (v2.63), or null to
     * use the member-song cover collage.
     */
    val customArtworkPath: String? = null,
)

/** Which songs belong to which library. Deleting a song or a library
 * removes only its rows here (CASCADE) — never the other side. */
@Entity(
    tableName = "library_songs",
    primaryKeys = ["libraryId", "songId"],
    foreignKeys = [
        ForeignKey(
            entity = Library::class,
            parentColumns = ["id"],
            childColumns = ["libraryId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Song::class,
            parentColumns = ["id"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("libraryId"), Index("songId")],
)
data class LibrarySong(
    val libraryId: Long,
    val songId: Long,
    val addedAt: Long = System.currentTimeMillis(),
    /** Playlist order; lower plays first. Backfilled from addedAt. */
    val sortOrder: Long = System.currentTimeMillis(),
)

/** A library plus how many songs it holds, for the library cards. */
data class LibraryWithCount(
    @Embedded val library: Library,
    val songCount: Int,
    /** Sum of the member songs' durations, seconds (0 when empty). */
    val totalDurationSec: Long = 0L,
    /**
     * Up to four member thumbnail paths joined by the unit-separator
     * character (\u001F), in playlist order, for the card cover
     * collage. Null when no member has artwork. A separator that
     * cannot appear in a file path keeps the split unambiguous.
     */
    val coverPaths: String? = null,
)

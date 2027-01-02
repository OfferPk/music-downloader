package com.offerpk.musicdownloader.podcast

import android.content.SharedPreferences
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.BackupSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.58 slice A: podcast episode notes timeline.
 * Policy/codec/seek-guard/backup-exclusion pins.
 * Notes are phone-only: never backup, never Gemini.
 */
class PodcastNotesV458Test {

    private fun note(
        id: String = "n1-60000",
        videoId: String = "abcDEF123_-",
        positionMs: Long = 60_000L,
        title: String = "Aham baat",
        note: String = "Yeh hissa dobara sunna hai",
        createdAt: Long = 1_000L,
        updatedAt: Long = 1_000L,
    ) = PodcastNote(
        id, videoId, positionMs, title, note,
        createdAt, updatedAt,
    )

    @Test
    fun `sanitize clamps and reuses bookmark limits`() {
        val clean = PodcastNotePolicy.sanitized(
            note(
                positionMs = 999_999L,
                title = "  Aham\n\nbaat  " + "x".repeat(200),
                note = "line1\nline2" + "y".repeat(900),
            ),
            durationMs = 120_000L,
        )!!
        assertEquals(120_000L, clean.positionMs)
        assertTrue(clean.title.length <= 80)
        assertTrue(clean.note.length <= 500)
        assertTrue(clean.note.contains("\n"))
        // Unknown duration only floors at zero.
        assertEquals(
            0L,
            PodcastNotePolicy.clampPosition(-5L, 0L),
        )
        assertEquals(
            5_000L,
            PodcastNotePolicy.clampPosition(5_000L, 0L),
        )
    }

    @Test
    fun `empty note and bad episode are refused`() {
        assertNull(
            PodcastNotePolicy.sanitized(
                note(title = " ", note = ""), 0L,
            ),
        )
        assertNull(
            PodcastNotePolicy.sanitized(
                note(videoId = "bad id!"), 0L,
            ),
        )
        val (_, emptyResult) = PodcastNotePolicy.add(
            emptyList(), note(title = "", note = " "), 0L,
        )
        assertEquals(
            PodcastNoteWriteResult.EMPTY, emptyResult,
        )
        val (_, badResult) = PodcastNotePolicy.add(
            emptyList(), note(videoId = "../etc"), 0L,
        )
        assertEquals(
            PodcastNoteWriteResult.INVALID_EPISODE, badResult,
        )
    }

    @Test
    fun `add sorts timeline and count is notes only`() {
        var notes = emptyList<PodcastNote>()
        listOf(
            note(id = "n3", positionMs = 180_000L, title = "C"),
            note(id = "n1", positionMs = 30_000L, title = "A"),
            note(id = "n2", positionMs = 90_000L, title = "B"),
        ).forEach { candidate ->
            val (updated, result) = PodcastNotePolicy.add(
                notes, candidate, 0L,
            )
            assertEquals(PodcastNoteWriteResult.SAVED, result)
            notes = updated
        }
        assertEquals(
            listOf(30_000L, 90_000L, 180_000L),
            notes.map { it.positionMs },
        )
        assertEquals(3, PodcastNotePolicy.noteCount(notes))
    }

    @Test
    fun `duplicate double tap and cap are refused cleanly`() {
        val first = note()
        val (afterFirst, _) = PodcastNotePolicy.add(
            emptyList(), first, 0L,
        )
        // Same title+note within the duplicate window.
        val (afterDup, dupResult) = PodcastNotePolicy.add(
            afterFirst,
            note(id = "n2", positionMs = 60_500L),
            0L,
        )
        assertEquals(
            PodcastNoteWriteResult.DUPLICATE, dupResult,
        )
        assertEquals(1, afterDup.size)
        // Same moment, different writing: allowed.
        val (_, otherResult) = PodcastNotePolicy.add(
            afterFirst,
            note(
                id = "n3", positionMs = 60_500L,
                title = "Doosri baat", note = "alag",
            ),
            0L,
        )
        assertEquals(PodcastNoteWriteResult.SAVED, otherResult)
        // Cap 200 per episode.
        val full = (1..PodcastNotePolicy.MAX_PER_EPISODE)
            .map {
                note(
                    id = "n$it",
                    positionMs = it * 10_000L,
                    title = "T$it", note = "N$it",
                )
            }
        assertEquals(200, PodcastNotePolicy.MAX_PER_EPISODE)
        val (afterCap, capResult) = PodcastNotePolicy.add(
            full,
            note(id = "extra", positionMs = 9_999_999L),
            0L,
        )
        assertEquals(
            PodcastNoteWriteResult.CAP_REACHED, capResult,
        )
        assertEquals(200, afterCap.size)
    }

    @Test
    fun `edit keeps episode and created, delete only note`() {
        val original = note()
        val other = note(
            id = "n9", positionMs = 10_000L, title = "Pehla",
        )
        val existing = listOf(other, original)
        val (edited, editResult) = PodcastNotePolicy.edit(
            existing, original.id, 75_000L,
            "Naya unwan", "Naya note", 0L, nowMs = 5_000L,
        )
        assertEquals(PodcastNoteWriteResult.SAVED, editResult)
        val changed = edited.first { it.id == original.id }
        assertEquals(original.videoId, changed.videoId)
        assertEquals(original.createdAt, changed.createdAt)
        assertEquals(5_000L, changed.updatedAt)
        assertEquals(75_000L, changed.positionMs)
        // Editing into a duplicate of another note: refused.
        val (_, dupResult) = PodcastNotePolicy.edit(
            existing, original.id, other.positionMs,
            other.title, other.note, 0L, nowMs = 6_000L,
        )
        assertEquals(
            PodcastNoteWriteResult.DUPLICATE, dupResult,
        )
        // Deleted while editing: not found, nothing changes.
        val (_, goneResult) = PodcastNotePolicy.edit(
            existing, "missing", 0L, "x", "y", 0L, 6_000L,
        )
        assertEquals(
            PodcastNoteWriteResult.NOT_FOUND, goneResult,
        )
        val (afterDelete, deleteResult) =
            PodcastNotePolicy.delete(existing, original.id)
        assertEquals(
            PodcastNoteWriteResult.SAVED, deleteResult,
        )
        assertEquals(listOf(other.id), afterDelete.map { it.id })
    }

    @Test
    fun `seek guard matrix`() {
        val id = "abcDEF123_-"
        // Same episode sounding: seek only.
        assertEquals(
            PodcastNoteTapAction.SEEK_ONLY,
            PodcastNotePolicy.tapAction(id, id, true),
        )
        // Same episode paused: seek and play.
        assertEquals(
            PodcastNoteTapAction.SEEK_AND_PLAY,
            PodcastNotePolicy.tapAction(id, id, false),
        )
        // Another episode sounding: play this one from
        // the note — never seek inside the other episode.
        assertEquals(
            PodcastNoteTapAction.PLAY_FROM_NOTE,
            PodcastNotePolicy.tapAction(
                id, "otherVideo1", true,
            ),
        )
        // Nothing loaded: play from the note.
        assertEquals(
            PodcastNoteTapAction.PLAY_FROM_NOTE,
            PodcastNotePolicy.tapAction(id, null, false),
        )
        // No usable identity: unavailable, plain message.
        assertEquals(
            PodcastNoteTapAction.UNAVAILABLE,
            PodcastNotePolicy.tapAction("bad id", id, true),
        )
        assertEquals(
            PodcastNoteTapAction.UNAVAILABLE,
            PodcastNotePolicy.tapAction(null, id, true),
        )
    }

    @Test
    fun `codec round trip keeps urdu tabs and newlines`() {
        val notes = listOf(
            note(
                title = "اہم بات خاص",
                note = "پہلی سطر\nدوسری سطر 100%",
            ),
            note(
                id = "n2", positionMs = 5_000L,
                title = "", note = "sirf note",
            ),
        )
        val decoded = PodcastNotesCodec.decode(
            PodcastNotesCodec.encode(notes),
            "abcDEF123_-",
        )
        assertEquals(
            PodcastNotePolicy.sorted(notes), decoded,
        )
    }

    @Test
    fun `codec hostile save is cleaned never adopted`() {
        val good = PodcastNotesCodec.encode(listOf(note()))
        val foreign = PodcastNotesCodec.encode(
            listOf(note(id = "fx", videoId = "otherVideo1")),
        )
        val hostile = listOf(
            good,
            foreign,
            "garbage line without fields",
            good, // exact duplicate row
            "nX\tabcDEF123_-\t-500\t\t\t-1\t-1", // empty note
        ).joinToString("\n")
        val decoded = PodcastNotesCodec.decode(
            hostile, "abcDEF123_-",
        )
        assertEquals(1, decoded.size)
        assertEquals("n1-60000", decoded.single().id)
        assertTrue(
            PodcastNotesCodec.decode(null, "abcDEF123_-")
                .isEmpty(),
        )
        assertTrue(
            PodcastNotesCodec.decode(good, "bad id").isEmpty(),
        )
    }

    @Test
    fun `store isolates episodes and drops empty key`() {
        val prefs = FakePrefs()
        val store = PodcastNotesStore(prefs)
        val (added, result) = store.add(
            "abcDEF123_-", 60_000L, "Aham", "note text",
            durationMs = 0L, nowMs = 1_000L,
        )
        assertEquals(PodcastNoteWriteResult.SAVED, result)
        assertEquals(1, added.size)
        // Another episode sees none of it.
        assertTrue(store.notesFor("otherVideo1").isEmpty())
        assertEquals(
            1, store.notesFor("abcDEF123_-").size,
        )
        // Double-tap add is a duplicate, not a second note.
        val (_, dup) = store.add(
            "abcDEF123_-", 60_200L, "Aham", "note text",
            durationMs = 0L, nowMs = 1_100L,
        )
        assertEquals(PodcastNoteWriteResult.DUPLICATE, dup)
        // Deleting the last note removes the stored key.
        val (afterDelete, deleteResult) = store.delete(
            "abcDEF123_-", added.single().id,
        )
        assertEquals(
            PodcastNoteWriteResult.SAVED, deleteResult,
        )
        assertTrue(afterDelete.isEmpty())
        assertFalse(
            prefs.map.containsKey(
                PodcastNotesStore.keyFor("abcDEF123_-"),
            ),
        )
    }

    @Test
    fun `backup export json never carries podcast notes`() {
        // A note exists on the phone (its own store)...
        val store = PodcastNotesStore(FakePrefs())
        store.add(
            "abcDEF123_-", 60_000L,
            "KHUFIA-UNWAN-458", "KHUFIA-NOTE-458-text",
            durationMs = 0L, nowMs = 1_000L,
        )
        // ...and a full backup export is built exactly as
        // the export path builds it. Note title, note text
        // and any podcast-note key must be absent.
        val json = BackupFormat.toJson(
            BackupData(
                version = BackupFormat.VERSION,
                exportedAt = 1_700_000_000_000L,
                songs = listOf(
                    BackupSong(
                        videoId = "abc123",
                        title = "Song One",
                        uploader = "Artist",
                        isFavourite = true,
                        category = "SONGS",
                    ),
                ),
                libraries = listOf(
                    BackupLibrary(
                        "Favourites", listOf("abc123"),
                    ),
                ),
                settings = BackupSettings(
                    aiDailySongsEnabled = true,
                ),
            ),
        )
        assertFalse(json.contains("KHUFIA-UNWAN-458"))
        assertFalse(json.contains("KHUFIA-NOTE-458"))
        assertFalse(
            json.contains("podcastNote", ignoreCase = true),
        )
        assertFalse(
            json.contains("podcast_notes", ignoreCase = true),
        )
        // Structural pin: BackupData has no notes field at
        // all, so no future export wiring can smuggle one
        // in without this test noticing the new field.
        val fieldNames = BackupData::class.java
            .declaredFields.map { it.name.lowercase() }
        assertTrue(
            fieldNames.none {
                it.contains("podcastnote") ||
                    it.contains("episodenote")
            },
        )
    }

    /** Minimal in-memory SharedPreferences for the store. */
    private class FakePrefs : SharedPreferences {
        val map = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = map.toMap()
        override fun getString(
            key: String, defValue: String?,
        ): String? = map[key] as? String ?: defValue
        override fun getStringSet(
            key: String, defValues: Set<String>?,
        ): Set<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int =
            map[key] as? Int ?: defValue
        override fun getLong(
            key: String, defValue: Long,
        ): Long = map[key] as? Long ?: defValue
        override fun getFloat(
            key: String, defValue: Float,
        ): Float = map[key] as? Float ?: defValue
        override fun getBoolean(
            key: String, defValue: Boolean,
        ): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean =
            map.containsKey(key)
        override fun edit(): SharedPreferences.Editor =
            FakeEditor()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences
                .OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences
                .OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class FakeEditor :
            SharedPreferences.Editor {
            private val pending =
                mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(
                key: String, value: String?,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putStringSet(
                key: String, values: Set<String>?,
            ): SharedPreferences.Editor =
                apply { pending[key] = values }
            override fun putInt(
                key: String, value: Int,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putLong(
                key: String, value: Long,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putFloat(
                key: String, value: Float,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun putBoolean(
                key: String, value: Boolean,
            ): SharedPreferences.Editor =
                apply { pending[key] = value }
            override fun remove(
                key: String,
            ): SharedPreferences.Editor =
                apply { removals += key }
            override fun clear(): SharedPreferences.Editor =
                apply { clearAll = true }
            override fun commit(): Boolean {
                applyChanges()
                return true
            }
            override fun apply() = applyChanges()

            private fun applyChanges() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }
}

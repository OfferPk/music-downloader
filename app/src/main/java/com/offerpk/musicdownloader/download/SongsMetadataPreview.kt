package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.MetadataDraft
import com.offerpk.musicdownloader.data.MetadataEditor
import com.offerpk.musicdownloader.data.MetadataValidation

/**
 * Pre-download metadata preview for song downloads (v4.63
 * slice B).
 *
 * Duplicate audit first: the library metadata editor
 * (v2.69, MetadataEditorDialog + MetadataTagWriter) edits a
 * track only AFTER it lands in the library, and the playlist
 * batch preview (v4.59) picks tracks, not their metadata.
 * Nothing showed title / artist / album / cover / section
 * before a single-song download or let the user correct them
 * first, so a messy upload title landed as-is and had to be
 * fixed afterwards. This is that missing step, and only
 * that: it reuses the editor's validation and never invents
 * a value the source did not report (album starts blank
 * because search results carry no album; blank stays null).
 *
 * The edited values ride in their own small persisted store
 * keyed by videoId + exact section, NOT in the queue job's
 * opaque options string: that string is job identity across
 * queue / held / failed storage, and packing free text into
 * it would risk splitting one job into two. The section in
 * the key is the isolation rule — an edit saved for Songs
 * can never apply to a Naat or Qawwali copy of the same
 * video, and the section the user picked in the preview is
 * the section the download is submitted with.
 *
 * Pure logic only; the dialog, ViewModel and engine do the
 * work. Zero deletion: a consumed or expired entry only
 * drops its own line from this store, never a file or row.
 */
object SongsMetadataPreview {

    /** One user-confirmed edit, ready to apply at finish. */
    data class EditedMetadata(
        val videoId: String,
        val section: ContentCategory,
        val title: String,
        val artist: String,
        /** Null when the user left it blank — never guessed. */
        val album: String?,
        val savedAtMs: Long,
    )

    /**
     * An edit is for the download the user just confirmed.
     * If that job is held, fails and is retried days later
     * the edit still belongs to it; after this window a
     * forgotten line must not silently rename a fresh,
     * unrelated download of the same video.
     */
    const val MAX_AGE_MS: Long = 30L * 24 * 60 * 60 * 1000

    /** Keep the store bounded; oldest lines fall off first. */
    const val MAX_ENTRIES: Int = 100

    /**
     * Validate the preview fields with the library editor's
     * own rules (title/artist required, album optional,
     * length + control-character guards). Returns the edit
     * to save, or null with the editor's errors untouched.
     */
    fun validate(
        videoId: String,
        section: ContentCategory,
        title: String,
        artist: String,
        album: String,
        nowMs: Long,
    ): Pair<EditedMetadata?, MetadataValidation> {
        val validation = MetadataEditor.validate(
            MetadataDraft(title = title, artist = artist, album = album),
        )
        val clean = validation.metadata ?: return null to validation
        if (videoId.isBlank()) return null to validation
        return EditedMetadata(
            videoId = videoId.trim(),
            section = section,
            title = clean.title,
            artist = clean.artist,
            album = clean.album,
            savedAtMs = nowMs,
        ) to validation
    }

    // ---- Persisted store: one line per edit ----
    // videoId|SECTION|savedAtMs|title|artist|album, free text
    // percent-escaped so a title can never break the line
    // format or smuggle a second entry.

    private fun escape(raw: String): String = buildString {
        for (ch in raw) {
            when (ch) {
                '%' -> append("%25")
                '|' -> append("%7C")
                '\n' -> append("%0A")
                '\r' -> append("%0D")
                else -> append(ch)
            }
        }
    }

    private fun unescape(raw: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%') {
                if (i + 2 >= raw.length) return null
                when (raw.substring(i + 1, i + 3)) {
                    "25" -> out.append('%')
                    "7C" -> out.append('|')
                    "0A" -> out.append('\n')
                    "0D" -> out.append('\r')
                    else -> return null
                }
                i += 3
            } else {
                out.append(raw[i])
                i++
            }
        }
        return out.toString()
    }

    fun encode(entries: List<EditedMetadata>): String =
        entries.joinToString("\n") { e ->
            listOf(
                escape(e.videoId),
                e.section.name,
                e.savedAtMs.toString(),
                escape(e.title),
                escape(e.artist),
                escape(e.album ?: ""),
            ).joinToString("|")
        }

    /** Strict decode: a malformed line is dropped, never guessed. */
    fun decode(raw: String?): List<EditedMetadata> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val p = line.split("|")
            if (p.size != 6) return@mapNotNull null
            val videoId = unescape(p[0])?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            // Strict section: an unknown name is corrupt, and
            // must never read as Songs (category isolation).
            val section = ContentCategory.parseStrict(p[1])
                ?: return@mapNotNull null
            val savedAt = p[2].toLongOrNull()
                ?: return@mapNotNull null
            val title = unescape(p[3])?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val artist = unescape(p[4])?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val album = unescape(p[5]) ?: return@mapNotNull null
            EditedMetadata(
                videoId = videoId,
                section = section,
                title = title,
                artist = artist,
                album = album.ifBlank { null },
                savedAtMs = savedAt,
            )
        }.toList()
    }

    /**
     * Save [edit] into the store text: the same videoId +
     * section line is replaced (the newest confirmation
     * wins), other sections of the same video keep their own
     * lines, expired lines are pruned, and the store stays
     * bounded with the oldest lines falling off first.
     */
    fun upsert(
        raw: String?,
        edit: EditedMetadata,
        nowMs: Long,
    ): String {
        val kept = decode(raw).filter {
            !isExpired(it, nowMs) &&
                !(it.videoId == edit.videoId && it.section == edit.section)
        }
        return encode((kept + edit).takeLast(MAX_ENTRIES))
    }

    fun isExpired(edit: EditedMetadata, nowMs: Long): Boolean =
        nowMs - edit.savedAtMs > MAX_AGE_MS ||
            edit.savedAtMs > nowMs + MAX_AGE_MS

    /**
     * The edit that may apply to a finished download: exact
     * videoId AND exact section, still inside its window.
     * Anything else is null and the source metadata stands.
     */
    fun lookup(
        raw: String?,
        videoId: String,
        section: ContentCategory,
        nowMs: Long,
    ): EditedMetadata? = decode(raw).lastOrNull {
        it.videoId == videoId && it.section == section &&
            !isExpired(it, nowMs)
    }

    /** Drop only the consumed line; every other line stays. */
    fun remove(
        raw: String?,
        videoId: String,
        section: ContentCategory,
    ): String = encode(
        decode(raw).filterNot {
            it.videoId == videoId && it.section == section
        },
    )
}

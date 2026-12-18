package com.offerpk.musicdownloader.data

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * ID3 tag reader/writer for mp3 files (v2.69 metadata editor).
 *
 * Why hand-rolled instead of a tagging library: the safety
 * contract is narrow and must be provable in unit tests —
 * replace only the ID3v2 tag region, copy the audio segment
 * byte-for-byte, preserve unknown frames (cover art APIC
 * included), and leave the original file completely untouched
 * on any failure. A general library rewrites files its own way
 * and cannot promise that.
 *
 * Write protocol (the original is never opened for writing):
 * 1. Parse the existing ID3v2.3/v2.4 tag (or none). Layouts we
 *    cannot reproduce exactly — unsynchronisation, extended
 *    header, footer, v2.2, malformed frame sizes — abort with
 *    [TagWriteOutcome.FAILED] instead of guessing.
 * 2. Build the new tag: TIT2/TPE1/TALB/TYER/TCON from the edit
 *    (cleared fields drop their frame; the stale TDRC date is
 *    dropped too so it cannot contradict TYER), every other
 *    frame carried over with its payload unchanged.
 * 3. Write tag + exact audio bytes to a temp file in the same
 *    folder, fsync, then verify the temp file's audio segment
 *    hashes identically to the original's audio segment.
 * 4. Rename the temp file over the original (same folder, same
 *    name — the file name and category folder never change).
 *    Any failure before the rename deletes the temp file and
 *    the original stays exactly as it was; the caller then
 *    keeps the old database values (see MetadataConsistency).
 *
 * Non-mp3 files are never opened here: the caller treats them
 * as library-only edits after preview + confirmation, because
 * rewriting m4a atoms would shift the audio data offsets.
 */
object MetadataTagWriter {

    private val EDITED_FRAMES = setOf("TIT2", "TPE1", "TALB", "TYER", "TCON", "TDRC")

    /** Cap on a tag we are willing to parse (cover art included). */
    private const val MAX_TAG_BYTES = 64 * 1024 * 1024

    private data class RawFrame(
        val id: String,
        val flags: Int,
        val payload: ByteArray,
    )

    private data class ParsedTag(
        /** Offset where the audio segment starts. */
        val audioOffset: Long,
        val frames: List<RawFrame>,
    )

    /**
     * Read the editable text frames of an mp3, or null when the
     * file has no readable ID3v2.3/v2.4 tag. Used to pre-fill
     * album/year/genre the library row does not know yet (the
     * download embedded them), so saving an edit can never erase
     * a tag value the user was never shown.
     */
    fun readMp3Metadata(file: File): TrackMetadata? {
        val parsed = runCatching { parse(file) }.getOrNull() ?: return null
        fun text(id: String): String? = parsed.frames
            .firstOrNull { it.id == id }
            ?.let { decodeText(it.payload) }
            ?.let { MetadataEditor.normalizeText(it) }
            ?.ifEmpty { null }
        val year = (text("TYER") ?: text("TDRC"))
            ?.take(4)?.toIntOrNull()
            ?.takeIf { it in MetadataEditor.MIN_YEAR..MetadataEditor.MAX_YEAR }
        val title = text("TIT2")
        val artist = text("TPE1")
        if (title == null && artist == null && text("TALB") == null &&
            year == null && text("TCON") == null
        ) {
            return null
        }
        return TrackMetadata(
            title = title ?: "",
            artist = artist ?: "",
            album = text("TALB"),
            year = year,
            genre = text("TCON"),
        )
    }

    /**
     * Write [metadata] into [file]'s ID3 tag. Returns WRITTEN,
     * FILE_MISSING, UNSUPPORTED_FORMAT (not .mp3) or FAILED
     * (original untouched). Never renames, never deletes audio.
     */
    fun writeMp3Metadata(file: File, metadata: TrackMetadata): TagWriteOutcome {
        if (!MetadataConsistency.tagWriteSupported(file.name)) {
            return TagWriteOutcome.UNSUPPORTED_FORMAT
        }
        if (!file.isFile || file.length() == 0L) {
            return TagWriteOutcome.FILE_MISSING
        }
        val parent = file.parentFile ?: return TagWriteOutcome.FAILED
        val parsed = try {
            parse(file)
        } catch (_: Exception) {
            return TagWriteOutcome.FAILED
        }
        val audioOffset = parsed?.audioOffset ?: 0L
        if (audioOffset < 0L || audioOffset >= file.length()) {
            return TagWriteOutcome.FAILED
        }
        // A tagless file must at least start with an MPEG frame
        // sync; otherwise this is not really an mp3 and prepending
        // a tag could corrupt something else.
        if (parsed == null && !startsWithFrameSync(file)) {
            return TagWriteOutcome.FAILED
        }
        val newTag = buildTag(parsed?.frames.orEmpty(), metadata)
        var temp: File? = null
        return try {
            temp = File.createTempFile(".metadata-", ".tmp", parent)
            val originalAudioHash = copyWithHash(file, audioOffset, temp, newTag)
            val tempAudioHash = hashSegment(temp, newTag.size.toLong())
            if (originalAudioHash == null || tempAudioHash == null ||
                !originalAudioHash.contentEquals(tempAudioHash) ||
                temp.length() != newTag.size + (file.length() - audioOffset)
            ) {
                temp.delete()
                return TagWriteOutcome.FAILED
            }
            if (!temp.renameTo(file)) {
                temp.delete()
                return TagWriteOutcome.FAILED
            }
            TagWriteOutcome.WRITTEN
        } catch (_: Exception) {
            temp?.delete()
            TagWriteOutcome.FAILED
        }
    }

    /**
     * Parse the ID3v2 header + frames. Returns null for a file
     * with no ID3 tag; throws on a tag layout we refuse to
     * rewrite (v2.2, unsync/extended-header/footer flags,
     * malformed sizes) so the caller aborts with the original
     * untouched instead of producing a subtly wrong file.
     */
    private fun parse(file: File): ParsedTag? {
        FileInputStream(file).use { input ->
            val header = ByteArray(10)
            val read = readFully(input, header)
            if (read < 10 || header[0] != 'I'.code.toByte() ||
                header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()
            ) {
                return null
            }
            val major = header[3].toInt() and 0xFF
            val flags = header[5].toInt() and 0xFF
            require(major == 3 || major == 4) { "unsupported ID3 version" }
            // Unsynchronisation (0x80), extended header (0x40) and
            // footer (0x10, v2.4) change how bytes map to frames;
            // refuse rather than risk corrupting cover art/audio.
            require(flags and 0xF0 == 0) { "unsupported ID3 flags" }
            val tagSize = synchsafe(header, 6)
            require(tagSize in 0..MAX_TAG_BYTES) { "tag too large" }
            require(10L + tagSize <= file.length()) { "tag past end of file" }
            val body = ByteArray(tagSize)
            require(readFully(input, body) == tagSize) { "short tag" }
            val frames = mutableListOf<RawFrame>()
            var pos = 0
            while (pos + 10 <= body.size) {
                if (body[pos] == 0.toByte()) break // padding
                val id = String(body, pos, 4, Charsets.US_ASCII)
                require(id.all { it in 'A'..'Z' || it in '0'..'9' }) {
                    "bad frame id"
                }
                val size = if (major == 4) {
                    synchsafe(body, pos + 4)
                } else {
                    bigEndian(body, pos + 4)
                }
                require(size >= 0 && pos + 10 + size <= body.size) {
                    "frame past end of tag"
                }
                val frameFlags = ((body[pos + 8].toInt() and 0xFF) shl 8) or
                    (body[pos + 9].toInt() and 0xFF)
                frames += RawFrame(
                    id,
                    frameFlags,
                    body.copyOfRange(pos + 10, pos + 10 + size),
                )
                pos += 10 + size
            }
            return ParsedTag(audioOffset = 10L + tagSize, frames = frames)
        }
    }

    /** New ID3v2.3 tag: edited frames first, unknown frames kept. */
    private fun buildTag(
        existing: List<RawFrame>,
        metadata: TrackMetadata,
    ): ByteArray {
        val frames = mutableListOf<RawFrame>()
        frames += textFrame("TIT2", metadata.title)
        frames += textFrame("TPE1", metadata.artist)
        metadata.album?.let { frames += textFrame("TALB", it) }
        metadata.year?.let { frames += textFrame("TYER", it.toString()) }
        metadata.genre?.let { frames += textFrame("TCON", it) }
        frames += existing.filter { it.id !in EDITED_FRAMES }

        var bodySize = 0
        for (frame in frames) bodySize += 10 + frame.payload.size
        val out = ByteArray(10 + bodySize)
        out[0] = 'I'.code.toByte()
        out[1] = 'D'.code.toByte()
        out[2] = '3'.code.toByte()
        out[3] = 3 // v2.3: plain frame sizes, TYER year frame
        out[4] = 0
        out[5] = 0
        writeSynchsafe(out, 6, bodySize)
        var pos = 10
        for (frame in frames) {
            frame.id.toByteArray(Charsets.US_ASCII).copyInto(out, pos)
            writeBigEndian(out, pos + 4, frame.payload.size)
            out[pos + 8] = (frame.flags shr 8).toByte()
            out[pos + 9] = frame.flags.toByte()
            frame.payload.copyInto(out, pos + 10)
            pos += 10 + frame.payload.size
        }
        return out
    }

    /**
     * Text frame payload: encoding byte 1 (UTF-16 with BOM),
     * which every player reads and which carries Urdu text
     * exactly. No terminator needed for a single value.
     */
    private fun textFrame(id: String, value: String): RawFrame {
        val text = value.toByteArray(Charsets.UTF_16) // includes BOM
        return RawFrame(id, 0, byteArrayOf(1) + text)
    }

    private fun decodeText(payload: ByteArray): String? {
        if (payload.isEmpty()) return null
        val charset = when (payload[0].toInt() and 0xFF) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> return null
        }
        return String(payload, 1, payload.size - 1, charset)
            .trim('\u0000', ' ')
            .substringBefore('\u0000')
            .ifEmpty { null }
    }

    private fun startsWithFrameSync(file: File): Boolean =
        runCatching {
            FileInputStream(file).use { input ->
                val first = input.read()
                val second = input.read()
                first == 0xFF && (second and 0xE0) == 0xE0
            }
        }.getOrDefault(false)

    /**
     * Write [prefix] then the file's bytes from [offset] into
     * [temp], fsync, and return the SHA-256 of the copied audio
     * segment (null on any short read/write).
     */
    private fun copyWithHash(
        source: File,
        offset: Long,
        temp: File,
        prefix: ByteArray,
    ): ByteArray? {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(source).use { input ->
            var skipped = 0L
            while (skipped < offset) {
                val n = input.skip(offset - skipped)
                if (n <= 0L) return null
                skipped += n
            }
            FileOutputStream(temp).use { output ->
                output.write(prefix)
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
                output.flush()
                output.fd.sync()
            }
        }
        return digest.digest()
    }

    private fun hashSegment(file: File, offset: Long): ByteArray? =
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                var skipped = 0L
                while (skipped < offset) {
                    val n = input.skip(offset - skipped)
                    if (n <= 0L) return null
                    skipped += n
                }
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            digest.digest()
        }.getOrNull()

    private fun readFully(input: FileInputStream, into: ByteArray): Int {
        var total = 0
        while (total < into.size) {
            val n = input.read(into, total, into.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun synchsafe(bytes: ByteArray, offset: Int): Int {
        var value = 0
        for (i in 0 until 4) {
            val b = bytes[offset + i].toInt() and 0xFF
            require(b and 0x80 == 0) { "not synchsafe" }
            value = (value shl 7) or b
        }
        return value
    }

    private fun bigEndian(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun writeSynchsafe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = ((value shr 21) and 0x7F).toByte()
        out[offset + 1] = ((value shr 14) and 0x7F).toByte()
        out[offset + 2] = ((value shr 7) and 0x7F).toByte()
        out[offset + 3] = (value and 0x7F).toByte()
    }

    private fun writeBigEndian(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value shr 24).toByte()
        out[offset + 1] = (value shr 16).toByte()
        out[offset + 2] = (value shr 8).toByte()
        out[offset + 3] = value.toByte()
    }
}

package com.offerpk.musicdownloader.data

import java.io.InputStream

/**
 * Bounded text read (v3.75): a picked backup file or a radio
 * directory response is read with a hard byte cap, so a huge
 * or hostile stream can never fill memory before the size
 * check that used to run only after readText(). Past the cap
 * the read stops and reports too-large; the whole stream is
 * never held. Nothing is deleted or written.
 */
object BoundedTextReader {

    class TooLargeException(val maxBytes: Long) :
        Exception("File is too large (over $maxBytes bytes)")

    /**
     * Read [input] as UTF-8 text, at most [maxBytes] bytes.
     * @throws TooLargeException when the stream is longer.
     */
    fun read(input: InputStream, maxBytes: Long): String {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw TooLargeException(maxBytes)
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    class DeadlineException :
        Exception("Read deadline exceeded")

    /**
     * Deadline-aware read (v4.32): same byte cap, plus
     * an overall wall deadline checked between reads so
     * a slow-drip stream cannot hold the caller past
     * [deadlineMs] (epoch ms). Callers cap the socket
     * read timeout by the remaining time too.
     */
    fun read(
        input: InputStream,
        maxBytes: Long,
        deadlineMs: Long,
    ): String {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0L
        while (true) {
            if (System.currentTimeMillis() > deadlineMs) {
                throw DeadlineException()
            }
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw TooLargeException(maxBytes)
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /** Byte length without copying the text again. */
    fun utf8Length(text: String): Long {
        var bytes = 0L
        for (ch in text) {
            bytes += when {
                ch.code < 0x80 -> 1L
                ch.code < 0x800 -> 2L
                ch.isHighSurrogate() || ch.isLowSurrogate() -> 2L
                else -> 3L
            }
        }
        return bytes
    }
}

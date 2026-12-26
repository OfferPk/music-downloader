package com.offerpk.musicdownloader.ai

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import java.util.Base64
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.65 surgical fixes, Chief's phone bugs:
 * 1. Gemini key "Key works" on Test but "Key could not be
 *    saved" on Save — Android Keystore rejects a caller-
 *    supplied IV (randomized encryption is required), while
 *    the JVM software key in the old test accepted it.
 * 2. AI-downloaded songs had no AI tag in the main Library.
 */
class AiTagKeySaveV365Test {

    @Test
    fun `key encrypt lets cipher generate iv and round trips`() {
        val key = KeyGenerator.getInstance("AES")
            .apply { init(256) }.generateKey()
        val first = GeminiKeyCrypto.encrypt(key, "test-key-value")
        val second = GeminiKeyCrypto.encrypt(key, "test-key-value")
        // Cipher-generated IV: stored first, 12 bytes, and a
        // fresh IV every save (same key text never stores the
        // same ciphertext twice).
        val iv = Base64.getDecoder().decode(first.split(":")[0])
        assertEquals(12, iv.size)
        assertNotEquals(first, second)
        assertFalse(first.contains("test-key-value"))
        assertEquals(
            "test-key-value",
            GeminiKeyCrypto.decrypt(key, first),
        )
        assertEquals(
            "test-key-value",
            GeminiKeyCrypto.decrypt(key, second),
        )
        assertNull(GeminiKeyCrypto.decrypt(key, first + "x"))
    }

    private fun entry(
        id: String,
        category: ContentCategory = ContentCategory.SONGS,
        status: AiSongStatus = AiSongStatus.DOWNLOADED,
    ) = AiSongEntry(
        videoId = id,
        title = "Title $id",
        artist = "Artist A",
        category = category,
        day = "2026-12-26",
        status = status,
    )

    private fun song(id: String, category: String = "SONGS") = Song(
        id = id.hashCode().toLong(),
        videoId = id,
        title = "Title $id",
        uploader = "Artist A",
        durationSec = 240,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        category = category,
    )

    @Test
    fun `ai tag covers landed queued and removed never failed`() {
        val keys = AiTagPolicy.taggedKeys(
            listOf(
                entry("landed"),
                entry("queued", status = AiSongStatus.QUEUED),
                entry("removed", status = AiSongStatus.REMOVED),
                entry("failed", status = AiSongStatus.FAILED),
            ),
        )
        assertTrue(AiTagPolicy.isAiDownload(song("landed"), keys))
        // Already on the phone before the next run marks it.
        assertTrue(AiTagPolicy.isAiDownload(song("queued"), keys))
        // Removed from the AI section was still AI-downloaded.
        assertTrue(AiTagPolicy.isAiDownload(song("removed"), keys))
        // Never downloaded: a later manual copy stays untagged.
        assertFalse(AiTagPolicy.isAiDownload(song("failed"), keys))
        assertFalse(AiTagPolicy.isAiDownload(song("manual"), keys))
    }

    @Test
    fun `ai tag never crosses category`() {
        val keys = AiTagPolicy.taggedKeys(
            listOf(
                entry("same-id", ContentCategory.NAAT),
                entry("qawwali-id", ContentCategory.QAWWALI),
            ),
        )
        assertTrue(
            AiTagPolicy.isAiDownload(song("same-id", "NAAT"), keys),
        )
        assertFalse(
            AiTagPolicy.isAiDownload(song("same-id", "SONGS"), keys),
        )
        assertFalse(
            AiTagPolicy.isAiDownload(
                song("qawwali-id", "SONGS"), keys,
            ),
        )
    }
}

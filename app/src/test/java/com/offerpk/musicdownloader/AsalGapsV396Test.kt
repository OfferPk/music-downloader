package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupLibrary
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.ui.TrimPublishPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV396Test {

    @Test fun secretScrubHeaderShapes() {
        val cases = listOf(
            "x-goog-api-key: abc123secretvalue",
            "X-API-Key=abc123secretvalue",
            "\"x-auth-token\": \"abc123secretvalue\"",
            "\"authorization\": \"abc123secretvalue\"",
            "Cookie2: abc123secretvalue",
            "Set-Cookie2: abc123secretvalue",
            "Private-Token: abc123secretvalue",
            "Basic YWJjMTIzc2VjcmV0dmFsdWU=",
        )
        cases.forEach { raw ->
            val out = SecretScrub.scrub(raw)
            assertFalse(raw, out.contains("abc123secretvalue"))
            assertFalse(raw, out.contains("YWJjMTIz"))
        }
        assertEquals(
            "ERROR: network unreachable",
            SecretScrub.scrub("ERROR: network unreachable"),
        )
    }

    @Test fun trimPublishVerdicts() {
        assertTrue(TrimPublishPolicy.copyComplete(100L, 100L))
        assertFalse(TrimPublishPolicy.copyComplete(99L, 100L))
        assertFalse(TrimPublishPolicy.copyComplete(null, 100L))
        assertTrue(TrimPublishPolicy.unpendComplete(1))
        assertFalse(TrimPublishPolicy.unpendComplete(0))
    }

    @Test fun aiRecordBoundsAndMergeClamp() {
        val event = AiRecordEvent.fromJson(
            JSONObject()
                .put("videoId", "x".repeat(300))
                .put("fullPlays", Int.MAX_VALUE)
                .put("skips", -5)
                .put("updatedAtMs", -9L),
        )!!
        assertEquals(128, event.videoId.length)
        assertEquals(10_000, event.fullPlays)
        assertEquals(0, event.skips)
        assertEquals(0L, event.updatedAtMs)
        val merged = AiRecordPolicy.mergeEvents(
            AiRecordEvent("v", fullPlays = 9_999, skips = 9_999),
            AiRecordEvent("v", fullPlays = 9_999, skips = 9_999),
            ContentCategory.SONGS,
        )
        assertEquals(10_000, merged.fullPlays)
        assertEquals(10_000, merged.skips)
    }

    @Test fun backupIntegrityStatus() {
        val data = BackupData(
            version = BackupFormat.VERSION, exportedAt = 1L,
            songs = listOf(BackupSong("abc", "T", "A", true)),
            libraries = listOf(BackupLibrary("Favs", listOf("abc"))),
        )
        val json = BackupFormat.toJson(data)
        assertTrue(BackupFormat.parse(json).integrityVerified)
        val legacy = JSONObject(json)
            .also { it.remove("integritySha256") }.toString()
        assertFalse(BackupFormat.parse(legacy).integrityVerified)
    }
}

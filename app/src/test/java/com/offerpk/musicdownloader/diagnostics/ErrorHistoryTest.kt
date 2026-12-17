package com.offerpk.musicdownloader.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorHistoryTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun historyIsCappedNewestFirst() {
        var entries = emptyList<ErrorHistoryEntry>()
        for (i in 1..30) {
            entries = ErrorHistoryLogic.add(
                entries, "youtube", "Error $i", null, now + i,
            )
        }
        assertEquals(ErrorHistoryLogic.MAX_ENTRIES, entries.size)
        assertEquals("Error 30", entries.first().message)
        assertEquals("Error 11", entries.last().message)
    }

    @Test
    fun repeatsMergeIntoCountWithLatestTime() {
        var entries = ErrorHistoryLogic.add(
            emptyList(), "tiktok", "Network failed", "timeout", now,
        )
        entries = ErrorHistoryLogic.add(
            entries, "youtube", "Other failure", null, now + 1_000,
        )
        entries = ErrorHistoryLogic.add(
            entries, "tiktok", "Network failed", "timeout", now + 2_000,
        )
        assertEquals(2, entries.size)
        assertEquals("Network failed", entries.first().message)
        assertEquals(2, entries.first().count)
        assertEquals(now + 2_000, entries.first().timestampMs)
    }

    @Test
    fun privateTextIsScrubbedBeforeStorage() {
        val secret = "ghp_" + "A".repeat(24)
        val entries = ErrorHistoryLogic.add(
            emptyList(),
            owner = "someone@example.com",
            message = "Failed https://youtu.be/abc123 token=$secret",
            details = "ERROR /storage/emulated/0/Music/private song.mp3 " +
                "mail me@example.com call +92 300 1234567",
            nowMs = now,
        )
        assertEquals(1, entries.size)
        val stored = ErrorHistoryLogic.encode(entries)
        assertFalse(stored.contains("youtu.be"))
        assertFalse(stored.contains(secret))
        assertFalse(stored.contains("/storage/emulated"))
        assertFalse(stored.contains("private song"))
        assertFalse(stored.contains("example.com"))
        assertFalse(stored.contains("1234567"))
        assertEquals("other", entries.first().owner)
        assertTrue(stored.contains("[link removed]"))
        assertTrue(stored.contains("[path removed]"))
    }

    @Test
    fun expiredEntriesDropAndFutureTimeClamps() {
        val old = ErrorHistoryEntry(
            now - 31 * day, "youtube", "Too old",
        )
        val boundary = ErrorHistoryEntry(
            now - ErrorHistoryLogic.RETENTION_MS, "youtube", "Boundary",
        )
        val future = ErrorHistoryEntry(
            now + 7 * day, "youtube", "Clock jumped",
        )
        val pruned = ErrorHistoryLogic.prune(
            listOf(old, boundary, future), now,
        )
        assertEquals(
            listOf("Clock jumped", "Boundary"),
            pruned.map { it.message },
        )
        assertEquals(now, pruned.first().timestampMs)
    }

    @Test
    fun decodeResanitizesAndDropsMalformedLines() {
        val secret = "Bearer " + "B".repeat(24)
        val tampered = listOf(
            "not-a-line",
            "abc\t1\tyoutube\tBad timestamp\t",
            "${now}\t1\tyoutube\tSee https://example.com/x $secret\t" +
                "/data/user/0/app/private.mp3",
            "${now - 40 * day}\t1\tyoutube\tExpired\t",
            "${now}\t0\tstranger\tOdd failure\t",
        ).joinToString("\n")
        val decoded = ErrorHistoryLogic.decode(tampered, now)
        assertEquals(2, decoded.size)
        val joined = decoded.joinToString(" ") {
            "${it.owner} ${it.message} ${it.details}"
        }
        assertFalse(joined.contains("example.com"))
        assertFalse(joined.contains("B".repeat(24)))
        assertFalse(joined.contains("/data/user"))
        assertFalse(joined.contains("private.mp3"))
        assertTrue(decoded.any { it.owner == "other" })
        // A stored count of 0 is clamped back to a sane value.
        assertTrue(decoded.all { it.count >= 1 })
    }

    @Test
    fun encodeDecodeRoundTripsAndBlankErrorsAreDropped() {
        var entries = ErrorHistoryLogic.add(
            emptyList(), "facebook", "Download failed", "HTTP 403", now,
        )
        entries = ErrorHistoryLogic.add(
            entries, "facebook", "   ", null, now + 1,
        )
        assertEquals(1, entries.size)
        val decoded = ErrorHistoryLogic.decode(
            ErrorHistoryLogic.encode(entries), now + 1,
        )
        assertEquals(entries, decoded)
        assertTrue(ErrorHistoryLogic.decode(null, now).isEmpty())
        assertTrue(ErrorHistoryLogic.decode("", now).isEmpty())
        assertTrue(ErrorHistoryLogic.decode("\n\n", now).isEmpty())
    }

    @Test
    fun reportCarriesHistoryTimeAndRepeatCount() {
        val cleaned = DiagnosticsReport.cleanErrors(
            listOf(
                DiagnosticsReport.ErrorEntry(
                    "youtube", "Network failed", null, now, 2,
                ),
                DiagnosticsReport.ErrorEntry(
                    "youtube", "Network failed", null, now + 60_000, 3,
                ),
            ),
        )
        assertEquals(1, cleaned.size)
        assertEquals(5, cleaned.first().count)
        assertEquals(now + 60_000, cleaned.first().timestampMs)
        assertTrue(
            DiagnosticsReport.formatErrorTime(now)
                .matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")),
        )
        assertEquals("", DiagnosticsReport.formatErrorTime(0L))
    }
}

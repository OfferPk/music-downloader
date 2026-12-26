package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.79 asal gaps: stream boundary, stale queue, car, fingerprint. */
class AsalGapsV379Test {

    @Test fun externalAddBehindStreamRefused() {
        val known = setOf(1L, 2L)
        assertFalse(
            ExternalAddPolicy.mayAddBehind(
                listOf("podcast:abc"), known,
            ),
        )
        assertFalse(
            ExternalAddPolicy.mayAddBehind(
                listOf("radio:x"), known,
            ),
        )
        assertFalse(
            ExternalAddPolicy.mayAddBehind(
                listOf("preview:y"), known,
            ),
        )
        assertFalse(
            ExternalAddPolicy.mayAddBehind(
                listOf("99"), known,
            ),
        )
        assertTrue(
            ExternalAddPolicy.mayAddBehind(emptyList(), known),
        )
        assertTrue(
            ExternalAddPolicy.mayAddBehind(
                listOf("1", "2"), known,
            ),
        )
    }

    @Test fun insertClearJumpStaleGuard() {
        val shown = listOf(10L, 11L, 12L)
        val live = listOf<Long?>(10L, 11L, 12L)
        assertTrue(
            QueueEditGuardPolicy.canInsert(
                3, live, shown, 1, 1,
            ),
        )
        assertFalse(
            QueueEditGuardPolicy.canInsert(
                3, live, shown, 2, 1,
            ),
        )
        assertFalse(
            QueueEditGuardPolicy.canInsert(
                3, listOf(10L, 99L, 12L), shown, 1, 1,
            ),
        )
        assertTrue(
            QueueEditGuardPolicy.canClearUpcoming(
                3, live, shown, 1, 1,
            ),
        )
        assertFalse(
            QueueEditGuardPolicy.canClearUpcoming(
                3, live, shown, 2, 2,
            ),
        )
        assertFalse(
            QueueEditGuardPolicy.canClearUpcoming(
                3, live, shown, 2, 1,
            ),
        )
        assertTrue(
            QueueEditGuardPolicy.canJump(3, live, shown, 2),
        )
        assertFalse(
            QueueEditGuardPolicy.canJump(
                3, listOf(10L, null, 12L), shown, 2,
            ),
        )
        assertFalse(
            QueueEditGuardPolicy.canJump(3, live, shown, 3),
        )
    }

    @Test fun chosenCarLaunchMatch() {
        // Chosen car, name without car hint: address matches.
        assertTrue(
            carLaunchMatches(
                "AA:BB", "My Head Unit", "aa:bb",
                "My Head Unit", nameLooksCar = false,
            ),
        )
        // Another car-like device: refused.
        assertFalse(
            carLaunchMatches(
                "AA:BB", "My Head Unit", "CC:DD",
                "Toyota Car Audio", nameLooksCar = true,
            ),
        )
        // No address exposed: chosen name decides.
        assertTrue(
            carLaunchMatches(
                "AA:BB", "My Head Unit", null,
                "my head unit", nameLooksCar = false,
            ),
        )
        assertFalse(
            carLaunchMatches(
                "AA:BB", "My Head Unit", null,
                "Toyota Car Audio", nameLooksCar = true,
            ),
        )
        // No choice: old guess stands.
        assertTrue(
            carLaunchMatches(
                "", "", "CC:DD", "Car Audio", true,
            ),
        )
        assertFalse(
            carLaunchMatches(
                "", "", "CC:DD", "Earbuds", false,
            ),
        )
    }

    @Test fun fingerprintMismatchIsUnknown() {
        val file = File.createTempFile("v379", ".mp3")
        try {
            file.writeBytes(ByteArray(100))
            val base = Song(
                id = 1, videoId = "v", title = "t",
                uploader = "u", durationSec = 10,
                filePath = file.absolutePath,
                thumbnailPath = null,
                djFileSize = file.length(),
                djFileModifiedAt = file.lastModified(),
            )
            assertTrue(DjFingerprint.matches(base))
            assertFalse(
                DjFingerprint.matches(
                    base.copy(djFileSize = 999L),
                ),
            )
            assertFalse(
                DjFingerprint.matches(
                    base.copy(
                        filePath = file.absolutePath + ".gone",
                    ),
                ),
            )
            // Legacy row without fingerprint: old reading.
            assertTrue(
                DjFingerprint.matches(
                    base.copy(
                        djFileSize = null,
                        djFileModifiedAt = null,
                    ),
                ),
            )
            // Reference import: never penalised.
            assertTrue(
                DjFingerprint.matches(
                    base.copy(
                        filePath = "content://media/1",
                    ),
                ),
            )
        } finally {
            file.delete()
        }
    }
}

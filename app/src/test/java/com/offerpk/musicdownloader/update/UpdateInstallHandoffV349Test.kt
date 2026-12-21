package com.offerpk.musicdownloader.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.49: Chief's update downloaded to 100%, showed Ready and
 * the system "Installing", and the version never changed —
 * the old ACTION_VIEW handoff had no result callback, so the
 * refusal was silent. These pin the session-status mapping
 * and the persisted-attempt reconciliation that now make
 * every outcome visible with its real reason.
 */
class UpdateInstallHandoffV349Test {

    @Test fun successStatusIsSuccess() {
        assertEquals(
            UpdateLogic.InstallStatusKind.SUCCESS,
            UpdateLogic.installStatusKind(0),
        )
    }

    @Test fun pendingUserActionNeedsConfirmation() {
        assertEquals(
            UpdateLogic.InstallStatusKind.NEEDS_CONFIRMATION,
            UpdateLogic.installStatusKind(-1),
        )
    }

    @Test fun abortedIsCancelledNotSuccess() {
        assertEquals(
            UpdateLogic.InstallStatusKind.CANCELLED,
            UpdateLogic.installStatusKind(3),
        )
    }

    @Test fun blockedStorageConflictIncompatibleInvalid() {
        assertEquals(
            UpdateLogic.InstallStatusKind.BLOCKED,
            UpdateLogic.installStatusKind(2),
        )
        assertEquals(
            UpdateLogic.InstallStatusKind.STORAGE,
            UpdateLogic.installStatusKind(6),
        )
        assertEquals(
            UpdateLogic.InstallStatusKind.CONFLICT,
            UpdateLogic.installStatusKind(5),
        )
        assertEquals(
            UpdateLogic.InstallStatusKind.INCOMPATIBLE,
            UpdateLogic.installStatusKind(7),
        )
        assertEquals(
            UpdateLogic.InstallStatusKind.INVALID,
            UpdateLogic.installStatusKind(4),
        )
    }

    @Test fun genericAndUnknownStatusesArePlainFailure() {
        assertEquals(
            UpdateLogic.InstallStatusKind.FAILED,
            UpdateLogic.installStatusKind(1),
        )
        assertEquals(
            UpdateLogic.InstallStatusKind.FAILED,
            UpdateLogic.installStatusKind(99),
        )
        assertEquals(
            UpdateLogic.InstallStatusKind.FAILED,
            UpdateLogic.installStatusKind(-42),
        )
    }

    @Test fun noAttemptMeansNothingToReconcile() {
        assertEquals(
            UpdateLogic.InstallAttemptAction.NONE,
            UpdateLogic.installAttemptAction(151L, -1L),
        )
        assertEquals(
            UpdateLogic.InstallAttemptAction.NONE,
            UpdateLogic.installAttemptAction(151L, 0L),
        )
    }

    @Test fun versionReachedAttemptMeansLanded() {
        assertEquals(
            UpdateLogic.InstallAttemptAction.LANDED,
            UpdateLogic.installAttemptAction(152L, 152L),
        )
        assertEquals(
            UpdateLogic.InstallAttemptAction.LANDED,
            UpdateLogic.installAttemptAction(160L, 152L),
        )
    }

    @Test fun stillOldVersionMeansNotCompleted() {
        // Chief's exact case: attempt 151, still on 149/150.
        assertEquals(
            UpdateLogic.InstallAttemptAction.NOT_COMPLETED,
            UpdateLogic.installAttemptAction(149L, 151L),
        )
        assertEquals(
            UpdateLogic.InstallAttemptAction.NOT_COMPLETED,
            UpdateLogic.installAttemptAction(151L, 152L),
        )
    }

    @Test fun systemMessageKeptVerbatimOneLine() {
        assertEquals(
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures differ",
            UpdateLogic.cleanInstallMessage(
                "INSTALL_FAILED_UPDATE_INCOMPATIBLE: " +
                    "signatures differ\nsecond line ignored",
            ),
        )
    }

    @Test fun blankAndNullMessagesBecomeEmpty() {
        assertEquals("", UpdateLogic.cleanInstallMessage(null))
        assertEquals("", UpdateLogic.cleanInstallMessage(""))
        assertEquals(
            "",
            UpdateLogic.cleanInstallMessage("  \n  "),
        )
    }

    @Test fun controlCharactersStrippedAndCapped() {
        val cleaned = UpdateLogic.cleanInstallMessage(
            "bad\u0000msg\u0007" + "x".repeat(500),
        )
        assertTrue(cleaned.startsWith("badmsg"))
        assertEquals(200, cleaned.length)
    }

    @Test fun firstNonBlankLineWins() {
        assertEquals(
            "real reason",
            UpdateLogic.cleanInstallMessage(
                "\n\n  real reason  \n",
            ),
        )
    }
}

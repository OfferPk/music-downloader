package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R1 save-saboot (v3.52): one shared save-folder policy for
 * YouTube, Facebook and TikTok, so a fix can never again
 * land on one engine and leave the same false
 * "storage full" error alive on the other two.
 */
class SaveFolderPolicyTest {

    @Test fun externalWritableChoosesExternal() {
        assertEquals(
            SaveFolderPolicy.SaveDirKind.EXTERNAL,
            SaveFolderPolicy.chooseKind(
                externalWritable = true,
                internalWritable = true,
            ),
        )
    }

    @Test fun externalNullChoosesInternal() {
        assertEquals(
            SaveFolderPolicy.SaveDirKind.INTERNAL,
            SaveFolderPolicy.chooseKind(
                externalWritable = null,
                internalWritable = true,
            ),
        )
    }

    @Test fun externalUnwritableInternalWritableChoosesInternal() {
        assertEquals(
            SaveFolderPolicy.SaveDirKind.INTERNAL,
            SaveFolderPolicy.chooseKind(
                externalWritable = false,
                internalWritable = true,
            ),
        )
    }

    @Test fun bothUnwritableKeepsExternalWithHonestKind() {
        assertEquals(
            SaveFolderPolicy.SaveDirKind.EXTERNAL,
            SaveFolderPolicy.chooseKind(
                externalWritable = false,
                internalWritable = false,
            ),
        )
        // No external folder at all: internal is the only
        // honest answer, never a silent relative path.
        assertEquals(
            SaveFolderPolicy.SaveDirKind.INTERNAL,
            SaveFolderPolicy.chooseKind(
                externalWritable = null,
                internalWritable = false,
            ),
        )
    }

    @Test fun rescueWhenExternalAndInternalFreeEnough() {
        assertTrue(
            SaveFolderPolicy.rescueDecision(
                currentKind =
                    SaveFolderPolicy.SaveDirKind.EXTERNAL,
                internalWritable = true,
                internalFreeBytes =
                    SaveFolderPolicy.MIN_FREE_BYTES,
                rescueTried = false,
            ),
        )
    }

    @Test fun noRescueWhenAlreadyInternal() {
        assertFalse(
            SaveFolderPolicy.rescueDecision(
                currentKind =
                    SaveFolderPolicy.SaveDirKind.INTERNAL,
                internalWritable = true,
                internalFreeBytes =
                    SaveFolderPolicy.MIN_FREE_BYTES * 4,
                rescueTried = false,
            ),
        )
    }

    @Test fun noRescueWhenInternalFreeBelowFloor() {
        // STORAGE stays true: rescuing into a folder that
        // is itself below the floor only fails again.
        assertFalse(
            SaveFolderPolicy.rescueDecision(
                currentKind =
                    SaveFolderPolicy.SaveDirKind.EXTERNAL,
                internalWritable = true,
                internalFreeBytes =
                    SaveFolderPolicy.MIN_FREE_BYTES - 1,
                rescueTried = false,
            ),
        )
        // Unmeasurable free space earns no guessed rescue.
        assertFalse(
            SaveFolderPolicy.rescueDecision(
                currentKind =
                    SaveFolderPolicy.SaveDirKind.EXTERNAL,
                internalWritable = true,
                internalFreeBytes = -1L,
                rescueTried = false,
            ),
        )
        assertFalse(
            SaveFolderPolicy.rescueDecision(
                currentKind =
                    SaveFolderPolicy.SaveDirKind.EXTERNAL,
                internalWritable = false,
                internalFreeBytes =
                    SaveFolderPolicy.MIN_FREE_BYTES * 4,
                rescueTried = false,
            ),
        )
    }

    @Test fun rescueOnlyOnceAcrossKinds() {
        for (kind in SaveFolderPolicy.SaveDirKind.entries) {
            assertFalse(
                SaveFolderPolicy.rescueDecision(
                    currentKind = kind,
                    internalWritable = true,
                    internalFreeBytes =
                        SaveFolderPolicy.MIN_FREE_BYTES * 4,
                    rescueTried = true,
                ),
            )
        }
        // The error-kind half: only STORAGE/SAVE_PATH, once.
        assertTrue(
            shouldRescueSaveFolder(
                DownloadErrorKind.SAVE_PATH,
                rescueTried = false,
                hasRescueDir = true,
            ),
        )
        assertFalse(
            shouldRescueSaveFolder(
                DownloadErrorKind.NETWORK,
                rescueTried = false,
                hasRescueDir = true,
            ),
        )
    }

    @Test fun evidenceLineExactFormatNoPathFreeUnknown() {
        val line = SaveFolderPolicy.evidenceLine(
            appVersion = "3.52",
            engine = "facebook",
            kind = SaveFolderPolicy.SaveDirKind.INTERNAL,
            freeBytes = 1234L * 1024L * 1024L,
            rescueUsed = true,
            category = ContentCategory.NAAT,
        )
        assertEquals(
            "app=3.52 engine=facebook saveDir=internal " +
                "freeMB=1234 rescue=1 cat=NAAT",
            line,
        )
        val unknown = SaveFolderPolicy.evidenceLine(
            appVersion = "3.52",
            engine = "tiktok",
            kind = SaveFolderPolicy.SaveDirKind.EXTERNAL,
            freeBytes = -1L,
            rescueUsed = false,
            category = null,
        )
        assertEquals(
            "app=3.52 engine=tiktok saveDir=external " +
                "freeMB=unknown rescue=0 cat=none",
            unknown,
        )
        assertFalse(line.contains("/"))
        assertFalse(line.contains("http"))
        assertFalse(line.contains("cookie", ignoreCase = true))
    }

    @Test fun categoryRescueKeepsOwnSubfolder() {
        val externalBase = File("/ext/MusicDownloader/Facebook")
        val internalBase = File("/int/MusicDownloader/Facebook")
        for (category in ContentCategory.entries) {
            assertEquals(
                category.folder,
                SaveFolderPolicy.categoryDir(
                    externalBase, category,
                ).name,
            )
            // Rescue changes the base only: Naat/Qawwali
            // never mix into Songs in the internal folder.
            assertEquals(
                category.folder,
                SaveFolderPolicy.categoryDir(
                    internalBase, category,
                ).name,
            )
            assertEquals(
                internalBase.path,
                SaveFolderPolicy.categoryDir(
                    internalBase, category,
                ).parent,
            )
        }
    }

    @Test fun doneGateBlocksZeroSizeAndIntegrityFail() {
        assertNull(
            SaveFolderPolicy.doneGate(
                fileExists = true,
                fileLength = 1000L,
                integrityOk = true,
                safeMoveSizeMatch = true,
                libraryRowPresent = true,
            ),
        )
        assertEquals(
            SaveFolderPolicy.DoneBlock.MISSING,
            SaveFolderPolicy.doneGate(
                false, 1000L, true, true, true,
            ),
        )
        assertEquals(
            SaveFolderPolicy.DoneBlock.ZERO_SIZE,
            SaveFolderPolicy.doneGate(
                true, 0L, true, true, true,
            ),
        )
        assertEquals(
            SaveFolderPolicy.DoneBlock.INTEGRITY,
            SaveFolderPolicy.doneGate(
                true, 1000L, false, true, true,
            ),
        )
        assertEquals(
            SaveFolderPolicy.DoneBlock.MOVE_MISMATCH,
            SaveFolderPolicy.doneGate(
                true, 1000L, true, false, true,
            ),
        )
        assertEquals(
            SaveFolderPolicy.DoneBlock.NO_ROW,
            SaveFolderPolicy.doneGate(
                true, 1000L, true, true, false,
            ),
        )
    }
}

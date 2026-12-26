package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.JournalSnapshot
import com.offerpk.musicdownloader.data.JournalSnapshotEntry
import com.offerpk.musicdownloader.data.JournalSnapshotFileProbe
import com.offerpk.musicdownloader.data.JournalSnapshotKind
import com.offerpk.musicdownloader.data.JournalSnapshotPolicy
import com.offerpk.musicdownloader.data.JournalSnapshotState
import com.offerpk.musicdownloader.data.MoveJournalBatch
import com.offerpk.musicdownloader.data.MoveJournalEntry
import com.offerpk.musicdownloader.data.MoveJournalPolicy
import com.offerpk.musicdownloader.data.QuarantinedCopyRecord
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.CategoryCopyGuard
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.87: snapshot v2 header hash + root checksum,
 * classify changed on file mismatch, quarantine
 * provenance journal round-trip, undo verification,
 * private copy restore, and wiring guards for the
 * Bluetooth permission / export busy / banner /
 * queue-refusal fixes. No SuppressLint, no baseline.
 */
class LintMediaStoreSnapshotV387Test {

    private fun song(
        id: Long,
        category: String = "SONGS",
        path: String = "/tmp/v$id.mp3",
    ) = Song(
        id = id,
        videoId = "v$id",
        title = "Title $id",
        uploader = "Artist",
        durationSec = 240,
        filePath = path,
        thumbnailPath = null,
        category = category,
    )

    private fun entry(
        id: Long,
        hash: String = "a".repeat(64),
        size: Long = 10L,
    ) = JournalSnapshotEntry(
        songId = id,
        videoId = "v$id",
        fromCategory = ContentCategory.SONGS,
        toCategory = ContentCategory.NAAT,
        fromPath = "/tmp/v$id.mp3",
        destFolder = ContentCategory.NAAT.folder,
        sizeBytes = size,
        modifiedMs = 5L,
        headerHash = hash,
    )

    private fun snapshot(
        entries: List<JournalSnapshotEntry>,
    ) = JournalSnapshot(
        operationId = 7L,
        kind = JournalSnapshotKind.CATEGORY_MOVE,
        state = JournalSnapshotState.IN_PROGRESS,
        startedAtMs = 1L,
        completedAtMs = 0L,
        entries = entries,
    )

    @Test
    fun snapshotV2RoundTripKeepsHeaderHash() {
        val snap = snapshot(listOf(entry(1), entry(2)))
        val decoded = JournalSnapshotPolicy.decode(
            JournalSnapshotPolicy.encode(snap),
        )
        assertNotNull(decoded)
        assertEquals(snap, decoded)
        assertEquals(
            "a".repeat(64),
            decoded!!.entries[0].headerHash,
        )
    }

    @Test
    fun snapshotV1StillDecodesWithoutHash() {
        val v1 = """{"v":1,"operationId":7,""" +
            """"kind":"CATEGORY_MOVE","state":"IN_PROGRESS",""" +
            """"startedAtMs":1,"completedAtMs":0,"entries":[""" +
            """{"songId":1,"videoId":"v1","from":"SONGS",""" +
            """"to":"NAAT","fromPath":"/tmp/v1.mp3",""" +
            """"destFolder":"Naat","sizeBytes":10,""" +
            """"modifiedMs":5}]}"""
        val decoded = JournalSnapshotPolicy.decode(v1)
        assertNotNull(decoded)
        assertEquals("", decoded!!.entries[0].headerHash)
    }

    @Test
    fun snapshotChecksumTamperDecodesNull() {
        val encoded = JournalSnapshotPolicy.encode(
            snapshot(listOf(entry(1))),
        )
        val tampered = encoded.replace(
            "\"sizeBytes\":10", "\"sizeBytes\":11",
        )
        assertTrue(tampered != encoded)
        assertNull(JournalSnapshotPolicy.decode(tampered))
        assertFalse(JournalSnapshotPolicy.isValid(tampered))
    }

    @Test
    fun snapshotEntryCapDecodesNull() {
        val many = (1..JournalSnapshotPolicy.MAX_ENTRIES + 1)
            .map { entry(it.toLong()) }
        val encoded = JournalSnapshotPolicy.encode(
            snapshot(many),
        )
        assertNull(JournalSnapshotPolicy.decode(encoded))
    }

    @Test
    fun classifyProbeMismatchIsChangedNotTarget() {
        val snap = snapshot(listOf(entry(1), entry(2)))
        val current = listOf(
            song(1, "NAAT"),
            song(2, "NAAT"),
        )
        val recovery = JournalSnapshotPolicy.classify(
            snap,
            current,
            mapOf(
                1L to JournalSnapshotFileProbe(
                    exists = true,
                    sizeBytes = 10L,
                    headerHash = "a".repeat(64),
                ),
                2L to JournalSnapshotFileProbe(
                    exists = true,
                    sizeBytes = 10L,
                    headerHash = "b".repeat(64),
                ),
            ),
        )
        assertEquals(1, recovery.alreadyTarget)
        assertEquals(1, recovery.changed)
        assertEquals(2, recovery.total)
    }

    @Test
    fun classifyMissingFileProbeIsChanged() {
        val snap = snapshot(listOf(entry(1)))
        val recovery = JournalSnapshotPolicy.classify(
            snap,
            listOf(song(1, "SONGS")),
            mapOf(
                1L to JournalSnapshotFileProbe(exists = false),
            ),
        )
        assertEquals(1, recovery.changed)
        assertEquals(0, recovery.stillSource)
    }

    @Test
    fun headerHashOfReadsOnlyHeaderAndIsStable() {
        val dir = Files.createTempDirectory("v387").toFile()
        try {
            val file = File(dir, "a.mp3")
            file.writeBytes(ByteArray(200_000) { 7 })
            val hash = JournalSnapshotPolicy.headerHashOf(file)
            assertEquals(64, hash.length)
            assertEquals(
                hash,
                JournalSnapshotPolicy.headerHashOf(file),
            )
            assertEquals(
                "",
                JournalSnapshotPolicy.headerHashOf(
                    File(dir, "missing.mp3"),
                ),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun journalProvenanceRoundTripAndLegacyDecode() {
        val record = QuarantinedCopyRecord(
            kind = "MEDIASTORE",
            mediaId = 42L,
            quarantinedName = "song [v1].mp3",
            originFolder = "Music/MusicDownloader/Songs",
            quarantineFolder =
                "Music/MusicDownloader/MovedDuplicates",
            sizeBytes = 10L,
            headerHash = "c".repeat(64),
            isVideo = false,
        )
        val batch = MoveJournalBatch(
            batchId = 9L,
            atMs = 9L,
            entries = listOf(
                MoveJournalEntry(
                    songId = 1L,
                    videoId = "v1",
                    fromCategory = ContentCategory.SONGS,
                    toCategory = ContentCategory.NAAT,
                    fromPath = "/tmp/v1.mp3",
                    toPath = "/tmp/naat/v1.mp3",
                    quarantined = listOf(record),
                    headerHash = "d".repeat(64),
                    sizeBytes = 10L,
                ),
            ),
        )
        val decoded = MoveJournalPolicy.decode(
            MoveJournalPolicy.encode(listOf(batch)),
        )
        assertEquals(listOf(batch), decoded)

        val legacy = """{"v":1,"batches":[{"batchId":1,""" +
            """"atMs":1,"entries":[{"songId":1,""" +
            """"videoId":"v1","from":"SONGS","to":"NAAT",""" +
            """"fromPath":"/a","toPath":"/b"}]}]}"""
        val legacyDecoded = MoveJournalPolicy.decode(legacy)
        assertEquals(1, legacyDecoded.size)
        assertTrue(
            legacyDecoded[0].entries[0].quarantined.isEmpty(),
        )
        assertEquals(
            "",
            legacyDecoded[0].entries[0].headerHash,
        )
    }

    @Test
    fun verifyRestoredNeedsCategoryAndHashMatch() {
        val journalEntry = MoveJournalEntry(
            songId = 1L,
            videoId = "v1",
            fromCategory = ContentCategory.SONGS,
            toCategory = ContentCategory.NAAT,
            fromPath = "/tmp/v1.mp3",
            toPath = "/tmp/naat/v1.mp3",
            headerHash = "e".repeat(64),
            sizeBytes = 10L,
        )
        val goodProbe = JournalSnapshotFileProbe(
            exists = true,
            sizeBytes = 10L,
            headerHash = "e".repeat(64),
        )
        assertTrue(
            MoveJournalPolicy.verifyRestored(
                journalEntry, song(1, "SONGS"), goodProbe,
            ),
        )
        assertFalse(
            MoveJournalPolicy.verifyRestored(
                journalEntry, song(1, "NAAT"), goodProbe,
            ),
        )
        assertFalse(
            MoveJournalPolicy.verifyRestored(
                journalEntry,
                song(1, "SONGS"),
                goodProbe.copy(headerHash = "f".repeat(64)),
            ),
        )
        assertFalse(
            MoveJournalPolicy.verifyRestored(
                journalEntry,
                song(1, "SONGS"),
                JournalSnapshotFileProbe(exists = false),
            ),
        )
        // Legacy entry without hash: category alone.
        assertTrue(
            MoveJournalPolicy.verifyRestored(
                journalEntry.copy(headerHash = ""),
                song(1, "SONGS"),
                null,
            ),
        )
    }

    @Test
    fun privateQuarantineRecordAndRestoreExactCopy() {
        val root = Files.createTempDirectory("v387q").toFile()
        try {
            val songsDir = File(root, "Songs").apply { mkdirs() }
            val naatDir = File(root, "Naat").apply { mkdirs() }
            val quarantine = File(root, "MovedDuplicates")
            val stale = File(songsDir, "Title [v1].mp3")
            stale.writeBytes(ByteArray(100) { 3 })
            val (records, failed) =
                CategoryCopyGuard
                    .relocatePrivateCopiesRecorded(
                        categoryDirs = listOf(songsDir, naatDir),
                        correctDir = naatDir,
                        quarantineDir = quarantine,
                        idToken = "v1",
                        keepPath = "/elsewhere/v1.mp3",
                    )
            assertFalse(failed)
            assertEquals(1, records.size)
            assertFalse(stale.exists())
            val record = records[0]
            assertEquals("PRIVATE", record.kind)
            assertEquals(
                songsDir.absolutePath, record.originFolder,
            )
            assertTrue(
                CategoryCopyGuard.restorePrivateCopy(record),
            )
            assertTrue(
                File(songsDir, record.quarantinedName).isFile,
            )
            // Second restore: source gone, honest false,
            // nothing deleted at the origin.
            assertFalse(
                CategoryCopyGuard.restorePrivateCopy(record),
            )
            assertTrue(
                File(songsDir, record.quarantinedName).isFile,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun privatePromoteFirstGoesToCorrectFolder() {
        val root = Files.createTempDirectory("v387p").toFile()
        try {
            val songsDir = File(root, "Songs").apply { mkdirs() }
            val naatDir = File(root, "Naat").apply { mkdirs() }
            val quarantine = File(root, "MovedDuplicates")
            File(songsDir, "Title [v1].mp3")
                .writeBytes(ByteArray(50) { 1 })
            File(songsDir, "Title [v1] (1).mp3")
                .writeBytes(ByteArray(50) { 1 })
            val (records, failed) =
                CategoryCopyGuard
                    .relocatePrivateCopiesRecorded(
                        categoryDirs = listOf(songsDir, naatDir),
                        correctDir = naatDir,
                        quarantineDir = quarantine,
                        idToken = "v1",
                        keepPath = "/elsewhere/v1.mp3",
                        promoteFirstToCorrect = true,
                    )
            assertFalse(failed)
            assertEquals(2, records.size)
            assertEquals(
                naatDir.absolutePath,
                records[0].quarantineFolder,
            )
            assertEquals(
                quarantine.absolutePath,
                records[1].quarantineFolder,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    private fun source(path: String): String {
        val candidates = listOf(
            File("app/src/main/java/$path"),
            File("src/main/java/$path"),
            File("../app/src/main/java/$path"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("source not found: $path")
        return file.readText()
    }

    @Test
    fun wiringBluetoothPermissionRootFixNoSuppress() {
        val ui = source(
            "com/offerpk/musicdownloader/ui/V359Ui.kt",
        )
        assertTrue(ui.contains("checkSelfPermission"))
        assertTrue(ui.contains("BLUETOOTH_CONNECT"))
        assertTrue(ui.contains("v359_car_permission_button"))
        assertFalse(ui.contains("SuppressLint"))
    }

    @Test
    fun wiringExportBusyAndBannerAndQueueToast() {
        val vm = source(
            "com/offerpk/musicdownloader/ui/" +
                "LibraryViewModel.kt",
        )
        assertTrue(vm.contains("publicCopyRunning"))
        assertTrue(vm.contains("moveSnapshotBanner"))
        assertTrue(vm.contains("acknowledgeMoveSnapshot"))
        assertTrue(vm.contains("lastPublicSyncFailed"))
        assertTrue(vm.contains("restoreQuarantinedCopy"))
        assertTrue(vm.contains("verifyRestored"))
        val backup = source(
            "com/offerpk/musicdownloader/ui/" +
                "NetworkBackupSection.kt",
        )
        assertTrue(backup.contains("exportBusy"))
        assertTrue(backup.contains("backup_exporting"))
        val main = source(
            "com/offerpk/musicdownloader/MainActivity.kt",
        )
        assertTrue(main.contains("queue_category_mismatch"))
        assertTrue(main.contains("moveSnapshotBanner"))
        val ci = listOf(
            File(".github/workflows/android.yml"),
            File("../.github/workflows/android.yml"),
        ).first { it.isFile }.readText()
        assertTrue(ci.contains("lintDebug"))
        // v3.89 gating: lint job block itself carries no
        // continue-on-error (upload step may), and
        // publish waits for lint.
        val lintBlock = ci.substringAfter("\n  lint:")
            .substringBefore("\n  publish:")
        assertFalse(
            lintBlock.substringBefore("steps:")
                .contains("continue-on-error"),
        )
        assertTrue(
            ci.contains(
                "needs: [build, update-proof, lint]",
            ),
        )
        assertFalse(ci.contains("lint-baseline"))
    }
}

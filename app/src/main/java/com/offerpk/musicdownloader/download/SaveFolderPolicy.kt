package com.offerpk.musicdownloader.download

import android.content.Context
import android.os.StatFs
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import java.io.File

/**
 * Shared save-folder decisions for all three download engines
 * (R1, v3.52). The root of the recurring download fault was
 * every fix landing on ONE engine: YouTube got the write
 * probe, the internal-folder rescue and the Details evidence
 * line (v3.47/v3.50), Facebook and TikTok kept taking the
 * external folder blind, ignoring mkdirs() failure, and
 * reporting raw logs with no save evidence. Now the choice,
 * the rescue decision, the evidence line and the Done gate
 * live here once, and every engine calls the same code.
 *
 * Pure decisions are separate from the IO probe so unit
 * tests run without Android. Nothing here deletes, moves or
 * renames a user file; existing library rows keep their
 * absolute paths whatever folder new downloads choose.
 */
internal object SaveFolderPolicy {

    enum class SaveDirKind { EXTERNAL, INTERNAL }

    data class SaveDirChoice(val dir: File, val kind: SaveDirKind)

    /** Free-space floor for a song + conversion temp (v3.50). */
    const val MIN_FREE_BYTES: Long = 20L * 1024L * 1024L

    /**
     * Which folder kind wins (the exact v3.47 YouTube order):
     * external when it proved writable, internal when external
     * is absent/unwritable and internal proved writable, and
     * external again when neither proved writable — the
     * evidence line then tells the truth about the kind
     * instead of the download silently landing nowhere.
     * A null [externalWritable] means there is no external
     * folder at all (getExternalFilesDir returned null).
     */
    fun chooseKind(
        externalWritable: Boolean?,
        internalWritable: Boolean,
    ): SaveDirKind = when {
        externalWritable == true -> SaveDirKind.EXTERNAL
        internalWritable -> SaveDirKind.INTERNAL
        externalWritable != null -> SaveDirKind.EXTERNAL
        else -> SaveDirKind.INTERNAL
    }

    /** True when [dir] exists and a probe file can be written. */
    fun isWritableDir(dir: File): Boolean = try {
        if (!dir.exists()) dir.mkdirs()
        if (!dir.isDirectory) {
            false
        } else {
            val probe = File(dir, ".write-probe")
            probe.writeBytes(byteArrayOf(1))
            val ok = probe.length() == 1L
            probe.delete()
            ok
        }
    } catch (_: Exception) {
        false
    }

    /**
     * Probe-chosen save folder. [external] may be null (no
     * external app folder on this phone) — that used to build
     * File(null, ...) in Facebook/TikTok, a silent relative
     * path; here it simply means internal.
     */
    fun chooseSaveDir(
        external: File?,
        internal: File,
        probe: (File) -> Boolean = ::isWritableDir,
    ): SaveDirChoice {
        val externalWritable = external?.let(probe)
        // Probe internal only when external did not already
        // win, so the common path costs one probe, not two.
        val internalWritable =
            externalWritable != true && probe(internal)
        return when (chooseKind(externalWritable, internalWritable)) {
            SaveDirKind.EXTERNAL ->
                SaveDirChoice(external ?: internal, SaveDirKind.EXTERNAL)
            SaveDirKind.INTERNAL ->
                SaveDirChoice(internal, SaveDirKind.INTERNAL)
        }
    }

    /**
     * One rescue try in the internal folder (v3.50 rule, now
     * shared): only from the external folder, only when the
     * internal folder proved writable and is not itself below
     * the free-space floor, and only once per download. A
     * failed free-space reading (-1) earns no rescue — the
     * real STORAGE/SAVE_PATH cause is reported instead of a
     * guessed second attempt. The error-kind half of the rule
     * stays in [shouldRescueSaveFolder].
     */
    fun rescueDecision(
        currentKind: SaveDirKind,
        internalWritable: Boolean,
        internalFreeBytes: Long,
        rescueTried: Boolean,
    ): Boolean =
        !rescueTried &&
            currentKind == SaveDirKind.EXTERNAL &&
            internalWritable &&
            internalFreeBytes >= MIN_FREE_BYTES

    /** Free bytes on [dir]'s volume; -1 when unmeasurable. */
    fun freeBytesIn(dir: File): Long = try {
        StatFs(dir.absolutePath).availableBytes
    } catch (_: Exception) {
        -1L
    }

    /**
     * The section subfolder inside a save folder. Rescue
     * changes the BASE folder only; the category subfolder
     * rides along unchanged, so a Naat rescued into internal
     * storage still lands in Naat, never mixed into Songs.
     */
    fun categoryDir(base: File, category: ContentCategory): File =
        File(base, category.folder)

    /**
     * One evidence line for Details (v3.50, now identical on
     * all three engines): app version, engine, which save
     * folder, free space there, whether rescue was used and
     * the category. A screenshot then proves the state
     * instead of inviting a guess about storage. No path, no
     * link, no cookie material ever. An unmeasurable free
     * space reads "unknown", never a fake number.
     */
    fun evidenceLine(
        appVersion: String,
        engine: String,
        kind: SaveDirKind,
        freeBytes: Long,
        rescueUsed: Boolean,
        category: ContentCategory?,
    ): String {
        val freeMb = if (freeBytes < 0L) {
            "unknown"
        } else {
            (freeBytes / (1024L * 1024L)).toString()
        }
        val kindText = if (kind == SaveDirKind.INTERNAL) {
            "internal"
        } else {
            "external"
        }
        return "app=$appVersion engine=$engine " +
            "saveDir=$kindText freeMB=$freeMb " +
            "rescue=${if (rescueUsed) 1 else 0} " +
            "cat=${category?.name ?: "none"}"
    }

    /** Why a finished download may not be called Done. */
    enum class DoneBlock {
        MISSING, ZERO_SIZE, INTEGRITY, MOVE_MISMATCH, NO_ROW,
    }

    /**
     * Done only on proof (R1): the file exists, is non-empty,
     * passed integrity, the category move kept its size, and
     * the library row is really there. Any one false returns
     * the true reason kind; the caller reports that cause and
     * keeps the file — a half-proven download is never Done
     * and never deleted.
     */
    fun doneGate(
        fileExists: Boolean,
        fileLength: Long,
        integrityOk: Boolean,
        safeMoveSizeMatch: Boolean,
        libraryRowPresent: Boolean,
    ): DoneBlock? = when {
        !fileExists -> DoneBlock.MISSING
        fileLength <= 0L -> DoneBlock.ZERO_SIZE
        !integrityOk -> DoneBlock.INTEGRITY
        !safeMoveSizeMatch -> DoneBlock.MOVE_MISMATCH
        !libraryRowPresent -> DoneBlock.NO_ROW
        else -> null
    }

    /**
     * Record the last save rescue / publish failure for
     * Diagnostics (R1): engine, folder kind, free MB and
     * time only — never a path, title or link. Device prefs
     * only, never in backup export.
     */
    fun recordSaveEvent(
        context: Context,
        engine: String,
        kind: SaveDirKind,
        freeBytes: Long,
        event: String,
    ) {
        runCatching {
            val freeMb = if (freeBytes < 0L) {
                "unknown"
            } else {
                (freeBytes / (1024L * 1024L)).toString()
            }
            val kindText = if (kind == SaveDirKind.INTERNAL) {
                "internal"
            } else {
                "external"
            }
            SettingsStore(context).lastSaveRecord =
                "$event engine=$engine saveDir=$kindText " +
                    "freeMB=$freeMb at=${System.currentTimeMillis()}"
        }
    }
}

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

    /**
     * Free-space floor (v3.53 hotfix): "storage full" may
     * only be said when the measured available bytes are
     * really below 50 MB (or an IOException is ENOSPC).
     * The old 20 MB floor plus a StatFs on a directory that
     * did not exist yet produced the false storage-full
     * error Chief saw with gigabytes free.
     */
    const val MIN_FREE_BYTES: Long = 50L * 1024L * 1024L

    /**
     * Pure storage-full decision (v3.53): true only for a
     * measured value below the floor. Unknown (-1) is
     * never full — the write itself decides, and its real
     * exception is reported instead of a guess.
     */
    fun isStorageFull(availableBytes: Long): Boolean =
        availableBytes in 0 until MIN_FREE_BYTES

    /**
     * Headroom demanded beyond the estimated bytes
     * still to write (v4.53 Core 3): thumbnail,
     * tags and the conversion temporary's tail.
     * Deliberately small — the estimate may only
     * block a download that provably cannot fit,
     * never one that merely looks tight.
     */
    const val ESTIMATE_MARGIN_BYTES: Long =
        8L * 1024L * 1024L

    /** Marker naming an estimate block in Details. */
    const val ESTIMATE_MARKER = "storage estimate"

    /**
     * A proven-impossible storage estimate (v4.53
     * Core 3): [neededBytes] is what the preflight
     * demands (estimated remainder + margin) and
     * [freeBytes] is the measured space, so the
     * message can quote needed-vs-free truthfully
     * instead of a bare "storage full".
     */
    data class StorageEstimate(
        val neededBytes: Long,
        val freeBytes: Long,
    )

    /**
     * Estimated bytes still to write for a known
     * [durationSec] at a known [bitrateKbps]
     * (v4.53 Core 3): duration x bitrate / 8, minus
     * the kept .part bytes that resume instead of
     * re-writing. Null when either input is unknown
     * (live stream, native/original format, missing
     * info) — unknown never blocks. Saturating: an
     * absurd duration reads as huge, never wraps
     * into "fits easily".
     */
    fun estimateRemainingBytes(
        durationSec: Long,
        bitrateKbps: Int,
        keptPartBytes: Long,
    ): Long? {
        if (durationSec <= 0L || bitrateKbps <= 0) {
            return null
        }
        val bitsPerSec = bitrateKbps.toLong() * 1000L
        val total = if (
            durationSec > Long.MAX_VALUE / bitsPerSec
        ) {
            Long.MAX_VALUE
        } else {
            durationSec * bitsPerSec / 8L
        }
        return (total - keptPartBytes.coerceAtLeast(0L))
            .coerceAtLeast(0L)
    }

    /**
     * The estimate block, or null to proceed
     * (v4.53 Core 3). Blocks ONLY when the free
     * space is measured ([freeBytes] >= 0) and
     * provably below the estimated remainder plus
     * [ESTIMATE_MARGIN_BYTES]. Unknown free space,
     * unknown duration and unknown/native bitrate
     * all proceed exactly as before — the write
     * itself decides and its real exception is
     * reported. A kept .part that already covers
     * the estimate needs only the margin, so a
     * nearly-finished resume is never blocked by
     * its own kept bytes. Nothing is deleted by
     * blocking; the .part stays for the retry.
     */
    fun estimateBlock(
        durationSec: Long,
        bitrateKbps: Int,
        keptPartBytes: Long,
        freeBytes: Long,
    ): StorageEstimate? {
        if (freeBytes < 0L) return null
        val remaining = estimateRemainingBytes(
            durationSec, bitrateKbps, keptPartBytes,
        ) ?: return null
        val needed = if (
            remaining > Long.MAX_VALUE -
            ESTIMATE_MARGIN_BYTES
        ) {
            Long.MAX_VALUE
        } else {
            remaining + ESTIMATE_MARGIN_BYTES
        }
        return if (freeBytes < needed) {
            StorageEstimate(needed, freeBytes)
        } else {
            null
        }
    }

    /**
     * Bitrate in kbps from a yt-dlp --audio-quality
     * value ("128K" / "320K"), or null when it
     * names no fixed bitrate ("0" = best/native,
     * blank, garbage) — those downloads skip the
     * estimate instead of guessing a size.
     */
    fun bitrateKbps(audioQuality: String?): Int? {
        val raw = audioQuality?.trim()?.uppercase()
            ?: return null
        val digits = raw.removeSuffix("K")
        val value = digits.toIntOrNull() ?: return null
        return value.takeIf { it > 0 }
    }

    /**
     * Create [dir] before anyone measures or writes it
     * (v3.53). A nonexistent directory must never reach
     * StatFs/usableSpace: Android answers 0/throws there,
     * which read as a full disk on a phone with space.
     * Returns true when [dir] is a directory afterwards.
     */
    fun ensureDirectory(dir: File): Boolean = try {
        if (!dir.exists()) dir.mkdirs()
        dir.isDirectory
    } catch (_: Exception) {
        false
    }

    /**
     * True only for a real ENOSPC cause (v3.53): errno 28
     * anywhere in the cause chain, or its exact wording.
     * Permission/read-only/exists failures are save-path
     * failures, never a full disk.
     */
    fun isEnospc(error: Throwable?): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 8) {
            val errno = (current as? android.system.ErrnoException)
                ?.errno
            if (errno == 28) return true
            val message = current.message?.lowercase().orEmpty()
            if ("enospc" in message ||
                "errno 28" in message ||
                "no space left" in message
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    /**
     * Exact failure evidence for Diagnostics (v3.53):
     * exception class + message + path, so one screenshot
     * names the real cause instead of "storage full".
     */
    fun exceptionEvidence(error: Throwable, path: String): String =
        "exception=" + error.javaClass.simpleName +
            " message=" + (error.message ?: "none")
                .replace(Regex("\\s+"), " ").take(160) +
            " path=" + path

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

    /**
     * True when [dir] exists and a probe file can be
     * written. v4.15: the probe name is unique — parallel
     * engines no longer delete each other's probe, and a
     * pre-existing ".write-probe" file is never
     * overwritten or deleted.
     */
    fun isWritableDir(dir: File): Boolean {
        if (!ensureDirectory(dir)) return false
        var probe: File? = null
        return try {
            probe = File.createTempFile(
                ".write-probe-", ".tmp", dir,
            )
            probe.writeBytes(byteArrayOf(1))
            probe.length() == 1L
        } catch (_: Exception) {
            false
        } finally {
            probe?.delete()
        }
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

    /**
     * Free bytes for a download into [dir]: the directory
     * is created FIRST (v3.53 — StatFs on a missing path
     * reads as a full disk), then THAT directory's volume
     * is measured (v4.15 — the old filesDir reading was
     * the wrong volume for an SD/external save folder:
     * full card passed preflight, empty card read full).
     * -1 when unmeasurable; unknown is never full.
     * [context] stays for call-site compatibility.
     */
    fun freeBytesIn(context: Context, dir: File): Long = try {
        if (!ensureDirectory(dir)) {
            -1L
        } else {
            StatFs(dir.absolutePath).availableBytes
        }
    } catch (_: Exception) {
        -1L
    }

    /**
     * Legacy shape kept for evidence-only callers: still
     * mkdirs first, then measures the directory itself.
     * Preflight decisions use the filesDir form above.
     */
    fun freeBytesIn(dir: File): Long = try {
        if (!ensureDirectory(dir)) {
            -1L
        } else {
            StatFs(dir.absolutePath).availableBytes
        }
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
        detail: String? = null,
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
                    "freeMB=$freeMb at=${System.currentTimeMillis()}" +
                    (detail?.takeIf { it.isNotBlank() }
                        ?.let { " $it" } ?: "")
        }
    }
}

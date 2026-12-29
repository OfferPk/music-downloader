package com.offerpk.musicdownloader.ai

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * AI store vault (v3.69 Pure Flow & Vault Guard, hardened
 * v3.70): every phone-only AI store (ideas/tombstones,
 * songs, record, podcast taste, index deleted keys) writes
 * through one shared lock.
 *
 * Write order (v3.70): the previous main file, if it passes
 * the store's schema check, is first rotated into the
 * last-good `.bak`; only then is the new main landed by an
 * fsynced unique-temp rename. A corrupt main is quarantined
 * aside instead of being copied over a good `.bak`, so one
 * bad write can never poison the last-good copy. The rename
 * fallback copies to another fsynced temp and retries the
 * rename — it never truncates the live main file.
 *
 * Read: a schema-invalid main is quarantined (UUID name,
 * never pruned/deleted by the vault) and the `.bak` is
 * served; a schema-invalid `.bak` is quarantined too. Every
 * recovery leaves an in-memory flag plus a small sidecar
 * note (`<name>.recovery`, reason only, never content).
 * Quarantines are kept on purpose: each is a single capped
 * store file, so growth is bounded by how often corruption
 * actually happens, and the user's own Reset is the only
 * path that clears a store.
 *
 * Nothing here ever leaves the phone: no backup, no
 * GitHub, no Gemini. Key/taste stay phone-only.
 */
object AiVault {

    private val lock = ReentrantLock()

    /** Run [block] under the one shared AI-store lock. */
    fun <T> locked(block: () -> T): T = lock.withLock(block)

    enum class FailReason {
        NO_SPACE, IO_ERROR, NO_DIRECTORY,

        /**
         * v4.43: the store exists but cannot be read
         * (corrupt main + bak, quarantined). A mutator
         * refused to overwrite the unknown record with
         * an empty-derived snapshot; only the user's
         * explicit Reset may clear it. Quarantine bytes
         * stay exactly where recovery put them.
         */
        STORE_UNREADABLE,
    }

    /** The one fail-closed mutator refusal (v4.43). */
    fun storeUnreadable(): WriteResult = WriteResult.Failed(
        FailReason.STORE_UNREADABLE, "store unreadable",
    )

    /** Accessible write outcome: callers can surface [Failed]. */
    sealed interface WriteResult {
        val ok: Boolean

        data object Ok : WriteResult {
            override val ok: Boolean = true
        }

        data class Failed(
            val reason: FailReason,
            val detail: String? = null,
        ) : WriteResult {
            override val ok: Boolean = false
        }
    }

    enum class RecoverySource {
        MAIN_CORRUPT_BAK_USED,
        MAIN_CORRUPT_NO_BAK,
        BAK_CORRUPT,
    }

    data class Recovery(
        val fileName: String,
        val source: RecoverySource,
        val quarantineName: String?,
        val atMs: Long,
    )

    /** Most recent write outcome, for UI/diagnostics. */
    @Volatile
    var lastWriteResult: WriteResult? = null
        private set

    /** Most recent corrupt-file recovery, if any this run. */
    @Volatile
    var lastRecovery: Recovery? = null
        private set

    /**
     * Free-space probe seam (tests override). Null or
     * non-positive means "unknown" and the write proceeds —
     * a probe must never block a save it cannot measure.
     */
    /**
     * Transient-IO seams (v3.89, tests override): one
     * read attempt and the pause between attempts. A
     * momentary read failure must not look like
     * corruption and quarantine a good file; a momentary
     * write failure retries the idempotent temp-rename.
     * Pauses stay tiny — the shared lock is held.
     */
    internal var readAttempt: (File) -> String? = { file ->
        // Bounded streaming read (v3.90/v3.91): a huge
        // corrupt store must quarantine, not OOM on
        // the way there — and length() alone is not
        // proof, a growing/sparse file can lie.
        readBoundedText(file, MAX_STORE_BYTES)
            ?: if (file.isFile) {
                throw IOException("store too large")
            } else {
                null
            }
    }

    /**
     * Read at most [maxBytes] of [file] as UTF-8, or
     * null when absent, unreadable, or larger than the
     * cap (v3.91). Streams in chunks and stops one
     * byte past the cap, so memory stays bounded no
     * matter what the file claims or grows into.
     */
    fun readBoundedText(file: File, maxBytes: Long): String? =
        runCatching {
            if (!file.isFile) return@runCatching null
            val out = java.io.ByteArrayOutputStream()
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        return@runCatching null
                    }
                    out.write(buffer, 0, read)
                }
            }
            out.toString(Charsets.UTF_8.name())
        }.getOrNull()
    internal var retryPause: (Long) -> Unit = { ms ->
        runCatching { Thread.sleep(ms) }
    }
    private val retryPausesMs = longArrayOf(50L, 150L)

    internal var freeSpaceBytes: (File) -> Long? = { dir ->
        runCatching { dir.usableSpace }.getOrNull()
            ?.takeIf { it > 0L }
    }

    private fun bakFile(file: File): File =
        File(file.parentFile, file.name + ".bak")

    private fun recoveryFile(file: File): File =
        File(file.parentFile, file.name + ".recovery")

    /** Sidecar recovery note for [file], or null. Reason only. */
    fun recoveryNote(file: File): String? = locked {
        // Bounded (v3.91): the note is one short line;
        // a huge corrupt sidecar must not OOM the UI.
        readBoundedText(recoveryFile(file), 4_096L)
            ?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Read [file] text, or null when absent. When the main
     * file exists but [valid] (the store's schema check)
     * rejects it, it is quarantined and the last-good `.bak`
     * is returned if that one is valid; a corrupt `.bak` is
     * quarantined as well. Otherwise null (callers fall back
     * to empty, exactly as before — never a crash, never a
     * silent wipe of the quarantined copy).
     */
    /**
     * Read outcome that keeps "no store yet" apart from
     * "a store exists but cannot be read" (v4.42).
     * Callers that must fail closed — the backup
     * missing-download offer, which may never bring
     * back a removed AI song — need that distinction:
     * [Absent] is a genuinely empty record, [Unreadable]
     * is a record whose contents are unknown.
     */
    sealed interface ReadOutcome {
        /** Neither main nor .bak exists: empty record. */
        data object Absent : ReadOutcome

        /** Main, or the last-good .bak after recovery. */
        data class Text(val text: String) : ReadOutcome

        /** Something existed; none of it could be read. */
        data object Unreadable : ReadOutcome
    }

    fun read(file: File, valid: (String) -> Boolean): String? =
        (readOutcome(file, valid) as? ReadOutcome.Text)?.text

    fun readOutcome(
        file: File,
        valid: (String) -> Boolean,
    ): ReadOutcome =
        locked {
            sweepStrayTmp(file)
            val main = readTextOrNull(file)
            if (main != null && isValid(valid, main)) {
                return@locked ReadOutcome.Text(main)
            }
            var quarantineName: String? = null
            if (main != null || file.isFile) {
                quarantineName = quarantine(file)
            }
            val bak = bakFile(file)
            val bakText = readTextOrNull(bak)
            if (bakText != null && isValid(valid, bakText)) {
                if (quarantineName != null || main != null) {
                    noteRecovery(
                        file,
                        RecoverySource.MAIN_CORRUPT_BAK_USED,
                        quarantineName,
                    )
                }
                return@locked ReadOutcome.Text(bakText)
            }
            if (bakText != null || bak.isFile) {
                val bakQuarantine = quarantine(bak)
                noteRecovery(
                    file,
                    if (quarantineName != null) {
                        RecoverySource.MAIN_CORRUPT_NO_BAK
                    } else {
                        RecoverySource.BAK_CORRUPT
                    },
                    bakQuarantine ?: quarantineName,
                )
            } else if (quarantineName != null) {
                noteRecovery(
                    file,
                    RecoverySource.MAIN_CORRUPT_NO_BAK,
                    quarantineName,
                )
            }
            // Nothing readable survived. Absent only when
            // neither file ever existed and no recovery
            // note says one was lost: after a quarantine
            // the main/.bak slots are empty, but the
            // record is lost, not empty — a later read
            // must stay Unreadable until the store is
            // rebuilt or reset (v4.42).
            if (quarantineName == null && main == null &&
                bakText == null && !file.isFile && !bak.isFile &&
                !recoveryFile(file).isFile
            ) {
                ReadOutcome.Absent
            } else {
                ReadOutcome.Unreadable
            }
        }

    private fun isValid(
        valid: (String) -> Boolean,
        text: String,
    ): Boolean = runCatching { valid(text) }.getOrDefault(false)

    private fun readTextOrNull(file: File): String? {
        // Bounded retry (v3.89): only a file that exists
        // but fails to read retries; absent stays absent.
        repeat(retryPausesMs.size + 1) { attempt ->
            val result = runCatching { readAttempt(file) }
            if (result.isSuccess) return result.getOrNull()
            if (!file.isFile) return null
            if (attempt < retryPausesMs.size) {
                retryPause(retryPausesMs[attempt])
            }
        }
        return null
    }

    /**
     * Move [file] aside under a UUID quarantine name; returns
     * the quarantine file name, or null if it could not be
     * moved (bytes then stay where they are). Quarantines
     * are never pruned or deleted here.
     */
    internal fun quarantine(file: File): String? {
        val dir = file.parentFile ?: return null
        if (!file.isFile) return null
        val aside = File(
            dir,
            file.name + ".corrupt-" +
                System.currentTimeMillis() + "-" +
                UUID.randomUUID().toString(),
        )
        return runCatching {
            if (renameOnto(file, aside)) {
                fsyncDir(dir)
                return@runCatching aside.name
            }
            // Rename refused: stream-copy through an
            // fsynced unique temp (v3.91: never the
            // whole file in memory — that was the OOM
            // quarantine exists to avoid), verify the
            // size, rename that into place, and only
            // then clear the original slot.
            val expected = file.length()
            val tmp = uniqueTmp(dir, aside.name)
            try {
                java.io.FileOutputStream(tmp).use { out ->
                    file.inputStream().use { input ->
                        input.copyTo(out, 8192)
                    }
                    out.flush()
                    out.fd.sync()
                }
                tmp.setReadable(true, true)
                tmp.setWritable(true, true)
                if (tmp.length() != expected ||
                    !renameOnto(tmp, aside)
                ) {
                    tmp.delete()
                    return@runCatching null
                }
            } catch (e: Exception) {
                tmp.delete()
                throw e
            }
            fsyncDir(dir)
            file.delete()
            fsyncDir(dir)
            aside.name
        }.getOrNull()
    }

    private fun noteRecovery(
        file: File,
        source: RecoverySource,
        quarantineName: String?,
    ) {
        val recovery = Recovery(
            fileName = file.name,
            source = source,
            quarantineName = quarantineName,
            atMs = System.currentTimeMillis(),
        )
        lastRecovery = recovery
        // Sidecar: reason + quarantine name only, never any
        // store content. Best effort; the flag above is the
        // primary signal.
        runCatching {
            val note = recoveryFile(file)
            val dir = note.parentFile ?: return@runCatching
            dir.mkdirs()
            val text = "reason=" + source.name +
                " atMs=" + recovery.atMs +
                " quarantine=" + (quarantineName ?: "none") + "\n"
            writeAtomicBytes(note, text.toByteArray(Charsets.UTF_8))
        }
    }

    /** Boolean view of [writeResult] for older callers. */
    fun write(
        file: File,
        text: String,
        valid: ((String) -> Boolean)? = null,
    ): Boolean = writeResult(file, text, valid).ok

    /**
     * Atomically replace [file] with [text].
     *
     * 1. Free-space precheck (unknown space = proceed; known
     *    too-little = [FailReason.NO_SPACE] before anything
     *    is touched, old main and bak stay intact).
     * 2. Last-good rotation: a schema-valid current main is
     *    copied to `.bak` first; a corrupt current main is
     *    quarantined instead, so `.bak` is never poisoned.
     *    If the rotation itself fails, the write aborts with
     *    the old main still live.
     * 3. New main lands by fsynced unique-temp rename (the
     *    fallback never truncates the live file).
     * 4. First-ever write (no previous main) seeds `.bak`
     *    with the new text; its failure does not fail the
     *    main write that already landed.
     */
    fun writeResult(
        file: File,
        text: String,
        valid: ((String) -> Boolean)? = null,
    ): WriteResult = locked {
        val result = runCatching {
            writeLocked(file, text, valid)
        }.getOrElse { e ->
            WriteResult.Failed(reasonOf(e), e.message)
        }
        lastWriteResult = result
        result
    }

    private fun writeLocked(
        file: File,
        text: String,
        valid: ((String) -> Boolean)?,
    ): WriteResult {
        val dir = file.parentFile
            ?: return WriteResult.Failed(FailReason.NO_DIRECTORY)
        // Validate the NEW payload before any rotation
        // (v3.90): an oversize/invalid snapshot must fail
        // here, not land, start a mutation, and then
        // quarantine on read with the old bak serving.
        if (valid != null && !isValid(valid, text)) {
            return WriteResult.Failed(
                FailReason.IO_ERROR, "invalid payload",
            )
        }
        dir.mkdirs()
        sweepStrayTmp(file)
        val newBytes = text.toByteArray(Charsets.UTF_8)
        // Write cap (v3.91): a payload past the read
        // cap would land, then quarantine on read and
        // lose undo/recovery. Refuse before rotation
        // so old main and bak stay exactly as they are.
        if (newBytes.size.toLong() > MAX_STORE_BYTES) {
            return WriteResult.Failed(
                FailReason.IO_ERROR, "payload too large",
            )
        }
        // Precheck: temp for the new main + rotation copy of
        // the old main + slack. Unknown space proceeds.
        val needed = newBytes.size.toLong() +
            (if (file.isFile) file.length() else 0L) + SLACK_BYTES
        val free = runCatching { freeSpaceBytes(dir) }
            .getOrNull()
        if (free != null && free > 0L && free < needed) {
            return WriteResult.Failed(
                FailReason.NO_SPACE,
                "free=$free needed=$needed",
            )
        }
        val previous = readTextOrNull(file)
        if (previous != null) {
            if (valid == null || isValid(valid, previous)) {
                // Rotate last-good BEFORE the new main lands.
                val rotated = writeAtomicBytes(
                    bakFile(file),
                    previous.toByteArray(Charsets.UTF_8),
                )
                if (!rotated.ok) return rotated
            } else {
                // Corrupt main: preserve it aside; the older
                // last-good bak stays exactly as it was.
                // If it cannot be moved aside, fail rather
                // than overwrite the evidence (v3.90).
                if (quarantine(file) == null && file.isFile) {
                    return WriteResult.Failed(
                        FailReason.IO_ERROR,
                        "quarantine failed",
                    )
                }
            }
        } else if (file.isFile) {
            // Exists but unreadable: preserve, do not poison.
            if (quarantine(file) == null && file.isFile) {
                return WriteResult.Failed(
                    FailReason.IO_ERROR, "quarantine failed",
                )
            }
        }
        val landed = writeAtomicBytes(file, newBytes)
        if (!landed.ok) return landed
        if (!bakFile(file).isFile) {
            // No last-good copy exists yet (first write, or
            // the old bak was quarantined): seed it with the
            // text that just landed. Best effort only.
            writeAtomicBytes(bakFile(file), newBytes)
        }
        return WriteResult.Ok
    }

    private fun uniqueTmp(dir: File, baseName: String): File =
        File(dir, baseName + ".tmp-" + UUID.randomUUID().toString())

    private fun writeFsynced(tmp: File, bytes: ByteArray) {
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        tmp.setReadable(true, true)
        tmp.setWritable(true, true)
    }

    /**
     * Land [bytes] on [file] via fsynced unique temp +
     * rename. If the rename is refused, copy the fsynced
     * temp to a second unique temp, fsync, and retry the
     * rename; the live file is never opened for truncation,
     * so a failure leaves the old bytes fully intact.
     */
    internal fun writeAtomicBytes(
        file: File,
        bytes: ByteArray,
    ): WriteResult {
        // Bounded retry (v3.89): the temp-rename is
        // idempotent and the live file is never truncated,
        // so a transient IO failure may retry. NO_SPACE
        // and NO_DIRECTORY never retry.
        var result = writeAtomicBytesOnce(file, bytes)
        var attempt = 0
        while (!result.ok &&
            result is WriteResult.Failed &&
            result.reason == FailReason.IO_ERROR &&
            attempt < retryPausesMs.size
        ) {
            retryPause(retryPausesMs[attempt])
            attempt++
            result = writeAtomicBytesOnce(file, bytes)
        }
        return result
    }

    private fun writeAtomicBytesOnce(
        file: File,
        bytes: ByteArray,
    ): WriteResult {
        val dir = file.parentFile
            ?: return WriteResult.Failed(FailReason.NO_DIRECTORY)
        dir.mkdirs()
        val tmp = uniqueTmp(dir, file.name)
        return try {
            writeFsynced(tmp, bytes)
            if (renameOnto(tmp, file)) {
                fsyncDir(dir)
                return WriteResult.Ok
            }
            // Rename-over refused: second fsynced copy, retry.
            val retry = uniqueTmp(dir, file.name)
            try {
                writeFsynced(retry, tmp.readBytes())
                if (renameOnto(retry, file)) {
                    fsyncDir(dir)
                    WriteResult.Ok
                } else {
                    retry.delete()
                    WriteResult.Failed(
                        FailReason.IO_ERROR,
                        "rename refused for " + file.name,
                    )
                }
            } catch (e: Exception) {
                retry.delete()
                throw e
            } finally {
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            WriteResult.Failed(reasonOf(e), e.message)
        }
    }

    /** Rename [from] onto [to], replacing it if present. */
    internal fun renameOnto(from: File, to: File): Boolean {
        val moved = runCatching {
            Files.move(
                from.toPath(),
                to.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)
        if (moved) return true
        // Atomic move unsupported on some filesystems; plain
        // rename is still atomic on the same directory.
        return runCatching { from.renameTo(to) }
            .getOrDefault(false)
    }

    /** Best-effort directory fsync so renames survive power loss. */
    internal fun fsyncDir(dir: File) {
        runCatching {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ)
                .use { it.force(true) }
        }
    }

    private fun reasonOf(e: Throwable): FailReason {
        var cause: Throwable? = e
        while (cause != null) {
            val message = cause.message.orEmpty()
            // Errno-aware (v3.90): ENOSPC from a rename is
            // no-space, not a transient IO retry.
            if (cause is android.system.ErrnoException &&
                cause.errno == android.system.OsConstants.ENOSPC
            ) {
                return FailReason.NO_SPACE
            }
            if (cause is IOException &&
                (message.contains("No space", ignoreCase = true) ||
                    message.contains("ENOSPC", ignoreCase = true))
            ) {
                return FailReason.NO_SPACE
            }
            cause = cause.cause
        }
        return FailReason.IO_ERROR
    }

    /**
     * Remove stray temps for [file] (and its bak) left by a
     * crashed write. Only ever called under the shared lock,
     * so a live write's temp is never swept.
     */
    private fun sweepStrayTmp(file: File) {
        runCatching {
            val prefixes = listOf(
                file.name + ".tmp-",
                file.name + ".bak.tmp-",
                file.name + ".recovery.tmp-",
            )
            file.parentFile?.listFiles { _, name ->
                prefixes.any { name.startsWith(it) }
            }?.forEach { it.delete() }
        }
    }

    /**
     * Reset: main + bak + stray temps go; quarantine
     * stays. True only when main and bak are really
     * gone (v3.91) — a bak-only store must not
     * resurrect after a clear that reported success.
     */
    fun delete(file: File): Boolean = locked {
        runCatching { file.delete() }
        runCatching { bakFile(file).delete() }
        runCatching { recoveryFile(file).delete() }
        sweepStrayTmp(file)
        runCatching {
            file.parentFile?.listFiles { _, name ->
                name.startsWith(file.name + ".tmp")
            }?.forEach { it.delete() }
        }
        !file.exists() && !bakFile(file).exists()
    }

    private const val SLACK_BYTES = 8_192L
    const val MAX_STORE_BYTES = 16L * 1024 * 1024
}

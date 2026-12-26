package com.offerpk.musicdownloader.ai

import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * AI store vault (v3.69 Pure Flow & Vault Guard): every
 * phone-only AI store (ideas/tombstones, songs, record,
 * podcast taste, index deleted keys) writes through one
 * shared lock with an atomic unique-temp rename, fsync
 * before the rename, and a last-good `.bak` copy. A corrupt
 * main file is quarantined (renamed aside, never silently
 * deleted) and the last-good backup is read instead, so one
 * bad write can never wipe the tombstones or the taste
 * profile. Nothing here ever leaves the phone: no backup,
 * no GitHub, no Gemini.
 */
object AiVault {

    private val lock = ReentrantLock()

    /** Run [block] under the one shared AI-store lock. */
    fun <T> locked(block: () -> T): T = lock.withLock(block)

    private fun bakFile(file: File): File =
        File(file.parentFile, file.name + ".bak")

    /**
     * Read [file] text, or null when absent. When the main
     * file exists but [valid] rejects it, it is quarantined
     * and the last-good `.bak` is returned if that one is
     * valid; otherwise null (callers fall back to empty,
     * exactly as before — never a crash, never a wipe of
     * the quarantined copy).
     */
    fun read(file: File, valid: (String) -> Boolean): String? =
        locked {
            val main = runCatching {
                if (file.isFile) file.readText() else null
            }.getOrNull()
            if (main != null && valid(main)) return@locked main
            if (main != null) quarantine(file)
            val bak = bakFile(file)
            val bakText = runCatching {
                if (bak.isFile) bak.readText() else null
            }.getOrNull()
            if (bakText != null && valid(bakText)) bakText else null
        }

    private fun quarantine(file: File) {
        runCatching {
            val stamp = System.currentTimeMillis()
            val aside = File(
                file.parentFile,
                file.name + ".corrupt-" + stamp,
            )
            if (!file.renameTo(aside)) {
                // Rename refused: keep the bytes under a
                // unique name by copy, then clear the main
                // slot so the next save starts clean. The
                // quarantined copy is never deleted here.
                file.copyTo(aside, overwrite = false)
                file.delete()
            }
            // Bound the quarantine: keep the newest three.
            file.parentFile?.listFiles { _, name ->
                name.startsWith(file.name + ".corrupt-")
            }?.sortedByDescending { it.name }
                ?.drop(3)
                ?.forEach { it.delete() }
        }
    }

    /**
     * Atomically replace [file] with [text]: unique temp in
     * the same folder, fsync, rename over the main file,
     * then refresh the last-good `.bak` the same way. A
     * crash mid-write leaves either the old main or the old
     * bak intact — never a half file.
     */
    fun write(file: File, text: String): Boolean = locked {
        runCatching {
            val dir = file.parentFile ?: return@locked false
            dir.mkdirs()
            if (!writeAtomic(file, text)) return@locked false
            // Last-good copy; its failure never fails the
            // main write that already landed.
            writeAtomic(bakFile(file), text)
            true
        }.getOrDefault(false)
    }

    private fun writeAtomic(file: File, text: String): Boolean {
        val dir = file.parentFile ?: return false
        val tmp = File(
            dir,
            file.name + ".tmp-" + UUID.randomUUID().toString(),
        )
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            tmp.setReadable(true, true)
            tmp.setWritable(true, true)
            if (tmp.renameTo(file)) {
                true
            } else {
                // Some filesystems refuse rename-over: copy
                // the fsynced temp, fsync again, drop temp.
                FileOutputStream(file).use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.fd.sync()
                }
                tmp.delete()
                true
            }
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }

    /** Reset: main + bak + stray temps go; quarantine stays. */
    fun delete(file: File) {
        locked {
            runCatching { file.delete() }
            runCatching { bakFile(file).delete() }
            runCatching {
                file.parentFile?.listFiles { _, name ->
                    name.startsWith(file.name + ".tmp")
                }?.forEach { it.delete() }
            }
        }
    }
}

package com.offerpk.musicdownloader.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar

/**
 * Per-song listening ledger (v4.55 slice A): one row per
 * local day + song + section, with real play counts and
 * real listened milliseconds split by where the sound
 * went (app / car / unknown).
 *
 * Hard lines, by construction:
 * - Phone-only taste/history: the file lives in
 *   `noBackupFilesDir`, so Android cloud backup, device
 *   transfer and the app's own backup export never see
 *   it. (The older section-seconds goal history in
 *   SettingsStore does travel in backups; this per-song
 *   ledger deliberately does not, and nothing here is
 *   ever sent to Gemini or any server.)
 * - Sections never mix: the category is part of the row
 *   key, so the same song heard as Naat and as Songs on
 *   one day is two rows, never one blended row. An
 *   unknown stored category decodes as a dropped row,
 *   never as Songs.
 * - No invented history: rows only grow from measured
 *   playing time and real play starts recorded by
 *   PlaybackService from this version on. Older play
 *   counts are never turned into minutes.
 * - Zero deletion of anything else: this file is the
 *   only thing the store writes; the library, audio
 *   files and settings are never touched.
 *
 * [ListeningLedgerPolicy] is pure (no Android types) so
 * every rule is unit-tested; [ListeningLedgerStore] is
 * the thin synchronized file shell around it.
 */

/** Where a listened segment was heard. */
enum class ListeningSource {
    /** Phone speaker, wired or earbuds/headphones. */
    APP,

    /** A recognised car Bluetooth output. */
    CAR,

    /**
     * Source not known (legacy rows whose listened time
     * carries no split). New recording stamps APP or CAR
     * only; UNKNOWN is never guessed into either.
     */
    UNKNOWN,
}

/**
 * One song's listening on one local day in one section.
 * Invariant after any policy call:
 * `listenedMs == appMs + carMs + unknownMs`.
 */
data class ListeningDailyRecord(
    val epochDay: Long,
    val songId: Long,
    val videoId: String,
    val category: ContentCategory,
    val plays: Int = 0,
    val listenedMs: Long = 0L,
    val appMs: Long = 0L,
    val carMs: Long = 0L,
    val unknownMs: Long = 0L,
)

/** Sums over a set of rows (usually one [ListeningLedgerPolicy.window]). */
data class ListeningTotals(
    val plays: Int,
    val listenedMs: Long,
    val appMs: Long,
    val carMs: Long,
    val unknownMs: Long,
    /** Distinct days with at least one play or listened ms. */
    val activeDays: Int,
)

object ListeningLedgerPolicy {

    /** Keep just over a year of days, like listening goals. */
    const val KEEP_DAYS = 400L

    /** One song cannot be heard longer than one day in a day. */
    const val MAX_DAY_MS = 24L * 60L * 60L * 1000L

    /**
     * A videoId is an opaque key here, never display text:
     * tabs/newlines (and any other control character) are
     * stripped so a crafted id can never break the TSV
     * row shape or smuggle a second row into the file.
     */
    fun sanitizeVideoId(videoId: String): String =
        videoId.filter { it.code >= 0x20 && it.code != 0x7F }
            .trim()

    /**
     * Record one real play start. Same day + song + video
     * + section merges into one row; a different section
     * is always a different row. Rows older than the keep
     * window relative to [epochDay] are pruned. An
     * invalid day/song records nothing.
     */
    fun addPlay(
        records: List<ListeningDailyRecord>,
        epochDay: Long,
        songId: Long,
        videoId: String,
        category: ContentCategory,
    ): List<ListeningDailyRecord> {
        if (epochDay <= 0L || songId <= 0L) {
            return normalize(records, epochDay)
        }
        val row = ListeningDailyRecord(
            epochDay = epochDay,
            songId = songId,
            videoId = sanitizeVideoId(videoId),
            category = category,
            plays = 1,
        )
        return normalize(records + row, epochDay)
    }

    /**
     * Credit [ms] of measured playing time to [source]'s
     * bucket (and to the row total). Non-positive [ms]
     * records nothing; a single credit is clamped to one
     * day so a stuck clock cannot invent a longer day.
     */
    fun addListened(
        records: List<ListeningDailyRecord>,
        epochDay: Long,
        songId: Long,
        videoId: String,
        category: ContentCategory,
        ms: Long,
        source: ListeningSource,
    ): List<ListeningDailyRecord> {
        if (epochDay <= 0L || songId <= 0L || ms <= 0L) {
            return normalize(records, epochDay)
        }
        val credit = ms.coerceAtMost(MAX_DAY_MS)
        val row = ListeningDailyRecord(
            epochDay = epochDay,
            songId = songId,
            videoId = sanitizeVideoId(videoId),
            category = category,
            listenedMs = credit,
            appMs = if (source == ListeningSource.APP) {
                credit
            } else {
                0L
            },
            carMs = if (source == ListeningSource.CAR) {
                credit
            } else {
                0L
            },
            unknownMs = if (source == ListeningSource.UNKNOWN) {
                credit
            } else {
                0L
            },
        )
        return normalize(records + row, epochDay)
    }

    /**
     * The last [days] local days ending today, inclusive
     * (30 = today and the 29 days before it). Future rows
     * (clock moved back) never count early. [category]
     * filters to one section before anything is summed,
     * so sections can never fill each other's window.
     */
    fun window(
        records: List<ListeningDailyRecord>,
        todayEpochDay: Long,
        days: Int,
        category: ContentCategory? = null,
    ): List<ListeningDailyRecord> {
        if (days <= 0 || todayEpochDay <= 0L) return emptyList()
        val from = todayEpochDay - days + 1L
        return normalize(records, todayEpochDay).filter { row ->
            row.epochDay in from..todayEpochDay &&
                (category == null || row.category == category)
        }
    }

    /** Sums over [records] exactly as given (window first). */
    fun totals(
        records: List<ListeningDailyRecord>,
    ): ListeningTotals {
        val clean = normalize(records, today = null)
        return ListeningTotals(
            plays = clean.sumOf { it.plays.toLong() }
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            listenedMs = clean.sumOf { it.listenedMs },
            appMs = clean.sumOf { it.appMs },
            carMs = clean.sumOf { it.carMs },
            unknownMs = clean.sumOf { it.unknownMs },
            activeDays = clean
                .filter { it.plays > 0 || it.listenedMs > 0L }
                .map { it.epochDay }
                .toSet().size,
        )
    }

    // ---- Storage encoding (one row per line, tab-separated) ----
    // epochDay, songId, videoId, category, plays,
    // listenedMs, appMs, carMs, unknownMs. A corrupt line
    // is skipped, never guessed at: an unknown section or
    // a broken/negative number drops the row instead of
    // broadening it into a section the user never chose.

    fun encode(
        records: List<ListeningDailyRecord>,
        today: Long,
    ): String = normalize(records, today).joinToString("\n") { row ->
        listOf(
            row.epochDay.toString(),
            row.songId.toString(),
            row.videoId,
            row.category.name,
            row.plays.toString(),
            row.listenedMs.toString(),
            row.appMs.toString(),
            row.carMs.toString(),
            row.unknownMs.toString(),
        ).joinToString("\t")
    }

    fun decode(
        text: String?,
        today: Long,
    ): List<ListeningDailyRecord> {
        if (text.isNullOrBlank()) return emptyList()
        val rows = text.split("\n").mapNotNull { line ->
            val f = line.trimEnd('\r').split("\t")
            if (f.size != 9) return@mapNotNull null
            val category = ContentCategory.parseStrict(f[3])
                ?: return@mapNotNull null
            val epochDay = f[0].toLongOrNull()
                ?: return@mapNotNull null
            val songId = f[1].toLongOrNull()
                ?: return@mapNotNull null
            val plays = f[4].toIntOrNull()
                ?: return@mapNotNull null
            val listenedMs = f[5].toLongOrNull()
                ?: return@mapNotNull null
            val appMs = f[6].toLongOrNull()
                ?: return@mapNotNull null
            val carMs = f[7].toLongOrNull()
                ?: return@mapNotNull null
            val unknownMs = f[8].toLongOrNull()
                ?: return@mapNotNull null
            if (epochDay <= 0L || songId <= 0L || plays < 0 ||
                listenedMs < 0L || appMs < 0L ||
                carMs < 0L || unknownMs < 0L
            ) {
                return@mapNotNull null
            }
            ListeningDailyRecord(
                epochDay = epochDay,
                songId = songId,
                videoId = sanitizeVideoId(f[2]),
                category = category,
                plays = plays,
                listenedMs = listenedMs,
                appMs = appMs,
                carMs = carMs,
                unknownMs = unknownMs,
            )
        }
        return normalize(rows, today)
    }

    /**
     * Canonical form: invalid keys dropped, duplicate
     * day+song+video+section rows merged by summing (the
     * ledger is additive), negatives clamped, the source
     * split reconciled with the total (unattributed time
     * reads as UNKNOWN, never as app or car), one row
     * capped at one day, rows older than [KEEP_DAYS]
     * before [today] pruned when [today] is known, and a
     * deterministic sort. Future rows are kept (the clock
     * may have moved back) but [window] excludes them.
     */
    private fun normalize(
        records: List<ListeningDailyRecord>,
        today: Long?,
    ): List<ListeningDailyRecord> {
        val byKey =
            LinkedHashMap<List<Any>, ListeningDailyRecord>()
        for (raw in records) {
            if (raw.epochDay <= 0L || raw.songId <= 0L) continue
            if (today != null && today > 0L &&
                raw.epochDay < today - KEEP_DAYS
            ) {
                continue
            }
            val row = reconcile(
                raw.copy(videoId = sanitizeVideoId(raw.videoId)),
            )
            val key = listOf<Any>(
                row.epochDay, row.songId, row.videoId,
                row.category,
            )
            val existing = byKey[key]
            byKey[key] = if (existing == null) {
                row
            } else {
                reconcile(
                    existing.copy(
                        plays = (existing.plays.toLong() +
                            row.plays.toLong())
                            .coerceAtMost(
                                Int.MAX_VALUE.toLong(),
                            ).toInt(),
                        listenedMs = existing.listenedMs +
                            row.listenedMs,
                        appMs = existing.appMs + row.appMs,
                        carMs = existing.carMs + row.carMs,
                        unknownMs = existing.unknownMs +
                            row.unknownMs,
                    ),
                )
            }
        }
        return byKey.values.sortedWith(
            compareBy<ListeningDailyRecord> { it.epochDay }
                .thenBy { it.category.ordinal }
                .thenBy { it.songId }
                .thenBy { it.videoId },
        )
    }

    /**
     * One row's split made honest: buckets clamped to
     * [0, one day]; listened time with no bucket lands in
     * UNKNOWN; buckets above the stated total raise the
     * total; anything past one day is trimmed from
     * UNKNOWN first, then CAR, then APP, so a proven
     * source is the last thing a cap can erase.
     */
    private fun reconcile(
        row: ListeningDailyRecord,
    ): ListeningDailyRecord {
        var app = row.appMs.coerceIn(0L, MAX_DAY_MS)
        var car = row.carMs.coerceIn(0L, MAX_DAY_MS)
        var unknown = row.unknownMs.coerceIn(0L, MAX_DAY_MS)
        val stated = row.listenedMs.coerceIn(0L, MAX_DAY_MS)
        val split = app + car + unknown
        if (split < stated) unknown += stated - split
        var excess = app + car + unknown - MAX_DAY_MS
        if (excess > 0L) {
            val fromUnknown = minOf(unknown, excess)
            unknown -= fromUnknown
            excess -= fromUnknown
            val fromCar = minOf(car, excess)
            car -= fromCar
            excess -= fromCar
            app -= minOf(app, excess)
        }
        return row.copy(
            plays = row.plays.coerceAtLeast(0),
            listenedMs = app + car + unknown,
            appMs = app,
            carMs = car,
            unknownMs = unknown,
        )
    }
}

/**
 * Phone-only file store for the ledger:
 * `noBackupFilesDir/listening-ledger.tsv`, so Android
 * auto-backup, device transfer and the app's own backup
 * never see it. Every operation is synchronized on one
 * process-wide lock (the playback service and any UI
 * reader may hold different store instances), writes go
 * to a temp file in the same directory and rename over
 * the ledger, and corrupt lines are skipped on read
 * instead of failing the whole history. A file that
 * exists but cannot be read at all fails closed:
 * mutators write nothing rather than overwrite an
 * unreadable history as if it were empty; only the
 * user's explicit learning reset ([clear]) rebuilds it.
 */
class ListeningLedgerStore internal constructor(
    private val file: File,
    private val todayEpochDay: () -> Long,
) {

    constructor(context: Context) : this(
        File(context.noBackupFilesDir, FILE_NAME),
        { todayEpochDayNow() },
    )

    /** All kept rows, oldest first; empty when none/unreadable. */
    fun records(): List<ListeningDailyRecord> =
        synchronized(LOCK) { readLocked() ?: emptyList() }

    /** One real play start, today. False = nothing written. */
    fun recordPlay(
        songId: Long,
        videoId: String,
        category: ContentCategory,
    ): Boolean = synchronized(LOCK) {
        val today = todayEpochDay()
        val current = readLocked() ?: return@synchronized false
        writeLocked(
            ListeningLedgerPolicy.addPlay(
                current, today, songId, videoId, category,
            ),
            today,
        )
    }

    /** [ms] of measured listening today. False = nothing written. */
    fun addListened(
        songId: Long,
        videoId: String,
        category: ContentCategory,
        ms: Long,
        source: ListeningSource,
    ): Boolean = addListened(
        songId, videoId, category, ms, source, todayEpochDay(),
    )

    /**
     * [ms] of measured listening on [epochDay] (the day
     * it was heard, which a midnight-crossing segment
     * splits before calling). False = nothing written.
     */
    fun addListened(
        songId: Long,
        videoId: String,
        category: ContentCategory,
        ms: Long,
        source: ListeningSource,
        epochDay: Long,
    ): Boolean = synchronized(LOCK) {
        if (ms <= 0L) return@synchronized false
        val current = readLocked() ?: return@synchronized false
        writeLocked(
            ListeningLedgerPolicy.addListened(
                current, epochDay, songId, videoId,
                category, ms, source,
            ),
            todayEpochDay(),
        )
    }

    /**
     * Forget the whole ledger (learning reset). Only this
     * file (and its temp sibling) is removed — never the
     * library, settings or goal history. True when the
     * ledger is gone afterwards.
     */
    fun clear(): Boolean = synchronized(LOCK) {
        val tmpGone = !tmpFile().exists() || tmpFile().delete()
        val gone = !file.exists() || file.delete()
        tmpGone && gone
    }

    /** Null = file exists but could not be read (fail closed). */
    private fun readLocked(): List<ListeningDailyRecord>? {
        if (!file.isFile) return emptyList()
        val text = runCatching { file.readText() }
            .getOrNull() ?: return null
        return ListeningLedgerPolicy.decode(
            text, todayEpochDay(),
        )
    }

    private fun writeLocked(
        records: List<ListeningDailyRecord>,
        today: Long,
    ): Boolean {
        val text = ListeningLedgerPolicy.encode(records, today)
        val dir = file.parentFile ?: return false
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val tmp = tmpFile()
        val written = runCatching {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            true
        }.getOrDefault(false)
        if (!written) {
            runCatching { tmp.delete() }
            return false
        }
        if (tmp.renameTo(file)) return true
        // Rename refused (rare): fall back to a direct
        // write so the credit is not lost, then clean up.
        val direct = runCatching {
            file.writeText(text)
            true
        }.getOrDefault(false)
        runCatching { tmp.delete() }
        return direct
    }

    private fun tmpFile(): File =
        File(file.parentFile, file.name + ".tmp")

    companion object {
        const val FILE_NAME = "listening-ledger.tsv"

        /** One lock for every store instance in the process. */
        private val LOCK = Any()
    }
}

/** The user's local today, never UTC's. */
private fun todayEpochDayNow(): Long {
    val now = Calendar.getInstance()
    return ListeningGoals.epochDay(
        now.get(Calendar.YEAR),
        now.get(Calendar.MONTH) + 1,
        now.get(Calendar.DAY_OF_MONTH),
    )
}

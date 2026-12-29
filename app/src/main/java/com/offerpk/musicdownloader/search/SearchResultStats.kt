package com.offerpk.musicdownloader.search

import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Pure rules for the numbers under a YouTube search result
 * (v2.90): total views, likes and how old the upload is.
 *
 * Search itself stays one fast flat listing, which already
 * carries the view count. Likes and the upload date are fetched
 * afterwards in small batches and merged in here, so the list
 * appears at once and each row fills in when its real numbers
 * arrive. Anything YouTube does not report stays null and is
 * simply not shown — never guessed and never shown as 0.
 */
object SearchResultStats {

    /** Real numbers for one video; null = not reported. */
    data class VideoStats(
        val viewCount: Long? = null,
        val likeCount: Long? = null,
        val uploadDateMs: Long? = null,
    )

    /**
     * Most-viewed first (babar's rule: the top-views song on
     * top). A result whose views YouTube did not report goes
     * below every result with a real count — unknown is never
     * treated as 0 or invented. Equal counts (and unknowns
     * among themselves) keep YouTube's own search order.
     */
    fun sortedByViews(results: List<SearchResult>): List<SearchResult> =
        results.withIndex()
            .sortedWith(
                compareBy<IndexedValue<SearchResult>> {
                    if (it.value.viewCount == null) 1 else 0
                }.thenByDescending { it.value.viewCount ?: Long.MIN_VALUE }
                    .thenBy { it.index },
            )
            .map { it.value }

    /** Online search order (v4.32); unknown always last. */
    enum class SearchSort { ORIGINAL, VIEWS, NEWEST, SHORTEST }

    fun sorted(
        results: List<SearchResult>,
        sort: SearchSort,
    ): List<SearchResult> = when (sort) {
        SearchSort.VIEWS -> sortedByViews(results)
        SearchSort.ORIGINAL -> results.withIndex()
            .sortedWith(
                compareBy<IndexedValue<SearchResult>> {
                    if (it.value.originalIndex < 0) 1 else 0
                }.thenBy { it.value.originalIndex }
                    .thenBy { it.index },
            ).map { it.value }
        SearchSort.NEWEST -> results.withIndex()
            .sortedWith(
                compareBy<IndexedValue<SearchResult>> {
                    if (it.value.uploadDateMs == null) 1 else 0
                }.thenByDescending {
                    it.value.uploadDateMs ?: Long.MIN_VALUE
                }.thenBy {
                    it.value.originalIndex
                        .takeIf { idx -> idx >= 0 }
                        ?: Int.MAX_VALUE
                }.thenBy { it.index },
            ).map { it.value }
        SearchSort.SHORTEST -> results.withIndex()
            .sortedWith(
                compareBy<IndexedValue<SearchResult>> {
                    if (it.value.durationSec <= 0L) 1 else 0
                }.thenBy { it.value.durationSec }
                    .thenBy {
                        it.value.originalIndex
                            .takeIf { idx -> idx >= 0 }
                            ?: Int.MAX_VALUE
                    }.thenBy { it.index },
            ).map { it.value }
    }

    /**
     * Fold fetched [stats] into [results] by video id, in
     * place (v4.44): the order the user first saw is frozen,
     * so a stats batch filling in likes/dates/views never
     * moves a row under their thumb. Re-sorting happens
     * only on a new search or a sort-chip tap, where the
     * user asked for a new order. A null in [stats] never
     * erases a number already known.
     */
    fun merge(
        results: List<SearchResult>,
        stats: Map<String, VideoStats>,
    ): List<SearchResult> {
        if (stats.isEmpty()) return results
        return results.map { result ->
            val fetched = stats[result.videoId]
                ?: return@map result
            result.copy(
                viewCount = fetched.viewCount ?: result.viewCount,
                likeCount = fetched.likeCount ?: result.likeCount,
                uploadDateMs = fetched.uploadDateMs
                    ?: result.uploadDateMs,
            )
        }
    }

    /**
     * The frozen first-paint order applied to fresh result
     * objects (v4.44): rows keep the places [frozenIds]
     * gave them while their numbers update. Only used
     * when the membership is unchanged; a different set
     * of ids is a different list and returns null so the
     * caller sorts it as new.
     */
    fun applyFrozenOrder(
        frozenIds: List<String>,
        results: List<SearchResult>,
    ): List<SearchResult>? {
        if (frozenIds.size != results.size) return null
        val byId = results.associateBy { it.videoId }
        if (byId.size != results.size) return null
        if (frozenIds.any { it !in byId }) return null
        return frozenIds.map { byId.getValue(it) }
    }

    /**
     * One line of the stats fetch: tab-separated
     * id / view_count / like_count / upload_date / timestamp,
     * with yt-dlp's "NA" for anything not reported. Returns
     * the video id to its stats, or null for a line that is
     * not a stats line at all.
     */
    fun parseStatsLine(line: String): Pair<String, VideoStats>? {
        val fields = line.trim().split('\t')
        if (fields.size != 5) return null
        val videoId = fields[0].trim()
        if (videoId.isEmpty() || videoId == "NA") return null
        return videoId to VideoStats(
            viewCount = countOrNull(fields[1]),
            likeCount = countOrNull(fields[2]),
            uploadDateMs = uploadDateMs(fields[3], fields[4]),
        )
    }

    /** A reported count, or null for "NA"/blank/negative. */
    private fun countOrNull(raw: String): Long? =
        raw.trim().toLongOrNull()?.takeIf { it >= 0L }

    /**
     * Upload instant from yt-dlp's two spellings: the exact
     * [timestamp] (epoch seconds) when present, else the
     * [uploadDate] day ("yyyyMMdd", UTC) at its start. Null
     * when neither is usable — the age is then not shown.
     */
    fun uploadDateMs(uploadDate: String, timestamp: String): Long? {
        timestamp.trim().toLongOrNull()
            ?.takeIf { it > 0L }
            ?.let { return it * 1000L }
        val digits = uploadDate.trim()
        if (digits.length != 8 || !digits.all { it.isDigit() }) {
            return null
        }
        return try {
            LocalDate.of(
                digits.substring(0, 4).toInt(),
                digits.substring(4, 6).toInt(),
                digits.substring(6, 8).toInt(),
            ).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    /** How old an upload is, in the unit a person would say. */
    enum class AgeUnit { TODAY, DAYS, MONTHS, YEARS }

    data class Age(val unit: AgeUnit, val count: Int)

    /**
     * Calendar age of an upload: "today", then days, then
     * whole calendar months ("1 month old", "6 months old"),
     * then whole years. A future-dated upload (clock skew)
     * reads as today, never as a negative age.
     */
    fun age(uploadDateMs: Long, nowMs: Long): Age {
        val zone = ZoneId.systemDefault()
        val uploaded = Instant.ofEpochMilli(uploadDateMs)
            .atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs)
            .atZone(zone).toLocalDate()
        if (!uploaded.isBefore(today)) return Age(AgeUnit.TODAY, 0)
        val period = Period.between(uploaded, today)
        val months = period.years * 12 + period.months
        return when {
            months >= 12 -> Age(AgeUnit.YEARS, months / 12)
            months >= 1 -> Age(AgeUnit.MONTHS, months)
            else -> Age(AgeUnit.DAYS, period.days.coerceAtLeast(1))
        }
    }
}

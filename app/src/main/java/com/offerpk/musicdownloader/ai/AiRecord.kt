package com.offerpk.musicdownloader.ai

import android.content.Context
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/**
 * AI record (v3.64): a local, phone-only account of every
 * song the AI brought and how the user treated it — source
 * (AI daily + the search used), channel, plays, full plays,
 * skips, like (favourite), kept by choice, removed from the
 * AI section, or deleted from the library.
 *
 * These signals feed tomorrow's five songs and the podcast
 * pick: liked/kept/full-played styles rise, skipped/removed/
 * deleted styles fall. The record never leaves the phone;
 * Gemini only ever sees aggregate counts, never titles,
 * ids or personal data. It is outside backup (noBackup).
 */
data class AiRecordEvent(
    val videoId: String,
    val fullPlays: Int = 0,
    val skips: Int = 0,
    val kept: Boolean = false,
    /** Explicit Keep choice (v4.19); null = never chosen. */
    val keptChoice: Boolean? = null,
    /** Skips before 20% played = clear dislike (v3.68). */
    val earlySkips: Int = 0,
    /** Plays reaching 80%+ = clear like (v3.68). */
    val likedPlays: Int = 0,
    val lastPlayPercent: Int = -1,
    val updatedAtMs: Long = 0L,
    /**
     * Category this event belongs to (v3.70 Boundary).
     * Null = legacy event from before scoping; it is
     * claimed by the first matching entry only, never
     * counted in two sections at once.
     */
    val category: ContentCategory? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("fullPlays", fullPlays)
        .put("skips", skips)
        .put("kept", kept)
        .put(
            "keptChoice",
            when (keptChoice) { true -> 1; false -> 0; null -> -1 },
        )
        .put("earlySkips", earlySkips)
        .put("likedPlays", likedPlays)
        .put("lastPlayPercent", lastPlayPercent)
        .put("updatedAtMs", updatedAtMs)
        .put("category", category?.name ?: "")

    companion object {
        fun fromJson(obj: JSONObject): AiRecordEvent? {
            val id = obj.optString("videoId").trim().take(128)
            if (id.isBlank()) return null
            return AiRecordEvent(
                videoId = id,
                fullPlays = obj.optInt("fullPlays").coerceIn(0, 10_000),
                skips = obj.optInt("skips").coerceIn(0, 10_000),
                kept = obj.optBoolean("kept", false),
                keptChoice = when (obj.optInt("keptChoice", -1)) {
                    1 -> true; 0 -> false; else -> null
                },
                earlySkips = obj.optInt("earlySkips")
                    .coerceIn(0, 10_000),
                likedPlays = obj.optInt("likedPlays")
                    .coerceIn(0, 10_000),
                lastPlayPercent = obj.optInt(
                    "lastPlayPercent", -1,
                ).coerceIn(-1, 100),
                updatedAtMs = obj.optLong("updatedAtMs")
                    .coerceIn(0L, System.currentTimeMillis()),
                category = ContentCategory.parseStrict(
                    obj.optString("category"),
                ),
            )
        }
    }
}

/** One row of the visible AI account, derived + recorded. */
data class AiRecordRow(
    val entry: AiSongEntry,
    val song: Song?,
    val plays: Int,
    val fullPlays: Int,
    val skips: Int,
    val liked: Boolean,
    val kept: Boolean,
    val removed: Boolean,
    val deleted: Boolean,
    /** Removed by 14-day cleanup, not by dislike (v3.69). */
    val cleanupRemoved: Boolean = false,
)

data class AiRecordTotals(
    val total: Int = 0,
    /** Still in the library, not deleted (v3.66 hisaab). */
    val inLibrary: Int = 0,
    val liked: Int = 0,
    val kept: Int = 0,
    val plays: Int = 0,
    val fullPlays: Int = 0,
    val skips: Int = 0,
    val removed: Int = 0,
    val deleted: Int = 0,
    /** 14-day cleanup removals, counted apart (v3.69). */
    val cleanup: Int = 0,
)

object AiRecordPolicy {

    /**
     * v4.06: strong taste signals survive neutral floods.
     * Per-category quota first, then global cap; kept/liked/
     * full/early-skip rank above neutral, newest in class.
     */
    fun retainEvents(
        events: List<AiRecordEvent>,
        max: Int = 5_000,
    ): List<AiRecordEvent> {
        if (max <= 0) return emptyList()
        if (events.size <= max) {
            return events.sortedBy { it.updatedAtMs }
        }
        fun rank(e: AiRecordEvent): Int = when {
            // v4.24: explicit un-keep is a verdict, not
            // neutral — it must survive retention floods.
            e.keptChoice != null || e.kept ||
                e.likedPlays > 0 || e.fullPlays > 0 -> 3
            e.earlySkips > 0 || e.skips > 0 -> 2
            e.lastPlayPercent >= 0 -> 1
            else -> 0
        }
        val perCategory = (max / 4).coerceAtLeast(1)
        val keep = mutableSetOf<Int>()
        events.withIndex().groupBy { it.value.category }
            .values.forEach { rows ->
                rows.sortedWith(
                    compareByDescending<IndexedValue<AiRecordEvent>> {
                        rank(it.value)
                    }.thenByDescending { it.value.updatedAtMs },
                ).take(perCategory).forEach { keep += it.index }
            }
        if (keep.size < max) {
            events.withIndex()
                .filter { it.index !in keep }
                .sortedWith(
                    compareByDescending<IndexedValue<AiRecordEvent>> {
                        rank(it.value)
                    }.thenByDescending { it.value.updatedAtMs },
                ).take(max - keep.size)
                .forEach { keep += it.index }
        }
        return events.filterIndexed { i, _ -> i in keep }
            .sortedBy { it.updatedAtMs }
    }


    fun rows(
        entries: List<AiSongEntry>,
        songs: List<Song>,
        events: List<AiRecordEvent>,
    ): List<AiRecordRow> {
        // (videoId, category) truth (v3.70 Boundary): the
        // same videoId can live in Songs and in Naat as two
        // different library rows; matching by videoId alone
        // credited one section's song, plays and favourite
        // to the other section's hisaab.
        val songByKey = songs.associateBy {
            it.videoId to it.category
        }
        val eventByKey = events
            .filter { it.category != null }
            .associateBy { it.videoId to it.category }
        // Legacy unscoped events are claimed once, by the
        // first entry that matches, so their counts can
        // never land in two sections' totals.
        val legacyById = events
            .filter { it.category == null }
            .associateBy { it.videoId }
            .toMutableMap()
        // One row per (videoId, category) (v4.29): the
        // shared verdict with profiles — latest verdict
        // time, REMOVED tie-break, user removal over
        // cleanup — never double counts and never shows
        // QUEUED where Chief already removed the song.
        val deduped = AiSongsPolicy.dedupeEntries(entries)
        return deduped.map { entry ->
            val song = songByKey[entry.videoId to entry.category.name]
            val event = eventByKey[entry.videoId to entry.category]
                ?: legacyById.remove(entry.videoId)
            AiRecordRow(
                entry = entry,
                song = song,
                plays = song?.playCount?.coerceAtLeast(0) ?: 0,
                fullPlays = event?.fullPlays ?: 0,
                skips = event?.skips ?: 0,
                liked = song?.isFavourite == true,
                // v4.19: explicit choice wins over derived.
                kept = event?.keptChoice ?: (event?.kept == true ||
                    (entry.status == AiSongStatus.DOWNLOADED &&
                        song != null && song.trashedAt == null &&
                        (song.isFavourite || song.playCount > 0))),
                removed = entry.status == AiSongStatus.REMOVED,
                cleanupRemoved = entry.status ==
                    AiSongStatus.REMOVED &&
                    entry.removedReason ==
                    AiSongEntry.REASON_CLEANUP,
                deleted = song?.trashedAt != null ||
                    (entry.status == AiSongStatus.DOWNLOADED &&
                        song == null),
            )
        }
    }

    fun totals(rows: List<AiRecordRow>): AiRecordTotals = AiRecordTotals(
        total = rows.size,
        inLibrary = rows.count { it.song != null && !it.deleted },
        liked = rows.count { it.liked },
        kept = rows.count { it.kept && !it.removed && !it.deleted },
        plays = rows.sumOf { it.plays },
        fullPlays = rows.sumOf { it.fullPlays },
        skips = rows.sumOf { it.skips },
        removed = rows.count { it.removed && !it.cleanupRemoved },
        deleted = rows.count { it.deleted },
        cleanup = rows.count { it.cleanupRemoved },
    )

    /**
     * Style signal for one library song from its record:
     * full plays and keeping raise it, skips lower it.
     */
    fun signalWeight(event: AiRecordEvent?): Double {
        if (event == null) return 0.0
        // v4.26 diminishing returns: one mega-played (or
        // mega-skipped) song must not drown every other
        // taste signal. First plays keep their old weight;
        // repeats add less and less. Sign never flips.
        fun diminishing(count: Int, per: Double): Double =
            per * sqrt(count.coerceAtLeast(0).toDouble())
        return diminishing(event.fullPlays, 3.0) -
            diminishing(event.skips, 2.0) +
            diminishing(event.likedPlays, 3.0) -
            diminishing(event.earlySkips, 3.0) +
            // v4.21: explicit un-keep wins over stale kept.
            // v4.22: explicit un-keep is negative evidence,
            // not neutral.
            when (event.keptChoice) {
                true -> 4.0
                false -> -4.0
                null -> if (event.kept) 4.0 else 0.0
            }
    }

    /**
     * Category move (v3.71): merge two record events for
     * the same song into [to] — counts add, kept is OR,
     * the newest play percent wins. Nothing is lost and
     * the moved song carries no deleted penalty.
     */
    fun mergeEvents(
        a: AiRecordEvent,
        b: AiRecordEvent,
        to: ContentCategory,
    ): AiRecordEvent {
        val newest = if (a.updatedAtMs >= b.updatedAtMs) a else b
        return AiRecordEvent(
            videoId = a.videoId,
            fullPlays = (a.fullPlays + b.fullPlays).coerceIn(0, 10_000),
            skips = (a.skips + b.skips).coerceIn(0, 10_000),
            kept = newest.keptChoice ?: (a.kept || b.kept),
            keptChoice = newest.keptChoice ?: a.keptChoice ?: b.keptChoice,
            earlySkips = (a.earlySkips + b.earlySkips).coerceIn(0, 10_000),
            likedPlays = (a.likedPlays + b.likedPlays).coerceIn(0, 10_000),
            lastPlayPercent = newest.lastPlayPercent,
            updatedAtMs = maxOf(a.updatedAtMs, b.updatedAtMs),
            category = to,
        )
    }

    /**
     * Move [videoId]'s event from [from] to [to]. A legacy
     * unscoped event is claimed by the move (it was this
     * song's hisaab); an event already in [to] merges.
     * Other songs and other sections are untouched.
     */
    fun migrateCategory(
        events: List<AiRecordEvent>,
        videoId: String,
        from: ContentCategory,
        to: ContentCategory,
    ): List<AiRecordEvent> {
        if (from == to || videoId.isBlank()) return events
        val moving = events.filter {
            it.videoId == videoId &&
                (it.category == from || it.category == null)
        }
        if (moving.isEmpty()) return events
        val existing = events.filter {
            it.videoId == videoId && it.category == to
        }
        val rest = events.filter {
            !(it.videoId == videoId &&
                (it.category == from || it.category == null ||
                    it.category == to))
        }
        val merged = (moving + existing)
            .reduce { acc, event -> mergeEvents(acc, event, to) }
        return rest + merged
    }

    /** Aggregate counts only — safe for a Gemini summary. */
    fun summaryForGemini(totals: AiRecordTotals): String =
        "AI record counts: brought ${totals.total}, " +
            "in library ${totals.inLibrary}, " +
            "liked ${totals.liked}, kept ${totals.kept}, " +
            "plays ${totals.plays}, full ${totals.fullPlays}, " +
            "skipped ${totals.skips}, removed ${totals.removed}, " +
            "deleted ${totals.deleted}"
}

class AiRecordStore(context: Context) {

    private val dir = File(context.noBackupFilesDir, "ai")
    private val file: File get() = File(dir, "ai-record.json")

    fun load(): List<AiRecordEvent> =
        loadChecked() ?: emptyList()

    /**
     * Like [load], but null when the store exists and
     * cannot be read (v4.43) — kept/played/removed
     * hisaab we cannot see is not "no hisaab", and no
     * mutator may overwrite it from the empty
     * fallback. Only explicit Reset clears it.
     */
    fun loadChecked(): List<AiRecordEvent>? {
        val text = when (
            val outcome = AiVault.readOutcome(
                file, ::isValidSchema,
            )
        ) {
            is AiVault.ReadOutcome.Absent ->
                return emptyList()
            is AiVault.ReadOutcome.Unreadable -> return null
            is AiVault.ReadOutcome.Text -> outcome.text
        }
        return runCatching {
            val array = JSONObject(text).optJSONArray("events")
                ?: JSONArray()
            buildList {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)
                        ?.let { AiRecordEvent.fromJson(it) }
                        ?.let { add(it) }
                }
            }.let { dedupeEvents(it) }
                .let { AiRecordPolicy.retainEvents(it, MAX_EVENTS) }
        }.getOrNull()
    }

    private fun save(
        events: List<AiRecordEvent>,
    ): AiVault.WriteResult = AiVault.locked {
        // Fail-closed (v4.43), see loadChecked.
        if (loadChecked() == null) {
            return@locked AiVault.storeUnreadable()
        }
        val root = JSONObject().put(
            "events",
            JSONArray().apply {
                AiRecordPolicy.retainEvents(events, MAX_EVENTS).forEach {
                    put(it.toJson())
                }
            },
        )
        AiVault.writeResult(
            file, root.toString(), ::isValidSchema,
        )
    }

    private fun update(
        videoId: String,
        category: ContentCategory?,
        change: (AiRecordEvent) -> AiRecordEvent,
    ) {
        // v3.97: same id shape as fromJson, so a long or
        // padded id cannot become a second event on reload.
        val id = videoId.trim().take(128)
        if (id.isBlank()) return
        AiVault.locked { updateLocked(id, category, change) }
    }

    private fun updateLocked(
        videoId: String,
        category: ContentCategory?,
        change: (AiRecordEvent) -> AiRecordEvent,
    ) {
        // v4.43: no play/skip/kept write over an
        // unreadable record — it would erase the
        // whole hisaab behind one new event.
        val events = (loadChecked() ?: return)
            .toMutableList()
        // Exact (videoId, category) first; a legacy
        // unscoped event is adopted and re-scoped by the
        // first categorised update, so from then on the
        // two sections keep separate hisaab.
        var index = events.indexOfFirst {
            it.videoId == videoId && it.category == category
        }
        if (index < 0 && category != null) {
            index = events.indexOfFirst {
                it.videoId == videoId && it.category == null
            }
        }
        val current = if (index >= 0) {
            events[index]
        } else {
            AiRecordEvent(videoId = videoId, category = category)
        }
        val updated = change(current).copy(
            updatedAtMs = System.currentTimeMillis(),
            category = category ?: current.category,
        )
        if (index >= 0) events.removeAt(index)
        events += updated
        save(events)
    }

    fun recordFullPlay(
        videoId: String,
        category: ContentCategory? = null,
    ) = update(videoId, category) {
        it.copy(fullPlays = (it.fullPlays + 1).coerceIn(0, 10_000))
    }

    fun recordSkip(
        videoId: String,
        category: ContentCategory? = null,
    ) = update(videoId, category) {
        it.copy(skips = (it.skips + 1).coerceIn(0, 10_000))
    }

    /**
     * Play-percent outcome (v3.68): before 20% is a clear
     * dislike, 80%+ a clear like, between is mild.
     */
    fun recordPlayPercent(
        videoId: String,
        percent: Int,
        category: ContentCategory? = null,
    ) = update(videoId, category) { event ->
            val verdict =
                AiGeminiIdeasPolicy.playPercentVerdict(percent)
            event.copy(
                earlySkips = (event.earlySkips +
                    if (verdict < 0) 1 else 0).coerceIn(0, 10_000),
                likedPlays = (event.likedPlays +
                    if (verdict > 0) 1 else 0).coerceIn(0, 10_000),
                lastPlayPercent = percent.coerceIn(0, 100),
            )
        }

    fun setKept(
        videoId: String,
        kept: Boolean,
        category: ContentCategory? = null,
    ) = update(videoId, category) {
        it.copy(kept = kept, keptChoice = kept)
    }

    /** Category move hook (v3.71); see policy above. */
    fun migrateCategory(
        videoId: String,
        from: ContentCategory,
        to: ContentCategory,
    ) {
        if (from == to || videoId.isBlank()) return
        AiVault.locked {
            val events = loadChecked() ?: return@locked
            val moved = AiRecordPolicy.migrateCategory(
                events, videoId, from, to,
            )
            if (moved != events) save(moved)
        }
    }

    fun reset(): Boolean = AiVault.delete(file)

    companion object {
        /** Schema check (v3.70): events must be an array. */
        internal fun isValidSchema(text: String): Boolean {
            val root = runCatching { JSONObject(text) }
                .getOrNull() ?: return false
            return root.optJSONArray("events") != null
        }

        private const val MAX_EVENTS = 5_000

        /**
         * v3.97: a hand-edited/corrupt file can carry two
         * events for one (videoId, category); merge them
         * (counts add) so a stale twin never wins the
         * hisaab and nothing is deleted.
         */
        internal fun dedupeEvents(
            events: List<AiRecordEvent>,
        ): List<AiRecordEvent> {
            val byKey = LinkedHashMap<Pair<String, ContentCategory?>, AiRecordEvent>()
            for (event in events) {
                val key = event.videoId to event.category
                val prior = byKey[key]
                byKey[key] = if (prior == null) {
                    event
                } else {
                    AiRecordPolicy.mergeEvents(
                        prior, event,
                        event.category ?: ContentCategory.SONGS,
                    ).copy(category = event.category)
                }
            }
            return byKey.values.toList()
        }
    }
}

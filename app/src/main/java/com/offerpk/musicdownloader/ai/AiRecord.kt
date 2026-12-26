package com.offerpk.musicdownloader.ai

import android.content.Context
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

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
    /** Skips before 20% played = clear dislike (v3.68). */
    val earlySkips: Int = 0,
    /** Plays reaching 80%+ = clear like (v3.68). */
    val likedPlays: Int = 0,
    val lastPlayPercent: Int = -1,
    val updatedAtMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("videoId", videoId)
        .put("fullPlays", fullPlays)
        .put("skips", skips)
        .put("kept", kept)
        .put("earlySkips", earlySkips)
        .put("likedPlays", likedPlays)
        .put("lastPlayPercent", lastPlayPercent)
        .put("updatedAtMs", updatedAtMs)

    companion object {
        fun fromJson(obj: JSONObject): AiRecordEvent? {
            val id = obj.optString("videoId").trim()
            if (id.isBlank()) return null
            return AiRecordEvent(
                videoId = id,
                fullPlays = obj.optInt("fullPlays").coerceAtLeast(0),
                skips = obj.optInt("skips").coerceAtLeast(0),
                kept = obj.optBoolean("kept", false),
                earlySkips = obj.optInt("earlySkips")
                    .coerceAtLeast(0),
                likedPlays = obj.optInt("likedPlays")
                    .coerceAtLeast(0),
                lastPlayPercent = obj.optInt(
                    "lastPlayPercent", -1,
                ).coerceIn(-1, 100),
                updatedAtMs = obj.optLong("updatedAtMs"),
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

    fun rows(
        entries: List<AiSongEntry>,
        songs: List<Song>,
        events: List<AiRecordEvent>,
    ): List<AiRecordRow> {
        val songById = songs.associateBy { it.videoId }
        val eventById = events.associateBy { it.videoId }
        return entries.map { entry ->
            val song = songById[entry.videoId]
            val event = eventById[entry.videoId]
            AiRecordRow(
                entry = entry,
                song = song,
                plays = song?.playCount?.coerceAtLeast(0) ?: 0,
                fullPlays = event?.fullPlays ?: 0,
                skips = event?.skips ?: 0,
                liked = song?.isFavourite == true,
                kept = event?.kept == true ||
                    (entry.status == AiSongStatus.DOWNLOADED &&
                        song != null && song.trashedAt == null &&
                        (song.isFavourite || song.playCount > 0)),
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
        return event.fullPlays * 3.0 - event.skips * 2.0 +
            event.likedPlays * 3.0 - event.earlySkips * 3.0 +
            if (event.kept) 4.0 else 0.0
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

    fun load(): List<AiRecordEvent> {
        val text = AiVault.read(file) { candidate ->
            runCatching { JSONObject(candidate) }.isSuccess
        } ?: return emptyList()
        return runCatching {
            val array = JSONObject(text).optJSONArray("events")
                ?: JSONArray()
            buildList {
                for (i in 0 until array.length()) {
                    array.optJSONObject(i)
                        ?.let { AiRecordEvent.fromJson(it) }
                        ?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun save(events: List<AiRecordEvent>) {
        val root = JSONObject().put(
            "events",
            JSONArray().apply {
                events.takeLast(MAX_EVENTS).forEach {
                    put(it.toJson())
                }
            },
        )
        AiVault.write(file, root.toString())
    }

    private fun update(
        videoId: String,
        change: (AiRecordEvent) -> AiRecordEvent,
    ) {
        if (videoId.isBlank()) return
        AiVault.locked { updateLocked(videoId, change) }
    }

    private fun updateLocked(
        videoId: String,
        change: (AiRecordEvent) -> AiRecordEvent,
    ) {
        val events = load().toMutableList()
        val index = events.indexOfFirst { it.videoId == videoId }
        val current = if (index >= 0) {
            events[index]
        } else {
            AiRecordEvent(videoId = videoId)
        }
        val updated = change(current).copy(
            updatedAtMs = System.currentTimeMillis(),
        )
        if (index >= 0) events[index] = updated else events += updated
        save(events)
    }

    fun recordFullPlay(videoId: String) =
        update(videoId) { it.copy(fullPlays = it.fullPlays + 1) }

    fun recordSkip(videoId: String) =
        update(videoId) { it.copy(skips = it.skips + 1) }

    /**
     * Play-percent outcome (v3.68): before 20% is a clear
     * dislike, 80%+ a clear like, between is mild.
     */
    fun recordPlayPercent(videoId: String, percent: Int) =
        update(videoId) { event ->
            val verdict =
                AiGeminiIdeasPolicy.playPercentVerdict(percent)
            event.copy(
                earlySkips = event.earlySkips +
                    if (verdict < 0) 1 else 0,
                likedPlays = event.likedPlays +
                    if (verdict > 0) 1 else 0,
                lastPlayPercent = percent.coerceIn(0, 100),
            )
        }

    fun setKept(videoId: String, kept: Boolean) =
        update(videoId) { it.copy(kept = kept) }

    fun reset() {
        AiVault.delete(file)
    }

    private companion object {
        const val MAX_EVENTS = 1000
    }
}

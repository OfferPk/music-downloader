package com.offerpk.musicdownloader.playback

import android.content.Context
import com.offerpk.musicdownloader.ai.AiVault
import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File

/**
 * Auto-DJ played-artist history (v3.73): the trailing
 * same-artist run per category, so a cold start does not
 * open with a third track by the artist the last session
 * ended on. Phone-only in noBackup storage through the
 * vault's atomic last-good write; never in backup export,
 * GitHub or Gemini. Only the normalized artist key, its
 * run count and a timestamp are kept — no titles, ids or
 * taste profile. A corrupt file falls back to empty
 * history (the vault quarantines it); planning never
 * crashes and never crosses categories.
 */
data class AutoDjHistory(
    val category: ContentCategory,
    val artistKey: String,
    val runCount: Int,
    val updatedAtMs: Long,
)

object AutoDjHistoryPolicy {

    const val MAX_ARTIST_KEY_CHARS: Int = 120
    const val MAX_RUN_COUNT: Int = 99

    /** Same identity rule as the planner's diversity. */
    fun artistKey(artist: String?): String? =
        artist?.trim()?.lowercase()
            ?.replace(Regex("\\s+"), " ")
            ?.take(MAX_ARTIST_KEY_CHARS)
            ?.ifEmpty { null }

    /**
     * Record one actually-played Auto-DJ track. A blank
     * artist breaks the run for that category (unknown
     * never blocks); other categories are untouched.
     */
    fun record(
        current: Map<ContentCategory, AutoDjHistory>,
        category: ContentCategory,
        artist: String?,
        nowMs: Long,
    ): Map<ContentCategory, AutoDjHistory> {
        val key = artistKey(artist)
            ?: return current - category
        val previous = current[category]
        val run = if (previous?.artistKey == key) {
            (previous.runCount + 1).coerceAtMost(MAX_RUN_COUNT)
        } else {
            1
        }
        return current + (category to AutoDjHistory(
            category = category,
            artistKey = key,
            runCount = run,
            updatedAtMs = nowMs.coerceAtLeast(0L),
        ))
    }

    fun encode(
        history: Map<ContentCategory, AutoDjHistory>,
    ): String {
        val lines = history.values
            .sortedBy { it.category.ordinal }
            .map { entry ->
                listOf(
                    entry.category.name,
                    entry.runCount.coerceIn(1, MAX_RUN_COUNT)
                        .toString(),
                    entry.updatedAtMs.coerceAtLeast(0L).toString(),
                    escape(entry.artistKey),
                ).joinToString("|")
            }
        return (listOf("v1") + lines).joinToString("\n")
    }

    /** Tolerant decode: bad lines drop, never a crash. */
    fun decode(
        raw: String?,
    ): Map<ContentCategory, AutoDjHistory> {
        if (raw.isNullOrBlank()) return emptyMap()
        val lines = raw.lines()
        if (lines.firstOrNull()?.trim() != "v1") {
            return emptyMap()
        }
        val out = LinkedHashMap<ContentCategory, AutoDjHistory>()
        lines.drop(1).forEach { line ->
            val parts = line.split("|")
            if (parts.size != 4) return@forEach
            val category = ContentCategory.entries
                .firstOrNull { it.name == parts[0] }
                ?: return@forEach
            val run = parts[1].toIntOrNull()
                ?.takeIf { it in 1..MAX_RUN_COUNT }
                ?: return@forEach
            val at = parts[2].toLongOrNull()
                ?.takeIf { it >= 0L } ?: return@forEach
            val key = artistKey(unescape(parts[3]))
                ?: return@forEach
            out[category] = AutoDjHistory(
                category, key, run, at,
            )
        }
        return out
    }

    fun isValid(raw: String): Boolean =
        raw.lineSequence().firstOrNull()?.trim() == "v1"

    private fun escape(value: String): String = value
        .replace("%", "%25")
        .replace("|", "%7C")
        .replace("\n", "%0A")
        .replace("\r", "%0D")

    private fun unescape(value: String): String = value
        .replace("%0D", "\r")
        .replace("%0A", "\n")
        .replace("%7C", "|")
        .replace("%25", "%")
}

/** File store over the vault; see [AutoDjHistory]. */
class AutoDjHistoryStore(context: Context) {

    private val file = File(
        context.noBackupFilesDir,
        "autodj_history.json",
    )

    fun load(): Map<ContentCategory, AutoDjHistory> =
        AutoDjHistoryPolicy.decode(
            AiVault.read(file) { AutoDjHistoryPolicy.isValid(it) },
        )

    fun historyFor(
        category: ContentCategory,
    ): AutoDjHistory? = load()[category]

    /** Record a played track; write failure is silent. */
    fun record(
        category: ContentCategory,
        artist: String?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        AiVault.locked {
            val updated = AutoDjHistoryPolicy.record(
                load(), category, artist, nowMs,
            )
            AiVault.writeResult(
                file,
                AutoDjHistoryPolicy.encode(updated),
            ) { AutoDjHistoryPolicy.isValid(it) }
        }
    }
}

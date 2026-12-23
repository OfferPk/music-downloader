package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Paste-to-download decision (v3.62). Pure and side-effect free:
 * it only reads [BatchLinkIntake]'s verdict, so link recognition,
 * normalisation, private-link protection and category choice stay
 * in the one place that already owned them. Nothing here opens,
 * fetches or queues a link — the screens act on the decision with
 * the existing engines, whose queue/duplicate/gate rules are
 * unchanged.
 */
sealed interface PasteAutoDownloadDecision {
    /** One READY YouTube/TikTok link: queue it now via [intake]. */
    data class Start(val intake: BatchIntakeResult) :
        PasteAutoDownloadDecision

    /** One playlist link: keep the existing playlist preview. */
    data class OpenPlaylistPreview(val url: String) :
        PasteAutoDownloadDecision

    /** Same link submitted moments ago: do not submit it twice. */
    data object Duplicate : PasteAutoDownloadDecision

    /** Not a complete YouTube/TikTok video link: say so, start nothing. */
    data object Invalid : PasteAutoDownloadDecision

    /** Several links: keep the existing batch preview + button. */
    data object BatchPreview : PasteAutoDownloadDecision

    /** Another platform: keep its existing manual flow untouched. */
    data object ManualOnly : PasteAutoDownloadDecision

    /** Nothing to do (blank text, or no link at all in a caption). */
    data object Ignore : PasteAutoDownloadDecision
}

object PasteAutoDownloadPolicy {

    /**
     * Double-paste guard window. Inside it the same normalized link
     * is never submitted twice; after it the existing engines'
     * queue/library duplicate rules decide, so a retry after a
     * failure stays possible.
     */
    const val DUPLICATE_GUARD_MS = 3_000L

    /**
     * Decide what an explicit paste of [text] should do.
     * [lastSubmittedKey]/[lastSubmittedAtMs] are the screen's memory
     * of its last auto-submit; [nowMs] is injected for tests.
     */
    fun decide(
        text: String,
        category: ContentCategory? = null,
        lastSubmittedKey: String? = null,
        lastSubmittedAtMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ): PasteAutoDownloadDecision {
        if (text.isBlank()) return PasteAutoDownloadDecision.Ignore
        val intake = BatchLinkIntake.parse(text, category)
        if (intake.items.isEmpty()) {
            // Plain words / an incomplete link with no recognisable
            // host: a clear message, never a download.
            return PasteAutoDownloadDecision.Invalid
        }
        if (intake.items.size > 1 || intake.truncatedCount > 0) {
            return PasteAutoDownloadDecision.BatchPreview
        }
        val item = intake.items.single()
        if (item.status != BatchLinkStatus.READY ||
            item.normalizedUrl == null
        ) {
            return PasteAutoDownloadDecision.Invalid
        }
        // Only YouTube/TikTok auto-start in this limited change;
        // Facebook/Instagram/Web keep their existing manual flow.
        if (item.platform != BatchPlatform.YOUTUBE &&
            item.platform != BatchPlatform.TIKTOK
        ) {
            return PasteAutoDownloadDecision.ManualOnly
        }
        if (item.isPlaylist) {
            return PasteAutoDownloadDecision.OpenPlaylistPreview(
                item.normalizedUrl,
            )
        }
        if (item.normalizedUrl == lastSubmittedKey &&
            nowMs - lastSubmittedAtMs in 0 until DUPLICATE_GUARD_MS
        ) {
            return PasteAutoDownloadDecision.Duplicate
        }
        return PasteAutoDownloadDecision.Start(intake)
    }

    /** Normalized key to remember after a [PasteAutoDownloadDecision.Start]. */
    fun submittedKey(decision: PasteAutoDownloadDecision): String? =
        (decision as? PasteAutoDownloadDecision.Start)
            ?.intake?.readyItems?.singleOrNull()?.normalizedUrl

    /**
     * True when a text-field change looks like a paste of a link
     * rather than typing: one change inserted a chunk that itself
     * holds a recognisable link. Typing letter by letter, deleting,
     * cursor moves and restored field text never qualify, so a
     * half-typed link can never start a download.
     */
    fun isLinkPaste(oldValue: String, newValue: String): Boolean {
        if (newValue.length <= oldValue.length) return false
        val inserted = insertedChunk(oldValue, newValue)
        if (inserted.length < MIN_PASTE_CHUNK) return false
        return BatchLinkIntake.parse(inserted).items.isNotEmpty()
    }

    private const val MIN_PASTE_CHUNK = 8

    /** The text one change inserted (common prefix/suffix removed). */
    private fun insertedChunk(oldValue: String, newValue: String): String {
        var prefix = 0
        val maxPrefix = minOf(oldValue.length, newValue.length)
        while (prefix < maxPrefix &&
            oldValue[prefix] == newValue[prefix]
        ) prefix++
        var suffix = 0
        val maxSuffix = minOf(
            oldValue.length - prefix,
            newValue.length - prefix,
        )
        while (suffix < maxSuffix &&
            oldValue[oldValue.length - 1 - suffix] ==
            newValue[newValue.length - 1 - suffix]
        ) suffix++
        return newValue.substring(prefix, newValue.length - suffix)
    }
}

package com.offerpk.musicdownloader.ui

/**
 * Downloads queue card identity (v4.45): a card's Lazy key
 * is who the job IS — owner + URL + category + options,
 * plus an occurrence number for exact duplicates — never
 * its status, list index or title. A queued card becoming
 * active, a title arriving late, or neighbours finishing
 * must not remount the card (scroll jump, lost TalkBack
 * focus, restarted progress animation). Fields are
 * length-prefixed so no delimiter inside a URL or option
 * string can forge another job's key.
 */
object QueueCardIdentity {

    data class Identity(
        val owner: String,
        val url: String,
        val categoryName: String?,
        val options: String?,
    )

    fun key(identity: Identity, occurrence: Int): String {
        fun field(value: String?): String =
            if (value == null) "-1:" else "${value.length}:$value"
        return "queue-card|" + field(identity.owner) + "|" +
            field(identity.url) + "|" +
            field(identity.categoryName) + "|" +
            field(identity.options) + "|" +
            occurrence.coerceAtLeast(0)
    }

    /**
     * One key per identity, in order: the first exact
     * duplicate is occurrence 0, the next 1, and so on.
     * Non-duplicates never shift when other jobs come and
     * go, and a status change is not an input at all.
     */
    fun keys(identities: List<Identity>): List<String> {
        val seen = mutableMapOf<Identity, Int>()
        return identities.map { identity ->
            val occurrence = seen[identity] ?: 0
            seen[identity] = occurrence + 1
            key(identity, occurrence)
        }
    }

    /**
     * TalkBack merged card label (v4.45): title, status and
     * section — never the full URL, which TalkBack used to
     * spell out character by character. Blank parts are
     * omitted instead of leaving empty gaps. Copy link is
     * its own named button for anyone who needs the URL.
     */
    fun talkBackLabel(
        title: String,
        statusLabel: String,
        sectionLabel: String,
    ): String = listOf(title, statusLabel, sectionLabel)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(". ")
}

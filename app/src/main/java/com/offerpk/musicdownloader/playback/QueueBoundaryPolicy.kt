package com.offerpk.musicdownloader.playback

/**
 * Live queue-tag truth (v3.71 Truth, Boundary & Flow).
 *
 * A queue only *is* an Auto-DJ / Mini Arc queue while every
 * live item carries that one exact strict tag. The UI state
 * (queue tag, Auto-DJ active) is derived from the live items
 * themselves — never from a remembered flag — so a queue
 * started by the service (Bluetooth auto-play, media-button
 * play, playback resumption), edited from the car, or rebuilt
 * by a queue edit can never leave the UI claiming a DJ/Arc
 * that is no longer playing, or hiding one that is.
 */
object LiveQueueTagPolicy {

    /**
     * The live tag: the single strict tag every item carries,
     * or null when the queue is empty, any item is untagged,
     * items disagree, or the tag is not a strict Auto-DJ/Arc
     * tag (a browse-node source such as "library:5" or
     * "section:SONGS" is not a queue tag).
     */
    fun derive(itemTags: List<String?>): String? {
        if (itemTags.isEmpty()) return null
        val tag = itemTags.distinct().singleOrNull() ?: return null
        return tag?.takeIf {
            TaggedCrossfadePolicy.taggedSeconds(it) != null
        }
    }

    /** Auto-DJ active, derived from the live tag only. */
    fun autoDjActive(itemTags: List<String?>): Boolean =
        TaggedCrossfadePolicy.isAutoDjTag(derive(itemTags))

    /** Auto-DJ active from an already-derived live tag. */
    fun autoDjActiveForTag(tag: String?): Boolean =
        TaggedCrossfadePolicy.isAutoDjTag(tag)

    /**
     * The queue source a service restore must stamp on every
     * restored item (Bluetooth / play / resumption): the saved
     * strict tag exactly, or null for a plain queue. A forged
     * or stale tag never rides back in.
     */
    fun restoreQueueSource(savedTag: String?): String? =
        savedTag?.takeIf {
            TaggedCrossfadePolicy.taggedSeconds(it) != null
        }
}

/** A user queue edit that can meet a tagged queue. */
enum class QueueEditKind {
    /** Play Next / Add to Queue: a new track joins the queue. */
    INSERT,

    /** Up Next reorder: the planned order changes. */
    MOVE,

    /** A queued track is removed. */
    REMOVE,

    /** Everything after the current track is dropped. */
    CLEAR_UPCOMING,

    /**
     * Jump to another queue position. Navigation, not an edit:
     * the remaining planned order from there is still the
     * Auto-DJ/Arc order, so the tag is preserved.
     */
    JUMP,
}

enum class QueueEditDecision {
    /** Plain queue: edit exactly as before. */
    ALLOW_PLAIN,

    /**
     * Tagged queue: the edit is the user's explicit exit from
     * the Auto-DJ/Arc promise. The queue is rebuilt without
     * the tag first (same track, position and play state),
     * then the edit applies — never a silent order/membership
     * break still wearing the tag, and never a refused edit
     * the user asked for.
     */
    EXIT_TAG_THEN_EDIT,

    /** Navigation inside the tagged queue: tag preserved. */
    PRESERVE_TAG,

    /**
     * Refused before anything changes: another section into a
     * one-section queue. The tag and queue stay untouched.
     */
    REFUSE_CATEGORY,
}

object QueueEditPolicy {

    fun decide(
        liveTag: String?,
        kind: QueueEditKind,
        insertCategoryAllowed: Boolean = true,
    ): QueueEditDecision {
        if (kind == QueueEditKind.INSERT &&
            !insertCategoryAllowed
        ) {
            return QueueEditDecision.REFUSE_CATEGORY
        }
        if (LiveQueueTagPolicy.restoreQueueSource(liveTag) == null) {
            return QueueEditDecision.ALLOW_PLAIN
        }
        return when (kind) {
            QueueEditKind.JUMP -> QueueEditDecision.PRESERVE_TAG
            QueueEditKind.INSERT,
            QueueEditKind.MOVE,
            QueueEditKind.REMOVE,
            QueueEditKind.CLEAR_UPCOMING,
            -> QueueEditDecision.EXIT_TAG_THEN_EDIT
        }
    }
}

/**
 * External intentional queues (v3.71): a queue sent by an
 * external controller (Android Auto, headset app, voice
 * search) may mix Songs / Naat / Qawwali only when it is
 * provably the user's own custom library, exactly:
 *
 *  - every item carries the *same* strict "library:<id>"
 *    source tag (one tagged item never vouches for the rest,
 *    and a different library's tag breaks the claim), and
 *  - the requested ids are *exactly* that library's playable
 *    membership — no subset, no extra track, no duplicate
 *    the library does not hold.
 *
 * Anything else is scoped to one section as before. A single
 * tapped track expands to its library only when that track
 * really is a member of the tagged library. The user's own
 * intentional playlist, sent exactly, keeps its exact order
 * and membership — mixed categories included.
 */
object ExternalIntentionalPolicy {

    private const val LIBRARY_PREFIX = "library:"

    /** The browse-node source for one custom library. */
    fun librarySource(libraryId: Long): String =
        "$LIBRARY_PREFIX$libraryId"

    /**
     * Strict library id from a source tag, or null: only the
     * exact node id the browse tree stamps ("library:5").
     * "library:0", "library:05", "library:-1", "library:5 "
     * and every other node id are not intentional claims.
     */
    fun libraryIdOf(source: String?): Long? {
        if (source == null || !source.startsWith(LIBRARY_PREFIX)) {
            return null
        }
        val digits = source.removePrefix(LIBRARY_PREFIX)
        if (digits.isEmpty() || digits.any { !it.isDigit() }) {
            return null
        }
        val id = digits.toLongOrNull() ?: return null
        if (id <= 0L || digits != id.toString()) return null
        return id
    }

    /**
     * The one library every item claims, or null when any item
     * is untagged, tagged with another node, or tagged with a
     * different library.
     */
    fun claimedLibraryId(itemSources: List<String?>): Long? {
        if (itemSources.isEmpty()) return null
        val source = itemSources.distinct().singleOrNull()
            ?: return null
        return libraryIdOf(source)
    }

    /**
     * Exact intentional membership: every item claims the same
     * library and the requested ids are exactly that library's
     * playable membership (same ids, same counts; the
     * requested order itself is preserved by the caller).
     * Returns the library id, or null = scope to one section.
     */
    fun exactIntentionalLibraryId(
        itemSources: List<String?>,
        requestedIds: List<Long?>,
        librarySongIds: List<Long>,
    ): Long? {
        val libraryId = claimedLibraryId(itemSources) ?: return null
        if (requestedIds.isEmpty() ||
            requestedIds.size != itemSources.size ||
            requestedIds.size != librarySongIds.size
        ) {
            return null
        }
        if (requestedIds.any { it == null }) return null
        val want = librarySongIds.groupingBy { it }.eachCount()
        val got = requestedIds.filterNotNull()
            .groupingBy { it }.eachCount()
        return if (want == got) libraryId else null
    }

    /**
     * One tapped track may expand to the tagged library only
     * when it really is a member of that exact library.
     */
    fun singleMemberLibraryId(
        source: String?,
        songId: Long,
        librarySongIds: List<Long>,
    ): Long? {
        val libraryId = libraryIdOf(source) ?: return null
        return if (songId in librarySongIds) libraryId else null
    }
}

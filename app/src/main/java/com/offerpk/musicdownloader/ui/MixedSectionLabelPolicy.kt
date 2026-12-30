package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory

/**
 * Mixed-playlist identity (v4.50 Core 10), pure so
 * it is unit-tested: a list is mixed when it holds
 * more than one section identity. A known section
 * is its own identity; every unknown stored value
 * shares the one honest "unknown" identity — never
 * Songs, and two different corrupt values do not
 * pretend to be two sections. Rows in a mixed list
 * wear their section pill and speak their section
 * in the merged TalkBack label; a one-section list
 * reads exactly as before. The mix itself is the
 * user's intentional playlist, always preserved —
 * this only labels it.
 */
object MixedSectionLabelPolicy {

    const val UNKNOWN_IDENTITY = "UNKNOWN"

    fun identity(categoryName: String?): String =
        ContentCategory.parseStrict(categoryName)?.name
            ?: UNKNOWN_IDENTITY

    fun isMixed(categoryNames: List<String?>): Boolean =
        categoryNames.map { identity(it) }
            .distinct().size > 1

    /** Show the pill only inside a really mixed list. */
    fun showSectionPill(
        listCategoryNames: List<String?>,
    ): Boolean = isMixed(listCategoryNames)
}

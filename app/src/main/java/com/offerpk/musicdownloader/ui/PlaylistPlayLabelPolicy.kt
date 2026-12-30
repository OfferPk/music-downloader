package com.offerpk.musicdownloader.ui

/**
 * Playlist-detail Play label truth (v4.50 Enh1),
 * pure so it is unit-tested: the button queues the
 * filtered list through the shuffle switch, so its
 * label — seen and spoken — names both facts. The
 * filtered count shows whenever a search is active,
 * even when it happens to match everything, so the
 * scope is never hidden. Counts are clamped into a
 * truthful range; a negative or over-total shown
 * count can never print.
 */
object PlaylistPlayLabelPolicy {

    enum class Kind {
        SHUFFLE_ON,
        SHUFFLE_OFF,
        SHUFFLE_ON_FILTERED,
        SHUFFLE_OFF_FILTERED,
    }

    data class Label(
        val kind: Kind,
        val shownCount: Int,
        val totalCount: Int,
    )

    fun label(
        shuffleEnabled: Boolean,
        searchActive: Boolean,
        shownCount: Int,
        totalCount: Int,
    ): Label {
        val total = totalCount.coerceAtLeast(0)
        val shown = shownCount.coerceIn(0, total)
        return Label(
            kind = when {
                shuffleEnabled && searchActive ->
                    Kind.SHUFFLE_ON_FILTERED
                shuffleEnabled -> Kind.SHUFFLE_ON
                searchActive -> Kind.SHUFFLE_OFF_FILTERED
                else -> Kind.SHUFFLE_OFF
            },
            shownCount = shown,
            totalCount = total,
        )
    }
}

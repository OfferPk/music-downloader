package com.offerpk.musicdownloader.ui

/**
 * Pure layout breakpoints for large-font, landscape and tablet
 * hardening (v2.66). No Compose/Android types here so every rule is
 * unit-tested on the JVM; screens feed in the window size in dp and
 * the user's font scale and render what these functions decide.
 *
 * Guardrails: layout only. Nothing here touches playback, download,
 * library data or the Songs/Naat/Qawwali category isolation.
 */
object ResponsiveLayout {

    /** Material window size classes, by window width in dp. */
    enum class WindowSizeClass { COMPACT, MEDIUM, EXPANDED }

    /** Android's minimum recommended touch target. */
    const val MIN_TOUCH_TARGET_DP = 48

    fun windowSizeClass(widthDp: Int): WindowSizeClass = when {
        widthDp < 600 -> WindowSizeClass.COMPACT
        widthDp < 840 -> WindowSizeClass.MEDIUM
        else -> WindowSizeClass.EXPANDED
    }

    /**
     * Widest a single content column may stretch. Phones use the
     * full width (null); on tablets text rows stop growing so a
     * title never becomes one very long line across the screen.
     */
    fun contentMaxWidthDp(widthDp: Int): Int? = when (windowSizeClass(widthDp)) {
        WindowSizeClass.COMPACT -> null
        WindowSizeClass.MEDIUM -> 720
        WindowSizeClass.EXPANDED -> 840
    }

    /**
     * Columns for library / queue card grids. One column on a
     * phone, more only when each cell still fits a full song row
     * (artwork + two text lines + 48dp actions) without clipping.
     * Capped at 3 so TalkBack order stays a simple left-to-right,
     * top-to-bottom walk even on a wide tablet.
     */
    fun gridColumns(
        widthDp: Int,
        minCellWidthDp: Int = 320,
        spacingDp: Int = 12,
        horizontalPaddingDp: Int = 32,
    ): Int {
        if (widthDp <= 0 || minCellWidthDp <= 0) return 1
        val usable = widthDp - horizontalPaddingDp + spacingDp
        val cell = minCellWidthDp + spacingDp
        return (usable / cell).coerceIn(1, 3)
    }

    /** Split [items] into grid rows of [columns] (last row may be short). */
    fun <T> gridRows(items: List<T>, columns: Int): List<List<T>> =
        if (columns <= 1) items.map { listOf(it) } else items.chunked(columns)

    /**
     * Bottom-nav label size. Seven tabs share the bar; the longest
     * label ("Download") measures about 4.44dp per sp at font
     * scale 1.0, so the size grows with the window (tablet labels
     * reach the normal 12sp) but never past what fits one item.
     * The floor stays at the old 8sp: below that the label is
     * unreadable, and the caller hides unselected labels instead
     * (see [showAllNavLabels]) rather than shrinking further.
     */
    fun navLabelSp(widthDp: Int, fontScale: Float, tabCount: Int = 7): Float {
        if (widthDp <= 0 || tabCount <= 0) return 7f
        val scale = fontScale.coerceIn(0.5f, 3f)
        val itemWidthDp = (widthDp - 48f) / tabCount
        val labelWidthDp = (itemWidthDp - 8f).coerceAtLeast(0f)
        val fitSp = labelWidthDp / (4.44f * scale)
        // v3.80: floor 7sp — at fontScale 1.15 the old 8sp
        // floor physically overflowed and ellipsised.
        return fitSp.coerceIn(4f, 12f)
    }

    /**
     * With a large system font on a narrow phone, seven labels
     * cannot all fit at a readable size; show only the selected
     * tab's label (TalkBack still announces every tab by name).
     */
    /**
     * Selected-only label size (v4.31): when unselected
     * labels hide, the one visible label may use its
     * whole item width instead of the seven-label fit
     * (~8.2sp at 360dp, illegible Nastaliq).
     */
    fun selectedNavLabelSp(
        widthDp: Int,
        fontScale: Float,
        tabCount: Int = 7,
    ): Float {
        if (widthDp <= 0 || tabCount <= 0) return 7f
        val scale = fontScale.coerceIn(0.5f, 3f)
        val itemWidthDp = widthDp.toFloat() / tabCount
        val fitSp = (itemWidthDp - 8f).coerceAtLeast(0f) /
            (4.44f * scale)
        return fitSp.coerceIn(4f, 11f)
    }

    fun showAllNavLabels(widthDp: Int, fontScale: Float): Boolean =
        // v4.23: at 360dp seven Nastaliq labels render
        // ~8sp, illegible — compact width shows only the
        // selected label at readable size; TalkBack names
        // every tab regardless.
        !(widthDp < 600 && fontScale >= 1.1f) &&
            widthDp >= 420

    /** Now Playing artwork never grows past this (v3.56). */
    const val MAX_ARTWORK_DP = 260

    /** Secondary toggle (shuffle/repeat/favourite/sleep) target. */
    const val SECONDARY_BUTTON_DP = 48

    /** Secondary toggle glyph; never squeezed by button padding. */
    const val SECONDARY_ICON_DP = 24

    /** Clear gap between transport row and secondary row. */
    const val TRANSPORT_SECONDARY_GAP_DP = 18

    /**
     * Transport row total width: 10s-back 48 + previous 56 +
     * play/pause 80 + next 56 + 10s-forward 48. At 360dp wide
     * with 24dp page padding (312dp content) the five controls
     * fit with equal 6dp gaps and zero overlap.
     */
    fun transportRowWidthDp(): Int = 48 + 56 + 80 + 56 + 48

    /**
     * Now Playing artwork size (v3.56). Capped at 260dp, and
     * height-budgeted: 540dp is reserved for header, title,
     * seek bar, transport row, secondary row, spacing and the
     * navigation-bar inset, plus 120dp per unit of font scale
     * above 1.0 for the taller text. The old fixed 280dp plus
     * 24dp spacers pushed the secondary row onto the bottom
     * edge of an 800dp screen, where the active pill clipped.
     * Short windows floor at 120dp and the screen scrolls.
     */
    fun artworkSizeDp(widthDp: Int, heightDp: Int, fontScale: Float): Int {
        var size = minOf(MAX_ARTWORK_DP, (widthDp - 48).coerceAtLeast(120))
        if (heightDp > 0) {
            val reserveDp = 540 +
                ((fontScale - 1f).coerceAtLeast(0f) * 120f).toInt()
            size = minOf(size, heightDp - reserveDp)
        }
        return size.coerceIn(120, MAX_ARTWORK_DP)
    }

    /** Vertical spacer that shrinks on short (landscape) windows. */
    fun sectionSpacerDp(heightDp: Int): Int = when {
        heightDp in 1 until 480 -> 8
        heightDp in 480 until 700 -> 16
        else -> 24
    }

    /**
     * Dialog width cap: full-bleed-minus-margins on a phone, never
     * a 1000dp-wide sheet on a tablet, and never so narrow that
     * large-font buttons clip.
     */
    fun dialogMaxWidthDp(widthDp: Int): Int =
        (widthDp - 32).coerceIn(280, 560)

    /** Never render an interactive target below 48dp. */
    fun touchTargetDp(requestedDp: Int): Int =
        maxOf(MIN_TOUCH_TARGET_DP, requestedDp)

    /**
     * Placeholder music-note size inside an artwork box
     * (v3.51): 45% of the smaller side so the 280dp Now
     * Playing box no longer shows a lost 24dp glyph, floored
     * at the old 24dp for list rows and capped at 120dp.
     */
    fun artworkPlaceholderIconDp(boxWidthDp: Int, boxHeightDp: Int): Int {
        val smaller = minOf(boxWidthDp, boxHeightDp)
        if (smaller <= 0) return 24
        return (smaller * 0.45f).toInt().coerceIn(24, 120)
    }

    /** Two-pane (artwork beside controls) only when both fit. */
    fun useTwoPane(widthDp: Int, heightDp: Int): Boolean =
        widthDp >= 840 && heightDp >= 480
}

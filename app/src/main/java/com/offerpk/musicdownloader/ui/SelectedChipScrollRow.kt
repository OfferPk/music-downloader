package com.offerpk.musicdownloader.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared selected-chip row (v4.45): first built for the
 * Library sort/filter/browse rows (v4.34), now reused by
 * the library section chips, playlist sort, search
 * filter/sort and downloads category rows so the selected
 * chip is visible in every row, with the same logical
 * (RTL-safe) offset maths and the same promise: the row
 * scrolls only on selection change / first appearance,
 * never fighting a manual scroll.
 */

/**
 * Scroll offset that brings the selected chip fully into
 * view (v4.34), in logical content coordinates (0 = the
 * row's start in either layout direction, so Urdu RTL
 * behaves the same). A chip already fully visible with
 * [edgePaddingPx] to spare keeps the current offset — the
 * row never yanks itself around under the user's finger.
 * A chip wider than the viewport aligns its start.
 */
internal fun selectedChipScrollOffset(
    chipStartPx: Int,
    chipEndPx: Int,
    viewportWidthPx: Int,
    currentScrollPx: Int,
    maxScrollPx: Int,
    edgePaddingPx: Int,
): Int {
    val max = maxScrollPx.coerceAtLeast(0)
    val current = currentScrollPx.coerceIn(0, max)
    if (viewportWidthPx <= 0 || chipEndPx <= chipStartPx) {
        return current
    }
    val edge = edgePaddingPx.coerceIn(0, viewportWidthPx / 4)
    val visibleStart = current + edge
    val visibleEnd = current + viewportWidthPx - edge
    val target = when {
        chipEndPx - chipStartPx > viewportWidthPx - 2 * edge ->
            chipStartPx - edge
        chipStartPx < visibleStart -> chipStartPx - edge
        chipEndPx > visibleEnd ->
            chipEndPx - viewportWidthPx + edge
        else -> current
    }
    return target.coerceIn(0, max)
}

/**
 * One horizontally scrolling chip row whose selected chip
 * scrolls itself into view (v4.34) — at 360dp the later
 * sort / filter / browse-dimension chips used to sit
 * off-screen with no sign the selection was out there.
 * [content] receives a modifier factory; each chip passes
 * its own index so its width can be measured. The row
 * scrolls only when the selection changes (or first
 * appears), never while the user scrolls it by hand.
 */
@Composable
internal fun SelectedChipScrollRow(
    selectedIndex: Int,
    topPadding: Dp,
    bottomPadding: Dp,
    horizontalPadding: Dp = 16.dp,
    content: @Composable ((Int) -> Modifier) -> Unit,
) {
    val scrollState = rememberScrollState()
    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val chipWidths = remember { mutableStateMapOf<Int, Int>() }
    val density = LocalDensity.current
    val startPaddingPx = with(density) {
        horizontalPadding.roundToPx()
    }
    val spacingPx = with(density) { 8.dp.roundToPx() }
    val selectedStartPx: Int? =
        if (selectedIndex >= 0 &&
            (0..selectedIndex).all { chipWidths.containsKey(it) }
        ) {
            startPaddingPx + (0 until selectedIndex).sumOf {
                (chipWidths[it] ?: 0) + spacingPx
            }
        } else {
            null
        }
    val selectedEndPx = selectedStartPx?.plus(
        chipWidths[selectedIndex] ?: 0,
    )
    var handledIndex by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(
        selectedIndex, selectedStartPx, selectedEndPx,
        viewportWidthPx,
    ) {
        val start = selectedStartPx
        val end = selectedEndPx
        if (start != null && end != null &&
            viewportWidthPx > 0 &&
            handledIndex != selectedIndex &&
            scrollState.maxValue != Int.MAX_VALUE
        ) {
            val target = selectedChipScrollOffset(
                chipStartPx = start,
                chipEndPx = end,
                viewportWidthPx = viewportWidthPx,
                currentScrollPx = scrollState.value,
                maxScrollPx = scrollState.maxValue,
                edgePaddingPx = startPaddingPx,
            )
            if (target != scrollState.value) {
                scrollState.animateScrollTo(target)
            }
            handledIndex = selectedIndex
        }
    }
    Row(
        modifier = Modifier
            .onSizeChanged { viewportWidthPx = it.width }
            .horizontalScroll(scrollState)
            .padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = topPadding, bottom = bottomPadding,
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content { index ->
            Modifier.onSizeChanged { chipWidths[index] = it.width }
        }
    }
}


package com.offerpk.musicdownloader.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/**
 * Media controls keep LTR geometry in Urdu RTL (v4.23):
 * seek fills left-to-right, SkipNext sits right of Play
 * pointing right, EQ up means more dB. Urdu labels inside
 * still shape correctly.
 */
@Composable
fun MediaLtr(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr,
    ) {
        content()
    }
}

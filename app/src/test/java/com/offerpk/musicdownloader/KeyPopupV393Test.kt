package com.offerpk.musicdownloader

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.93 key Save/Test pop-up wiring (Chief order). */
class KeyPopupV393Test {
    @Test fun keyPopupWiringAndNoKeyShown() {
        fun find(relative: String): File {
            var dir: File? = File(".").absoluteFile
            repeat(10) {
                val base = dir ?: return@repeat
                for (c in listOf(
                    File(base, relative),
                    File(base, "app/$relative"),
                )) {
                    if (c.isFile) return c
                }
                dir = base.parentFile
            }
            error("not found $relative")
        }
        val ui = find(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/AiUi.kt",
        ).readText()
        assertTrue(ui.contains("ai_key_saved_success"))
        assertTrue(ui.contains("ai_key_popup_ok_title"))
        assertTrue(ui.contains("ai_key_popup_fail_title"))
        // Pop-up body is a string resource only; the
        // entered key text is never rendered in it.
        val popup = ui.substringAfter("keyPopup?.let")
            .substringBefore("statusRes?.let")
        assertFalse(popup.contains("keyText"))
    }
}

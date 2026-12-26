package com.offerpk.musicdownloader

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v3.85 Slice B source guards: focus, hoist, race, wiring. */
class ToolsFocusV385Test {
    private fun src(path: String): String {
        val roots = listOf(File("app/src/main/java"), File("src/main/java"))
        for (r in roots) {
            val f = File(r, path)
            if (f.exists()) return f.readText()
        }
        // CI runs from repo root or module dir; walk up.
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/java/$path")
            if (f.exists()) return f.readText()
            dir = dir.parentFile
        }
        error("not found: $path")
    }

    @Test fun anchorsHaveFocusRequesters() {
        val s = src("com/offerpk/musicdownloader/ui/DownloadScreen.kt")
        assertTrue(s.contains("anchorFocus"))
        assertTrue(s.contains("requestFocus()"))
        assertTrue(s.contains(".focusable()"))
    }

    @Test fun encryptedDialogNeverAutoOpens() {
        val s = src("com/offerpk/musicdownloader/ui/NetworkBackupSection.kt")
        assertTrue(!s.contains("LaunchedEffect") ||
            !s.substringAfter("LaunchedEffect").take(400)
                .contains("showExportDialog = true"))
    }

    @Test fun hubStateHoistedAndLandingTransient() {
        val hub = src("com/offerpk/musicdownloader/ui/ToolsStudioHub.kt")
        assertTrue(hub.contains("hoistedQuery"))
        assertTrue(hub.contains("hoistedListState"))
        val main = src("com/offerpk/musicdownloader/MainActivity.kt")
        assertTrue(main.contains("toolsQueryState"))
        assertTrue(main.contains("clearHubLanding()"))
        assertTrue(main.contains("if (it != tab) clearHubLanding()"))
    }

    @Test fun restoreHookWiredToSafeMover() {
        val main = src("com/offerpk/musicdownloader/MainActivity.kt")
        assertTrue(main.contains("categoryMoveHook"))
        assertTrue(main.contains("moveCategoryForRestore"))
        val vm = src("com/offerpk/musicdownloader/ui/LibraryViewModel.kt")
        assertTrue(vm.contains("moveUndoFocusNonce"))
        assertTrue(vm.contains("MoveJournalPolicy.breakdown"))
    }
}

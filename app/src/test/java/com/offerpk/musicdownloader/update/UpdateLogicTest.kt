package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.R

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLogicTest {

    @Test
    fun percent_unknownTotalIsNull() {
        assertNull(UpdateLogic.percent(10, 0))
        assertNull(UpdateLogic.percent(10, -1))
    }

    @Test
    fun percent_clampsAndRoundsDown() {
        assertEquals(0, UpdateLogic.percent(0, 100))
        assertEquals(33, UpdateLogic.percent(1, 3))
        assertEquals(100, UpdateLogic.percent(150, 100))
        assertEquals(0, UpdateLogic.percent(-5, 100))
    }

    @Test
    fun formatBytes_units() {
        assertEquals("512 B", UpdateLogic.formatBytes(512))
        assertEquals("2 KB", UpdateLogic.formatBytes(2048))
        assertEquals("1.5 MB", UpdateLogic.formatBytes(1536L * 1024L))
        assertEquals("0 B", UpdateLogic.formatBytes(-10))
    }

    @Test
    fun progressLabel_withAndWithoutTotal() {
        assertEquals(
            "1.0 MB of 2.0 MB",
            UpdateLogic.progressLabel(1024L * 1024L, 2L * 1024L * 1024L),
        )
        assertEquals(
            "1.0 MB downloaded",
            UpdateLogic.progressLabel(1024L * 1024L, -1),
        )
    }

    @Test
    fun downloadErrorMessage_knownReasons() {
        // Localized resources (EN/UR in strings.xml), resolved by
        // the ViewModel; the server code rides as the format arg.
        assertEquals(
            R.string.err_update_no_space,
            UpdateLogic.downloadErrorMessage(1005).resId,
        )
        assertEquals(
            R.string.err_update_could_not_resume,
            UpdateLogic.downloadErrorMessage(1007).resId,
        )
        val refused = UpdateLogic.downloadErrorMessage(404)
        assertEquals(R.string.err_update_server_refused, refused.resId)
        assertEquals(listOf(404), refused.args)
        assertEquals(
            R.string.err_update_download_failed,
            UpdateLogic.downloadErrorMessage(1000).resId,
        )
    }

    @Test
    fun pausedMessage_reasons() {
        assertEquals(
            R.string.err_update_paused_internet,
            UpdateLogic.pausedMessage(2)!!.resId,
        )
        assertEquals(
            R.string.err_update_paused_wifi,
            UpdateLogic.pausedMessage(3)!!.resId,
        )
        assertNull(UpdateLogic.pausedMessage(0))
    }

    private fun verdict(
        pkg: String? = "com.example.app",
        code: Long? = 38,
        signer: Boolean? = true,
    ) = UpdateLogic.apkVerdict(pkg, code, "com.example.app", 33, signer)

    @Test
    fun apkVerdict_okOnlyWhenSameAppNewerSameSigner() {
        assertEquals(UpdateLogic.ApkVerdict.Ok, verdict())
    }

    @Test
    fun apkVerdict_unreadableFileIsBad() {
        assertTrue(verdict(pkg = null) is UpdateLogic.ApkVerdict.Bad)
        assertTrue(verdict(code = null) is UpdateLogic.ApkVerdict.Bad)
    }

    @Test
    fun apkVerdict_wrongPackageIsBad() {
        val v = verdict(pkg = "com.other.app")
        assertTrue(v is UpdateLogic.ApkVerdict.Bad)
        assertEquals(
            R.string.err_update_wrong_app,
            (v as UpdateLogic.ApkVerdict.Bad).message.resId,
        )
    }

    @Test
    fun apkVerdict_notNewerIsBad() {
        assertTrue(verdict(code = 33) is UpdateLogic.ApkVerdict.Bad)
        assertTrue(verdict(code = 30) is UpdateLogic.ApkVerdict.Bad)
    }

    @Test
    fun apkVerdict_signerMismatchOrUnknownIsBad() {
        val v = verdict(signer = false)
        assertTrue(v is UpdateLogic.ApkVerdict.Bad)
        assertEquals(
            R.string.err_update_signed_differently,
            (v as UpdateLogic.ApkVerdict.Bad).message.resId,
        )
        assertTrue(verdict(signer = null) is UpdateLogic.ApkVerdict.Bad)
    }

    @Test
    fun cleanNotes_trimsAndCaps() {
        assertEquals("", UpdateLogic.cleanNotes(null))
        assertEquals("hello", UpdateLogic.cleanNotes("  hello  "))
        assertEquals(500, UpdateLogic.cleanNotes("x".repeat(900)).length)
    }

    @Test
    fun parseVersionJson_readsOptionalNotes() {
        val release = UpdateChecker.parseVersionJson(
            """{"versionCode":38,"versionName":"2.35","apkUrl":"https://example.com/a.apk","notes":" Faster updates "}""",
        )
        assertEquals(38L, release!!.versionCode)
        assertEquals("Faster updates", release.notes)
    }

    @Test
    fun parseVersionJson_withoutNotesStillWorks() {
        val release = UpdateChecker.parseVersionJson(
            """{"versionCode":38,"versionName":"2.35","apkUrl":"https://example.com/a.apk"}""",
        )
        assertEquals("", release!!.notes)
    }

    @Test
    fun cleanNotes_normalisesLineEndingsControlsAndBlankRuns() {
        assertEquals(
            "- One\n- Two three\n\n- Four",
            UpdateLogic.cleanNotes("- One\u0000\r\n- Two\tthree\r\n\r\n\r\n- Four  "),
        )
        assertEquals("", UpdateLogic.cleanNotes("  \n\n  "))
    }

    @Test
    fun parseVersionJson_nonStringNotesIgnoredNotFatal() {
        val release = UpdateChecker.parseVersionJson(
            """{"versionCode":43,"versionName":"2.40","apkUrl":"https://example.com/a.apk","notes":{"bad":true}}""",
        )
        assertEquals(43L, release!!.versionCode)
        assertEquals("", release.notes)
    }

    @Test
    fun parseReleaseApi_readsWhatsNewSection() {
        val body = "Debug APK built automatically from the main branch.\n" +
            "versionCode: 43 / versionName: 2.40\n\n" +
            "What's new:\n- Faster updates\n- Clearer notes\n\n" +
            "Download the APK below, allow 'Install unknown apps'."
        val release = UpdateChecker.parseReleaseApi(
            """{"body":${org.json.JSONObject.quote(body)},"assets":[{"browser_download_url":"https://example.com/a.apk"}]}""",
        )
        assertEquals(43L, release!!.versionCode)
        assertEquals("2.40", release.versionName)
        assertEquals("- Faster updates\n- Clearer notes", release.notes)
    }

    @Test
    fun parseReleaseApi_oldBodyWithoutNotesStillWorks() {
        val body = "Debug APK built automatically from the main branch. " +
            "versionCode: 38 / versionName: 2.35 / Download the APK below."
        val release = UpdateChecker.parseReleaseApi(
            """{"body":${org.json.JSONObject.quote(body)},"assets":[]}""",
        )
        assertEquals(38L, release!!.versionCode)
        assertEquals("", release.notes)
    }

    @Test
    fun parseReleaseApi_notesCannotSpoofVersion() {
        val body = "versionCode: 43 / versionName: 2.40\n\n" +
            "What's new:\nversionCode: 999 is not real\n\n" +
            "Download the APK below."
        val release = UpdateChecker.parseReleaseApi(
            """{"body":${org.json.JSONObject.quote(body)},"assets":[]}""",
        )
        assertEquals(43L, release!!.versionCode)
        assertEquals("2.40", release.versionName)
    }

    @Test
    fun parseVersionJson_rejectsNonHttpsAndMissingFields() {
        assertNull(
            UpdateChecker.parseVersionJson(
                """{"versionCode":38,"versionName":"2.35","apkUrl":"http://example.com/a.apk"}""",
            ),
        )
        assertNull(UpdateChecker.parseVersionJson("""{"versionName":"2.35"}"""))
        assertNull(UpdateChecker.parseVersionJson("not json"))
    }
}

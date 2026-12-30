package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.R

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLogicTest {

    private val sha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val apkUrl = "https://github.com/OfferPk/music-downloader/releases/download/latest/music-downloader-debug.apk"

    private fun versionJson(
        url: String = apkUrl,
        sha256: String? = sha,
        size: Long? = 12345,
        notes: String? = null,
    ): String {
        val fields = mutableListOf(
            "\"versionCode\":59",
            "\"versionName\":\"2.56\"",
            "\"apkUrl\":\"$url\"",
        )
        if (size != null) fields += "\"apkSize\":$size"
        if (sha256 != null) fields += "\"apkSha256\":\"$sha256\""
        if (notes != null) fields += "\"notes\":${org.json.JSONObject.quote(notes)}"
        return fields.joinToString(",", "{", "}")
    }

    private val mb = 1024L * 1024L

    @Test
    fun sizeWarning_largeUpdateOnMobileDataWarns() {
        val w = UpdateLogic.sizeWarning(
            apkSizeBytes = 71L * mb,
            alreadyHaveBytes = 0L,
            freeBytes = 2_000L * mb,
            metered = true,
            wifiOnlyDownloads = false,
        )
        assertEquals(71L * mb, w.remainingBytes)
        assertTrue(w.isLarge)
        assertTrue(w.meteredWarning)
        assertTrue(!w.wifiOnlyConflict)
        assertTrue(!w.lowSpace)
    }

    @Test
    fun sizeWarning_keptPartQuotesOnlyTheRemainder() {
        val w = UpdateLogic.sizeWarning(
            apkSizeBytes = 71L * mb,
            alreadyHaveBytes = 40L * mb,
            freeBytes = 2_000L * mb,
            metered = true,
            wifiOnlyDownloads = false,
        )
        assertEquals(40L * mb, w.alreadyHaveBytes)
        assertEquals(31L * mb, w.remainingBytes)
        assertTrue(w.isLarge)
        assertTrue(w.meteredWarning)
    }

    @Test
    fun sizeWarning_smallRemainderIsNotLarge() {
        val w = UpdateLogic.sizeWarning(
            apkSizeBytes = 71L * mb,
            alreadyHaveBytes = 60L * mb,
            freeBytes = 2_000L * mb,
            metered = false,
            wifiOnlyDownloads = false,
        )
        assertEquals(11L * mb, w.remainingBytes)
        assertTrue(!w.isLarge)
        assertTrue(!w.meteredWarning)
    }

    @Test
    fun sizeWarning_thresholdBoundary() {
        val at = UpdateLogic.sizeWarning(
            UpdateLogic.LARGE_UPDATE_BYTES, 0L,
            Long.MAX_VALUE, metered = false,
            wifiOnlyDownloads = false,
        )
        val below = UpdateLogic.sizeWarning(
            UpdateLogic.LARGE_UPDATE_BYTES - 1L, 0L,
            Long.MAX_VALUE, metered = false,
            wifiOnlyDownloads = false,
        )
        assertTrue(at.isLarge)
        assertTrue(!below.isLarge)
    }

    @Test
    fun sizeWarning_wifiOnlyConflictOnlyOnMobileData() {
        val conflict = UpdateLogic.sizeWarning(
            71L * mb, 0L, Long.MAX_VALUE,
            metered = true, wifiOnlyDownloads = true,
        )
        val onWifi = UpdateLogic.sizeWarning(
            71L * mb, 0L, Long.MAX_VALUE,
            metered = false, wifiOnlyDownloads = true,
        )
        assertTrue(conflict.wifiOnlyConflict)
        assertTrue(!onWifi.wifiOnlyConflict)
        assertTrue(!onWifi.meteredWarning)
    }

    @Test
    fun sizeWarning_lowSpaceUsesSameMarginAsDownload() {
        // v4.51: needed = remainder + install copy of
        // the whole APK, plus the same margin.
        val remaining = 31L * mb
        val needed = remaining + 71L * mb
        val tight = UpdateLogic.sizeWarning(
            71L * mb, 40L * mb,
            needed + UpdateDownloadPolicy.SPACE_MARGIN_BYTES - 1L,
            metered = false, wifiOnlyDownloads = false,
        )
        val enough = UpdateLogic.sizeWarning(
            71L * mb, 40L * mb,
            needed + UpdateDownloadPolicy.SPACE_MARGIN_BYTES,
            metered = false, wifiOnlyDownloads = false,
        )
        val unknown = UpdateLogic.sizeWarning(
            71L * mb, 0L, Long.MAX_VALUE,
            metered = false, wifiOnlyDownloads = false,
        )
        assertTrue(tight.lowSpace)
        assertTrue(!enough.lowSpace)
        assertTrue(!unknown.lowSpace)
    }

    @Test
    fun sizeWarning_foreignPartCountsAsNothingKept() {
        val longer = UpdateLogic.sizeWarning(
            71L * mb, 90L * mb, Long.MAX_VALUE,
            metered = true, wifiOnlyDownloads = false,
        )
        val negative = UpdateLogic.sizeWarning(
            71L * mb, -5L, Long.MAX_VALUE,
            metered = true, wifiOnlyDownloads = false,
        )
        assertEquals(0L, longer.alreadyHaveBytes)
        assertEquals(71L * mb, longer.remainingBytes)
        assertEquals(0L, negative.alreadyHaveBytes)
    }

    @Test
    fun sizeWarning_completeOrUnknownSizeNeverWarns() {
        val complete = UpdateLogic.sizeWarning(
            71L * mb, 71L * mb, 0L,
            metered = true, wifiOnlyDownloads = true,
        )
        val unknown = UpdateLogic.sizeWarning(
            -1L, 0L, 0L,
            metered = true, wifiOnlyDownloads = true,
        )
        assertEquals(0L, complete.remainingBytes)
        assertTrue(!complete.isLarge)
        assertTrue(!complete.meteredWarning)
        assertTrue(!complete.wifiOnlyConflict)
        assertTrue(!complete.lowSpace)
        assertEquals(0L, unknown.totalBytes)
        assertTrue(!unknown.meteredWarning)
    }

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
        // v3.42: unreadable signer is its own honest message,
        // never "signed differently". v4.14: it is
        // Unverifiable, not proven Bad, so the kept APK is
        // not deleted on a transient read failure.
        val unknown = verdict(signer = null)
        assertTrue(unknown is UpdateLogic.ApkVerdict.Unverifiable)
        assertEquals(
            R.string.err_update_signer_unreadable,
            (unknown as UpdateLogic.ApkVerdict.Unverifiable)
                .message.resId,
        )
    }

    // --- v3.42: Chief's phone "signed differently" regression ---
    // A corrupt/mixed-resume download must be blamed on the
    // checksum, not the signing key, whatever the signer read
    // returned; only exact published bytes + a read signer that
    // truly differs may say signed differently, with both short
    // digests in the message.

    @Test
    fun apkVerdict_corruptDownloadIsChecksumNotSigner() {
        fun corrupt(signer: Boolean?) = UpdateLogic.apkVerdict(
            archivePackage = "com.example.app",
            archiveVersionCode = 145,
            expectedPackage = "com.example.app",
            installedVersionCode = 144,
            signerMatches = signer,
            expectedSizeBytes = 43637099,
            actualSizeBytes = 43637099,
            expectedSha256 = sha,
            actualSha256 = "b".repeat(64),
        )
        for (signer in listOf<Boolean?>(null, false, true)) {
            val v = corrupt(signer)
            assertTrue(v is UpdateLogic.ApkVerdict.Bad)
            assertEquals(
                R.string.err_update_checksum_mismatch,
                (v as UpdateLogic.ApkVerdict.Bad).message.resId,
            )
        }
        // Wrong size likewise wins over the signer verdict.
        val sizeBad = UpdateLogic.apkVerdict(
            archivePackage = "com.example.app",
            archiveVersionCode = 145,
            expectedPackage = "com.example.app",
            installedVersionCode = 144,
            signerMatches = false,
            expectedSizeBytes = 43637099,
            actualSizeBytes = 26312884,
            expectedSha256 = sha,
            actualSha256 = sha,
        )
        assertEquals(
            R.string.err_update_size_mismatch,
            (sizeBad as UpdateLogic.ApkVerdict.Bad).message.resId,
        )
    }

    @Test
    fun apkVerdict_exactBytesUnreadableSignerIsNotMismatch() {
        val v = UpdateLogic.apkVerdict(
            archivePackage = "com.example.app",
            archiveVersionCode = 145,
            expectedPackage = "com.example.app",
            installedVersionCode = 144,
            signerMatches = null,
            expectedSizeBytes = 43637099,
            actualSizeBytes = 43637099,
            expectedSha256 = sha,
            actualSha256 = sha,
        )
        assertEquals(
            R.string.err_update_signer_unreadable,
            (v as UpdateLogic.ApkVerdict.Unverifiable)
                .message.resId,
        )
    }

    @Test
    fun apkVerdict_trueMismatchCarriesBothShortDigests() {
        val v = UpdateLogic.apkVerdict(
            archivePackage = "com.example.app",
            archiveVersionCode = 145,
            expectedPackage = "com.example.app",
            installedVersionCode = 144,
            signerMatches = false,
            expectedSizeBytes = 43637099,
            actualSizeBytes = 43637099,
            expectedSha256 = sha,
            actualSha256 = sha,
            installedSignerShort = "0123abcd",
            archiveSignerShort = "facb0ba6",
        )
        val bad = v as UpdateLogic.ApkVerdict.Bad
        assertEquals(R.string.err_update_signed_differently, bad.message.resId)
        assertEquals(listOf("0123abcd", "facb0ba6"), bad.message.args)
        // Same signer + exact bytes still installs.
        assertEquals(
            UpdateLogic.ApkVerdict.Ok,
            UpdateLogic.apkVerdict(
                archivePackage = "com.example.app",
                archiveVersionCode = 145,
                expectedPackage = "com.example.app",
                installedVersionCode = 144,
                signerMatches = true,
                expectedSizeBytes = 43637099,
                actualSizeBytes = 43637099,
                expectedSha256 = sha,
                actualSha256 = sha,
            ),
        )
    }

    @Test
    fun shortSignerDigest_takesEightHexCharsOnly() {
        assertEquals(
            "facb0ba6",
            UpdateLogic.shortSignerDigest(
                "facb0ba660db0ce70a9073d4dcbd5241a1d0f3d4a5930651309449c801c3b06a",
            ),
        )
        assertEquals("facb0ba6", UpdateLogic.shortSignerDigest(" FACB0BA6 "))
        assertEquals("", UpdateLogic.shortSignerDigest(null))
        assertEquals("", UpdateLogic.shortSignerDigest("xyz"))
        assertEquals("", UpdateLogic.shortSignerDigest("facb0ba"))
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
            versionJson(notes = " Faster updates "),
        )
        assertEquals(59L, release!!.versionCode)
        assertEquals("Faster updates", release.notes)
        assertEquals(sha, release.apkSha256)
        assertEquals(12345L, release.apkSizeBytes)
    }

    @Test
    fun parseVersionJson_withoutNotesStillWorks() {
        val release = UpdateChecker.parseVersionJson(versionJson())
        assertEquals("", release!!.notes)
    }

    @Test
    fun parseVersionJson_rejectsUntrustedUrlOrMissingChecksum() {
        // Any other host/path/asset, however plausible, is refused.
        assertNull(UpdateChecker.parseVersionJson(
            versionJson(url = "https://example.com/a.apk"),
        ))
        assertNull(UpdateChecker.parseVersionJson(
            versionJson(
                url = "https://github.com/OfferPk/music-downloader/" +
                    "releases/download/latest/other.apk",
            ),
        ))
        assertNull(UpdateChecker.parseVersionJson(
            versionJson(url = "$apkUrl?x=1"),
        ))
        // No published checksum/size: unverifiable, not offered.
        assertNull(UpdateChecker.parseVersionJson(versionJson(sha256 = null)))
        assertNull(UpdateChecker.parseVersionJson(versionJson(size = null)))
        assertNull(UpdateChecker.parseVersionJson(versionJson(sha256 = "xyz")))
        assertNull(UpdateChecker.parseVersionJson(versionJson(size = 0)))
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
            versionJson().dropLast(1) + ",\"notes\":{\"bad\":true}}",
        )
        assertEquals(59L, release!!.versionCode)
        assertEquals("", release.notes)
    }

    private fun releaseApiJson(
        body: String,
        assets: String,
    ): String =
        "{\"body\":${org.json.JSONObject.quote(body)}," +
            "\"assets\":$assets}"

    private fun apkAsset(
        url: String = apkUrl,
        digest: String? = "sha256:$sha",
        size: Long? = 12345,
        name: String = "music-downloader-debug.apk",
    ): String {
        val fields = mutableListOf(
            "\"name\":\"$name\"",
            "\"browser_download_url\":\"$url\"",
        )
        if (size != null) fields += "\"size\":$size"
        if (digest != null) fields += "\"digest\":\"$digest\""
        return fields.joinToString(",", "{", "}")
    }

    @Test
    fun parseReleaseApi_readsWhatsNewSection() {
        val body = "Debug APK built automatically from the main branch.\n" +
            "versionCode: 59 / versionName: 2.56\n" +
            "apkSize: 12345\napkSha256: $sha\n\n" +
            "What's new:\n- Faster updates\n- Clearer notes\n\n" +
            "Download the APK below, allow 'Install unknown apps'."
        // The .sha256 sidecar is listed first: the APK must be picked
        // by exact asset name, never by position.
        val sidecar = apkAsset(
            url = "$apkUrl.sha256",
            name = "music-downloader-debug.apk.sha256",
            size = 90,
        )
        val release = UpdateChecker.parseReleaseApi(
            releaseApiJson(body, "[$sidecar,${apkAsset()}]"),
        )
        assertEquals(59L, release!!.versionCode)
        assertEquals("2.56", release.versionName)
        assertEquals("- Faster updates\n- Clearer notes", release.notes)
        assertEquals(sha, release.apkSha256)
        assertEquals(12345L, release.apkSizeBytes)
        assertEquals(apkUrl, release.apkUrl)
    }

    @Test
    fun parseReleaseApi_withoutVerifiedAssetIsRejected() {
        val body = "versionCode: 59 / versionName: 2.56\n\n" +
            "Download the APK below."
        // No assets at all: no unverified fallback link any more.
        assertNull(UpdateChecker.parseReleaseApi(
            releaseApiJson(body, "[]"),
        ))
        // Asset without GitHub's digest, or with a foreign URL.
        assertNull(UpdateChecker.parseReleaseApi(
            releaseApiJson(body, "[${apkAsset(digest = null)}]"),
        ))
        assertNull(UpdateChecker.parseReleaseApi(
            releaseApiJson(
                body,
                "[${apkAsset(url = "https://example.com/a.apk")}]",
            ),
        ))
        // Body checksum disagreeing with the asset digest.
        val mismatched = "versionCode: 59 / versionName: 2.56\n" +
            "apkSize: 12345\napkSha256: ${"b".repeat(64)}\n\n" +
            "Download the APK below."
        assertNull(UpdateChecker.parseReleaseApi(
            releaseApiJson(mismatched, "[${apkAsset()}]"),
        ))
    }

    @Test
    fun parseReleaseApi_notesCannotSpoofVersion() {
        val body = "versionCode: 59 / versionName: 2.56\n" +
            "apkSize: 12345\napkSha256: $sha\n\n" +
            "What's new:\nversionCode: 999 is not real\n\n" +
            "Download the APK below."
        val release = UpdateChecker.parseReleaseApi(
            releaseApiJson(body, "[${apkAsset()}]"),
        )
        assertEquals(59L, release!!.versionCode)
        assertEquals("2.56", release.versionName)
    }

    @Test
    fun parseVersionJson_rejectsNonHttpsAndMissingFields() {
        assertNull(
            UpdateChecker.parseVersionJson(
                versionJson(url = apkUrl.replace("https://", "http://")),
            ),
        )
        assertNull(UpdateChecker.parseVersionJson("""{"versionName":"2.35"}"""))
        assertNull(UpdateChecker.parseVersionJson("not json"))
    }

    @Test
    fun isAllowedApkUrl_onlyPinnedReleaseAsset() {
        assertTrue(UpdateLogic.isAllowedApkUrl(apkUrl))
        assertTrue(UpdateLogic.isAllowedApkUrl(
            apkUrl.replace("github.com", "GitHub.com"),
        ))
        assertEquals(false, UpdateLogic.isAllowedApkUrl(
            "https://github.com.evil.example/OfferPk/music-downloader/" +
                "releases/download/latest/music-downloader-debug.apk",
        ))
        assertEquals(false, UpdateLogic.isAllowedApkUrl(
            "https://user@github.com/OfferPk/music-downloader/" +
                "releases/download/latest/music-downloader-debug.apk",
        ))
        assertEquals(false, UpdateLogic.isAllowedApkUrl(
            "https://github.com:8443/OfferPk/music-downloader/" +
                "releases/download/latest/music-downloader-debug.apk",
        ))
        assertEquals(false, UpdateLogic.isAllowedApkUrl(
            "https://github.com/Other/music-downloader/releases/" +
                "download/latest/music-downloader-debug.apk",
        ))
        assertEquals(false, UpdateLogic.isAllowedApkUrl(""))
    }

    @Test
    fun isAllowedMetadataUrl_onlyOwnHosts() {
        assertTrue(UpdateLogic.isAllowedMetadataUrl(
            "https://offerpk.github.io/music-downloader/version.json",
        ))
        assertTrue(UpdateLogic.isAllowedMetadataUrl(
            "https://api.github.com/repos/OfferPk/music-downloader/" +
                "releases/tags/latest",
        ))
        assertEquals(false, UpdateLogic.isAllowedMetadataUrl(
            "https://evil.example/version.json",
        ))
        assertEquals(false, UpdateLogic.isAllowedMetadataUrl(
            "http://offerpk.github.io/music-downloader/version.json",
        ))
        assertEquals(false, UpdateLogic.isAllowedMetadataUrl(
            "https://offerpk.github.io.evil.example/version.json",
        ))
    }

    @Test
    fun cleanSha256_normalisesAndRejects() {
        assertEquals(sha, UpdateLogic.cleanSha256(sha.uppercase()))
        assertEquals(sha, UpdateLogic.cleanSha256("sha256:$sha"))
        assertNull(UpdateLogic.cleanSha256("abc"))
        assertNull(UpdateLogic.cleanSha256("g".repeat(64)))
        assertNull(UpdateLogic.cleanSha256(null))
        assertNull(UpdateLogic.cleanSha256(""))
    }

    @Test
    fun apkVerdict_sizeOrChecksumMismatchIsBad() {
        fun fullVerdict(actualSize: Long, actualSha: String?) =
            UpdateLogic.apkVerdict(
                archivePackage = "com.example.app",
                archiveVersionCode = 38,
                expectedPackage = "com.example.app",
                installedVersionCode = 33,
                signerMatches = true,
                expectedSizeBytes = 12345,
                actualSizeBytes = actualSize,
                expectedSha256 = sha,
                actualSha256 = actualSha,
            )
        assertEquals(
            UpdateLogic.ApkVerdict.Ok, fullVerdict(12345, sha),
        )
        val sizeBad = fullVerdict(12344, sha)
        assertTrue(sizeBad is UpdateLogic.ApkVerdict.Bad)
        assertEquals(
            R.string.err_update_size_mismatch,
            (sizeBad as UpdateLogic.ApkVerdict.Bad).message.resId,
        )
        val shaBad = fullVerdict(12345, "b".repeat(64))
        assertTrue(shaBad is UpdateLogic.ApkVerdict.Bad)
        assertEquals(
            R.string.err_update_checksum_mismatch,
            (shaBad as UpdateLogic.ApkVerdict.Bad).message.resId,
        )
        // Unreadable file hash can never pass a published
        // checksum; v4.14 it is Unverifiable (kept for retry),
        // never Ok and never proven Bad.
        assertTrue(
            fullVerdict(12345, null)
                is UpdateLogic.ApkVerdict.Unverifiable,
        )
    }

    // --- Stale published version must not hide updates (v3.05) ---

    private fun release(code: Long, sha256: String = sha) =
        LatestRelease(
            versionCode = code,
            versionName = "3.$code",
            apkUrl = apkUrl,
            apkSha256 = sha256,
            apkSizeBytes = 12345,
        )

    @Test
    fun decide_staleVersionJsonDoesNotHideNewerRelease() {
        // Pages still serves the installed version while the
        // releases API already has the next one.
        val result = UpdateChecker.decide(
            installedVersionCode = 107,
            fromVersionJson = release(107),
            fromReleaseApi = release(108),
            versionJsonOffline = false,
            releaseApiOffline = false,
        )
        assertTrue(result is CheckResult.Newer)
        assertEquals(108L, (result as CheckResult.Newer).release.versionCode)
    }

    @Test
    fun decide_staleNewerVersionJsonLosesToFresherRelease() {
        // version.json is newer than installed but older than
        // the real release: its checksum would not match the
        // rolling APK, so the fresher release must win.
        val result = UpdateChecker.decide(
            installedVersionCode = 106,
            fromVersionJson = release(107, sha256 = "b".repeat(64)),
            fromReleaseApi = release(108),
            versionJsonOffline = false,
            releaseApiOffline = false,
        )
        assertTrue(result is CheckResult.Newer)
        assertEquals(sha, (result as CheckResult.Newer).release.apkSha256)
    }

    @Test
    fun decide_tiePrefersReleaseApiDigest() {
        val result = UpdateChecker.decide(
            installedVersionCode = 106,
            fromVersionJson = release(107, sha256 = "b".repeat(64)),
            fromReleaseApi = release(107),
            versionJsonOffline = false,
            releaseApiOffline = false,
        )
        assertTrue(result is CheckResult.Newer)
        assertEquals(sha, (result as CheckResult.Newer).release.apkSha256)
    }

    @Test
    fun decide_newerVersionJsonWinsWhenReleaseApiLags() {
        val result = UpdateChecker.decide(
            installedVersionCode = 106,
            fromVersionJson = release(108),
            fromReleaseApi = release(107),
            versionJsonOffline = false,
            releaseApiOffline = false,
        )
        assertTrue(result is CheckResult.Newer)
        assertEquals(108L, (result as CheckResult.Newer).release.versionCode)
    }

    @Test
    fun decide_upToDateOnlyWhenBothAgreeNothingNewer() {
        assertEquals(
            CheckResult.UpToDate,
            UpdateChecker.decide(
                installedVersionCode = 108,
                fromVersionJson = release(107),
                fromReleaseApi = release(108),
                versionJsonOffline = false,
                releaseApiOffline = false,
            ),
        )
        // v4.07: one source down + other old is not proof
        // of up-to-date; the silent source may carry newer.
        assertTrue(
            UpdateChecker.decide(
                installedVersionCode = 108,
                fromVersionJson = null,
                fromReleaseApi = release(108),
                versionJsonOffline = true,
                releaseApiOffline = false,
            ) is CheckResult.Unreachable,
        )
    }

    @Test
    fun decide_oneSourceDownStillOffersNewerFromOther() {
        val result = UpdateChecker.decide(
            installedVersionCode = 106,
            fromVersionJson = release(107),
            fromReleaseApi = null,
            versionJsonOffline = false,
            releaseApiOffline = true,
        )
        assertTrue(result is CheckResult.Newer)
    }

    @Test
    fun decide_unreachableOfflineOnlyWhenBothOffline() {
        assertEquals(
            CheckResult.Unreachable(offline = true),
            UpdateChecker.decide(
                installedVersionCode = 106,
                fromVersionJson = null,
                fromReleaseApi = null,
                versionJsonOffline = true,
                releaseApiOffline = true,
            ),
        )
        assertEquals(
            CheckResult.Unreachable(offline = false),
            UpdateChecker.decide(
                installedVersionCode = 106,
                fromVersionJson = null,
                fromReleaseApi = null,
                versionJsonOffline = true,
                releaseApiOffline = false,
            ),
        )
    }

    // ---- ABI splits (v3.29) ----

    private val shaArm = "b".repeat(64)
    private val shaV7 = "c".repeat(64)
    private val armUrl = "https://github.com/OfferPk/music-downloader/" +
        "releases/download/latest/music-downloader-arm64-v8a.apk"
    private val v7Url = "https://github.com/OfferPk/music-downloader/" +
        "releases/download/latest/music-downloader-armeabi-v7a.apk"

    private fun versionJsonWithSplits(): String =
        versionJson().dropLast(1) + ",\"apks\":{" +
            "\"arm64-v8a\":{\"apkUrl\":\"$armUrl\"," +
            "\"apkSize\":30000,\"apkSha256\":\"$shaArm\"}," +
            "\"armeabi-v7a\":{\"apkUrl\":\"$v7Url\"," +
            "\"apkSize\":28000,\"apkSha256\":\"$shaV7\"}}" + "}"

    @Test
    fun chooseAbi_firstSupportedSplitElseUniversal() {
        val both = listOf("arm64-v8a", "armeabi-v7a", "universal")
        assertEquals(
            "arm64-v8a",
            UpdateLogic.chooseAbi(
                listOf("arm64-v8a", "armeabi-v7a"), both,
            ),
        )
        assertEquals(
            "armeabi-v7a",
            UpdateLogic.chooseAbi(listOf("armeabi-v7a"), both),
        )
        // Unknown/other ABI phone: universal, never a wrong split.
        assertEquals(
            "universal",
            UpdateLogic.chooseAbi(listOf("x86_64"), both),
        )
        assertEquals(
            "universal",
            UpdateLogic.chooseAbi(emptyList(), both),
        )
        // Nothing published at all: no guess.
        assertNull(
            UpdateLogic.chooseAbi(listOf("arm64-v8a"), emptyList()),
        )
    }

    @Test
    fun isAllowedApkUrl_splitAssetsPinnedOthersRefused() {
        assertTrue(UpdateLogic.isAllowedApkUrl(armUrl))
        assertTrue(UpdateLogic.isAllowedApkUrl(v7Url))
        assertEquals("arm64-v8a", UpdateLogic.abiForApkUrl(armUrl))
        assertEquals("armeabi-v7a", UpdateLogic.abiForApkUrl(v7Url))
        assertEquals("universal", UpdateLogic.abiForApkUrl(apkUrl))
        assertEquals(
            false,
            UpdateLogic.isAllowedApkUrl(
                armUrl.replace("arm64-v8a", "x86_64"),
            ),
        )
        assertEquals(
            false,
            UpdateLogic.isAllowedApkUrl("$armUrl?x=1"),
        )
    }

    @Test
    fun parseVersionJson_picksOwnAbiSplitWithOwnHash() {
        val arm = UpdateChecker.parseVersionJson(
            versionJsonWithSplits(),
            listOf("arm64-v8a", "armeabi-v7a"),
        )
        assertEquals("arm64-v8a", arm!!.abi)
        assertEquals(armUrl, arm.apkUrl)
        assertEquals(shaArm, arm.apkSha256)
        assertEquals(30000L, arm.apkSizeBytes)

        val v7 = UpdateChecker.parseVersionJson(
            versionJsonWithSplits(),
            listOf("armeabi-v7a"),
        )
        assertEquals("armeabi-v7a", v7!!.abi)
        assertEquals(shaV7, v7.apkSha256)
        assertEquals(28000L, v7.apkSizeBytes)
    }

    @Test
    fun parseVersionJson_noSplitForThisPhoneFallsToUniversal() {
        // Other-ABI phone, and an old feed with no splits at all:
        // both get the universal APK, exactly as before v3.29.
        val other = UpdateChecker.parseVersionJson(
            versionJsonWithSplits(), listOf("x86_64"),
        )
        assertEquals("universal", other!!.abi)
        assertEquals(apkUrl, other.apkUrl)
        assertEquals(sha, other.apkSha256)

        val oldFeed = UpdateChecker.parseVersionJson(
            versionJson(), listOf("arm64-v8a"),
        )
        assertEquals("universal", oldFeed!!.abi)
        assertEquals(apkUrl, oldFeed.apkUrl)
    }

    @Test
    fun parseVersionJson_malformedSplitFallsToUniversal() {
        // Split entry pointing at the WRONG asset, and one with
        // a broken checksum: neither may strand or mislead the
        // update — universal is offered instead.
        val wrongAsset = versionJson().dropLast(1) +
            ",\"apks\":{\"arm64-v8a\":{\"apkUrl\":\"$v7Url\"," +
            "\"apkSize\":28000,\"apkSha256\":\"$shaV7\"}}}"
        val a = UpdateChecker.parseVersionJson(
            wrongAsset, listOf("arm64-v8a"),
        )
        assertEquals("universal", a!!.abi)
        assertEquals(apkUrl, a.apkUrl)

        val badSha = versionJson().dropLast(1) +
            ",\"apks\":{\"arm64-v8a\":{\"apkUrl\":\"$armUrl\"," +
            "\"apkSize\":30000,\"apkSha256\":\"xyz\"}}}"
        val b = UpdateChecker.parseVersionJson(
            badSha, listOf("arm64-v8a"),
        )
        assertEquals("universal", b!!.abi)
    }

    @Test
    fun parseReleaseApi_picksOwnAbiAssetAndDigest() {
        val body = "versionCode: 59 / versionName: 2.56\n" +
            "apkSize: 12345\napkSha256: $sha\n" +
            "apkArm64V8aSize: 30000\n" +
            "apkArm64V8aSha256: $shaArm\n" +
            "apkArmeabiV7aSize: 28000\n" +
            "apkArmeabiV7aSha256: $shaV7\n\n" +
            "What's new:\n- Smaller update\n\n" +
            "Download the APK below."
        val assets = "[" + apkAsset() + "," +
            apkAsset(
                url = v7Url, digest = "sha256:$shaV7",
                size = 28000,
                name = "music-downloader-armeabi-v7a.apk",
            ) + "," +
            apkAsset(
                url = armUrl, digest = "sha256:$shaArm",
                size = 30000,
                name = "music-downloader-arm64-v8a.apk",
            ) + "]"
        val arm = UpdateChecker.parseReleaseApi(
            releaseApiJson(body, assets),
            listOf("arm64-v8a", "armeabi-v7a"),
        )
        assertEquals("arm64-v8a", arm!!.abi)
        assertEquals(armUrl, arm.apkUrl)
        assertEquals(shaArm, arm.apkSha256)
        assertEquals(30000L, arm.apkSizeBytes)
        assertEquals("- Smaller update", arm.notes)

        val v7 = UpdateChecker.parseReleaseApi(
            releaseApiJson(body, assets), listOf("armeabi-v7a"),
        )
        assertEquals("armeabi-v7a", v7!!.abi)
        assertEquals(shaV7, v7.apkSha256)
    }

    @Test
    fun parseReleaseApi_missingOrBadSplitFallsToUniversal() {
        val body = "versionCode: 59 / versionName: 2.56\n" +
            "apkSize: 12345\napkSha256: $sha\n" +
            "apkArm64V8aSize: 30000\n" +
            "apkArm64V8aSha256: ${"d".repeat(64)}\n\n" +
            "Download the APK below."
        // Split asset absent: universal.
        val missing = UpdateChecker.parseReleaseApi(
            releaseApiJson(body, "[${apkAsset()}]"),
            listOf("arm64-v8a"),
        )
        assertEquals("universal", missing!!.abi)
        assertEquals(apkUrl, missing.apkUrl)

        // Split body checksum disagrees with its asset digest:
        // that split is refused, universal still offered.
        val assets = "[" + apkAsset() + "," +
            apkAsset(
                url = armUrl, digest = "sha256:$shaArm",
                size = 30000,
                name = "music-downloader-arm64-v8a.apk",
            ) + "]"
        val bad = UpdateChecker.parseReleaseApi(
            releaseApiJson(body, assets), listOf("arm64-v8a"),
        )
        assertEquals("universal", bad!!.abi)
        assertEquals(sha, bad.apkSha256)
    }

    @Test
    fun updatePartFileName_keyedByAbiAndChecksum() {
        val arm = UpdateLogic.updatePartFileName("arm64-v8a", shaArm)
        val v7 = UpdateLogic.updatePartFileName("armeabi-v7a", shaV7)
        val uni = UpdateLogic.updatePartFileName("universal", sha)
        // Variants never share a resume file.
        assertEquals(3, setOf(arm, v7, uni).size)
        assertTrue(arm.endsWith(".apk.part"))
        assertTrue(arm.contains("arm64-v8a"))
        // Same variant, next release (new checksum): new file,
        // so old bytes are never appended to a different APK.
        val armNext = UpdateLogic.updatePartFileName(
            "arm64-v8a", "e".repeat(64),
        )
        assertTrue(arm != armNext)
        // Unknown ABI / bad checksum degrade to a safe name.
        assertTrue(
            UpdateLogic.updatePartFileName("x86_64", "xyz")
                .contains("universal"),
        )
    }
}

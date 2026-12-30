package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.LocalizedMessage
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EffectiveAppLanguage
import java.net.URI
import java.util.Locale

/**
 * Pure decision logic for the in-app update flow (v2.35 hardening).
 *
 * Everything here is Android-free so it is unit-testable: progress maths,
 * DownloadManager error/pause wording, and the verdict on a downloaded
 * APK before it is handed to the system installer. The ViewModel feeds
 * it live values (cursor columns, PackageManager archive info); this
 * file only decides what they mean.
 */
object UpdateLogic {

    /**
     * The one and only APK address an update may come from (v2.56):
     * the rolling release asset of this project's own GitHub repo.
     * version.json / the releases API may *describe* an update, but
     * they can no longer point the downloader at any other host, path
     * or asset name — a tampered or mistaken feed fails closed.
     */
    const val EXPECTED_APK_URL =
        "https://github.com/OfferPk/music-downloader/releases/download/" +
            "latest/music-downloader-debug.apk"

    /** The one release asset name that may be offered as the update. */
    const val EXPECTED_APK_ASSET_NAME = "music-downloader-debug.apk"

    // ---- ABI splits (v3.29) ----
    // CI publishes three APKs of the same version, all signed
    // with the same identity: the universal APK under the old
    // pinned name (already-installed copies accept only that
    // one, and it remains the fallback for any other ABI), plus
    // one split per shipped ABI. The updater picks the phone's
    // first supported ABI that has a split, so an arm64 phone
    // no longer downloads the armeabi-v7a native libs (and the
    // other way round). No ABI is dropped.
    const val ABI_UNIVERSAL = "universal"
    const val ABI_ARM64_V8A = "arm64-v8a"
    const val ABI_ARMEABI_V7A = "armeabi-v7a"

    /** ABI -> the only release asset name allowed for it. */
    private val APK_ASSET_BY_ABI = mapOf(
        ABI_UNIVERSAL to EXPECTED_APK_ASSET_NAME,
        ABI_ARM64_V8A to "music-downloader-arm64-v8a.apk",
        ABI_ARMEABI_V7A to "music-downloader-armeabi-v7a.apk",
    )

    /** The pinned asset name for [abi], or null for an unknown ABI. */
    fun assetNameForAbi(abi: String): String? =
        APK_ASSET_BY_ABI[abi.trim().lowercase(Locale.US)]

    /** The pinned download URL for [abi]'s APK, or null. */
    fun apkUrlForAbi(abi: String): String? =
        assetNameForAbi(abi)?.let { name ->
            "https://github.com/OfferPk/music-downloader/" +
                "releases/download/latest/$name"
        }

    /** Which ABI a pinned asset name belongs to, or null. */
    fun abiForAssetName(name: String): String? =
        APK_ASSET_BY_ABI.entries.firstOrNull {
            it.value.equals(name.trim(), ignoreCase = true)
        }?.key

    /** Which ABI a pinned APK URL belongs to, or null. */
    fun abiForApkUrl(url: String): String? {
        if (!isAllowedApkUrl(url)) return null
        val name = try {
            URI(url.trim()).path.substringAfterLast('/')
        } catch (_: Exception) {
            return null
        }
        return abiForAssetName(name)
    }

    /**
     * Pick the APK variant for this phone: its first supported
     * ABI that has a published split, else the universal APK
     * when published, else null (nothing safe to offer — the
     * caller must not guess another ABI's file). Pure.
     */
    fun chooseAbi(
        supportedAbis: List<String>,
        availableAbis: Collection<String>,
    ): String? {
        val available = availableAbis
            .map { it.trim().lowercase(Locale.US) }.toSet()
        for (abi in supportedAbis) {
            val clean = abi.trim().lowercase(Locale.US)
            if (clean in available && assetNameForAbi(clean) != null) {
                return clean
            }
        }
        return ABI_UNIVERSAL.takeIf { it in available }
    }

    /**
     * On-disk name for a downloaded update APK (v3.29): keyed
     * by ABI + published checksum, so bytes of one variant can
     * never be resumed, reused or installed as another. The
     * pre-v3.29 single name is migrated only when the saved
     * pending download is this exact release (ViewModel).
     */
    fun updateApkFileName(abi: String, apkSha256: String): String {
        val safeAbi = assetNameForAbi(abi)?.let {
            abi.trim().lowercase(Locale.US)
        } ?: ABI_UNIVERSAL
        val safeSha = cleanSha256(apkSha256)?.take(12) ?: "unknown"
        return "music-downloader-update-$safeAbi-$safeSha.apk"
    }

    /** Resume (.part) name matching [updateApkFileName]. */
    fun updatePartFileName(abi: String, apkSha256: String): String =
        updateApkFileName(abi, apkSha256) + ".part"

    /** Hosts the update *metadata* (version.json / releases API) may
     * be fetched from, including after a redirect. */
    private val METADATA_HOSTS = setOf("offerpk.github.io", "api.github.com")

    /**
     * True only for the exact pinned APK URL: https, host github.com,
     * no credentials, no non-standard port, no query/fragment, and
     * exactly this repo's rolling-release asset path (host and path
     * compared case-insensitively, as GitHub treats them).
     */
    fun isAllowedApkUrl(url: String): Boolean = try {
        val uri = URI(url.trim())
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("github.com", ignoreCase = true) &&
            uri.userInfo == null &&
            (uri.port == -1 || uri.port == 443) &&
            uri.rawQuery == null &&
            uri.rawFragment == null &&
            APK_ASSET_BY_ABI.values.any { assetName ->
                uri.path.equals(
                    "/OfferPk/music-downloader/releases/download/" +
                        "latest/$assetName",
                    ignoreCase = true,
                )
            }
    } catch (_: Exception) {
        false
    }

    /**
     * True only for https metadata URLs on this project's own Pages
     * site or the GitHub API — checked on the first request and on
     * every redirect hop, so a redirect can never move the update
     * check to another host.
     */
    /** v4.06: APK redirect hosts only (data-burn guard). */
    fun isAllowedApkRedirectUrl(url: String): Boolean = try {
        val uri = URI(url.trim())
        uri.scheme.equals("https", ignoreCase = true) &&
            (uri.host?.lowercase(Locale.US) ?: "") in setOf(
                "github.com",
                "release-assets.githubusercontent.com",
                "objects.githubusercontent.com",
            ) && uri.userInfo == null &&
            (uri.port == -1 || uri.port == 443)
    } catch (_: Exception) {
        false
    }

    fun isAllowedMetadataUrl(url: String): Boolean = try {
        val uri = URI(url.trim())
        uri.scheme.equals("https", ignoreCase = true) &&
            (uri.host?.lowercase(Locale.US) ?: "") in METADATA_HOSTS &&
            uri.userInfo == null &&
            (uri.port == -1 || uri.port == 443)
    } catch (_: Exception) {
        false
    }

    /**
     * Normalise a published SHA-256 to lowercase hex, or null when it
     * is not exactly 64 hex characters. Accepts the GitHub API's
     * "sha256:<hex>" digest form as well as bare hex.
     */
    fun cleanSha256(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.US)
            ?.removePrefix("sha256:")?.trim() ?: return null
        return value.takeIf {
            it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' }
        }
    }

    /**
     * True when a release carries everything needed to download and
     * verify an update safely: the pinned URL, a well-formed SHA-256
     * and a positive expected size. Anything less is not downloaded.
     */
    fun isTrustedRelease(
        apkUrl: String,
        apkSha256: String,
        apkSizeBytes: Long,
    ): Boolean =
        isAllowedApkUrl(apkUrl) &&
            cleanSha256(apkSha256) != null &&
            // v4.16: sane upper bound, fail-closed.
            apkSizeBytes in 1L..2_147_483_648L

    /**
     * What the user must be told BEFORE an update download
     * starts (v3.22). The APK is about 71 MB, yet the old
     * prompt never mentioned size at all: one tap on
     * "Download & Install" silently spent that much mobile
     * data and disk. Babar found out at 56% (40 of 71.3 MB).
     *
     * [remainingBytes] is what will actually travel now —
     * a kept .part from an earlier attempt is not fetched
     * again, so the warning quotes the remainder, not the
     * full size, when part is already on the phone.
     */
    data class UpdateSizeWarning(
        val totalBytes: Long,
        val alreadyHaveBytes: Long,
        val remainingBytes: Long,
        /** Remaining download is big enough to deserve a
         *  plain "large download" caution. */
        val isLarge: Boolean,
        /** On a metered (mobile data) connection with bytes
         *  still to fetch: warn about the data package. */
        val meteredWarning: Boolean,
        /** The user set downloads to Wi-Fi only, but is on
         *  mobile data now. Warn; never block — the update
         *  may be the fix they are waiting for. */
        val wifiOnlyConflict: Boolean,
        /** Free space cannot hold the remainder plus
         *  Android's install copy (plus the same margin
         *  the download itself demands, v4.51). */
        val lowSpace: Boolean,
        val freeBytes: Long,
        /** Remainder + install copy: the honest space
         *  the whole job needs (v4.51). 0 when the
         *  .part is already complete. */
        val neededBytes: Long = 0L,
    )

    /** Remaining bytes at/above which an update is "large". */
    const val LARGE_UPDATE_BYTES: Long = 20L * 1024L * 1024L

    /**
     * Kept .part bytes the size warning may quote
     * (v4.49 Core 9). The sha-keyed part name already
     * proves which release its bytes belong to, so it
     * counts with NO pending record — Cancel parks by
     * clearing the pending record and keeping the
     * .part, and the old samePending-only rule then
     * quoted the full size again: a false metered
     * warning, and a manual-override earned from a
     * warning that was not true. The legacy
     * single-name part proves nothing by itself, so
     * it counts only under the exact same pending
     * record, and only when no sha-keyed part exists
     * (the adoption rule the download itself uses).
     * The result is clamped to 0..[totalBytes]; a part
     * longer than the published APK is another asset
     * and counts as nothing kept.
     */
    fun keptPartBytes(
        totalBytes: Long,
        shaKeyedPartBytes: Long?,
        legacyPartBytes: Long?,
        samePending: Boolean,
    ): Long {
        val total = totalBytes.coerceAtLeast(0L)
        val kept = when {
            shaKeyedPartBytes != null -> shaKeyedPartBytes
            samePending && legacyPartBytes != null ->
                legacyPartBytes
            else -> 0L
        }
        return if (kept in 0..total) kept else 0L
    }

    /**
     * Decide the pre-download size warning from live values.
     * [alreadyHaveBytes] is the kept .part length (clamped
     * to the total; a longer part belongs to another asset
     * and counts as nothing kept). [freeBytes]
     * Long.MAX_VALUE means unknown and never warns.
     */
    fun sizeWarning(
        apkSizeBytes: Long,
        alreadyHaveBytes: Long,
        freeBytes: Long,
        metered: Boolean,
        wifiOnlyDownloads: Boolean,
    ): UpdateSizeWarning {
        val total = apkSizeBytes.coerceAtLeast(0L)
        val have = if (alreadyHaveBytes in 0..total) {
            alreadyHaveBytes
        } else {
            0L
        }
        val remaining = total - have
        return UpdateSizeWarning(
            totalBytes = total,
            alreadyHaveBytes = have,
            remainingBytes = remaining,
            isLarge = remaining >= LARGE_UPDATE_BYTES,
            meteredWarning = metered && remaining > 0L,
            wifiOnlyConflict = metered && wifiOnlyDownloads &&
                remaining > 0L,
            // v4.51 Core 2: install copy counted, so
            // the warning fires before data is spent on
            // a download Android then cannot install.
            lowSpace = remaining > 0L &&
                freeBytes != Long.MAX_VALUE &&
                !UpdateDownloadPolicy.hasSpaceFor(
                    freeBytes, remaining, total,
                ),
            freeBytes = freeBytes,
            neededBytes = UpdateDownloadPolicy
                .spaceNeededBytes(remaining, total),
        )
    }

    /** Download percent 0..100, or null when the total size is unknown yet. */
    fun percent(doneBytes: Long, totalBytes: Long): Int? {
        if (totalBytes <= 0L) return null
        val done = doneBytes.coerceIn(0L, totalBytes)
        // v4.16: divide first on huge totals so done*100
        // cannot overflow-wrap to a false 0%.
        return if (totalBytes > Long.MAX_VALUE / 100L) {
            ((done / (totalBytes / 100L)).toInt())
                .coerceIn(0, 100)
        } else {
            ((done * 100L) / totalBytes).toInt()
                .coerceIn(0, 100)
        }
    }

    /** "12.4 MB" / "820 KB" / "512 B" — one decimal, never negative. */
    fun formatBytes(
        bytes: Long,
        urdu: Boolean = EffectiveAppLanguage.isUrdu(),
    ): String {
        val safe = bytes.coerceAtLeast(0L)
        val mb = if (urdu) "ایم بی" else "MB"
        val kb = if (urdu) "کے بی" else "KB"
        val b = if (urdu) "بائٹ" else "B"
        return when {
            safe >= 1024L * 1024L ->
                String.format(
                    Locale.US, "%.1f $mb",
                    safe / (1024.0 * 1024.0),
                )
            safe >= 1024L ->
                String.format(Locale.US, "%.0f $kb", safe / 1024.0)
            else -> "$safe $b"
        }
    }

    /** "12.4 MB of 68.9 MB", or just the downloaded amount if total unknown. */
    fun progressLabel(
        doneBytes: Long,
        totalBytes: Long,
        urdu: Boolean = EffectiveAppLanguage.isUrdu(),
    ): String =
        if (totalBytes > 0L) {
            if (urdu) {
                "${formatBytes(totalBytes, true)} میں سے " +
                    formatBytes(doneBytes, true)
            } else {
                "${formatBytes(doneBytes)} of " +
                    formatBytes(totalBytes)
            }
        } else if (urdu) {
            "${formatBytes(doneBytes, true)} ڈاؤن لوڈ ہو گیا"
        } else {
            "${formatBytes(doneBytes)} downloaded"
        }

    /**
     * Plain-language reason for a failed update download, as a
     * string resource (EN/UR) the ViewModel resolves.
     * [reason] is DownloadManager.COLUMN_REASON: its ERROR_* codes
     * (1000..1008) or the raw HTTP status when the server refused.
     */
    fun downloadErrorMessage(reason: Int): LocalizedMessage = when {
        reason == 1005 -> LocalizedMessage(R.string.err_update_no_space)
        reason == 1006 ->
            LocalizedMessage(R.string.err_update_storage_unavailable)
        reason == 1007 ->
            LocalizedMessage(R.string.err_update_could_not_resume)
        reason == 1001 || reason == 1008 ->
            LocalizedMessage(R.string.err_update_could_not_save)
        reason in 400..599 -> LocalizedMessage(
            R.string.err_update_server_refused, listOf(reason),
        )
        else -> LocalizedMessage(R.string.err_update_download_failed)
    }

    /**
     * Why a download is paused (DownloadManager PAUSED_* codes), or
     * null when it is simply running/queued and needs no explanation.
     */
    fun pausedMessage(reason: Int): LocalizedMessage? = when (reason) {
        1 -> LocalizedMessage(R.string.err_update_paused_retry)
        2 -> LocalizedMessage(R.string.err_update_paused_internet)
        3 -> LocalizedMessage(R.string.err_update_paused_wifi)
        4 -> LocalizedMessage(R.string.err_update_paused_continue)
        else -> null
    }

    /** Verdict on a downloaded APK before the installer ever sees it. */
    sealed interface ApkVerdict {
        data object Ok : ApkVerdict
        data class Bad(val message: LocalizedMessage) : ApkVerdict

        /**
         * Verification itself could not run (signer/hash
         * unreadable, v4.14): not proof the file is bad, so
         * the kept APK must not be deleted — retry instead
         * of a full re-download on metered data.
         */
        data class Unverifiable(
            val message: LocalizedMessage,
        ) : ApkVerdict
    }

    /**
     * Decide whether a downloaded file may be offered for install.
     *
     * The update must be this same app, strictly newer than what is
     * installed, and signed with the same key as the installed app —
     * Android refuses to install over a different signature, and the
     * user should hear that from us in plain words, not as a cryptic
     * system error after tapping Install. (This only *checks* the
     * signature; the signing setup itself is never changed here.)
     *
     * A null [archivePackage]/[archiveVersionCode] means the file could
     * not be read as an APK at all (truncated or corrupt download).
     * [signerMatches] null means the signer could not be read.
     *
     * v2.56: when the release metadata published an expected size /
     * SHA-256 (CI writes both into version.json and the release), the
     * downloaded bytes must match them exactly — a mismatch blocks
     * install with a plain-language error. This catches a corrupted,
     * truncated, swapped or wrong-asset download even before Android
     * sees it; it complements, never replaces, the signer check (the
     * signing identity itself is intentionally unchanged, so updates
     * keep installing over the installed app).
     *
     * v3.42 (Chief's phone, 2026-12-21): size/SHA-256 are judged
     * BEFORE the signer, and an unreadable signer (null) is its own
     * honest message. Before this, a corrupt or mixed-resume file
     * whose signing block no longer parsed was reported as "signed
     * differently" — blaming the signing key for a damaged
     * download, and hiding the real fix (download it again). Only
     * a file that matches the published checksum exactly AND whose
     * signer was read on both sides AND differs may say the update
     * is signed differently; that message carries both short
     * signer digests so a screenshot proves which key each side
     * has. The signing identity itself is unchanged.
     */
    /**
     * Verdicts that mean the remembered release itself is
     * stale (v4.10): the published size/checksum/version
     * no longer matches what arrived, so Retry must
     * re-check for a fresh release instead of re-downloading
     * the same wrong asset forever.
     */
    fun verdictMeansStaleRelease(verdict: ApkVerdict): Boolean =
        verdict is ApkVerdict.Bad && verdict.message.resId in setOf(
            R.string.err_update_size_mismatch,
            R.string.err_update_checksum_mismatch,
            R.string.err_update_version_mismatch,
        )

    fun apkVerdict(
        archivePackage: String?,
        archiveVersionCode: Long?,
        expectedPackage: String,
        installedVersionCode: Long,
        signerMatches: Boolean?,
        expectedSizeBytes: Long = -1L,
        actualSizeBytes: Long = -1L,
        expectedSha256: String? = null,
        actualSha256: String? = null,
        installedSignerShort: String = "",
        archiveSignerShort: String = "",
        expectedVersionCode: Long = -1L,
    ): ApkVerdict = when {
        // v4.15: exact published size+SHA proves these are
        // the right bytes; an unreadable archive then is a
        // transient verify failure, not proven damage.
        // Keep the file, never install it unverified.
        (archivePackage == null || archiveVersionCode == null) &&
            expectedSizeBytes > 0L &&
            actualSizeBytes == expectedSizeBytes &&
            cleanSha256(expectedSha256) != null &&
            cleanSha256(actualSha256) ==
            cleanSha256(expectedSha256) ->
            ApkVerdict.Unverifiable(
                LocalizedMessage(
                    R.string.err_update_signer_unreadable,
                ),
            )
        archivePackage == null || archiveVersionCode == null ->
            ApkVerdict.Bad(LocalizedMessage(R.string.err_update_file_damaged))
        archivePackage != expectedPackage ->
            ApkVerdict.Bad(LocalizedMessage(R.string.err_update_wrong_app))
        archiveVersionCode <= installedVersionCode ->
            ApkVerdict.Bad(LocalizedMessage(R.string.err_update_not_newer))
        expectedVersionCode > 0L &&
            archiveVersionCode != expectedVersionCode ->
            ApkVerdict.Bad(
                LocalizedMessage(
                    R.string.err_update_version_mismatch,
                ),
            )
        // Exact published bytes first (v3.42): a damaged/mixed
        // download is a checksum problem, never a signing verdict.
        expectedSizeBytes > 0L && actualSizeBytes != expectedSizeBytes ->
            ApkVerdict.Bad(
                LocalizedMessage(R.string.err_update_size_mismatch),
            )
        cleanSha256(expectedSha256) != null &&
            actualSha256 == null ->
            ApkVerdict.Unverifiable(
                LocalizedMessage(
                    R.string.err_update_checksum_mismatch,
                ),
            )
        cleanSha256(expectedSha256) != null &&
            cleanSha256(actualSha256) != cleanSha256(expectedSha256) ->
            ApkVerdict.Bad(
                LocalizedMessage(R.string.err_update_checksum_mismatch),
            )
        signerMatches == null -> ApkVerdict.Unverifiable(
            LocalizedMessage(R.string.err_update_signer_unreadable),
        )
        signerMatches != true -> ApkVerdict.Bad(
            LocalizedMessage(
                R.string.err_update_signed_differently,
                listOf(
                    installedSignerShort.ifEmpty { "?" },
                    archiveSignerShort.ifEmpty { "?" },
                ),
            ),
        )
        else -> ApkVerdict.Ok
    }

    /**
     * First 8 hex chars of a signer certificate SHA-256 digest,
     * for the signed-differently message (v3.42) — enough to tell
     * two keys apart in a screenshot, never the whole digest.
     * Anything that is not a clean hex digest yields "".
     */
    fun shortSignerDigest(digest: String?): String {
        val clean = digest?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.length < 8 || clean.any { it !in '0'..'9' && it !in 'a'..'f' }) {
            return ""
        }
        return clean.take(8)
    }

    // ---- Install handoff (v3.49) ----
    // Chief's phone: download 100%, Ready, system "Installing",
    // then the version never changed and the app never knew —
    // the old ACTION_VIEW handoff had no result callback at
    // all, so every refusal was silent and Retry reopened the
    // same dead door. Installs now go through a
    // PackageInstaller session whose status comes back here:
    // these pure decisions turn that status (and a persisted
    // attempt found on the next launch) into honest state.

    /** What a PackageInstaller status means for the UI. */
    enum class InstallStatusKind {
        SUCCESS, NEEDS_CONFIRMATION, CANCELLED, BLOCKED,
        STORAGE, CONFLICT, INCOMPATIBLE, INVALID, FAILED,
    }

    /**
     * Map a PackageInstaller STATUS_* value (passed as a raw
     * Int so this stays Android-free and unit-testable):
     * SUCCESS 0, FAILURE 1, FAILURE_BLOCKED 2,
     * FAILURE_ABORTED 3, FAILURE_INVALID 4,
     * FAILURE_CONFLICT 5, FAILURE_STORAGE 6,
     * FAILURE_INCOMPATIBLE 7, PENDING_USER_ACTION -1.
     * Unknown values are a plain failure, never a success.
     */
    fun installStatusKind(status: Int): InstallStatusKind =
        when (status) {
            0 -> InstallStatusKind.SUCCESS
            -1 -> InstallStatusKind.NEEDS_CONFIRMATION
            3 -> InstallStatusKind.CANCELLED
            2 -> InstallStatusKind.BLOCKED
            6 -> InstallStatusKind.STORAGE
            5 -> InstallStatusKind.CONFLICT
            7 -> InstallStatusKind.INCOMPATIBLE
            4 -> InstallStatusKind.INVALID
            else -> InstallStatusKind.FAILED
        }

    /** What a persisted install attempt means on launch. */
    enum class InstallAttemptAction {
        /** No attempt recorded: nothing to reconcile. */
        NONE,
        /** The version moved: the install landed, clear it. */
        LANDED,
        /** Still the old version: it never completed — say
         *  so plainly and offer Retry from the kept APK. */
        NOT_COMPLETED,
    }

    fun installAttemptAction(
        installedVersionCode: Long,
        attemptVersionCode: Long,
    ): InstallAttemptAction = when {
        attemptVersionCode <= 0L -> InstallAttemptAction.NONE
        installedVersionCode >= attemptVersionCode ->
            InstallAttemptAction.LANDED
        else -> InstallAttemptAction.NOT_COMPLETED
    }

    /**
     * Clean the system's install-failure message for the
     * dialog and Diagnostics (v3.49): one line, capped, no
     * control characters. The message is Android's own
     * wording (e.g. an INSTALL_FAILED_* reason) — showing it
     * verbatim is the whole point, so nothing else is
     * stripped; it carries no link, path or personal data.
     */
    fun cleanInstallMessage(raw: String?): String =
        raw.orEmpty()
            .lineSequence()
            .map { line ->
                line.filter { !it.isISOControl() }.trim()
            }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
            .take(200)

    /**
     * Clean release notes for the update dialog: normalise line
     * endings, drop control characters, collapse blank-line runs and
     * cap the length, so a bad or oversized feed can never flood or
     * garble the dialog. The publish pipeline applies the same rules
     * when generating the notes; this is the on-device belt to its
     * braces, and old feeds without notes simply yield "".
     */
    fun cleanNotes(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n')
            .map { if (it == '\t') ' ' else it }
            .filter { it == '\n' || !it.isISOControl() }
            .joinToString("")
            .lines().map { it.trimEnd() }
        val collapsed = mutableListOf<String>()
        for (line in lines) {
            if (line.isBlank() && (collapsed.isEmpty() || collapsed.last().isBlank())) {
                continue
            }
            collapsed += line
        }
        return collapsed.joinToString("\n").trim()
            .take(MAX_NOTES_CHARS).trim()
    }

    /**
     * The what's-new section of a GitHub release body (the fallback
     * update feed), or "" when the body has none — every release
     * published before the notes pipeline. The version lines always
     * precede this section, so notes can never spoof the version.
     */
    fun whatsNewFromReleaseBody(body: String): String {
        val section = body.substringAfter("\n$WHATS_NEW_MARKER\n", "")
        if (section.isEmpty()) return ""
        return cleanNotes(section.substringBefore("\n\nDownload the APK below"))
    }

    private const val WHATS_NEW_MARKER = "What's new:"
    private const val MAX_NOTES_CHARS = 500
}

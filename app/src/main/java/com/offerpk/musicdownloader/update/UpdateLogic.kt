package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.LocalizedMessage
import com.offerpk.musicdownloader.R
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

    /** Download percent 0..100, or null when the total size is unknown yet. */
    fun percent(doneBytes: Long, totalBytes: Long): Int? {
        if (totalBytes <= 0L) return null
        val done = doneBytes.coerceIn(0L, totalBytes)
        return ((done * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }

    /** "12.4 MB" / "820 KB" / "512 B" — one decimal, never negative. */
    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1024L * 1024L ->
                String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            safe >= 1024L ->
                String.format(Locale.US, "%.0f KB", safe / 1024.0)
            else -> "$safe B"
        }
    }

    /** "12.4 MB of 68.9 MB", or just the downloaded amount if total unknown. */
    fun progressLabel(doneBytes: Long, totalBytes: Long): String =
        if (totalBytes > 0L) {
            "${formatBytes(doneBytes)} of ${formatBytes(totalBytes)}"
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
     */
    fun apkVerdict(
        archivePackage: String?,
        archiveVersionCode: Long?,
        expectedPackage: String,
        installedVersionCode: Long,
        signerMatches: Boolean?,
    ): ApkVerdict = when {
        archivePackage == null || archiveVersionCode == null ->
            ApkVerdict.Bad(LocalizedMessage(R.string.err_update_file_damaged))
        archivePackage != expectedPackage ->
            ApkVerdict.Bad(LocalizedMessage(R.string.err_update_wrong_app))
        archiveVersionCode <= installedVersionCode ->
            ApkVerdict.Bad(LocalizedMessage(R.string.err_update_not_newer))
        signerMatches != true -> ApkVerdict.Bad(
            LocalizedMessage(R.string.err_update_signed_differently),
        )
        else -> ApkVerdict.Ok
    }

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

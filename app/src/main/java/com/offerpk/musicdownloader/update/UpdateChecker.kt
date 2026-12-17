package com.offerpk.musicdownloader.update

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** The newest release the app knows about. */
data class LatestRelease(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    /** Optional short "what's new" from version.json; empty when absent. */
    val notes: String = "",
)

/** What the update check found. */
sealed interface CheckResult {
    /** A newer version exists — offer it. */
    data class Newer(val release: LatestRelease) : CheckResult
    /** Checked fine, this is already the newest. */
    data object UpToDate : CheckResult
    /**
     * The check itself failed. [offline] is true when the phone could
     * not reach the server at all (no internet / DNS / timeout), false
     * when the server answered badly — so a manual check can say which
     * one it was instead of always blaming the internet. A background
     * check stays silent either way.
     */
    data class Unreachable(val offline: Boolean) : CheckResult
}

/**
 * Checks GitHub for a newer version of this app.
 *
 * No user data is sent anywhere: the check only fetches a public version
 * number and a public APK link from GitHub (the project's own release).
 * No account, no analytics, no tracking.
 */
object UpdateChecker {
    /** Small file on the project's own Pages site — the source of truth. */
    const val VERSION_JSON_URL =
        "https://offerpk.github.io/music-downloader/version.json"

    /** Fallback: the rolling release on GitHub (its notes carry the version). */
    const val RELEASE_API_URL =
        "https://api.github.com/repos/OfferPk/music-downloader/releases/tags/latest"

    /** Last resort if a release carries no usable download link. */
    const val FALLBACK_APK_URL =
        "https://github.com/OfferPk/music-downloader/releases/download/latest/music-downloader-debug.apk"

    private const val TIMEOUT_MS = 10_000

    /**
     * Returns [CheckResult.Newer] when a newer version exists, [CheckResult.UpToDate]
     * when this is already the newest, and [CheckResult.Unreachable] on any
     * failure (no internet, bad response). Never throws.
     */
    fun checkForUpdate(context: Context): CheckResult {
        val installed = installedVersionCode(context)
        val first = fetchFromVersionJson()
        val latest = first.release ?: fetchFromReleaseApi().release
            ?: return CheckResult.Unreachable(offline = first.offline)
        return if (latest.versionCode > installed) {
            CheckResult.Newer(latest)
        } else {
            CheckResult.UpToDate
        }
    }

    fun installedVersionCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(info)
    }

    fun installedVersionName(context: Context): String {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return info.versionName ?: ""
    }

    /** One fetch attempt: a release, or why there is none. */
    private class FetchOutcome(val release: LatestRelease?, val offline: Boolean)

    private fun fetchFromVersionJson(): FetchOutcome {
        val body = httpGet(VERSION_JSON_URL)
        val release = body.text?.let { parseVersionJson(it) }
        return FetchOutcome(release, offline = body.offline)
    }

    private fun fetchFromReleaseApi(): FetchOutcome {
        val body = httpGet(RELEASE_API_URL)
        val release = body.text?.let { parseReleaseApi(it) }
        return FetchOutcome(release, offline = body.offline)
    }

    /**
     * Parses version.json: {"versionCode": 3, "versionName": "2.1",
     * "apkUrl": "...", "notes": "..."}. The notes field is optional
     * (older feeds omit it) and only read when it really is a string,
     * so a malformed notes value can never break the update check.
     * Pure function — null when anything essential is missing.
     */
    fun parseVersionJson(json: String): LatestRelease? {
        return try {
            val obj = JSONObject(json)
            val code = obj.optLong("versionCode", -1)
            val name = obj.optString("versionName", "").trim()
            val url = obj.optString("apkUrl", "").trim()
            if (code <= 0 || name.isEmpty() || !url.startsWith("https://")) null
            else LatestRelease(
                code,
                name,
                url,
                notes = UpdateLogic.cleanNotes(obj.opt("notes") as? String),
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses the GitHub releases API response. The rolling release's body
     * carries "versionCode: N" and "versionName: X.Y" lines first, then
     * an optional "What's new:" section (both written by the CI
     * workflow from release-notes.txt); the APK link comes from the
     * first asset. Bodies from before the notes pipeline have no
     * section and simply yield empty notes.
     * Pure function — null when anything is missing or unusable.
     */
    fun parseReleaseApi(json: String): LatestRelease? {
        return try {
            val obj = JSONObject(json)
            val body = obj.optString("body", "")
            val code = Regex("""versionCode:\s*(\d+)""").find(body)
                ?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
            val name = Regex("""versionName:\s*([0-9][0-9A-Za-z.\-]*)""").find(body)
                ?.groupValues?.getOrNull(1) ?: return null
            val assets = obj.optJSONArray("assets")
            val url = if (assets != null && assets.length() > 0) {
                assets.getJSONObject(0).optString("browser_download_url", "").trim()
            } else {
                ""
            }
            if (code <= 0 || name.isEmpty()) null
            else LatestRelease(
                code,
                name,
                url.ifEmpty { FALLBACK_APK_URL },
                notes = UpdateLogic.whatsNewFromReleaseBody(body),
            )
        } catch (_: Exception) {
            null
        }
    }

    private class HttpOutcome(val text: String?, val offline: Boolean)

    private fun httpGet(url: String): HttpOutcome {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "MusicDownloader-UpdateCheck")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                // The server answered — this is not an offline phone.
                return HttpOutcome(null, offline = false)
            }
            HttpOutcome(
                connection.inputStream.bufferedReader().use { it.readText() },
                offline = false,
            )
        } catch (_: java.io.IOException) {
            // Unknown host, connect/read timeout, connection reset:
            // the phone could not reach the server.
            HttpOutcome(null, offline = true)
        } catch (_: Exception) {
            HttpOutcome(null, offline = false)
        } finally {
            connection?.disconnect()
        }
    }
}

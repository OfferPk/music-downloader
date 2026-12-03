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
)

/** What the update check found. */
sealed interface CheckResult {
    /** A newer version exists — offer it. */
    data class Newer(val release: LatestRelease) : CheckResult
    /** Checked fine, this is already the newest. */
    data object UpToDate : CheckResult
    /** No internet, bad response, anything else — stay silent. */
    data object Unreachable : CheckResult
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
        val latest = fetchFromVersionJson() ?: fetchFromReleaseApi() ?: return CheckResult.Unreachable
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

    private fun fetchFromVersionJson(): LatestRelease? {
        return try {
            val body = httpGet(VERSION_JSON_URL) ?: return null
            parseVersionJson(body)
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromReleaseApi(): LatestRelease? {
        return try {
            val body = httpGet(RELEASE_API_URL) ?: return null
            parseReleaseApi(body)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses version.json: {"versionCode": 3, "versionName": "2.1", "apkUrl": "..."}.
     * Pure function — null when anything is missing or unusable.
     */
    fun parseVersionJson(json: String): LatestRelease? {
        return try {
            val obj = JSONObject(json)
            val code = obj.optLong("versionCode", -1)
            val name = obj.optString("versionName", "").trim()
            val url = obj.optString("apkUrl", "").trim()
            if (code <= 0 || name.isEmpty() || !url.startsWith("https://")) null
            else LatestRelease(code, name, url)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses the GitHub releases API response. The rolling release's notes
     * carry "versionCode: N" and "versionName: X.Y" lines (written by the
     * CI workflow); the APK link comes from the first asset.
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
            else LatestRelease(code, name, url.ifEmpty { FALLBACK_APK_URL })
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(url: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "MusicDownloader-UpdateCheck")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}

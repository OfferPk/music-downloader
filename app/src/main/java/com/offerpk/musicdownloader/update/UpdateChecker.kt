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
    /**
     * Published SHA-256 (lowercase hex) and exact size of the APK
     * (v2.56). CI writes both into version.json and the release; the
     * downloaded file must match them before install. Empty/-1 only
     * for a release reconstructed without metadata — such a release
     * is untrusted and is never downloaded (see UpdateLogic).
     */
    val apkSha256: String = "",
    val apkSizeBytes: Long = -1L,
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

    /**
     * The only APK address an update may use (pinned in UpdateLogic).
     * There is deliberately no unverified fallback link any more: a
     * release without a matching published checksum is not offered.
     */
    const val EXPECTED_APK_URL = UpdateLogic.EXPECTED_APK_URL

    private const val TIMEOUT_MS = 10_000

    /**
     * Returns [CheckResult.Newer] when a newer version exists, [CheckResult.UpToDate]
     * when this is already the newest, and [CheckResult.Unreachable] on any
     * failure (no internet, bad response). Never throws.
     */
    fun checkForUpdate(context: Context): CheckResult {
        val installed = installedVersionCode(context)
        // Both sources are consulted every check (v3.05). The
        // old order — version.json first, releases API only
        // when version.json failed to parse — let a stale but
        // valid published version hide a newer release: Pages
        // can serve yesterday's version.json after today's
        // release is already published, and "not newer than
        // installed" was reported as UpToDate without ever
        // asking the releases API. A stale-but-newer
        // version.json was just as bad: its checksum no longer
        // matches the rolling APK asset, so the download
        // failed verification. The auto check runs at most
        // once per 6 hours, so one extra small request is
        // cheap insurance.
        val fromVersionJson = fetchFromVersionJson()
        val fromReleaseApi = fetchFromReleaseApi()
        return decide(
            installedVersionCode = installed,
            fromVersionJson = fromVersionJson.release,
            fromReleaseApi = fromReleaseApi.release,
            versionJsonOffline = fromVersionJson.offline,
            releaseApiOffline = fromReleaseApi.offline,
        )
    }

    /**
     * Pick the newest release either source published (v3.05).
     * On a version tie the releases API wins: its digest is
     * GitHub's own for the actual rolling asset, so it can
     * never be the stale checksum. UpToDate only when every
     * source that answered agrees nothing newer exists;
     * Unreachable only when neither source produced a release,
     * offline only when both could not be reached at all.
     * Pure function.
     */
    fun decide(
        installedVersionCode: Long,
        fromVersionJson: LatestRelease?,
        fromReleaseApi: LatestRelease?,
        versionJsonOffline: Boolean,
        releaseApiOffline: Boolean,
    ): CheckResult {
        val latest = when {
            fromVersionJson == null -> fromReleaseApi
            fromReleaseApi == null -> fromVersionJson
            fromReleaseApi.versionCode >=
                fromVersionJson.versionCode -> fromReleaseApi
            else -> fromVersionJson
        } ?: return CheckResult.Unreachable(
            offline = versionJsonOffline && releaseApiOffline,
        )
        return if (latest.versionCode > installedVersionCode) {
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
     * "apkUrl": "...", "apkSize": 123, "apkSha256": "<hex>",
     * "notes": "..."}. The notes field is optional (older feeds omit
     * it) and only read when it really is a string, so a malformed
     * notes value can never break the update check.
     *
     * v2.56: the APK URL must be exactly this project's pinned
     * rolling-release asset, and a well-formed SHA-256 plus a
     * positive size must be published with it — otherwise the feed
     * is rejected and the releases-API fallback is tried instead.
     * Pure function — null when anything essential is missing.
     */
    fun parseVersionJson(json: String): LatestRelease? {
        return try {
            val obj = JSONObject(json)
            val code = obj.optLong("versionCode", -1)
            val name = obj.optString("versionName", "").trim()
            val url = obj.optString("apkUrl", "").trim()
            val sha256 = UpdateLogic.cleanSha256(
                obj.opt("apkSha256") as? String,
            )
            val size = obj.optLong("apkSize", -1L)
            if (code <= 0 || name.isEmpty() || sha256 == null || size <= 0L ||
                !UpdateLogic.isTrustedRelease(url, sha256, size)
            ) {
                null
            } else {
                LatestRelease(
                    code,
                    name,
                    url,
                    notes = UpdateLogic.cleanNotes(obj.opt("notes") as? String),
                    apkSha256 = sha256,
                    apkSizeBytes = size,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses the GitHub releases API response. The rolling release's body
     * carries "versionCode: N" and "versionName: X.Y" lines first, then
     * "apkSize:" / "apkSha256:" lines, then an optional "What's new:"
     * section (all written by the CI workflow); the APK link, size and
     * digest come from the asset named exactly
     * [UpdateLogic.EXPECTED_APK_ASSET_NAME] — never merely the first
     * asset, so a sidecar checksum file or any other asset can never
     * be mistaken for the APK.
     *
     * v2.56: the asset URL must be the pinned rolling-release URL and
     * GitHub's own asset digest ("sha256:<hex>") plus size must be
     * present; when the body also publishes apkSha256/apkSize they
     * must agree with the asset, or the release is rejected. There is
     * no unverified fallback link any more.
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
            val assets = obj.optJSONArray("assets") ?: return null
            var url = ""
            var sha256: String? = null
            var size = -1L
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.optString("name", "") ==
                    UpdateLogic.EXPECTED_APK_ASSET_NAME
                ) {
                    url = asset.optString("browser_download_url", "").trim()
                    sha256 = UpdateLogic.cleanSha256(
                        asset.opt("digest") as? String,
                    )
                    size = asset.optLong("size", -1L)
                    break
                }
            }
            val bodySha = UpdateLogic.cleanSha256(
                Regex("(?m)^apkSha256:\\s*(\\S+)\\s*$").find(body)
                    ?.groupValues?.getOrNull(1),
            )
            val bodySize = Regex("(?m)^apkSize:\\s*(\\d+)\\s*$").find(body)
                ?.groupValues?.getOrNull(1)?.toLongOrNull()
            if (code <= 0 || name.isEmpty() || sha256 == null || size <= 0L ||
                !UpdateLogic.isTrustedRelease(url, sha256, size) ||
                (bodySha != null && bodySha != sha256) ||
                (bodySize != null && bodySize != size)
            ) {
                null
            } else {
                LatestRelease(
                    code,
                    name,
                    url,
                    notes = UpdateLogic.whatsNewFromReleaseBody(body),
                    apkSha256 = sha256,
                    apkSizeBytes = size,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private class HttpOutcome(val text: String?, val offline: Boolean)

    /**
     * GET a metadata URL, following at most [MAX_REDIRECTS] redirects
     * manually: every hop (including the first) must stay https on an
     * allowed metadata host, so a redirect can never move the update
     * check to another server. The body is capped — version.json and
     * the releases API answer are both small.
     */
    private fun httpGet(url: String): HttpOutcome {
        var current = url
        for (attempt in 0..MAX_REDIRECTS) {
            if (!UpdateLogic.isAllowedMetadataUrl(current)) {
                return HttpOutcome(null, offline = false)
            }
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(current).openConnection() as HttpURLConnection)
                    .apply {
                        connectTimeout = TIMEOUT_MS
                        readTimeout = TIMEOUT_MS
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty(
                            "User-Agent", "MusicDownloader-UpdateCheck",
                        )
                    }
                val status = connection.responseCode
                if (status in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                        ?: return HttpOutcome(null, offline = false)
                    current = URL(URL(current), location).toString()
                    continue
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    // The server answered — this is not an offline phone.
                    return HttpOutcome(null, offline = false)
                }
                val bytes = connection.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    val out = java.io.ByteArrayOutputStream()
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        if (out.size() > MAX_METADATA_BYTES) {
                            return HttpOutcome(null, offline = false)
                        }
                    }
                    out.toByteArray()
                }
                return HttpOutcome(String(bytes, Charsets.UTF_8), offline = false)
            } catch (_: java.io.IOException) {
                // Unknown host, connect/read timeout, connection reset:
                // the phone could not reach the server.
                return HttpOutcome(null, offline = true)
            } catch (_: Exception) {
                return HttpOutcome(null, offline = false)
            } finally {
                connection?.disconnect()
            }
        }
        // Too many redirects — the server answered badly.
        return HttpOutcome(null, offline = false)
    }

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private const val MAX_REDIRECTS = 3
    private const val MAX_METADATA_BYTES = 1_000_000
}

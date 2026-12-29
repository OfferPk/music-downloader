package com.offerpk.musicdownloader.update

import android.content.Context
import android.os.Build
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
    /**
     * Which APK variant this is (v3.29): "arm64-v8a",
     * "armeabi-v7a" or "universal". The URL, size and SHA-256
     * above always describe THIS variant's exact bytes, and
     * the resume file is keyed by it, so variants never mix.
     */
    val abi: String = UpdateLogic.ABI_UNIVERSAL,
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
     * Overall check deadline (v4.30): per-read timeouts
     * alone let a slow-drip server hold "Checking…"
     * forever (each byte resets the read clock). Both
     * sources together must finish inside this budget.
     */
    const val CHECK_DEADLINE_MS = 25_000L

    /** Milliseconds left until [deadlineMs]; <=0 = over. */
    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        deadlineMs - nowMs

    fun deadlineExceeded(deadlineMs: Long, nowMs: Long): Boolean =
        remainingMs(deadlineMs, nowMs) <= 0L

    /**
     * One check's live connections (v4.48 Core 6).
     * Cancelling a check used to cancel only the
     * coroutine job: the blocking reads ran on, the
     * sockets stayed open to the deadline, and a
     * superseding check stacked a second pair of
     * requests on top. A session registers every
     * connection it opens; [cancel] disconnects them
     * all at once, which unblocks the reads, and a
     * connection opened after cancel is refused
     * registration so its caller disconnects it
     * instead of leaking a fresh socket.
     */
    class CheckSession {
        @Volatile
        var cancelled: Boolean = false
            private set

        private val connections =
            java.util.Collections.synchronizedSet(
                mutableSetOf<HttpURLConnection>(),
            )

        /** Track [connection]; false = already cancelled. */
        fun register(
            connection: HttpURLConnection,
        ): Boolean {
            if (cancelled) return false
            connections.add(connection)
            // Cancel raced the add: disconnect here
            // rather than trusting cancel's snapshot.
            if (cancelled) {
                connections.remove(connection)
                runCatching { connection.disconnect() }
                return false
            }
            return true
        }

        fun unregister(connection: HttpURLConnection) {
            connections.remove(connection)
        }

        /** Disconnect every live connection now. */
        fun cancel() {
            cancelled = true
            val live = synchronized(connections) {
                connections.toList()
            }
            live.forEach { connection ->
                runCatching { connection.disconnect() }
            }
        }
    }

    /** Checks in flight, for [cancelActiveCheck]. */
    private val activeSessions =
        java.util.Collections.synchronizedSet(
            mutableSetOf<CheckSession>(),
        )

    /**
     * Cancel every check in flight (v4.48 Core 6):
     * dismissing Checking or superseding it with a
     * newer check closes the sockets, not only the
     * right to publish. A check started after this
     * call is a new session and is unaffected.
     */
    fun cancelActiveCheck() {
        val live = synchronized(activeSessions) {
            activeSessions.toList()
        }
        live.forEach { it.cancel() }
    }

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
        // v3.29: ask for this phone's own ABI split when the
        // feed publishes one; universal stays the fallback.
        val supportedAbis =
            Build.SUPPORTED_ABIS?.toList() ?: emptyList()
        val deadlineMs = System.currentTimeMillis() +
            CHECK_DEADLINE_MS
        // v4.48 Core 6: both sources in parallel under
        // the one deadline. Sequentially, a slow-drip
        // version.json ate the whole budget and the
        // releases API started with nothing left — the
        // second source died for the first one's drip,
        // and decide() then called it unreachable.
        // Each fetch keeps its own per-hop timeouts
        // inside the shared deadline; a source still
        // running at the deadline is disconnected via
        // the session and reported offline, while the
        // other source's answer stands.
        val session = CheckSession()
        activeSessions.add(session)
        try {
            val versionJsonOutcome =
                java.util.concurrent.atomic
                    .AtomicReference<FetchOutcome>()
            val releaseApiOutcome =
                java.util.concurrent.atomic
                    .AtomicReference<FetchOutcome>()
            val versionJsonThread = Thread({
                versionJsonOutcome.set(
                    fetchFromVersionJson(
                        supportedAbis, deadlineMs, session,
                    ),
                )
            }, "update-check-version-json").apply {
                isDaemon = true
                start()
            }
            val releaseApiThread = Thread({
                releaseApiOutcome.set(
                    fetchFromReleaseApi(
                        supportedAbis, deadlineMs, session,
                    ),
                )
            }, "update-check-release-api").apply {
                isDaemon = true
                start()
            }
            joinUntil(versionJsonThread, deadlineMs)
            joinUntil(releaseApiThread, deadlineMs)
            if (versionJsonThread.isAlive ||
                releaseApiThread.isAlive
            ) {
                // Past the deadline: close the sockets
                // so the reads unblock, then give the
                // threads a short grace to land their
                // outcome before reporting offline.
                session.cancel()
                joinGrace(versionJsonThread)
                joinGrace(releaseApiThread)
            }
            val fromVersionJson = versionJsonOutcome.get()
                ?: FetchOutcome(null, offline = true)
            val fromReleaseApi = releaseApiOutcome.get()
                ?: FetchOutcome(null, offline = true)
            return decide(
                installedVersionCode = installed,
                fromVersionJson = fromVersionJson.release,
                fromReleaseApi = fromReleaseApi.release,
                versionJsonOffline = fromVersionJson.offline,
                releaseApiOffline = fromReleaseApi.offline,
            )
        } finally {
            activeSessions.remove(session)
        }
    }

    /** Grace for a disconnected fetch thread to land. */
    private const val CANCEL_GRACE_MS = 2_000L

    /** Join [thread] for the cancel grace; never throws. */
    private fun joinGrace(thread: Thread) {
        try {
            thread.join(CANCEL_GRACE_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /** Join [thread] until [deadlineMs]; never throws. */
    private fun joinUntil(thread: Thread, deadlineMs: Long) {
        val remaining = remainingMs(
            deadlineMs, System.currentTimeMillis(),
        )
        if (remaining <= 0L || !thread.isAlive) return
        try {
            thread.join(remaining)
        } catch (_: InterruptedException) {
            // The caller was interrupted (job cancel):
            // restore the flag and let the deadline /
            // session-cancel path close the sockets.
            Thread.currentThread().interrupt()
        }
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
        if (latest.versionCode > installedVersionCode) {
            return CheckResult.Newer(latest)
        }
        // v4.07: one source silent/offline + the other old
        // is NOT proof of up-to-date; the silent source may
        // be the one carrying the newer release.
        val oneSilent = (fromVersionJson == null) !=
            (fromReleaseApi == null)
        return if (oneSilent) {
            CheckResult.Unreachable(
                offline = versionJsonOffline || releaseApiOffline,
            )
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

    private fun fetchFromVersionJson(
        supportedAbis: List<String>,
        deadlineMs: Long,
        session: CheckSession,
    ): FetchOutcome {
        val body = httpGet(VERSION_JSON_URL, deadlineMs, session)
        val release = body.text?.let {
            parseVersionJson(it, supportedAbis)
        }
        return FetchOutcome(release, offline = body.offline)
    }

    private fun fetchFromReleaseApi(
        supportedAbis: List<String>,
        deadlineMs: Long,
        session: CheckSession,
    ): FetchOutcome {
        val body = httpGet(RELEASE_API_URL, deadlineMs, session)
        val release = body.text?.let {
            parseReleaseApi(it, supportedAbis)
        }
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
    fun parseVersionJson(
        json: String,
        supportedAbis: List<String> = emptyList(),
    ): LatestRelease? {
        return try {
            val obj = JSONObject(json)
            val code = obj.optLong("versionCode", -1)
            val name = obj.optString("versionName", "").trim()
            val url = obj.optString("apkUrl", "").trim()
            val sha256 = UpdateLogic.cleanSha256(
                obj.opt("apkSha256") as? String,
            )
            val size = obj.optLong("apkSize", -1L)
            if (code <= 0 || name.isEmpty() || sha256 == null ||
                size <= 0L ||
                !UpdateLogic.isTrustedRelease(url, sha256, size) ||
                UpdateLogic.abiForApkUrl(url) !=
                UpdateLogic.ABI_UNIVERSAL
            ) {
                // The top-level fields are the universal APK —
                // the anchor every installed copy trusts. If
                // they are not exactly that, the feed is
                // rejected whole, splits included.
                return null
            }
            val notes = UpdateLogic.cleanNotes(
                obj.opt("notes") as? String,
            )
            // v3.29: "apks" may carry one entry per ABI split,
            // each with its own pinned URL + size + SHA-256.
            // Pick this phone's first supported ABI whose entry
            // is fully trusted AND really points at that ABI's
            // asset; a malformed split entry never strands the
            // update — the universal APK above is offered.
            val apks = obj.optJSONObject("apks")
            if (apks != null) {
                for (rawAbi in supportedAbis) {
                    val abi = rawAbi.trim().lowercase()
                    if (abi == UpdateLogic.ABI_UNIVERSAL) continue
                    val entry = apks.optJSONObject(abi) ?: continue
                    val splitUrl = entry.optString("apkUrl", "")
                        .trim()
                    val splitSha = UpdateLogic.cleanSha256(
                        entry.opt("apkSha256") as? String,
                    )
                    val splitSize = entry.optLong("apkSize", -1L)
                    if (splitSha != null && splitSize > 0L &&
                        UpdateLogic.isTrustedRelease(
                            splitUrl, splitSha, splitSize,
                        ) &&
                        UpdateLogic.abiForApkUrl(splitUrl) == abi
                    ) {
                        return LatestRelease(
                            code,
                            name,
                            splitUrl,
                            notes = notes,
                            apkSha256 = splitSha,
                            apkSizeBytes = splitSize,
                            abi = abi,
                        )
                    }
                }
            }
            LatestRelease(
                code,
                name,
                url,
                notes = notes,
                apkSha256 = sha256,
                apkSizeBytes = size,
                abi = UpdateLogic.ABI_UNIVERSAL,
            )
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
    fun parseReleaseApi(
        json: String,
        supportedAbis: List<String> = emptyList(),
    ): LatestRelease? {
        return try {
            val obj = JSONObject(json)
            val body = obj.optString("body", "")
            val code = Regex("""versionCode:\s*(\d+)""").find(body)
                ?.groupValues?.getOrNull(1)?.toLongOrNull()
                ?: return null
            val name = Regex(
                """versionName:\s*([0-9][0-9A-Za-z.\-]*)""",
            ).find(body)?.groupValues?.getOrNull(1) ?: return null
            if (code <= 0 || name.isEmpty()) return null
            val assets = obj.optJSONArray("assets") ?: return null
            // Assets by exact name, never by position: a .sha256
            // sidecar or another ABI's APK can never be mistaken
            // for the variant this phone needs.
            val byName = HashMap<String, Triple<String, String?, Long>>()
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val assetName = asset.optString("name", "")
                if (UpdateLogic.abiForAssetName(assetName) == null) {
                    continue
                }
                byName[assetName] = Triple(
                    asset.optString("browser_download_url", "").trim(),
                    UpdateLogic.cleanSha256(
                        asset.opt("digest") as? String,
                    ),
                    asset.optLong("size", -1L),
                )
            }
            // Candidates in order: this phone's supported ABI
            // splits first (smaller download, v3.29), then the
            // universal APK that is always published. A split
            // that is missing or fails any check falls through
            // to universal — never to another ABI's file, and
            // never to an unverified link.
            val candidates = supportedAbis
                .map { it.trim().lowercase() }
                .filter { it != UpdateLogic.ABI_UNIVERSAL }
                .distinct() + UpdateLogic.ABI_UNIVERSAL
            for (abi in candidates) {
                val assetName = UpdateLogic.assetNameForAbi(abi)
                    ?: continue
                val (url, sha256, size) = byName[assetName]
                    ?: continue
                // Body lines for THIS variant, when published,
                // must agree with GitHub's own asset digest.
                val (shaKey, sizeKey) = when (abi) {
                    UpdateLogic.ABI_ARM64_V8A ->
                        "apkArm64V8aSha256" to "apkArm64V8aSize"
                    UpdateLogic.ABI_ARMEABI_V7A ->
                        "apkArmeabiV7aSha256" to "apkArmeabiV7aSize"
                    else -> "apkSha256" to "apkSize"
                }
                val bodySha = UpdateLogic.cleanSha256(
                    Regex("(?m)^$shaKey:\\s*(\\S+)\\s*$")
                        .find(body)?.groupValues?.getOrNull(1),
                )
                val bodySize = Regex("(?m)^$sizeKey:\\s*(\\d+)\\s*$")
                    .find(body)?.groupValues?.getOrNull(1)
                    ?.toLongOrNull()
                if (sha256 == null || size <= 0L ||
                    !UpdateLogic.isTrustedRelease(url, sha256, size) ||
                    UpdateLogic.abiForApkUrl(url) != abi ||
                    (bodySha != null && bodySha != sha256) ||
                    (bodySize != null && bodySize != size)
                ) {
                    continue
                }
                return LatestRelease(
                    code,
                    name,
                    url,
                    notes = UpdateLogic.whatsNewFromReleaseBody(body),
                    apkSha256 = sha256,
                    apkSizeBytes = size,
                    abi = abi,
                )
            }
            null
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
    private fun httpGet(
        url: String,
        deadlineMs: Long,
        session: CheckSession,
    ): HttpOutcome {
        var current = url
        for (attempt in 0..MAX_REDIRECTS) {
            // v4.48 Core 6: a cancelled check starts no
            // new hop and opens no new socket.
            if (session.cancelled) {
                return HttpOutcome(null, offline = true)
            }
            if (!UpdateLogic.isAllowedMetadataUrl(current)) {
                return HttpOutcome(null, offline = false)
            }
            // v4.30 overall deadline: no hop may start or
            // continue past the budget, however slowly
            // the server drips.
            val remaining = remainingMs(
                deadlineMs, System.currentTimeMillis(),
            )
            if (remaining <= 0L) {
                return HttpOutcome(null, offline = true)
            }
            val hopTimeout = minOf(
                TIMEOUT_MS.toLong(), remaining,
            ).toInt().coerceAtLeast(1)
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(current).openConnection() as HttpURLConnection)
                    .apply {
                        connectTimeout = hopTimeout
                        readTimeout = hopTimeout
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty(
                            "User-Agent", "MusicDownloader-UpdateCheck",
                        )
                    }
                // v4.48 Core 6: registered before the
                // blocking connect/read, so cancel can
                // disconnect this exact socket; refused
                // registration (cancel raced us) closes
                // it here instead of leaking it.
                if (!session.register(connection)) {
                    connection.disconnect()
                    return HttpOutcome(null, offline = true)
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
                        if (session.cancelled ||
                            deadlineExceeded(
                                deadlineMs,
                                System.currentTimeMillis(),
                            )
                        ) {
                            return HttpOutcome(
                                null, offline = true,
                            )
                        }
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
                connection?.let { session.unregister(it) }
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

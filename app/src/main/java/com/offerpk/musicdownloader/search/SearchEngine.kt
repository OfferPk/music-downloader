package com.offerpk.musicdownloader.search

import android.content.Context
import com.farimarwat.commons.VideoInfo
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.AntiBlockPolicy
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.ExtractorUsers
import com.offerpk.musicdownloader.download.NetworkTimeouts
import com.offerpk.musicdownloader.download.PodcastFetchPolicy
import com.offerpk.musicdownloader.download.PodcastTopicGuestFilter
import com.offerpk.musicdownloader.download.YoutubeClients
import com.offerpk.musicdownloader.download.withNetworkTimeouts
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.ui.ThumbnailUrlPolicy
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * YouTube search + preview streams, on the device with yt-dlp. No
 * server, no API key: the phone runs the same yt-dlp it already uses
 * for downloads.
 *
 * Search works through `yt-dlp --dump-json --flat-playlist
 * "ytsearchN:query"`. The library's getInfo() cannot do this — it
 * parses the whole output as ONE video and a search returns many JSON
 * lines — so search goes through YoutubeDL.download(), whose response
 * carries the raw stdout, and the JSON lines are parsed here.
 *
 * Preview streams come from getInfo() with `-f bestaudio`: yt-dlp puts
 * the chosen audio stream's URL in the top-level `url` field.
 * Stream URLs expire after a few hours — they are only ever used for
 * one preview session, never stored.
 */
class SearchEngine(private val context: Context) {

    /** Imported login cookies, if any (v3.31). */
    private val cookieStore = CookieStore(context)

    /**
     * Present the user's YouTube cookies on search/preview
     * requests too — a bot-check hits search first. Only
     * YouTube cookies, only when imported and live.
     */
    private val cookieLeases =
        java.util.Collections.synchronizedMap(
            java.util.WeakHashMap<YoutubeDLRequest, java.io.File>(),
        )

    private fun YoutubeDLRequest.withCookies(): YoutubeDLRequest {
        cookieStore.fileForUrl("https://www.youtube.com/")
            ?.let { file ->
                cookieLeases[this] = file
                addOption("--cookies", file.absolutePath)
            }
        return this
    }

    private fun releaseCookies(request: YoutubeDLRequest) {
        cookieStore.releaseLease(cookieLeases.remove(request))
    }

    /**
     * Start one yt-dlp call for [orphan]/[request]. A
     * synchronous throw means no callback will ever
     * arrive, so finish the orphan and release the lease
     * here, then rethrow: the caller's existing exception
     * contract is unchanged. A started call keeps its
     * callback finish/release and its cancellation
     * abandon (the lease then lives until the actual
     * callback, v4.24). Both cleanup steps are idempotent
     * (finish is a CAS; lease release removes the request
     * from the lease map exactly once).
     */
    private inline fun <T> startProcess(
        orphan: ExtractorUsers.ProcessHandle,
        request: YoutubeDLRequest,
        start: () -> T,
    ): T = try {
        start()
    } catch (error: Throwable) {
        orphan.finish()
        releaseCookies(request)
        throw error
    }

    /**
     * Searches YouTube for [query] and returns up to [maxResults]
     * results. Each call owns its own yt-dlp process, so several
     * searches can run at once (Discover fills its sections in
     * parallel); cancelling the awaiting coroutine kills its process.
     */
    suspend fun search(query: String, maxResults: Int = 20): Result<List<SearchResult>> {
        // One normalization (v4.41): the engine runs
        // exactly the capped, collapsed query the
        // label/error/recents carry.
        val trimmed = SearchQuery.normalize(query)
        if (trimmed.isEmpty()) return Result.success(emptyList())
        var lastError: Throwable? = null
        for (client in YoutubeClients.ORDERED) {
            val result = withTimeoutOrNull(
                NetworkTimeouts.SEARCH_ATTEMPT_CAP_MS,
            ) { searchWithClient(trimmed, maxResults, client) }
                ?: timeoutFailure()
            if (result.isSuccess) return result
            val error = result.exceptionOrNull() ?: return result
            lastError = error
            if (!AntiBlockPolicy.shouldTryNextClient(error.message ?: "")) return result
            // Else: a player-client / format failure — try the next client.
        }
        return Result.failure(lastError ?: IllegalStateException(SEARCH_FAILED))
    }

    /**
     * Newest entries of a channel/playlist for a podcast
     * subscription check (v2.84): the same flat-playlist dump as
     * search, pointed at the subscription URL and capped with
     * --playlist-end so a huge channel costs one small listing.
     * Metadata only — nothing is downloaded here.
     */
    suspend fun listSubscriptionEntries(
        url: String,
        maxResults: Int = 20,
    ): Result<List<SearchResult>> {
        var lastError: Throwable? = null
        for (client in YoutubeClients.ORDERED) {
            val result = withTimeoutOrNull(
                NetworkTimeouts.SEARCH_ATTEMPT_CAP_MS,
            ) { listWithClient(url, maxResults, client) }
                ?: timeoutFailure()
            if (result.isSuccess) return result
            val error = result.exceptionOrNull() ?: return result
            lastError = error
            if (!AntiBlockPolicy.shouldTryNextClient(error.message ?: "")) return result
        }
        return Result.failure(lastError ?: IllegalStateException(SEARCH_FAILED))
    }

    private suspend fun listWithClient(
        url: String,
        maxResults: Int,
        client: String?,
    ): Result<List<SearchResult>> {
        return suspendCancellableCoroutine { cont ->
            val request = YoutubeDLRequest(url)
                .addOption("--dump-json")
                .addOption("--flat-playlist")
                .addOption("--ignore-errors")
                .apply {
                    // Curated playlists grow at the end (v3.81):
                    // last-N, reversed below. Channels are
                    // newest-first, so first-N is newest there.
                    if (PodcastFetchPolicy.isPlaylistUrl(url)) {
                        addOption(
                            "--playlist-items",
                            "-$maxResults:",
                        )
                    } else {
                        addOption(
                            "--playlist-end",
                            maxResults.toString(),
                        )
                    }
                }
                .apply {
                    withNetworkTimeouts(
                        NetworkTimeouts.Kind.METADATA,
                    )
                    YoutubeClients.extractorArgs(client)?.let { args ->
                        addOption("--extractor-args", args)
                    }
                    withCookies()
                }
            val orphan = ExtractorUsers.beginProcess()
            val job = startProcess(orphan, request) { YoutubeDL.download(
                request = request,
                onEndProcess = { response ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) {
                        val parsed = parseResults(response.out)
                            .map { results ->
                                PodcastFetchPolicy.capAndOrder(
                                    url, results, maxResults,
                                )
                            }
                        val results = parsed.getOrNull() ?: emptyList()
                        if (results.isEmpty() && response.exitCode != 0) {
                            cont.resume(
                                Result.failure(
                                    IllegalStateException(
                                        response.err.ifBlank { SEARCH_FAILED },
                                    ),
                                ),
                            )
                        } else {
                            cont.resume(parsed)
                        }
                    }
                },
                onError = { error ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) cont.resume(Result.failure(error))
                },
            ) }
            cont.invokeOnCancellation {
                job.cancel()
                orphan.abandon()
            }
        }
    }

    private suspend fun searchWithClient(
        query: String,
        maxResults: Int,
        client: String?,
    ): Result<List<SearchResult>> {
        return suspendCancellableCoroutine { cont ->
            val request = YoutubeDLRequest("ytsearch$maxResults:$query")
                .addOption("--dump-json")
                .addOption("--flat-playlist")
                .addOption("--ignore-errors")
                .apply {
                    withNetworkTimeouts(
                        NetworkTimeouts.Kind.METADATA,
                    )
                    YoutubeClients.extractorArgs(client)?.let { args ->
                        addOption("--extractor-args", args)
                    }
                    withCookies()
                }
            val orphan = ExtractorUsers.beginProcess()
            val job = startProcess(orphan, request) { YoutubeDL.download(
                request = request,
                onEndProcess = { response ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) {
                        val parsed = parseResults(response.out)
                        val results = parsed.getOrNull() ?: emptyList()
                        if (results.isEmpty() && response.exitCode != 0) {
                            // The process itself failed (e.g. a client
                            // answered with no formats) — a failure, not
                            // an empty result, so the caller can retry
                            // with the next client.
                            cont.resume(
                                Result.failure(
                                    IllegalStateException(
                                        response.err.ifBlank { SEARCH_FAILED },
                                    ),
                                ),
                            )
                        } else {
                            cont.resume(parsed)
                        }
                    }
                },
                onError = { error ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) cont.resume(Result.failure(error))
                },
            ) }
            cont.invokeOnCancellation {
                job.cancel()
                orphan.abandon()
            }
        }
    }

    /**
     * Real views / likes / upload date for [videoIds] (v2.90),
     * fetched AFTER the search list is already on screen, in
     * small batches, so searching itself never waits for this.
     * One yt-dlp process per batch prints only the five needed
     * fields per video (--print implies no download); a video
     * that fails or reports nothing is simply absent from the
     * map and its row keeps whatever it already had.
     */
    suspend fun fetchStats(
        videoIds: List<String>,
        onBatch: (Map<String, SearchResultStats.VideoStats>) -> Unit,
    ) {
        val ids = videoIds.filter { it.isNotBlank() }.distinct()
        for (batch in ids.chunked(STATS_BATCH_SIZE)) {
            var stats: Map<String, SearchResultStats.VideoStats> =
                emptyMap()
            for (client in YoutubeClients.ORDERED) {
                val result = withTimeoutOrNull(
                    NetworkTimeouts.STATS_BATCH_CAP_MS,
                ) { fetchStatsBatch(batch, client) }
                    ?: timeoutFailure()
                stats = result.getOrDefault(emptyMap())
                if (stats.isNotEmpty()) break
                val error = result.exceptionOrNull() ?: break
                if (!AntiBlockPolicy.shouldTryNextClient(
                        error.message ?: "",
                    )
                ) {
                    break
                }
                // Else: a player-client failure — next client.
            }
            if (stats.isNotEmpty()) onBatch(stats)
        }
    }

    private suspend fun fetchStatsBatch(
        videoIds: List<String>,
        client: String?,
    ): Result<Map<String, SearchResultStats.VideoStats>> {
        return suspendCancellableCoroutine { cont ->
            val request = YoutubeDLRequest(
                videoIds.map {
                    "https://www.youtube.com/watch?v=$it"
                },
            )
                .addOption("--ignore-errors")
                .addOption("--no-playlist")
                .addOption("--no-warnings")
                .addOption(
                    "--print",
                    "%(id)s\t%(view_count)s\t%(like_count)s" +
                        "\t%(upload_date)s\t%(timestamp)s",
                )
                .apply {
                    withNetworkTimeouts(
                        NetworkTimeouts.Kind.METADATA,
                    )
                    YoutubeClients.extractorArgs(client)?.let { args ->
                        addOption("--extractor-args", args)
                    }
                    withCookies()
                }
            val orphan = ExtractorUsers.beginProcess()
            val job = startProcess(orphan, request) { YoutubeDL.download(
                request = request,
                onEndProcess = { response ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) {
                        val stats = response.out.lineSequence()
                            .mapNotNull {
                                SearchResultStats.parseStatsLine(it)
                            }
                            .toMap()
                        if (stats.isEmpty() &&
                            response.exitCode != 0
                        ) {
                            cont.resume(
                                Result.failure(
                                    IllegalStateException(
                                        response.err.ifBlank {
                                            SEARCH_FAILED
                                        },
                                    ),
                                ),
                            )
                        } else {
                            cont.resume(Result.success(stats))
                        }
                    }
                },
                onError = { error ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) {
                        cont.resume(Result.failure(error))
                    }
                },
            ) }
            cont.invokeOnCancellation {
                job.cancel()
                orphan.abandon()
            }
        }
    }

    /** The direct audio stream URL for one video, for preview playback. */
    suspend fun resolveStreamUrl(videoId: String): Result<String> {
        var lastError: Throwable? = null
        for (client in YoutubeClients.ORDERED) {
            val result = withTimeoutOrNull(
                NetworkTimeouts.RESOLVE_CAP_MS,
            ) { resolveWithClient(videoId, client) }
                ?: timeoutFailure()
            if (result.isSuccess) return result
            val error = result.exceptionOrNull() ?: return result
            lastError = error
            if (!AntiBlockPolicy.shouldTryNextClient(error.message ?: "")) return result
            // Else: no usable stream from this client — try the next.
        }
        return Result.failure(
            lastError ?: IllegalStateException(NO_AUDIO_STREAM),
        )
    }

    /**
     * The full track for one video — title, uploader, duration,
     * thumbnail and the direct audio stream URL — for podcast playback.
     * Same getInfo call and client loop as [resolveStreamUrl]; the
     * thumbnail is YouTube's own deterministic URL for the video id
     * (hqdefault always exists), so no extra fetch is needed.
     * Stream URLs expire after a few hours — the result is only ever
     * used for one playback session, never stored.
     */
    suspend fun resolveTrack(videoId: String): Result<PreviewTrack> {
        var lastError: Throwable? = null
        for (client in YoutubeClients.ORDERED) {
            val result = withTimeoutOrNull(
                NetworkTimeouts.RESOLVE_CAP_MS,
            ) { trackWithClient(videoId, client) }
                ?: timeoutFailure()
            if (result.isSuccess) return result
            val error = result.exceptionOrNull() ?: return result
            lastError = error
            if (!AntiBlockPolicy.shouldTryNextClient(error.message ?: "")) return result
            // Else: no usable stream from this client — try the next.
        }
        return Result.failure(
            lastError ?: IllegalStateException(NO_AUDIO_STREAM),
        )
    }

    private suspend fun trackWithClient(
        videoId: String,
        client: String?,
    ): Result<PreviewTrack> {
        return suspendCancellableCoroutine { cont ->
            val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                .addOption("-f", "bestaudio[ext=m4a]/bestaudio")
                .apply {
                    withNetworkTimeouts(
                        NetworkTimeouts.Kind.METADATA,
                    )
                    YoutubeClients.extractorArgs(client)?.let { args ->
                        addOption("--extractor-args", args)
                    }
                    withCookies()
                }
            val orphan = ExtractorUsers.beginInfo()
            startProcess(orphan, request) { YoutubeDL.getInfo(
                request = request,
                onSuccess = { info: VideoInfo ->
                    orphan.finish()
                    releaseCookies(request)
                    val url = info.url?.takeIf { it.isNotBlank() }
                        ?: info.formats?.firstOrNull { format ->
                            format.acodec != "none" && !format.url.isNullOrBlank()
                        }?.url
                    if (cont.isActive) {
                        if (url != null) {
                            cont.resume(
                                Result.success(
                                    PreviewTrack(
                                        videoId = videoId,
                                        title = info.fulltitle ?: info.title ?: "Unknown video",
                                        artist = info.uploader?.takeIf { it.isNotBlank() }
                                            ?: "Unknown channel",
                                        thumbnailUrl =
                                            "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                                        durationSec = info.duration.toLong().coerceAtLeast(0L),
                                        streamUrl = url,
                                    ),
                                ),
                            )
                        } else {
                            cont.resume(
                                Result.failure(
IllegalStateException(NO_AUDIO_STREAM),
                                ),
                            )
                        }
                    }
                },
                onError = { error ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) cont.resume(Result.failure(error))
                },
            ) }
            cont.invokeOnCancellation {
                orphan.abandon()
            }
        }
    }

    private suspend fun resolveWithClient(
        videoId: String,
        client: String?,
    ): Result<String> {
        return suspendCancellableCoroutine { cont ->
            val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                .addOption("-f", "bestaudio[ext=m4a]/bestaudio")
                .apply {
                    withNetworkTimeouts(
                        NetworkTimeouts.Kind.METADATA,
                    )
                    YoutubeClients.extractorArgs(client)?.let { args ->
                        addOption("--extractor-args", args)
                    }
                    withCookies()
                }
            val orphan = ExtractorUsers.beginInfo()
            startProcess(orphan, request) { YoutubeDL.getInfo(
                request = request,
                onSuccess = { info: VideoInfo ->
                    orphan.finish()
                    releaseCookies(request)
                    val url = info.url?.takeIf { it.isNotBlank() }
                        ?: info.formats?.firstOrNull { format ->
                            format.acodec != "none" && !format.url.isNullOrBlank()
                        }?.url
                    if (cont.isActive) {
                        if (url != null) cont.resume(Result.success(url))
                        else cont.resume(
                            Result.failure(
IllegalStateException(NO_AUDIO_STREAM),
                            ),
                        )
                    }
                },
                onError = { error ->
                    orphan.finish()
                    releaseCookies(request)
                    if (cont.isActive) cont.resume(Result.failure(error))
                },
            ) }
            cont.invokeOnCancellation {
                orphan.abandon()
            }
        }
    }

    private fun parseResults(out: String): Result<List<SearchResult>> {
        val results = mutableListOf<SearchResult>()
        for (line in out.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
            try {
                val json = JSONObject(trimmed)
                // The playlist container object itself, if present.
                if (json.optString("_type") == "playlist") continue
                val id = json.optString("id").takeIf { it.isNotBlank() } ?: continue
                val title = json.optString("title").takeIf { it.isNotBlank() } ?: continue
                val artist = json.optString("uploader").takeIf { it.isNotBlank() }
                    ?: json.optString("channel").takeIf { it.isNotBlank() }
                    ?: "Unknown artist"
                val duration = json.optLong("duration", 0L)
                // view_count is present in flat-search output; -1
                // (absent) means unknown, never 0.
                val viewCount = json.optLong("view_count", -1L)
                    .let { if (it < 0) null else it }
                // Flat listings do not normally carry these; if
                // one ever does, keep the real values. The usual
                // path is fetchStats() after the search.
                val likeCount = json.optLong("like_count", -1L)
                    .let { if (it < 0) null else it }
                val uploadDateMs = SearchResultStats.uploadDateMs(
                    json.optString("upload_date"),
                    if (json.has("timestamp")) {
                        json.optLong("timestamp", 0L).toString()
                    } else {
                        ""
                    },
                )
                results.add(
                    SearchResult(
                        videoId = id,
                        title = title,
                        artist = artist,
                        durationSec = duration,
                        thumbnailUrl = pickThumbnail(json.optJSONArray("thumbnails")),
                        viewCount = viewCount,
                        likeCount = likeCount,
                        uploadDateMs = uploadDateMs,
                        // v4.61 C: keep the description
                        // the listing already carries
                        // (flat listings often report
                        // none — blank then, never
                        // guessed), cleaned/capped on
                        // the phone for local podcast
                        // topic/guest search only.
                        description = PodcastTopicGuestFilter
                            .cleanDescription(
                                json.optString("description"),
                            ),
                    ),
                )
            } catch (_: JSONException) {
                // One bad line must not kill the whole search.
                continue
            }
        }
        return Result.success(results)
    }

    /** A mid-size thumbnail when there is one, else the largest, else none. */
    private fun pickThumbnail(thumbnails: JSONArray?): String? {
        if (thumbnails == null) return null
        var fallback: String? = null
        var i = 0
        while (i < thumbnails.length()) {
            val thumb = thumbnails.optJSONObject(i)
            i++
            if (thumb == null) continue
            val url = ThumbnailUrlPolicy.safe(
                thumb.optString("url"),
            ) ?: continue
            val width = thumb.optInt("width", 0)
            fallback = url
            if (width in 160..420) return url
        }
        return fallback
    }

    /**
     * A metadata attempt that hit its hard cap (v3.07). The
     * marker carries "timeout" so every friendly-error mapper
     * (search, preview, podcast) shows its timed-out wording,
     * and it is not a client-related error, so the client
     * loop stops instead of multiplying the wait by three.
     */
    private fun <T> timeoutFailure(): Result<T> = Result.failure(
        IllegalStateException(NetworkTimeouts.TIMEOUT_MARKER),
    )

    /** Plain words for the errors a search can hit, in the phone language. */
    fun friendlyError(error: Throwable): String {
        val raw = (error.message ?: "").lowercase()
        return context.getString(
            when {
                "timeout" in raw || "timed out" in raw ->
                    R.string.err_timed_out_try_again
                "429" in raw -> R.string.err_yt_rate_limit_search
                "sign in" in raw && "bot" in raw -> R.string.err_yt_bot_search
                else -> R.string.err_search_failed
            },
        )
    }

    companion object {
        /**
         * Stable internal markers for failures this engine invents
         * itself. They are never shown: ViewModels match on them and
         * show the localized string instead, so matching keeps
         * working in Urdu (matching English wording would not).
         */
        const val NO_AUDIO_STREAM = "no-audio-stream"
        const val SEARCH_FAILED = "search-failed"

        /** Videos per stats batch: top rows fill in first. */
        private const val STATS_BATCH_SIZE = 5
    }
}

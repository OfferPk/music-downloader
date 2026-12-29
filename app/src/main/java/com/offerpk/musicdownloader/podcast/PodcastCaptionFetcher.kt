package com.offerpk.musicdownloader.podcast

import android.content.Context
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.ExtractorUsers
import com.offerpk.musicdownloader.download.NetworkTimeouts
import com.offerpk.musicdownloader.download.YoutubeClients
import com.offerpk.musicdownloader.download.withNetworkTimeouts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/** Result of looking for one caption track for one video. */
sealed interface CaptionFetchResult {
    data class Found(
        val sentences: List<CaptionSentence>,
        /** true when the track was already Urdu (no translation). */
        val alreadyUrdu: Boolean,
        /** true when the creator's manual captions were used. */
        val manual: Boolean,
    ) : CaptionFetchResult

    /** The video simply has no usable captions. */
    data object NoCaptions : CaptionFetchResult

    data class Failed(val message: String) : CaptionFetchResult
}

/**
 * Podcast Urdu (v3.67 Hissa 5): fetch ONE caption track with the
 * yt-dlp already on the phone — `--skip-download --write-subs`
 * for the creator's manual captions first, `--write-auto-subs`
 * in the original language only as the fallback (see
 * [PodcastUrduPolicy.CAPTION_ATTEMPTS]). No audio is downloaded,
 * nothing enters the Library, and the caption file lives in the
 * app cache (the system may clear it; it is re-fetched then).
 */
class PodcastCaptionFetcher(context: Context) {

    private val appContext = context.applicationContext
    private val cookieStore = CookieStore(appContext)

    private fun cacheDir(videoId: String): File =
        File(appContext.cacheDir, "podcast-urdu/$videoId")
            .apply { mkdirs() }

    /**
     * Bounded LRU prune (v4.37): keep at most
     * [PodcastUrduPolicy.CAPTION_CACHE_MAX_EPISODES]
     * episode folders in cacheDir/podcast-urdu, oldest
     * evicted, current episode always kept. Only
     * folders carrying our own marker / no-captions /
     * .vtt file can be evicted; foreign files and
     * folders are never touched, and nothing outside
     * this cache folder is reachable. The current
     * folder's mtime is touched so LRU means last
     * listened, not last downloaded.
     */
    private suspend fun pruneCaptionCache(videoId: String) {
        withContext(Dispatchers.IO) {
            runCatching {
                val parent = File(
                    appContext.cacheDir, "podcast-urdu",
                )
                val current = File(parent, videoId)
                if (current.isDirectory) {
                    current.setLastModified(
                        System.currentTimeMillis(),
                    )
                }
                val children = parent.listFiles()
                    ?.filter { it.isDirectory }
                    ?: return@runCatching
                val folders = children.map { dir ->
                    val names = dir.list()?.toList()
                        .orEmpty()
                    PodcastUrduPolicy.CaptionCacheFolder(
                        name = dir.name,
                        lastUsedMs = dir.lastModified(),
                        ownCache = MARKER in names ||
                            NO_CAPTIONS in names ||
                            names.any { it.endsWith(".vtt") },
                    )
                }
                val evict = PodcastUrduPolicy
                    .captionCacheEvictions(folders, videoId)
                for (name in evict) {
                    val target = File(parent, name)
                    // Belt and braces: direct child only.
                    if (target.parentFile?.canonicalPath ==
                        parent.canonicalPath &&
                        name != videoId
                    ) {
                        target.deleteRecursively()
                    }
                }
            }
        }
    }

    suspend fun fetch(videoId: String): CaptionFetchResult {
        if (!videoId.matches(VIDEO_ID)) {
            return CaptionFetchResult.Failed("bad video id")
        }
        pruneCaptionCache(videoId)
        // Cached track from an earlier listen of the same video.
        readCached(videoId)?.let { return it }
        val staleCache = readCached(videoId, allowStale = true)
        // v4.21 negative cache: a clean no-captions verdict
        // from the last week answers at once. A usable stale
        // track always wins over the negative marker.
        if (staleCache == null && withContext(Dispatchers.IO) {
                val marker = File(cacheDir(videoId), NO_CAPTIONS)
                val savedAt = runCatching {
                    marker.readText().trim().toLongOrNull()
                }.getOrNull() ?: 0L
                PodcastUrduPolicy.noCaptionsFresh(
                    savedAt, System.currentTimeMillis(),
                )
            }
        ) {
            return CaptionFetchResult.NoCaptions
        }
        // v4.15: sweep attempt folders orphaned by older
        // versions/process death (only this video's, only
        // old ones — a live concurrent attempt is young).
        withContext(Dispatchers.IO) {
            val parent = cacheDir(videoId).parentFile
            val cutoff = System.currentTimeMillis() - 3_600_000L
            parent?.listFiles()?.forEach { old ->
                if (old.isDirectory &&
                    old.name.startsWith("$videoId-attempt-") &&
                    old.lastModified() in 1 until cutoff
                ) {
                    old.deleteRecursively()
                }
            }
        }
        var lastError: String? = null
        // v4.32 overall deadline across every attempt
        // and client; timeout stops the whole chain
        // and the stale cache below is served instead.
        val deadlineMs = System.currentTimeMillis() +
            PodcastUrduPolicy.CAPTION_DEADLINE_MS
        for (attempt in PodcastUrduPolicy.CAPTION_ATTEMPTS) {
            if (PodcastUrduPolicy.captionRemainingMs(
                    deadlineMs, System.currentTimeMillis(),
                ) <= 0L
            ) {
                lastError = "timeout"
                break
            }
            val result = runAttempt(videoId, attempt, deadlineMs)
            when (result) {
                is CaptionFetchResult.Found -> return result
                is CaptionFetchResult.Failed -> {
                    lastError = result.message
                    if (result.message == "timeout") break
                }
                CaptionFetchResult.NoCaptions -> Unit
            }
        }
        // A hard failure on every attempt (offline, bot-check) is
        // reported as failed; a clean run with no file is the
        // honest "this video has no captions".
        // Failed refresh keeps the previous usable cache.
        if (staleCache != null) return staleCache
        if (lastError == null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    File(cacheDir(videoId), NO_CAPTIONS)
                        .writeText(
                            System.currentTimeMillis().toString(),
                        )
                }
            }
            return CaptionFetchResult.NoCaptions
        }
        return CaptionFetchResult.Failed(lastError)
    }

    private suspend fun readCached(
        videoId: String,
        allowStale: Boolean = false,
    ): CaptionFetchResult.Found? = withContext(Dispatchers.IO) {
        val dir = cacheDir(videoId)
        val marker = File(dir, MARKER)
        if (!marker.isFile) return@withContext null
        val markerText = runCatching { marker.readText().trim() }
            .getOrDefault("")
        // v4.05: marker carries the exact caption filename;
        // legacy markers choose by language, never by
        // filesystem order.
        val flags = markerText.substringBefore("|").trim()
        val markerParts = markerText.split("|")
        val markedName = markerParts.getOrNull(1)
            ?.trim()?.takeIf {
                it.endsWith(".vtt") && "/" !in it &&
                    "\\" !in it
            }
        val savedAtMs = markerParts.getOrNull(2)
            ?.trim()?.toLongOrNull() ?: 0L
        // v4.16: pre-v416 manual-English cache is stale
        // for freshness (ur-orig now ranks first); it
        // still serves as the offline stale fallback.
        val markerVersion = markerParts.getOrNull(3)?.trim()
        // v4.20: pre-v416 AUTO-English cache also stale
        // for freshness, or ur-orig Urdu captions stay
        // blocked for the whole cache life. Offline stale
        // fallback (allowStale) still serves it.
        if (!allowStale && markerVersion != "v416" &&
            !flags.contains("urdu")
        ) {
            return@withContext null
        }
        if (!allowStale &&
            !PodcastUrduPolicy.captionCacheFresh(
                savedAtMs, System.currentTimeMillis(),
            )
        ) {
            return@withContext null
        }
        val files = dir.listFiles()?.filter {
            it.name.endsWith(".vtt")
        } ?: emptyList()
        val attempt = PodcastUrduPolicy.CAPTION_ATTEMPTS
            .firstOrNull {
                it.alreadyUrdu == flags.contains("urdu") &&
                    it.manual == flags.contains("manual")
            }
        val caption = markedName?.let { name ->
            files.firstOrNull { it.name == name }
        } ?: attempt?.let {
            PodcastUrduPolicy.chooseCaptionFileName(
                files.map { f -> f.name }, it,
            )?.let { chosen ->
                files.firstOrNull { f -> f.name == chosen }
            }
        } ?: return@withContext null
        val sentences = runCatching {
            if (caption.length() > PodcastCaptions.MAX_CAPTION_BYTES) {
                emptyList()
            } else {
                PodcastCaptions.sentencesFrom(caption.readText())
            }
        }.getOrDefault(emptyList())
        if (sentences.isEmpty() ||
            !PodcastUrduPolicy.captionUsableForAttempt(
                flags.contains("urdu"),
                sentences.map { it.text },
                manual = flags.contains("manual"),
            )
        ) {
            // Mislabelled cached track: ignore it and let the
            // attempt chain fetch manual/auto English instead.
            null
        } else {
            CaptionFetchResult.Found(
                sentences = sentences,
                alreadyUrdu = flags.contains("urdu"),
                manual = flags.contains("manual"),
            )
        }
    }

    private suspend fun runAttempt(
        videoId: String,
        attempt: CaptionAttempt,
        deadlineMs: Long,
    ): CaptionFetchResult {
        val dir = cacheDir(videoId)
        // Attempt in a temp sibling: a failed refetch must
        // never destroy the previous usable cache (v4.09).
        // v4.14: unique per run, so two concurrent fetches
        // of the same video cannot delete each other's work.
        // v4.15: the attempt folder is always removed at
        // the end — success, failure or timeout alike.
        val attemptDir = File(
            dir.parentFile,
            videoId + "-attempt-" +
                (if (attempt.manual) "manual" else "auto") +
                "-" + System.nanoTime(),
        ).apply { mkdirs() }
        return try {
            runAttemptInner(
                videoId, attempt, dir, attemptDir, deadlineMs,
            )
        } finally {
            withContext(Dispatchers.IO) {
                attemptDir.deleteRecursively()
            }
        }
    }

    private suspend fun runAttemptInner(
        videoId: String,
        attempt: CaptionAttempt,
        dir: File,
        attemptDir: File,
        deadlineMs: Long,
    ): CaptionFetchResult {
        var lastError: Throwable? = null
        for ((clientIndex, client) in
            YoutubeClients.ORDERED.withIndex()
        ) {
            // v4.15: each client gets its OWN sub-folder —
            // a timed-out client's late file can never be
            // read as the next client's success.
            val clientDir = File(
                attemptDir, "client-$clientIndex",
            ).apply { mkdirs() }
            val template = File(
                clientDir, "captions.%(ext)s",
            ).absolutePath
            val clientTimeout = PodcastUrduPolicy
                .captionClientTimeoutMs(
                    ATTEMPT_CAP_MS, deadlineMs,
                    System.currentTimeMillis(),
                )
            if (clientTimeout <= 0L) {
                return CaptionFetchResult.Failed("timeout")
            }
            val outcome = withTimeoutOrNull(clientTimeout) {
                runYtDlp(videoId, attempt, template, client)
            }
            if (outcome == null) {
                // v4.32: timeout stops the client loop
                // at once instead of multiplying the
                // wait across every remaining client.
                return CaptionFetchResult.Failed("timeout")
            }
            val file = withContext(Dispatchers.IO) {
                val files = clientDir.listFiles()
                    ?.filter { it.length() > 0 } ?: emptyList()
                PodcastUrduPolicy.chooseCaptionFileName(
                    files.map { it.name }, attempt,
                )?.let { chosen ->
                    files.firstOrNull { it.name == chosen }
                }
            }
            if (file != null) {
                val sentences = withContext(Dispatchers.IO) {
                    runCatching {
                        if (file.length() >
                            PodcastCaptions.MAX_CAPTION_BYTES
                        ) {
                            emptyList()
                        } else {
                            PodcastCaptions.sentencesFrom(
                                file.readText(),
                            )
                        }
                    }.getOrDefault(emptyList())
                }
                if (sentences.isNotEmpty() &&
                    PodcastUrduPolicy.captionUsableForAttempt(
                        attempt.alreadyUrdu,
                        sentences.map { it.text },
                        manual = attempt.manual,
                    )
                ) {
                    withContext(Dispatchers.IO) {
                      // v4.21: per-video commit lock — two
                      // concurrent fetches cannot delete each
                      // other's committed file under the marker.
                      synchronized(commitLock(videoId)) {
                        runCatching {
                            val target = File(dir, file.name)
                            val tmp = File(
                                dir,
                                file.name + "." +
                                    System.nanoTime() + ".tmp",
                            )
                            file.copyTo(tmp, overwrite = true)
                            if (!tmp.renameTo(target)) {
                                tmp.copyTo(
                                    target, overwrite = true,
                                )
                                tmp.delete()
                            }
                            dir.listFiles()?.forEach { old ->
                                if (old.name.endsWith(".vtt") &&
                                    old.name != target.name
                                ) {
                                    old.delete()
                                }
                            }
                            writeMarkerAtomic(
                                dir,
                                buildString {
                                    if (attempt.alreadyUrdu) {
                                        append("urdu ")
                                    }
                                    if (attempt.manual) {
                                        append("manual")
                                    }
                                }.trim() + "|" + target.name +
                                    "|" +
                                    System.currentTimeMillis() +
                                    "|v416",
                            )
                            File(dir, NO_CAPTIONS).delete()
                        }
                      }
                    }
                    return CaptionFetchResult.Found(
                        sentences = sentences,
                        alreadyUrdu = attempt.alreadyUrdu,
                        manual = attempt.manual,
                    )
                }
                // Empty or mislabelled track (v4.14): try the
                // next client first — another client may serve
                // the right track — never cache it as Urdu.
                // Only when every client agrees does the chain
                // move to the next attempt as NoCaptions.
                lastError = IllegalStateException(
                    "mislabelled caption track",
                )
                continue
            }
            // No file: either this track does not exist (clean
            // exit) or yt-dlp failed. Only a failure is retried
            // with the next client; "no such track" moves on to
            // the next attempt at once.
            if (outcome.isSuccess) return CaptionFetchResult.NoCaptions
            lastError = outcome.exceptionOrNull()
            val message = lastError?.message ?: ""
            if (!com.offerpk.musicdownloader.download.AntiBlockPolicy
                    .shouldTryNextClient(message)
            ) {
                break
            }
        }
        val message = lastError?.message ?: ""
        // yt-dlp says so plainly when a video has no subtitles at
        // all; that is NoCaptions, not a failure to frighten with.
        // v4.22: a mislabelled track is NOT clean
        // no-captions — it must not write the 7-day
        // negative marker and hide real captions.
        return if ("no subtitles" in message.lowercase() ||
            "no automatic captions" in message.lowercase()
        ) {
            CaptionFetchResult.NoCaptions
        } else {
            CaptionFetchResult.Failed(message.ifBlank { "captions failed" })
        }
    }

    /**
     * Marker write via unique tmp + rename (v4.15): a
     * concurrent fetch or process kill can never leave a
     * half-written marker labelling the wrong track.
     */
    private fun writeMarkerAtomic(dir: File, text: String) {
        val tmp = File(
            dir, MARKER + "." + System.nanoTime() + ".tmp",
        )
        tmp.writeText(text)
        val target = File(dir, MARKER)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private suspend fun runYtDlp(
        videoId: String,
        attempt: CaptionAttempt,
        template: String,
        client: String?,
    ): Result<Unit> = suspendCancellableCoroutine { cont ->
        var cookieLease: File? = null
        val request = YoutubeDLRequest(
            "https://www.youtube.com/watch?v=$videoId",
        ).apply {
            PodcastUrduPolicy.captionArgs(attempt, template)
                .forEach { (name, value) ->
                    if (value == null) {
                        addOption(name)
                    } else {
                        addOption(name, value)
                    }
                }
            withNetworkTimeouts(NetworkTimeouts.Kind.METADATA)
            YoutubeClients.extractorArgs(client)?.let { args ->
                addOption("--extractor-args", args)
            }
            cookieStore.fileForUrl("https://www.youtube.com/")
                ?.let { file ->
                    cookieLease = file
                    addOption("--cookies", file.absolutePath)
                }
        }
        val orphan = ExtractorUsers.beginProcess()
        val job = try {
            YoutubeDL.download(
                request = request,
                onEndProcess = { response ->
                    orphan.finish()
                    cookieStore.releaseLease(cookieLease)
                    if (cont.isActive) {
                        cont.resume(
                            if (response.exitCode == 0) {
                                Result.success(Unit)
                            } else {
                                Result.failure(
                                    IllegalStateException(
                                        response.err?.ifBlank {
                                            "yt-dlp ${response.exitCode}"
                                        } ?: "yt-dlp ${response.exitCode}",
                                    ),
                                )
                            },
                        )
                    }
                },
                onError = { error ->
                    orphan.finish()
                    cookieStore.releaseLease(cookieLease)
                    if (cont.isActive) {
                        cont.resume(Result.failure(error))
                    }
                },
            )
        } catch (error: Throwable) {
            // Synchronous throw: no callback will arrive,
            // so finish + release here; the rethrow keeps
            // the caller's existing exception contract.
            orphan.finish()
            cookieStore.releaseLease(cookieLease)
            throw error
        }
        cont.invokeOnCancellation {
            job.cancel()
            // The process may still be running: abandon
            // the orphan and keep its lease until the
            // actual callback finishes + releases (v4.24).
            orphan.abandon()
        }
    }

    companion object {
        private val VIDEO_ID = Regex("""[A-Za-z0-9_-]{6,20}""")
        private const val MARKER = "track.txt"
        private const val NO_CAPTIONS = "no-captions.txt"
        private val commitLocks =
            java.util.concurrent.ConcurrentHashMap<String, Any>()

        private fun commitLock(videoId: String): Any =
            commitLocks.computeIfAbsent(videoId) { Any() }
        private const val ATTEMPT_CAP_MS = 90_000L
    }
}

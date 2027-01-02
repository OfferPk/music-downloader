package com.offerpk.musicdownloader.podcast

import android.content.Context
import android.content.SharedPreferences
import com.farimarwat.commons.YoutubeDLRequest
import com.farimarwat.library.YoutubeDL
import com.offerpk.musicdownloader.download.AntiBlockPolicy
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.ExtractorUsers
import com.offerpk.musicdownloader.download.NetworkTimeouts
import com.offerpk.musicdownloader.download.YoutubeClients
import com.offerpk.musicdownloader.download.withNetworkTimeouts
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.math.roundToLong

/**
 * Podcast chapters + resume recap (v4.60 slice A).
 *
 * Duplicate audit first (main v4.59): library tracks have
 * user-made bookmarks/chapters (TrackBookmarks, Room) and
 * podcast episodes have user notes (PodcastNotes, v4.58 —
 * its header says "notes only, no chapters"). Neither is
 * the episode's own chapter list. No code read the feed's
 * chapters, and the resume card named only title +
 * position. That is the asal gap this file closes:
 *
 *  - Chapters come from the episode itself: yt-dlp's
 *    `chapters` field for the video (the creator's own
 *    chapter markers), printed with `--print` so no audio
 *    is downloaded and the download/updater paths are
 *    untouched. When the creator gave no chapters the
 *    answer is an honest empty list — chapters are never
 *    invented, split evenly, or guessed by AI.
 *  - Resume recap: at a saved position, the chapter the
 *    user left in (last chapter started at or before the
 *    position), how much of the episode is left, and how
 *    much of that chapter is left. No chapters still
 *    recaps the remaining time; a chapter is never faked
 *    to fill the line.
 *
 * Local only: the cache is its own SharedPreferences file
 * (sharedpref is excluded from cloud backup), unknown to
 * BackupExport/AutoBackup and to Gemini/AI. Chapter
 * titles and the resume place never leave the phone.
 * Nothing here queues, downloads, deletes or re-files an
 * episode, and no episode ever mixes into Songs / Naat /
 * Qawwali: a chapter tap only seeks inside this episode
 * or plays this episode from the chapter, exactly like a
 * note tap ([PodcastNotePolicy.tapAction]).
 */
data class PodcastChapter(
    /** Chapter start inside the episode, ms from the start. */
    val startMs: Long,
    /**
     * Chapter end, ms: the feed's own end when it gave
     * one, else the next chapter's start, else the
     * episode duration. Null only when none is known.
     */
    val endMs: Long? = null,
    /** The creator's own chapter title, cleaned. */
    val title: String,
)

/**
 * Where a resume point sits, for the recap line. Every
 * field is real or null: [chapter] null means the
 * episode has no chapter at this place (no chapters at
 * all, or the position is before the first chapter) and
 * the UI must say so plainly instead of naming one.
 */
data class PodcastResumeRecap(
    val chapter: PodcastChapter?,
    /** 1-based chapter number, null when [chapter] is. */
    val chapterIndex: Int?,
    /** Real chapter count; 0 when the episode has none. */
    val chapterCount: Int,
    /** The next chapter after the resume point, if any. */
    val nextChapter: PodcastChapter?,
    /** Ms left in the whole episode, null if unknown. */
    val remainingEpisodeMs: Long?,
    /** Ms left in [chapter], null when either is unknown. */
    val remainingChapterMs: Long?,
)

/** One cached chapter list (empty = creator gave none). */
data class PodcastCachedChapters(
    val chapters: List<PodcastChapter>,
    val fetchedAtMs: Long,
)

/**
 * Pure chapter rules. No Android, no storage, no network:
 * parsing the printed feed JSON, sanitising, current /
 * next chapter, remaining time, the resume recap, cache
 * freshness and cache eviction are decided here and
 * unit-tested directly.
 */
object PodcastChapterPolicy {

    /** A chapter list needs at least this many to be one. */
    const val MIN_CHAPTERS = 2

    /** Hard cap; a bloated feed cannot grow the panel. */
    const val MAX_CHAPTERS = 200

    /** Chapter title cap, characters after cleaning. */
    const val MAX_TITLE_CHARS = 160

    /** Real chapters are re-checked at most this often. */
    const val FRESH_MS = 30L * 24 * 60 * 60 * 1000

    /** "No chapters" is re-checked sooner (creator may add). */
    const val NO_CHAPTERS_FRESH_MS = 7L * 24 * 60 * 60 * 1000

    /** Cached episodes kept; oldest cache evicted past this. */
    const val MAX_CACHED_EPISODES = 100

    // Same shape PodcastNotePolicy accepts for a video id.
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{6,20}")

    fun validVideoId(raw: String?): String? =
        raw?.trim()?.takeIf { VIDEO_ID.matches(it) }

    /** Title as shown: whitespace collapsed, capped. */
    fun sanitizeTitle(raw: String?): String =
        raw.orEmpty()
            .replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_TITLE_CHARS)
            .trim()

    /**
     * Clean a raw chapter list into the real list, or an
     * empty list when what remains is not a chapter list
     * at all (fewer than [MIN_CHAPTERS]): one marker is
     * the whole episode, not chapters, and showing it as
     * a list would be a jhooti baat. Starts are sorted,
     * de-duplicated (first real title at a start wins),
     * negative starts and starts at/past a known duration
     * are dropped, blank titles are dropped, and each
     * end is the feed end when sane, else the next start,
     * else the duration. Nothing is invented: no start,
     * title or end appears that the feed did not imply.
     */
    fun sanitize(
        raw: List<PodcastChapter>,
        durationMs: Long,
    ): List<PodcastChapter> {
        val byStart = LinkedHashMap<Long, PodcastChapter>()
        for (chapter in raw.sortedBy { it.startMs }) {
            val title = sanitizeTitle(chapter.title)
            if (title.isEmpty()) continue
            if (chapter.startMs < 0L) continue
            if (durationMs > 0L &&
                chapter.startMs >= durationMs
            ) {
                continue
            }
            byStart.putIfAbsent(
                chapter.startMs,
                chapter.copy(title = title),
            )
            if (byStart.size >= MAX_CHAPTERS) break
        }
        val starts = byStart.values.toList()
        if (starts.size < MIN_CHAPTERS) return emptyList()
        return starts.mapIndexed { index, chapter ->
            val nextStart = starts.getOrNull(index + 1)
                ?.startMs
            val feedEnd = chapter.endMs?.takeIf { end ->
                end > chapter.startMs &&
                    (nextStart == null || end <= nextStart) &&
                    (durationMs <= 0L || end <= durationMs)
            }
            chapter.copy(
                endMs = feedEnd ?: nextStart
                    ?: durationMs.takeIf { it > 0L },
            )
        }
    }

    /**
     * Parse yt-dlp `--print "%(chapters)j"` output: one
     * JSON array line of {start_time, end_time, title}
     * (seconds), or `null` / `NA` when the creator gave
     * no chapters. Anything unparseable is an empty list,
     * never a guessed one; the fetcher decides from the
     * exit code whether empty means "none" or "failed".
     */
    fun parsePrintedChapters(
        output: String?,
        durationMs: Long,
    ): List<PodcastChapter> {
        // yt-dlp prints the array on one line; taking
        // first '[' to last ']' also survives a
        // pretty-printed or log-prefixed answer.
        val text = output.orEmpty()
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val array = runCatching {
            JSONArray(text.substring(start, end + 1))
        }.getOrNull() ?: return emptyList()
        val raw = mutableListOf<PodcastChapter>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (!obj.has("start_time") ||
                obj.isNull("start_time")
            ) {
                continue
            }
            val startSec = obj.optDouble(
                "start_time", Double.NaN,
            )
            if (!startSec.isFinite() || startSec < 0.0) {
                continue
            }
            val endSec = if (obj.has("end_time") &&
                !obj.isNull("end_time")
            ) {
                obj.optDouble("end_time", Double.NaN)
                    .takeIf { it.isFinite() && it > startSec }
            } else {
                null
            }
            raw += PodcastChapter(
                startMs = (startSec * 1000.0).roundToLong(),
                endMs = endSec?.let {
                    (it * 1000.0).roundToLong()
                },
                title = obj.optString("title"),
            )
        }
        return sanitize(raw, durationMs)
    }

    /** The chapter playing at [positionMs], or null. */
    fun currentChapter(
        chapters: List<PodcastChapter>,
        positionMs: Long,
    ): PodcastChapter? =
        chapters.lastOrNull { it.startMs <= positionMs }

    /** First chapter starting after [positionMs], or null. */
    fun nextChapter(
        chapters: List<PodcastChapter>,
        positionMs: Long,
    ): PodcastChapter? =
        chapters.firstOrNull { it.startMs > positionMs }

    /** 1-based number of [chapter] in [chapters], or null. */
    fun chapterIndex(
        chapters: List<PodcastChapter>,
        chapter: PodcastChapter?,
    ): Int? {
        if (chapter == null) return null
        val index = chapters.indexOfFirst {
            it.startMs == chapter.startMs
        }
        return if (index >= 0) index + 1 else null
    }

    /**
     * The resume recap at [positionMs]: the chapter left
     * in, the next one, and the real remaining time in
     * the chapter and the episode. Unknown duration
     * keeps the chapter and drops only the episode
     * remainder; a position past the end leaves zero,
     * never a negative. Before the first chapter the
     * chapter is null and the next chapter is named by
     * the caller as "starts at", not as current.
     */
    fun recap(
        chapters: List<PodcastChapter>,
        positionMs: Long,
        durationMs: Long,
    ): PodcastResumeRecap {
        val clean = sanitize(chapters, durationMs)
        val position = positionMs.coerceAtLeast(0L)
        val current = currentChapter(clean, position)
        return PodcastResumeRecap(
            chapter = current,
            chapterIndex = chapterIndex(clean, current),
            chapterCount = clean.size,
            nextChapter = nextChapter(clean, position),
            remainingEpisodeMs = durationMs
                .takeIf { it > 0L }
                ?.let { (it - position).coerceAtLeast(0L) },
            remainingChapterMs = current?.endMs?.let { end ->
                (end - position).coerceAtLeast(0L)
            },
        )
    }

    /**
     * A chapter tap obeys the note-tap guard exactly:
     * seek only inside the sounding episode, seek+play
     * when it is loaded paused, otherwise play this
     * episode from the chapter. Never a seek inside a
     * different episode or a library track.
     */
    fun tapAction(
        chapterVideoId: String?,
        playingVideoId: String?,
        isPlaying: Boolean,
    ): PodcastNoteTapAction = PodcastNotePolicy.tapAction(
        chapterVideoId, playingVideoId, isPlaying,
    )

    /** Double-tap guard: same chapter this soon is one tap. */
    const val TAP_GUARD_MS = 800L

    fun tapAllowed(
        lastTapKey: String?,
        lastTapAtMs: Long,
        tapKey: String,
        nowMs: Long,
    ): Boolean =
        lastTapKey != tapKey ||
            nowMs - lastTapAtMs >= TAP_GUARD_MS

    /**
     * Cache still fresh enough to show without asking the
     * feed again. A future-stamped cache (clock moved) is
     * not fresh forever: it ages from now, so it is
     * re-checked once its window passes from today.
     */
    fun cacheFresh(
        cached: PodcastCachedChapters?,
        nowMs: Long,
    ): Boolean {
        if (cached == null) return false
        val window = if (cached.chapters.isEmpty()) {
            NO_CHAPTERS_FRESH_MS
        } else {
            FRESH_MS
        }
        val age = nowMs - cached.fetchedAtMs
        return age in 0 until window
    }

    /**
     * Which cached episodes to evict so at most
     * [MAX_CACHED_EPISODES] remain, oldest first, never
     * the episode just written. Only this cache's own
     * entries are ever named — no episode, file or user
     * data is deleted, the chapters are simply re-fetched
     * if that episode is opened again.
     */
    fun evictions(
        fetchedAtByVideoId: Map<String, Long>,
        keepVideoId: String,
    ): List<String> {
        val excess = fetchedAtByVideoId.size -
            MAX_CACHED_EPISODES
        if (excess <= 0) return emptyList()
        return fetchedAtByVideoId.entries
            .filter { it.key != keepVideoId }
            .sortedBy { it.value }
            .take(excess)
            .map { it.key }
    }
}

/**
 * Cache codec: first line is the fetch time, then one
 * `startMs \t endMsOrBlank \t title` line per chapter,
 * title URL-encoded. An empty chapter list with a fetch
 * time is the honest "creator gave none" record.
 * Decode is hostile-safe through [PodcastChapterPolicy
 * .sanitize]: a hand-edited save yields only a clean
 * real list or nothing.
 */
object PodcastChaptersCodec {

    fun encode(cached: PodcastCachedChapters): String =
        buildString {
            append(cached.fetchedAtMs.coerceAtLeast(0L))
            for (chapter in cached.chapters) {
                append('\n')
                append(chapter.startMs)
                append('\t')
                append(chapter.endMs?.toString().orEmpty())
                append('\t')
                append(
                    URLEncoder.encode(chapter.title, "UTF-8"),
                )
            }
        }

    fun decode(
        raw: String?,
        durationMs: Long,
    ): PodcastCachedChapters? {
        if (raw.isNullOrBlank()) return null
        val lines = raw.lineSequence().toList()
        val fetchedAt = lines.firstOrNull()?.trim()
            ?.toLongOrNull() ?: return null
        val chapters = lines.drop(1).mapNotNull { line ->
            runCatching {
                val fields = line.split("\t")
                if (fields.size < 3) return@mapNotNull null
                PodcastChapter(
                    startMs = fields[0].toLongOrNull()
                        ?: return@mapNotNull null,
                    endMs = fields[1].toLongOrNull(),
                    title = URLDecoder.decode(
                        fields[2], "UTF-8",
                    ),
                )
            }.getOrNull()
        }
        return PodcastCachedChapters(
            chapters = PodcastChapterPolicy.sanitize(
                chapters, durationMs,
            ),
            fetchedAtMs = fetchedAt.coerceAtLeast(0L),
        )
    }
}

/**
 * Phone-only chapter cache: its own SharedPreferences
 * file, one key per episode videoId. Deliberately
 * unknown to backup export, auto-backup and AI —
 * chapter titles never leave the phone (see the file
 * header). Read-modify-write under one lock.
 */
class PodcastChaptersStore(private val prefs: SharedPreferences) {

    fun read(
        videoId: String,
        durationMs: Long,
    ): PodcastCachedChapters? {
        val episodeId = PodcastChapterPolicy
            .validVideoId(videoId) ?: return null
        return synchronized(LOCK) {
            PodcastChaptersCodec.decode(
                prefs.getString(keyFor(episodeId), null),
                durationMs,
            )
        }
    }

    fun write(
        videoId: String,
        chapters: List<PodcastChapter>,
        durationMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): PodcastCachedChapters? {
        val episodeId = PodcastChapterPolicy
            .validVideoId(videoId) ?: return null
        val cached = PodcastCachedChapters(
            chapters = PodcastChapterPolicy.sanitize(
                chapters, durationMs,
            ),
            fetchedAtMs = nowMs.coerceAtLeast(0L),
        )
        synchronized(LOCK) {
            val editor = prefs.edit().putString(
                keyFor(episodeId),
                PodcastChaptersCodec.encode(cached),
            )
            // Bound the cache: evict only this store's own
            // oldest entries, never the one just written.
            val fetchedAt = prefs.all.entries
                .mapNotNull { (key, value) ->
                    if (!key.startsWith(KEY_PREFIX) ||
                        key == keyFor(episodeId)
                    ) {
                        return@mapNotNull null
                    }
                    val id = key.removePrefix(KEY_PREFIX)
                    val at = (value as? String)
                        ?.lineSequence()?.firstOrNull()
                        ?.trim()?.toLongOrNull() ?: 0L
                    id to at
                }
                .toMap() + (episodeId to cached.fetchedAtMs)
            for (evictId in PodcastChapterPolicy.evictions(
                fetchedAt, episodeId,
            )) {
                editor.remove(keyFor(evictId))
            }
            editor.apply()
        }
        return cached
    }

    companion object {
        /** Own prefs file: never a backup/AI source. */
        const val PREFS = "podcast_chapters"
        private const val KEY_PREFIX = "chapters_"
        private val LOCK = Any()

        fun keyFor(videoId: String): String =
            KEY_PREFIX + videoId

        fun fromContext(context: Context): PodcastChaptersStore =
            PodcastChaptersStore(
                context.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE,
                ),
            )
    }
}

/** Result of asking the feed for one episode's chapters. */
sealed interface PodcastChaptersFetchResult {
    data class Found(
        val chapters: List<PodcastChapter>,
    ) : PodcastChaptersFetchResult

    /** The creator gave no chapters. Honest, cacheable. */
    data object NoChapters : PodcastChaptersFetchResult

    data class Failed(
        val message: String,
    ) : PodcastChaptersFetchResult
}

/**
 * Fetch one episode's own chapters with the yt-dlp
 * already on the phone: `--print "%(chapters)j"` prints
 * only the chapters field and downloads nothing, so the
 * download engine, queue and updater are untouched.
 * Client loop, cookies, timeouts and orphan handling
 * follow the caption fetcher exactly; a bot-check on
 * one client tries the next, a clean `null` is
 * NoChapters at once, and the whole chain is bounded
 * by one deadline so it can never spin.
 */
class PodcastChapterFetcher(context: Context) {

    private val appContext = context.applicationContext
    private val cookieStore = CookieStore(appContext)

    suspend fun fetch(
        videoId: String,
        durationMs: Long,
    ): PodcastChaptersFetchResult {
        val episodeId = PodcastChapterPolicy
            .validVideoId(videoId)
            ?: return PodcastChaptersFetchResult.Failed(
                "bad video id",
            )
        val deadlineMs = System.currentTimeMillis() +
            DEADLINE_MS
        var lastError: String? = null
        for (client in YoutubeClients.ORDERED) {
            val remainingMs = deadlineMs -
                System.currentTimeMillis()
            if (remainingMs <= 0L) {
                lastError = "timeout"
                break
            }
            val outcome = withTimeoutOrNull(remainingMs) {
                runYtDlp(episodeId, client)
            }
            if (outcome == null) {
                lastError = "timeout"
                break
            }
            outcome.onSuccess { output ->
                val chapters = PodcastChapterPolicy
                    .parsePrintedChapters(output, durationMs)
                return if (chapters.isEmpty()) {
                    PodcastChaptersFetchResult.NoChapters
                } else {
                    PodcastChaptersFetchResult.Found(chapters)
                }
            }
            val error = outcome.exceptionOrNull()
            lastError = error?.message ?: "chapters failed"
            if (!AntiBlockPolicy.shouldTryNextClient(
                    lastError,
                )
            ) {
                break
            }
        }
        return PodcastChaptersFetchResult.Failed(
            lastError ?: "chapters failed",
        )
    }

    private suspend fun runYtDlp(
        videoId: String,
        client: String?,
    ): Result<String> = suspendCancellableCoroutine { cont ->
        var cookieLease: File? = null
        val request = YoutubeDLRequest(
            "https://www.youtube.com/watch?v=$videoId",
        ).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--skip-download")
            addOption("--print", "%(chapters)j")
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
                                Result.success(response.out)
                            } else {
                                Result.failure(
                                    IllegalStateException(
                                        response.err
                                            ?.ifBlank {
                                                "yt-dlp " +
                                                    response
                                                        .exitCode
                                            }
                                            ?: "yt-dlp " +
                                                response.exitCode,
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
        /** Whole client chain bound, like captions. */
        private const val DEADLINE_MS = 90_000L
    }
}

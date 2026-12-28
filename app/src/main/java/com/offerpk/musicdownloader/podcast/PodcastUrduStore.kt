package com.offerpk.musicdownloader.podcast

import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * Podcast Urdu translation persistence (v4.33).
 *
 * Until now a finished Urdu translation lived only in the
 * controller's session cache: closing the app threw it away
 * and the next play fetched captions and translated the
 * whole episode again. This store keeps the last
 * [PodcastUrduStorePolicy.MAX_EPISODES] episodes in
 * filesDir/podcast_urdu, one bounded file per videoId, so a
 * restart reaches Ready with no network and no model work.
 *
 * Safety shape, same as the session cache it extends:
 *  - an entry is written ONLY after the Urdu verdict has
 *    passed (translated text: [PodcastUrduPolicy
 *    .urduTranslationUsable]; creator Urdu captions:
 *    [PodcastUrduPolicy.captionUsableForAttempt]) — encode
 *    re-checks the verdict, so poison can never be saved
 *    even by a future caller that forgets;
 *  - the caption content hash travels with the entry and
 *    decode recomputes it, so Urdu text can never be
 *    replayed against different caption sentences/timings
 *    than the ones it was translated from;
 *  - decode re-checks the verdict too: a corrupt or
 *    hand-edited file is a clean miss (retranslate), never
 *    a crash and never English presented as Urdu;
 *  - every file is size-capped before it is read, the
 *    folder is episode- and byte-capped with LRU eviction,
 *    and eviction only ever touches this store's own
 *    "urdu-*.json" files — library, downloads, categories
 *    and every other file on the phone are untouched.
 *
 * Nothing here leaves the phone: no key, no taste, no
 * title — only the episode id, its caption sentences and
 * their Urdu text, in app-private storage.
 */

/** One persisted episode: captions + their verified Urdu. */
data class StoredPodcastUrdu(
    val videoId: String,
    /** SHA-256 of the caption set (see policy.captionHash). */
    val captionHash: String,
    /** Creator's manual caption track (vs auto captions). */
    val manual: Boolean,
    /** True when the captions themselves were already Urdu. */
    val alreadyUrdu: Boolean,
    val sentences: List<CaptionSentence>,
    val urdu: List<String>,
    val savedAtMs: Long,
)

/** Pure encode/decode/hash/eviction policy; unit-tested. */
object PodcastUrduStorePolicy {

    /** Last episodes kept on disk (LRU by last use). */
    const val MAX_EPISODES = 20

    /** Per-episode file cap; bigger entries are not saved. */
    const val MAX_FILE_BYTES = 2_000_000

    /** Whole-folder cap; oldest episodes evict past it. */
    const val MAX_TOTAL_BYTES = 24_000_000L

    /** One sentence / translation length cap. */
    const val MAX_TEXT_CHARS = 4_000

    /**
     * A stored translation older than this is retranslated
     * once, so creator-fixed captions eventually win over
     * the copy on disk instead of being shadowed forever.
     */
    const val MAX_AGE_MS = 180L * 24 * 60 * 60 * 1000

    private const val FORMAT_VERSION = 1
    private const val FILE_PREFIX = "urdu-"
    private const val FILE_SUFFIX = ".json"
    private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val HASH_HEX = Regex("[0-9a-f]{64}")

    /** Build an entry with its caption hash filled in. */
    fun entry(
        videoId: String,
        manual: Boolean,
        alreadyUrdu: Boolean,
        sentences: List<CaptionSentence>,
        urdu: List<String>,
        savedAtMs: Long,
    ): StoredPodcastUrdu = StoredPodcastUrdu(
        videoId = videoId,
        captionHash = captionHash(sentences, manual),
        manual = manual,
        alreadyUrdu = alreadyUrdu,
        sentences = sentences,
        urdu = urdu,
        savedAtMs = savedAtMs,
    )

    /**
     * Content hash of one caption set: manual flag plus
     * every sentence's timing and text, length-prefixed so
     * no two different sets can spell the same input.
     */
    fun captionHash(
        sentences: List<CaptionSentence>,
        manual: Boolean,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(
            (if (manual) "manual\n" else "auto\n")
                .toByteArray(Charsets.UTF_8),
        )
        for (sentence in sentences) {
            digest.update(
                ("${sentence.startMs}|${sentence.endMs}|" +
                    "${sentence.text.length}:")
                    .toByteArray(Charsets.UTF_8),
            )
            digest.update(sentence.text.toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") {
            "%02x".format(it)
        }
    }

    /** True when [entry] is still young enough to replay. */
    fun isFresh(savedAtMs: Long, nowMs: Long): Boolean =
        savedAtMs > 0L && nowMs >= savedAtMs &&
            nowMs - savedAtMs <= MAX_AGE_MS

    /**
     * The verdict an entry must pass to be saved or
     * replayed — exactly the verdict its source passed in
     * the controller, re-checked at both ends of the disk.
     */
    fun verdictPasses(entry: StoredPodcastUrdu): Boolean =
        if (entry.alreadyUrdu) {
            PodcastUrduPolicy.captionUsableForAttempt(
                alreadyUrdu = true,
                texts = entry.urdu,
                manual = entry.manual,
            )
        } else {
            PodcastUrduPolicy.urduTranslationUsable(entry.urdu)
        }

    private fun shapeValid(entry: StoredPodcastUrdu): Boolean =
        entry.videoId.isNotBlank() &&
            entry.sentences.isNotEmpty() &&
            entry.sentences.size <= PodcastCaptions.MAX_SENTENCES &&
            entry.urdu.size == entry.sentences.size &&
            entry.captionHash.matches(HASH_HEX) &&
            entry.sentences.all {
                it.startMs >= 0L && it.endMs >= it.startMs &&
                    it.text.isNotEmpty() &&
                    it.text.length <= MAX_TEXT_CHARS
            } &&
            entry.sentences.zipWithNext().all { (a, b) ->
                b.startMs >= a.startMs
            } &&
            entry.urdu.all {
                it.isNotEmpty() && it.length <= MAX_TEXT_CHARS
            }

    /**
     * Encode one verified entry, or null when it must not
     * be saved (bad shape, verdict failed, hash mismatch,
     * or over the per-file cap). Null is a clean "session
     * cache only" outcome, never an error for the user.
     */
    fun encode(entry: StoredPodcastUrdu): String? {
        if (!shapeValid(entry) || !verdictPasses(entry)) {
            return null
        }
        if (entry.captionHash !=
            captionHash(entry.sentences, entry.manual)
        ) {
            return null
        }
        val sentences = JSONArray()
        for (sentence in entry.sentences) {
            sentences.put(
                JSONArray()
                    .put(sentence.startMs)
                    .put(sentence.endMs)
                    .put(sentence.text),
            )
        }
        val urdu = JSONArray()
        entry.urdu.forEach { urdu.put(it) }
        val raw = JSONObject()
            .put("v", FORMAT_VERSION)
            .put("videoId", entry.videoId)
            .put("hash", entry.captionHash)
            .put("manual", entry.manual)
            .put("alreadyUrdu", entry.alreadyUrdu)
            .put("savedAt", entry.savedAtMs)
            .put("sentences", sentences)
            .put("urdu", urdu)
            .toString()
        return raw.takeIf {
            it.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES
        }
    }

    /**
     * Decode a stored file for [expectedVideoId], or null
     * on ANY problem — corrupt JSON, wrong episode, hash
     * mismatch, oversize, verdict failure. Null means the
     * controller falls back to fetching/translating; it
     * never throws and never touches other files.
     */
    fun decode(
        raw: String?,
        expectedVideoId: String,
    ): StoredPodcastUrdu? {
        if (raw.isNullOrBlank() ||
            raw.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES
        ) {
            return null
        }
        return try {
            val root = JSONObject(raw)
            if (root.optInt("v", 0) != FORMAT_VERSION) return null
            if (root.optString("videoId") != expectedVideoId) {
                return null
            }
            val sentencesArray = root.optJSONArray("sentences")
                ?: return null
            val urduArray = root.optJSONArray("urdu") ?: return null
            if (sentencesArray.length() == 0 ||
                sentencesArray.length() != urduArray.length() ||
                sentencesArray.length() >
                PodcastCaptions.MAX_SENTENCES
            ) {
                return null
            }
            val sentences = ArrayList<CaptionSentence>(
                sentencesArray.length(),
            )
            for (i in 0 until sentencesArray.length()) {
                val row = sentencesArray.optJSONArray(i)
                    ?: return null
                if (row.length() != 3) return null
                val start = (row.opt(0) as? Number)?.toLong()
                    ?: return null
                val end = (row.opt(1) as? Number)?.toLong()
                    ?: return null
                val text = row.opt(2) as? String ?: return null
                sentences += CaptionSentence(start, end, text)
            }
            val urdu = ArrayList<String>(urduArray.length())
            for (i in 0 until urduArray.length()) {
                urdu += urduArray.opt(i) as? String ?: return null
            }
            val entry = StoredPodcastUrdu(
                videoId = expectedVideoId,
                captionHash = root.optString("hash"),
                manual = root.optBoolean("manual", false),
                alreadyUrdu = root.optBoolean("alreadyUrdu", false),
                sentences = sentences,
                urdu = urdu,
                savedAtMs = root.optLong("savedAt", 0L),
            )
            entry.takeIf {
                shapeValid(it) && verdictPasses(it) &&
                    it.captionHash ==
                    captionHash(it.sentences, it.manual)
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * File name for one episode. Ordinary video ids stay
     * readable; anything unexpected is hashed, so a hostile
     * id can never escape the store folder.
     */
    fun fileNameFor(videoId: String): String =
        if (videoId.matches(SAFE_ID)) {
            "$FILE_PREFIX$videoId$FILE_SUFFIX"
        } else {
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(videoId.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            "${FILE_PREFIX}h-$hash$FILE_SUFFIX"
        }

    /** One file in the store folder, for eviction policy. */
    data class StoredFileMeta(
        val name: String,
        val lastModifiedMs: Long,
        val sizeBytes: Long,
    )

    /** True only for files this store itself wrote. */
    fun isStoreFile(name: String): Boolean =
        name.startsWith(FILE_PREFIX) &&
            name.endsWith(FILE_SUFFIX) &&
            name.removePrefix(FILE_PREFIX)
                .removeSuffix(FILE_SUFFIX)
                .matches(Regex("[A-Za-z0-9_-]+"))

    /**
     * Names to evict so at most [MAX_EPISODES] episodes and
     * [MAX_TOTAL_BYTES] remain, newest (last used) first.
     * [keepName] — the episode just saved or replayed — is
     * never evicted. Foreign files are never listed.
     */
    fun filesToEvict(
        files: List<StoredFileMeta>,
        keepName: String?,
    ): List<String> {
        val ours = files.filter { isStoreFile(it.name) }
            .sortedWith(
                compareByDescending<StoredFileMeta> {
                    it.lastModifiedMs
                }.thenBy { it.name },
            )
        val prioritised = if (keepName == null) {
            ours
        } else {
            ours.filter { it.name == keepName } +
                ours.filter { it.name != keepName }
        }
        val evict = mutableListOf<String>()
        var keptCount = 0
        var keptBytes = 0L
        for (file in prioritised) {
            val isKeep = file.name == keepName
            if (!isKeep &&
                (keptCount >= MAX_EPISODES ||
                    keptBytes + file.sizeBytes > MAX_TOTAL_BYTES)
            ) {
                evict += file.name
            } else {
                keptCount++
                keptBytes += file.sizeBytes
            }
        }
        return evict
    }
}

/**
 * Progressive translation order (v4.33): the window around
 * the player's current position translates first, so Urdu
 * can start speaking near where the user actually is
 * instead of after the whole episode; the rest follows
 * forward from the window, then the part before it.
 * Pure and unit-tested.
 */
object PodcastUrduWindowPolicy {

    /** Sentences translated before Ready may publish. */
    const val WINDOW_SIZE = 24

    /** Window starts this many sentences before the clock. */
    const val WINDOW_BEFORE = 2

    /** Indices of the first window, in speaking order. */
    fun windowIndices(total: Int, center: Int): List<Int> {
        if (total <= 0) return emptyList()
        val start = (center - WINDOW_BEFORE)
            .coerceIn(0, maxOf(0, total - WINDOW_SIZE))
        val end = minOf(total, start + WINDOW_SIZE)
        return (start until end).toList()
    }

    /**
     * Full translation order: window first (in order),
     * then forward to the end of the episode — playback
     * moves forward, so the sentences the voice will need
     * next translate next — and only then the part before
     * the window, backwards from its edge.
     */
    fun translationOrder(total: Int, center: Int): List<Int> {
        if (total <= 0) return emptyList()
        val window = windowIndices(total, center)
        val forward = (window.last() + 1 until total).toList()
        val backward = (window.first() - 1 downTo 0).toList()
        return window + forward + backward
    }

    /**
     * Re-prioritise what is left after a seek: from the
     * new position forward first, then backwards — the
     * same forward-first shape as [translationOrder].
     */
    fun reorderRemaining(
        remaining: List<Int>,
        center: Int,
    ): List<Int> =
        remaining.filter { it >= center }.sorted() +
            remaining.filter { it < center }.sortedDescending()
}

/**
 * File-backed store rooted at filesDir/podcast_urdu.
 * Every operation is best-effort and never throws: a disk
 * problem means "translate again", never a broken podcast.
 * Call off the main thread.
 */
class PodcastUrduStore(private val dir: File) {

    /**
     * Stored Urdu for [videoId], or null on a clean miss
     * (absent, corrupt, oversize, stale, verdict failure).
     * A hit refreshes the file's last-used time for LRU.
     * A corrupt/oversize file is left in place — the next
     * successful save overwrites it atomically — and no
     * other file is touched.
     */
    fun load(videoId: String): StoredPodcastUrdu? = try {
        val file = File(dir, PodcastUrduStorePolicy.fileNameFor(videoId))
        if (!file.isFile ||
            file.length() > PodcastUrduStorePolicy.MAX_FILE_BYTES
        ) {
            null
        } else {
            val entry = PodcastUrduStorePolicy.decode(
                file.readText(Charsets.UTF_8),
                videoId,
            )?.takeIf {
                PodcastUrduStorePolicy.isFresh(
                    it.savedAtMs,
                    System.currentTimeMillis(),
                )
            }
            if (entry != null) {
                runCatching {
                    file.setLastModified(System.currentTimeMillis())
                }
            }
            entry
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Save one verified entry atomically (temp file +
     * rename in the same folder), then evict past the
     * episode/byte caps. False = not saved (poison guard,
     * oversize or disk problem); the session cache still
     * serves this play either way.
     */
    fun save(entry: StoredPodcastUrdu): Boolean {
        val raw = PodcastUrduStorePolicy.encode(entry) ?: return false
        return try {
            if (!dir.exists()) dir.mkdirs()
            if (!dir.isDirectory) return false
            val name = PodcastUrduStorePolicy.fileNameFor(entry.videoId)
            val target = File(dir, name)
            val temp = File(dir, "$name.tmp")
            temp.writeText(raw, Charsets.UTF_8)
            val landed = if (temp.renameTo(target)) {
                true
            } else {
                // Some filesystems refuse rename-over; the
                // temp copy is complete, so replace by hand.
                runCatching { target.delete() }
                temp.renameTo(target)
            }
            if (!landed) {
                runCatching { temp.delete() }
                return false
            }
            evict(keepName = name)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun evict(keepName: String) {
        val files = dir.listFiles()?.map {
            PodcastUrduStorePolicy.StoredFileMeta(
                name = it.name,
                lastModifiedMs = it.lastModified(),
                sizeBytes = it.length(),
            )
        } ?: return
        PodcastUrduStorePolicy.filesToEvict(files, keepName)
            .forEach { name ->
                runCatching { File(dir, name).delete() }
            }
    }
}

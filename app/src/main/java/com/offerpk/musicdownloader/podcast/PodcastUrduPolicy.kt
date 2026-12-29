package com.offerpk.musicdownloader.podcast

/**
 * Podcast Urdu (v3.67 Hissa 5): every decision that can be made
 * without Android lives here, so it is unit-tested exactly:
 * which caption track to ask yt-dlp for, when the Urdu voice
 * speaks, how fast, and when the honest answer is "original
 * voice only" instead of a fake Urdu claim.
 */

/** Language the user chose for podcast playback. */
enum class PodcastLanguage(val stored: String) {
    ORIGINAL("original"),
    URDU("urdu"),
    ;

    companion object {
        fun fromStored(value: String?): PodcastLanguage =
            entries.firstOrNull { it.stored == value } ?: ORIGINAL
    }
}

/** What happens to the original English voice under the Urdu. */
enum class PodcastOriginalVolume(val stored: String, val volume: Float) {
    MUTED("muted", 0f),
    LOW("low", 0.12f),
    ;

    companion object {
        fun fromStored(value: String?): PodcastOriginalVolume =
            entries.firstOrNull { it.stored == value } ?: MUTED
    }
}

/** One caption-fetch attempt: which yt-dlp flags, in which order. */
data class CaptionAttempt(
    /** yt-dlp --sub-langs value; exactly one track family. */
    val subLangs: String,
    /** true = creator's manual captions, false = auto captions. */
    val manual: Boolean,
    /** true when the track is already Urdu (no translation needed). */
    val alreadyUrdu: Boolean,
)

object PodcastUrduPolicy {

    /** Overall caption fetch deadline (v4.32). */
    const val CAPTION_DEADLINE_MS = 180_000L

    fun captionRemainingMs(
        deadlineMs: Long,
        nowMs: Long,
    ): Long = (deadlineMs - nowMs).coerceAtLeast(0L)

    /** Per-client cap, never past the overall deadline. */
    fun captionClientTimeoutMs(
        capMs: Long,
        deadlineMs: Long,
        nowMs: Long,
    ): Long = minOf(
        capMs, captionRemainingMs(deadlineMs, nowMs),
    )

    /**
     * Caption attempts in strict order: the creator's manual
     * Urdu first (no translation at all), then manual English,
     * then ORIGINAL-language Urdu auto captions ("ur-orig",
     * v4.15 — an Urdu-spoken podcast with only auto captions
     * no longer round-trips through English), then English
     * auto captions ("en-orig" / plain "en").
     * YouTube's auto-TRANSLATED Urdu
     * track is deliberately never requested: it rate-limits
     * (429) and its quality is out of our control — translation
     * happens on the phone instead. One track per attempt, so a
     * manual track can never be overwritten by an auto one.
     */
    val CAPTION_ATTEMPTS: List<CaptionAttempt> = listOf(
        CaptionAttempt("ur,ur-PK", manual = true, alreadyUrdu = true),
        // v4.16: original Urdu auto captions before manual
        // English — ur-orig exists only when the spoken
        // language is Urdu, so English podcasts lose
        // nothing but one attempt, and Urdu podcasts stop
        // round-tripping through English translation.
        CaptionAttempt(
            "ur-orig",
            manual = false,
            alreadyUrdu = true,
        ),
        CaptionAttempt(
            "en,en-US,en-GB,en-orig",
            manual = true,
            alreadyUrdu = false,
        ),
        CaptionAttempt(
            "en-orig,en",
            manual = false,
            alreadyUrdu = false,
        ),
    )

    /**
     * yt-dlp options for one attempt (skip-download: no audio),
     * as name/value pairs; a null value is a bare flag.
     */
    fun captionArgs(
        attempt: CaptionAttempt,
        outputTemplate: String,
    ): List<Pair<String, String?>> = listOf(
        "--skip-download" to null,
        (if (attempt.manual) "--write-subs" else "--write-auto-subs") to null,
        "--sub-langs" to attempt.subLangs,
        "--sub-format" to "vtt",
        "--no-playlist" to null,
        "--no-warnings" to null,
        "-o" to outputTemplate,
    )

    /**
     * Which downloaded .vtt belongs to [attempt] (v3.98):
     * yt-dlp may leave several language files; the old
     * firstOrNull picked by filesystem order, so an Urdu
     * attempt could read an English file and label it Urdu.
     * Preference follows subLangs order exactly; a file whose
     * language matches no requested code is never chosen.
     */
    fun chooseCaptionFileName(
        names: List<String>,
        attempt: CaptionAttempt,
    ): String? {
        val vtts = names.filter { it.endsWith(".vtt") }
        for (lang in attempt.subLangs.split(",")) {
            val code = lang.trim().lowercase()
            vtts.firstOrNull { name ->
                name.lowercase().endsWith(".$code.vtt")
            }?.let { return it }
        }
        return null
    }

    /** Urdu/Arabic script block check for translated text. */
    fun containsUrduScript(text: String): Boolean =
        text.any { it in '\u0600'..'\u06FF' }

    /**
     * Mostly Urdu script (v4.04): at least half the letters
     * are Arabic-script. One Urdu word inside a long English
     * sentence no longer makes the sentence "Urdu".
     */
    fun isMostlyUrduScript(text: String): Boolean {
        var letters = 0
        var script = 0
        for (ch in text) {
            if (!ch.isLetter()) continue
            letters++
            if (ch.code in 0x0600..0x06FF ||
                ch.code in 0x0750..0x077F ||
                ch.code in 0x08A0..0x08FF ||
                ch.code in 0xFB50..0xFDFF ||
                ch.code in 0xFE70..0xFEFF
            ) script++
        }
        return script >= 2 && script * 2 >= letters
    }

    /** Letters used in Urdu but not ordinary Arabic text. */
    fun hasUrduSpecificLetter(text: String): Boolean =
        text.any { it in "ےھٹڈڑںچپگژ" }

    /**
     * Translation verdict (v3.99): at least half the sentences
     * must really be Urdu script before the result may be
     * called Ready or cached. Below that, failed sentences
     * kept their English text and the screen presented
     * English as Urdu, the cache repeated it forever and
     * retry was blocked. Partial (>= half) stays usable:
     * untranslated sentences are shown but never spoken.
     */
    fun urduTranslationUsable(texts: List<String>): Boolean {
        if (texts.isEmpty()) return false
        val urdu = texts.count { isMostlyUrduScript(it) }
        // v4.04: script ratio per sentence plus at least
        // one Urdu-specific letter in the set, so mislabelled
        // English/Roman/Arabic captions are not called Urdu.
        return urdu > 0 && urdu * 2 >= texts.size &&
            texts.any { hasUrduSpecificLetter(it) }
    }

    /**
     * TTS voice ranking (v3.99): ur-PK first, then generic
     * ur, then another country's Urdu last; Hindi never.
     * Returns the index into [localeTags] ("ur-PK", "ur",
     * "ur-IN", "hi-IN", …) or -1 when no Urdu voice exists.
     */
    fun chooseUrduVoiceIndex(localeTags: List<String>): Int {
        fun rank(tag: String): Int {
            val parts = tag.replace('_', '-').split('-')
            if (!parts.firstOrNull().equals("ur", true)) return -1
            return when {
                parts.getOrNull(1).equals("PK", true) -> 0
                parts.size == 1 -> 1
                else -> 2
            }
        }
        var best = -1
        var bestRank = Int.MAX_VALUE
        localeTags.forEachIndexed { index, tag ->
            val r = rank(tag)
            if (r in 0 until bestRank) {
                bestRank = r
                best = index
            }
        }
        return best
    }

    /** Rough ML Kit English+Urdu model size, shown before download. */
    const val MODEL_SIZE_MB = 30

    /**
     * The translation model (~30 MB) downloads only when the user
     * asked for Urdu AND is on an unmetered connection (Wi-Fi),
     * unless they explicitly pressed the download button anyway.
     * Never silently on mobile data.
     */
    fun mayDownloadModel(
        userPressedDownload: Boolean,
        unmeteredConnection: Boolean,
    ): Boolean = userPressedDownload && unmeteredConnection

    /** Index of the sentence that owns [positionMs], or -1. */
    fun sentenceIndexAt(
        sentences: List<CaptionSentence>,
        positionMs: Long,
    ): Int {
        if (sentences.isEmpty() || positionMs < sentences.first().startMs) {
            return -1
        }
        var lo = 0
        var hi = sentences.lastIndex
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (sentences[mid].startMs <= positionMs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }

    /** Display index: null in a silence gap / after the end. */
    fun currentSentenceIndexAt(
        sentences: List<CaptionSentence>,
        positionMs: Long,
    ): Int {
        val index = sentenceIndexAt(sentences, positionMs)
        if (index < 0) return -1
        return if (positionMs < sentences[index].endMs) {
            index
        } else {
            -1
        }
    }

    /** A track labelled Urdu must really read as Urdu. */
    fun captionUsableForAttempt(
        alreadyUrdu: Boolean,
        texts: List<String>,
        manual: Boolean = false,
    ): Boolean = !alreadyUrdu ||
        if (manual) {
            // Creator manual ur/ur-PK: mostly Urdu script is
            // enough; specific-letter guard is for translated
            // or mislabelled tracks (v4.09).
            texts.isNotEmpty() &&
                texts.count { isMostlyUrduScript(it) } * 2 >=
                texts.size
        } else {
            urduTranslationUsable(texts)
        }

    const val CAPTION_CACHE_TTL_MS =
        30L * 24 * 60 * 60 * 1000

    fun captionCacheFresh(savedAtMs: Long, nowMs: Long): Boolean =
        savedAtMs > 0L && nowMs >= savedAtMs &&
            nowMs - savedAtMs <= CAPTION_CACHE_TTL_MS

    /** v4.21: clean NoCaptions verdict is remembered a week,
     *  so every play does not re-run all caption attempts. */
    const val NO_CAPTIONS_TTL_MS = 7L * 24 * 60 * 60 * 1000

    fun noCaptionsFresh(savedAtMs: Long, nowMs: Long): Boolean =
        savedAtMs > 0L && nowMs >= savedAtMs &&
            nowMs - savedAtMs <= NO_CAPTIONS_TTL_MS

    fun voiceMissingAfterErrors(
        consecutiveErrors: Int,
    ): Boolean = consecutiveErrors >= 3

    /** Caption-cache folders kept (v4.37 bounded LRU). */
    const val CAPTION_CACHE_MAX_EPISODES = 50

    /** One folder seen inside cacheDir/podcast-urdu. */
    data class CaptionCacheFolder(
        val name: String,
        val lastUsedMs: Long,
        /** Carries our marker / no-captions / .vtt file. */
        val ownCache: Boolean,
    )

    /**
     * Bounded LRU eviction (v4.37), pure: names of OUR
     * caption-cache episode folders to evict so at most
     * [maxEpisodes] remain, oldest-used first. The
     * current episode is always kept, foreign folders
     * (not our cache shape, attempt temp folders, any
     * name that is not a plain video id) are never
     * named, and nothing outside the podcast-urdu cache
     * folder is ever considered.
     */
    fun captionCacheEvictions(
        folders: List<CaptionCacheFolder>,
        currentVideoId: String,
        maxEpisodes: Int = CAPTION_CACHE_MAX_EPISODES,
    ): List<String> {
        val own = folders.filter { folder ->
            folder.ownCache &&
                folder.name.matches(VIDEO_ID_SHAPE) &&
                "-attempt-" !in folder.name
        }.distinctBy { it.name }
        val excess = own.size - maxEpisodes.coerceAtLeast(1)
        if (excess <= 0) return emptyList()
        return own
            .filter { it.name != currentVideoId }
            .sortedWith(
                compareBy<CaptionCacheFolder> { it.lastUsedMs }
                    .thenBy { it.name },
            )
            .take(excess)
            .map { it.name }
    }

    private val VIDEO_ID_SHAPE =
        Regex("[A-Za-z0-9_-]{6,20}")

    /**
     * Should the Urdu voice start sentence [index] now?
     * Only while playing, only inside (or just before) its video
     * window, and never re-speak the sentence already speaking.
     * A sentence whose window has fully passed is skipped, not
     * read late over the next one — sync stays approximate but
     * never piles up.
     */
    fun shouldSpeak(
        sentences: List<CaptionSentence>,
        index: Int,
        positionMs: Long,
        isPlaying: Boolean,
        speakingIndex: Int,
        doneIndex: Int = -1,
    ): Boolean {
        if (!isPlaying || index !in sentences.indices) return false
        if (index == speakingIndex) return false
        // v4.07: a finished sentence inside its (longer)
        // window must not repeat on every tick.
        if (index == doneIndex) return false
        val sentence = sentences[index]
        return positionMs >= sentence.startMs - LEAD_MS &&
            positionMs < sentence.endMs
    }

    /** Start speaking this far before the sentence's video time. */
    const val LEAD_MS = 250L

    /**
     * A jump bigger than this between two ticks is a seek (or a
     * speed change catching up), not normal playback: stop the
     * current Urdu sentence and re-sync from the new position.
     */
    const val SEEK_JUMP_MS = 2_000L

    fun isSeekJump(
        lastPositionMs: Long,
        positionMs: Long,
        elapsedRealMs: Long,
        speed: Float,
    ): Boolean {
        if (lastPositionMs < 0) return false
        val expected = lastPositionMs + (elapsedRealMs * speed).toLong()
        return kotlin.math.abs(positionMs - expected) > SEEK_JUMP_MS
    }

    /**
     * Urdu speech rate: follow the podcast speed, and stretch a
     * little when the Urdu sentence is long for its video window
     * so it finishes before the next sentence. Clamped so it
     * never becomes unintelligible; sync is approximate, this is
     * machine translation read aloud, not dubbing.
     */
    fun speechRate(
        sentence: CaptionSentence,
        urduText: String,
        playbackSpeed: Float,
    ): Float {
        val windowSec = ((sentence.endMs - sentence.startMs) / 1000f)
            .coerceAtLeast(0.5f)
        // Urdu TTS reads roughly 12 characters per second at 1x.
        val neededSec = urduText.length / CHARS_PER_SECOND
        val fit = (neededSec / windowSec).coerceIn(0.9f, 1.45f)
        return (playbackSpeed.coerceIn(0.5f, 2f) * fit)
            .coerceIn(0.6f, 2.2f)
    }

    private const val CHARS_PER_SECOND = 12f

    /**
     * Speed changed mid-sentence (v4.38): re-rate the
     * sentence that is speaking NOW at the new speed.
     * Android TTS rate changes do not reach an utterance
     * already speaking, so the current sentence restarts
     * at the new rate. A finished sentence is never
     * repeated for a speed change, a different sentence
     * is the normal shouldSpeak path, and a float wobble
     * below the offered speed steps changes nothing.
     */
    fun shouldReRate(
        lastSpeed: Float,
        speed: Float,
        index: Int,
        speakingIndex: Int,
        doneIndex: Int,
        isPlaying: Boolean,
    ): Boolean = isPlaying &&
        index >= 0 &&
        index == speakingIndex &&
        index != doneIndex &&
        kotlin.math.abs(speed - lastSpeed) >= 0.05f

    /** Honest end states; every one keeps the original playable. */
    enum class Fallback {
        /** Urdu voice is speaking. */
        NONE,

        /** Video has no captions: Urdu cannot be made. */
        NO_CAPTIONS,

        /** Translation model not on the phone yet. */
        MODEL_MISSING,

        /** No Urdu TTS voice installed: show text + install path. */
        TTS_VOICE_MISSING,

        /** Captions/translation failed for another reason. */
        FAILED,
    }

    /** Original volume to apply: ducked only while Urdu truly speaks. */
    fun originalVolumeFor(
        language: PodcastLanguage,
        choice: PodcastOriginalVolume,
        fallback: Fallback,
    ): Float = if (language == PodcastLanguage.URDU &&
        fallback == Fallback.NONE
    ) {
        choice.volume
    } else {
        1f
    }
}

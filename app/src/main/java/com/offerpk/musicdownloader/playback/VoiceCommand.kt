package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * Voice control (v2.86): the pure command parser behind the big
 * microphone button in the Library and Car Mode.
 *
 * Safety is the whole design. The command set is closed and
 * non-destructive by construction: play, pause, next, previous,
 * open a section, open favourites, and mark the playing track as
 * a favourite. There is deliberately NO delete, remove, clear,
 * unfavourite or move command, and an utterance that asks for one
 * is refused out loud instead of being guessed at. A negated
 * command ("don't play", "mat chalao") is refused too. Section
 * and favourites commands only navigate (like the launcher
 * shortcuts): they never start playback and never build a queue,
 * so Songs / Naat / Qawwali can never mix through voice. Marking
 * a favourite is idempotent — saying it twice changes nothing the
 * second time — and it only ever sets the flag, never clears it.
 *
 * English, Roman Urdu and Urdu script are all accepted, because
 * the phone's speech service may return any of them depending on
 * its language setting. Pure and side-effect free so the whole
 * grammar is unit-tested without a microphone.
 */
sealed interface VoiceCommand {
    data object Play : VoiceCommand
    data object Pause : VoiceCommand
    data object Next : VoiceCommand
    data object Previous : VoiceCommand

    /** Navigate to one section's list; playback is untouched. */
    data class OpenSection(val category: ContentCategory) : VoiceCommand

    /** Navigate to the current section's favourites list. */
    data object OpenFavourites : VoiceCommand

    /** Navigate to one named section's favourites list. */
    data class OpenSectionFavourites(
        val category: ContentCategory,
    ) : VoiceCommand

    /** Set (never clear) the favourite flag on the playing track. */
    data object FavouriteCurrent : VoiceCommand

    /**
     * Start one-tap Auto-DJ (v4.45). [category] is the
     * section the driver named ("naat auto dj"), or null
     * for the section already shown / playing. The pool
     * is that one section only; when it cannot start
     * (still checking, empty section) the answer is the
     * reason out loud, never silence.
     */
    data class StartAutoDj(
        val category: ContentCategory?,
    ) : VoiceCommand

    /**
     * Open the Podcast tab (v4.50 Core 8). Navigation
     * only, exactly like a section: "podcast chalao"
     * must never fall through to Play and resume a
     * library song the driver did not ask for.
     */
    data object OpenPodcast : VoiceCommand

    /** Open Live Radio (v4.50 Core 8), navigation only. */
    data object OpenRadio : VoiceCommand

    /**
     * Shuffle switch (v4.50 Core 8): true = on,
     * false = off, null = toggle (bare "shuffle").
     * "shuffle chalao" is this, never a plain Play.
     */
    data class SetShuffle(
        val enabled: Boolean?,
    ) : VoiceCommand

    /** Repeat switch (v4.50 Core 8); null = cycle. */
    data class SetRepeat(
        val mode: VoiceRepeatMode?,
    ) : VoiceCommand

    /**
     * Sleep timer (v4.50 Core 8): exactly one of a
     * minute count, end-of-track, or cancel. A bare
     * "sleep chalao" names no length, so it is
     * refused out loud instead of guessing one.
     */
    data class SleepTimer(
        val minutes: Int? = null,
        val endOfTrack: Boolean = false,
        val cancel: Boolean = false,
    ) : VoiceCommand

    /**
     * Play one named library track (v4.51 Core 7):
     * "Dil Dil Pakistan chalao" carries title tokens,
     * so it must never fall through to a plain Play
     * resume of whatever happens to be loaded. The
     * handler resolves [query] with
     * [VoiceNamedPlayPolicy] inside one section only
     * ([category] when the driver named it, else the
     * shown / playing section); no exact unique match
     * is a spoken denial, never a guessed track.
     * Unknown-category rows are never candidates.
     */
    data class PlayNamed(
        val query: String,
        val category: ContentCategory?,
    ) : VoiceCommand

    /**
     * Seek inside the playing library track by
     * [deltaMs] (v4.51 Core 9): "das second peeche /
     * aage", "10 seconds forward". A bare "peeche"
     * stays Previous; only a named second count (or
     * an explicit seek / rewind) lands here. Streams
     * and unknown durations are refused out loud by
     * the handler, never seeked blind.
     */
    data class SeekBy(val deltaMs: Long) : VoiceCommand

    /**
     * One volume step (v4.51 Core 9): "awaz tez /
     * kam karo", "volume up / down". The handler
     * steps the music stream and speaks the limit
     * when the phone is already at its loudest /
     * quietest instead of pretending it moved.
     */
    data class Volume(val up: Boolean) : VoiceCommand
}

/** Repeat modes voice can name (v4.50 Core 8). */
enum class VoiceRepeatMode { OFF, ALL, ONE }

enum class VoiceRefusal { DESTRUCTIVE, NEGATED, UNSUPPORTED }

sealed interface VoiceParseResult {
    data class Command(val command: VoiceCommand) : VoiceParseResult
    data class Refused(val reason: VoiceRefusal) : VoiceParseResult
    data object Unknown : VoiceParseResult
}

object VoiceCommandParser {

    // Anything that would destroy or remove something. Checked
    // first, before every other rule, so "delete this song" or
    // "pasandeeda se hatao" can never fall through to a harmless
    // sounding command that shares a word with it.
    private val DESTRUCTIVE = listOf(
        "delete", "remove", "erase", "wipe", "clear", "uninstall",
        "unfavourite", "unfavorite", "hatao", "hata do", "mitao",
        "mita do", "khatam karo", "khatam kar do", "ڈیلیٹ", "حذف", "مٹاؤ", "ہٹاؤ",
    )

    // "don't play" / "mat chalao" must do nothing, not the
    // opposite of what was said.
    private val NEGATION = listOf(
        "don t", "dont", "do not", "never", "mat", "nahi", "na",
        "مت", "نہیں", "نہ",
    )

    private val FAVOURITE_WORDS = listOf(
        "favourites", "favorites", "favourite", "favorite",
        "pasandeeda", "pasandida", "پسندیدہ",
    )

    // Marking the playing track. Checked before section and
    // favourites navigation so "add this naat to favourites"
    // marks the track instead of opening a list.
    private val FAVOURITE_CURRENT = listOf(
        "favourite this", "favorite this", "favourite it",
        "favorite it", "add to favourite", "add to favourites",
        "add to favorite", "add to favorites", "like this",
        "pasandeeda karo", "pasandeeda karein",
        "pasandeeda kar do", "pasandeeda kar dein",
        "pasandeeda mein dalo", "pasandeeda mein shamil",
        "is ko pasandeeda", "ise pasandeeda", "isay pasandeeda",
        "پسندیدہ کرو", "پسندیدہ کریں",
        "پسندیدہ میں ڈالو", "پسندیدہ میں ڈالیں",
        "پسندیدہ میں شامل کریں",
    )

    // Auto-DJ (v4.45): checked before transport/play so
    // "auto dj chalao" starts the mix instead of a plain
    // Play, and before section navigation so "naat auto
    // dj" is a mix in Naat, not just opening the list.
    private val AUTO_DJ = listOf(
        "auto dj", "autodj", "auto dee jay",
        "آٹو ڈی جے", "آٹو ڈیجی",
    )

    // Wrong-content guards (v4.50 Core 8): phrases
    // whose words only LOOK like transport. "non stop
    // qawwali" is a kind of qawwali, not a stop order;
    // "band baja" is a wedding band, not "band karo".
    // The phrase is lifted out before PAUSE is read,
    // and what remains decides: a named section opens,
    // an explicit pause word outside the phrase still
    // pauses, anything else is refused — never a
    // guessed Play/Pause over the wrong content.
    private val CONTENT_PHRASES = listOf(
        "non stop", "nonstop", "band baja",
        "بینڈ باجا", "نان اسٹاپ",
    )

    // Named content / switches (v4.50 Core 8),
    // recognised BEFORE transport and Play, so
    // "podcast chalao" can never resume the library.
    private val PODCAST_WORDS = listOf(
        "podcast", "podcasts", "پوڈکاسٹ",
    )
    private val RADIO_WORDS = listOf(
        "radio", "fm radio", "live radio", "ریڈیو",
    )
    private val SHUFFLE_WORDS = listOf(
        "shuffle", "random", "شفل",
    )
    private val REPEAT_WORDS = listOf(
        "repeat", "dohrao", "dohrayein", "دہراؤ", "دہرائیں",
    )
    private val SLEEP_WORDS = listOf(
        "sleep", "sleep timer", "neend", "نیند",
    )

    // End-of-track sleep named without the word
    // sleep: "gana khatam honay par band karo".
    private val SLEEP_END_PHRASES = listOf(
        "end of track", "gana khatam", "track khatam",
        "song khatam", "گانا ختم", "ٹریک ختم",
    )

    private val SWITCH_OFF = listOf(
        "off", "band", "بند",
    )
    private val SWITCH_ON = listOf(
        "on", "chalao", "chalayein", "lagao", "lagayein",
        "shuru", "play", "چلاؤ", "چلائیں", "لگائیں",
    )

    // Spoken minute counts for the sleep timer.
    private val MINUTE_WORDS = mapOf(
        "five" to 5, "ten" to 10, "fifteen" to 15,
        "twenty" to 20, "thirty" to 30, "forty" to 40,
        "forty five" to 45, "sixty" to 60,
        "paanch" to 5, "das" to 10, "pandrah" to 15,
        "bees" to 20, "tees" to 30, "chalees" to 40,
        "paintalis" to 45, "saath" to 60, "sath" to 60,
        "پانچ" to 5, "دس" to 10, "پندرہ" to 15,
        "بیس" to 20, "تیس" to 30, "چالیس" to 40,
        "پینتالیس" to 45, "ساٹھ" to 60,
    )

    // Seek (v4.51 Core 9), read BEFORE transport so
    // "das second peeche" seeks instead of stepping
    // to the previous track. A bare "peeche" (no
    // second count, no seek word) never reaches here
    // and stays Previous, exactly as before.
    private val SECOND_WORDS = listOf(
        "second", "seconds", "sec", "sekand", "secondon",
        "سیکنڈ",
    )
    private val SEEK_BACK_WORDS = listOf(
        "peeche", "peechay", "pichay", "back", "rewind",
        "پیچھے",
    )
    private val SEEK_FORWARD_WORDS = listOf(
        "aage", "aagay", "agay", "forward", "آگے",
    )

    // Volume (v4.51 Core 9): a volume noun plus a
    // direction word, both required, so a title that
    // merely contains "tez" is never a volume order.
    private val VOLUME_NOUNS = listOf(
        "awaz", "awaaz", "volume", "sound", "آواز",
    )
    private val VOLUME_UP_WORDS = listOf(
        "tez", "barhao", "barha", "barhayein", "zyada",
        "ziada", "onchi", "unchi", "up", "increase",
        "louder", "تیز", "بڑھاؤ", "بڑھائیں", "زیادہ",
        "اونچی",
    )
    private val VOLUME_DOWN_WORDS = listOf(
        "kam", "ghatao", "ghata", "neeche", "down",
        "decrease", "lower", "کم", "گھٹاؤ", "نیچے",
    )

    // Named-play filler (v4.51 Core 7): words that
    // frame a request but are never part of the
    // title the driver named. Removing them leaves
    // the title tokens; nothing left means the bare
    // "chalao" / "gana chalao" plain Play of before.
    private val NAMED_FILLER = setOf(
        "gana", "song", "track", "this", "ye", "yeh",
        "woh", "wo", "wala", "wali", "ko", "ka", "ki",
        "ke", "mein", "me", "se", "par", "bhi", "ek",
        "karo", "karein", "kar", "do", "dein", "dijiye",
        "lagao", "lagayein", "sunao", "sunayein", "suna",
        "گانا", "یہ", "وہ", "والا", "والی", "کو", "کا",
        "کی", "کے", "میں", "سے", "پر", "بھی", "ایک",
        "کریں", "کر", "دیں", "دو", "لگاؤ", "سناؤ",
        "سنائیں",
    )

    private val NEXT = listOf(
        "next", "agla", "agli", "skip", "اگلا", "اگلی",
    )

    private val PREVIOUS = listOf(
        "previous", "pichla", "pichli", "peeche", "peechay",
        "back", "پچھلا", "پچھلی",
    )

    private val PAUSE = listOf(
        "pause", "stop", "roko", "rokein", "rok", "band",
        "ruk", "thahro",
        "thehro", "روکو", "روکیں", "بند", "رک",
    )

    private val PLAY = listOf(
        "play", "resume", "chalao", "chalayein", "chala",
        "bajao", "bajayein", "baja",
        "shuru", "start", "چلاؤ", "چلائیں",
        "بجاؤ", "بجائیں", "شروع",
    )

    // Section words. "songs" (plural) names the section; a bare
    // "song" / "gana" does not, so "play this song" stays Play.
    private val SECTION_WORDS: List<Pair<ContentCategory, List<String>>> =
        listOf(
            ContentCategory.QAWWALI to listOf(
                "qawwali", "qawali", "qawaali", "قوالی",
            ),
            ContentCategory.NAAT to listOf(
                "naat", "naats", "nasheed", "نعت",
            ),
            ContentCategory.SONGS to listOf(
                "songs", "gane", "ganay", "gano", "گانے",
            ),
        )

    fun parse(raw: String?): VoiceParseResult {
        val text = normalize(raw)
        if (text.isEmpty()) return VoiceParseResult.Unknown
        if (DESTRUCTIVE.any { hasPhrase(text, it) }) {
            return VoiceParseResult.Refused(VoiceRefusal.DESTRUCTIVE)
        }
        if (NEGATION.any { hasPhrase(text, it) }) {
            return VoiceParseResult.Refused(VoiceRefusal.NEGATED)
        }
        if (AUTO_DJ.any { hasPhrase(text, it) }) {
            val named = SECTION_WORDS.firstOrNull {
                (_, words) -> words.any { hasPhrase(text, it) }
            }?.first
            return command(VoiceCommand.StartAutoDj(named))
        }
        // Wrong-content phrases first (v4.50 Core 8):
        // the phrase is lifted out, the remainder
        // decides, and a bare remainder is refused
        // instead of guessed into Play or Pause.
        if (CONTENT_PHRASES.any { hasPhrase(text, it) }) {
            var remainder = " $text "
            for (phrase in CONTENT_PHRASES) {
                remainder = remainder.replace(
                    " $phrase ", " ",
                )
            }
            remainder = remainder.replace(
                Regex("\\s+"), " ",
            ).trim()
            val guardedSection = SECTION_WORDS
                .firstOrNull { (_, words) ->
                    words.any { hasPhrase(remainder, it) }
                }?.first
            return when {
                guardedSection != null &&
                    FAVOURITE_WORDS.any {
                        hasPhrase(remainder, it)
                    } -> command(
                    VoiceCommand.OpenSectionFavourites(
                        guardedSection,
                    ),
                )
                guardedSection != null -> command(
                    VoiceCommand.OpenSection(guardedSection),
                )
                NEXT.any { hasPhrase(remainder, it) } ->
                    command(VoiceCommand.Next)
                PREVIOUS.any { hasPhrase(remainder, it) } ->
                    command(VoiceCommand.Previous)
                PAUSE.any { hasPhrase(remainder, it) } ->
                    command(VoiceCommand.Pause)
                else -> VoiceParseResult.Refused(
                    VoiceRefusal.UNSUPPORTED,
                )
            }
        }
        // Named content / switches before transport
        // and Play (v4.50 Core 8): the named thing is
        // the command, never a library resume. An
        // explicit pause word with no play word still
        // pauses what is sounding ("podcast band
        // karo"); shuffle/repeat/sleep read their own
        // on/off words instead.
        val pauseIntent = PAUSE.any { hasPhrase(text, it) } &&
            PLAY.none { hasPhrase(text, it) }
        if (PODCAST_WORDS.any { hasPhrase(text, it) }) {
            return command(
                if (pauseIntent) {
                    VoiceCommand.Pause
                } else {
                    VoiceCommand.OpenPodcast
                },
            )
        }
        if (RADIO_WORDS.any { hasPhrase(text, it) }) {
            return command(
                if (pauseIntent) {
                    VoiceCommand.Pause
                } else {
                    VoiceCommand.OpenRadio
                },
            )
        }
        if (SHUFFLE_WORDS.any { hasPhrase(text, it) }) {
            return command(
                VoiceCommand.SetShuffle(
                    when {
                        SWITCH_OFF.any {
                            hasPhrase(text, it)
                        } -> false
                        SWITCH_ON.any {
                            hasPhrase(text, it)
                        } -> true
                        else -> null
                    },
                ),
            )
        }
        if (REPEAT_WORDS.any { hasPhrase(text, it) }) {
            return command(
                VoiceCommand.SetRepeat(
                    when {
                        SWITCH_OFF.any {
                            hasPhrase(text, it)
                        } -> VoiceRepeatMode.OFF
                        listOf(
                            "one", "single", "ek", "ایک",
                        ).any { hasPhrase(text, it) } ->
                            VoiceRepeatMode.ONE
                        listOf(
                            "all", "sab", "saray", "تمام",
                        ).any { hasPhrase(text, it) } ->
                            VoiceRepeatMode.ALL
                        SWITCH_ON.any {
                            hasPhrase(text, it)
                        } -> VoiceRepeatMode.ALL
                        else -> null
                    },
                ),
            )
        }
        val sleepEndPhrase = SLEEP_END_PHRASES.any {
            hasPhrase(text, it)
        }
        if (SLEEP_WORDS.any { hasPhrase(text, it) } ||
            (sleepEndPhrase && listOf(
                "band", "par", "honay", "hone",
                "بند", "پر", "ہونے",
            ).any { hasPhrase(text, it) })
        ) {
            val minutes = sleepMinutes(text)
            return when {
                sleepEndPhrase -> command(
                    VoiceCommand.SleepTimer(
                        endOfTrack = true,
                    ),
                )
                minutes != null && minutes in 1..1440 ->
                    command(
                        VoiceCommand.SleepTimer(
                            minutes = minutes,
                        ),
                    )
                minutes != null -> VoiceParseResult
                    .Refused(VoiceRefusal.UNSUPPORTED)
                SWITCH_OFF.any { hasPhrase(text, it) } ||
                    listOf("cancel", "khatam").any {
                        hasPhrase(text, it)
                    } -> command(
                    VoiceCommand.SleepTimer(cancel = true),
                )
                // No length named: refuse out loud
                // rather than guess a timer.
                else -> VoiceParseResult.Refused(
                    VoiceRefusal.UNSUPPORTED,
                )
            }
        }
        if (FAVOURITE_CURRENT.any { hasPhrase(text, it) }) {
            return command(VoiceCommand.FavouriteCurrent)
        }
        // "add this naat to favourites": the words between add
        // and favourites vary, so match the pair, not a phrase.
        if (hasPhrase(text, "add") &&
            FAVOURITE_WORDS.any { hasPhrase(text, it) }
        ) {
            return command(VoiceCommand.FavouriteCurrent)
        }
        // Seek / volume before transport (v4.51
        // Core 9): "das second peeche" must seek, not
        // step to the previous track, and "awaz tez
        // karo" must never be read as anything else.
        seekCommand(text)?.let { return it }
        volumeCommand(text)?.let { return it }
        // Transport before section: "next naat" / "agla gana"
        // steps the queue, it does not open a list. The queue is
        // already one section only, so stepping it cannot mix.
        if (NEXT.any { hasPhrase(text, it) }) {
            return command(VoiceCommand.Next)
        }
        if (PREVIOUS.any { hasPhrase(text, it) }) {
            return command(VoiceCommand.Previous)
        }
        if (PAUSE.any { hasPhrase(text, it) }) {
            return command(VoiceCommand.Pause)
        }
        val section = SECTION_WORDS.firstOrNull { (_, words) ->
            words.any { hasPhrase(text, it) }
        }?.first
        val wantsFavourites = FAVOURITE_WORDS.any {
            hasPhrase(text, it)
        }
        if (section != null && wantsFavourites) {
            return command(
                VoiceCommand.OpenSectionFavourites(section),
            )
        }
        if (wantsFavourites) {
            // A bare singular "favourite" marks the playing
            // track; the plural / "pasandeeda" opens the list.
            val bareSingular = text == "favourite" ||
                text == "favorite"
            return command(
                if (bareSingular) {
                    VoiceCommand.FavouriteCurrent
                } else {
                    VoiceCommand.OpenFavourites
                },
            )
        }
        // Named play (v4.51 Core 7): a play word plus
        // leftover title tokens is a request for THAT
        // track, never a plain resume. The section
        // word (when named) scopes the search and is
        // not part of the title; a bare section with
        // no title still just opens the section, and
        // a bare "chalao" / "gana chalao" is still
        // the plain Play of before.
        val namedQuery = namedTitleQuery(text)
        val wantsPlay = PLAY.any { hasPhrase(text, it) } ||
            listOf("lagao", "lagayein", "sunao", "sunayein")
                .any { hasPhrase(text, it) } ||
            listOf("لگاؤ", "سناؤ", "سنائیں")
                .any { hasPhrase(text, it) }
        if (wantsPlay && namedQuery.isNotEmpty()) {
            return command(
                VoiceCommand.PlayNamed(namedQuery, section),
            )
        }
        if (section != null) {
            return command(VoiceCommand.OpenSection(section))
        }
        if (PLAY.any { hasPhrase(text, it) }) {
            return command(VoiceCommand.Play)
        }
        return VoiceParseResult.Unknown
    }

    /**
     * The speech service returns several guesses for one
     * utterance. The first guess that means anything wins — and
     * a refusal wins over a later guess, so a destructive or
     * negated top guess is never "corrected" into an action.
     */
    fun parseAll(hypotheses: List<String?>): VoiceParseResult {
        for (hypothesis in hypotheses) {
            val result = parse(hypothesis)
            if (result != VoiceParseResult.Unknown) return result
        }
        return VoiceParseResult.Unknown
    }

    private fun command(command: VoiceCommand): VoiceParseResult =
        VoiceParseResult.Command(command)

    /**
     * Seek order in [text] (v4.51 Core 9), or null.
     * A second count with a direction ("das second
     * peeche", "10 seconds forward") seeks that
     * many seconds; an explicit seek / rewind / fast
     * forward with no count seeks ten. An out-of-
     * range count is refused instead of guessed.
     */
    private fun seekCommand(text: String): VoiceParseResult? {
        val back = SEEK_BACK_WORDS.any { hasPhrase(text, it) }
        val forward = SEEK_FORWARD_WORDS.any {
            hasPhrase(text, it)
        }
        if (back == forward) return null
        val hasSeconds = SECOND_WORDS.any {
            hasPhrase(text, it)
        }
        val explicit = hasPhrase(text, "seek") ||
            hasPhrase(text, "rewind") ||
            hasPhrase(text, "fast forward")
        if (!hasSeconds && !explicit) return null
        val seconds = sleepMinutes(text) ?: 10
        if (seconds !in 1..600) {
            return VoiceParseResult.Refused(
                VoiceRefusal.UNSUPPORTED,
            )
        }
        val delta = seconds * 1_000L
        return command(
            VoiceCommand.SeekBy(if (back) -delta else delta),
        )
    }

    /**
     * Volume order in [text] (v4.51 Core 9), or
     * null: a volume noun plus exactly one
     * direction. Both directions named is no order
     * at all, never a coin flip.
     */
    private fun volumeCommand(text: String): VoiceParseResult? {
        if (VOLUME_NOUNS.none { hasPhrase(text, it) }) {
            return null
        }
        val up = VOLUME_UP_WORDS.any { hasPhrase(text, it) }
        val down = VOLUME_DOWN_WORDS.any {
            hasPhrase(text, it)
        }
        if (up == down) return null
        return command(VoiceCommand.Volume(up))
    }

    /**
     * Title tokens left in [text] once play words,
     * section words and request filler are lifted
     * out (v4.51 Core 7). Empty means no track was
     * named: the bare transport / section reading
     * of before decides.
     */
    private fun namedTitleQuery(text: String): String {
        val drop = HashSet<String>()
        drop += PLAY
        drop += NAMED_FILLER
        for ((_, words) in SECTION_WORDS) drop += words
        return text.split(" ")
            .filter { it.isNotEmpty() && it !in drop }
            .joinToString(" ")
    }

    /**
     * Minute count named in a sleep utterance
     * (v4.50 Core 8): a digit token wins, else a
     * spoken number word. Null when no count is
     * named; the caller refuses instead of guessing.
     */
    private fun sleepMinutes(text: String): Int? {
        for (token in text.split(" ")) {
            token.toIntOrNull()?.let { return it }
        }
        return MINUTE_WORDS.entries
            .sortedByDescending { it.key.length }
            .firstOrNull { (word, _) ->
                hasPhrase(text, word)
            }?.value
    }

    /**
     * Lowercase, drop punctuation (Urdu script letters survive),
     * collapse spaces, and strip polite filler so "zara agla
     * gana chalao please" is just the command.
     */
    internal fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        // Urdu/Arabic digits fold to ASCII (v4.50
        // Core 8) so "sleep ۱۵ minute" reads its count.
        val folded = raw.map { ch ->
            when (ch) {
                in '۰'..'۹' -> '0' + (ch - '۰')
                in '٠'..'٩' -> '0' + (ch - '٠')
                else -> ch
            }
        }.joinToString("")
        var text = folded.lowercase()
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        for (filler in listOf("please", "zara", "bhai", "ok")) {
            text = text.removePrefix("$filler ")
                .removeSuffix(" $filler")
        }
        return text.trim()
    }

    /** Whole-phrase match, so "naat" never matches inside a word. */
    private fun hasPhrase(text: String, phrase: String): Boolean =
        " $text ".contains(" $phrase ")
}

/**
 * While the microphone listens, playing music is paused so the
 * speech service hears the driver, not the song. This decides
 * whether that ducked pause is undone afterwards: always, except
 * when the command itself was Pause. A command that was already
 * paused before listening stays paused (Play is the only command
 * that starts a paused queue, and it does so itself).
 */
object VoicePlaybackPolicy {

    fun shouldResumeDucked(
        result: VoiceParseResult?,
        wasPlayingBeforeListening: Boolean,
    ): Boolean {
        if (!wasPlayingBeforeListening) return false
        val command = (result as? VoiceParseResult.Command)?.command
        // Pause stays paused; opening Podcast/Radio
        // (v4.50 Core 8) must not resume the library
        // song underneath the screen the driver asked
        // for — that is the wrong content again.
        // A named play (v4.51 Core 7) starts the
        // named track itself on success; on a spoken
        // denial the ducked track must NOT resume
        // underneath, or the wrong track sounds
        // exactly as if the request had been obeyed.
        return command != VoiceCommand.Pause &&
            command != VoiceCommand.OpenPodcast &&
            command != VoiceCommand.OpenRadio &&
            command !is VoiceCommand.PlayNamed
    }
}

/**
 * Named-play resolution (v4.51 Core 7): the exact
 * library match behind "Dil Dil Pakistan chalao".
 *
 * A candidate must sit in one known section (unknown
 * rows are never candidates, so an unknown track can
 * never be dressed as Songs to satisfy a request),
 * must not be trashed, and its normalised title must
 * carry the spoken tokens exactly and contiguously —
 * a full-title equality beats a title that merely
 * contains the phrase. [scope] pins the search to
 * one section when the driver named it or a section
 * is already shown / playing; unscoped, the same
 * title in two sections is ambiguous and refused,
 * because picking one would play a section the
 * driver did not ask for. Exactly one match plays;
 * zero or many is a spoken denial. The queue the
 * caller builds from the found track stays inside
 * that track's own section, as every queue does.
 */
object VoiceNamedPlayPolicy {

    sealed interface Result {
        data class Found(val song: Song) : Result
        data object NotFound : Result
        data class Ambiguous(val count: Int) : Result
    }

    fun resolve(
        songs: List<Song>,
        query: String,
        scope: ContentCategory?,
    ): Result {
        val wanted = VoiceCommandParser.normalize(query)
            .split(" ").filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return Result.NotFound
        val candidates = songs.filter { song ->
            song.trashedAt == null &&
                ContentCategory.parseStrict(song.category)
                    ?.let { scope == null || it == scope }
                    ?: false
        }
        val full = candidates.filter { song ->
            titleTokens(song.title) == wanted
        }
        val matches = full.ifEmpty {
            candidates.filter { song ->
                containsContiguous(
                    titleTokens(song.title), wanted,
                )
            }
        }
        return when (matches.size) {
            0 -> Result.NotFound
            1 -> Result.Found(matches.single())
            else -> Result.Ambiguous(matches.size)
        }
    }

    private fun titleTokens(title: String): List<String> =
        VoiceCommandParser.normalize(title)
            .split(" ").filter { it.isNotEmpty() }

    private fun containsContiguous(
        title: List<String>,
        wanted: List<String>,
    ): Boolean {
        if (wanted.size > title.size) return false
        for (start in 0..title.size - wanted.size) {
            if (title.subList(start, start + wanted.size) ==
                wanted
            ) {
                return true
            }
        }
        return false
    }
}

/**
 * Volume-step truth (v4.51 Core 9): one spoken step
 * either moves the music stream or the phone is
 * already at its limit, and the feedback says
 * which. A stream with no usable range (max <= 0)
 * is at its limit both ways, never a fake step.
 */
object VolumeStepPolicy {

    enum class Outcome { STEPPED, AT_MAX, AT_MIN }

    fun decide(
        current: Int,
        max: Int,
        up: Boolean,
    ): Outcome = when {
        max <= 0 -> if (up) Outcome.AT_MAX else Outcome.AT_MIN
        up && current >= max -> Outcome.AT_MAX
        !up && current <= 0 -> Outcome.AT_MIN
        else -> Outcome.STEPPED
    }
}

package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.ui.LibrarySearchText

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
        /**
         * The utterance carried a negation word
         * (v4.52 Core 6): "koi nahi chalao" may be a
         * title that contains "nahi", or a plain
         * "do not play". The handler resolves an
         * exact-full title only; no exact title
         * means the negation stands and nothing
         * plays.
         */
        val negated: Boolean = false,
        /**
         * The command this utterance would have
         * been before the exact-title check
         * (v4.53 Core 10): "Next Level chalao"
         * carries the Next it would have hijacked
         * to, "Neend chalao" the sleep refusal.
         * The handler resolves [query] exact-only;
         * a unique exact title plays, an ambiguous
         * exact title is a denial with NO fallback,
         * and no exact title runs [fallback]
         * unchanged. Null for an ordinary named
         * play, whose denial stands as before.
         */
        val fallback: VoiceParseResult? = null,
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

    /**
     * Mute / unmute the music stream (v4.52
     * Core 8): "awaz band karo" mutes and remembers
     * the level it muted from; "awaz kholo"
     * restores that level. Muting never pauses
     * playback and never touches the library.
     */
    data class Mute(val muted: Boolean) : VoiceCommand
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

    // Bare favourite-command vocabulary (v4.53
    // Core 10): the English list name and its
    // framing words. Pasandeeda/پسندیدہ is
    // deliberately absent — it is also a title
    // word, so "Pasandeeda chalao" exact-checks
    // first and only then opens the list, while
    // "favourites chalao" stays the bare list.
    private val FAVOURITE_COMMAND_VOCAB = setOf(
        "favourites", "favorites", "favourite",
        "favorite", "add", "to", "like",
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

    // Timed band (v4.52 Core 8): "10 minute baad
    // band karo" / "ek ghanta baad band" is a sleep
    // timer, never an immediate Pause. The baad +
    // band phrase plus a minute / hour count is
    // required; a bare "band karo" stays Pause.
    private val MINUTE_UNITS = listOf(
        "minute", "minutes", "minat", "minit", "منٹ",
    )
    private val HOUR_UNITS = listOf(
        "ghanta", "ghante", "ghantay", "ghnata",
        "hour", "hours", "گھنٹہ", "گھنٹے",
    )
    private val BAAD_BAND_PHRASES = listOf(
        "baad band", "baad mein band",
        "بعد بند", "بعد میں بند",
    )
    private val HALF_WORDS = listOf(
        "aadha", "adha", "آدھا", "ادھا",
    )

    // Small spoken counts, only read immediately
    // before a unit ("do minute", "ek ghanta",
    // "teen second") so a stray "kar do" can never
    // become a count (v4.52 Core 8).
    private val SMALL_NUMBER_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3,
        "four" to 4, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9,
        "ek" to 1, "do" to 2, "teen" to 3,
        "chaar" to 4, "char" to 4, "chhe" to 6,
        "chhay" to 6, "saat" to 7, "aath" to 8,
        "nau" to 9,
        "ایک" to 1, "دو" to 2, "تین" to 3,
        "چار" to 4, "چھ" to 6, "سات" to 7,
        "آٹھ" to 8, "نو" to 9,
    )

    // Mute / unmute (v4.52 Core 8): a volume noun
    // plus a band / kholo word. "awaz band karo"
    // mutes (it used to read as Pause); "awaz
    // kholo" restores the remembered level.
    private val MUTE_WORDS = listOf(
        "band", "off", "mute", "بند",
    )
    private val UNMUTE_WORDS = listOf(
        "kholo", "khol", "kholain", "on", "unmute",
        "کھولو", "کھولیں",
    )

    // Named-play filler (v4.51 Core 7): words that
    // frame a request but are never part of the
    // title the driver named. Removing them leaves
    // the title tokens; nothing left means the bare
    // "chalao" / "gana chalao" plain Play of before.
    internal val NAMED_FILLER = setOf(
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
        // Bare پیچھے is Previous (v4.52 Core 8),
        // exactly like bare "peeche"; only a named
        // second / minute count makes it a seek.
        "پیچھے",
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
            // Negation only when it is not an exact
            // title (v4.52 Core 6): "koi nahi chalao"
            // carries title tokens beyond the
            // negation, so it goes to the handler as
            // a negated named play — an exact-full
            // title plays, anything else keeps the
            // negation refusal. "mat chalao" /
            // "nahi chalao" name no title and refuse
            // here, exactly as before. Destructive
            // above still wins over every title.
            val candidate = negatedNamedCandidate(text)
            return if (candidate != null) {
                command(candidate)
            } else {
                VoiceParseResult.Refused(
                    VoiceRefusal.NEGATED,
                )
            }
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
        // Timed band (v4.52 Core 8) before the
        // pause reading: "10 minute baad band
        // karo" sets the sleep timer instead of
        // pausing now. A bare "band karo" has no
        // baad phrase and stays Pause below.
        timedBandCommand(text)?.let { return it }
        // Mute / unmute (v4.52 Core 8) before the
        // pause reading too: "awaz band karo" is
        // a mute with a remembered level, and
        // "awaz kholo" restores it. With a play
        // word ("awaz band chalao") it is not a
        // mute order and reads as before.
        muteCommand(text)?.let { return it }
        // Explicit-unit orders first (v4.53
        // Core 10): a named second/minute seek or
        // a volume noun + direction is an order
        // with its unit spoken, never a title —
        // "das second peeche chalao" seeks even
        // though a play word rides along, and no
        // exact-title candidate is built for it.
        // Destructive and negation above still
        // win over everything here.
        seekCommand(text)?.let { return it }
        volumeCommand(text)?.let { return it }
        val pauseIntent = PAUSE.any { hasPhrase(text, it) } &&
            PLAY.none { hasPhrase(text, it) }
        if (PODCAST_WORDS.any { hasPhrase(text, it) }) {
            return hijackCandidate(
                text,
                command(
                    if (pauseIntent) {
                        VoiceCommand.Pause
                    } else {
                        VoiceCommand.OpenPodcast
                    },
                ),
                PODCAST_WORDS.toSet(),
            )
        }
        if (RADIO_WORDS.any { hasPhrase(text, it) }) {
            return hijackCandidate(
                text,
                command(
                    if (pauseIntent) {
                        VoiceCommand.Pause
                    } else {
                        VoiceCommand.OpenRadio
                    },
                ),
                // "Radio Ga Ga chalao" is a title
                // first; bare "radio chalao" and
                // "fm radio chalao" stay the radio.
                RADIO_WORDS.flatMap { it.split(" ") }
                    .toSet(),
            )
        }
        if (SHUFFLE_WORDS.any { hasPhrase(text, it) }) {
            return hijackCandidate(
                text,
                command(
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
                ),
                SHUFFLE_WORDS.toSet() + SWITCH_OFF +
                    SWITCH_ON,
            )
        }
        if (REPEAT_WORDS.any { hasPhrase(text, it) }) {
            return hijackCandidate(
                text,
                command(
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
                ),
                REPEAT_WORDS.toSet() + SWITCH_OFF +
                    SWITCH_ON + setOf(
                        "one", "single", "all", "sab",
                        "saray", "تمام",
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
            val minutes = sleepUnitMinutes(text)
                ?: sleepMinutes(text)
            return when {
                // An explicit cancel wins over any
                // stray count word ("sleep cancel
                // kar do" never sets a timer).
                hasPhrase(text, "cancel") -> command(
                    VoiceCommand.SleepTimer(cancel = true),
                )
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
                // rather than guess a timer — unless
                // a play word names a title first
                // (v4.53 Core 10): "Neend chalao" is
                // an exact-title candidate whose
                // fallback is this very refusal, so
                // no exact track still refuses and
                // never guesses a timer. A named
                // length / end / cancel above is an
                // explicit order and never becomes
                // a candidate. "sleep chalao" stays
                // the bare refusal: sleep is the
                // command noun, neend/نیند is also
                // a title word.
                else -> hijackCandidate(
                    text,
                    VoiceParseResult.Refused(
                        VoiceRefusal.UNSUPPORTED,
                    ),
                    setOf("sleep", "timer"),
                )
            }
        }
        if (FAVOURITE_CURRENT.any { hasPhrase(text, it) }) {
            return hijackCandidate(
                text,
                command(VoiceCommand.FavouriteCurrent),
                FAVOURITE_COMMAND_VOCAB,
            )
        }
        // "add this naat to favourites": the words between add
        // and favourites vary, so match the pair, not a phrase.
        if (hasPhrase(text, "add") &&
            FAVOURITE_WORDS.any { hasPhrase(text, it) }
        ) {
            return hijackCandidate(
                text,
                command(VoiceCommand.FavouriteCurrent),
                FAVOURITE_COMMAND_VOCAB,
            )
        }
        // Transport before section: "next naat" / "agla gana"
        // steps the queue, it does not open a list. The queue is
        // already one section only, so stepping it cannot mix.
        if (NEXT.any { hasPhrase(text, it) }) {
            // "Next Level chalao" exact-checks
            // first (v4.53 Core 10); "agla gana
            // chalao" names no title beyond the
            // command word and stays Next.
            return hijackCandidate(
                text,
                command(VoiceCommand.Next),
                NEXT.toSet(),
            )
        }
        if (PREVIOUS.any { hasPhrase(text, it) }) {
            return hijackCandidate(
                text,
                command(VoiceCommand.Previous),
                PREVIOUS.toSet(),
            )
        }
        if (PAUSE.any { hasPhrase(text, it) }) {
            // "Ruk Ja chalao" exact-checks first;
            // a bare "ruk" / "band karo" has no
            // play word and stays Pause.
            return hijackCandidate(
                text,
                command(VoiceCommand.Pause),
                PAUSE.toSet(),
            )
        }
        val section = SECTION_WORDS.firstOrNull { (_, words) ->
            words.any { hasPhrase(text, it) }
        }?.first
        val wantsFavourites = FAVOURITE_WORDS.any {
            hasPhrase(text, it)
        }
        if (section != null && wantsFavourites) {
            return hijackCandidate(
                text,
                command(
                    VoiceCommand.OpenSectionFavourites(
                        section,
                    ),
                ),
                FAVOURITE_COMMAND_VOCAB,
            )
        }
        if (wantsFavourites) {
            // A bare singular "favourite" marks the playing
            // track; the plural / "pasandeeda" opens the list.
            // With a play word, "Pasandeeda chalao"
            // exact-checks first (v4.53 Core 10).
            val bareSingular = text == "favourite" ||
                text == "favorite"
            return hijackCandidate(
                text,
                command(
                    if (bareSingular) {
                        VoiceCommand.FavouriteCurrent
                    } else {
                        VoiceCommand.OpenFavourites
                    },
                ),
                FAVOURITE_COMMAND_VOCAB,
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
        // The query carries the FULL title tokens
        // (v4.52 Core 6), filler included, so
        // "Dil Ka Rishta" / "Ek Villain" can match
        // exact-full first; whether a track was
        // named at all still reads the stripped
        // tokens, so "gana chalao" stays Play.
        val namedQuery = fullTitleQuery(text)
        if (wantsPlay(text) &&
            strippedTitleTokens(namedQuery).isNotEmpty()
        ) {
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
     * Exact-title candidate over a hijacked
     * command (v4.53 Core 10). A play word plus
     * title tokens beyond the command's own
     * vocabulary ("Next Level chalao", "Ruk Ja
     * chalao", "Radio Ga Ga chalao", "Neend
     * chalao", "Pasandeeda chalao") carries an
     * exact-only [VoiceCommand.PlayNamed] with
     * [original] as its fallback: unique exact
     * plays, ambiguous exact denies with no
     * fallback, no exact runs [original]
     * unchanged. No play word, or nothing beyond
     * the command vocabulary ("agla gana
     * chalao", "podcast chalao", "shuffle
     * chalao"), is the bare command exactly as
     * before. Destructive, negation and the
     * explicit-unit orders (seek / volume /
     * mute / timed / named-length sleep) return
     * before any branch that calls this, so they
     * never become candidates.
     */
    private fun hijackCandidate(
        text: String,
        original: VoiceParseResult,
        commandVocab: Set<String>,
    ): VoiceParseResult {
        if (!wantsPlay(text)) return original
        val query = fullTitleQuery(text)
        val stripped = strippedTitleTokens(query)
        if (stripped.isEmpty() ||
            stripped.all { it in commandVocab }
        ) {
            return original
        }
        return command(
            VoiceCommand.PlayNamed(
                query,
                sectionOf(text),
                fallback = original,
            ),
        )
    }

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
        val minuteCount = countBeforeUnit(text, MINUTE_UNITS)
        val hourCount = countBeforeUnit(text, HOUR_UNITS)
        val hasMinuteUnit = MINUTE_UNITS.any {
            hasPhrase(text, it)
        } || HOUR_UNITS.any { hasPhrase(text, it) }
        val explicit = hasPhrase(text, "seek") ||
            hasPhrase(text, "rewind") ||
            hasPhrase(text, "fast forward")
        if (!hasSeconds && !hasMinuteUnit && !explicit) {
            return null
        }
        // Minute seek (v4.52 Core 8): "ek minute
        // peeche" / "2 minute aage" seeks that many
        // minutes, clamped to the same ten-minute
        // ceiling a second count already had — a
        // huge spoken count lands at the clamp,
        // never past the track (the handler clamps
        // to the duration again). A bare minute
        // unit with no count seeks one minute.
        if (hasMinuteUnit) {
            val minutes = (minuteCount ?: 0) +
                (hourCount ?: 0) * 60
            val named = minuteCount != null ||
                hourCount != null
            if (named && minutes <= 0) {
                return VoiceParseResult.Refused(
                    VoiceRefusal.UNSUPPORTED,
                )
            }
            val secondPart = if (hasSeconds) {
                countBeforeUnit(text, SECOND_WORDS) ?: 0
            } else {
                0
            }
            val totalSeconds = (
                (if (named) minutes else 1) * 60 +
                    secondPart
                ).coerceAtMost(MAX_SEEK_SECONDS)
            val delta = totalSeconds * 1_000L
            return command(
                VoiceCommand.SeekBy(
                    if (back) -delta else delta,
                ),
            )
        }
        val seconds = countBeforeUnit(text, SECOND_WORDS)
            ?: text.split(" ")
                .firstNotNullOfOrNull { it.toIntOrNull() }
            ?: sleepMinutes(text) ?: 10
        if (seconds !in 1..MAX_SEEK_SECONDS) {
            return VoiceParseResult.Refused(
                VoiceRefusal.UNSUPPORTED,
            )
        }
        val delta = seconds * 1_000L
        return command(
            VoiceCommand.SeekBy(if (back) -delta else delta),
        )
    }

    /** Ten minutes: the seek ceiling, seconds or minutes. */
    private const val MAX_SEEK_SECONDS = 600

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

    /** A play word in [text], lagao / sunao included. */
    private fun wantsPlay(text: String): Boolean =
        PLAY.any { hasPhrase(text, it) } ||
            listOf("lagao", "lagayein", "sunao", "sunayein")
                .any { hasPhrase(text, it) } ||
            listOf("لگاؤ", "سناؤ", "سنائیں")
                .any { hasPhrase(text, it) }

    /** The section [text] names, or null. */
    private fun sectionOf(text: String): ContentCategory? =
        SECTION_WORDS.firstOrNull { (_, words) ->
            words.any { hasPhrase(text, it) }
        }?.first

    /**
     * Full title tokens in [text] (v4.52 Core 6):
     * play words and the named section word are
     * lifted out, request filler stays — "Dil Ka
     * Rishta" and "Ek Villain" keep their ka / ek
     * so the resolver can match exact-full first
     * and only then fall back to the stripped
     * reading.
     */
    private fun fullTitleQuery(text: String): String {
        val drop = HashSet<String>()
        drop += PLAY
        drop += listOf(
            "lagao", "lagayein", "sunao", "sunayein",
            "لگاؤ", "سناؤ", "سنائیں",
        )
        for ((_, words) in SECTION_WORDS) drop += words
        return text.split(" ")
            .filter { it.isNotEmpty() && it !in drop }
            .joinToString(" ")
    }

    /**
     * [query] with request filler lifted out: the
     * stripped reading of a named title, and the
     * test for whether a track was named at all.
     */
    internal fun strippedTitleTokens(
        query: String,
    ): List<String> = query.split(" ")
        .filter { it.isNotEmpty() && it !in NAMED_FILLER }

    /**
     * A negated utterance that may name an exact
     * title (v4.52 Core 6), or null when it is a
     * plain negation: a play word plus title
     * tokens beyond the negation and filler
     * ("koi nahi chalao"). The query keeps the
     * negation word, because it may be part of
     * the title itself.
     */
    private fun negatedNamedCandidate(
        text: String,
    ): VoiceCommand.PlayNamed? {
        if (!wantsPlay(text)) return null
        val query = fullTitleQuery(text)
        // Beyond the negation there must be a real
        // title token: command nouns alone
        // ("podcast mat chalao", "shuffle nahi
        // chalao") and the negation's own words
        // ("don't play") are a plain negation,
        // refused exactly as before.
        val notTitle = HashSet<String>()
        notTitle += NEGATION.flatMap { it.split(" ") }
        notTitle += listOf("don", "t")
        notTitle += PODCAST_WORDS
        notTitle += RADIO_WORDS
        notTitle += SHUFFLE_WORDS
        notTitle += REPEAT_WORDS
        notTitle += SLEEP_WORDS
        notTitle += FAVOURITE_WORDS
        notTitle += VOLUME_NOUNS
        notTitle += AUTO_DJ.flatMap { it.split(" ") }
        val beyond = strippedTitleTokens(query)
            .filter { it !in notTitle }
        if (beyond.isEmpty()) return null
        return VoiceCommand.PlayNamed(
            query, sectionOf(text), negated = true,
        )
    }

    /**
     * Count named immediately before a unit word
     * (v4.52 Core 8): "das minute", "2 ghante",
     * "forty five minute", "دس منٹ". Null when no
     * count sits before the unit — a count word
     * elsewhere in the sentence never counts.
     */
    private fun countBeforeUnit(
        text: String,
        units: List<String>,
    ): Int? {
        val tokens = text.split(" ")
            .filter { it.isNotEmpty() }
        val at = tokens.indexOfFirst { it in units }
        if (at <= 0) return null
        if (at >= 2) {
            val two = tokens[at - 2] + " " + tokens[at - 1]
            MINUTE_WORDS[two]?.let { return it }
        }
        val before = tokens[at - 1]
        return before.toIntOrNull()
            ?: MINUTE_WORDS[before]
            ?: SMALL_NUMBER_WORDS[before]
    }

    /** Minute total from a minute / hour unit, or null. */
    private fun sleepUnitMinutes(text: String): Int? {
        val minutes = countBeforeUnit(text, MINUTE_UNITS)
        val hours = countBeforeUnit(text, HOUR_UNITS)
        if (minutes == null && hours == null) return null
        return (minutes ?: 0) + (hours ?: 0) * 60
    }

    /**
     * Timed band (v4.52 Core 8): "N minute baad
     * band" / "N ghanta baad band" is a sleep
     * timer. Null when the baad + band phrase is
     * absent (a bare "band karo" stays Pause), or
     * when a play word names a title instead and
     * no unit was spoken. A baad + band phrase
     * with a unit but no readable count, or a
     * count outside the timer range, is refused
     * out loud — never an immediate pause the
     * driver did not ask for. End-of-track sleep
     * ("gana khatam honay ke baad band") keeps
     * its own reading below.
     */
    private fun timedBandCommand(
        text: String,
    ): VoiceParseResult? {
        if (BAAD_BAND_PHRASES.none { hasPhrase(text, it) }) {
            return null
        }
        if (SLEEP_END_PHRASES.any { hasPhrase(text, it) }) {
            return null
        }
        val hasUnit = MINUTE_UNITS.any {
            hasPhrase(text, it)
        } || HOUR_UNITS.any { hasPhrase(text, it) }
        if (!hasUnit) {
            return if (wantsPlay(text)) {
                null
            } else {
                VoiceParseResult.Refused(
                    VoiceRefusal.UNSUPPORTED,
                )
            }
        }
        // "aadha ghanta baad band" is thirty minutes.
        val tokens = text.split(" ")
            .filter { it.isNotEmpty() }
        val hourAt = tokens.indexOfFirst { it in HOUR_UNITS }
        val halfHour = hourAt > 0 &&
            tokens[hourAt - 1] in HALF_WORDS
        val minutes = if (halfHour) {
            30 + (countBeforeUnit(text, MINUTE_UNITS) ?: 0)
        } else {
            sleepUnitMinutes(text)
        }
        return if (minutes != null && minutes in 1..1440) {
            command(
                VoiceCommand.SleepTimer(minutes = minutes),
            )
        } else {
            VoiceParseResult.Refused(
                VoiceRefusal.UNSUPPORTED,
            )
        }
    }

    /**
     * Mute / unmute order in [text] (v4.52
     * Core 8), or null: a volume noun plus a
     * band / kholo word. A play word means it
     * is not a mute order ("awaz band chalao");
     * both directions at once is no order.
     */
    private fun muteCommand(
        text: String,
    ): VoiceParseResult? {
        if (VOLUME_NOUNS.none { hasPhrase(text, it) }) {
            return null
        }
        if (wantsPlay(text)) return null
        val mute = MUTE_WORDS.any { hasPhrase(text, it) }
        val unmute = UNMUTE_WORDS.any {
            hasPhrase(text, it)
        }
        if (mute == unmute) return null
        return command(VoiceCommand.Mute(mute))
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
        // A negated named candidate (v4.52 Core 6)
        // resumes: either the exact title started
        // (play is a no-op over it) or it was a
        // plain "do not play" and the ducked track
        // was never asked to stop.
        val namedDenial = command is
            VoiceCommand.PlayNamed && !command.negated
        return command != VoiceCommand.Pause &&
            command != VoiceCommand.OpenPodcast &&
            command != VoiceCommand.OpenRadio &&
            !namedDenial
    }

    /**
     * Ducked-resume truth after a named play
     * actually resolved (v4.53 Core 10). The
     * parse result alone cannot say whether the
     * exact title was found, ambiguous, or
     * absent with a fallback command behind it,
     * so the handler reports the outcome:
     * found starts its own track (no resume
     * over it), an ambiguous denial never
     * resumes the ducked track underneath, a
     * no-exact fallback resumes exactly as the
     * bare fallback command would have (Next
     * resumes, Pause / Podcast / Radio do
     * not), and a negated no-exact keeps the
     * v4.52 resume. [wasPlayingBeforeListening]
     * false never resumes, as above.
     */
    fun shouldResumeDuckedAfterNamed(
        found: Boolean,
        ambiguous: Boolean,
        fallback: VoiceParseResult?,
        negated: Boolean,
        wasPlayingBeforeListening: Boolean,
    ): Boolean = when {
        !wasPlayingBeforeListening -> false
        found -> false
        ambiguous -> false
        fallback != null -> shouldResumeDucked(
            fallback, wasPlayingBeforeListening = true,
        )
        negated -> true
        else -> false
    }
}

/**
 * Named-play resolution (v4.51 Core 7, v4.52
 * Core 6/7): the exact library match behind
 * "Dil Dil Pakistan chalao".
 *
 * A candidate must sit in one known section
 * (unknown rows are never candidates, so an
 * unknown track can never be dressed as Songs
 * to satisfy a request), must not be trashed,
 * and must match in exactly one stage, in this
 * order:
 *  1. exact-full — the whole title, filler
 *     included ("Dil Ka Rishta", "Ek Villain",
 *     a title carrying "nahi");
 *  2. the full phrase contained contiguously
 *     in a longer title;
 *  3. the stripped reading (filler lifted),
 *     exact then contained;
 *  4. cross-script alias of the full, then the
 *     stripped, reading — token-exact through
 *     [LibrarySearchText] ("dil" finds دل, never
 *     Dilbar), with the voice function words
 *     (ka / ek / nahi and kin) paired locally.
 * The first stage with any match decides:
 * exactly one plays, more than one is an
 * ambiguous denial — a later, looser stage
 * never rescues an ambiguous exact one.
 * [scope] pins the search to one section (see
 * [scopeFor]); unscoped, the same title in two
 * sections is ambiguous and refused, because
 * picking one would play a section the driver
 * did not ask for. The queue the caller builds
 * from the found track stays inside that
 * track's own section, as every queue does.
 */
object VoiceNamedPlayPolicy {

    sealed interface Result {
        data class Found(val song: Song) : Result
        data object NotFound : Result
        data class Ambiguous(val count: Int) : Result
    }

    /**
     * Section scope for a named play (v4.52
     * Core 7): the section the driver named wins,
     * then the section already shown, then the
     * playing track's strict section. An unknown
     * playing category scopes nothing — it is
     * never read as Songs.
     */
    fun scopeFor(
        named: ContentCategory?,
        shown: ContentCategory?,
        playingCategory: String?,
    ): ContentCategory? = named ?: shown
        ?: ContentCategory.parseStrict(playingCategory)

    /**
     * Resolve [query] inside [scope]. With
     * [exactOnly] (a negated candidate, v4.52
     * Core 6) only an exact-full title — plain
     * or cross-script — may play; contained and
     * stripped readings never turn a "do not
     * play" into playback.
     */
    fun resolve(
        songs: List<Song>,
        query: String,
        scope: ContentCategory?,
        exactOnly: Boolean = false,
    ): Result {
        val wanted = LibrarySearchText.tokens(query)
        if (wanted.isEmpty()) return Result.NotFound
        val candidates = songs.filter { song ->
            song.trashedAt == null &&
                ContentCategory.parseStrict(song.category)
                    ?.let { scope == null || it == scope }
                    ?: false
        }
        val titled = candidates.map { song ->
            song to LibrarySearchText.tokens(song.title)
        }
        val stripped = VoiceCommandParser
            .strippedTitleTokens(wanted.joinToString(" "))
        val stages: List<List<Song>> = if (exactOnly) {
            listOf(
                titled.filter { (_, title) ->
                    title == wanted
                }.map { it.first },
                titled.filter { (_, title) ->
                    aliasEquals(title, wanted)
                }.map { it.first },
            )
        } else {
            listOf(
                titled.filter { (_, title) ->
                    title == wanted
                }.map { it.first },
                titled.filter { (_, title) ->
                    containsContiguous(title, wanted)
                }.map { it.first },
                titled.filter { (_, title) ->
                    stripped.isNotEmpty() &&
                        title == stripped
                }.map { it.first },
                titled.filter { (_, title) ->
                    stripped.isNotEmpty() &&
                        containsContiguous(title, stripped)
                }.map { it.first },
                titled.filter { (_, title) ->
                    aliasEquals(title, wanted)
                }.map { it.first },
                titled.filter { (_, title) ->
                    aliasContains(title, wanted)
                }.map { it.first },
                titled.filter { (_, title) ->
                    stripped.isNotEmpty() &&
                        aliasEquals(title, stripped)
                }.map { it.first },
                titled.filter { (_, title) ->
                    stripped.isNotEmpty() &&
                        aliasContains(title, stripped)
                }.map { it.first },
            )
        }
        val matches = stages.firstOrNull {
            it.isNotEmpty()
        }.orEmpty()
        return when (matches.size) {
            0 -> Result.NotFound
            1 -> Result.Found(matches.single())
            else -> Result.Ambiguous(matches.size)
        }
    }

    // Voice words paired across scripts (v4.52
    // Core 6): the shared alias map does not
    // carry ka / ek / nahi (or rishta / villain /
    // pakistan), and widening it would move
    // search and tombstone keys, so the pairing
    // lives here, token-exact, over
    // LibrarySearchText-folded tokens (کے folds
    // to کی, سے to سی, کوئی to کویی).
    private val FUNCTION_ALIASES = mapOf(
        "ka" to setOf("کا"),
        "ki" to setOf("کی"),
        "ke" to setOf("کی"),
        "ek" to setOf("ایک"),
        "nahi" to setOf("نہیں", "نہی"),
        "mein" to setOf("میں"),
        "se" to setOf("سی"),
        "par" to setOf("پر"),
        "wala" to setOf("والا"),
        "wali" to setOf("والی"),
        "ye" to setOf("یہ"),
        "yeh" to setOf("یہ"),
        "woh" to setOf("وہ"),
        "wo" to setOf("وہ"),
        "bhi" to setOf("بھی"),
        "ko" to setOf("کو"),
        "koi" to setOf("کوئی", "کویی"),
        "rishta" to setOf("رشتہ"),
        "villain" to setOf("ولن", "ویلن"),
        "pakistan" to setOf("پاکستان"),
    )

    private fun tokenAliases(token: String): Set<String> =
        LibrarySearchText.expandToken(token) +
            FUNCTION_ALIASES[token].orEmpty() +
            FUNCTION_ALIASES.entries
                .filter { token in it.value }
                .map { it.key }

    /** Token-exact cross-script equality, same length. */
    private fun aliasEquals(
        title: List<String>,
        wanted: List<String>,
    ): Boolean = title.size == wanted.size &&
        title.indices.all { index ->
            title[index] == wanted[index] ||
                title[index] in tokenAliases(wanted[index])
        }

    /** Alias reading contained contiguously in [title]. */
    private fun aliasContains(
        title: List<String>,
        wanted: List<String>,
    ): Boolean {
        if (wanted.isEmpty() || wanted.size > title.size) {
            return false
        }
        for (start in 0..title.size - wanted.size) {
            if (aliasEquals(
                    title.subList(start, start + wanted.size),
                    wanted,
                )
            ) {
                return true
            }
        }
        return false
    }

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

/**
 * Mute / restore truth (v4.52 Core 8): muting
 * remembers the level it muted from, unmuting
 * restores exactly that level (or a plainly
 * audible half when nothing was remembered,
 * e.g. the phone buttons muted first). Already
 * muted / already on is said out loud, and a
 * remembered level is never overwritten by a
 * second mute at zero.
 */
object MutePolicy {

    enum class Outcome {
        MUTED, ALREADY_MUTED, RESTORED,
        ALREADY_ON, UNAVAILABLE,
    }

    data class Decision(
        val outcome: Outcome,
        /** Level to set, or null to leave it. */
        val targetVolume: Int? = null,
        /** Level to remember, or null to keep. */
        val saveVolume: Int? = null,
        /** Forget the remembered level. */
        val clearSaved: Boolean = false,
    )

    fun decide(
        current: Int,
        max: Int,
        saved: Int?,
        muted: Boolean,
    ): Decision = when {
        max <= 0 -> Decision(Outcome.UNAVAILABLE)
        muted && current <= 0 ->
            Decision(Outcome.ALREADY_MUTED)
        muted -> Decision(
            Outcome.MUTED,
            targetVolume = 0,
            saveVolume = current,
        )
        current > 0 -> Decision(
            Outcome.ALREADY_ON,
            clearSaved = true,
        )
        else -> Decision(
            Outcome.RESTORED,
            targetVolume = saved
                ?.takeIf { it in 1..max }
                ?: (max / 2).coerceAtLeast(1),
            clearSaved = true,
        )
    }
}

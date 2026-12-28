package com.offerpk.musicdownloader.data

/**
 * Default 100 (v3.67): a built-in *list* of 100 songs, metadata
 * only. No audio, artwork or lyrics are bundled in the APK — the
 * songs are copyright works, and 100 tracks would also make the
 * update huge. The list itself is in the app so it shows offline;
 * a song only arrives on the phone when the user taps Preview or
 * Download, through the existing search/download paths, into the
 * Songs category. The UI says this plainly; nothing here claims
 * the songs are already saved.
 *
 * Every entry carries an exact search query instead of a video id:
 * a guessed id could download the wrong song, so no id is invented
 * here. On tap, the query runs through the existing search engine
 * and [Default100Policy.pickBestMatch] only accepts a result whose
 * title and artist both match this entry — otherwise nothing is
 * previewed or downloaded on a guess.
 *
 * Groups (Chief's order): Sidhu Moose Wala 30, Gurinder Gill 20,
 * latest Urdu/Pakistani 25, latest Indian 25. All entries are
 * category Songs; Naat/Qawwali never enter this list, so the
 * sections cannot mix. "Latest" is pinned to [CATALOG_VERSION] so
 * an old list is never passed off as new. A year is written only
 * where it is certain; otherwise it stays null rather than guessed.
 */
enum class Default100Group {
    SIDHU_MOOSE_WALA,
    GURINDER_GILL,
    URDU_PAKISTANI,
    INDIAN,
}

data class Default100Entry(
    /** Stable slug; hidden-entry storage and backup key on this. */
    val id: String,
    val title: String,
    val artist: String,
    val group: Default100Group,
    val language: String,
    /** Release year, only where certain; null = not stated. */
    val year: Int? = null,
    /** Exact query for the existing search engine. */
    val searchQuery: String,
    /**
     * Verified official video id, or null. Null for the whole
     * v3.67 catalog on purpose: the query is the safe route and a
     * guessed id is never written here.
     */
    val videoId: String? = null,
    /** Always Songs — this list never crosses sections. */
    val category: ContentCategory = ContentCategory.SONGS,
)

/** One search result, reduced to what match-picking needs. */
data class Default100Candidate(
    val videoId: String,
    val title: String,
    val artist: String,
    /** Seconds; 0/negative = unknown (v3.80 duration gate). */
    val durationSec: Long = 0L,
)

object Default100Catalog {

    /** When the "latest" groups were picked; shown in the UI note. */
    const val CATALOG_VERSION = "2026-12"

    private fun slug(title: String, artist: String): String =
        (title + "-" + artist).lowercase()
            .replace("&", " and ")
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')

    private fun entry(
        group: Default100Group,
        language: String,
        title: String,
        artist: String,
        year: Int? = null,
    ): Default100Entry = Default100Entry(
        id = slug(title, artist),
        title = title,
        artist = artist,
        group = group,
        language = language,
        year = year,
        searchQuery = "$title $artist official",
    )

    private fun sidhu(
        title: String,
        artist: String = "Sidhu Moose Wala",
        year: Int? = null,
    ) = entry(
        Default100Group.SIDHU_MOOSE_WALA, "Punjabi", title, artist, year,
    )

    private fun gurinder(
        title: String,
        artist: String,
        year: Int? = null,
    ) = entry(
        Default100Group.GURINDER_GILL, "Punjabi", title, artist, year,
    )

    private fun urdu(
        title: String,
        artist: String,
        year: Int? = null,
    ) = entry(
        Default100Group.URDU_PAKISTANI, "Urdu", title, artist, year,
    )

    private fun indian(
        title: String,
        artist: String,
        language: String = "Hindi",
        year: Int? = null,
    ) = entry(Default100Group.INDIAN, language, title, artist, year)

    val entries: List<Default100Entry> = listOf(
        // ---- Sidhu Moose Wala (30) ----
        sidhu("So High", year = 2017),
        sidhu("Issa Jatt"),
        sidhu("Just Listen"),
        sidhu("Dark Love", year = 2018),
        sidhu("Dollar"),
        sidhu("Jatt Da Muqabala"),
        sidhu("Tochan"),
        sidhu("Famous"),
        sidhu("Legend", year = 2019),
        sidhu(
            "Sohne Lagde",
            artist = "Sidhu Moose Wala, The PropheC",
            year = 2019,
        ),
        sidhu(
            "Dhakka",
            artist = "Sidhu Moose Wala, Afsana Khan",
            year = 2019,
        ),
        sidhu("East Side Flow", year = 2019),
        sidhu(
            "Same Beef",
            artist = "Bohemia, Sidhu Moose Wala",
            year = 2019,
        ),
        sidhu(
            "Old Skool",
            artist = "Prem Dhillon, Sidhu Moose Wala",
            year = 2020,
        ),
        sidhu(
            "Bambiha Bole",
            artist = "Amrit Maan, Sidhu Moose Wala",
            year = 2020,
        ),
        sidhu("Tibeyan Da Putt", year = 2020),
        sidhu("Sanju", year = 2020),
        sidhu("GOAT", year = 2021),
        sidhu("295", year = 2021),
        sidhu("Calaboose", year = 2021),
        sidhu("Signed To God", year = 2021),
        sidhu("US", year = 2021),
        sidhu("Me and My Girlfriend"),
        sidhu("Dear Mama"),
        sidhu("The Last Ride", year = 2022),
        sidhu(
            "Levels",
            artist = "Sidhu Moose Wala, Sunny Malton",
            year = 2022,
        ),
        sidhu("Never Fold", year = 2022),
        sidhu("SYL", year = 2022),
        sidhu("Vaar", year = 2022),
        sidhu(
            "Mera Na",
            artist = "Sidhu Moose Wala, Burna Boy, Steel Banglez",
            year = 2023,
        ),

        // ---- Gurinder Gill (20) ----
        gurinder(
            "Brown Munde",
            "AP Dhillon, Gurinder Gill, Shinda Kahlon, Gminxr",
            year = 2020,
        ),
        gurinder(
            "Excuses",
            "AP Dhillon, Gurinder Gill, Intense",
            year = 2020,
        ),
        gurinder(
            "Insane",
            "AP Dhillon, Gurinder Gill, Shinda Kahlon, Gminxr",
            year = 2021,
        ),
        gurinder(
            "Majhail",
            "AP Dhillon, Gurinder Gill, Manni Sandhu",
            year = 2020,
        ),
        gurinder(
            "Saada Pyaar",
            "AP Dhillon, Gurinder Gill",
            year = 2020,
        ),
        gurinder(
            "Foreigns",
            "AP Dhillon, Gurinder Gill",
            year = 2020,
        ),
        gurinder(
            "Faraar",
            "Gurinder Gill, Shinda Kahlon, AP Dhillon",
            year = 2019,
        ),
        gurinder("Feels", "AP Dhillon, Gurinder Gill", year = 2020),
        gurinder("Most Wanted", "Gurinder Gill"),
        gurinder("Don't Test", "Gurinder Gill"),
        gurinder("Free Smoke", "AP Dhillon, Gurinder Gill"),
        gurinder(
            "Droptop",
            "AP Dhillon, Gurinder Gill",
            year = 2020,
        ),
        gurinder(
            "Fate",
            "AP Dhillon, Gurinder Gill, Shinda Kahlon",
            year = 2020,
        ),
        gurinder(
            "Drip",
            "AP Dhillon, Gurinder Gill, Money Musik, Duvy",
            year = 2020,
        ),
        gurinder(
            "Takeover",
            "AP Dhillon, Gurinder Gill, Money Musik, AR Paisley",
            year = 2020,
        ),
        gurinder(
            "Chances",
            "AP Dhillon, Gurinder Gill, Money Musik",
            year = 2020,
        ),
        gurinder(
            "Goat",
            "AP Dhillon, Gurinder Gill, Money Musik",
            year = 2020,
        ),
        gurinder(
            "Desires",
            "AP Dhillon, Gurinder Gill",
            year = 2021,
        ),
        gurinder(
            "Tere Te",
            "AP Dhillon, Gurinder Gill",
            year = 2021,
        ),
        gurinder("Wake Up", "Gurinder Gill", year = 2023),

        // ---- Latest Urdu / Pakistani (25) ----
        urdu("Jhol", "Maanu, Annural Khalid", year = 2024),
        urdu("Pal Pal", "Afusic, AliSoomroMusic", year = 2025),
        urdu(
            "Maand",
            "Bayaan, Hasan Raheem, Rovalio",
            year = 2024,
        ),
        urdu("Departure Lane", "Talha Anjum, Umair"),
        urdu("Wishes", "Hasan Raheem, Umair, Talwiinder"),
        urdu("Heer", "Ali and Shjr, Haider Ali"),
        urdu("Nahin Milta", "Bayaan"),
        urdu("Bikhra", "Abdul Hannan, Rovalio"),
        urdu("OBVIOUS", "Umair, Hasan Raheem"),
        urdu(
            "Ishq",
            "Faheem Abdullah, Rauhan Malik, Amir Ameer",
        ),
        urdu("Baat", "Asim Azhar, Qirat Haider"),
        urdu("Ranjheya Ve", "Zain Zohaib"),
        urdu("Coffee", "Maanu", year = 2025),
        urdu("Thikaana", "Maanu", year = 2025),
        urdu(
            "Naazni",
            "Aashir Wajahat, Annural Khalid, Abdullah Siddiqui",
            year = 2025,
        ),
        urdu("Raina", "Meesha Shafi", year = 2025),
        urdu("Khilnay Ko", "Meesha Shafi", year = 2025),
        urdu("30 Shooter", "Talha Anjum", year = 2025),
        urdu(
            "Dawgs",
            "Talha Yunus, Talha Anjum",
            year = 2025,
        ),
        urdu("Chan Mahiya", "Abdullah Maharvi", year = 2025),
        urdu("Love Lost", "Talha Anjum, Umair"),
        urdu("BTDT", "Bilal Saeed, Talha Anjum"),
        urdu("Regrets", "Jevin Gill, Talha Anjum, Umair"),
        urdu("Smile", "Talha Anjum, Umair"),
        urdu(
            "Since Tum",
            "JANI, Talha Anjum, superdupersultan",
        ),

        // ---- Latest Indian (25) ----
        indian("Saiyaara", "Faheem Abdullah", year = 2025),
        indian("Barbaad", "Jubin Nautiyal", year = 2025),
        indian("Dhun", "Arijit Singh", year = 2025),
        indian("Humsafar", "Sachet-Parampara", year = 2025),
        indian(
            "Tum Ho Toh",
            "Vishal Mishra, Hansika Pareek",
            year = 2025,
        ),
        indian(
            "Finding Her",
            "Kushagra, Bharath, Saaheal",
            year = 2025,
        ),
        indian(
            "Afsos",
            "Anuv Jain, AP Dhillon",
            year = 2025,
        ),
        indian("Jo Tum Mere Ho", "Anuv Jain", year = 2024),
        indian(
            "Tauba Tauba",
            "Karan Aujla",
            language = "Punjabi",
            year = 2024,
        ),
        indian(
            "Winning Speech",
            "Karan Aujla",
            language = "Punjabi",
            year = 2024,
        ),
        indian(
            "Wavy",
            "Karan Aujla",
            language = "Punjabi",
            year = 2024,
        ),
        indian(
            "Millionaire",
            "Yo Yo Honey Singh",
            language = "Hindi/Punjabi",
            year = 2024,
        ),
        indian(
            "Payal",
            "Yo Yo Honey Singh, Nora Fatehi",
            language = "Hindi/Punjabi",
            year = 2024,
        ),
        indian(
            "Aaj Ki Raat",
            "Madhubanti Bagchi, Divya Kumar",
            year = 2024,
        ),
        indian(
            "Aayi Nai",
            "Pawan Singh, Simran Choudhary",
            year = 2024,
        ),
        indian("Sajni", "Arijit Singh", year = 2024),
        indian(
            "Naina",
            "Diljit Dosanjh, Badshah",
            language = "Hindi/Punjabi",
            year = 2024,
        ),
        indian(
            "Soulmate",
            "Badshah, Arijit Singh",
            year = 2024,
        ),
        indian(
            "Old Money",
            "AP Dhillon",
            language = "Punjabi",
            year = 2024,
        ),
        indian(
            "Dil Nu",
            "AP Dhillon, Shinda Kahlon",
            language = "Punjabi",
            year = 2024,
        ),
        indian(
            "Bora Bora",
            "AP Dhillon, Ayra Starr",
            language = "Punjabi",
            year = 2024,
        ),
        indian(
            "Aavan Jaavan",
            "Arijit Singh, Nikhita Gandhi",
            year = 2025,
        ),
        indian("Uyi Amma", "Madhubanti Bagchi", year = 2025),
        indian(
            "With You",
            "AP Dhillon",
            language = "Punjabi",
            year = 2023,
        ),
        indian(
            "Hass Hass",
            "Diljit Dosanjh, Sia",
            language = "Punjabi",
            year = 2023,
        ),
    )

    private val byId: Map<String, Default100Entry> =
        entries.associateBy { it.id }

    fun entry(id: String): Default100Entry? = byId[id]

    /** 1-based number inside the list, stable across hides. */
    fun numberOf(entry: Default100Entry): Int =
        entries.indexOfFirst { it.id == entry.id } + 1

    fun countIn(group: Default100Group): Int =
        entries.count { it.group == group }
}

/**
 * Pure rules for the Default 100 list: hiding entries, searching,
 * recognising a song already in the Library, and picking the one
 * search result that is certainly this entry. Hiding only ever
 * hides the list entry — it never deletes, moves or edits a
 * downloaded file or library row.
 */
object Default100Policy {

    // ---- Hidden entries (SettingsStore + backup) ----------------

    /**
     * Encodes hidden ids in catalog order, so the same set always
     * encodes to the same string (backup change-counting compares
     * strings; order noise would look like a change).
     */
    fun encodeHidden(hiddenIds: Set<String>): String =
        Default100Catalog.entries
            .filter { it.id in hiddenIds }
            .joinToString(",") { it.id }

    /**
     * Decodes a stored/backup value. Unknown ids (a newer catalog,
     * a hand-edited backup) are dropped, duplicates collapse, and
     * anything unreadable simply means "nothing hidden" — a bad
     * value can never hide the whole list or break restore.
     */
    fun decodeHidden(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        val known = Default100Catalog.entries.map { it.id }.toSet()
        return raw.split(',')
            .map { it.trim() }
            .filter { it in known }
            .toSet()
    }

    /** Hide one entry. Unknown ids change nothing. */
    fun hide(hiddenIds: Set<String>, id: String): Set<String> =
        if (Default100Catalog.entry(id) == null) {
            hiddenIds
        } else {
            hiddenIds + id
        }

    /** Undo one hide. */
    fun unhide(hiddenIds: Set<String>, id: String): Set<String> =
        hiddenIds - id

    /** "Bring the Default list back": every entry shows again. */
    fun reset(): Set<String> = emptySet()

    // ---- Browsing ------------------------------------------------

    fun visible(
        hiddenIds: Set<String>,
        group: Default100Group? = null,
        query: String = "",
    ): List<Default100Entry> {
        // v4.23: same Urdu folding/aliases as Library —
        // Arabic-keyboard ي/ك and دل/Dil both find it.
        return Default100Catalog.entries.filter { entry ->
            entry.id !in hiddenIds &&
                (group == null || entry.group == group) &&
                com.offerpk.musicdownloader.ui.LibrarySearchText
                    .matchesText(
                        "${entry.title} ${entry.artist} " +
                            entry.language,
                        query,
                    )
        }
    }

    /** Placeholder initials (no bundled artwork, works offline). */
    fun initials(entry: Default100Entry): String =
        entry.artist.split(' ', ',', '-')
            .mapNotNull { it.firstOrNull { c -> c.isLetter() } }
            .take(2)
            .joinToString("") { it.uppercaseChar().toString() }
            .ifEmpty { "♪" }

    // ---- Already in the Library? ---------------------------------

    private val STOP_TOKENS = setOf(
        "official", "video", "audio", "full", "song", "songs",
        "hd", "4k", "lyrical", "lyrics", "feat", "ft",
        "featuring", "the", "and", "x", "music", "new",
        "punjabi", "hindi", "urdu",
    )

    internal fun tokens(text: String): Set<String> =
        text.lowercase()
            .replace("&", " and ")
            .replace(Regex("[^a-z0-9]+"), " ")
            .split(' ')
            .filter { it.isNotEmpty() }
            .toSet()

    private fun titleTokens(entry: Default100Entry): Set<String> =
        tokens(entry.title) - STOP_TOKENS

    private fun artistTokens(entry: Default100Entry): Set<String> =
        (tokens(entry.artist) - STOP_TOKENS)
            .filter { it.length >= 3 || it.any { c -> c.isDigit() } }
            .toSet()

    /**
     * The library song that already is this entry, or null. Only
     * Songs-section rows count (a Naat/Qawwali row can never claim
     * a Default entry), trashed rows do not count, and both the
     * full title and at least one artist word must match — so
     * Gurinder Gill's "Goat" is never claimed by Sidhu's "GOAT".
     * This only drives the "in Library" badge, Play button and
     * duplicate-download block; it never edits the row.
     */
    fun libraryMatch(
        entry: Default100Entry,
        songs: List<Song>,
    ): Song? {
        val wantedTitle = titleTokens(entry)
        val wantedArtist = artistTokens(entry)
        if (wantedTitle.isEmpty()) return null
        return songs
            .filter {
                it.category == ContentCategory.SONGS.name &&
                    it.trashedAt == null
            }
            .mapNotNull { song ->
                val exactId = entry.videoId != null &&
                    song.videoId == entry.videoId
                val songTitle = tokens(song.title)
                val songAll = songTitle + tokens(song.uploader)
                val titleOk = wantedTitle.all { it in songTitle }
                val artistHits =
                    wantedArtist.count { it in songAll }
                // v3.80: a known teaser/compilation length
                // never claims the entry; exact id still does.
                val durationOk = song.durationSec <= 0L ||
                    song.durationSec in 60L..600L
                when {
                    exactId -> song to 1000
                    titleOk && artistHits > 0 && durationOk ->
                        song to artistHits
                    else -> null
                }
            }
            .maxWithOrNull(
                compareBy<Pair<Song, Int>> { it.second }
                    .thenBy { it.first.dateAdded },
            )
            ?.first
    }

    // ---- Picking the search result to preview/download -----------

    /** Versions that are not the song itself; never auto-picked. */
    private val REJECT_PHRASES = listOf(
        "karaoke", "instrumental", "ringtone", "reaction",
        "tutorial", "slowed", "reverb", "mashup", "nightcore",
        "sped up", "8d audio", "bass boosted", "cover version",
        "cover song", "whatsapp status", "status video",
        "remix", "lofi", "lo fi",
    )

    /**
     * The one result that is certainly this entry, or null when no
     * result is certain — the caller then downloads nothing and
     * tells the user plainly instead of guessing. Certain means:
     * every title word is in the result title, at least one artist
     * word is in the result title/channel, and it is not a cover,
     * remix, slowed or similar other version. Official/audio/video
     * wording and a channel matching the artist rank higher.
     */
    fun pickBestMatch(
        entry: Default100Entry,
        candidates: List<Default100Candidate>,
    ): Default100Candidate? {
        val wantedTitle = titleTokens(entry)
        val wantedArtist = artistTokens(entry)
        if (wantedTitle.isEmpty() || candidates.isEmpty()) {
            return null
        }
        return candidates
            .mapNotNull { candidate ->
                val titleLower = candidate.title.lowercase()
                if (REJECT_PHRASES.any { it in titleLower }) {
                    return@mapNotNull null
                }
                val candTitle = tokens(candidate.title)
                val candAll = candTitle + tokens(candidate.artist)
                if (!wantedTitle.all { it in candTitle }) {
                    return@mapNotNull null
                }
                val artistHits =
                    wantedArtist.count { it in candAll }
                if (artistHits == 0) return@mapNotNull null
                // v3.80 duration gate: known teaser (<60s) or
                // jukebox (>600s) is never the song itself.
                // Unknown length stays eligible but ranks
                // below a known song-length result.
                if (candidate.durationSec > 0L &&
                    candidate.durationSec !in 60L..600L
                ) {
                    return@mapNotNull null
                }
                var score = artistHits * 10
                if (candidate.durationSec in 60L..600L) {
                    score += 6
                }
                if ("official" in candTitle) score += 5
                if ("audio" in candTitle) score += 3
                if ("video" in candTitle) score += 2
                if (
                    tokens(candidate.artist)
                        .containsAll(wantedArtist)
                ) {
                    score += 8
                }
                // A bare title (the song itself, little else)
                // beats a long compilation-style title.
                score -= (candTitle.size - wantedTitle.size)
                    .coerceAtLeast(0) / 4
                candidate to score
            }
            .maxByOrNull { it.second }
            ?.first
    }
}

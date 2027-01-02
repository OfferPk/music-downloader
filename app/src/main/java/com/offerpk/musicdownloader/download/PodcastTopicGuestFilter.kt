package com.offerpk.musicdownloader.download

/**
 * Podcast topic/guest filter (v4.61 slice C).
 *
 * The gap this closes: episode search matched title
 * and show only, so a topic or a guest named only in
 * the episode description could never be found, and
 * there was no per-show or duration filter at all
 * (the catch-up pack is a budget suggestion, not a
 * filter). Now the feed description is kept on the
 * phone only — cleaned, capped, never sent to any
 * AI/Gemini, never in a backup — and search matches
 * title + show + description locally, combined with
 * a per-show chip, a duration bucket and the
 * existing All/Unplayed/Downloaded + category chips.
 * Display-only: filtering never deletes, downloads,
 * marks or reorders anything, and the hard podcast
 * categories stay exactly as they are — no episode
 * ever mixes into Songs / Naat / Qawwali from here.
 */

/** Duration bucket for the episode list (v4.61 C). */
enum class PodcastDurationFilter {
    /** Every duration, unknown included. */
    ANY,

    /** Known duration up to and including 15 min. */
    UP_TO_15,

    /** Known duration over 15, up to 30 min. */
    MIN_15_TO_30,

    /** Known duration over 30, up to 60 min. */
    MIN_30_TO_60,

    /** Known duration over 60 min. */
    OVER_60,

    /** Duration not reported yet (0 or negative). */
    UNKNOWN,
}

object PodcastTopicGuestFilter {

    /**
     * Stored description cap. Topic/guest names sit
     * near the top of a feed description; 2,000 chars
     * keeps the whole store small on the phone while
     * covering the searchable part.
     */
    const val MAX_DESCRIPTION_CHARS = 2_000

    private val URL_PATTERN = Regex(
        "(?i)\\b(?:https?://|www\\.)\\S+",
    )
    private val EMAIL_PATTERN = Regex(
        "(?i)\\b[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+\\b",
    )
    private val WHITESPACE = Regex("\\s+")

    /**
     * Clean a feed description before it is stored
     * or searched (v4.61 C): links and e-mail
     * addresses are dropped (they are not topic or
     * guest words, and a link can carry tracking
     * parameters that must never persist), control
     * characters and line breaks collapse to single
     * spaces, and the text is capped at
     * [MAX_DESCRIPTION_CHARS] on a word boundary.
     * Hashtags and @handles stay — they are topic
     * and guest words the user may search for.
     * Blank/null input cleans to blank.
     */
    fun cleanDescription(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw
            .replace(URL_PATTERN, " ")
            .replace(EMAIL_PATTERN, " ")
            .map { ch ->
                if (ch.isISOControl()) ' ' else ch
            }
            .joinToString("")
            .replace(WHITESPACE, " ")
            .trim()
        if (cleaned.length <= MAX_DESCRIPTION_CHARS) {
            return cleaned
        }
        val cut = cleaned.take(MAX_DESCRIPTION_CHARS)
        val lastSpace = cut.lastIndexOf(' ')
        return if (lastSpace > MAX_DESCRIPTION_CHARS / 2) {
            cut.take(lastSpace).trim()
        } else {
            cut.trim()
        }
    }

    /** One show chip: display name + episode count. */
    data class ShowOption(
        val name: String,
        val count: Int,
    )

    /**
     * Shows present in [episodes] for the per-show
     * chips: blank shows get no chip (they stay
     * under All shows), names that differ only by
     * case/Urdu-letter variants fold into one chip
     * keeping the most common spelling, counts are
     * exact, and chips sort by count then name so
     * the busiest show is first at 360dp.
     */
    fun showOptions(
        episodes: List<PodcastEpisode>,
    ): List<ShowOption> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (episode in episodes) {
            val show = episode.show.trim()
            if (show.isEmpty()) continue
            val key = PodcastCategoryPlanner.searchFold(show)
            if (key.isEmpty()) continue
            groups.getOrPut(key) { mutableListOf() }.add(show)
        }
        return groups.values.map { spellings ->
            val name = spellings
                .groupingBy { it }.eachCount()
                .entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, Int>> {
                        it.value
                    }.thenBy { it.key.lowercase() },
                )
                .first().key
            ShowOption(name = name, count = spellings.size)
        }.sortedWith(
            compareByDescending<ShowOption> { it.count }
                .thenBy { it.name.lowercase() },
        )
    }

    /**
     * Per-show match: [selectedShow] null/blank is
     * All shows. Comparison is folded (case, Urdu
     * ي/ك/ه variants, diacritics) so a chip still
     * matches its episodes if the feed later
     * respells the show slightly.
     */
    fun matchesShow(
        episode: PodcastEpisode,
        selectedShow: String?,
    ): Boolean {
        val selected = selectedShow?.trim().orEmpty()
        if (selected.isEmpty()) return true
        val episodeShow = episode.show.trim()
        if (episodeShow.isEmpty()) return false
        return PodcastCategoryPlanner.searchFold(episodeShow) ==
            PodcastCategoryPlanner.searchFold(selected)
    }

    /** Bucket of one duration; 0/negative = unknown. */
    fun bucketOf(durationMs: Long): PodcastDurationFilter =
        when {
            durationMs <= 0L -> PodcastDurationFilter.UNKNOWN
            durationMs <= 15 * 60_000L ->
                PodcastDurationFilter.UP_TO_15
            durationMs <= 30 * 60_000L ->
                PodcastDurationFilter.MIN_15_TO_30
            durationMs <= 60 * 60_000L ->
                PodcastDurationFilter.MIN_30_TO_60
            else -> PodcastDurationFilter.OVER_60
        }

    /**
     * Duration match: ANY passes everything; a real
     * bucket passes only episodes whose known
     * duration falls in it — an unknown duration is
     * never guessed into a bucket, it has its own
     * UNKNOWN chip.
     */
    fun matchesDuration(
        episode: PodcastEpisode,
        filter: PodcastDurationFilter,
    ): Boolean = filter == PodcastDurationFilter.ANY ||
        bucketOf(episode.durationMs) == filter

    /** Exact count per bucket (ANY = whole list). */
    fun durationCounts(
        episodes: List<PodcastEpisode>,
    ): Map<PodcastDurationFilter, Int> {
        val result = PodcastDurationFilter.entries
            .associateWith { 0 }.toMutableMap()
        result[PodcastDurationFilter.ANY] = episodes.size
        for (episode in episodes) {
            val bucket = bucketOf(episode.durationMs)
            result[bucket] = (result[bucket] ?: 0) + 1
        }
        return result
    }

    /**
     * Show + duration slice of the combined filter,
     * in the list's own order. The caller combines
     * it with category, All/Unplayed/Downloaded and
     * the title/show/description search, so topic
     * or guest + one show + one duration + unplayed
     * all apply together exactly.
     */
    fun filter(
        episodes: List<PodcastEpisode>,
        selectedShow: String?,
        durationFilter: PodcastDurationFilter,
    ): List<PodcastEpisode> = episodes.filter { episode ->
        matchesShow(episode, selectedShow) &&
            matchesDuration(episode, durationFilter)
    }

    /** True when show/duration narrow the list. */
    fun isActive(
        selectedShow: String?,
        durationFilter: PodcastDurationFilter,
    ): Boolean = !selectedShow.isNullOrBlank() ||
        durationFilter != PodcastDurationFilter.ANY
}

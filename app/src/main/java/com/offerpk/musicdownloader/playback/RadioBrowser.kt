package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiVault
import com.offerpk.musicdownloader.download.PrivateHostGuard
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * One station from the free public Radio-Browser directory
 * (radio-browser.info). No account, no API key: the directory is
 * community-run and open to every app that sends a honest
 * User-Agent.
 *
 * [streamUrl] is always an https URL (see [RadioBrowser.parse]);
 * [favicon] is null when the station has none or only offers it
 * over plain http, so the UI never has to load cleartext images.
 */
data class RadioStation(
    val uuid: String,
    val name: String,
    val country: String,
    val tags: String,
    val language: String,
    val streamUrl: String,
    val favicon: String?,
    val bitrate: Int,
    val codec: String,
    val votes: Int,
)

/** The quick-pick rows shown above the station list (v3.58). */
enum class RadioChip { PAKISTAN, ISLAMIC, PUNJABI, LOFI, GLOBAL }

/**
 * A browsable country (v3.67). [code] is the ISO country code the
 * directory filters on (`countrycode`), which is steadier than
 * the country name — names vary ("United States" / "USA"), codes
 * do not. [name] stays the directory/search name; chips
 * show [labelRes] so Urdu mode reads Urdu (v4.40).
 */
data class RadioCountry(
    val code: String,
    val name: String,
    val labelRes: Int,
)

/**
 * Countries offered as browsing chips: Pakistan first (Chief's
 * home), then the countries his listeners most likely want, in a
 * fixed hand-picked order. Every other country is still reachable
 * through search (the search box matches country names too), so
 * this list stays short enough to scroll on a 360px phone.
 */
object RadioCountries {
    val list: List<RadioCountry> = listOf(
        RadioCountry("PK", "Pakistan", R.string.radio_country_pk),
        RadioCountry("IN", "India", R.string.radio_country_in),
        RadioCountry("GB", "United Kingdom", R.string.radio_country_gb),
        RadioCountry("US", "United States", R.string.radio_country_us),
        RadioCountry("AE", "UAE", R.string.radio_country_ae),
        RadioCountry("SA", "Saudi Arabia", R.string.radio_country_sa),
        RadioCountry("BD", "Bangladesh", R.string.radio_country_bd),
        RadioCountry("CA", "Canada", R.string.radio_country_ca),
        RadioCountry("AU", "Australia", R.string.radio_country_au),
        RadioCountry("DE", "Germany", R.string.radio_country_de),
        RadioCountry("FR", "France", R.string.radio_country_fr),
        RadioCountry("TR", "Türkiye", R.string.radio_country_tr),
        RadioCountry("QA", "Qatar", R.string.radio_country_qa),
        RadioCountry("KW", "Kuwait", R.string.radio_country_kw),
        RadioCountry("MY", "Malaysia", R.string.radio_country_my),
        RadioCountry("ID", "Indonesia", R.string.radio_country_id),
        RadioCountry("EG", "Egypt", R.string.radio_country_eg),
        RadioCountry("IR", "Iran", R.string.radio_country_ir),
        RadioCountry("AF", "Afghanistan", R.string.radio_country_af),
        RadioCountry("NP", "Nepal", R.string.radio_country_np),
        RadioCountry("LK", "Sri Lanka", R.string.radio_country_lk),
        RadioCountry("CN", "China", R.string.radio_country_cn),
        RadioCountry("JP", "Japan", R.string.radio_country_jp),
        RadioCountry("ZA", "South Africa", R.string.radio_country_za),
        RadioCountry("NG", "Nigeria", R.string.radio_country_ng),
        RadioCountry("BR", "Brazil", R.string.radio_country_br),
        RadioCountry("ES", "Spain", R.string.radio_country_es),
        RadioCountry("IT", "Italy", R.string.radio_country_it),
        RadioCountry("NL", "Netherlands", R.string.radio_country_nl),
        RadioCountry("RU", "Russia", R.string.radio_country_ru),
    )

    fun byCode(code: String?): RadioCountry? =
        list.firstOrNull { it.code.equals(code, ignoreCase = true) }
}

/**
 * Browsing categories (v3.67), in chip order. Each maps to one or
 * more directory filters (see [RadioBrowser.categoryFilters]):
 * a language category also checks the tag field and the other
 * way round, because stations are tagged inconsistently — an
 * Urdu station may carry language "urdu", tag "urdu", or both.
 */
enum class RadioCategory {
    ALL, NEWS, SPORTS, ISLAMIC, PUNJABI, URDU, HINDI,
    LOFI, CLASSICAL, JAZZ, ROCK, POP,
}

/**
 * One browsing state: a country (null = all countries), a
 * category, free-text search, and the load-more offset. Search
 * matches station name, country, tag and language (see
 * [RadioBrowser.requestPlans]).
 */
data class RadioBrowseQuery(
    val countryCode: String? = "PK",
    val category: RadioCategory = RadioCategory.ALL,
    val search: String = "",
    val offset: Int = 0,
) {
    // v4.16: query capped so a pasted essay cannot bloat
    // cache keys / request plans.
    val trimmedSearch: String get() = search.trim().take(120)
    val safeOffset: Int get() = offset.coerceAtLeast(0)

    /** Stable identity of the first page, for the station cache. */
    val cacheKey: String
        get() = listOf(
            countryCode?.uppercase() ?: "ALL",
            category.name,
            // v4.16: Urdu/Arabic spelling, spacing and
            // locale fold to one cache key (offline hit).
            // v4.26: dil / دل / mohabbat / محبت are one
            // cache entry, not separate offline lists.
            com.offerpk.musicdownloader.ui.LibrarySearchText
                .normalize(trimmedSearch)
                .split(' ')
                .filter { it.isNotEmpty() }
                .joinToString(" ") {
                    com.offerpk.musicdownloader.data
                        .RomanUrduAliases.canonicalToken(it)
                },
        ).joinToString("|")
}

/** One fetched page: stations, whether more may exist, next offset. */
data class RadioPage(
    val stations: List<RadioStation>,
    val hasMore: Boolean,
    val nextOffset: Int,
    /** v4.05: some request plans failed; list may be partial. */
    val partial: Boolean = false,
    /** Per-plan offset step that produced this page. */
    val pageStep: Int = 0,
)

/** One cached station list, keyed by [RadioBrowseQuery.cacheKey]. */
data class RadioCacheEntry(
    val key: String,
    val savedAtMs: Long,
    val stations: List<RadioStation>,
    /** v4.05: pagination survives a fresh-cache reopen. */
    val hasMore: Boolean = false,
    val nextOffset: Int = 0,
    val pageStep: Int = 0,
    val partial: Boolean = false,
)

/** One directory request inside a browse: params + local filtering. */
data class RadioRequestPlan(
    val params: List<Pair<String, String>>,
    /** True when the category could not go into the request
     *  itself and must be checked against each station locally. */
    val localCategoryFilter: Boolean = false,
)

/**
 * Search + parse for Radio-Browser's station directory.
 *
 * Every search asks for working stations only (`hidebroken`),
 * most-voted first, capped at [PAGE_SIZE] rows per request so
 * the list stays light on a phone. Browsing (v3.67) filters by
 * country code and/or category; free-text search matches name,
 * country, tag and language by issuing one request per field
 * and merging — the directory has no OR search of its own.
 *
 * The directory runs several public mirrors. [fetchPage] tries
 * them in order (the original de1 first, so nothing changes
 * while it is healthy), sticks to the first mirror that answers
 * for the rest of that browse, and only fails when every mirror
 * fails for every request. Each request has a bounded timeout.
 * No account, no API key, no server of our own, and no new
 * permission: INTERNET is already declared for downloads.
 *
 * [fetchPage] does blocking network I/O: call it off the main
 * thread. It throws on total failure so the caller can show one
 * honest message (or the cached list) instead of an empty list
 * pretending there are no stations.
 */
object RadioBrowser {

    /** Stations requested per directory call (load-more step). */
    const val PAGE_SIZE = 60

    /** Saved favourites cap (v3.80 sanitize). */
    const val MAX_FAVOURITES = 200

    /** Recently played stations kept (v4.34), newest first. */
    const val MAX_RECENT_STATIONS = 12

    /** v3.97 decode scan bound for hand-edited blobs. */
    const val MAX_DECODE_SCAN = 2_000

    /** v3.97 cache entries kept on decode (upsert cap). */
    const val MAX_CACHE_ENTRIES = 8

    /** Public directory mirrors, healthiest-known first. */
    val MIRRORS: List<String> = listOf(
        "https://de1.api.radio-browser.info/json/stations/search",
        "https://nl1.api.radio-browser.info/json/stations/search",
        "https://de2.api.radio-browser.info/json/stations/search",
    )

    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val USER_AGENT = "MusicDownloader (Android)"

    /** Merged search results are capped so a broad word cannot
     *  build a several-hundred-row list on a small phone. */
    private const val MAX_MERGED = PAGE_SIZE * 2

    // ---- Legacy v3.58 chip API (kept working, same URLs) ----

    /** The exact search URL for [chip] + [query], fully encoded. */
    fun searchUrl(chip: RadioChip, query: String): String {
        val params = mutableListOf<Pair<String, String>>()
        when (chip) {
            RadioChip.PAKISTAN -> params += "country" to "Pakistan"
            RadioChip.ISLAMIC -> params += "tag" to "islamic"
            RadioChip.PUNJABI -> params += "tag" to "punjabi"
            RadioChip.LOFI -> params += "tag" to "lofi"
            RadioChip.GLOBAL -> Unit
        }
        val name = query.trim()
        if (name.isNotEmpty()) params += "name" to name
        params += "hidebroken" to "true"
        params += "order" to "votes"
        params += "reverse" to "true"
        params += "limit" to PAGE_SIZE.toString()
        return urlWith(MIRRORS.first(), params)
    }

    /** The browsing state a legacy [chip] + [query] stands for. */
    fun browseQueryFor(chip: RadioChip, query: String): RadioBrowseQuery =
        when (chip) {
            RadioChip.PAKISTAN -> RadioBrowseQuery(
                countryCode = "PK", search = query,
            )
            RadioChip.ISLAMIC -> RadioBrowseQuery(
                countryCode = null,
                category = RadioCategory.ISLAMIC,
                search = query,
            )
            RadioChip.PUNJABI -> RadioBrowseQuery(
                countryCode = null,
                category = RadioCategory.PUNJABI,
                search = query,
            )
            RadioChip.LOFI -> RadioBrowseQuery(
                countryCode = null,
                category = RadioCategory.LOFI,
                search = query,
            )
            RadioChip.GLOBAL -> RadioBrowseQuery(
                countryCode = null, search = query,
            )
        }

    /**
     * Fetches stations for a legacy [chip] + [query] through the
     * browsing engine (so search now also matches country, tag
     * and language, and a dead mirror no longer empties the
     * list). Blocking: call off the main thread.
     */
    fun fetch(chip: RadioChip, query: String): List<RadioStation> =
        fetchPage(browseQueryFor(chip, query)).stations

    // ---- Browsing plans ----

    /**
     * Directory filters for a category: alternatives, any one of
     * which qualifies a station. Language categories check both
     * the language and the tag field; Islamic also accepts Naat
     * stations, which are often tagged only "naat".
     */
    /**
     * One category vocabulary table (v4.27): the directory
     * request and the local safety-net match read the same
     * words, so a station the directory returns for a new
     * word can never be dropped locally for lacking it.
     */
    private fun categoryVocabulary(
        category: RadioCategory,
    ): List<Pair<String, String>> = when (category) {
        RadioCategory.ALL -> emptyList()
        RadioCategory.NEWS -> listOf(
            "tag" to "news", "tag" to "khabar",
            "tag" to "akhbar", "tag" to "خبر",
            "tag" to "خبریں", "tag" to "خبرین",
            "tag" to "اخبار",
        )
        RadioCategory.SPORTS -> listOf(
            "tag" to "sports", "tag" to "sport",
            "tag" to "cricket", "tag" to "khel",
            "tag" to "football", "tag" to "کھیل",
            "tag" to "کرکٹ", "tag" to "فٹبال",
        )
        RadioCategory.ISLAMIC -> listOf(
            "tag" to "islamic", "tag" to "islam",
            "tag" to "muslim", "tag" to "naat",
            "tag" to "quran", "tag" to "اسلامی",
            "tag" to "نعت", "tag" to "قرآن",
            "tag" to "اسلامي", "tag" to "قران",
            "tag" to "qawwali", "tag" to "hamd",
            "tag" to "tilawat", "tag" to "nasheed",
            "tag" to "قوالی", "tag" to "حمد",
            "tag" to "تلاوت", "tag" to "نشید",
            "tag" to "bayan", "tag" to "manqabat",
            "tag" to "بیان", "tag" to "منقبت",
            // v4.27: sufi/darood/seerat stations too.
            "tag" to "sufi", "tag" to "darood",
            "tag" to "durood", "tag" to "seerat",
            "tag" to "درود", "tag" to "سیرت",
            "tag" to "صوفی",
        )
        RadioCategory.PUNJABI -> listOf(
            "tag" to "punjabi", "language" to "punjabi",
            "tag" to "پنجابی", "tag" to "پنجابي",
            "language" to "پنجابی",
            "tag" to "ਪੰਜਾਬੀ", "language" to "ਪੰਜਾਬੀ",
        )
        RadioCategory.URDU -> listOf(
            "language" to "urdu", "tag" to "urdu",
            "tag" to "اردو", "language" to "اردو",
        )
        RadioCategory.HINDI -> listOf(
            "language" to "hindi", "tag" to "hindi",
            "language" to "हिन्दी", "tag" to "हिन्दी",
            "language" to "हिंदी", "tag" to "हिंदी",
        )
        RadioCategory.LOFI -> listOf(
            "tag" to "lofi", "tag" to "lo-fi",
            "tag" to "chill", "tag" to "chillout",
        )
        // v4.28: Urdu/Roman aliases too.
        RadioCategory.CLASSICAL -> listOf(
            "tag" to "classical", "tag" to "classic",
            "tag" to "کلاسک",
        )
        RadioCategory.JAZZ -> listOf(
            "tag" to "jazz", "tag" to "جاز",
        )
        RadioCategory.ROCK -> listOf(
            "tag" to "rock", "tag" to "راک",
        )
        RadioCategory.POP -> listOf(
            "tag" to "pop", "tag" to "پاپ",
        )
    }

    fun categoryFilters(
        category: RadioCategory,
    ): List<Pair<String, String>> = categoryVocabulary(category)

    /**
     * The directory requests one browse needs.
     *
     * No search text: one request per category alternative (one
     * plain request for ALL), country filter included.
     *
     * With search text: one request per searchable field — name,
     * country, tag, language — merged by the caller. The country
     * field is only searched when no country chip is selected
     * (a selected country is already a hard filter). A single
     * category filter rides along in each request unless it
     * would clash with the field being searched; a multi-filter
     * category is checked locally instead
     * ([RadioRequestPlan.localCategoryFilter]).
     */
    /** Per-plan page size (v4.07): merged plans must fit
     *  MAX_MERGED, otherwise truncation + offset advance
     *  skipped stations forever. Offset steps by this. */
    fun planLimit(planCount: Int): Int =
        minOf(PAGE_SIZE, MAX_MERGED / planCount.coerceAtLeast(1))
            .coerceAtLeast(1)

    fun requestPlans(query: RadioBrowseQuery): List<RadioRequestPlan> {
        val search = query.trimmedSearch
        if (search.isEmpty()) {
            val filters = categoryFilters(query.category)
            if (filters.isEmpty()) {
                return listOf(
                    RadioRequestPlan(baseParams(query, emptyList())),
                )
            }
            val limit = planLimit(filters.size)
            return filters.map { filter ->
                RadioRequestPlan(
                    baseParams(query, listOf(filter), limit),
                )
            }
        }
        val fields = mutableListOf("name")
        if (query.countryCode == null) fields += "country"
        fields += "tag"
        fields += "language"
        val filters = categoryFilters(query.category)
        // v4.26: alias forms ride along — دل searches
        // "Dil" stations and dil searches دل stations.
        // Plan limit uses the true plan count, so the
        // merged cap and offset step stay bounded.
        val forms = searchForms(search)
        val limit = planLimit(fields.size * forms.size)
        return forms.flatMap { form ->
            fields.map { field ->
                val extra = mutableListOf(field to form)
                var localFilter = false
                when {
                    filters.isEmpty() -> Unit
                    filters.size == 1 &&
                        filters.single().first != field ->
                        extra += filters.single()
                    else -> localFilter = true
                }
                RadioRequestPlan(
                    params = baseParams(query, extra, limit),
                    localCategoryFilter = localFilter,
                )
            }
        }
    }

    /** Original + Roman/Urdu alias forms of a search. */
    fun searchForms(search: String): List<String> {
        val trimmed = search.trim()
        if (trimmed.isEmpty()) return listOf(trimmed)
        val tokens = com.offerpk.musicdownloader.ui
            .LibrarySearchText.normalize(trimmed)
            .split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return listOf(trimmed)
        val aliases = com.offerpk.musicdownloader.data
            .RomanUrduAliases
        // Only alias-known searches gain extra forms;
        // ordinary punctuation searches stay exact.
        if (tokens.none { aliases.isAliasToken(it) }) {
            return listOf(trimmed)
        }
        val forms = linkedSetOf(trimmed)
        if (tokens.size == 1) {
            forms += aliases.expandToken(tokens.single())
                .sorted()
        } else {
            forms += tokens.joinToString(" ") {
                aliases.canonicalToken(it)
            }
            forms += tokens.joinToString(" ") {
                aliases.primaryRomanToken(
                    aliases.canonicalToken(it),
                )
            }
        }
        return forms.filter { it.isNotBlank() }.take(3)
    }

    /** Every request URL for [query] on one [mirror] base. */
    fun browseUrls(
        query: RadioBrowseQuery,
        mirror: String = MIRRORS.first(),
    ): List<String> = requestPlans(query).map { urlWith(mirror, it.params) }

    private fun baseParams(
        query: RadioBrowseQuery,
        extra: List<Pair<String, String>>,
        limit: Int = PAGE_SIZE,
    ): List<Pair<String, String>> {
        val params = mutableListOf<Pair<String, String>>()
        query.countryCode?.trim()?.takeIf { it.isNotEmpty() }?.let {
            params += "countrycode" to it.uppercase()
        }
        params += extra
        params += "hidebroken" to "true"
        params += "order" to "votes"
        params += "reverse" to "true"
        params += "limit" to limit.toString()
        if (query.safeOffset > 0) {
            params += "offset" to query.safeOffset.toString()
        }
        return params
    }

    private fun urlWith(
        mirror: String,
        params: List<Pair<String, String>>,
    ): String {
        val queryString = params.joinToString("&") { (key, value) ->
            "${enc(key)}=${enc(value)}"
        }
        return "$mirror?$queryString"
    }

    // ---- Local matching (search/category safety net) ----

    /** True when [station] belongs to [category] by its own
     *  tags/language, whatever the directory matched on. */
    fun matchesCategory(
        station: RadioStation,
        category: RadioCategory,
    ): Boolean {
        if (category == RadioCategory.ALL) return true
        // v4.20: station name is evidence too ("Quran
        // Radio", "Punjabi FM", "LoFi Girl") — directory
        // found it, local filter must not drop it.
        // v4.27: same vocabulary table as the directory
        // request, folded the same way as station tokens.
        val tokens = tagTokens(station.tags) +
            tagTokens(station.name)
        val languages = tagTokens(station.language)
        val vocabulary = categoryVocabulary(category)
        val matched = vocabulary.any { (field, word) ->
            val folded = tagTokens(word)
            when (field) {
                "language" -> folded.any { it in languages }
                else -> folded.any { it in tokens }
            }
        }
        return matched || (
            category == RadioCategory.LOFI &&
                "lo" in tokens && "fi" in tokens
            )
    }

    /** True when [search] appears in the station's name, country,
     *  tags or language (case-insensitive). Blank matches all. */
    fun matchesSearch(station: RadioStation, search: String): Boolean {
        if (search.isBlank()) return true
        // v4.23: folded/alias match like Library search.
        return com.offerpk.musicdownloader.ui.LibrarySearchText
            .matchesText(
                listOf(
                    station.name, station.country,
                    station.tags, station.language,
                ).joinToString(" "),
                search,
            )
    }

    private fun tagTokens(raw: String): Set<String> =
        // v4.22: fold Arabic-script variants to Urdu forms
        // so اسلامي/پنجابي/قران match اسلامی/پنجابی/قرآن.
        // v4.28: shared fold (diacritics, tatweel, ZWNJ,
        // presentation forms) like AI/search.
        com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
            .foldScript(raw).lowercase()
            .replace("قرآن", "قران")
            // v4.02 Unicode letters: Urdu-script tags tokenize.
            .split(Regex("[^\\p{L}\\p{M}\\p{N}]+"))
            .filter { it.isNotEmpty() }
            .toSet()

    // ---- Identity, merging, favourites ----

    /**
     * A station's stable identity: its directory uuid, or its
     * stream URL when the directory gave no uuid. Favourites and
     * de-duplication key on this, so a uuid-less station can
     * still be favourited and un-favourited on its own (the old
     * uuid-only toggle removed every uuid-less favourite at once).
     */
    fun identity(station: RadioStation): String =
        station.uuid.ifBlank { station.streamUrl }

    fun isFavourite(
        favourites: List<RadioStation>,
        station: RadioStation,
    ): Boolean = favourites.any { identity(it) == identity(station) }

    /** Adds [station] to favourites, or removes it if present. */
    fun toggleFavourite(
        favourites: List<RadioStation>,
        station: RadioStation,
    ): List<RadioStation> =
        if (isFavourite(favourites, station)) {
            favourites.filter { identity(it) != identity(station) }
        } else {
            favourites + station
        }

    /**
     * [existing] followed by the [incoming] stations that are not
     * already there (same uuid or same stream URL). Load-more
     * pages and multi-field search results merge through here,
     * so a station never appears twice.
     */
    /**
     * v4.21: refresh favourite metadata from a browse page.
     * Same uuid, new stream URL/favicon/bitrate wins; order,
     * count and membership never change, nothing is removed.
     */
    fun refreshFavourites(
        favourites: List<RadioStation>,
        incoming: List<RadioStation>,
    ): List<RadioStation> {
        val byUuid = incoming
            .filter { it.uuid.isNotBlank() }
            .associateBy { it.uuid }
        if (byUuid.isEmpty()) return favourites
        return favourites.map { favourite ->
            val fresh = byUuid[favourite.uuid]
            if (fresh == null ||
                fresh.streamUrl.isBlank()
            ) {
                favourite
            } else {
                favourite.copy(
                    streamUrl = fresh.streamUrl,
                    favicon = fresh.favicon ?: favourite.favicon,
                    bitrate = if (fresh.bitrate > 0) {
                        fresh.bitrate
                    } else {
                        favourite.bitrate
                    },
                    codec = fresh.codec.ifBlank {
                        favourite.codec
                    },
                )
            }
        }
    }

    fun mergeStations(
        existing: List<RadioStation>,
        incoming: List<RadioStation>,
    ): List<RadioStation> {
        val seenIds = existing.map { identity(it) }.toMutableSet()
        val seenUrls = existing.map { it.streamUrl }.toMutableSet()
        val merged = existing.toMutableList()
        for (station in incoming) {
            if (identity(station) in seenIds) continue
            if (station.streamUrl in seenUrls) continue
            seenIds += identity(station)
            seenUrls += station.streamUrl
            merged += station
        }
        return merged
    }

    /**
     * The station after [current] in [stations] (wrapping to the
     * first), for the "another station" action when one is off.
     * Null when there is nothing else to play.
     */
    fun nextStation(
        stations: List<RadioStation>,
        current: RadioStation?,
    ): RadioStation? {
        if (stations.isEmpty()) return null
        if (current == null) return stations.first()
        val index = stations.indexOfFirst {
            identity(it) == identity(current)
        }
        if (index < 0) return stations.firstOrNull {
            identity(it) != identity(current)
        }
        if (stations.size == 1) return null
        return stations[(index + 1) % stations.size]
    }

    // ---- Station list codec (favourites + cache share it) ----

    /**
     * Encodes stations as a JSON array. This is the exact format
     * favourites have used since v3.58, so saved favourites and
     * old backups keep reading unchanged.
     */
    fun encodeStations(stations: List<RadioStation>): String {
        val arr = JSONArray()
        stations.forEach { st -> arr.put(stationJson(st)) }
        return arr.toString()
    }

    /**
     * Decodes [encodeStations] output. Only https streams with a
     * name survive, duplicates collapse to the first row, and
     * malformed input yields an empty list rather than a crash.
     */
    fun decodeStations(raw: String): List<RadioStation> {
        if (raw.isBlank()) return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (_: JSONException) {
            return emptyList()
        }
        val stations = mutableListOf<RadioStation>()
        // v3.97: scan is bounded even for a hand-edited
        // mega array; valid rows beyond the scan cap in a
        // favourites/cache blob are not a real case.
        for (i in 0 until minOf(arr.length(), MAX_DECODE_SCAN)) {
            val row = arr.optJSONObject(i) ?: continue
            val name = row.optString("name").trim()
            val url = httpsUrl(row.optString("url")) ?: continue
            if (name.isEmpty()) continue
            // v3.80 sanitize: a hand-edited backup/cache row
            // cannot carry control chars, mega fields or
            // absurd numbers into the UI or storage.
            fun clean(raw: String, max: Int): String =
                raw.filter { it.code >= 32 && it.code != 127 }
                    .trim().take(max)
            stations += RadioStation(
                uuid = clean(row.optString("uuid"), 64),
                name = clean(name, 120),
                country = clean(row.optString("country"), 60),
                tags = clean(row.optString("tags"), 200),
                language = clean(row.optString("language"), 60),
                streamUrl = url,
                favicon = httpsUrl(row.optString("favicon")),
                bitrate = row.optInt("bitrate", 0)
                    .coerceIn(0, 1000),
                codec = clean(row.optString("codec"), 30),
                votes = row.optInt("votes", 0)
                    .coerceIn(0, 10_000_000),
            )
        }
        return mergeStations(emptyList(), stations)
            .take(MAX_FAVOURITES)
    }

    // ---- Recently played stations (v4.34) ----

    /**
     * Same station? Identity match or same stream URL — the
     * same truth the radio list UI dedupes by, kept here so
     * playback-layer callers never import the UI layer.
     */
    fun isSameStation(a: RadioStation, b: RadioStation): Boolean =
        identity(a) == identity(b) ||
            (a.streamUrl.isNotBlank() && a.streamUrl == b.streamUrl)

    /**
     * [stations] deduped (first copy wins) and trimmed to
     * the recent cap. Applied before every encode, so the
     * stored recent list can never grow past the cap even
     * from a hand-edited or older longer blob.
     */
    fun trimRecent(
        stations: List<RadioStation>,
        cap: Int = MAX_RECENT_STATIONS,
    ): List<RadioStation> {
        val limit = cap.coerceAtLeast(0)
        if (limit == 0) return emptyList()
        val kept = ArrayList<RadioStation>(minOf(stations.size, limit))
        for (station in stations) {
            if (kept.size >= limit) break
            if (kept.none { isSameStation(it, station) }) {
                kept += station
            }
        }
        return kept
    }

    /**
     * Record [station] as most-recent: it moves to the front,
     * any older copy of the same station (same identity or
     * same stream URL) drops out, and the list is trimmed to
     * the cap. Pure — the caller persists the result.
     */
    fun recordRecent(
        existing: List<RadioStation>,
        station: RadioStation,
        cap: Int = MAX_RECENT_STATIONS,
    ): List<RadioStation> = trimRecent(
        listOf(station) +
            existing.filterNot { isSameStation(it, station) },
        cap,
    )

    /**
     * Recent stations to show first on the radio screen:
     * deduped and capped, newest first. The sections below
     * it (favourites, browse results) drop any station
     * already shown here via [excludingStations], so one
     * station never appears twice on the screen while the
     * recent order stays truthful.
     */
    fun visibleRecent(
        recent: List<RadioStation>,
    ): List<RadioStation> = trimRecent(recent)

    /** [stations] without any station already in [shown]. */
    fun excludingStations(
        stations: List<RadioStation>,
        shown: List<RadioStation>,
    ): List<RadioStation> = stations.filter { station ->
        shown.none { isSameStation(it, station) }
    }

    /**
     * Refresh the Recent row(s) a heal just revived
     * (v4.42): same uuid as [healed], or still carrying
     * the exact dead stream URL the heal replaced (a
     * recent row saved under another uuid for the same
     * stream). Stream facts refresh exactly like
     * [refreshFavourites]; order and count never
     * change, membership never changes, and a row that
     * matches nothing stays byte-identical — without
     * this, Recent kept the dead URL while the one
     * heal attempt for it was already spent.
     */
    fun refreshRecent(
        recent: List<RadioStation>,
        healed: RadioStation,
        deadStreamUrl: String? = null,
    ): List<RadioStation> {
        if (healed.streamUrl.isBlank()) return recent
        return recent.map { station ->
            val matches =
                (healed.uuid.isNotBlank() &&
                    station.uuid == healed.uuid) ||
                    (!deadStreamUrl.isNullOrBlank() &&
                        station.streamUrl == deadStreamUrl)
            if (!matches) {
                station
            } else {
                station.copy(
                    streamUrl = healed.streamUrl,
                    favicon = healed.favicon ?: station.favicon,
                    bitrate = if (healed.bitrate > 0) {
                        healed.bitrate
                    } else {
                        station.bitrate
                    },
                    codec = healed.codec.ifBlank {
                        station.codec
                    },
                )
            }
        }
    }

    /**
     * Refresh the browse-cache row(s) a heal just
     * revived (v4.45, Enhancement 1): every cached
     * browse list takes the healed stream facts on
     * the row with the same uuid, or the row still
     * carrying the exact dead stream URL — the
     * same match as [refreshRecent]. Entry order,
     * station order and count, savedAt and every
     * pagination fact stay exactly as they were;
     * an entry with no matching row is returned
     * untouched, so the caller writes only when a
     * row really changed. Without this the offline
     * browse list kept replaying the dead URL
     * after its one heal was spent.
     */
    fun refreshCache(
        entries: List<RadioCacheEntry>,
        healed: RadioStation,
        deadStreamUrl: String? = null,
    ): List<RadioCacheEntry> {
        if (healed.streamUrl.isBlank()) return entries
        return entries.map { entry ->
            val stations = refreshRecent(
                entry.stations, healed, deadStreamUrl,
            )
            if (stations == entry.stations) {
                entry
            } else {
                entry.copy(stations = stations)
            }
        }
    }

    /**
     * Adopt healed stream facts into a shown
     * station list (v4.45, Enhancement 1): a row
     * whose uuid a healed source carries takes
     * that source's stream URL/facts in place —
     * order and count unchanged, unmatched rows
     * byte-identical. Sources are the stored
     * favourites and the refreshed browse cache,
     * so a row saved under another uuid for the
     * dead stream still adopts through its cache
     * row. The screen list must never keep (or
     * re-save) the dead URL after a heal.
     */
    fun adoptHealedStations(
        stations: List<RadioStation>,
        healedSources: List<RadioStation>,
    ): List<RadioStation> {
        var next = stations
        for (source in healedSources) {
            if (source.uuid.isBlank() ||
                source.streamUrl.isBlank()
            ) {
                continue
            }
            next = refreshRecent(next, source)
        }
        return next
    }

    /** Encode recent stations, trimmed before encode. */
    fun encodeRecent(stations: List<RadioStation>): String =
        encodeStations(trimRecent(stations))

    /** Decode recent stations; malformed input reads empty. */
    fun decodeRecent(raw: String): List<RadioStation> =
        trimRecent(decodeStations(raw))

    private fun stationJson(st: RadioStation): JSONObject =
        JSONObject()
            .put("uuid", st.uuid).put("name", st.name)
            .put("country", st.country).put("tags", st.tags)
            .put("language", st.language).put("url", st.streamUrl)
            .put("favicon", st.favicon ?: "")
            .put("bitrate", st.bitrate).put("codec", st.codec)
            .put("votes", st.votes)

    // ---- Offline cache codec ----

    /** Encodes cache entries (newest first) as one JSON string. */
    fun encodeCache(entries: List<RadioCacheEntry>): String {
        val arr = JSONArray()
        entries.forEach { entry ->
            val stations = JSONArray()
            entry.stations.forEach { stations.put(stationJson(it)) }
            arr.put(
                JSONObject()
                    .put("key", entry.key)
                    .put("savedAt", entry.savedAtMs)
                    .put("hasMore", entry.hasMore)
                    .put("nextOffset", entry.nextOffset)
                    .put("pageStep", entry.pageStep)
                    .put("partial", entry.partial)
                    .put("stations", stations),
            )
        }
        return arr.toString()
    }

    /** Decodes [encodeCache] output; malformed input is empty. */
    fun decodeCache(raw: String): List<RadioCacheEntry> {
        if (raw.isBlank()) return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (_: JSONException) {
            return emptyList()
        }
        val entries = mutableListOf<RadioCacheEntry>()
        for (i in 0 until minOf(arr.length(), MAX_CACHE_ENTRIES)) {
            val row = arr.optJSONObject(i) ?: continue
            val key = row.optString("key").take(120)
            if (key.isBlank()) continue
            val stations = decodeStations(
                row.optJSONArray("stations")?.toString() ?: "[]",
            )
            if (stations.isEmpty()) continue
            entries += RadioCacheEntry(
                key = key,
                // Future savedAt stays future: cacheIsFresh
                // and cacheAgeDays already refuse it, and
                // clamping to now would lie that it is fresh.
                savedAtMs = row.optLong("savedAt", 0L)
                    .coerceAtLeast(0L),
                stations = stations,
                hasMore = row.optBoolean("hasMore", false),
                nextOffset = row.optInt("nextOffset", 0)
                    .coerceAtLeast(0),
                pageStep = row.optInt("pageStep", 0)
                    .coerceIn(0, PAGE_SIZE),
                partial = row.optBoolean("partial", false),
            )
        }
        return entries.sortedByDescending { it.savedAtMs }
    }

    /**
     * Inserts/replaces [entry] in [entries], newest first,
     * keeping at most [maxEntries] browses and [maxStations]
     * stations per browse — the cache stays a small settings
     * string, never a second library.
     */
    fun upsertCache(
        entries: List<RadioCacheEntry>,
        entry: RadioCacheEntry,
        maxEntries: Int = 8,
        maxStations: Int = PAGE_SIZE * 2,
    ): List<RadioCacheEntry> {
        val keptStations =
            mergeStations(emptyList(), entry.stations)
                .take(maxStations.coerceAtLeast(0))
        val trimmed = entry.copy(
            stations = keptStations,
            // v4.06: cached offset must not skip stations
            // that truncation dropped from the cache.
            // Units differ: nextOffset is per-plan, kept is
            // merged. On truncation step back one whole page
            // (legacy entries: back to 0) so no station skips.
            // v4.10: offset from the kept count, scaled
            // to per-plan units (kept/total of the way).
            // One page back from a far-advanced offset
            // skipped every station between the kept list
            // and that page; legacy entries (no pageStep)
            // still restart at 0, never skip.
            nextOffset = if (
                keptStations.size < entry.stations.size
            ) {
                if (entry.pageStep > 0 &&
                    entry.stations.isNotEmpty()
                ) {
                    (keptStations.size.toLong() *
                        entry.nextOffset /
                        entry.stations.size)
                        .toInt()
                        .coerceIn(0, entry.nextOffset)
                } else {
                    0
                }
            } else {
                entry.nextOffset
            },
            hasMore = entry.hasMore ||
                keptStations.size < entry.stations.size,
        )
        if (trimmed.stations.isEmpty()) return entries
        return (listOf(trimmed) + entries.filter { it.key != entry.key })
            .sortedByDescending { it.savedAtMs }
            .take(maxEntries.coerceAtLeast(0))
    }

    /** Directory response cap (v3.75). */
    const val MAX_RESPONSE_BYTES = 1024L * 1024L

    /**
     * Cache age in whole days (v3.75), or null when the
     * timestamp is missing/from the future — the UI labels
     * old offline lists instead of presenting them fresh.
     */
    fun cacheAgeDays(savedAtMs: Long, nowMs: Long): Long? {
        if (savedAtMs <= 0L || savedAtMs > nowMs) return null
        return (nowMs - savedAtMs) / (24L * 60 * 60 * 1000)
    }

    /** Cached entry for [query], with its saved time. */
    fun cachedEntry(
        entries: List<RadioCacheEntry>,
        query: RadioBrowseQuery,
    ): RadioCacheEntry? =
        entries.firstOrNull { it.key == query.cacheKey }

    /** The cached stations for [query]'s first page, if any. */
    fun cachedStations(
        entries: List<RadioCacheEntry>,
        query: RadioBrowseQuery,
    ): List<RadioStation> =
        entries.firstOrNull { it.key == query.cacheKey }
            ?.stations ?: emptyList()

    // ---- Directory response parsing ----

    /** Parsed directory rows plus the raw row count (before the
     *  https/name/dedupe filtering), which decides load-more. */
    data class ParsedStations(
        val stations: List<RadioStation>,
        val rawCount: Int,
    )

    /**
     * Parses a Radio-Browser JSON array into stations, keeping
     * the server's order (most-voted first).
     *
     * Only https streams survive: `url_resolved` is preferred,
     * falling back to `url`, and the first of the two that is
     * https wins — a station whose resolved URL downgraded to
     * http but whose listed URL is https is still playable.
     * Rows with a blank name or no https stream are skipped,
     * and duplicates (same uuid, or same stream URL under a
     * different uuid) keep only their first, highest-voted row.
     * Malformed JSON yields an empty list rather than a crash.
     */
    fun parse(json: String): List<RadioStation> =
        tryParse(json)?.stations ?: emptyList()

    /** Like [parse], but null on malformed JSON — a mirror that
     *  answers garbage counts as failed, not as "no stations". */
    fun tryParse(json: String): ParsedStations? {
        val array = try {
            JSONArray(json)
        } catch (_: JSONException) {
            return null
        }
        val stations = mutableListOf<RadioStation>()
        val seenUuids = mutableSetOf<String>()
        val seenUrls = mutableSetOf<String>()
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val name = row.optString("name").trim()
            if (name.isEmpty()) continue
            val streamUrl = httpsUrl(row.optString("url_resolved"))
                ?: httpsUrl(row.optString("url"))
                ?: continue
            // v3.98: same field caps as decodeStations, so a
            // hostile mirror cannot bloat UI/cache and the
            // parse -> encode -> decode identity stays stable.
            fun clean(raw: String, max: Int): String =
                raw.filter { it.code >= 32 && it.code != 127 }
                    .trim().take(max)
            val uuid = clean(row.optString("stationuuid"), 64)
            if (uuid.isNotEmpty() && uuid in seenUuids) continue
            if (streamUrl in seenUrls) continue
            if (uuid.isNotEmpty()) seenUuids += uuid
            seenUrls += streamUrl
            stations += RadioStation(
                uuid = uuid,
                name = clean(name, 120),
                country = clean(row.optString("country"), 60),
                tags = clean(row.optString("tags"), 200),
                language = clean(row.optString("language"), 60),
                streamUrl = streamUrl,
                favicon = httpsUrl(row.optString("favicon")),
                bitrate = row.optInt("bitrate", 0)
                    .coerceIn(0, 1000),
                codec = clean(row.optString("codec"), 30),
                votes = row.optInt("votes", 0)
                    .coerceIn(0, 10_000_000),
            )
        }
        return ParsedStations(stations, array.length())
    }

    // ---- Fetching with mirror fallback ----

    /**
     * Fetches one browse page. Blocking: call off the main
     * thread. [transport] is injectable for tests; the real one
     * is a bounded-timeout https GET.
     *
     * Each request tries the mirrors in order, starting from
     * the mirror that last answered in this browse. A request
     * that fails on every mirror does not sink the browse when
     * another request already brought stations (partial search
     * results beat an error); the browse throws [IOException]
     * only when nothing at all could be fetched.
     */
    /** Overall browse deadline (v4.31), all plans. */
    const val BROWSE_DEADLINE_MS: Long = 25_000L

    /** Overall favourite-heal deadline (v4.40). */
    const val HEAL_DEADLINE_MS: Long = 15_000L

    /** Milliseconds left until [deadlineEpochMs]. */
    fun remainingMs(
        deadlineEpochMs: Long,
        nowMs: Long,
    ): Long = deadlineEpochMs - nowMs

    /**
     * Socket timeout capped by the deadline (v4.40):
     * never longer than what is left, never zero or
     * negative (HttpURLConnection reads 0 as
     * infinite). The deadline now lives INSIDE the
     * HTTP call, not only between mirrors.
     */
    fun cappedTimeoutMs(
        baseMs: Int,
        deadlineEpochMs: Long,
        nowMs: Long,
    ): Int = minOf(
        baseMs.toLong(),
        remainingMs(deadlineEpochMs, nowMs),
    ).coerceAtLeast(1L).toInt()

    fun fetchPage(
        query: RadioBrowseQuery,
        deadlineMs: Long = BROWSE_DEADLINE_MS,
        nowMs: () -> Long = System::currentTimeMillis,
        // Transport stays last so trailing-lambda callers
        // keep binding to it (v4.31 deadline params).
        // v4.40: null = real transport, which
        // receives the deadline; injected fakes
        // keep the plain (String) shape.
        transport: ((String) -> String)? = null,
    ): RadioPage {
        val startedAtMs = nowMs()
        val deadlineEpochMs = startedAtMs + deadlineMs
        val fetch: (String) -> String = transport
            ?: { url -> httpGet(url, deadlineEpochMs) }
        val plans = requestPlans(query)
        var workingMirror = 0
        var anySuccess = false
        var failedPlans = 0
        var hasMore = false
        var merged: List<RadioStation> = emptyList()
        var lastFailure: Exception? = null
        for (plan in plans) {
            // v4.31: overall deadline — plans x mirrors
            // with per-read timeouts could spin for
            // minutes on slow-drip mirrors. Past the
            // deadline the page returns partial (or
            // throws when nothing arrived), never hangs.
            if (nowMs() - startedAtMs >= deadlineMs) {
                failedPlans++
                continue
            }
            var parsed: ParsedStations? = null
            val order = (listOf(workingMirror) +
                MIRRORS.indices.filter { it != workingMirror })
            for (mirrorIndex in order) {
                if (nowMs() - startedAtMs >= deadlineMs) {
                    break
                }
                try {
                    val body = fetch(
                        urlWith(MIRRORS[mirrorIndex], plan.params),
                    )
                    val result = tryParse(body)
                        ?: throw IOException(
                            "Radio-Browser mirror sent bad data",
                        )
                    parsed = result
                    workingMirror = mirrorIndex
                    break
                } catch (e: Exception) {
                    lastFailure = e
                }
            }
            if (parsed == null) {
                failedPlans++
                continue
            }
            val page = parsed
            anySuccess = true
            if (page.rawCount >= planLimit(plans.size)) hasMore = true
            val kept = if (plan.localCategoryFilter) {
                page.stations.filter {
                    matchesCategory(it, query.category)
                }
            } else {
                page.stations
            }
            merged = mergeStations(merged, kept)
        }
        if (!anySuccess) {
            throw IOException(
                "Radio stations could not load", lastFailure,
            )
        }
        // v3.99: one plan answering empty while every other
        // plan failed on all mirrors is a failure, not "no
        // stations" — the caller keeps its cached list and
        // shows the error instead of wiping the screen.
        // A genuinely empty answer with no failures stays an
        // honest empty page; non-empty partial results pass.
        if (merged.isEmpty() && failedPlans > 0) {
            throw IOException(
                "Radio stations could not load", lastFailure,
            )
        }
        // Multi-request browses (search, category alternatives)
        // interleave by votes so the best station is first
        // whichever field found it; a single request already
        // arrives most-voted first and is left untouched.
        val ordered = if (plans.size > 1) {
            merged.sortedWith(
                compareByDescending<RadioStation> { it.votes }
                    .thenBy { it.name.lowercase() },
            )
        } else {
            merged
        }
        return RadioPage(
            stations = ordered.take(MAX_MERGED),
            // A failed plan may hold more stations: never
            // claim the partial list is complete.
            hasMore = hasMore || failedPlans > 0,
            // v4.10: a partial page does not advance the
            // offset past the failed plan's stations; the
            // next load-more retries this page (merge
            // dedupes what already arrived).
            nextOffset = if (failedPlans > 0) {
                query.safeOffset
            } else {
                query.safeOffset + planLimit(plans.size)
            },
            partial = failedPlans > 0,
            pageStep = planLimit(plans.size),
        )
    }

    /**
     * Heal fetch outcome (v4.51 Core 6, all-mirrors
     * v4.53 Core 8): the directory ANSWERED and does
     * not know the uuid ([AnsweredEmpty] — the one
     * heal attempt is spent, persist it) only when
     * EVERY mirror answered empty. Any mirror failing
     * (transport/garbage/deadline) with no station
     * found is [TransportFailure] — that mirror might
     * know the uuid, so the heal stays available for
     * a later play and no attempt burns. Collapsing
     * both into null re-healed the same dead URL on
     * every cold start; calling one empty answer
     * definitive burned the heal on a flaky mirror.
     */
    sealed interface HealFetchOutcome {
        data class Found(
            val station: RadioStation,
        ) : HealFetchOutcome

        data object AnsweredEmpty : HealFetchOutcome

        data object TransportFailure : HealFetchOutcome
    }

    /**
     * One station by uuid (v4.30 favourite heal): a saved
     * favourite whose stream URL died can be refreshed
     * from the directory instead of failing forever.
     * Blocking; mirrors in order; only the exact uuid
     * row counts, and a Found returns at once even if
     * an earlier mirror failed. A mirror that parses
     * but carries no exact row has answered empty;
     * mirrors that throw, send garbage or never get
     * asked before the deadline have not answered —
     * and one such failure makes the whole outcome
     * TransportFailure unless a station was found.
     */
    fun fetchByUuidOutcome(
        uuid: String,
        deadlineMs: Long = HEAL_DEADLINE_MS,
        nowMs: () -> Long = System::currentTimeMillis,
        transport: ((String) -> String)? = null,
    ): HealFetchOutcome {
        val startedAtMs = nowMs()
        val deadlineEpochMs = startedAtMs + deadlineMs
        val fetch: (String) -> String = transport
            ?: { url -> httpGet(url, deadlineEpochMs) }
        val clean = uuid.trim()
        if (clean.isEmpty() || clean.length > 64 ||
            clean.any { it.code <= 32 || it == '/' || it == '?' }
        ) {
            // A uuid that can never be asked about:
            // answered-empty truth, burn the attempt
            // instead of looping on it forever.
            return HealFetchOutcome.AnsweredEmpty
        }
        var answeredEmpty = 0
        var failed = false
        for (mirror in MIRRORS) {
            // v4.40: heal deadline between mirrors
            // AND inside each HTTP call. A mirror the
            // deadline never reaches has not answered
            // (v4.53 Core 8), so it counts as failed.
            if (nowMs() - startedAtMs >= deadlineMs) {
                failed = true
                break
            }
            val url = mirror.removeSuffix("/search") +
                "/byuuid/" + enc(clean)
            val parsed = runCatching {
                tryParse(fetch(url))
            }.getOrNull()
            if (parsed == null) {
                failed = true
                continue
            }
            val station = parsed.stations
                .firstOrNull { it.uuid == clean }
            if (station != null) {
                return HealFetchOutcome.Found(station)
            }
            answeredEmpty++
        }
        return if (!failed &&
            answeredEmpty == MIRRORS.size
        ) {
            HealFetchOutcome.AnsweredEmpty
        } else {
            HealFetchOutcome.TransportFailure
        }
    }

    /** Legacy shape: station or null, either failure. */
    fun fetchByUuid(
        uuid: String,
        deadlineMs: Long = HEAL_DEADLINE_MS,
        nowMs: () -> Long = System::currentTimeMillis,
        transport: ((String) -> String)? = null,
    ): RadioStation? =
        (fetchByUuidOutcome(
            uuid, deadlineMs, nowMs, transport,
        ) as? HealFetchOutcome.Found)?.station

    /**
     * Heal-attempt key sach (v4.52 Core 10):
     * `uuid|sha256(streamUrl)` — fixed length, and
     * the stream URL itself is never stored. The
     * old key carried the whole dead URL, so a long
     * URL (signed/query-heavy) passed the 600-char
     * store bound, was dropped on encode/decode,
     * and its spent heal was forgotten and re-tried
     * on every cold start; the 20-key cap forgot
     * the rest just as fast. Now the cap is 200
     * short keys and a spent heal stays spent.
     */
    fun healAttemptKey(station: RadioStation): String? {
        val uuid = station.uuid.trim()
        if (uuid.isEmpty()) return null
        return uuid + "|" + sha256Hex(station.streamUrl)
    }

    /** SHA-256 of [value] as lowercase hex. */
    fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private val HEAL_HASH_SHAPE = Regex("[0-9a-f]{64}")

    /** New-form key: `uuid|sha256hex`, no URL in it. */
    fun isHashedHealAttemptKey(key: String): Boolean {
        val uuid = key.substringBefore('|', "")
        val hash = key.substringAfter('|', "")
        return uuid.isNotBlank() &&
            uuid.none { it.code <= 32 || it == '|' } &&
            HEAL_HASH_SHAPE.matches(hash)
    }

    /**
     * One stored key in new form, or null for junk.
     * An old `uuid|deadStreamUrl` key migrates to
     * `uuid|sha256(deadStreamUrl)` (v4.52 Core 10),
     * so a heal spent before this version stays
     * spent and the URL leaves the store on the
     * next write.
     */
    fun migrateHealAttemptKey(key: String): String? {
        val clean = key.trim()
        if (isHashedHealAttemptKey(clean)) return clean
        val uuid = clean.substringBefore('|', "").trim()
        val url = clean.substringAfter('|', "")
        if (uuid.isEmpty() || url.isBlank() ||
            uuid.any { it.code <= 32 } ||
            clean.any { it.code <= 32 }
        ) {
            return null
        }
        return uuid + "|" + sha256Hex(url)
    }

    /**
     * Heal-attempt keys to their phone-only text
     * form: migrated to hashed keys first, so the
     * URL is never written back (v4.52 Core 10).
     */
    fun encodeHealAttemptKeys(keys: Set<String>): String =
        keys.mapNotNull { migrateHealAttemptKey(it) }
            .distinct()
            .takeLast(HEAL_ATTEMPT_CAP)
            .joinToString("\n")

    /**
     * Parse persisted heal-attempt keys; junk
     * dropped, old URL keys migrated to hashed keys
     * on decode (v4.52 Core 10), duplicates folded,
     * newest [HEAL_ATTEMPT_CAP] kept.
     */
    fun decodeHealAttemptKeys(raw: String?): Set<String> =
        raw.orEmpty().lineSequence()
            .mapNotNull { migrateHealAttemptKey(it) }
            .toList()
            .distinct()
            .takeLast(HEAL_ATTEMPT_CAP)
            .toSet()

    /**
     * Strict text check for the atomic store. Old
     * URL keys are valid here on purpose: rejecting
     * them would quarantine the whole store as torn
     * and forget every spent heal instead of
     * migrating it (v4.52 Core 10).
     */
    fun isValidHealAttemptText(raw: String): Boolean =
        raw.lineSequence()
            .filter { it.isNotBlank() }
            .all { migrateHealAttemptKey(it) != null }

    /**
     * Persisted heal-attempt bound (oldest evicted):
     * 200 short hashed keys (v4.52 Core 10), up from
     * 20 whole-URL keys that forgot spent heals.
     */
    const val HEAL_ATTEMPT_CAP = 200

    /**
     * Whether a favourite heal may run (v4.30): only for
     * a favourited station with a uuid, only once per
     * dead URL (the caller remembers the attempt key),
     * so a still-broken healed URL cannot loop.
     */
    fun shouldHealFavourite(
        station: RadioStation?,
        isFavourite: Boolean,
        attemptedKeys: Set<String>,
        // v4.31: only a definitive dead-stream error
        // heals. Plain network loss (2001/2002) used to
        // burn the one heal for that URL while offline.
        // Media3 codes: 2004 bad HTTP status, 2005 file
        // not found, 2003 invalid content type.
        errorCode: Int? = null,
    ): Boolean {
        if (!isFavourite || station == null) return false
        // Legacy shape: no error code meant no code check.
        if (errorCode == null) {
            val key = healAttemptKey(station) ?: return false
            return !healAttemptSpent(key, attemptedKeys)
        }
        return shouldHealStation(
            station, attemptedKeys, errorCode,
        )
    }

    /**
     * Whether a dead station may heal by uuid (v4.41):
     * favourite or not — a browse/recent station the user
     * is actually listening to gets exactly the same one
     * try as a favourite. Still only once per dead URL
     * (the caller remembers the attempt key, so a healed
     * URL that is also dead cannot loop), still only for
     * a real uuid, and still only on a definitive
     * dead-stream error — or when the buffering watchdog
     * expired with no error at all ([watchdogExpired]),
     * which is the hung-stream case no error code covers.
     * Plain network loss (2001/2002) never heals: it must
     * not burn the one try while the phone is offline.
     */
    fun shouldHealStation(
        station: RadioStation?,
        attemptedKeys: Set<String>,
        errorCode: Int? = null,
        watchdogExpired: Boolean = false,
    ): Boolean {
        if (station == null) return false
        if (!watchdogExpired && errorCode != null &&
            errorCode !in HEALABLE_ERROR_CODES
        ) {
            return false
        }
        if (!watchdogExpired && errorCode == null) {
            return false
        }
        val key = healAttemptKey(station) ?: return false
        return !healAttemptSpent(key, attemptedKeys)
    }

    /**
     * Is this heal already spent? The set normally
     * holds hashed keys (decode migrates), but an
     * unmigrated old URL key in the set still counts
     * as spent (v4.52 Core 10) — migration must
     * never resurrect a heal.
     */
    fun healAttemptSpent(
        key: String,
        attemptedKeys: Set<String>,
    ): Boolean = key in attemptedKeys ||
        attemptedKeys.any {
            migrateHealAttemptKey(it) == key
        }

    val HEALABLE_ERROR_CODES: Set<Int> =
        setOf(2003, 2004, 2005)

    /**
     * Remember one spent heal attempt (v4.38), bounded
     * so a long-lived service cannot grow the set
     * forever: the oldest keys fall off first. Pure —
     * the caller owns the set.
     */
    fun rememberHealAttempt(
        attemptedKeys: Set<String>,
        key: String,
        cap: Int = HEAL_ATTEMPT_CAP,
    ): Set<String> {
        if (cap <= 0) return emptySet()
        // Migrated + folded (v4.52 Core 10): the set
        // the caller persists holds hashed keys only.
        val migrated = attemptedKeys
            .mapNotNull { migrateHealAttemptKey(it) }
        val cleanKey = migrateHealAttemptKey(key)
            ?: return migrated.distinct()
                .takeLast(cap).toSet()
        return (migrated + cleanKey).distinct()
            .takeLast(cap).toSet()
    }

    /**
     * Bounded https GET of a directory URL. Throws
     * on failure. v4.40: [deadlineEpochMs] caps
     * every hop's connect/read timeout and the
     * bounded reader, so one slow mirror or
     * redirect chain cannot outlive the caller's
     * overall deadline.
     */
    private fun httpGet(
        url: String,
        deadlineEpochMs: Long,
    ): String {
        require(url.startsWith("https://", ignoreCase = true)) {
            "Radio directory URL must be https"
        }
        // v4.30: manual redirects, https + public host
        // only (HttpsRedirectPolicy), never the platform
        // follow-anywhere default.
        var current = url
        var hops = 0
        while (true) {
            if (remainingMs(
                    deadlineEpochMs,
                    System.currentTimeMillis(),
                ) <= 0L
            ) {
                throw IOException(
                    "Radio-Browser deadline reached",
                )
            }
            val connection =
                URL(current).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = cappedTimeoutMs(
                    CONNECT_TIMEOUT_MS, deadlineEpochMs,
                    System.currentTimeMillis(),
                )
                connection.readTimeout = cappedTimeoutMs(
                    READ_TIMEOUT_MS, deadlineEpochMs,
                    System.currentTimeMillis(),
                )
                connection.instanceFollowRedirects = false
                connection.setRequestProperty(
                    "User-Agent", USER_AGENT,
                )
                connection.setRequestProperty(
                    "Accept", "application/json",
                )
                val code = connection.responseCode
                if (com.offerpk.musicdownloader.download
                        .HttpsRedirectPolicy.isRedirect(code)
                ) {
                    if (++hops > com.offerpk.musicdownloader
                            .download.HttpsRedirectPolicy
                            .MAX_REDIRECTS
                    ) {
                        throw IOException(
                            "Radio-Browser too many redirects",
                        )
                    }
                    current = com.offerpk.musicdownloader
                        .download.HttpsRedirectPolicy.nextUrl(
                            current,
                            connection.getHeaderField("Location"),
                        ) ?: throw IOException(
                            "Radio-Browser unsafe redirect",
                        )
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw IOException("Radio-Browser HTTP $code")
                }
                // Bounded directory response (v3.75): a broken
                // mirror cannot fill memory with a mega-reply.
                return connection.inputStream.use { stream ->
                    com.offerpk.musicdownloader.data
                        .BoundedTextReader
                        .read(
                            stream, MAX_RESPONSE_BYTES,
                            deadlineEpochMs,
                        )
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    /** Trimmed [raw] when it is an https URL, else null. */
    private fun httpsUrl(raw: String): String? {
        val url = raw.trim()
        // v3.80: host required, no embedded credentials,
        // no spaces/control chars, bounded length.
        if (url.length > 2048 ||
            url.any { it.code <= 32 || it.code == 127 }
        ) {
            return null
        }
        val uri = runCatching { java.net.URI(url) }.getOrNull()
            ?: return null
        // v4.04: directory/backup rows may not point the
        // player or favicon loader at the home network.
        return if (uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() && uri.userInfo == null &&
            !PrivateHostGuard.isPrivateOrLocalHost(uri.host)
        ) {
            url
        } else {
            null
        }
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}

/**
 * Service-side favourite heal decisions (v4.38).
 *
 * The heal used to live on the radio screen, so a dead
 * favourite playing in the background (screen off, car,
 * another tab) failed forever until the user opened
 * that one screen. [com.offerpk.musicdownloader.playback.PlaybackService]
 * now owns it; every decision that can be pure lives
 * here so it is unit-tested without a player:
 *  - which favourite (if any) an error belongs to —
 *    favourite only, matched by uuid or by the exact
 *    dead stream URL, never a browse station;
 *  - whether a healed answer may still be applied to
 *    the player — only while the SAME item with the
 *    SAME dead URI is current, so a station switch
 *    during the directory fetch is never hijacked;
 *  - what applying means for play intent — a station
 *    the user paused during the fetch is healed in
 *    place and stays paused, never force-played.
 */
object RadioHealPolicy {

    /** What applying a healed station does to playback. */
    enum class ApplyAction {
        /** Same item/URI, user still wants play: play. */
        PLAY_HEALED,

        /**
         * Same item/URI but paused meanwhile: swap the
         * healed item in and stay paused, so the next
         * play press uses the live URL.
         */
        STAY_PAUSED_HEALED,

        /**
         * The player moved on (or the answer is not a
         * different URL): favourites may still merge
         * the fresh URL, the player is never touched.
         */
        MERGE_ONLY,
    }

    /**
     * The favourite an errored radio item belongs to,
     * or null when it is not a favourite (browse/recent
     * stations never heal). Matches the uuid inside
     * the media id, or the exact stream URL for a
     * favourite saved under a different uuid for the
     * same stream. A uuid-less favourite cannot be
     * fetched by uuid, so it never heals.
     */
    fun favouriteForError(
        favourites: List<RadioStation>,
        mediaId: String?,
        currentUri: String?,
    ): RadioStation? {
        if (!StreamRecoveryPolicy.isRadioMediaId(mediaId)) {
            return null
        }
        val uuid = mediaId!!
            .removePrefix(StreamRecoveryPolicy.RADIO_PREFIX)
        return favourites.firstOrNull { favourite ->
            favourite.uuid.isNotBlank() &&
                (favourite.uuid == uuid ||
                    (currentUri != null &&
                        favourite.streamUrl == currentUri))
        }
    }

    /** A station a heal may run for, and whether it is saved. */
    data class HealTarget(
        val station: RadioStation,
        val isFavourite: Boolean,
    )

    /**
     * The station a dead/hung radio item heals as (v4.41):
     * the saved favourite when one matches (its stored
     * facts win, and the healed URL merges back into
     * favourites), otherwise the live item itself rebuilt
     * from its media id + current URI + shown name/country
     * — a browse/recent station gets its one uuid try too,
     * it just has no stored row to merge into. A uuid-less
     * item (media id "radio:url-<hash>") can never be
     * fetched by uuid, so it never heals; neither does an
     * item with no current URI to compare against.
     */
    fun stationForError(
        favourites: List<RadioStation>,
        mediaId: String?,
        currentUri: String?,
        shownName: String? = null,
        shownCountry: String? = null,
        shownArtworkUri: String? = null,
    ): HealTarget? {
        if (!StreamRecoveryPolicy.isRadioMediaId(mediaId)) {
            return null
        }
        favouriteForError(favourites, mediaId, currentUri)
            ?.let { return HealTarget(it, isFavourite = true) }
        val uuid = mediaId!!
            .removePrefix(StreamRecoveryPolicy.RADIO_PREFIX)
        if (uuid.isBlank() || uuid.startsWith("url-") ||
            currentUri.isNullOrBlank()
        ) {
            return null
        }
        return HealTarget(
            station = RadioStation(
                uuid = uuid,
                name = shownName?.takeIf { it.isNotBlank() }
                    ?: uuid,
                country = shownCountry.orEmpty(),
                tags = "",
                language = "",
                streamUrl = currentUri,
                favicon = shownArtworkUri,
                bitrate = 0,
                codec = "",
                votes = 0,
            ),
            isFavourite = false,
        )
    }

    /**
     * May [healed] replace the player item now? Only
     * when the current item and URI are still exactly
     * the errored ones and the healed URL is a real,
     * different stream URL.
     */
    fun applyAction(
        errorMediaId: String?,
        errorUri: String?,
        currentMediaId: String?,
        currentUri: String?,
        healed: RadioStation?,
        playWhenReady: Boolean,
    ): ApplyAction {
        if (healed == null ||
            healed.streamUrl.isBlank() ||
            healed.streamUrl == errorUri ||
            currentMediaId == null ||
            currentMediaId != errorMediaId ||
            currentUri == null ||
            currentUri != errorUri
        ) {
            return ApplyAction.MERGE_ONLY
        }
        return if (playWhenReady) {
            ApplyAction.PLAY_HEALED
        } else {
            ApplyAction.STAY_PAUSED_HEALED
        }
    }

    /**
     * The station to play after a heal: the saved
     * favourite's own name/country/tags/language with
     * only the stream facts refreshed — the same merge
     * [RadioBrowser.refreshFavourites] applies to the
     * stored row, so screen, notification and storage
     * never disagree about which station this is.
     */
    fun healedStation(
        favourite: RadioStation,
        healed: RadioStation,
    ): RadioStation = favourite.copy(
        streamUrl = healed.streamUrl,
        favicon = healed.favicon ?: favourite.favicon,
        bitrate = if (healed.bitrate > 0) {
            healed.bitrate
        } else {
            favourite.bitrate
        },
        codec = healed.codec.ifBlank { favourite.codec },
    )
}

/**
 * Radio buffering watchdog decisions (v4.41). A hung
 * stream can sit in BUFFERING forever with no error
 * code at all — the error-driven heal never fires and
 * the user stares at "Connecting…" until they give up.
 * The watchdog bounds that: a radio item buffering with
 * play intent for [TIMEOUT_MS] without reaching READY
 * is treated as dead and gets the same exactly-one
 * uuid heal try as a dead-stream error; if that cannot
 * revive it, playback stops paused with the plain
 * timed-out message instead of buffering forever.
 *
 * Guards, all pure so they are unit-tested:
 *  - only a radio item, only BUFFERING, only while the
 *    user actually wants play — a paused station is
 *    never watchdogged and never auto-played;
 *  - the deadline belongs to one station+URL key and
 *    repeat BUFFERING events for the same key do not
 *    push it back (bounded means bounded);
 *  - firing revalidates the same item/URI/state/intent,
 *    so a station switch or pause during the wait is
 *    never hijacked.
 */
object RadioBufferingWatchdogPolicy {

    /** Bounded buffering wait: 18s, inside 15-20s. */
    const val TIMEOUT_MS: Long = 18_000L

    // Media3 Player states, kept as ints so this stays pure.
    const val STATE_BUFFERING = 2

    /** Identity of one buffering wait: station + URL. */
    fun keyFor(mediaId: String?, uri: String?): String? {
        if (!StreamRecoveryPolicy.isRadioMediaId(mediaId) ||
            uri.isNullOrBlank()
        ) {
            return null
        }
        return mediaId + "|" + uri
    }

    /** May a watchdog wait start (or keep running) now? */
    fun shouldArm(
        mediaId: String?,
        uri: String?,
        playbackState: Int,
        playWhenReady: Boolean,
    ): Boolean =
        playWhenReady &&
            playbackState == STATE_BUFFERING &&
            keyFor(mediaId, uri) != null

    /**
     * The armed key after a state event: the same key
     * keeps its original deadline, a different key
     * starts a fresh wait, and anything that may not
     * arm disarms.
     */
    fun armedKey(
        mediaId: String?,
        uri: String?,
        playbackState: Int,
        playWhenReady: Boolean,
    ): String? = if (shouldArm(
            mediaId, uri, playbackState, playWhenReady,
        )
    ) {
        keyFor(mediaId, uri)
    } else {
        null
    }

    /** Has this wait run its full bounded time? */
    fun expired(armedAtMs: Long, nowMs: Long): Boolean =
        armedAtMs > 0L && nowMs - armedAtMs >= TIMEOUT_MS

    /**
     * May the expired watchdog act on the player now?
     * Only the exact item/URI it armed for, still
     * buffering, still wanted playing.
     */
    fun shouldFire(
        armedKey: String?,
        mediaId: String?,
        uri: String?,
        playbackState: Int,
        playWhenReady: Boolean,
    ): Boolean =
        armedKey != null &&
            armedKey == keyFor(mediaId, uri) &&
            shouldArm(mediaId, uri, playbackState, playWhenReady)
}

/**
 * Phone-only spent-heal-attempt store (v4.51 Core 6).
 * The caller passes a noBackupFilesDir directory, so
 * spent keys are outside Android cloud backup, device
 * transfer and the app's own JSON backup. Keys are
 * `uuid|sha256(streamUrl)` only (v4.52 Core 10) —
 * the URL itself is never stored, no listening
 * history either.
 * Atomic fsynced write via [AiVault]; a torn write
 * falls back to the last-good copy instead of
 * forgetting every spent attempt and re-healing the
 * same dead URLs after a cold start.
 */
class RadioHealAttemptStore(private val dir: File) {

    private val file: File get() = File(dir, FILE_NAME)

    @Synchronized
    fun read(): Set<String> =
        when (val outcome = AiVault.readOutcome(file) {
            RadioBrowser.isValidHealAttemptText(it)
        }) {
            is AiVault.ReadOutcome.Text ->
                RadioBrowser.decodeHealAttemptKeys(
                    outcome.text,
                )
            AiVault.ReadOutcome.Absent,
            AiVault.ReadOutcome.Unreadable,
            -> emptySet()
        }

    @Synchronized
    fun write(keys: Set<String>): Boolean = AiVault.write(
        file,
        RadioBrowser.encodeHealAttemptKeys(keys),
    ) { RadioBrowser.isValidHealAttemptText(it) }

    companion object {
        const val FILE_NAME = "radio-heal-attempts.txt"
    }
}

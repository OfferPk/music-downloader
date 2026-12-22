package com.offerpk.musicdownloader.playback

import org.json.JSONArray
import org.json.JSONException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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

/** The quick-pick rows shown above the station list. */
enum class RadioChip { PAKISTAN, ISLAMIC, PUNJABI, LOFI, GLOBAL }

/**
 * Search + parse for Radio-Browser's station directory.
 *
 * Every search asks for working stations only (`hidebroken`),
 * most-voted first, capped at [LIMIT] rows so the list stays
 * light on a phone. A chip narrows the directory (Pakistan by
 * country, the rest by tag, Global unfiltered); a non-blank
 * [query] additionally matches station names inside that chip,
 * so the search box works the same on every row. Global with a
 * blank query is simply the world's top-voted stations.
 *
 * [fetch] does blocking network I/O: call it off the main
 * thread. It throws on any failure (no network, timeout, HTTP
 * error) so the caller can show one honest message instead of
 * an empty list pretending there are no stations.
 */
object RadioBrowser {

    private const val BASE_URL =
        "https://de1.api.radio-browser.info/json/stations/search"
    private const val LIMIT = 60
    private const val TIMEOUT_MS = 8_000
    private const val USER_AGENT = "MusicDownloader (Android)"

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
        params += "limit" to LIMIT.toString()
        val queryString = params.joinToString("&") { (key, value) ->
            "${enc(key)}=${enc(value)}"
        }
        return "$BASE_URL?$queryString"
    }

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
    fun parse(json: String): List<RadioStation> {
        val array = try {
            JSONArray(json)
        } catch (_: JSONException) {
            return emptyList()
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
            val uuid = row.optString("stationuuid").trim()
            if (uuid.isNotEmpty() && uuid in seenUuids) continue
            if (streamUrl in seenUrls) continue
            if (uuid.isNotEmpty()) seenUuids += uuid
            seenUrls += streamUrl
            stations += RadioStation(
                uuid = uuid,
                name = name,
                country = row.optString("country").trim(),
                tags = row.optString("tags").trim(),
                language = row.optString("language").trim(),
                streamUrl = streamUrl,
                favicon = httpsUrl(row.optString("favicon")),
                bitrate = row.optInt("bitrate", 0).coerceAtLeast(0),
                codec = row.optString("codec").trim(),
                votes = row.optInt("votes", 0).coerceAtLeast(0),
            )
        }
        return stations
    }

    /**
     * Fetches and parses stations for [chip] + [query].
     * Blocking: call off the main thread. Throws [IOException]
     * on network failure, timeout, or a non-200 response.
     */
    fun fetch(chip: RadioChip, query: String): List<RadioStation> {
        val connection = URL(searchUrl(chip, query))
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("Radio-Browser HTTP $code")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parse(body)
        } finally {
            connection.disconnect()
        }
    }

    /** Trimmed [raw] when it is an https URL, else null. */
    private fun httpsUrl(raw: String): String? {
        val url = raw.trim()
        return if (url.startsWith("https://", ignoreCase = true) &&
            url.length > "https://".length
        ) {
            url
        } else {
            null
        }
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}

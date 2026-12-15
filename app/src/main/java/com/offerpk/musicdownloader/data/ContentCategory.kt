package com.offerpk.musicdownloader.data

enum class ContentCategory(val folder: String, val label: String) {
    SONGS("Songs", "Songs"),
    NAAT("Naat", "Naat"),
    QAWWALI("Qawwali", "Qawwali"),
    ;

    companion object {
        fun fromName(name: String?): ContentCategory =
            entries.firstOrNull { it.name == name } ?: SONGS
    }
}

/**
 * Classifies a track as Naat / Qawwali / Songs from title, artist
 * and tags. English, Roman Urdu, Urdu script and Arabic keywords,
 * case-insensitive, word-boundary safe for Latin text so normal
 * songs do not false-positive (e.g. "Salam" inside another word).
 */
object ContentCategoryClassifier {

    private val NAAT_KEYWORDS = listOf(
        "naat", "naat sharif", "naat-e-rasool", "hamd", "manqabat",
        "nasheed", "tilawat", "qirat", "durood", "darood", "salam",
        "ya nabi", "madina", "mustafa", "owais raza qadri",
        "hafiz tahir qadri", "junaid jamshed", "fasihuddin soharwardi",
        "qari waheed zafar",
        "نعت", "حمد", "منقبت", "درود", "تلاوت", "نعت شریف",
    )

    private val QAWWALI_KEYWORDS = listOf(
        "qawwali", "qawali", "qawaali", "qawwal", "qawal",
        "nusrat fateh ali", "nfak", "rahat fateh ali qawwali",
        "sabri brothers", "amjad sabri", "aziz mian", "fareed ayaz",
        "abu muhammad", "sher miandad",
        "قوالی", "قوال",
    )

    fun classify(
        title: String,
        artist: String = "",
        tags: String = "",
    ): ContentCategory {
        val haystack = " $title $artist $tags ".lowercase()
        // Qawwali first: "Rahat Fateh Ali qawwali" must not fall to Naat.
        if (QAWWALI_KEYWORDS.any { matches(haystack, it) }) {
            return ContentCategory.QAWWALI
        }
        if (NAAT_KEYWORDS.any { matches(haystack, it) }) {
            return ContentCategory.NAAT
        }
        return ContentCategory.SONGS
    }

    private fun matches(haystack: String, keyword: String): Boolean {
        val needle = keyword.lowercase()
        return if (needle.all { it.code < 128 }) {
            Regex(
                "(?<![a-z0-9])" + Regex.escape(needle) + "(?![a-z0-9])",
            ).containsMatchIn(haystack)
        } else {
            haystack.contains(needle)
        }
    }
}

/**
 * Pure N-times repeat state machine.
 * target 0 = off, -1 = infinite, N = play exactly N times total.
 */
class RepeatCounter {
    var target: Int = 0
        private set
    var completed: Int = 0
        private set
    var trackId: Long? = null
        private set

    fun setTarget(target: Int, trackId: Long?) {
        this.target = target
        this.trackId = trackId
        completed = 0
    }

    fun onTrackChanged(newTrackId: Long?) {
        if (newTrackId != trackId) {
            trackId = newTrackId
            completed = 0
        }
    }

    /** Returns true when the target is reached (stop repeating). */
    fun onPlayCompleted(): Boolean {
        if (target <= 0) return false
        completed++
        return completed >= target
    }

    fun reset() {
        target = 0
        completed = 0
        trackId = null
    }

    fun badge(): String = when {
        target == -1 -> "Repeat: ∞"
        target > 0 -> "Repeat: $completed/$target"
        else -> "Repeat: Off"
    }
}

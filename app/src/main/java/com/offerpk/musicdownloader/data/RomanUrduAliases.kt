package com.offerpk.musicdownloader.data

/**
 * Shared Roman-Urdu <-> Urdu-script word aliases (v4.26).
 *
 * One map for Library search, AI tombstone/fingerprint keys,
 * owned-variant checks and taste title words, so a deleted
 * "Dil Mohabbat" cannot return as "دل محبت" merely because
 * the script changed. Matching only: stored titles, artists
 * and metadata are never rewritten. Canonicalisation is
 * token-exact — "dilbar" is not "dil".
 */
object RomanUrduAliases {

    private val ALIASES = mapOf(
        "dil" to "دل", "mohabbat" to "محبت", "ishq" to "عشق",
        "naat" to "نعت", "qawwali" to "قوالی", "gaana" to "گانا",
        "gana" to "گانا", "sad" to "اداس", "udaas" to "اداس",
        "punjabi" to "پنجابی", "sufi" to "صوفی", "allah" to "اللہ",
        "muhammad" to "محمد", "madina" to "مدینہ",
        "makkah" to "مکہ", "ramzan" to "رمضان",
        "eid" to "عید", "dua" to "دعا", "hamd" to "حمد",
        "pyaar" to "پیار", "pyar" to "پیار",
        "zindagi" to "زندگی", "nabi" to "نبی",
        "rasool" to "رسول", "sarkar" to "سرکار",
        "mehfil" to "محفل", "kalaam" to "کلام",
        "kalam" to "کلام", "manqabat" to "منقبت",
        "yaad" to "یاد", "dard" to "درد",
        "muhabbat" to "محبت", "qawali" to "قوالی",
        "udas" to "اداس", "yad" to "یاد",
    )

    private val ALIASES_REVERSE: Map<String, Set<String>> =
        ALIASES.entries.groupBy({ it.value }, { it.key })
            .mapValues { it.value.toSet() }

    /** Urdu-script canonical form of one normalized token. */
    fun canonicalToken(token: String): String =
        ALIASES[token] ?: token

    fun canonicalTokens(tokens: List<String>): List<String> =
        tokens.map { canonicalToken(it) }

    fun isAliasToken(token: String): Boolean =
        token in ALIASES || token in ALIASES_REVERSE

    /** One Roman spelling for an Urdu alias, if known. */
    fun primaryRomanToken(token: String): String =
        ALIASES_REVERSE[token]?.sorted()?.firstOrNull() ?: token

    /** True for an Urdu canonical alias target such as دل. */
    fun isCanonicalAlias(token: String): Boolean =
        token in ALIASES_REVERSE

    /**
     * Alias closure: token -> Urdu canonical -> every Roman
     * variant, so "muhabbat" also finds a Roman "Mohabbat"
     * title and "gaana"/"gana" agree.
     */
    fun expandToken(token: String): Set<String> {
        val canonical = canonicalToken(token)
        return setOf(token, canonical) +
            ALIASES_REVERSE[canonical].orEmpty() +
            ALIASES_REVERSE[token].orEmpty()
    }
}

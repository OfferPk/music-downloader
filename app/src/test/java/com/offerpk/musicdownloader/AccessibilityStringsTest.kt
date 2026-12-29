package com.offerpk.musicdownloader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the English / Urdu (Roman Urdu) string tables: every key must
 * exist in both, be non-empty, and carry the same format arguments, so
 * a missing translation can never silently fall back or crash a
 * formatted string at runtime.
 */
class AccessibilityStringsTest {

    private fun stringsFile(relative: String): File {
        // The unit-test working directory varies (module dir, repo
        // root, or a build subdir), so walk up from it looking for
        // the resource file in either layout.
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(File(base, relative), File(base, "app/$relative"))) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("strings file not found: $relative (cwd=${File(".").absolutePath})")
    }

    private fun parse(file: File): Map<String, String> {
        val regex = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        return regex.findAll(file.readText()).associate { it.groupValues[1] to it.groupValues[2] }
    }

    /**
     * Full format-spec tuples (v3.73): index, flags, width,
     * precision and conversion, so %1\$.2f vs %1\$.1f (or a
     * swapped index) can no longer pass silently. %% is a
     * literal percent, never an argument.
     */
    private fun formatArgs(value: String): List<String> =
        Regex(
            """%(\d+)\$([-#+ 0,(<]*)(\d+)?(?:\.(\d+))?([a-zA-Z])""",
        ).findAll(value).map { match ->
            match.groupValues.drop(1).joinToString("|")
        }.sorted().toList()

    @Test
    fun englishAndUrduKeysMatch() {
        val en = parse(stringsFile("src/main/res/values/strings.xml"))
        val ur = parse(stringsFile("src/main/res/values-ur/strings.xml"))
        assertTrue("english strings parsed", en.isNotEmpty())
        assertEquals("missing in values-ur", emptySet<String>(), en.keys - ur.keys)
        assertEquals("extra in values-ur", emptySet<String>(), ur.keys - en.keys)
    }

    @Test
    fun noDuplicateKeysAndArgsArePositional() {
        for (relative in listOf(
            "src/main/res/values/strings.xml",
            "src/main/res/values-ur/strings.xml",
        )) {
            val text = stringsFile(relative).readText()
            val names = Regex("<string\\s+name=\"([^\"]+)\"")
                .findAll(text).map { it.groupValues[1] }.toList()
            assertEquals(
                "duplicate keys in $relative",
                names.size,
                names.toSet().size,
            )
            for ((key, value) in parse(stringsFile(relative))) {
                // Every format specifier must be positional (%1\$s),
                // never bare (%s), and indices must run 1..n with no
                // gaps, so EN/UR word order can differ safely.
                val bare = Regex(
                    "(?<!%)%(?![0-9]+\\$|%)(?:[a-zA-Z]| [a-zA-Z]|" +
                        "[-#+0,(<]*[0-9]+(?:\\.[0-9]+)?[a-zA-Z]|" +
                        "\\.[0-9]+[a-zA-Z])",
                )
                assertTrue(
                    "bare format arg in $relative:$key",
                    !bare.containsMatchIn(value),
                )
                val indices = Regex(
                    "%([0-9]+)\\$[-#+ 0,(<]*[0-9]*" +
                        "(?:\\.[0-9]+)?[a-zA-Z]",
                )
                    .findAll(value)
                    .map { it.groupValues[1].toInt() }
                    .toSet()
                if (indices.isNotEmpty()) {
                    assertEquals(
                        "format indices have a gap in $relative:$key",
                        (1..(indices.maxOrNull() ?: 0)).toSet(),
                        indices,
                    )
                }
            }
        }
    }

    @Test
    fun noHardcodedToastText() {
        // Toasts must come from strings.xml (EN/UR), never a literal:
        // walk up to the module dir, then scan the main sources.
        val strings = stringsFile("src/main/res/values/strings.xml")
        val mainDir = File(
            strings.parentFile.parentFile.parentFile,
            "java",
        )
        assertTrue("main java dir found", mainDir.isDirectory)
        val literalToast = Regex(
            "Toast\\.makeText\\(\\s*[^,]+,\\s*\"",
        )
        val offenders = mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { literalToast.containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        assertEquals(
            "hardcoded Toast text (use R.string)",
            emptyList<String>(),
            offenders,
        )
    }

    @Test
    fun noEmptyStringsAndFormatArgsMatch() {
        val en = parse(stringsFile("src/main/res/values/strings.xml"))
        val ur = parse(stringsFile("src/main/res/values-ur/strings.xml"))
        for ((key, value) in en) {
            assertTrue("empty english string: $key", value.isNotBlank())
            val translated = ur[key] ?: continue
            assertTrue("empty urdu string: $key", translated.isNotBlank())
            assertEquals(
                "format args differ for $key",
                formatArgs(value),
                formatArgs(translated),
            )
        }
    }

    private fun parsePlurals(
        file: File,
    ): Map<String, Map<String, String>> {
        val block = Regex(
            "<plurals name=\"([^\"]+)\">(.*?)</plurals>",
            RegexOption.DOT_MATCHES_ALL,
        )
        val item = Regex(
            "<item quantity=\"([^\"]+)\">(.*?)</item>",
            RegexOption.DOT_MATCHES_ALL,
        )
        return block.findAll(file.readText()).associate { match ->
            match.groupValues[1] to item
                .findAll(match.groupValues[2])
                .associate {
                    it.groupValues[1] to it.groupValues[2]
                }
        }
    }

    @Test
    fun englishAndUrduPluralsMatch() {
        // Plurals parity (v3.70): same names, same quantities,
        // same format args, non-empty in both languages, so a
        // quantity can never fall back or crash when formatted.
        // Duplicate plurals names/quantities must fail, not
        // silently overwrite in associate (v3.73).
        for (relative in listOf(
            "src/main/res/values/strings.xml",
            "src/main/res/values-ur/strings.xml",
        )) {
            val text = stringsFile(relative).readText()
            val names = Regex("<plurals name=\"([^\"]+)\"")
                .findAll(text).map { it.groupValues[1] }.toList()
            assertEquals(
                "duplicate plurals in $relative",
                names.size, names.toSet().size,
            )
            Regex(
                "<plurals name=\"[^\"]+\">(.*?)</plurals>",
                RegexOption.DOT_MATCHES_ALL,
            ).findAll(text).forEach { block ->
                val quantities = Regex(
                    "<item quantity=\"([^\"]+)\"",
                ).findAll(block.groupValues[1])
                    .map { it.groupValues[1] }.toList()
                assertEquals(
                    "duplicate quantity in $relative",
                    quantities.size, quantities.toSet().size,
                )
            }
        }
        val en = parsePlurals(
            stringsFile("src/main/res/values/strings.xml"),
        )
        val ur = parsePlurals(
            stringsFile("src/main/res/values-ur/strings.xml"),
        )
        assertTrue("english plurals parsed", en.isNotEmpty())
        assertEquals(
            "plurals missing in values-ur",
            emptySet<String>(), en.keys - ur.keys,
        )
        assertEquals(
            "plurals extra in values-ur",
            emptySet<String>(), ur.keys - en.keys,
        )
        for ((name, quantities) in en) {
            val translated = ur[name] ?: continue
            assertEquals(
                "quantities differ for plurals $name",
                quantities.keys, translated.keys,
            )
            for ((quantity, value) in quantities) {
                assertTrue(
                    "empty english plurals $name/$quantity",
                    value.isNotBlank(),
                )
                val urValue = translated[quantity].orEmpty()
                assertTrue(
                    "empty urdu plurals $name/$quantity",
                    urValue.isNotBlank(),
                )
                assertEquals(
                    "format args differ for plurals " +
                        "$name/$quantity",
                    formatArgs(value),
                    formatArgs(urValue),
                )
            }
        }
    }

    @Test
    fun noHardcodedTextLiterals() {
        // Shown text must come from strings.xml (EN/UR), never
        // a literal in Text(...): scan the main sources for
        // Text("...") / Text(text = "...") carrying real words.
        // Allowed: format labels that read the same in both
        // languages (128k, MP3 320k, 720p, ...), interpolations
        // of already-localised/dynamic values, and pure
        // symbols/emoji with no letters.
        val allowed = setOf(
            "128k", "320k", "M4A", "MP3 128k", "MP3 320k",
            "720p", "480p",
        )
        val strings = stringsFile("src/main/res/values/strings.xml")
        val mainDir = File(
            strings.parentFile.parentFile.parentFile,
            "java",
        )
        assertTrue("main java dir found", mainDir.isDirectory)
        val literalPatterns = listOf(
            Regex(
                "Text\\(\\s*(?:text\\s*=\\s*)?\"([^\"]*)\"",
            ),
            Regex("contentDescription\\s*=\\s*\"([^\"]*)\""),
            Regex("setContentTitle\\(\"([^\"]*)\""),
            Regex("setContentText\\(\"([^\"]*)\""),
            Regex("AnnotatedString\\(\"([^\"]*)\""),
        )
        val word = Regex("[A-Za-z]{2,}")
        val offenders = mutableListOf<String>()
        mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                literalPatterns.flatMap { pattern ->
                    pattern.findAll(file.readText()).toList()
                }.forEach { match ->
                        val literal = match.groupValues[1]
                        if (literal in allowed) return@forEach
                        if ("$" in literal) return@forEach
                        if (!word.containsMatchIn(literal)) {
                            return@forEach
                        }
                        offenders += "${file.name}: \"$literal\""
                    }
            }
        assertEquals(
            "hardcoded Text literal (use R.string EN/UR)",
            emptyList<String>(),
            offenders,
        )
    }

    @Test
    fun formatSpecPrecisionAndIndexAreCompared() {
        // v3.73 parser proof: precision or index drift fails,
        // reordered positional args still pass.
        assertTrue(
            formatArgs("%1\$.2f") != formatArgs("%1\$.1f"),
        )
        assertTrue(
            formatArgs("%1\$.2f") != formatArgs("%2\$.2f"),
        )
        assertEquals(
            formatArgs("%1\$s %2\$d"),
            formatArgs("%2\$d %1\$s"),
        )
        assertEquals(
            emptyList<String>(),
            formatArgs("100%%"),
        )
    }

    @Test
    fun identicalEnglishUrduRatchet() {
        // 36 keys are legitimately identical today (brand,
        // format labels and proper nouns only; v4.37
        // Batch F took the last 116 Roman-only strings to
        // Urdu script, aap-form). The ratchet stops a NEW
        // untranslated string landing silently: fix an old
        // one or allowlist with reason.
        val en = parse(stringsFile("src/main/res/values/strings.xml"))
        val ur = parse(
            stringsFile("src/main/res/values-ur/strings.xml"),
        )
        val identical = en.keys.filter { en[it] == ur[it] }
        assertTrue(
            "new identical EN/UR strings: $identical",
            identical.size <= 36,
        )
        // v4.37: no Roman-only Urdu string may return —
        // every values-ur string either carries Urdu
        // script or is one of the 36 identical
        // format/brand/proper-noun strings above.
        val urduScript = Regex("[\u0600-\u06FF]")
        val romanOnly = ur.keys.filter {
            !urduScript.containsMatchIn(ur[it].orEmpty())
        }
        assertTrue(
            "new Roman-only Urdu strings: $romanOnly",
            romanOnly.size <= 36,
        )
        // v4.14: every tum-form imperative, not only karo.
        // Quoted voice hints are commands the user speaks,
        // not the app addressing Chief, so they are exempt
        // only inside quotes.
        val tumForm = ur.values.count { value ->
            val unquoted = value
                .replace(Regex("\"[^\"]*\""), " ")
                .replace(Regex("'[^']*'"), " ")
            Regex(
                "\\b(?i)(karo|chalao|roko|lagao|bhejo|" +
                    "chuno|kholo|dikhao|sunao|batao|dekho|" +
                    "dohrao|rakho|hatao|jao|badlo|dalo|" +
                    "suno|likho|banao|aao|lao|kar do|de do|le lo|sun lo)\\b",
            ).containsMatchIn(unquoted) ||
                // v4.15: Urdu-script tum-forms too — the
                // app must teach aap-form voice commands.
                Regex(
                    "(چلاؤ|روکو|کھولو|دکھاؤ|کرو|لگاؤ|" +
                        "بھیجو|چنو|سناؤ|بتاؤ|دیکھو|بجاؤ|ڈالو|" +
                        "رکھو|ہٹاؤ|جاؤ|بدلو|سنو|لکھو|بناؤ|لاؤ|کر دو|دے دو)" +
                        "(?![\\u0600-\\u06FF])",
                ).containsMatchIn(unquoted)
        }
        assertEquals(
            "Urdu tum-form imperatives must stay zero",
            0, tumForm,
        )
        val longIdentical = identical.count {
            en[it].orEmpty().split(Regex("\\s+")).size >= 4
        }
        assertTrue(
            "new long identical EN/UR strings",
            longIdentical <= 8,
        )
    }

    @Test
    fun toolsUrduTitlesAreUrduScriptNotIdentical() {
        // v3.76: no tools_* string may be identical EN/UR,
        // and every tools_*_title in values-ur carries
        // Urdu script (brand words like Equalizer /
        // Bluetooth / Remix / Radio / Auto-DJ /
        // Default 100 / 8D may stay Latin beside it).
        val en = parse(stringsFile("src/main/res/values/strings.xml"))
        val ur = parse(
            stringsFile("src/main/res/values-ur/strings.xml"),
        )
        val identicalTools = en.keys.filter {
            it.startsWith("tools_") && en[it] == ur[it]
        }
        assertEquals(
            "identical tools_* strings",
            emptyList<String>(),
            identicalTools,
        )
        val urduScript = Regex("[\u0600-\u06FF]")
        // v3.84: every tools_* string, chrome included.
        val titlesWithoutUrdu = ur.keys.filter {
            it.startsWith("tools_") &&
                !urduScript.containsMatchIn(ur[it].orEmpty())
        }
        assertEquals(
            "tools titles without Urdu script",
            emptyList<String>(),
            titlesWithoutUrdu,
        )
    }

    @Test
    fun stringArrayParityWhenPresent() {
        fun arrays(relative: String):
            Map<String, List<String>> {
            val text = stringsFile(relative).readText()
            val block = Regex(
                "<string-array name=\"([^\"]+)\">(.*?)</string-array>",
                RegexOption.DOT_MATCHES_ALL,
            )
            val item = Regex(
                "<item>(.*?)</item>",
                RegexOption.DOT_MATCHES_ALL,
            )
            val found = block.findAll(text).toList()
            assertEquals(
                "duplicate string-array keys in $relative",
                found.size,
                found.map { it.groupValues[1] }.toSet().size,
            )
            return found.associate { match ->
                match.groupValues[1] to item
                    .findAll(match.groupValues[2])
                    .map { it.groupValues[1] }.toList()
            }
        }
        val en = arrays("src/main/res/values/strings.xml")
        val ur = arrays("src/main/res/values-ur/strings.xml")
        assertEquals(en.keys, ur.keys)
        for ((name, items) in en) {
            assertEquals(
                "string-array size differs for $name",
                items.size, ur[name]?.size,
            )
            items.zip(ur[name].orEmpty()).forEach { (a, b) ->
                assertTrue(a.isNotBlank() && b.isNotBlank())
                assertEquals(formatArgs(a), formatArgs(b))
            }
        }
    }

    @Test
    fun urduBatchGLatinUiWordsStayGone() {
        // v4.38 Batch G: 46 Urdu strings whose Latin UI
        // words (Details, Library, Settings, key, Skip…)
        // became the existing Urdu terms. Brand/format
        // words (Wi-Fi, Gemini, API, Auto-DJ) may stay;
        // the translated UI words may not return.
        val ur = parse(
            stringsFile("src/main/res/values-ur/strings.xml"),
        )
        val batchG = listOf(
            "share_waiting_wifi",
            "err_downloader_updating_try_again",
            "err_could_not_download_video",
            "err_tt_unsupported",
            "err_could_not_download_song",
            "err_download_failed_connection",
            "err_download_generic",
            "err_download_save_path",
            "err_update_signer_unreadable",
            "diagnostics_title",
            "diagnostics_signer_mismatch",
            "diagnostics_cache_unknown",
            "diagnostics_db_ok",
            "diagnostics_db_problem",
            "diagnostics_db_unknown",
            "discover_no_packs",
            "repair_guide_forbidden",
            "tools_play_song_first",
            "tools_equalizer_title",
            "tools_lyrics_title",
            "tools_bluetooth_title",
            "tools_remix_title",
            "tools_radio_title",
            "tools_autodj_title",
            "autodj_title",
            "autodj_note",
            "ai_settings_desc",
            "ai_key_label",
            "ai_key_saved",
            "ai_key_not_saved",
            "ai_key_save",
            "ai_key_test",
            "ai_key_delete",
            "ai_key_testing",
            "ai_key_ok",
            "ai_key_invalid",
            "ai_key_network",
            "ai_key_deleted",
            "ai_key_save_failed",
            "pc_ai_desc",
            "ai_downloads_desc",
            "ai_more_wifi",
            "ai_more_off",
            "default100_note",
            "default100_in_library",
            "default100_reset",
        )
        assertEquals(46, batchG.size)
        val latinUiWord = Regex(
            "\\b(Details|Library|Settings|settings|key|Skip|" +
                "Remove|Preview|Download|Discover|section|" +
                "Equalizer|Lyrics|Bluetooth|Remix|Lab|World|" +
                "Live|Radio|Cache|Diagnostics|Retry|Default|" +
                "Songs|Naat|Qawwali|backup|log|screenshot|" +
                "Only|only|Now|Playing|Pro)\\b",
        )
        val offenders = batchG.filter { key ->
            latinUiWord.containsMatchIn(ur[key].orEmpty())
        }
        assertEquals(
            "Batch G Latin UI words returned",
            emptyList<String>(), offenders,
        )
    }
}
